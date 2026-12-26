package ir.tipstopnetwork.app

import android.content.Context
import android.content.Intent
import com.tipstopnetwork.app.engine.direct.DirectNative
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.security.MessageDigest

/**
 * TIP Direct (MASQUE/WARP) engine — real core wiring.
 * Restored as a selectable engine 2026-12-20 (Armin: clean-version
 * decision revoked, all original engines return). Also the shared
 * outer leg under TIP PoW / Clean IP (ownership-counted).
 *
 * scan: 48 candidates over 162.159.198.0/24 probed in parallel with a
 * TLS handshake (SNI chatgpt.com); fastest accepted wins and is passed
 * to the core as direct_preferred_peer — never forced_peer.
 *
 * start: attaches the native core (libDirect.so + libdirect_jni.so,
 * AGPL-3.0-only, Floxu1 — see NOTICE.md) to TipsVpnService so core
 * sockets are protect()ed out of the TUN, starts it on a worker thread
 * with the same config shape as the current app's DirectWireGuard, and
 * waits until isReady() AND its local SOCKS actually listens.
 * If the .so files are not packaged, start fails honestly with
 * START_FAILED and the real load error — no fake tunnel.
 *
 * probeTraffic / proveExit: a real HTTPS request to
 * https://one.one.one.one/cdn-cgi/trace through THIS engine's own
 * SOCKS only. (Plain http://1.1.1.1/cdn-cgi/trace answers 301 to the
 * https URL — the 2026-12-16 device-test failure — so go straight to
 * the canonical https endpoint, TLS-verified, no redirect chasing.)
 * Unknown country is returned as-is; the orchestrator judges locks.
 *
 * startTun: TipsVpnService establishes the TUN and forwards it with
 * hev-socks5-tunnel into this engine's SOCKS.
 */
class DirectEngine(private val context: Context) : NativeEngine {
    override val name: String = "tip_direct"

    @Volatile private var selectedPeer: String? = null
    @Volatile private var worker: Thread? = null
    @Volatile private var socksPort: Int = -1
    @Volatile private var running: Boolean = false
    @Volatile private var lastPingMs: Int = 0
    @Volatile private var lastExitIp: String? = null
    @Volatile private var lastExitCountry: String? = null
    @Volatile private var selectedSni: String = "npmjs.com"
    @Volatile private var acceptedRoutes: List<Pair<String, String>> = emptyList()
    @Volatile private var traceCache: Pair<Long, Map<String, String>>? = null
    // Fresh-route memory (Armin 2026-12-21 04:20, PoW): peers whose
    // MASQUE route just died are excluded from the next scan/route
    // list, and every rescan rotates the candidate pool + SNI order
    // so a retry is genuinely fresh endpoints, not the same dead
    // routes in the same order timing out one by one.
    private val failedPeers = mutableSetOf<String>()
    @Volatile private var scanRound = 0
    // Auto races Direct/CleanIP/PoW over this one core; each used
    // to run its own 288-candidate scan and clobber the shared
    // route list (device 2026-12-21). One fresh scan serves all.
    @Volatile private var scanCache: Pair<Long, Map<String, Any?>>? = null

    // Shared outer core: TIP Direct uses it directly, TIP PoW chains
    // Psiphon over it. In Auto both race; ownership counting keeps the
    // loser's stop() from killing the winner's core/TUN.
    private val owners = mutableSetOf<String>()
    @Volatile private var tunOwner: String? = null
    // Warm outer-leg grace (3.0.44): a BEST country switch stops
    // the winner and immediately re-races; killing the MASQUE
    // core there forced a 12-16s rebuild on device 2026-12-25
    // even though the same outer leg could carry the next
    // country. The core now stays warm briefly after the last
    // owner leaves (TUN is already down) and is reused by the
    // next acquire, or stopped when the grace expires.
    @Volatile private var warmGeneration = 0

    /** Local SOCKS port of the running outer core, or -1. */
    fun socksPortValue(): Int = if (running) socksPort else -1

    fun isCoreRunning(): Boolean = running && worker?.isAlive == true

    /** Record which engine owns the TUN so only its stop tears it down. */
    fun markTunOwner(owner: String) { tunOwner = owner }

    // ------------------------------------------------------------------
    // scan (unchanged, real)
    // ------------------------------------------------------------------

