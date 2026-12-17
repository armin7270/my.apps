package ir.tipstopnetwork.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Looper
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * TIP PoW — Psiphon chained over the WARP/MASQUE outer leg, exactly
 * the current app's architecture (PowConnectionCoordinator +
 * PowPsiphonProtocols): the outer leg is the shared Direct core
 * (ownership-counted, see DirectEngine.acquire), Psiphon dials
 * through its SOCKS via UpstreamProxyURL and exits in the egress
 * region, which is what moves the exit IP out of IR.
 *
 * Contract phases:
 *  - scan: the same visible 48-candidate clean IP+SNI race as Direct
 *    (chess.com first, then chatgpt.com; remembered healthy route per
 *    hashed network first). Mandatory and visible, no exceptions.
 *  - start: outer core up, then Psiphon in the ":uacpow" process.
 *    Strategy ladder behind WARP (current app): light
 *    TLS-OSSH/OSSH/SSH/SHADOWSOCKS-OSSH first (20s), then fronted
 *    meek over TCP (40s). EgressRegion = the country lock when set;
 *    the exit is still proven through Psiphon's own SOCKS before TUN
 *    and an unknown/T1 country never satisfies a lock.
 *  - probeTraffic/proveExit: real HTTPS trace through Psiphon's own
 *    SOCKS only (SocksTrace), never another engine's.
 *  - startTun: hev-socks5-tunnel forwards the TUN into Psiphon's
 *    SOCKS; the outer core's sockets stay protect()ed out of the TUN.
 */
