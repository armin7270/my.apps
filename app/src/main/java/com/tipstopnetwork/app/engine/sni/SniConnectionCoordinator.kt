package com.tipstopnetwork.app.engine.sni

import android.content.Context
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.mci.DomesticDirect
import com.tipstopnetwork.app.settings.AdvancedSettingsData
import com.tipstopnetwork.app.settings.NetworkGuardStore
import com.tipstopnetwork.app.vpn.VpnPauseStore
import go.Seq
import java.io.File
import java.net.InetSocketAddress
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray

/**
 * Runs engine 6 (TIP SNI) on the same bundled Xray core engine 1/4 use
 * (libv2ray for the TUN, libxray.so for proxy mode), with a serverless
 * fragment-only config. Lean mirror of DirectConnectionCoordinator's launch
 * machinery only (no WireGuard / country-exit / DNS-selection layers).
 */
class SniConnectionCoordinator(private val context: VpnService) {
    private var controller: CoreController? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var process: Process? = null
    @Volatile private var port = 0

    suspend fun connect(
        advanced: AdvancedSettingsData,
        proxyMode: Boolean,
        establishTun: () -> ParcelFileDescriptor?,
    ) {
        stop()
        val settings = SniEngineStore.get(context).snapshot()
        val s = advanced.validated()
        probeFront(settings)
        synchronized(this) {
            port = s.socksPort
            start(s, proxyMode, establishTun)
        }
    }

    private fun start(
        s: AdvancedSettingsData,
        proxyMode: Boolean,
        establishTun: () -> ParcelFileDescriptor?,
    ) {
        val config = writeConfig(s, proxyMode)
        if (proxyMode) {
            startProcess()
            return
        }
        val tun = descriptor ?: checkNotNull(establishTun()) { "VpnService.Builder.establish returned null" }
        descriptor = tun
        startController(config, tun)
        AppLogRepository.info(LogSource.TUN, "TIP SNI TUN started (MTU ${s.tunMtu})")
    }

    private fun writeConfig(
        s: AdvancedSettingsData,
        proxyMode: Boolean,
    ): String {
        DomesticDirect.ensure(context)
        val iranDirect = NetworkGuardStore.get(context).snapshot().iranDirect
        DomesticDirect.applyEnabled(iranDirect)
        val settings = SniEngineStore.get(context).snapshot()
        return SniXrayConfig.build(
            settings, s.socksAddress, s.socksPort, s.tunMtu,
            nativeTun = !proxyMode, iranDirect = iranDirect,
        ).also { File(context.filesDir, CONFIG_FILE).writeText(it) }
    }

    /**
     * Best-effort reachability probe (never fatal, never blocks connect):
     * TCP+TLS handshake to frontIp:443 presenting SNI=fakeSni. The shipped
     * engine is fragment-only; this only logs whether the front answers.
     */
    private fun probeFront(settings: SniEngineSettings) {
        val fakeSni = settings.fakeSni.trim()
        val frontIp = settings.frontIp.trim()
        if (fakeSni.isBlank() || frontIp.isBlank()) return
        Thread {
            val started = SystemClock.elapsedRealtime()
            runCatching {
                val socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
                socket.use {
                    it.connect(InetSocketAddress(frontIp, 443), PROBE_TIMEOUT_MS)
                    it.soTimeout = PROBE_TIMEOUT_MS
                    val params = SSLParameters()
                    params.endpointIdentificationAlgorithm = null
                    params.serverNames = listOf(SNIHostName(fakeSni))
                    it.sslParameters = params
                    it.startHandshake()
                }
                val ms = SystemClock.elapsedRealtime() - started
                AppLogRepository.info(
                    LogSource.XRAY,
                    "TIP SNI front probe $frontIp SNI=$fakeSni OK ${ms}ms",
                )
            }.onFailure {
                AppLogRepository.warning(
                    LogSource.XRAY,
                    "TIP SNI front probe $frontIp SNI=$fakeSni failed: ${it.message.orEmpty()}",
                    it,
                )
            }
        }.apply { isDaemon = true }.start()
    }

