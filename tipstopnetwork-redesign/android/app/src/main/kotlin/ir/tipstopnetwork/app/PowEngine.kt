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
 * Psiphon engines, three modes on one IPC/core:
 *  - TIP PoW: Psiphon chained over the WARP/MASQUE outer leg, exactly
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
 *
 * Prototype modes (Armin, 2026-12-19; manual-only, never in Auto
 * until device speed/stability is proven):
 *  - TIP Front: Psiphon DIRECT (no WARP upstream), official
 *    FRONTED-MEEK-OSSH / FRONTED-MEEK-HTTP-OSSH only. This is the
 *    stock core's domain fronting, NOT the custom Akamai/Fastly
 *    FRONTED-MEEK-CDN-OSSH + edge-IP scanner model.
 *  - TIP Conduit: inproxy CLIENT (Conduit itself is the volunteer
 *    proxy side): InproxyEnabled/InproxyAllowClient on, only
 *    INPROXY-WEBRTC-* protocols, no WARP. Broker matching depends
 *    on tactics/compartment IDs the core obtains; if no volunteer
 *    is matched the start times out honestly, never fake-connected.
 *  - TIP Front CDN: the Akamai/Fastly-style CDN-fronting model
 *    Armin tested before (fast on his network): only
 *    FRONTED-MEEK-CDN-* protocols, no WARP. The stock pinned core
 *    (psiphontunnel-2.0.44) has NO such protocol/config keys at all
 *    (verified in its libgojni.so strings, 2026-12-19), so this
 *    prototype APK builds the GPL-3.0 community core
 *    shirokhorshid/psiphon-tunnel-core at a pinned commit in CI.
 *    Edge IP/SNI selection is the core's built-in live CDN scan
 *    (FrontedMeekCDNScanUseBuiltInSpec): no public edge IP or SNI
 *    is hardcoded in this app, because public pairs burn fast.
 * Both disallow our own package from the TUN (the PoW DNS-loop
 * lesson) and log protocol/region/connect time for device judging.
 */
