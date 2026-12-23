package ir.tipstopnetwork.app

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.util.Log
import ca.psiphon.PsiphonTunnel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Psiphon inner hop of TIP PoW, in the ":uacpow" process.
 *
 * Adapted from the current app's PowPsiphonService (same IPC, same
 * config keys from PowPsiphonProtocols.buildConfig): the tunnel core
 * is the pinned Psiphon AAR (GPLv3, see NOTICE.md), isolated by
 * scripts/isolate_psiphon_aar.py so its Go library is libgopsi.so
 * (Xray's gomobile runtime keeps the libgojni.so name; the two
 * register different JNI packages and cannot be shared).
 * Server entries come from the bundled asset (the repo's own
 * app/src/main/assets/server_entries.txt, copied by CI); a missing
 * asset is an honest start failure, never a fake tunnel.
 */
class PowPsiphonService : Service() {
    private val worker =
        HandlerThread("tipstopnetwork-pow-inner", Process.THREAD_PRIORITY_FOREGROUND)
            .apply { start() }
    private val incoming = Messenger(Handler(worker.looper, ::onCommand))
    private val host = Host()

    @Volatile private var callback: Messenger? = null
    @Volatile private var configJson = "{}"
    @Volatile private var tunnel: PsiphonTunnel? = null

    override fun attachBaseContext(newBase: Context) {
        // Force Psiphon's gomobile runtime before any psi.* class
        // can initialize in this process (GoJniLoader).
        GoJniLoader.forcePowLibrary()
        super.attachBaseContext(newBase)
    }

    override fun onBind(intent: Intent?): IBinder = incoming.binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        START_NOT_STICKY

    override fun onDestroy() {
        runCatching { tunnel?.stop() }
        tunnel = null
        worker.quitSafely()
        super.onDestroy()
        Process.killProcess(Process.myPid())
    }

    private fun onCommand(message: Message): Boolean {
        when (message.what) {
            PowPsiphonIpc.MSG_START -> {
                callback = message.replyTo
                configJson = message.data.getString(PowPsiphonIpc.KEY_CONFIG) ?: "{}"
                startTunnel()
            }
            PowPsiphonIpc.MSG_STOP -> {
                runCatching { tunnel?.stop() }
                tunnel = null
                emit(PowPsiphonIpc.MSG_STOPPED)
            }
            PowPsiphonIpc.MSG_PROTECT_RESULT -> Unit
        }
        return true
    }

    private fun startTunnel() {
        runCatching { tunnel?.stop() }
        tunnel = null
        try {
            GoJniLoader.forcePowLibrary()
            val serverEntries = assets.open(PowPsiphonIpc.ASSET_SERVER_ENTRIES)
                .bufferedReader().use { it.readText().trim() }
            require(serverEntries.isNotBlank()) { "server_entries.txt asset is empty" }
            val next = PsiphonTunnel.newPsiphonTunnel(host)
            // Root cause of the post-TUN drop/redial in the
            // 3.0.36-3.0.38 device logs: Psiphon's NetworkMonitor
            // adds NET_CAPABILITY_NOT_VPN only when vpnMode=true.
            // With false it removes that capability, so our own
            // TUN is reported to the core as a network change and
            // Psiphon tears down and re-dials the tunnel
            // (LocalProxyError + a second ActiveTunnel). We always
            // raise a TUN for PoW, so this must be true. The TUN
            // also disallows our own package (PowEngine.startTun);
            // that was necessary but, as the 3.0.38 log proved,
            // not sufficient on its own.
            next.setVpnMode(true)
            tunnel = next
            next.startTunneling(serverEntries)
            Log.i(TAG, "Psiphon tunneling started entries=${serverEntries.length}")
        } catch (error: Throwable) {
            tunnel = null
            Log.e(TAG, "Psiphon start failed", error)
            emit(
                PowPsiphonIpc.MSG_START_FAILED,
                Bundle().apply {
                    putString(
                        PowPsiphonIpc.KEY_ERROR,
                        "${error.javaClass.simpleName}: " +
                            error.message.orEmpty().ifBlank { "Psiphon failed to start" },
                    )
                },
            )
        }
    }

    private fun emit(what: Int, extras: Bundle? = null, arg1: Int = 0) {
        val target = callback ?: return
        val message = Message.obtain(null, what).apply {
            this.arg1 = arg1
            if (extras != null) data = extras
        }
        try {
            target.send(message)
        } catch (_: RemoteException) {
            callback = null
        }
    }

    private inner class Host : PsiphonTunnel.HostService {
        override fun getContext() = applicationContext

        override fun getPsiphonConfig(): String = configJson

        override fun loadLibrary(name: String?) {
            // Psiphon's runtime is libgopsi.so in this process;
            // "gojni" is Xray's library and registers no psi.*
            // natives (device 2026-12-21 NoClassDefFoundError).
            GoJniLoader.load()
        }

        override fun bindToDevice(fd: Long) {
            val target = callback ?: throw PsiphonTunnel.Exception("protect callback missing")
            val pfd = ParcelFileDescriptor.fromFd(fd.toInt())
            val latch = CountDownLatch(1)
            val ok = AtomicBoolean(false)
            val reply = Messenger(Handler(Looper.getMainLooper()) { replyMsg ->
                if (replyMsg.what == PowPsiphonIpc.MSG_PROTECT_RESULT) {
                    ok.set(replyMsg.arg1 == 1)
                    latch.countDown()
                }
                true
            })
            val message = Message.obtain(null, PowPsiphonIpc.MSG_PROTECT).apply {
                data = Bundle().apply { putParcelable(PowPsiphonIpc.KEY_FD, pfd) }
                replyTo = reply
            }
            try {
                target.send(message)
                if (!latch.await(5, TimeUnit.SECONDS)) {
                    throw PsiphonTunnel.Exception("protect(fd=$fd) timed out")
                }
                if (!ok.get()) {
                    throw PsiphonTunnel.Exception("protect(fd=$fd) failed")
                }
            } finally {
                runCatching { pfd.close() }
            }
        }

        override fun onListeningSocksProxyPort(port: Int) =
            emit(PowPsiphonIpc.MSG_SOCKS_PORT, arg1 = port)

        override fun onConnecting() = emit(PowPsiphonIpc.MSG_CONNECTING)

        override fun onConnected() = emit(PowPsiphonIpc.MSG_CONNECTED)

        override fun onExiting() {
            tunnel = null
            emit(PowPsiphonIpc.MSG_EXITING)
        }

        override fun onDiagnosticMessage(message: String?) {
            val text = message.orEmpty()
            if (text.isBlank()) return
            emit(
                PowPsiphonIpc.MSG_DIAGNOSTIC,
                Bundle().apply { putString(PowPsiphonIpc.KEY_MESSAGE, text) },
            )
        }

        override fun onClientRegion(region: String?) = Unit

        override fun onConnectedServerRegion(region: String?) {
            if (region.isNullOrBlank()) return
            emit(
                PowPsiphonIpc.MSG_SERVER_REGION,
                Bundle().apply { putString(PowPsiphonIpc.KEY_REGION, region) },
            )
        }

        override fun onAvailableEgressRegions(regions: MutableList<String>?) = Unit

        override fun onBytesTransferred(sent: Long, received: Long) = Unit

        override fun onClientAddress(address: String?) = Unit

        override fun onHomepage(homepage: String?) = Unit

        override fun onListeningHttpProxyPort(port: Int) = Unit
    }

    companion object {
        private const val TAG = "TIP-POW-INNER"
    }
}