    private fun startController(config: String, tun: ParcelFileDescriptor) {
        initRuntime(context)
        val core = Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun startup(): Long = 0L
            override fun shutdown(): Long = 0L
            override fun onEmitStatus(code: Long, message: String?): Long {
                if (!message.isNullOrBlank()) AppLogRepository.debug(LogSource.XRAY, "SNI status=$code: $message")
                return 0L
            }
        })
        controller = core
        core.startLoop(config, tun.fd)
        check(core.isRunning) { "Native Xray core did not enter running state" }
    }

    private fun startProcess() {
        val binary = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
        check(binary.isFile) { "Xray binary missing" }
        val config = File(context.filesDir, CONFIG_FILE)
        val p = ProcessBuilder(binary.absolutePath, "run", "-config", config.absolutePath)
            .directory(context.filesDir).redirectErrorStream(true).start()
        process = p
        Thread {
            runCatching { p.inputStream.bufferedReader().useLines { it.forEach { line -> AppLogRepository.info(LogSource.XRAY, line) } } }
        }.apply { isDaemon = true }.start()
        Thread.sleep(350)
        check(isAliveCompat(p)) { "Xray exited during startup" }
    }

    /**
     * Rebuild SNI routing on the existing TUN fd (Pause/Resume). Does not call establishTun.
     */
    @Synchronized
    fun reloadKeepingTun(advanced: AdvancedSettingsData) {
        val tun = checkNotNull(descriptor) { "SNI TUN is not established" }
        val s = advanced.validated()
        val config = writeConfig(s, proxyMode = false)
        val paused = VpnPauseStore.isPaused()
        val pauseOk = !paused || (config.contains("\"network\":\"tcp,udp\"") && config.contains(SniXrayConfig.TAG_PLAIN))
        AppLogRepository.info(
            LogSource.TUN,
            "SNI reloadKeepingTun pause=$paused pauseRulePresent=$pauseOk",
        )
        val old = controller
        controller = null
        runCatching { old?.stopLoop() }
            .onFailure { AppLogRepository.warning(LogSource.XRAY, "SNI stop before reload failed", it) }
        startController(config, tun)
    }

    /** Proxy-mode Pause/Resume: rewrite config and restart the libxray process (no TUN). */
    @Synchronized
    fun reloadForPause(advanced: AdvancedSettingsData, proxyMode: Boolean) {
        if (!proxyMode) {
            reloadKeepingTun(advanced)
            return
        }
        val s = advanced.validated()
        writeConfig(s, proxyMode = true)
        stopProcess()
        startProcess()
        AppLogRepository.info(
            LogSource.XRAY,
            "SNI proxy reloaded pause=${VpnPauseStore.isPaused()}",
        )
    }

    suspend fun stop() {
        synchronized(this) {
            stopLocked()
        }
    }

    private fun stopLocked() {
        runCatching { controller?.stopLoop() }
        controller = null
        runCatching { descriptor?.close() }
        descriptor = null
        stopProcess()
    }

    private fun stopProcess() {
        val proc = process ?: return
        process = null
        stopProcess(proc)
    }

    private fun stopProcess(proc: Process) {
        runCatching { proc.destroy() }
        runCatching { waitForProcess(proc, 1_500L) }
        if (isAliveCompat(proc)) {
            if (android.os.Build.VERSION.SDK_INT >= 26) runCatching { proc.destroyForcibly() }
            else runCatching { proc.destroy() }
            runCatching { waitForProcess(proc, 1_000L) }
        }
    }

    @Synchronized
    fun isRunning(): Boolean =
        controller?.isRunning == true || process?.let { isAliveCompat(it) } == true

    fun socksPort(): Int = port

    private fun waitForProcess(proc: Process, timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (isAliveCompat(proc) && System.currentTimeMillis() < deadline) {
            Thread.sleep(40)
        }
    }

    private fun isAliveCompat(proc: Process): Boolean = try {
        proc.exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    companion object {
        private const val CONFIG_FILE = "xray-sni.json"
        private const val PROBE_TIMEOUT_MS = 3_000

        @Volatile private var runtimeReady = false
        private fun initRuntime(context: Context) {
            if (runtimeReady) return
            synchronized(this) {
                if (runtimeReady) return
                Seq.setContext(context.applicationContext)
                Libv2ray.initCoreEnv(context.filesDir.absolutePath, "dWFjLXNuaS1zcG9vZmVyLW5hdGl2ZS10dW4ta2V5ISE")
                runtimeReady = true
            }
        }
    }
}