class PowEngine(
    private val context: Context,
    private val outer: DirectEngine,
) : NativeEngine {
    override val name: String = "tip_pow"

    @Volatile private var lock: String? = null
    @Volatile private var running: Boolean = false
    @Volatile private var socksPort: Int = -1
    @Volatile private var serverRegion: String? = null
    @Volatile private var lastPingMs: Int = 0
    @Volatile private var lastExitIp: String? = null
    @Volatile private var lastExitCountry: String? = null
    @Volatile private var traceCache: Pair<Long, Map<String, String>>? = null
    @Volatile private var lastDiagnostic: String = ""

    // IPC client state. A FRESH ServiceConnection is created per
    // strategy attempt and discarded after stop, exactly like the
    // current app's PowPsiphonClient lifecycle: the ":uacpow" service
    // destroys its own process on unbind/onDestroy, so rebinding the
    // same connection object immediately after stopPsiphon() races a
    // dying process and onServiceConnected may never arrive — the
    // 2026-12-17 23:58 device failure ("Psiphon service did not bind
    // (last: stopping Psiphon library)").
    private val ipcThread =
        HandlerThread("tipstopnetwork-pow-ipc", Process.THREAD_PRIORITY_BACKGROUND)
            .apply { start() }
    private val incoming = Messenger(Handler(ipcThread.looper, ::onIncoming))
    @Volatile private var outgoing: Messenger? = null
    @Volatile private var connection: ServiceConnection? = null
    @Volatile private var bindRequested = AtomicBoolean(false)
    @Volatile private var bound = AtomicBoolean(false)
    @Volatile private var connectedLatch = CountDownLatch(1)
    @Volatile private var bindLatch = CountDownLatch(1)
    @Volatile private var stoppedLatch = CountDownLatch(1)
    @Volatile private var startFailure: String? = null
    @Volatile private var exited = AtomicBoolean(false)

    private fun newConnection(): ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(component: ComponentName?, service: IBinder?) {
            outgoing = Messenger(service)
            bound.set(true)
            bindLatch.countDown()
        }

        override fun onServiceDisconnected(component: ComponentName?) {
            outgoing = null
            bound.set(false)
            exited.set(true)
            connectedLatch.countDown()
            stoppedLatch.countDown()
        }
    }

    /** bind/unbind must run on the main thread (current app does the
     *  same via Dispatchers.Main); callbacks then arrive reliably. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        var failure: Throwable? = null
        Handler(Looper.getMainLooper()).post {
            try {
                block()
            } catch (t: Throwable) {
                failure = t
            } finally {
                latch.countDown()
            }
        }
        latch.await(5, TimeUnit.SECONDS)
        failure?.let { throw it }
    }

    // ------------------------------------------------------------------
    // scan — visible clean IP+SNI race (shared outer pool)
    // ------------------------------------------------------------------

    override fun scan(lock: String?, timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        this.lock = lock
        val result = outer.scan(lock, timeoutMs, cancelled)
        return result + mapOf(
            "engine" to name,
            "detail" to "outer WARP clean scan; Psiphon egress ${lock ?: "auto"}",
        )
    }

    // ------------------------------------------------------------------
    // start — outer WARP leg, then Psiphon inner hop
    // ------------------------------------------------------------------

    override fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean) {
        if (running && socksListening(socksPort)) return
        val deadline = System.currentTimeMillis() + timeoutMs
        fun remaining(): Long = deadline - System.currentTimeMillis()

        // Outer leg: reuse the shared core if Direct already raised it
        // in the Auto race; otherwise start it with the scan winner.
        outer.acquire(name, selected, minOf(remaining(), OUTER_BUDGET_MS), cancelled)
        try {
            val outerPort = outer.socksPortValue()
            if (outerPort <= 0) {
                throw EngineException("START_FAILED", "TIP PoW outer WARP leg has no SOCKS")
            }
            var lastError = "Psiphon did not connect"
            for (strategy in STRATEGIES) {
                if (cancelled()) throw EngineException("CANCELLED", "pow start cancelled")
                if (remaining() <= 5_000) break
                val budget = minOf(remaining(), strategy.timeoutMs)
                try {
                    startPsiphon(strategy, outerPort, budget, cancelled)
                    running = true
                    return
                } catch (e: EngineException) {
                    if (e.code == "CANCELLED") throw e
                    lastError = "${strategy.label}: ${e.message ?: "failed"}" +
                        if (lastDiagnostic.isBlank()) "" else " [diag: $lastDiagnostic]"
                    stopPsiphon()
                }
            }
            throw EngineException(
                "START_FAILED",
                "TIP PoW Psiphon inner hop failed: $lastError" +
                    if (lastDiagnostic.isBlank()) "" else " (last: $lastDiagnostic)",
            )
        } catch (e: EngineException) {
            if (!running) outer.release(name)
            throw e
        }
    }

    private data class Strategy(
        val label: String,
        val timeoutMs: Long,
        val protocols: List<String>,
        val workerPool: Int,
        val candidateCount: Int,
    )

    private fun startPsiphon(
        strategy: Strategy,
        outerPort: Int,
        budgetMs: Long,
        cancelled: () -> Boolean,
    ) {
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val dataDir = File(context.filesDir, "pow-psiphon").apply { mkdirs() }
        val config = buildConfig(strategy, outerPort, port, dataDir.absolutePath)

        connectedLatch = CountDownLatch(1)
        bindLatch = CountDownLatch(1)
        stoppedLatch = CountDownLatch(1)
        startFailure = null
        exited.set(false)
        serverRegion = null
        // Never attribute a previous attempt's diagnostic to this one.
        lastDiagnostic = ""

        // Bind with retry (2026-12-18 device log): right after the
        // previous attempt the ":uacpow" process is still dying and
        // bindService returns false immediately; a single-shot bind
        // then fails the whole strategy in seconds. Fresh connection
        // per attempt, bounded backoff, honest error after all tries.
        val intent = Intent().setClassName(context.packageName, PowPsiphonIpc.SERVICE_CLASS)
        var boundOk = false
        var bindAttempt = 0
        while (!boundOk && bindAttempt < BIND_ATTEMPTS) {
            bindAttempt++
            if (cancelled()) throw EngineException("CANCELLED", "pow start cancelled")
            bindLatch = CountDownLatch(1)
            exited.set(false)
            val conn = newConnection()
            connection = conn
            var ok = false
            onMain {
                runCatching { context.startService(intent) }
                bindRequested.set(true)
                ok = context.bindService(
                    intent, conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
                )
            }
            if (ok && bindLatch.await(minOf(budgetMs, BIND_WAIT_MS), TimeUnit.MILLISECONDS)) {
                boundOk = true
                break
            }
            lastDiagnostic = "bind attempt $bindAttempt/${BIND_ATTEMPTS} " +
                if (ok) "timed out" else "refused (process restarting?)"
            stopPsiphon()
            if (bindAttempt < BIND_ATTEMPTS) Thread.sleep(BIND_BACKOFF_MS * bindAttempt)
        }
        if (!boundOk) {
            throw EngineException(
                "START_FAILED",
                "could not bind TIP PoW Psiphon service after $BIND_ATTEMPTS attempts " +
                    "(${strategy.label}; last: $lastDiagnostic)",
            )
        }
        val target = outgoing
            ?: throw EngineException("START_FAILED", "TIP PoW Psiphon service not bound")
        target.send(Message.obtain(null, PowPsiphonIpc.MSG_START).apply {
            replyTo = incoming
            data = Bundle().apply { putString(PowPsiphonIpc.KEY_CONFIG, config) }
        })

        val deadline = System.currentTimeMillis() + budgetMs
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw EngineException("CANCELLED", "pow start cancelled")
            startFailure?.let {
                throw EngineException("START_FAILED", "Psiphon ${strategy.label}: $it")
            }
            if (exited.get()) {
                throw EngineException("START_FAILED", "Psiphon ${strategy.label}: core exited")
            }
            if (connectedLatch.count == 0L && socksListening(port)) {
                socksPort = port
                return
            }
            Thread.sleep(100)
        }
        throw EngineException(
            "TIMEOUT",
            "Psiphon ${strategy.label} not connected within ${budgetMs}ms",
        )
    }

    /**
     * Same config keys as the current app's
     * PowPsiphonProtocols.buildConfig (behind-WARP leg): upstream is
     * the outer core's SOCKS, egress region is the lock, only
     * SOCKS-chainable protocols are offered.
     */
    private fun buildConfig(
        strategy: Strategy,
        outerPort: Int,
        socksPort: Int,
        dataDirectory: String,
    ): String = JSONObject().apply {
        put("PropagationChannelId", "FFFFFFFFFFFFFFFF")
        put("SponsorId", "1111111111111111")
        put("EgressRegion", lock ?: "")
        put("EstablishTunnelTimeoutSeconds", (strategy.timeoutMs / 1000).toInt())
        put("DataDirectory", dataDirectory)
        put("ClientVersion", "1")
        put("TunnelProtocol", "")
        put("RemoteServerListURL", "")
        put("LocalSocksProxyPort", socksPort)
        put("RemoteServerListSignaturePublicKey", LIST_SIGNATURE_KEY)
        put("ServerEntrySignaturePublicKey", "sHuUVTWaRyh5pZwy4UguSgkwmBe0EHtJJkoF5WrxmvA=")
        put("ExchangeObfuscationKey", "DpXzloJk1Hw6aSzmKKky0xcahsEHubch81Mi6K0XMlU=")
        put("EmitBytesTransferred", true)
        put("DeviceRegion", "IR")
        put("ConnectionWorkerPoolSize", strategy.workerPool)
        put("EmitDiagnosticNotices", true)
        put("DNSResolverPreferredAlternateServers", JSONArray(ALTERNATE_DNS))
        put("DNSResolverPreferAlternateServerProbability", 1.0)
        put("DNSResolverAttemptsPerPreferredServer", 2)
        put("UpstreamProxyURL", "socks5://127.0.0.1:$outerPort")
        put("InproxyEnabled", false)
        put("InproxyAllowClient", false)
        put("EstablishTunnelServerAffinityGracePeriodMilliseconds", 1_500)
        put("LimitTunnelProtocols", JSONArray(strategy.protocols))
        put("InitialLimitTunnelProtocols", JSONArray(strategy.protocols))
        put("InitialLimitTunnelProtocolsCandidateCount", strategy.candidateCount)
    }.toString()

    private fun socksListening(port: Int): Boolean =
        port > 0 && runCatching {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 250) }
        }.isSuccess

    // ------------------------------------------------------------------
    // probeTraffic / proveExit — through Psiphon's own SOCKS only
    // ------------------------------------------------------------------

    override fun probeTraffic(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.nanoTime()
        val trace = fetchTrace(timeoutMs, cancelled, "TRAFFIC_FAILED")
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED",
                "trace response through TIP PoW SOCKS carried no ip= line",
            )
        }
        lastPingMs = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
        ConnectionState.updateProof(context, trace["ip"], trace["loc"], lastPingMs)
        return lastPingMs
    }

    override fun proveExit(timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        val trace = fetchTrace(timeoutMs, cancelled, "EXIT_UNVERIFIABLE")
        // Unknown/'T1' country is returned exactly as measured; it
        // never satisfies a country lock (orchestrator's call).
        lastExitIp = trace["ip"]?.ifBlank { null }
        lastExitCountry = trace["loc"]?.ifBlank { null }
        ConnectionState.updateProof(context, lastExitIp, lastExitCountry, lastPingMs)
        return mapOf(
            "ip" to lastExitIp,
            "country" to lastExitCountry,
            "engine" to name,
            "serverRegion" to serverRegion,
        )
    }

    private fun fetchTrace(
        timeoutMs: Long,
        cancelled: () -> Boolean,
        notRunningCode: String,
    ): Map<String, String> {
        traceCache?.let { (at, trace) ->
            if (System.currentTimeMillis() - at < 30_000 && running) return trace
        }
        if (!running) throw EngineException(notRunningCode, "TIP PoW core is not running")
        val parsed = try {
            SocksTrace.fetch(socksPort, timeoutMs, cancelled, notRunningCode, "TIP PoW")
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException(
                notRunningCode,
                "real traffic through TIP PoW SOCKS failed: ${e.javaClass.simpleName}: ${e.message}",
            )
        }
        traceCache = System.currentTimeMillis() to parsed
        return parsed
    }

    // ------------------------------------------------------------------
    // startTun / stop
    // ------------------------------------------------------------------

    override fun startTun(mtu: Int, dns: List<String>, timeoutMs: Long, cancelled: () -> Boolean) {
        if (!running || socksPort <= 0) {
            throw EngineException("TUN_FAILED", "TIP PoW core is not running; TUN has nowhere to forward")
        }
        if (cancelled()) throw EngineException("CANCELLED", "pow startTun cancelled")
        val service = TipsVpnService.instance
            ?: throw EngineException("TUN_FAILED", "TipsVpnService is not running; cannot establish TUN")
        service.startTun(mtu, dns, socksPort)
        outer.markTunOwner(name)
        ConnectionState.markConnected(context, name, lastExitIp, lastExitCountry, lastPingMs)
    }

    /** Idempotent cleanup; safe after any failure, safe twice. */
    override fun stop() {
        val wasRunning = running
        running = false
        traceCache = null
        stopPsiphon()
        // Release the shared outer core last; if Direct won the race
        // and owns the TUN/core, its claim keeps everything up.
        outer.release(name)
        if (wasRunning) ConnectionState.markDisconnected(context, name)
        socksPort = -1
    }

    /**
     * Orderly Psiphon shutdown, mirroring the current app: send
     * MSG_STOP, wait for the MSG_STOPPED acknowledgement (bounded),
     * then unbind + stopService on the main thread, and finally wait
     * for the ":uacpow" process to finish destroying itself before
     * any rebind. Skipping the ack/wait was the bind race above.
     */
    private fun stopPsiphon() {
        val conn = connection
        if (conn == null && !bindRequested.get()) {
            outgoing = null
            return
        }
        if (bound.get()) {
            stoppedLatch = CountDownLatch(1)
            runCatching {
                outgoing?.send(Message.obtain(null, PowPsiphonIpc.MSG_STOP).apply {
                    replyTo = incoming
                })
            }
            runCatching { stoppedLatch.await(STOP_ACK_MS, TimeUnit.MILLISECONDS) }
        }
        if (conn != null && bindRequested.getAndSet(false)) {
            runCatching {
                onMain {
                    runCatching { context.unbindService(conn) }
                    runCatching {
                        context.stopService(
                            Intent().setClassName(
                                context.packageName, PowPsiphonIpc.SERVICE_CLASS,
                            ),
                        )
                    }
                }
            }
            // The service kills its process in onDestroy; give it time
            // to die before the next strategy binds a fresh process.
            runCatching { Thread.sleep(PROCESS_DEATH_WAIT_MS) }
        }
        bound.set(false)
        outgoing = null
        connection = null
    }

    // ------------------------------------------------------------------
    // IPC incoming
    // ------------------------------------------------------------------

    private fun onIncoming(message: Message): Boolean {
        when (message.what) {
            PowPsiphonIpc.MSG_PROTECT -> protectFd(message)
            PowPsiphonIpc.MSG_CONNECTED -> connectedLatch.countDown()
            PowPsiphonIpc.MSG_EXITING -> {
                exited.set(true)
                connectedLatch.countDown()
            }
            PowPsiphonIpc.MSG_SOCKS_PORT -> {
                if (message.arg1 > 0) socksPort = message.arg1
            }
            PowPsiphonIpc.MSG_SERVER_REGION ->
                serverRegion = message.data.getString(PowPsiphonIpc.KEY_REGION)
            PowPsiphonIpc.MSG_DIAGNOSTIC -> {
                val text = message.data.getString(PowPsiphonIpc.KEY_MESSAGE).orEmpty()
                // Keep only the notice kind for error reporting; raw
                // diagnostics can carry server details.
                if (text.isNotBlank()) lastDiagnostic = text.substringBefore(':').take(60)
            }
            PowPsiphonIpc.MSG_STOPPED -> stoppedLatch.countDown()
            PowPsiphonIpc.MSG_START_FAILED ->
                startFailure = message.data.getString(PowPsiphonIpc.KEY_ERROR)
                    .orEmpty().ifBlank { "Psiphon failed to start" }
        }
        return true
    }

    private fun protectFd(message: Message) {
        val replyTo = message.replyTo
        val pfd = parcelFd(message.data)
        val service = TipsVpnService.instance
        val ok = try {
            when {
                pfd == null -> false
                // No TUN up yet (connecting phase): dials leave on the
                // real network anyway; protect() needs the service.
                service == null -> true
                else -> service.protect(pfd.fd)
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { pfd?.close() }
        }
        if (replyTo == null) return
        runCatching {
            replyTo.send(
                Message.obtain(null, PowPsiphonIpc.MSG_PROTECT_RESULT).apply {
                    arg1 = if (ok) 1 else 0
                },
            )
        }
    }

    private fun parcelFd(data: Bundle): ParcelFileDescriptor? {
        data.classLoader = ParcelFileDescriptor::class.java.classLoader
        return if (Build.VERSION.SDK_INT >= 33) {
            data.getParcelable(PowPsiphonIpc.KEY_FD, ParcelFileDescriptor::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelable(PowPsiphonIpc.KEY_FD)
        }
    }

    private companion object {
        const val OUTER_BUDGET_MS = 45_000L
        const val STOP_ACK_MS = 3_000L
        const val PROCESS_DEATH_WAIT_MS = 1_200L
        const val BIND_ATTEMPTS = 5
        const val BIND_WAIT_MS = 6_000L
        const val BIND_BACKOFF_MS = 700L

        // Behind-WARP ladder from the current app: light direct
        // protocols first, fronted meek (TCP only, SOCKS-chainable)
        // as fallback. QUIC cannot ride the SOCKS upstream.
        val STRATEGIES = listOf(
            Strategy(
                label = "direct through WARP",
                timeoutMs = 40_000,
                protocols = listOf("TLS-OSSH", "OSSH", "SSH", "SHADOWSOCKS-OSSH"),
                workerPool = 6,
                candidateCount = 16,
            ),
            Strategy(
                label = "domain-fronted (CDN)",
                timeoutMs = 60_000,
                protocols = listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH"),
                workerPool = 12,
                candidateCount = 24,
            ),
        )

        val ALTERNATE_DNS = listOf(
            "208.67.222.222:5353",
            "9.9.9.9:9953",
            "208.67.220.220:5353",
        )

        // Psiphon remote server list signature key (same constant the
        // current app ships in PowPsiphonProtocols).
        const val LIST_SIGNATURE_KEY =
            "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="
    }
}
