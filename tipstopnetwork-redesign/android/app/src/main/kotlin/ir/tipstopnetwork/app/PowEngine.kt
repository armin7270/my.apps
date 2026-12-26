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

    private val label: String = "TIP PoW"

    @Volatile private var lock: String? = null
    @Volatile private var running: Boolean = false
    @Volatile private var runningLock: String? = null
    @Volatile private var socksPort: Int = -1
    @Volatile private var serverRegion: String? = null
    @Volatile private var lastPingMs: Int = 0
    @Volatile private var lastExitIp: String? = null
    @Volatile private var lastExitCountry: String? = null
    @Volatile private var traceCache: Pair<Long, Map<String, String>>? = null
    @Volatile private var lastDiagnostic: String = ""
    @Volatile private var lastNoticeLine: String? = null
    /** Authoritative connected protocol: only from ConnectedServer /
     *  ActiveTunnel notices, never from ConnectingServer attempts. */
    @Volatile private var activeProtocol: String? = null
    @Volatile private var attemptProtocol: String? = null
    // Log hygiene (3.0.38 log): ConnectingServer notices arrive in
    // bursts (SSH/OSSH/TLS-OSSH...). Count them and report one
    // summary on connect instead of a core-notice + attempt line
    // for every dial. Exact core notices are emitted once/session.
    private val attemptCounts = mutableMapOf<String, Int>()
    private val emittedNoticeLines = mutableSetOf<String>()
    @Volatile private var attemptSummaryEmitted = false
    @Volatile private var splitProxy: DomesticSocksSplit? = null
    @Volatile private var connectStartedAtMs: Long = 0
    @Volatile private var connectElapsedMs: Long = 0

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
    /** True only between MSG_START and stop: stale Connected/Exiting
     *  IPC from a previous tunnel on the reused binding must not
     *  satisfy or kill the next attempt. */
    @Volatile private var sessionActive = false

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
        this.lock = lock?.uppercase()?.takeIf { it.isNotBlank() }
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
        // A Psiphon session built for a different egress region must
        // never be reused under a new lock (same root class as the
        // Tor HK/US device log 2026-12-21): restart it fresh.
        if (running && socksListening(socksPort) && runningLock == lock) return
        if (running) stop()
        val deadline = System.currentTimeMillis() + timeoutMs
        fun remaining(): Long = deadline - System.currentTimeMillis()
        connectStartedAtMs = System.currentTimeMillis()
        connectElapsedMs = 0
        activeProtocol = null
        attemptProtocol = null
        synchronized(attemptCounts) { attemptCounts.clear() }
        synchronized(emittedNoticeLines) { emittedNoticeLines.clear() }
        attemptSummaryEmitted = false
        lastNoticeLine = null

        // Outer leg: reuse the shared core if Direct already raised it
        // in the Auto race; otherwise start it with the scan winner.
        // Race cap (3.0.46): bounded start budget = Auto race;
        // outer leg gets at most 45s and one round, reserving
        // time for Psiphon. Manual keeps 90s x up to 3 rounds.
        val raceCapped = timeoutMs <= 90_000
        val outerBudgetMs = if (raceCapped) {
            minOf(45_000L, (remaining() - 20_000).coerceAtLeast(15_000))
        } else {
            minOf(remaining(), OUTER_BUDGET_MS)
        }
        EngineProgress.emit(
            name,
            "TIP PoW stage: scan done; preparing Direct/WARP outer leg " +
                "budgetMs=$outerBudgetMs",
        )
        val outerStartedAt = System.currentTimeMillis()
        // Fresh WARP routes for every lock (Armin 2026-12-21 04:20:
        // PoW is fast but does not connect, routes time out one by
        // one). Up to three outer rounds inside one connect; each
        // round is a fresh visible scan with rotated candidates/SNI
        // and dead peers excluded, never the same routes again.
        var outerSelected = selected
        var outerError: EngineException? = null
        for (round in 1..(if (raceCapped) 1 else 3)) {
            try {
                outer.acquire(
                    name, outerSelected,
                    minOf(remaining(), outerBudgetMs), cancelled,
                )
                outerError = null
                break
            } catch (e: EngineException) {
                if (e.code == "CANCELLED") throw e
                outerError = e
                if (round == 3 || remaining() < 45_000) break
                EngineProgress.emit(
                    name,
                    "TIP PoW stage: outer WARP round $round failed " +
                        "(${e.message}); fresh scan, new endpoints " +
                        "(round ${round + 1}/3)",
                )
                val rescan = outer.scan(lock, 30_000, cancelled)
                outerSelected = rescan["selected"] as? String
            }
        }
        outerError?.let { throw it }
        EngineProgress.emit(
            name,
            "TIP PoW stage: Direct/WARP outer leg ready in " +
                "${System.currentTimeMillis() - outerStartedAt}ms; starting Psiphon",
        )
        try {
            val outerPort = outer.socksPortValue()
            if (outerPort <= 0) {
                throw EngineException("START_FAILED", "TIP PoW outer WARP leg has no SOCKS")
            }
            val strategyErrors = mutableListOf<String>()
            for (strategy in STRATEGIES) {
                if (cancelled()) throw EngineException("CANCELLED", "pow start cancelled")
                if (remaining() <= 5_000) break
                val budget = minOf(remaining(), strategy.timeoutMs)
                EngineProgress.emit(
                    name,
                    "TIP PoW stage: starting Psiphon strategy " +
                        "${strategy.label} budgetMs=$budget",
                )
                try {
                    startPsiphon(strategy, outerPort, budget, cancelled)
                    running = true
                    runningLock = lock
                    connectElapsedMs = System.currentTimeMillis() - connectStartedAtMs
                    return
                } catch (e: EngineException) {
                    if (e.code == "CANCELLED") throw e
                    // Keep every strategy's error: reporting only
                    // the last one hid the first strategy's root
                    // cause behind the second's symptom on device
                    // (2026-12-21).
                    strategyErrors += "${strategy.label}: ${e.message ?: "failed"}" +
                        if (lastDiagnostic.isBlank()) "" else " [diag: $lastDiagnostic]"
                    EngineProgress.emit(
                        name,
                        "TIP PoW stage: Psiphon strategy ${strategy.label} " +
                            "failed (${e.message}); " +
                            if (strategy == STRATEGIES.last()) {
                                "no strategies left"
                            } else {
                                "trying next strategy in a fresh process"
                            },
                    )
                    // A failed class/native initialization poisons
                    // the whole ":uacpow" process (the second
                    // strategy then dies with NoClassDefFoundError
                    // even if it could have worked), so every
                    // strategy gets a fresh process, never a reused
                    // binding after a failure.
                    stopPsiphon()
                }
            }
            stopPsiphon()
            throw EngineException(
                "START_FAILED",
                "TIP PoW Psiphon inner hop failed: " +
                    strategyErrors.joinToString(" | ")
                        .ifBlank { "Psiphon did not connect" } +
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
        val disableTactics: Boolean = false,
        val networkLatencyMultiplier: Double? = null,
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
        // Reuse a live binding from the previous attempt (see
        // stopTunnelOnly): rebinding a just-killed process is what
        // produced bind refused on device.
        var boundOk = bound.get() && outgoing != null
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
            // Poll the bind latch in slices so a user cancel during
            // connecting is honoured within ~100ms, not after the
            // whole bind wait (device 2026-12-19 hang report).
            var bindWaited = 0L
            val bindLimit = minOf(budgetMs, BIND_WAIT_MS)
            while (ok && bindLatch.count > 0L && bindWaited < bindLimit) {
                if (cancelled()) throw EngineException("CANCELLED", "pow start cancelled")
                bindLatch.await(100, TimeUnit.MILLISECONDS)
                bindWaited += 100
            }
            if (ok && bindLatch.count == 0L) {
                boundOk = true
                break
            }
            lastDiagnostic = "bind attempt $bindAttempt/${BIND_ATTEMPTS} " +
                if (ok) "timed out" else "refused (process restarting?)"
            // Do NOT stopService here: that kills the very process
            // Android is (re)starting for the next bind attempt.
            // Just drop this attempt's connection registration.
            if (ok) {
                runCatching { onMain { runCatching { context.unbindService(conn) } } }
            }
            bound.set(false)
            outgoing = null
            connection = null
            bindRequested.set(false)
            if (bindAttempt < BIND_ATTEMPTS) {
                var slept = 0L
                val backoff = BIND_BACKOFF_MS * bindAttempt
                while (slept < backoff) {
                    if (cancelled()) throw EngineException("CANCELLED", "pow start cancelled")
                    Thread.sleep(100)
                    slept += 100
                }
            }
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
        sessionActive = true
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
        // Inproxy (Conduit client) stays OFF in the release engine;
        // PoW never relays through volunteers.
        put("InproxyEnabled", false)
        put("InproxyAllowClient", false)
        put("InproxyEnableProxy", false)
        put("EstablishTunnelServerAffinityGracePeriodMilliseconds", 1_500)
        // Tactics dials use meek regardless of LimitTunnelProtocols
        // (device 2026-12-23: meek attempts inside the fast stage).
        // Fast stage disables tactics; fallback restores them.
        put("DisableTactics", strategy.disableTactics)
        put("LimitTunnelProtocols", JSONArray(strategy.protocols))
        put("InitialLimitTunnelProtocols", JSONArray(strategy.protocols))
        put("InitialLimitTunnelProtocolsCandidateCount", strategy.candidateCount)
        strategy.networkLatencyMultiplier?.let {
            put("NetworkLatencyMultiplier", it)
        }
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
                "trace response through $label SOCKS carried no ip= line",
            )
        }
        lastPingMs = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
        ConnectionState.updateProof(context, trace["ip"], trace["loc"], lastPingMs)
        return lastPingMs
    }

    override fun probeThroughTun(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.nanoTime()
        // With Psiphon in VPN mode (PowPsiphonService) TUN up no
        // longer triggers a tunnel re-establish, so the healthy
        // path proves on the first attempt. Retry only for a real
        // transient failure, with a short first budget and a tiny
        // settle: the 3.0.38 proof burned 5168ms (4s attempt +
        // 700ms sleep) while its successful attempt was 954ms.
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastFailure: Exception? = null
        var proven: Map<String, String>? = null
        var attemptMs = 0
        var attempts = 0
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw EngineException("CANCELLED", "$label proof cancelled")
            attempts++
            val attemptT0 = System.nanoTime()
            try {
                proven = SocksTrace.fetch(
                    socksPort,
                    minOf(
                        if (attempts == 1) 3_000L else 4_000L,
                        (deadline - System.currentTimeMillis()).coerceAtLeast(500),
                    ),
                    cancelled, "TRAFFIC_FAILED", label,
                    domainConnect = true,
                )
                if (!proven!!["ip"].isNullOrBlank()) {
                    attemptMs =
                        ((System.nanoTime() - attemptT0) / 1_000_000).toInt()
                            .coerceAtLeast(1)
                    break
                }
                lastFailure = EngineException(
                    "TRAFFIC_FAILED", "post-TUN proof carried no ip=",
                )
            } catch (e: EngineException) {
                if (e.code == "CANCELLED") throw e
                lastFailure = e
            } catch (e: Exception) {
                lastFailure = e
            }
            proven = null
            Thread.sleep(150)
        }
        val trace = proven ?: throw EngineException(
            "TRAFFIC_FAILED",
            "post-TUN domain proof through $label SOCKS failed: " +
                "${lastFailure?.javaClass?.simpleName}: ${lastFailure?.message}",
        )
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED",
                "post-TUN domain proof through $label SOCKS carried no ip=",
            )
        }
        val totalMs = ((System.nanoTime() - t0) / 1_000_000).toInt()
            .coerceAtLeast(1)
        // pingMs is the successful attempt's own latency, not the
        // whole retry window (device 2026-12-23: proof 5266ms vs
        // displayed ping 1193ms confused the report). Total stays
        // visible as proofMs.
        val ms = if (attemptMs > 0) attemptMs else totalMs
        // The post-TUN attempt latency is the one displayed ping;
        // keep native state in lockstep with the orchestrator.
        lastPingMs = ms
        lastExitIp = trace["ip"]?.ifBlank { null }
        lastExitCountry = trace["loc"]?.ifBlank { null }
        ConnectionState.updateProof(context, lastExitIp, lastExitCountry, ms)
        EngineProgress.emit(
            name,
            "$label post-TUN domain proof ok pingMs=$ms proofMs=$totalMs " +
                "attempts=$attempts exit=${trace["loc"] ?: "unknown"} " +
                "protocol=${activeProtocol ?: "unknown"}",
        )
        return ms
    }

    override fun probeSpeed(timeoutMs: Long, cancelled: () -> Boolean): Double =
        SocksTrace.downloadSpeed(socksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", "TIP PoW")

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
            "protocol" to activeProtocol,
            "connectMs" to connectElapsedMs,
            "pingMs" to lastPingMs,
        )
    }

    private fun fetchTrace(
        timeoutMs: Long,
        cancelled: () -> Boolean,
        notRunningCode: String,
        fresh: Boolean = false,
    ): Map<String, String> {
        if (!fresh) {
            traceCache?.let { (at, trace) ->
                if (System.currentTimeMillis() - at < 30_000 && running) return trace
            }
        }
        if (!running) throw EngineException(notRunningCode, "$label core is not running")
        val parsed = try {
            SocksTrace.fetch(socksPort, timeoutMs, cancelled, notRunningCode, label)
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException(
                notRunningCode,
                "real traffic through $label SOCKS failed: ${e.javaClass.simpleName}: ${e.message}",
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
            throw EngineException("TUN_FAILED", "$label core is not running; TUN has nowhere to forward")
        }
        if (cancelled()) throw EngineException("CANCELLED", "$label startTun cancelled")
        // Start TipsVpnService the same way Geph/Tor/Clean do instead
        // of assuming the Direct outer leg already raised it
        // ("TipsVpnService is not running", device 2026-12-19).
        val service = ensureVpnService(timeoutMs, cancelled)
        // Domestic split (original log: ".ir names go direct over
        // the phone network"): TUN forwards into a SOCKS front
        // that sends Iranian hosts direct and everything else
        // through Psiphon. Same front Tor already uses.
        splitProxy?.stop()
        val split = DomesticSocksSplit(socksPort)
        val splitPort = split.start()
        splitProxy = split
        EngineProgress.emit(
            name,
            "TIP PoW split: .ir names go direct over the phone " +
                "network; rest through Psiphon",
        )
        // Disallow our own package like every other engine so
        // Psiphon dials (upstream = localhost SOCKS, sockets
        // protect()ed) bypass the TUN. Necessary, but the 3.0.38
        // log proved it was not the whole root: Psiphon also has
        // to be told it is in VPN mode or its NetworkMonitor
        // reports our TUN as a network change and re-dials
        // (PowPsiphonService.setVpnMode(true)). The post-TUN proof
        // goes through the SOCKS explicitly, so it stays honest.
        service.startTun(mtu, dns, splitPort, disallowOwnPackage = true, powThroughput = true)
        outer.markTunOwner(name)
        outer.rememberHealthyRoute()
        ConnectionState.markConnected(context, name, lastExitIp, lastExitCountry, lastPingMs)
    }

    private fun ensureVpnService(timeoutMs: Long, cancelled: () -> Boolean): TipsVpnService {
        TipsVpnService.instance?.let { return it }
        try {
            context.startService(Intent(context, TipsVpnService::class.java))
        } catch (e: Exception) {
            throw EngineException(
                "TUN_FAILED",
                "could not start TipsVpnService for $label TUN: ${e.message}",
            )
        }
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, 10_000)
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw EngineException("CANCELLED", "$label startTun cancelled")
            TipsVpnService.instance?.let { return it }
            Thread.sleep(50)
        }
        throw EngineException("TUN_FAILED", "TipsVpnService did not come up for $label TUN")
    }

    /** Idempotent cleanup; safe after any failure, safe twice. */
    override fun stop() {
        val wasRunning = running
        running = false
        runningLock = null
        traceCache = null
        splitProxy?.stop()
        splitProxy = null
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
    /**
     * Stop the tunnel but keep the service process bound and alive
     * for the next attempt. The service stops its tunnel
     * synchronously before acking MSG_STOPPED, then accepts a fresh
     * MSG_START. This avoids the kill-process/rebind race entirely.
     */
    private fun stopTunnelOnly() {
        sessionActive = false
        if (!bound.get()) {
            stopPsiphon()
            return
        }
        stoppedLatch = CountDownLatch(1)
        runCatching {
            outgoing?.send(Message.obtain(null, PowPsiphonIpc.MSG_STOP).apply {
                replyTo = incoming
            })
        }
        runCatching { stoppedLatch.await(STOP_ACK_MS, TimeUnit.MILLISECONDS) }
    }

    private fun stopPsiphon() {
        sessionActive = false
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
            PowPsiphonIpc.MSG_CONNECTED -> if (sessionActive) connectedLatch.countDown()
            PowPsiphonIpc.MSG_EXITING -> {
                if (sessionActive) {
                    exited.set(true)
                    connectedLatch.countDown()
                }
            }
            PowPsiphonIpc.MSG_SOCKS_PORT -> {
                if (message.arg1 > 0) socksPort = message.arg1
            }
            PowPsiphonIpc.MSG_SERVER_REGION ->
                serverRegion = message.data.getString(PowPsiphonIpc.KEY_REGION)
            PowPsiphonIpc.MSG_DIAGNOSTIC -> {
                val text = message.data.getString(PowPsiphonIpc.KEY_MESSAGE).orEmpty()
                // Keep only the notice kind for error reporting; raw
                // diagnostics can carry server details. The selected
                // tunnel protocol is safe and needed in the log.
                if (text.isNotBlank()) {
                    val kind = text.substringBefore(':').take(60)
                    // Transient while the tunnel re-establishes
                    // after TUN up; not the stuck point.
                    if (!(kind == "LocalProxyError" && activeProtocol != null)) {
                        lastDiagnostic = kind
                    }
                    // The Android library (PsiphonTunnel.java
                    // handlePsiphonNotice) forwards diagnostic notices as
                    // "NoticeType: {data-json}" — NOT as JSON with a
                    // noticeType field. Parsing only the JSON form
                    // made every connected protocol "unknown" and
                    // suppressed every core notice line on device
                    // (2026-12-19). The
                    // data payload carries "protocol" and "region"
                    // (psiphon/notice.go noticeWithDialParameters).
                    // ConnectingServer is only an attempt; the
                    // authoritative connected protocol comes from
                    // ConnectedServer / ActiveTunnel. The old
                    // last-protocol-wins parse misattributed attempts
                    // as the connected protocol (2026-12-19 log).
                    val noticeType = NOTICE_PREFIX_REGEX.find(text)
                        ?.groupValues?.getOrNull(1)
                        ?: NOTICE_TYPE_REGEX.find(text)
                            ?.groupValues?.getOrNull(1)
                    val proto = PROTOCOL_REGEX.find(text)?.groupValues?.getOrNull(1)
                    // Diagnostic log: surface the core's own notices
                    // so dial attempts and errors are visible in the
                    // app log instead of a silent wait (2026-12-19).
                    // Sanitized:
                    // notice type + protocol + region only — never
                    // server IPs, hosts or raw notice JSON.
                    // Purely informational notices are log noise
                    // (ClientUpgradeAvailable etc., 2026-12-23 log).
                    // ConnectingServer is summarized below, never a
                    // core-notice line of its own; LocalProxyError
                    // after a tunnel is active is the re-establish
                    // notice, not a fresh error line.
                    if (noticeType != null &&
                        noticeType != "ConnectingServer" &&
                        !(noticeType == "LocalProxyError" &&
                            activeProtocol != null) &&
                        noticeType !in setOf(
                            "Info", "Homepage", "ClientUpgradeAvailable",
                            "ServerTimestamp", "ActiveAuthorizationIDs",
                            "TrafficRateLimits", "BuildInfo", "SessionId",
                            "NetworkID", "AvailableEgressRegions",
                            "CandidateServers", "Tunnels",
                            "TotalBytesTransferred", "ClientRegion",
                            "ConnectedServerRegion", "SkipServerEntry",
                            "ListeningSocksProxyPort",
                            "ListeningHttpProxyPort",
                            "ApplicationParameters", "RequestedTactics",
                            "RequestingTactics", "Warning",
                        )) {
                        val region = REGION_REGEX.find(text)
                            ?.groupValues?.getOrNull(1)
                        // never raw notice JSON
                        val line = "$label core notice: $noticeType" +
                            (proto?.let { " protocol=$it" } ?: "") +
                            (region?.let { " region=$it" } ?: "")
                        val firstTime = synchronized(emittedNoticeLines) {
                            emittedNoticeLines.add(line)
                        }
                        if (firstTime && line != lastNoticeLine) {
                            lastNoticeLine = line
                            EngineProgress.emit(name, line)
                        }
                    }
                    if (proto != null) {
                        when (noticeType) {
                            "ActiveTunnel" -> {
                                val attempts = synchronized(attemptCounts) {
                                    val text = attemptCounts.entries
                                        .sortedBy { it.key }
                                        .joinToString(",") {
                                            "${it.key}x${it.value}"
                                        }
                                    attemptCounts.clear()
                                    text
                                }
                                val suffix = if (attempts.isEmpty()) ""
                                    else " attempts=$attempts"
                                if (proto != activeProtocol) {
                                    activeProtocol = proto
                                    EngineProgress.emit(
                                        name,
                                        "$label protocol connected: $proto$suffix",
                                    )
                                } else if (attempts.isNotEmpty()) {
                                    EngineProgress.emit(
                                        name,
                                        "$label protocol reconnected: $proto$suffix",
                                    )
                                }
                                attemptSummaryEmitted = false
                            }
                            "ConnectingServer" -> {
                                attemptProtocol = proto
                                synchronized(attemptCounts) {
                                    attemptCounts[proto] =
                                        (attemptCounts[proto] ?: 0) + 1
                                }
                                if (!attemptSummaryEmitted) {
                                    attemptSummaryEmitted = true
                                    EngineProgress.emit(
                                        name,
                                        "$label protocol attempts summarized " +
                                            "(counts on connect)",
                                    )
                                }
                            }
                        }
                    }
                }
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
                // Kill Switch sealed/connecting TUN disallows our
                // package: Psiphon dials already bypass it, and a
                // protect() false on an excluded uid must not fail
                // the dial (3.0.24 KS-on Auto: PoW never won).
                service.ownPackageDisallowed -> true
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
        // 90s: up to 4 scan routes x realistic per-route floor; the old
        // 45s cap starved the last route to ~5s on device (2026-12-19).
        const val OUTER_BUDGET_MS = 90_000L
        const val STOP_ACK_MS = 3_000L
        const val PROCESS_DEATH_WAIT_MS = 1_200L
        const val BIND_ATTEMPTS = 8
        const val BIND_WAIT_MS = 6_000L
        const val BIND_BACKOFF_MS = 1_000L

        // Behind-WARP ladder from the current app: light direct
        // protocols first, fronted meek (TCP only, SOCKS-chainable)
        // as fallback. QUIC cannot ride the SOCKS upstream.
        // Single native Psiphon selection, exactly the original
        // app (device log 2026-12-21 evening: "strategy order
        // (behind WARP): native Psiphon protocol selection",
        // connected in ~5s with 50 concurrent candidates). The old
        // sequential direct-then-fronted ladder restarted the core
        // and limited protocols/workers (6 workers, 16 candidates),
        // which is why our inner hop took far longer. All
        // SOCKS-chainable protocols compete at once; QUIC cannot
        // ride the SOCKS upstream and stays out.
        // Fast protocols first (2026-12-23 device log: PoW won Auto
        // US but ping 1399ms and the post-TUN re-establish took
        // 9415ms re-dialling every protocol including meek). Meek
        // is HTTP polling and adds latency; with it in the first
        // race a slow meek server can win and every TUN-triggered
        // re-establish re-races it. Stage 1 offers only the
        // low-latency protocols; stage 2 (fresh process) restores
        // the full set so reachability never regresses.
        val STRATEGIES = listOf(
            Strategy(
                label = "fast protocols through WARP",
                timeoutMs = 30_000,
                protocols = listOf(
                    "SSH", "OSSH", "TLS-OSSH", "SHADOWSOCKS-OSSH",
                ),
                // Original chain values: a wider race shares one
                // MASQUE/H2 session and inflates latency/throughput.
                workerPool = 6,
                candidateCount = 16,
                disableTactics = true,
                networkLatencyMultiplier = 1.0,
            ),
            Strategy(
                label = "native selection through WARP",
                timeoutMs = 45_000,
                protocols = listOf(
                    "SSH", "OSSH", "TLS-OSSH", "SHADOWSOCKS-OSSH",
                    "UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH",
                    "UNFRONTED-MEEK-SESSION-TICKET-OSSH",
                    "FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH",
                ),
                workerPool = 50,
                candidateCount = 50,
            ),
        )

        val PROTOCOL_REGEX = Regex("\"protocol\"\\s*:\\s*\"([A-Z0-9-]+)\"")
        val NOTICE_TYPE_REGEX = Regex("\"noticeType\"\\s*:\\s*\"([A-Za-z]+)\"")
        // Real diagnostic format: "ConnectedServer: {\"protocol\":...}"
        val NOTICE_PREFIX_REGEX = Regex("^([A-Za-z][A-Za-z0-9]*):\\s*\\{")
        val REGION_REGEX = Regex("\"region\"\\s*:\\s*\"([A-Z]{2})\"")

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