class PowEngine(
    private val context: Context,
    private val outer: DirectEngine?,
    private val mode: Mode = Mode.POW,
) : NativeEngine {
    enum class Mode { POW, FRONT, CONDUIT, FRONT_CDN }

    override val name: String = when (mode) {
        Mode.POW -> "tip_pow"
        Mode.FRONT -> "tip_front"
        Mode.CONDUIT -> "tip_conduit"
        Mode.FRONT_CDN -> "tip_front_cdn"
    }

    private val label: String = when (mode) {
        Mode.POW -> "TIP PoW"
        Mode.FRONT -> "TIP Front (prototype)"
        Mode.CONDUIT -> "TIP Conduit (prototype)"
        Mode.FRONT_CDN -> "TIP Front CDN (prototype)"
    }

    @Volatile private var lock: String? = null
    @Volatile private var running: Boolean = false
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
        if (mode != Mode.POW) return prototypeScan(cancelled)
        val result = outer!!.scan(lock, timeoutMs, cancelled)
        return result + mapOf(
            "engine" to name,
            "detail" to "outer WARP clean scan; Psiphon egress ${lock ?: "auto"}",
        )
    }

    /**
     * Honest inventory scan for the prototype engines: the bundled
     * server-entry asset is the candidate pool (the core picks and
     * proves a server in start/probeTraffic). No fake per-server
     * probing is claimed here.
     */
    private fun prototypeScan(cancelled: () -> Boolean): Map<String, Any?> {
        if (cancelled()) throw EngineException("CANCELLED", "$label scan cancelled")
        val entries = runCatching {
            context.assets.open(PowPsiphonIpc.ASSET_SERVER_ENTRIES)
                .bufferedReader().useLines { lines ->
                    lines.count { it.isNotBlank() }
                }
        }.getOrDefault(0)
        val protocols = prototypeStrategy().protocols.joinToString(",")
        val detail = if (entries > 0) {
            "prototype inventory: $entries bundled Psiphon server entries; " +
                "protocols=$protocols; egress=${lock ?: "auto"}; " +
                (if (mode == Mode.FRONT_CDN) {
                    "edge IP/SNI chosen by core built-in live CDN scan; "
                } else {
                    ""
                }) +
                "connection proof happens in start/probe"
        } else {
            "prototype inventory: server_entries.txt asset missing/empty"
        }
        EngineProgress.emit(name, "$label scan: $detail")
        return mapOf(
            "checked" to entries,
            "total" to entries,
            "accepted" to entries,
            "selected" to protocols,
            "engine" to name,
            "detail" to detail,
        )
    }

    private fun prototypeStrategy(): Strategy = when (mode) {
        Mode.FRONT -> Strategy(
            label = "fronted-meek direct (prototype)",
            timeoutMs = 90_000,
            protocols = listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH"),
            workerPool = 12,
            candidateCount = 24,
        )
        Mode.CONDUIT -> Strategy(
            label = "inproxy-webrtc client (prototype)",
            timeoutMs = 120_000,
            protocols = listOf(
                "INPROXY-WEBRTC-OSSH",
                "INPROXY-WEBRTC-SSH",
                "INPROXY-WEBRTC-TLS-OSSH",
                "INPROXY-WEBRTC-QUIC-OSSH",
            ),
            workerPool = 8,
            candidateCount = 16,
        )
        Mode.FRONT_CDN -> Strategy(
            label = "fronted-meek-cdn direct (prototype)",
            // The core's built-in edge scan walks a large candidate
            // corpus live; give it a longer honest budget.
            timeoutMs = 180_000,
            protocols = listOf(
                "FRONTED-MEEK-CDN-OSSH",
                "FRONTED-MEEK-CDN-HTTP-OSSH",
                "FRONTED-MEEK-CDN-QUIC-OSSH",
            ),
            workerPool = 24,
            candidateCount = 24,
        )
        Mode.POW -> STRATEGIES.first()
    }

    // ------------------------------------------------------------------
    // start — outer WARP leg, then Psiphon inner hop
    // ------------------------------------------------------------------

    override fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean) {
        if (running && socksListening(socksPort)) return
        val deadline = System.currentTimeMillis() + timeoutMs
        fun remaining(): Long = deadline - System.currentTimeMillis()
        connectStartedAtMs = System.currentTimeMillis()
        connectElapsedMs = 0
        activeProtocol = null
        attemptProtocol = null

        if (mode != Mode.POW) {
            // Prototype engines dial Psiphon directly: no WARP outer
            // leg, no UpstreamProxyURL. One honest strategy each.
            // Device log 2026-12-19: the pinned core dialed (and
            // connected) protocols OUTSIDE LimitTunnelProtocols
            // (Front won QUIC-OSSH, Conduit won OSSH), so the limit
            // alone is not proof. A connection is accepted only when
            // the authoritative ConnectedServer/ActiveTunnel protocol
            // is in the allowed family; wrong-protocol tunnels are
            // torn down and retried within the budget, never reported
            // as connected.
            val strategy = prototypeStrategy()
            EngineProgress.emit(
                name,
                "$label start: protocols=${strategy.protocols.joinToString(",")} " +
                    "egress=${lock ?: "auto"} budgetMs=${minOf(remaining(), strategy.timeoutMs)}",
            )
            var lastError = "Psiphon did not connect"
            var attempt = 0
            while (attempt < PROTOTYPE_ATTEMPTS && remaining() > 5_000) {
                attempt++
                if (cancelled()) throw EngineException("CANCELLED", "$label start cancelled")
                activeProtocol = null
                attemptProtocol = null
                try {
                    startPsiphon(
                        strategy, null,
                        minOf(remaining(), strategy.timeoutMs), cancelled,
                    )
                    val proto = activeProtocol
                    if (proto == null || proto !in strategy.protocols) {
                        throw EngineException(
                            "WRONG_PROTOCOL",
                            "core connected with protocol=${proto ?: "unknown"} " +
                                "outside allowed ${strategy.protocols.joinToString(",")}",
                        )
                    }
                    running = true
                    connectElapsedMs = System.currentTimeMillis() - connectStartedAtMs
                    EngineProgress.emit(
                        name,
                        "$label core connected: protocol=$proto " +
                            "region=${serverRegion ?: "unknown"} " +
                            "connectMs=$connectElapsedMs socksPort=$socksPort " +
                            "attempt=$attempt",
                    )
                    return
                } catch (e: EngineException) {
                    // Stop only the tunnel, KEEP the service binding:
                    // unbinding kills the ":uacpow" process and the
                    // next attempt then dies on bind refused while
                    // Android restarts it (device 2026-12-19 21:44:
                    // attempt 3 bind refused for both Front CDN and
                    // Conduit). The same bound service accepts a
                    // fresh MSG_START with a new config.
                    stopTunnelOnly()
                    if (e.code == "CANCELLED") throw e
                    lastError = e.message ?: "failed"
                    EngineProgress.emit(
                        name,
                        "$label attempt $attempt/$PROTOTYPE_ATTEMPTS rejected: $lastError",
                    )
                    if (e.code != "WRONG_PROTOCOL") break
                }
            }
            stopPsiphon()
            // A bind failure is a local process-lifecycle verdict,
            // never evidence about edges or broker matching.
            val hint = if (lastError.contains("could not bind")) {
                " (local Psiphon service bind failed; no edge/broker verdict)"
            } else if (mode == Mode.CONDUIT) {
                " (inproxy broker may not have matched a volunteer " +
                    "for this config/network, or WebRTC/NAT failed)"
            } else if (mode == Mode.FRONT_CDN) {
                " (built-in CDN edge scan found no live Akamai/Fastly " +
                    "edge+SNI pair on this network, or pairs are burned)"
            } else {
                " (fronted-meek CDN path may be blocked/throttled " +
                    "on this network)"
            }
            throw EngineException(
                "START_FAILED",
                "$label failed: $lastError$hint" +
                    if (lastDiagnostic.isBlank()) "" else " [diag: $lastDiagnostic]",
            )
        }

        // Outer leg: reuse the shared core if Direct already raised it
        // in the Auto race; otherwise start it with the scan winner.
        outer!!.acquire(name, selected, minOf(remaining(), OUTER_BUDGET_MS), cancelled)
        try {
            val outerPort = outer!!.socksPortValue()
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
                    connectElapsedMs = System.currentTimeMillis() - connectStartedAtMs
                    return
                } catch (e: EngineException) {
                    if (e.code == "CANCELLED") throw e
                    lastError = "${strategy.label}: ${e.message ?: "failed"}" +
                        if (lastDiagnostic.isBlank()) "" else " [diag: $lastDiagnostic]"
                    stopTunnelOnly()
                }
            }
            stopPsiphon()
            throw EngineException(
                "START_FAILED",
                "TIP PoW Psiphon inner hop failed: $lastError" +
                    if (lastDiagnostic.isBlank()) "" else " (last: $lastDiagnostic)",
            )
        } catch (e: EngineException) {
            if (!running) outer!!.release(name)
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
        outerPort: Int?,
        budgetMs: Long,
        cancelled: () -> Boolean,
    ) {
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val dataDir = File(
            context.filesDir,
            when (mode) {
                Mode.POW -> "pow-psiphon"
                Mode.FRONT -> "front-psiphon"
                Mode.CONDUIT -> "conduit-psiphon"
                Mode.FRONT_CDN -> "front-cdn-psiphon"
            },
        ).apply { mkdirs() }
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
                if (mode != Mode.POW) {
                    // Wait briefly for the authoritative
                    // ConnectedServer/ActiveTunnel notice so the
                    // caller can enforce the protocol family.
                    val protoDeadline = System.currentTimeMillis() + PROTOCOL_WAIT_MS
                    while (activeProtocol == null &&
                        System.currentTimeMillis() < protoDeadline
                    ) {
                        if (cancelled()) {
                            throw EngineException("CANCELLED", "pow start cancelled")
                        }
                        Thread.sleep(50)
                    }
                }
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
        outerPort: Int?,
        socksPort: Int,
        dataDirectory: String,
    ): String = JSONObject().apply {
        put("PropagationChannelId", "FFFFFFFFFFFFFFFF")
        put("SponsorId", "1111111111111111")
        put("EgressRegion", lock ?: "")
        put("EstablishTunnelTimeoutSeconds", (strategy.timeoutMs / 1000).toInt())
        put("DataDirectory", dataDirectory)
        put("ClientVersion", "1")
        // Prototype modes pin the single strongest family member via
        // TunnelProtocol as well: on device (2026-12-19) the pinned
        // core dialed outside LimitTunnelProtocols, so every
        // documented constraint is applied and the connected
        // protocol is still enforced by the caller.
        put(
            "TunnelProtocol",
            if (mode == Mode.POW) "" else strategy.protocols.first(),
        )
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
        // PoW chains through the WARP outer SOCKS; the prototype
        // engines dial directly and must carry NO upstream proxy.
        if (outerPort != null) {
            put("UpstreamProxyURL", "socks5://127.0.0.1:$outerPort")
        }
        // TIP Front CDN only: enable the core's built-in live edge
        // scan (Akamai/Fastly/... candidate sets baked into the
        // custom core). No edge IP/SNI is hardcoded here; public
        // pairs burn, so selection must stay live on-device.
        if (mode == Mode.FRONT_CDN) {
            put("FrontedMeekCDNScanUseBuiltInSpec", true)
            put("FrontedMeekDialOverridesProbability", 1.0)
        }
        // Inproxy client only for TIP Conduit; off everywhere else.
        put("InproxyEnabled", mode == Mode.CONDUIT)
        put("InproxyAllowClient", mode == Mode.CONDUIT)
        put("InproxyEnableProxy", false)
        put("EstablishTunnelServerAffinityGracePeriodMilliseconds", 1_500)
        put("LimitTunnelProtocols", JSONArray(strategy.protocols))
        if (mode == Mode.POW) {
            put("InitialLimitTunnelProtocols", JSONArray(strategy.protocols))
            put("InitialLimitTunnelProtocolsCandidateCount", strategy.candidateCount)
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
        // Prototype engines always measure fresh: a cached trace
        // would report a fake ~1ms ping (Clean IP lesson).
        val trace = fetchTrace(
            timeoutMs, cancelled, "TRAFFIC_FAILED", fresh = mode != Mode.POW,
        )
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED",
                "trace response through $label SOCKS carried no ip= line",
            )
        }
        lastPingMs = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
        ConnectionState.updateProof(context, trace["ip"], trace["loc"], lastPingMs)
        if (mode != Mode.POW) {
            EngineProgress.emit(
                name,
                "$label probe: pingMs=$lastPingMs exit=${trace["loc"] ?: "unknown"} " +
                    "protocol=${activeProtocol ?: "unknown"} connectMs=$connectElapsedMs",
            )
        }
        return lastPingMs
    }

    override fun probeThroughTun(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.nanoTime()
        val trace = try {
            SocksTrace.fetch(
                socksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", label,
                domainConnect = true,
            )
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException(
                "TRAFFIC_FAILED",
                "post-TUN domain proof through $label SOCKS failed: " +
                    "${e.javaClass.simpleName}: ${e.message}",
            )
        }
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED",
                "post-TUN domain proof through $label SOCKS carried no ip=",
            )
        }
        val ms = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
        EngineProgress.emit(
            name,
            "$label post-TUN domain proof ok pingMs=$ms " +
                "exit=${trace["loc"] ?: "unknown"} protocol=${activeProtocol ?: "unknown"}",
        )
        return ms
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
        // PoW used to rely on the Direct outer leg having started
        // TipsVpnService; the prototype engines have no outer leg
        // and died with "TipsVpnService is not running" on device
        // (2026-12-19). Start it the same way Geph/Tor/Clean do.
        val service = ensureVpnService(timeoutMs, cancelled)
        if (mode == Mode.POW) {
            service.startTun(mtu, dns, socksPort)
            outer!!.markTunOwner(name)
        } else {
            // Prototype engines: our own package stays OUT of the TUN
            // so Psiphon core sockets (incl. its DNS resolver) can
            // never loop back into its own SOCKS — the suspected
            // Auto/PoW "probe passes, apps don't open" cause.
            // Front is TCP meek polling: block UDP so apps fall back
            // to TCP fast instead of stalling on SOCKS UDP. Conduit
            // relays UDP over WebRTC, so UDP stays allowed there.
            service.startTun(
                mtu, dns, socksPort,
                disallowOwnPackage = true,
                udpBlocked = mode == Mode.FRONT || mode == Mode.FRONT_CDN,
            )
            EngineProgress.emit(
                name,
                "$label TUN up: socksPort=$socksPort disallowOwnPackage=true " +
                    "udpBlocked=${mode == Mode.FRONT || mode == Mode.FRONT_CDN} protocol=${activeProtocol ?: "unknown"} " +
                    "exit=${lastExitCountry ?: "unknown"} pingMs=$lastPingMs " +
                    "connectMs=$connectElapsedMs",
            )
        }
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
        traceCache = null
        stopPsiphon()
        // Release the shared outer core last; if Direct won the race
        // and owns the TUN/core, its claim keeps everything up.
        outer?.release(name)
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
                // tunnel protocol is safe and needed to judge the
                // prototype engines on device.
                if (text.isNotBlank()) {
                    lastDiagnostic = text.substringBefore(':').take(60)
                    // The Android library (PsiphonTunnel.java
                    // handlePsiphonNotice, pinned shirokhorshid core
                    // 520f37c) forwards diagnostic notices as
                    // "NoticeType: {data-json}" — NOT as JSON with a
                    // noticeType field. Parsing only the JSON form
                    // made every connected protocol "unknown" and
                    // suppressed every core notice line on device
                    // (2026-12-19 21:44 Front CDN + Conduit). The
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
                    // Diagnostic log for the prototype engines
                    // (Front / Conduit / Front CDN): surface the
                    // core's own notices so the Akamai/Fastly edge
                    // scan, dial attempts, broker pairing and
                    // errors are visible in the app log instead of
                    // a silent 180s wait (2026-12-19). Sanitized:
                    // notice type + protocol + region only — never
                    // server IPs, hosts or raw notice JSON.
                    if (mode != Mode.POW && noticeType != null) {
                        val region = REGION_REGEX.find(text)
                            ?.groupValues?.getOrNull(1)
                        val line = "$label core notice: $noticeType" +
                            (proto?.let { " protocol=$it" } ?: "") +
                            (region?.let { " region=$it" } ?: "")
                        if (line != lastNoticeLine) {
                            lastNoticeLine = line
                            EngineProgress.emit(name, line)
                        }
                    }
                    if (proto != null) {
                        when (noticeType) {
                            "ConnectedServer", "ActiveTunnel" -> {
                                if (proto != activeProtocol) {
                                    activeProtocol = proto
                                    if (mode != Mode.POW) {
                                        EngineProgress.emit(
                                            name,
                                            "$label protocol connected: $proto",
                                        )
                                    }
                                }
                            }
                            "ConnectingServer" -> {
                                if (proto != attemptProtocol) {
                                    attemptProtocol = proto
                                    if (mode != Mode.POW) {
                                        EngineProgress.emit(
                                            name,
                                            "$label protocol attempt: $proto",
                                        )
                                    }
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
        const val BIND_ATTEMPTS = 8
        const val BIND_WAIT_MS = 6_000L
        const val BIND_BACKOFF_MS = 1_000L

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

        const val PROTOTYPE_ATTEMPTS = 6
        const val PROTOCOL_WAIT_MS = 5_000L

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