    override fun scan(lock: String?, timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        scanCache?.let { (at, result) ->
            if (System.currentTimeMillis() - at < 30_000 &&
                acceptedRoutes.isNotEmpty()
            ) {
                EngineProgress.emit(name, "MASQUE edge scan reused (fresh)")
                return result
            }
        }
        // Wide MASQUE edge scan, adapted from the original app's
        // Cloudflare edge discovery (AGPL-3.0, Floxu1 — see
        // NOTICE.md): hundreds of candidates sampled across the
        // WARP edge subnets instead of 48 addresses in one /24,
        // subnet-diverse selection, and the finalists re-probed
        // for a 3-sample median RTT before ranking. The old
        // 48-in-one-subnet scan is why PoW routes kept dying
        // together on device (2026-12-20): one filtered subnet
        // killed every route. Remembered healthy route first;
        // user-selected SNI (SNI Scanner) leads the SNI priority.
        val remembered = rememberedRoute()
        val subnets = listOf(192, 193, 194, 195, 196, 197, 198, 199, 204, 205)
        val pool = mutableListOf<String>()
        for (round in 0 until 29) {
            for (subnet in subnets) {
                // Deterministic spread inside each /24, different
                // host offsets per round so sampling covers the
                // subnet instead of clustering on low addresses.
                val host = 2 + ((round * 37 + subnet * 11) % 250)
                pool.add("162.159.$subnet.$host")
            }
        }
        val scanRoundNow = scanRound++
        val rotated = if (pool.isEmpty()) pool else {
            val shift = (scanRoundNow * 97) % pool.size
            pool.drop(shift) + pool.take(shift)
        }
        val freshPool = rotated.filter { "$it:443" !in failedPeers }
        val candidates = (listOfNotNull(remembered?.first)
            .filter { "$it:443" !in failedPeers } +
            freshPool.ifEmpty { rotated })
            .distinct().take(288)
        val storedSni = EngineSettings.powSni(context)
        val sniBase = listOfNotNull(
            storedSni, remembered?.second, "npmjs.com", "chatgpt.com", "chess.com",
        ).distinct()
        // Rotate SNI lead on rescans: if one SNI is filtered on this
        // network, the fresh scan must not lead with it again.
        val sniPriority = if (scanRoundNow == 0 || sniBase.size < 2) sniBase else {
            val shift = scanRoundNow % sniBase.size
            sniBase.drop(shift) + sniBase.take(shift)
        }
        val accepted = mutableListOf<Triple<String, Long, String>>()
        var checked = 0
        // Early-exit race (original app, device log 2026-12-21
        // evening: outer ready ~6s, only 4/300 checked, winner
        // proven 3/3 samples median 412ms). Probing all 288
        // candidates before starting cost 13.2s on the same phone,
        // then the core re-scanned for 39s. Now candidates race in
        // parallel and the first candidate that passes a 3-sample
        // verification wins immediately; the rest of the pool is
        // never waited on. Fallback routes are the other accepted
        // candidates already seen when the winner proves.
        var earlyWinner: Triple<String, Long, String>? = null
        val verifyTried = mutableSetOf<String>()
        val scanDeadline = System.currentTimeMillis() + timeoutMs
        fun probe(ip: String, sni: String, budgetMs: Int): Long? {
            if (cancelled()) return null
            val t0 = System.nanoTime()
            return try {
                val socket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
                socket.use {
                    it.connect(InetSocketAddress(ip, 443), budgetMs)
                    val params: SSLParameters = it.sslParameters
                    params.serverNames = listOf(SNIHostName(sni))
                    it.sslParameters = params
                    it.soTimeout = budgetMs
                    it.startHandshake()
                }
                (System.nanoTime() - t0) / 1_000_000
            } catch (_: Exception) {
                null
            }
        }
        for ((sniIndex, sni) in sniPriority.withIndex()) {
            if (accepted.size >= 12 && sniIndex > 0) break
            if (System.currentTimeMillis() > scanDeadline) break
            val targets = if (sniIndex == 0) candidates
                else candidates.filter { ip -> accepted.none { it.first == ip } }
            if (targets.isEmpty()) break
            val exec = Executors.newFixedThreadPool(32)
            try {
                val completion = ExecutorCompletionService<Triple<String, Long, String>?>(exec)
                for (ip in targets) {
                    completion.submit(Callable<Triple<String, Long, String>?> {
                        probe(ip, sni, 1_200)?.let { Triple(ip, it, sni) }
                    })
                }
                var remaining = targets.size
                while (remaining > 0 && (earlyWinner == null || (accepted.size < 6 && checked < 96))) {
                    if (cancelled()) throw EngineException("CANCELLED", "direct scan cancelled")
                    val left = scanDeadline - System.currentTimeMillis()
                    if (left <= 0) break
                    val f = completion.poll(left, TimeUnit.MILLISECONDS) ?: break
                    remaining--
                    if (sniIndex == 0) checked = minOf(checked + 1, candidates.size)
                    val r = try { f.get() } catch (_: Exception) { null }
                    if (r != null) {
                        accepted.add(r)
                        // Verify the fastest unverified accepted
                        // candidate with two more samples (3/3).
                        val cand = if (earlyWinner != null) null else accepted
                            .filter { it.first !in verifyTried }
                            .minByOrNull { it.second }
                        if (cand != null) {
                            verifyTried.add(cand.first)
                            val samples = mutableListOf(cand.second)
                            repeat(2) {
                                probe(cand.first, cand.third, 1_200)
                                    ?.let { samples.add(it) }
                            }
                            if (samples.size == 3) {
                                val median = samples.sorted()[1]
                                earlyWinner = Triple(cand.first, median, cand.third)
                                EngineProgress.emit(
                                    name,
                                    "MASQUE early winner ${cand.first}:443 " +
                                        "sni=${cand.third} 3/3 samples " +
                                        "median=${median}ms checked=$checked/" +
                                        "${candidates.size}",
                                )
                            }
                        }
                    }
                }
            } finally {
                exec.shutdownNow()
            }
            if (earlyWinner != null) break
        }
        // 3-sample median RTT for the finalists: one lucky fast
        // handshake must not outrank a consistently fast edge.
        val finalists = accepted
            .sortedBy { it.second }
            .distinctBy { it.first }
            .take(12)
        val ranked = if (earlyWinner != null) {
            listOf(earlyWinner!!) + finalists.filter { it.first != earlyWinner!!.first }
        } else finalists.map { cand ->
            val samples = mutableListOf(cand.second)
            repeat(2) {
                if (System.currentTimeMillis() < scanDeadline) {
                    probe(cand.first, cand.third, 1_800)?.let { samples.add(it) }
                }
            }
            val median = samples.sorted()[samples.size / 2]
            Triple(cand.first, median, cand.third)
        }.sortedWith(compareBy(
            { if (remembered != null && it.first == remembered.first) 0 else 1 },
            { it.second },
            { sniPriority.indexOf(it.third) },
        ))
        // Subnet diversity for the route list: interleave ranked
        // peers so consecutive routes never share a /24.
        val diverse = mutableListOf<Triple<String, Long, String>>()
        val bySubnet = ranked.groupBy { it.first.substringBeforeLast(".") }
            .values.map { it.toMutableList() }
        var round = 0
        while (diverse.size < ranked.size) {
            var added = false
            for (bucket in bySubnet) {
                if (round < bucket.size) {
                    diverse.add(bucket[round]); added = true
                }
            }
            if (!added) break
            round++
        }
        val winner = diverse.firstOrNull()
        selectedPeer = winner?.let { "${it.first}:443" }
        selectedSni = winner?.third ?: remembered?.second ?: "npmjs.com"
        acceptedRoutes = diverse.map { "${it.first}:443" to it.third }
        EngineProgress.emit(
            name,
            "MASQUE edge scan ${candidates.size} candidates, " +
                "accepted=${accepted.size}, ranked=${diverse.size} " +
                "selected=${selectedPeer ?: "none"} sni=$selectedSni",
        )
        val result = mapOf(
            "checked" to checked.coerceIn(0, candidates.size),
            "total" to candidates.size,
            "accepted" to accepted.size.coerceIn(0, candidates.size),
            "selected" to selectedPeer,
            "selectedSni" to selectedSni,
            "acceptedPeers" to diverse.take(12).map {
                mapOf("peer" to "${it.first}:443", "pingMs" to it.second.toInt(), "sni" to it.third)
            },
        )
        scanCache = System.currentTimeMillis() to result
        return result
    }

    /** Hashed per-network key; no raw SSID/IP is stored. */
    private fun networkKey(): String {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val net = cm?.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val transport = when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "cell"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "eth"
            else -> "other"
        }
        val raw = "$transport|${net?.networkHandle ?: 0}"
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
            .take(24)
    }

    private fun rememberedRoute(): Pair<String, String>? {
        val p = context.getSharedPreferences("tipstopnetwork_direct_routes", Context.MODE_PRIVATE)
        val key = networkKey()
        val peer = p.getString(key + "_peer", null) ?: return null
        // Drop a stale cached endpoint instead of racing it first
        // forever (original log: "Dropped 1 stale WARP endpoint
        // cache(s) so the next hop can be measured again").
        val at = p.getLong(key + "_at", 0L)
        if (at > 0 && System.currentTimeMillis() - at > CACHE_MAX_AGE_MS) {
            p.edit().remove(key + "_peer").remove(key + "_sni")
                .remove(key + "_at").apply()
            EngineProgress.emit(name, "dropped stale cached WARP endpoint")
            return null
        }
        val sni = p.getString(key + "_sni", "npmjs.com") ?: "npmjs.com"
        return peer.substringBefore(":") to sni
    }

    /** A cached endpoint that just died must not lead the next race. */
    private fun forgetRememberedRoute(peer: String) {
        val p = context.getSharedPreferences("tipstopnetwork_direct_routes", Context.MODE_PRIVATE)
        val key = networkKey()
        if (p.getString(key + "_peer", null) == peer) {
            p.edit().remove(key + "_peer").remove(key + "_sni")
                .remove(key + "_at").apply()
        }
    }

    /** PoW's healthy outer peer must be remembered too: only the
     *  Direct TUN path used to record it, so every PoW connect
     *  re-raced from scratch (device 2026-12-20). */
    fun rememberHealthyRoute() {
        val peer = selectedPeer ?: return
        context.getSharedPreferences("tipstopnetwork_direct_routes", Context.MODE_PRIVATE)
            .edit()
            .putString(networkKey() + "_peer", peer)
            .putString(networkKey() + "_sni", selectedSni)
            .putLong(networkKey() + "_at", System.currentTimeMillis())
            .apply()
    }

    // ------------------------------------------------------------------
    // start
    // ------------------------------------------------------------------

    override fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean) =
        acquire(name, selected, timeoutMs, cancelled)

    /**
     * Start (or reuse) the outer core for [owner]. Reuse is the Auto
     * race case: whichever of Direct/PoW starts first raises the core,
     * the other chains over / uses the same SOCKS.
     */
    @Synchronized
    fun acquire(owner: String, selected: String?, timeoutMs: Long, cancelled: () -> Boolean) {
        if (selected != null) selectedPeer = selected
        if (running && worker?.isAlive == true && DirectNative.isReady()) {
            val reusedWarm = owners.isEmpty()
            owners.add(owner)
            warmGeneration++
            if (reusedWarm) {
                EngineProgress.emit(
                    name,
                    "Direct/WARP stage: outer leg reused warm core " +
                        "peer=${selectedPeer ?: "auto"} sni=$selectedSni " +
                        "(no rebuild)",
                )
            }
            return
        }
        // Ready contract (2026-12-18 device log): isReady()+listening
        // SOCKS is NOT ready — the core announced ready, then a real
        // CONNECT got reply code 1 after 24s. Start is only done after
        // a real SOCKS CONNECT through the core answers; a dead
        // peer/SNI falls through to the next accepted route from the
        // visible scan inside the same start, never a full failure
        // on the first route.
        val alternateSni = if (selectedSni == "npmjs.com") "chatgpt.com" else "npmjs.com"
        // Device 2026-12-20 22:37: all 6 routes died with
        // "masque candidate stopped before accepting CONNECT-IP",
        // then a fresh attempt's route 3 worked. Route order must
        // diversify BOTH peer and SNI early: if one SNI is being
        // filtered, six same-SNI routes all die the same way, and
        // if one peer's MASQUE candidate is dead, its alternate
        // SNI is worthless. Interleave: peer1/SNI-A, peer2/SNI-A,
        // peer1/SNI-B, peer3/SNI-A, peer2/SNI-B, ... over up to
        // 8 distinct scan-proven peers.
        val distinctPeers = (listOfNotNull(selectedPeer?.let { it to selectedSni }) +
            acceptedRoutes).distinctBy { it.first }
            .filter { it.first !in failedPeers }.take(12)
        val routes = mutableListOf<Pair<String?, String>>()
        for ((i, peerRoute) in distinctPeers.withIndex()) {
            routes.add(peerRoute.first to selectedSni)
            if (i >= 1) {
                routes.add(distinctPeers[i - 1].first to alternateSni)
            }
        }
        // Race cap (3.0.46, UAC budget law): a bounded start
        // budget (Auto race, <=45s) tries at most 3 routes and
        // never extends its deadline; the full route ladder
        // stays for manual connects with generous budgets.
        val raceCapped = timeoutMs <= 45_000
        val routeList = routes.distinct().take(if (raceCapped) 3 else 14)
            .ifEmpty { listOf(null to selectedSni) }
        var deadline = System.currentTimeMillis() + timeoutMs
        var lastError: EngineException? = null
        for ((index, route) in routeList.withIndex()) {
            val (peer, sni) = route
            if (cancelled()) throw EngineException("CANCELLED", "direct start cancelled")
            var remaining = deadline - System.currentTimeMillis()
            // A route must never start with a starved ~5s budget
            // (device 2026-12-19 23:50: PoW outer leg died with
            // "Direct core not ready within 4965ms" on the last
            // route after earlier routes ate the 45s cap). Extend
            // the deadline so every route gets a realistic minimum;
            // cancel still interrupts within ~50ms.
            if (!raceCapped && remaining < MIN_ROUTE_BUDGET_MS) {
                deadline += MIN_ROUTE_BUDGET_MS - remaining
                remaining = MIN_ROUTE_BUDGET_MS
            }
            if (raceCapped && remaining <= 3_000) break
            // Reserve budget for later routes: one dead peer must not
            // eat the whole start deadline, and no route gets less
            // than the realistic minimum while routes remain.
            val routesLeft = routeList.size - index
            // Cap every route: a dead endpoint must be dropped fast
            // and the next fresh route tried (device 2026-12-21:
            // WARP routes timed out one by one at the 25s floor
            // while PoW never connected). Healthy routes prove in
            // well under the cap; the last route keeps the rest.
            // Root cause (device 2026-12-21, 3.0.31): capping every
            // route at 10-12s killed the native core before its
            // balanced carrier search matured, then restarted it
            // from zero on the next peer — six routes, none ready.
            // Routes are not independent: the first start gets a
            // realistic maturation budget and only a proven-dead
            // candidate (fail-fast below) ends it early.
            val attemptBudget = when {
                raceCapped && index == 0 ->
                    minOf(FIRST_ROUTE_BUDGET_MS, remaining - 12_000)
                        .coerceAtLeast(8_000)
                raceCapped ->
                    (remaining / routesLeft).coerceAtLeast(6_000)
                index == 0 -> maxOf(
                    MIN_ROUTE_BUDGET_MS,
                    minOf(FIRST_ROUTE_BUDGET_MS, remaining),
                )
                index < routeList.lastIndex -> maxOf(
                    MIN_ROUTE_BUDGET_MS,
                    minOf(MAX_ROUTE_BUDGET_MS, remaining / routesLeft),
                )
                else -> remaining
            }
            selectedPeer = peer
            selectedSni = sni
            EngineProgress.emit(
                name,
                "Direct/WARP stage: preparing outer leg, " +
                    "fallback route ${index + 1} of ${routeList.size} " +
                    "candidates peer=${peer ?: "auto"} " +
                    "sni=$sni budgetMs=$attemptBudget",
            )
            val routeStartedAt = System.currentTimeMillis()
            try {
                // Root cause 2026-12-22: thorough makes the core sweep
                // its whole range + 24s validation before listening
                // (original budget for thorough MASQUE is 180s); our
                // 45s route cap killed it mid-scan every time
                // (ready=false listening=false), so PoW never reached
                // Psiphon and Tor won US. Our own scan already proved
                // these peers: turbo races known/sampled carriers at
                // once. Balanced only as a later fallback.
                acquireOnce(owner, attemptBudget, cancelled,
                    if (index == 1) "balanced" else "turbo")
                // Learned route (UAC law): only a peer whose real
                // TLS data passed is remembered and logged as such.
                rememberHealthyRoute()
                EngineProgress.emit(
                    name,
                    "Direct learned route: peer=${peer ?: "auto"} " +
                        "sni=$sni payload_verified=true",
                )
                EngineProgress.emit(
                    name,
                    "Direct/WARP stage: outer leg ready on fallback " +
                        "route ${index + 1} of ${routeList.size} candidates " +
                        "peer=${peer ?: "auto"} sni=$sni " +
                        "elapsedMs=${System.currentTimeMillis() - routeStartedAt}",
                )
                return
            } catch (e: EngineException) {
                if (e.code == "CANCELLED") throw e
                lastError = e
                // A peer whose MASQUE candidate just died must not
                // stay in the clean-hint seed list poisoning the
                // next attempt's carrier search.
                peer?.let {
                    pruneCleanHint(it)
                    forgetRememberedRoute(it)
                    synchronized(failedPeers) {
                        if (failedPeers.size > 64) failedPeers.clear()
                        failedPeers.add(it)
                    }
                }
                EngineProgress.emit(
                    name,
                    "Direct/WARP stage: fallback route ${index + 1} " +
                        "of ${routeList.size} candidates " +
                        "failed (${e.message}); " +
                        if (index < routeList.lastIndex) {
                            "trying next scan endpoint"
                        } else {
                            "no routes left"
                        },
                )
            }
        }
        throw lastError ?: EngineException("TIMEOUT", "Direct core not ready within ${timeoutMs}ms")
    }

    private fun acquireOnce(owner: String, timeoutMs: Long, cancelled: () -> Boolean, scanMode: String = "turbo") {
        if (running && worker?.isAlive == true && DirectNative.isReady()) {
            owners.add(owner)
            return
        }

        DirectNative.loadError?.let { error ->
            throw EngineException(
                "START_FAILED",
                "TIP Direct native core is not packaged/loaded: ${error.message}; " +
                    "CI must place libDirect.so and libdirect_jni.so in " +
                    "android/app/src/main/jniLibs/<abi>/ (see docs/NATIVE-BRIDGE.md)",
            )
        }

        val service = ensureVpnService(timeoutMs, cancelled)
        try {
            DirectNative.attach(service)
        } catch (e: Exception) {
            throw EngineException("START_FAILED", "DirectNative.attach failed: ${e.message}")
        }

        val directory = File(context.filesDir, "direct-wireguard")
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw EngineException(
                "START_FAILED",
                "could not create Direct identity directory at ${directory.absolutePath}",
            )
        }
        // Seed the core's clean-H2 hint list with the peers our own
        // TLS scan just proved reachable, so the carrier search
        // starts from clean edges instead of seeds the filter
        // answers 400 to (Windows 3.2.4 fix; Android lacked it and
        // every route died with the core up but no traffic,
        // device 2026-12-20).
        seedCleanHints(directory)
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        // Same config shape as the current app's DirectWireGuard.
        // direct_preferred_peer is a warm candidate only — the native
        // scan still decides; forced_peer must never come back.
        val config = JSONObject()
            .put("config_path", File(directory, "carrier.toml").absolutePath)
            .put("wireguard_config_path", File(directory, "wireguard.toml").absolutePath)
            .put("protocol", "masque")
            .put("masque_transport", "h2")
            .put("direct_h2_sni", selectedSni)
            .put("pow_h2_sni", selectedSni)
            // balanced + clean hints + obfuscation retry: the exact
            // carrier config Windows 3.2.4 proved; turbo without
            // hints left the core listening but passing no traffic
            // on every route (device 2026-12-20).
            .put("scan_mode", scanMode)
            .put("endpoint_cache_path", File(directory, "endpoint-cache.json").absolutePath)
            .put("obfuscation_profile", "balanced")
            .put("retry_obfuscation_profiles", true)
            .put("direct_preferred_peer", selectedPeer)
            .put("listen", "127.0.0.1:$port")
            .put("h2_fragmentation", true)
            .put("api_camo", "auto")
            .put("log_level", "info")

        if (worker?.isAlive == true) {
            throw EngineException("START_FAILED", "previous Direct worker is still stopping")
        }
        val task = Thread({ DirectNative.startProxy(config.toString()) }, "direct-wireguard")
            .apply { isDaemon = true }
        worker = task
        socksPort = port
        try {
            task.start()
        } catch (e: Throwable) {
            worker = null
            socksPort = -1
            runCatching { DirectNative.detach() }
            throw EngineException("START_FAILED", "Direct worker failed to start: ${e.message}")
        }

        val deadline = System.currentTimeMillis() + timeoutMs
        val routeStartedAt = System.currentTimeMillis()
        val initialCoreError = runCatching { DirectNative.lastError() }
            .getOrDefault("")
        var deadCandidateSince = 0L
        try {
            while (true) {
                if (cancelled() || Thread.currentThread().isInterrupted) {
                    throw EngineException("CANCELLED", "direct start cancelled")
                }
                if (!task.isAlive) {
                    throw EngineException(
                        "START_FAILED",
                        DirectNative.lastError().ifBlank {
                            "Direct core exited before becoming ready"
                        },
                    )
                }
                if (DirectNative.isReady() && socksListening(loopback, port)) {
                    val probeBudget = minOf(
                        CONNECT_PROBE_MS,
                        (deadline - System.currentTimeMillis()).coerceAtLeast(1_000),
                    )
                    // The core announces ready before the MASQUE
                    // carrier finishes establishing; a single CONNECT
                    // shot got reply -1 on routes that might have
                    // come up seconds later (device 2026-12-20).
                    // Retry inside the probe budget.
                    var reply = -1
                    val probeDeadline = System.currentTimeMillis() + probeBudget
                    while (reply != 0 && System.currentTimeMillis() < probeDeadline) {
                        if (cancelled()) throw EngineException("CANCELLED", "direct start cancelled")
                        reply = socksConnectProbe(
                            port,
                            minOf(3_000L, (probeDeadline - System.currentTimeMillis()).coerceAtLeast(500)),
                        )
                        if (reply != 0) Thread.sleep(500)
                    }
                    if (reply != 0) {
                        // Carrier still establishing: killing the
                        // core here restarted the search from zero
                        // on every route (3.0.31 device log). Keep
                        // this core and re-probe until the route
                        // deadline; only then is the route dead.
                        if (System.currentTimeMillis() < deadline - 3_000) {
                            Thread.sleep(300)
                            continue
                        }
                        throw EngineException(
                            "START_FAILED",
                            "Direct SOCKS CONNECT probe failed (reply code $reply) " +
                                "for peer ${selectedPeer ?: "auto"} sni=$selectedSni; " +
                                "core was listening but not passing traffic",
                        )
                    }
                    // CONNECT alone lied on device (2026-12-18): start
                    // done in 3s, then TLS closed / 35s timeout. Ready
                    // means a real TLS trace through this SOCKS, with a
                    // short per-route budget so a dead route falls
                    // through to the next peer/SNI inside this start.
                    val tlsBudget = minOf(
                        TLS_PROBE_MS,
                        (deadline - System.currentTimeMillis()).coerceAtLeast(1_000),
                    )
                    try {
                        val trace = SocksTrace.fetch(
                            port, tlsBudget, cancelled, "START_FAILED", "Direct",
                        )
                        if (trace["ip"].isNullOrBlank()) {
                            throw EngineException(
                                "START_FAILED",
                                "Direct TLS probe carried no ip= for peer " +
                                    "${selectedPeer ?: "auto"} sni=$selectedSni",
                            )
                        }
                        traceCache = System.currentTimeMillis() to trace
                        lastExitIp = trace["ip"]
                        lastExitCountry = trace["loc"]
                    } catch (e: EngineException) {
                        if (e.code == "CANCELLED") throw e
                        if (System.currentTimeMillis() < deadline - 3_000) {
                            Thread.sleep(300)
                            continue
                        }
                        throw EngineException(
                            "START_FAILED",
                            "Direct TLS probe failed for peer " +
                                "${selectedPeer ?: "auto"} sni=$selectedSni: ${e.message}",
                        )
                    } catch (e: Exception) {
                        if (System.currentTimeMillis() < deadline - 3_000) {
                            Thread.sleep(300)
                            continue
                        }
                        throw EngineException(
                            "START_FAILED",
                            "Direct TLS probe failed for peer " +
                                "${selectedPeer ?: "auto"} sni=$selectedSni: " +
                                "${e.javaClass.simpleName}: ${e.message}",
                        )
                    }
                    running = true
                    owners.add(owner)
                    return
                }
                // Fail fast on a dead MASQUE candidate: the core
                // already told us this route stopped before
                // accepting CONNECT-IP; waiting out the whole
                // 25s floor per route burned ~2.5 minutes across
                // 6 routes on device (2026-12-20 22:37) before
                // the attempt was rejected. A changed error
                // naming the dead candidate, sustained 3s past an
                // 8s grace, ends this route and the next peer/SNI
                // gets its chance inside the same start.
                val coreError = runCatching { DirectNative.lastError() }
                    .getOrDefault("")
                val deadCandidate = coreError.isNotBlank() &&
                    coreError != initialCoreError &&
                    (coreError.contains("candidate stopped", ignoreCase = true) ||
                        coreError.contains(
                            "stopped before accepting", ignoreCase = true,
                        ))
                if (deadCandidate &&
                    System.currentTimeMillis() - routeStartedAt > 5_000
                ) {
                    if (deadCandidateSince == 0L) {
                        deadCandidateSince = System.currentTimeMillis()
                    } else if (
                        System.currentTimeMillis() - deadCandidateSince > 2_000
                    ) {
                        throw EngineException(
                            "START_FAILED",
                            "Direct MASQUE candidate dead for peer " +
                                "${selectedPeer ?: "auto"} sni=$selectedSni: $coreError",
                        )
                    }
                } else {
                    deadCandidateSince = 0L
                }
                if (System.currentTimeMillis() >= deadline) {
                    val reason = DirectNative.lastError()
                    // A poisoned endpoint cache makes every restart
                    // retry the same dead edges first; drop it so
                    // the next route/round searches fresh. Identity
                    // files stay.
                    runCatching {
                        File(directory, "endpoint-cache.json").delete()
                    }
                    throw EngineException(
                        "TIMEOUT",
                        "Direct core not ready within ${timeoutMs}ms" +
                            " ready=${DirectNative.isReady()}" +
                            " listening=${socksListening(loopback, port)}" +
                            if (reason.isBlank()) "" else ": $reason",
                    )
                }
                Thread.sleep(50)
            }
        } catch (e: EngineException) {
            stopCore(task)
            throw e
        } catch (e: InterruptedException) {
            stopCore(task)
            throw EngineException("CANCELLED", "direct start interrupted")
        }
    }

    /** Merge scan-proven peers into the core's clean-H2 hint file. */
    private fun seedCleanHints(directory: File) {
        val peers = (listOfNotNull(selectedPeer) +
            acceptedRoutes.map { it.first }).distinct()
        if (peers.isEmpty()) return
        runCatching {
            val hintsFile = File(directory, "uac-pow-clean-h2.json")
            val existing = runCatching {
                val arr = JSONObject(hintsFile.readText()).optJSONArray("peers")
                List(arr?.length() ?: 0) { arr!!.optString(it) }
            }.getOrDefault(emptyList())
            val merged = (peers + existing).filter { it.isNotBlank() }
                .distinct().take(16)
            hintsFile.writeText(
                JSONObject().put("peers", org.json.JSONArray(merged)).toString(),
            )
        }
    }

    /** Drop one dead peer from the clean-H2 hint seed file. */
    private fun pruneCleanHint(peer: String) {
        runCatching {
            val directory = File(context.filesDir, "direct-wireguard")
            val hintsFile = File(directory, "uac-pow-clean-h2.json")
            if (!hintsFile.isFile) return
            val arr = JSONObject(hintsFile.readText()).optJSONArray("peers")
            val kept = List(arr?.length() ?: 0) { arr!!.optString(it) }
                .filter { it.isNotBlank() && it != peer }
            hintsFile.writeText(
                JSONObject().put("peers", org.json.JSONArray(kept)).toString(),
            )
        }
    }

    /**
     * The core needs the live VpnService for protectSocket(). The system
     * owns the instance, so start it and wait for registration.
     */
    private fun ensureVpnService(timeoutMs: Long, cancelled: () -> Boolean): TipsVpnService {
        TipsVpnService.instance?.let { return it }
        try {
            context.startService(Intent(context, TipsVpnService::class.java))
        } catch (e: Exception) {
            throw EngineException(
                "START_FAILED",
                "could not start TipsVpnService for Direct attach: ${e.message}",
            )
        }
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, SERVICE_WAIT_MS)
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw EngineException("CANCELLED", "direct start cancelled")
            TipsVpnService.instance?.let { return it }
            Thread.sleep(50)
        }
        throw EngineException(
            "START_FAILED",
            "TipsVpnService did not come up within ${SERVICE_WAIT_MS}ms " +
                "(foreground-service start restrictions?)",
        )
    }

    /** Real SOCKS5 CONNECT to 1.1.1.1:443; returns reply code, 0 = ok,
     *  -1 = no answer within budget. This is the ready gate. */
    private fun socksConnectProbe(port: Int, budgetMs: Long): Int = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 1_000)
            socket.soTimeout = budgetMs.toInt().coerceAtLeast(500)
            val out = socket.getOutputStream()
            val input = socket.getInputStream()
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greeting = ByteArray(2)
            var got = 0
            while (got < 2) {
                val n = input.read(greeting, got, 2 - got)
                if (n <= 0) return -1
                got += n
            }
            if (greeting[0].toInt() != 5 || greeting[1].toInt() != 0) return -1
            out.write(byteArrayOf(5, 1, 0, 1, 1, 1, 1, 1, 1, 0xBB.toByte())); out.flush()
            val head = ByteArray(4)
            got = 0
            while (got < 4) {
                val n = input.read(head, got, 4 - got)
                if (n <= 0) return -1
                got += n
            }
            head[1].toInt()
        }
    } catch (_: Exception) {
        -1
    }

    private fun socksListening(loopback: InetAddress, port: Int): Boolean =
        runCatching {
            Socket().use { it.connect(InetSocketAddress(loopback, port), 250) }
        }.isSuccess

    // ------------------------------------------------------------------
    // probeTraffic / proveExit — real traffic through Direct's own SOCKS
    // ------------------------------------------------------------------

    override fun probeTraffic(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.nanoTime()
        val trace = try {
            // Fresh measurement, never the acquire cache: returning
            // the cached trace printed ping=1ms and let Clean IP /
            // Direct win the Auto race instantly on a fake ping
            // (2026-12-18). Cache is only for proveExit.
            fetchTrace(timeoutMs, cancelled, "TRAFFIC_FAILED", fresh = true)
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException(
                "TRAFFIC_FAILED",
                "real traffic through Direct SOCKS failed: ${e.javaClass.simpleName}: ${e.message}",
            )
        }
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED",
                "trace response through Direct SOCKS carried no ip= line",
            )
        }
        lastPingMs = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
        ConnectionState.updateProof(context, trace["ip"], trace["loc"], lastPingMs)
        return lastPingMs
    }

    override fun proveExit(timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        val trace = try {
            fetchTrace(timeoutMs, cancelled, "EXIT_UNVERIFIABLE")
        } catch (e: EngineException) {
            throw e
        } catch (e: Exception) {
            throw EngineException(
                "EXIT_UNVERIFIABLE",
                "exit proof through Direct SOCKS failed: ${e.javaClass.simpleName}: ${e.message}",
            )
        }
        // Unknown/'T1' country is returned exactly as measured; it never
        // satisfies a country lock (orchestrator's call, not ours).
        lastExitIp = trace["ip"]?.ifBlank { null }
        lastExitCountry = trace["loc"]?.ifBlank { null }
        ConnectionState.updateProof(context, lastExitIp, lastExitCountry, lastPingMs)
        return mapOf(
            "ip" to lastExitIp,
            "country" to lastExitCountry,
        )
    }

    override fun probeThroughTun(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.nanoTime()
        val trace = SocksTrace.fetch(
            socksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", "Direct",
            domainConnect = true,
        )
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED",
                "post-TUN domain proof through Direct SOCKS carried no ip=",
            )
        }
        EngineProgress.emit(
            name,
            "post-TUN domain proof ok exit=${trace["loc"] ?: "unknown"}",
        )
        return ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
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
        if (!running) {
            throw EngineException(notRunningCode, "Direct core is not running")
        }
        val parsed = SocksTrace.fetch(socksPort, timeoutMs, cancelled, notRunningCode, "Direct")
        traceCache = System.currentTimeMillis() to parsed
        return parsed
    }

    // ------------------------------------------------------------------
    // startTun / stop
    // ------------------------------------------------------------------

    override fun startTun(mtu: Int, dns: List<String>, timeoutMs: Long, cancelled: () -> Boolean) =
        startTunAs(name, mtu, dns, timeoutMs, cancelled)

    /** TUN for a named owner (PoW shares this internal core). */
    fun startTunAs(owner: String, mtu: Int, dns: List<String>, timeoutMs: Long, cancelled: () -> Boolean) {
        if (!running || socksPort <= 0) {
            throw EngineException("TUN_FAILED", "Direct core is not running; TUN has nowhere to forward")
        }
        if (cancelled()) throw EngineException("CANCELLED", "direct startTun cancelled")
        val service = TipsVpnService.instance
            ?: throw EngineException(
                "TUN_FAILED",
                "TipsVpnService is not running; cannot establish TUN",
            )
        // Establishes the TUN and forwards it via hev-socks5-tunnel into
        // Direct's SOCKS; honest TUN_FAILED/PERMISSION_DENIED inside.
        service.startTun(mtu, dns, socksPort)
        tunOwner = owner
        rememberHealthyRoute()
        ConnectionState.markConnected(
            context, owner, lastExitIp, lastExitCountry, lastPingMs,
        )
    }

    /** Idempotent cleanup; safe after any failure, safe twice. */
    override fun stop() = release(name)

    /**
     * Release [owner]'s claim on the shared outer core. The TUN is
     * torn down only by its owner and the core only when the last
     * owner leaves — a race loser's stop must not kill the winner.
     */
    @Synchronized
    fun release(owner: String) {
        owners.remove(owner)
        if (tunOwner == owner) {
            tunOwner = null
            ConnectionState.markDisconnected(context, owner)
            TipsVpnService.instance?.let { runCatching { it.stopTun() } }
        }
        if (owners.isNotEmpty()) return
        traceCache = null
        ConnectionState.markDisconnected(context, name)
        val task = worker
        if (task == null || !running) {
            running = false
            worker = null
            socksPort = -1
            selectedPeer = null
            return
        }
        // Keep the proven outer core warm for a possible immediate
        // re-race (BEST country switch / reconnect). TUN is down;
        // only the local SOCKS core idles, bounded by the grace.
        val generation = ++warmGeneration
        EngineProgress.emit(
            name,
            "Direct/WARP stage: outer leg kept warm ${WARM_GRACE_MS}ms " +
                "for reuse (peer=${selectedPeer ?: "auto"} sni=$selectedSni)",
        )
        Thread({
            Thread.sleep(WARM_GRACE_MS)
            synchronized(this) {
                if (warmGeneration == generation && owners.isEmpty()) {
                running = false
                worker?.let { stopCore(it) }
                worker = null
                socksPort = -1
                selectedPeer = null
                EngineProgress.emit(
                    name,
                    "Direct/WARP stage: warm outer leg grace expired; core stopped",
                )
                }
            }
        }, "direct-warm-grace").apply { isDaemon = true }.start()
    }

    private fun stopCore(task: Thread) {
        val deadline = System.currentTimeMillis() + 2_000L
        while (task.isAlive) {
            runCatching { DirectNative.stop() }
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) break
            runCatching { task.join(minOf(remaining, 100L)) }
        }
        if (!task.isAlive) {
            runCatching { DirectNative.detach() }
            if (worker === task) worker = null
            running = false
            socksPort = -1
        }
        // If the worker is still stopping, keep the reference: a later
        // start() refuses honestly instead of double-starting the core.
    }

    private companion object {
        const val SERVICE_WAIT_MS = 5_000L
        /** Realistic per-route readiness floor: core start + CONNECT
         *  probe + TLS trace cannot honestly fit in ~5s. */
        const val MIN_ROUTE_BUDGET_MS = 20_000L
        const val MAX_ROUTE_BUDGET_MS = 20_000L
        const val FIRST_ROUTE_BUDGET_MS = 30_000L
        const val CACHE_MAX_AGE_MS = 86_400_000L
        const val WARM_GRACE_MS = 75_000L
        const val CONNECT_PROBE_MS = 3_000L
        const val TLS_PROBE_MS = 4_000L
    }
}
