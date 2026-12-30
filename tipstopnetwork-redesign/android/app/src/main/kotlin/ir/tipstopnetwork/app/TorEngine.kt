package ir.tipstopnetwork.app

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Tor+WebTunnel engine (branch 3, 3.0.15).
 *
 * Adapted from the original app's Tor coordinator (AGPLv3, Floxu1 UAC
 * lineage — see NOTICE.md); Tor itself is BSD-3-Clause and the
 * WebTunnel pluggable transport ships as libwebtunnel.so beside
 * libtor.so. Behaviour kept from the proven original:
 *  - bundled WebTunnel bridges, deduped by endpoint (last fingerprint
 *    wins), healthy-bridge memory first (warm start);
 *  - visible handshake scan: TLS + WebSocket upgrade to the exact
 *    bridge URL path, HTTP 101 = live (TCP to the dummy bridge IP is
 *    meaningless — the real dial target is the url= host);
 *  - batches of up to 8 bridges, fragment (ClientHello-split) SOCKS
 *    proxy handed to the PT, automatic retry of the same batch
 *    WITHOUT fragment when the PT refuses the outgoing proxy or
 *    crash-loops, and that refusal is remembered;
 *  - real bootstrap percent from Tor's notice log, stall budgets,
 *    ExitNodes {lock} + StrictNodes when a country is locked;
 *  - DomesticDirect/DomesticSocksSplit: Iranian hosts bypass Tor.
 * Honesty contract: "connected" only after real traffic + exit proof
 * through Tor's own SOCKS (SocksTrace); T1/unknown never satisfies a
 * lock (orchestrator judges; proveExit retries signal NEWNYM first).
 *
 * The daemon runs as a child process (exec of libtor.so from the
 * extracted native lib dir, legacy packaging) so a PT crash can never
 * take the app down with it.
 */
class TorEngine(private val context: Context) : NativeEngine {

    override val name: String = "tor_webtunnel"

    private val prefs by lazy {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    @Volatile private var lock: String? = null
    @Volatile private var ranked: List<Bridge> = emptyList()
    @Volatile private var running = false
    @Volatile private var tunOwner = false
    @Volatile private var process: Process? = null
    @Volatile private var daemonSocksPort = -1
    @Volatile private var splitSocksPort = -1
    @Volatile private var controlPort = -1
    @Volatile private var controlPassword = ""
    @Volatile private var fragmentProxy: FragmentProxy? = null
    @Volatile private var splitProxy: DomesticSocksSplit? = null
    @Volatile private var proveAttempts = 0
    @Volatile private var lastExitIp: String? = null
    @Volatile private var lastExitCountry: String? = null
    @Volatile private var lastPingMs: Int? = null
    @Volatile private var traceCache: Map<String, String>? = null
    @Volatile private var usedBatch: List<Bridge> = emptyList()
    @Volatile private var liveBridgeCount = 0
    @Volatile private var runningLock: String? = null
    @Volatile private var lastNewnymAt = 0L
    // Bridge handshake scan cache: the 3.0.38 log paid the full
    // ~5s 48-bridge scan on every attempt. Live results are
    // reused for 10 minutes on the same network; a changed
    // network (transport/handle hash) rescans for real.
    @Volatile private var scanCacheAt = 0L
    @Volatile private var scanCacheKey = ""
    @Volatile private var scanCacheLive: List<Pair<Bridge, Long>> = emptyList()
    @Volatile private var scanCacheProbed = 0
    // Negative cache (3.0.48, US log 2026-12-30): 0 live bridges
    // still launched an unprobed batch and bootstrapped to 25%,
    // burning race time. A zero-live scan is now honest
    // (accepted=0, no bootstrap) and cached briefly per network
    // so repeat connects do not repay the ~5s scan.
    @Volatile private var scanCacheEmptyAt = 0L
    @Volatile private var scanCacheEmptyKey = ""

    // ------------------------------------------------------------------
    // Scan: visible WebTunnel bridge handshake check.
    // ------------------------------------------------------------------

    override fun scan(
        lock: String?,
        timeoutMs: Long,
        cancelled: () -> Boolean,
    ): Map<String, Any?> {
        this.lock = lock?.uppercase()?.takeIf { it.isNotBlank() }
        val bridges = loadBridges()
        if (bridges.isEmpty()) {
            throw EngineException(
                "START_FAILED",
                "no WebTunnel bridges bundled (assets/tor/bridges-webtunnel.txt)",
            )
        }
        val warm = lastGoodBridge()
        val ordered = orderBridges(bridges, warm)
        val probeSet = ordered.take(MAX_PROBE)
        val cacheKey = networkCacheKey()
        val cacheHit = scanCacheLive.isNotEmpty() &&
            scanCacheKey == cacheKey &&
            System.currentTimeMillis() - scanCacheAt < SCAN_CACHE_MS &&
            scanCacheLive.all { cached ->
                ordered.any { it.line == cached.first.line }
            }
        val emptyHit = scanCacheEmptyKey == cacheKey &&
            System.currentTimeMillis() - scanCacheEmptyAt < 600_000
        val live = if (emptyHit) {
            emptyList()
        } else if (cacheHit) {
            // Rebind cached measurements to this load's Bridge
            // objects, fastest first, no network probes at all.
            val byLine = ordered.associateBy { it.line }
            scanCacheLive.mapNotNull { (bridge, ms) ->
                byLine[bridge.line]?.let { it to ms }
            }.sortedBy { it.second }
        } else {
            handshakeScan(probeSet, timeoutMs, cancelled).also { fresh ->
                if (fresh.isEmpty() && !cancelled()) {
                    scanCacheEmptyAt = System.currentTimeMillis()
                    scanCacheEmptyKey = cacheKey
                }
                if (fresh.isNotEmpty()) {
                    scanCacheAt = System.currentTimeMillis()
                    scanCacheKey = cacheKey
                    scanCacheLive = fresh
                    scanCacheProbed = probeSet.size
                }
            }
        }
        val probedCount = if (cacheHit) scanCacheProbed else probeSet.size
        // Ranked launch order: live bridges fastest-first, then the
        // unprobed remainder (a probe miss on a filtered network does
        // not prove the bridge dead — fragment may still get through).
        val liveLines = live.map { it.first.line }.toSet()
        val liveRanked = live.sortedBy { it.second }.map { it.first }
        // Speed: when the handshake scan measured >=3 live bridges,
        // launch ONLY from those fastest measured ones first; mixing
        // unprobed bridges into batch 1 let Tor pick a slow guard
        // (ping ~6s on device). Unprobed remain as later batches.
        liveBridgeCount = liveRanked.size
        ranked = liveRanked + ordered.filter { it.line !in liveLines }
        val detail = buildString {
            append("bridges=${ordered.size} probed=$probedCount live=${live.size}")
            if (cacheHit) append(" scan-cache=hit")
            if (warm != null) append(" warm=last-good-first")
            if (live.isEmpty()) append(" probe found none live; Tor skipped, no bootstrap")
        }
        progress(
            if (cacheHit) {
                "bridges scan cache hit: ${live.size} live " +
                    "(probed $probedCount/${ordered.size} earlier)"
            } else {
                "bridges ${probeSet.size}/${ordered.size} checked, ${live.size} live"
            },
        )
        return mapOf(
            "checked" to probedCount,
            "total" to ordered.size,
            // Honest zero (3.0.48): no live bridge = Tor leaves
            // the race at once instead of bootstrapping unprobed
            // bridges and burning the quality window.
            "accepted" to live.size,
            "selected" to ranked.firstOrNull()?.label,
            "detail" to detail,
        )
    }

    private fun handshakeScan(
        bridges: List<Bridge>,
        timeoutMs: Long,
        cancelled: () -> Boolean,
    ): List<Pair<Bridge, Long>> {
        if (bridges.size < 4) return emptyList()
        val budgetMs = minOf(SCAN_BUDGET_MS, timeoutMs.coerceAtLeast(1_000))
        val pool = Executors.newFixedThreadPool(SCAN_WORKERS)
        try {
            val futures = bridges.map { bridge ->
                pool.submit(Callable {
                    if (cancelled()) null else probeBridge(bridge)?.let { bridge to it }
                })
            }
            val deadline = System.currentTimeMillis() + budgetMs
            val live = mutableListOf<Pair<Bridge, Long>>()
            for (future in futures) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0 || cancelled()) break
                runCatching { future.get(left, TimeUnit.MILLISECONDS) }
                    .getOrNull()?.let { live.add(it) }
            }
            return live
        } finally {
            pool.shutdownNow()
        }
    }

    /** TLS + WebSocket upgrade to the bridge URL; HTTP 101 = live. */
    private fun probeBridge(bridge: Bridge): Long? {
        val started = System.currentTimeMillis()
        return try {
            val uri = URI(bridge.url)
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else 443
            val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") +
                (uri.rawQuery?.let { "?$it" } ?: "")
            Socket().use { raw ->
                raw.connect(InetSocketAddress(host, port), PROBE_TIMEOUT_MS)
                raw.soTimeout = PROBE_TIMEOUT_MS
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val tls = factory.createSocket(raw, host, port, true) as SSLSocket
                tls.soTimeout = PROBE_TIMEOUT_MS
                tls.sslParameters = SSLParameters().apply {
                    serverNames = listOf(SNIHostName(host))
                    endpointIdentificationAlgorithm = "HTTPS"
                }
                tls.startHandshake()
                val key = Base64.encodeToString(
                    ByteArray(16).also { SecureRandom().nextBytes(it) },
                    Base64.NO_WRAP,
                )
                val request = "GET $path HTTP/1.1\r\n" +
                    "Host: $host\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\n" +
                    "Sec-WebSocket-Version: 13\r\n\r\n"
                tls.outputStream.write(request.toByteArray(Charsets.US_ASCII))
                tls.outputStream.flush()
                val status = BufferedReader(
                    InputStreamReader(tls.inputStream, Charsets.US_ASCII),
                ).readLine() ?: return null
                if (status.contains(" 101")) {
                    System.currentTimeMillis() - started
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // Bridges: parse, dedupe, order.
    // ------------------------------------------------------------------

    internal data class Bridge(
        val line: String,
        val endpoint: String,
        val url: String,
        val fingerprint: String?,
    ) {
        val label: String get() = runCatching { URI(url).host }.getOrNull() ?: endpoint
    }

    private fun loadBridges(): List<Bridge> {
        val text = runCatching {
            context.assets.open("tor/bridges-webtunnel.txt")
                .bufferedReader().use { it.readText() }
        }.getOrElse {
            throw EngineException(
                "START_FAILED",
                "WebTunnel bridge asset missing from APK: ${it.message}",
            )
        }
        return parseBridges(text)
    }

    private fun orderBridges(bridges: List<Bridge>, warm: String?): List<Bridge> {
        if (warm == null) return bridges
        val warmBridge = bridges.firstOrNull { it.line == warm } ?: return bridges
        return listOf(warmBridge) + bridges.filter { it.line != warm }
    }

    private fun lastGoodBridge(): String? =
        prefs.getString(KEY_LAST_GOOD, null)?.takeIf { it.isNotBlank() }

    private fun rememberLastGood(line: String) {
        prefs.edit().putString(KEY_LAST_GOOD, line).apply()
    }

    /** Hashed per-network key; no raw SSID/IP is stored. */
    private fun networkCacheKey(): String {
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

    companion object {
        private const val PREFS = "tor_engine"
        private const val KEY_LAST_GOOD = "last_good_bridge"
        private const val KEY_PT_PROXY_UNSUPPORTED = "pt_proxy_unsupported"
        private const val MAX_PROBE = 32
        private const val SCAN_WORKERS = 32
        private const val SCAN_BUDGET_MS = 2_500L
        private const val SCAN_CACHE_MS = 10 * 60_000L
        private const val PROBE_TIMEOUT_MS = 1_800
        private const val BATCH = 8
        private const val MAX_BATCHES = 3
        private const val BATCH_BOOTSTRAP_MS = 45_000L

        private val FINGERPRINT = Regex("[0-9A-Fa-f]{40}")
        private val BOOTSTRAP = Regex("""Bootstrapped (\d+)%""")

        /**
         * Parse `webtunnel <endpoint> <fingerprint> url=<url> ...`
         * lines, deduped by endpoint with the LAST fingerprint winning
         * (duplicate bridges made Tor refuse the transport in the
         * original app). OnionHop's documentation IPv6 placeholder
         * (2001:db8::/32) is rewritten to a TEST-NET-1 IPv4 placeholder:
         * on IPv4-only phones Tor/PT otherwise fail before dialing the
         * real url= host.
         */
        internal fun parseBridges(text: String): List<Bridge> {
            val byEndpoint = LinkedHashMap<String, Bridge>()
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (!line.startsWith("webtunnel ")) continue
                val tokens = line.split(Regex("\\s+"))
                if (tokens.size < 3) continue
                val url = tokens.firstOrNull { it.startsWith("url=") }
                    ?.removePrefix("url=") ?: continue
                val fingerprint = tokens.firstOrNull { FINGERPRINT.matches(it) }
                var endpoint = tokens[1]
                var rewritten = line
                if (endpoint.startsWith("[2001:db8:")) {
                    val placeholder = "192.0.2.${(byEndpoint.size % 250) + 1}:443"
                    rewritten = line.replace(endpoint, placeholder)
                    endpoint = placeholder
                }
                byEndpoint[endpoint] = Bridge(rewritten, endpoint, url, fingerprint)
            }
            return byEndpoint.values.toList()
        }
    }

    private fun progress(detail: String) = EngineProgress.emit(name, detail)

    // ------------------------------------------------------------------
    // Start: batches + fragment fallback + real bootstrap.
    // ------------------------------------------------------------------

    @Synchronized
    override fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean) {
        // A daemon left running under a DIFFERENT lock carries the old
        // torrc ExitNodes; reusing it silently breaks the new lock.
        if (running && process?.isAlive == true && runningLock == lock) return
        stopInternal()
        if (ranked.isEmpty()) {
            // Manual start without a scan in this process (should not
            // happen via the orchestrator): load + order, no probe.
            ranked = orderBridges(loadBridges(), lastGoodBridge())
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        val fragmentFirst = !prefs.getBoolean(KEY_PT_PROXY_UNSUPPORTED, false)
        var lastError: EngineException? = null
        // Fastest measured bridges only in batch 1: 8 live bridges
        // let Tor pick a slow guard and batch 1 stalled at 60% for
        // the full stall budget (device 2026-12-20, ~89s bootstrap).
        val firstBatchSize =
            if (liveBridgeCount >= 3) minOf(4, liveBridgeCount) else BATCH
        val batches = listOf(ranked.take(firstBatchSize)) +
            ranked.drop(firstBatchSize).chunked(BATCH).take(MAX_BATCHES - 1)
        for ((index, batch) in batches.withIndex()) {
            if (cancelled()) throw EngineException("CANCELLED", "Tor start cancelled")
            if (System.currentTimeMillis() >= deadline) break
            progress("transport batch ${index + 1}/${batches.size} (${batch.size} bridges)")
            try {
                startBatch(batch, fragmentFirst, deadline, cancelled)
                running = true
                runningLock = lock
                proveAttempts = 0
                traceCache = null
                usedBatch = batch
                return
            } catch (e: FragmentRefused) {
                // PT refused the outgoing fragment proxy (or crashed
                // with it): remember and retry the SAME batch without.
                prefs.edit().putBoolean(KEY_PT_PROXY_UNSUPPORTED, true).apply()
                progress("fragment refused by transport; retrying without fragment")
                stopInternal()
                try {
                    startBatch(batch, fragment = false, deadline, cancelled)
                    running = true
                    runningLock = lock
                    proveAttempts = 0
                    traceCache = null
                    usedBatch = batch
                    return
                } catch (e2: EngineException) {
                    lastError = e2
                    stopInternal()
                }
            } catch (e: EngineException) {
                if (e.code == "CANCELLED") {
                    stopInternal()
                    throw e
                }
                lastError = e
                stopInternal()
            }
        }
        throw lastError ?: EngineException(
            "START_FAILED",
            "Tor bootstrap did not finish within ${timeoutMs}ms",
        )
    }

    private class FragmentRefused(message: String) : Exception(message)

    private fun startBatch(
        batch: List<Bridge>,
        fragment: Boolean,
        deadline: Long,
        cancelled: () -> Boolean,
    ) {
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val torBin = File(nativeDir, "libtor.so")
        val ptBin = File(nativeDir, "libwebtunnel.so")
        if (!torBin.exists() || !ptBin.exists()) {
            throw EngineException(
                "START_FAILED",
                "Tor binaries not packaged (libtor.so=${torBin.exists()} " +
                    "libwebtunnel.so=${ptBin.exists()} in ${nativeDir.absolutePath})",
            )
        }
        val torDir = File(context.filesDir, "tor").apply { mkdirs() }
        val dataDir = File(torDir, "data").apply { mkdirs() }
        val cacheDir = File(context.cacheDir, "tor").apply { mkdirs() }
        val geoip = installGeoIp(torDir)

        daemonSocksPort = freePort()
        controlPort = freePort()
        controlPassword = randomToken()
        var fragmentPort = -1
        if (fragment) {
            val proxy = FragmentProxy()
            fragmentPort = proxy.start()
            fragmentProxy = proxy
        }
        val noticeLog = File(cacheDir, "notice.log")
        noticeLog.delete()
        val torrc = File(torDir, "torrc")
        torrc.writeText(
            buildTorrc(
                dataDir, cacheDir, geoip.first, geoip.second, ptBin,
                batch, fragmentPort, noticeLog,
            ),
        )
        val builder = ProcessBuilder(
            torBin.absolutePath, "-f", torrc.absolutePath,
        ).redirectErrorStream(true)
        builder.environment().apply {
            put("LD_LIBRARY_PATH", nativeDir.absolutePath)
            put("HOME", context.filesDir.absolutePath)
            put("TMPDIR", context.cacheDir.absolutePath)
            if (fragmentPort > 0) put("TOR_PT_PROXY", "socks5://127.0.0.1:$fragmentPort")
        }
        val proc = try {
            builder.start()
        } catch (e: Exception) {
            // Some OEMs refuse exec from the native lib dir; the system
            // linker runs the same PIE binary.
            try {
                val linker = if (File("/system/bin/linker64").exists()) {
                    "/system/bin/linker64"
                } else {
                    "/system/bin/linker"
                }
                ProcessBuilder(linker, torBin.absolutePath, "-f", torrc.absolutePath)
                    .redirectErrorStream(true)
                    .apply { environment().putAll(builder.environment()) }
                    .start()
            } catch (e2: Exception) {
                throw EngineException(
                    "START_FAILED",
                    "could not exec Tor daemon: ${e.message} / ${e2.message}",
                )
            }
        }
        process = proc
        awaitBootstrap(proc, noticeLog, fragment, deadline, cancelled)
        applyExitLock()
        // Bootstrap 100%: daemon SOCKS must really listen, then the
        // domestic split fronts it for the TUN.
        if (!socksGreetingOk(daemonSocksPort)) {
            throw EngineException(
                "START_FAILED",
                "Tor bootstrapped but SOCKS 127.0.0.1:$daemonSocksPort does not answer",
            )
        }
        val split = DomesticSocksSplit(daemonSocksPort)
        splitSocksPort = split.start()
        splitProxy = split
        progress("directory/circuits ready; tunnel up (domestic split on)")
    }

    private fun buildTorrc(
        dataDir: File,
        cacheDir: File,
        geoip: File,
        geoip6: File,
        ptBin: File,
        batch: List<Bridge>,
        fragmentPort: Int,
        noticeLog: File,
    ): String = buildString {
        appendLine("DataDirectory ${dataDir.absolutePath}")
        appendLine("CacheDirectory ${cacheDir.absolutePath}")
        appendLine("SocksPort 127.0.0.1:$daemonSocksPort")
        appendLine("ControlPort 127.0.0.1:$controlPort")
        appendLine("HashedControlPassword ${hashedControlPassword(controlPassword)}")
        appendLine("GeoIPFile ${geoip.absolutePath}")
        appendLine("GeoIPv6File ${geoip6.absolutePath}")
        appendLine("UseBridges 1")
        appendLine(
            "ClientTransportPlugin webtunnel exec ${ptBin.absolutePath}" +
                if (fragmentPort > 0) " Socks5Proxy=127.0.0.1:$fragmentPort" else "",
        )
        batch.forEach { appendLine("Bridge ${it.line}") }
        if (batch.size >= 2) appendLine("NumEntryGuards 2")
        lock?.let {
            // Tor GeoIP country codes are lowercase; {HK} uppercase
            // was silently unrecognised, StrictNodes had nothing to
            // enforce and the exit came out US under an HK lock
            // (device 2026-12-21 04:16). DE only worked by luck:
            // random circuits often land in DE anyway.
            appendLine("ExitNodes {${it.lowercase()}}")
            appendLine("StrictNodes 1")
        }
        // Conflux legs are built for throughput, not exit-country
        // discipline; under a lock keep single circuits so every
        // stream's exit is the locked country.
        appendLine("ConfluxEnabled ${if (lock == null) 1 else 0}")
        appendLine("CircuitBuildTimeout 15")
        appendLine("LearnCircuitBuildTimeout 1")
        appendLine("NewCircuitPeriod 30")
        appendLine("MaxCircuitDirtiness 600")
        appendLine("KeepalivePeriod 30")
        appendLine("FetchDirInfoEarly 1")
        appendLine("SafeLogging 1")
        appendLine("AvoidDiskWrites 0")
        appendLine("Log notice file ${noticeLog.absolutePath}")
    }

    /**
     * Re-assert the country lock on the live daemon and drop every
     * prebuilt circuit, so the first stream cannot ride a circuit
     * built before/without the lock. Verifies via GETCONF and logs
     * the applied value; a mismatch is an honest start failure,
     * never a silently unlocked exit.
     */
    private fun applyExitLock() {
        val current = lock ?: return
        val cc = current.lowercase()
        runCatching {
            controlCommand("SETCONF ExitNodes={$cc} StrictNodes=1 ConfluxEnabled=0")
            val conf = controlCommand("GETCONF ExitNodes")
            check(cc in conf.lowercase()) { "GETCONF ExitNodes=$conf" }
            closeAllCircuits()
            controlCommand("SIGNAL NEWNYM")
            lastNewnymAt = System.currentTimeMillis()
            progress("exit lock {$cc} strict=1 applied; fresh circuits")
        }.onFailure {
            throw EngineException(
                "START_FAILED",
                "Tor exit lock {$cc} could not be applied: ${it.message}",
            )
        }
    }

    private fun closeAllCircuits() {
        val status = runCatching { controlCommand("GETINFO circuit-status") }
            .getOrNull() ?: return
        for (line in status.lineSequence()) {
            val id = line.trim().split(" ").firstOrNull()
                ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: continue
            runCatching { controlCommand("CLOSECIRCUIT $id") }
        }
    }

    /**
     * Poll the notice log for real bootstrap percent. Fragment refusal
     * and PT crash-loops raise [FragmentRefused] so the caller retries
     * the same batch without fragment; stalls and process death are
     * honest START_FAILED with the last Tor problem line.
     */
    private fun awaitBootstrap(
        proc: Process,
        noticeLog: File,
        fragment: Boolean,
        deadline: Long,
        cancelled: () -> Boolean,
    ) {
        val batchDeadline = minOf(deadline, System.currentTimeMillis() + BATCH_BOOTSTRAP_MS)
        var percent = -1
        var lastProgressAt = System.currentTimeMillis()
        var ptCrashes = 0
        var lastProblem = ""
        var offset = 0L
        // Drain stdout so the daemon never blocks on a full pipe.
        Thread {
            runCatching {
                proc.inputStream.bufferedReader().forEachLine { }
            }
        }.apply { isDaemon = true; start() }
        while (true) {
            if (cancelled()) throw EngineException("CANCELLED", "Tor start cancelled")
            if (!proc.isAlive) {
                throw EngineException(
                    "START_FAILED",
                    "Tor daemon exited during bootstrap" +
                        if (lastProblem.isNotEmpty()) ": $lastProblem" else "",
                )
            }
            if (noticeLog.isFile && noticeLog.length() > offset) {
                val chunk = noticeLog.inputStream().use { input ->
                    input.skip(offset)
                    input.readBytes().toString(Charsets.UTF_8)
                }
                offset = noticeLog.length()
                for (line in chunk.lineSequence()) {
                    BOOTSTRAP.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { p ->
                        if (p != percent) {
                            percent = p
                            lastProgressAt = System.currentTimeMillis()
                            progress("bootstrap $p%")
                        }
                    }
                    val lower = line.lowercase()
                    if (fragment && (
                            "proxy" in lower && ("not supported" in lower ||
                                "could not configure" in lower ||
                                "refused" in lower)
                            )
                    ) {
                        throw FragmentRefused(line.trim().take(200))
                    }
                    if ("managed proxy" in lower && "terminated" in lower) {
                        ptCrashes++
                        if (fragment && ptCrashes >= 3) {
                            throw FragmentRefused(
                                "WebTunnel transport crash-looped with fragment proxy",
                            )
                        }
                    }
                    if ("[warn]" in lower || "[err]" in lower) {
                        lastProblem = line.trim().take(240)
                    }
                }
            }
            if (percent >= 100) return
            val now = System.currentTimeMillis()
            // Stall budget: batch 1 sat at 60% for 45s on device
            // (2026-12-20) before batch 2 bootstrapped in ~35s.
            // Below 90% a 20s silence is a dead batch; near the end
            // directory fetches legitimately pause longer.
            // Device 2026-12-21: batches sat at 45% (AE) and 95%
            // (DE) for the whole old budget before the next batch
            // bootstrapped in seconds. Silence budgets are short
            // now: a live batch moves percent every few seconds.
            val stallMs = when {
                percent >= 90 -> 20_000
                percent >= 50 -> 15_000
                else -> 12_000
            }
            if (now - lastProgressAt > stallMs && percent >= 0) {
                throw EngineException(
                    "START_FAILED",
                    "Tor bootstrap stalled at $percent%" +
                        if (lastProblem.isNotEmpty()) ": $lastProblem" else "",
                )
            }
            if (now >= batchDeadline) {
                throw EngineException(
                    "START_FAILED",
                    "Tor bootstrap timed out at ${maxOf(percent, 0)}%" +
                        if (lastProblem.isNotEmpty()) ": $lastProblem" else "",
                )
            }
            Thread.sleep(250)
        }
    }

    // ------------------------------------------------------------------
    // Probe / prove / TUN / stop.
    // ------------------------------------------------------------------

    override fun probeTraffic(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val started = System.currentTimeMillis()
        val trace = SocksTrace.fetch(
            daemonSocksPort, timeoutMs, cancelled, "START_FAILED", "Tor",
        )
        traceCache = trace
        lastExitIp = trace["ip"]
        lastExitCountry = trace["loc"]?.ifBlank { null }
        val ping = (System.currentTimeMillis() - started).toInt()
        lastPingMs = ping
        return ping
    }

    override fun probeThroughTun(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.nanoTime()
        val trace = SocksTrace.fetch(
            daemonSocksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", "Tor",
            domainConnect = true,
        )
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED", "post-TUN domain proof through Tor carried no ip=",
            )
        }
        EngineProgress.emit(name, "Tor post-TUN domain proof ok exit=${trace["loc"] ?: "unknown"}")
        return ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
    }

    override fun probeSpeed(timeoutMs: Long, cancelled: () -> Boolean): Double =
        SocksTrace.downloadSpeed(daemonSocksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", "Tor")

    override fun proveExit(
        timeoutMs: Long,
        cancelled: () -> Boolean,
    ): Map<String, Any?> {
        if (proveAttempts > 0) {
            // Retry after an unverifiable/wrong-country exit, for
            // every lock: drop all circuits and NEWNYM, never
            // re-measure the same exit. NEWNYM is rate-limited to
            // one per 10s by Tor; firing sooner is silently ignored
            // and the same exit is measured again, so wait it out.
            progress(
                "exit not proven for lock=${lock ?: "none"}; " +
                    "new Tor circuit (attempt ${proveAttempts + 1})",
            )
            val sinceNewnym = System.currentTimeMillis() - lastNewnymAt
            if (sinceNewnym < 10_000) Thread.sleep(10_000 - sinceNewnym)
            runCatching {
                closeAllCircuits()
                controlCommand("SIGNAL NEWNYM")
            }
            lastNewnymAt = System.currentTimeMillis()
            Thread.sleep(6_000) // fresh circuit build time
            traceCache = null
        }
        proveAttempts++
        var trace = traceCache ?: SocksTrace.fetch(
            daemonSocksPort, timeoutMs, cancelled, "START_FAILED", "Tor",
        ).also { traceCache = it }
        var source = "cloudflare-trace"
        val loc = trace["loc"]
        if (loc.isNullOrBlank() || loc == "T1") {
            // Cloudflare reports T1 for Tor exits it cannot place.
            // Exactly one second-source check through the same Tor
            // SOCKS; if that also cannot place the exit, T1 is
            // returned as measured and never satisfies a lock.
            // (3.0.38 log then mislabeled the ipwho result as
            // cloudflare-trace in a third progress line.)
            runCatching {
                SocksTrace.fetchIpWho(daemonSocksPort, timeoutMs, cancelled)
            }.onSuccess { alt ->
                if (!alt["loc"].isNullOrBlank() && alt["loc"] != "T1") {
                    trace = alt; traceCache = alt; source = "ipwho.is"
                }
            }.onFailure {
                progress("exit proof ipwho.is unavailable: ${it.message}")
            }
        }
        lastExitIp = trace["ip"]
        lastExitCountry = trace["loc"]?.ifBlank { null }
        progress(
            "exit proof source=$source loc=${trace["loc"] ?: "missing"}" +
                if (trace["loc"] == "T1") " (unverifiable, lock not satisfied)" else "",
        )
        return mapOf("ip" to trace["ip"], "country" to trace["loc"])
    }

    override fun startTun(
        mtu: Int,
        dns: List<String>,
        timeoutMs: Long,
        cancelled: () -> Boolean,
    ) {
        if (!running || splitSocksPort <= 0) {
            throw EngineException(
                "TUN_FAILED",
                "Tor core is not running; TUN has nowhere to forward",
            )
        }
        if (cancelled()) throw EngineException("CANCELLED", "Tor startTun cancelled")
        val service = ensureVpnService(timeoutMs, cancelled)
        // Tor/PT child processes cannot protect() their sockets, so
        // the app package is disallowed from the TUN (bridge traffic
        // bypasses it) while hev forwards app traffic into the
        // domestic-split SOCKS. UDP sessions die fast (Tor has no UDP
        // ASSOCIATE) so QUIC falls back to TCP sooner.
        service.startTun(
            mtu, dns, splitSocksPort,
            disallowOwnPackage = true, udpBlocked = true,
        )
        tunOwner = true
        CrashLog.breadcrumb(context, "tor tun up lock=${lock ?: "none"}")
        rememberHealthyBridge()
        ConnectionState.markConnected(
            context, name, lastExitIp, lastExitCountry, lastPingMs ?: 0,
        )
    }

    @Synchronized
    override fun stop() {
        val wasRunning = running || tunOwner
        stopInternal()
        if (wasRunning) ConnectionState.markDisconnected(context, name)
    }

    @Synchronized
    private fun stopInternal() {
        if (tunOwner) {
            tunOwner = false
            TipsVpnService.instance?.let { runCatching { it.stopTun() } }
        }
        runCatching { splitProxy?.stop() }
        splitProxy = null
        splitSocksPort = -1
        runCatching { controlCommand("SIGNAL SHUTDOWN") }
        process?.let { proc ->
            val deadline = System.currentTimeMillis() + 2_000
            while (proc.isAlive && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            if (proc.isAlive) proc.destroy()
            val killDeadline = System.currentTimeMillis() + 1_000
            while (proc.isAlive && System.currentTimeMillis() < killDeadline) {
                Thread.sleep(50)
            }
            if (proc.isAlive) proc.destroyForcibly()
        }
        process = null
        runCatching { fragmentProxy?.stop() }
        fragmentProxy = null
        daemonSocksPort = -1
        controlPort = -1
        running = false
        runningLock = null
        traceCache = null
    }

    /** Warm-start memory: the bridge Tor actually used, via control. */
    private fun rememberHealthyBridge() {
        val guard = runCatching {
            controlCommand("GETINFO entry-guards")
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.contains("webtunnel", ignoreCase = true) }
        }.getOrNull()
        val fingerprint = guard?.let { FINGERPRINT.find(it)?.value }
        val used = usedBatch.firstOrNull {
            fingerprint != null && it.fingerprint.equals(fingerprint, ignoreCase = true)
        } ?: usedBatch.firstOrNull()
        used?.let { rememberLastGood(it.line) }
    }

    private fun ensureVpnService(
        timeoutMs: Long,
        cancelled: () -> Boolean,
    ): TipsVpnService {
        TipsVpnService.instance?.let { return it }
        try {
            context.startService(Intent(context, TipsVpnService::class.java))
        } catch (e: Exception) {
            throw EngineException(
                "TUN_FAILED",
                "could not start TipsVpnService for Tor TUN: ${e.message}",
            )
        }
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, 10_000)
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw EngineException("CANCELLED", "Tor startTun cancelled")
            TipsVpnService.instance?.let { return it }
            Thread.sleep(50)
        }
        throw EngineException("TUN_FAILED", "TipsVpnService did not come up for Tor TUN")
    }

    // ------------------------------------------------------------------
    // Helpers.
    // ------------------------------------------------------------------

    private fun installGeoIp(torDir: File): Pair<File, File> {
        fun install(name: String): File {
            val dest = File(torDir, name)
            if (dest.isFile && dest.length() > 1_000_000) return dest
            val tmp = File(torDir, "$name.tmp")
            try {
                context.assets.open("tor/$name.bin").use { raw ->
                    GZIPInputStream(raw).use { input ->
                        tmp.outputStream().use { input.copyTo(it) }
                    }
                }
            } catch (e: Exception) {
                throw EngineException(
                    "START_FAILED",
                    "Tor geoip asset tor/$name.bin missing/unreadable: ${e.message}",
                )
            }
            if (dest.exists()) dest.delete()
            check(tmp.renameTo(dest)) { "could not install ${dest.absolutePath}" }
            return dest
        }
        return install("geoip") to install("geoip6")
    }

    private fun controlCommand(command: String): String {
        if (controlPort <= 0) throw IllegalStateException("control port unknown")
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", controlPort), 3_000)
            socket.soTimeout = 5_000
            val out = socket.getOutputStream()
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            fun send(line: String): String {
                out.write("$line\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
                val reply = StringBuilder()
                while (true) {
                    val l = reader.readLine() ?: break
                    reply.appendLine(l)
                    // Final reply line: "250 " (space), continuation "250-"/"250+".
                    if (l.length >= 4 && l[3] == ' ') break
                }
                return reply.toString()
            }
            val auth = send("AUTHENTICATE \"${controlPassword}\"")
            check(auth.startsWith("250")) { "Tor control auth failed" }
            return send(command)
        }
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun randomToken(): String =
        ByteArray(18).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }

    /**
     * Tor HashedControlPassword: S2K (RFC2440 iterated+salted SHA-1),
     * format 16:<salt hex><count byte hex><hash hex>.
     */
    private fun hashedControlPassword(password: String): String {
        val salt = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val countByte = 96 // 65536 iterations
        val count = (16 + (countByte and 15)) shl ((countByte shr 4) + 6)
        val material = salt + password.toByteArray(Charsets.UTF_8)
        val digest = java.security.MessageDigest.getInstance("SHA-1")
        var remaining = count
        while (remaining > 0) {
            val take = minOf(remaining, material.size)
            digest.update(material, 0, take)
            remaining -= take
        }
        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02X".format(it) }
        return "16:${hex(salt)}${"%02X".format(countByte)}${hex(digest.digest())}"
    }

    private fun socksGreetingOk(port: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
            socket.soTimeout = 2_000
            socket.getOutputStream().apply {
                write(byteArrayOf(5, 1, 0)); flush()
            }
            val reply = ByteArray(2)
            var read = 0
            while (read < 2) {
                val n = socket.getInputStream().read(reply, read, 2 - read)
                if (n < 0) break
                read += n
            }
            read == 2 && reply[0].toInt() == 5 && reply[1].toInt() == 0
        }
    } catch (_: Exception) {
        false
    }
}

/**
 * Local SOCKS5 CONNECT proxy handed to the WebTunnel PT: splits only
 * the first TLS ClientHello record into small TCP writes so DPI that
 * keys on a whole ClientHello in one packet misses the SNI. Everything
 * after the first record is a plain relay. (Original app behaviour.)
 */
internal class FragmentProxy {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false
    // Bounded: unbounded thread-per-connection on a slow circuit
    // piled up until Android killed the app (2026-12-18).
    private val slots = Semaphore(64)

    fun start(): Int {
        val socket = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = socket
        running = true
        Thread {
            while (running) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                if (!slots.tryAcquire()) {
                    runCatching { client.close() }
                    continue
                }
                Thread {
                    try { handle(client) } finally { slots.release() }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }
        return socket.localPort
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 30_000
            val input = client.getInputStream()
            val out = client.getOutputStream()
            val greeting = readExactly(input, 2)
            if (greeting[0].toInt() != 5) return
            readExactly(input, greeting[1].toInt() and 0xFF)
            out.write(byteArrayOf(5, 0)); out.flush()
            val head = readExactly(input, 4)
            if (head[1].toInt() != 1) { // CONNECT only
                out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                return
            }
            val host: String
            when (head[3].toInt()) {
                1 -> host = readExactly(input, 4)
                    .joinToString(".") { (it.toInt() and 0xFF).toString() }
                3 -> host = String(
                    readExactly(input, readExactly(input, 1)[0].toInt() and 0xFF),
                    Charsets.UTF_8,
                )
                4 -> host = InetAddress.getByAddress(readExactly(input, 16)).hostAddress
                else -> return
            }
            val portBytes = readExactly(input, 2)
            val port = ((portBytes[0].toInt() and 0xFF) shl 8) or
                (portBytes[1].toInt() and 0xFF)
            val upstream = Socket()
            upstream.connect(InetSocketAddress(host, port), 15_000)
            upstream.tcpNoDelay = true
            out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)); out.flush()
            // Obtain streams BEFORE spawning: evaluating
            // upstream.getInputStream() inside the thread lambda is
            // outside relay()'s try, so a socket closed by the peer /
            // stop() before the thread ran threw SocketException
            // uncaught and killed the process (device 3.0.20+21,
            // Thread-60, Tor TUN up). Here it is inside handle()'s try.
            val upstreamIn = upstream.getInputStream()
            val down = Thread {
                runCatching { relay(upstreamIn, out) }
            }.apply { isDaemon = true; start() }
            // First record (ClientHello) in small fragments, then relay.
            val first = ByteArray(16 * 1024)
            val n = input.read(first)
            if (n > 0) {
                val up = upstream.getOutputStream()
                var offset = 0
                var chunk = 1
                while (offset < n) {
                    val take = minOf(chunk, n - offset)
                    up.write(first, offset, take)
                    up.flush()
                    offset += take
                    chunk = minOf(chunk * 2, 64)
                    if (offset < n) Thread.sleep(2)
                }
                relay(input, up)
            }
            runCatching { upstream.close() }
            down.join(2_000)
        } catch (_: Exception) {
            // PT retries / Tor reports the real failure in its log.
        } finally {
            runCatching { client.close() }
        }
    }

    private fun relay(input: InputStream, out: OutputStream) {
        try {
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                out.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val bytes = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(bytes, read, count - read)
            if (n < 0) throw java.io.EOFException("short SOCKS read")
            read += n
        }
        return bytes
    }
}

/**
 * Iranian-host matcher for the domestic split: `.ir` plus the
 * original app's fallback Iranian host list. (The full category-ir
 * geosite list is not bundled in this build, so it is not claimed.)
 */
internal object DomesticDirect {
    private val FALLBACK_SUFFIXES = listOf(
        "digikala.com", "snapp.ir", "tapsi.ir", "divar.ir", "aparat.com",
        "shaparak.ir", "bankmellat.ir", "bmi.ir", "blubank.ir",
        "digipay.com", "tara360.ir", "irancell.ir", "mci.ir",
        "rightel.ir", "shatel.ir", "tci.ir", "gov.ir", "ac.ir",
    )

    fun isDomestic(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h.endsWith(".ir") || h == "ir") return true
        return FALLBACK_SUFFIXES.any { h == it || h.endsWith(".$it") }
    }
}

/**
 * Public SOCKS5 front for Tor: Iranian hosts connect directly,
 * everything else is forwarded to the Tor daemon SOCKS. Domain
 * CONNECTs stay domains (hev mapdns fake-IPs resolve back to names),
 * so the domestic match sees the real host.
 */
internal class DomesticSocksSplit(private val daemonPort: Int) {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false
    // Bounded sessions (see FragmentProxy): excess connections are
    // refused fast instead of exhausting threads/memory.
    private val slots = Semaphore(256)

    fun start(): Int {
        val socket = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
        server = socket
        running = true
        Thread {
            while (running) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                if (!slots.tryAcquire()) {
                    runCatching { client.close() }
                    continue
                }
                Thread {
                    try { handle(client) } finally { slots.release() }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }
        return socket.localPort
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 60_000
            val input = client.getInputStream()
            val out = client.getOutputStream()
            val greeting = readExactly(input, 2)
            if (greeting[0].toInt() != 5) return
            readExactly(input, greeting[1].toInt() and 0xFF)
            out.write(byteArrayOf(5, 0)); out.flush()
            val head = readExactly(input, 4)
            if (head[1].toInt() != 1) {
                out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                return
            }
            val atyp = head[3].toInt()
            val addressBytes: ByteArray
            val host: String
            when (atyp) {
                1 -> {
                    addressBytes = readExactly(input, 4)
                    host = addressBytes.joinToString(".") {
                        (it.toInt() and 0xFF).toString()
                    }
                }
                3 -> {
                    val len = readExactly(input, 1)[0].toInt() and 0xFF
                    val name = readExactly(input, len)
                    addressBytes = byteArrayOf(len.toByte()) + name
                    host = String(name, Charsets.UTF_8)
                }
                4 -> {
                    addressBytes = readExactly(input, 16)
                    host = InetAddress.getByAddress(addressBytes).hostAddress
                }
                else -> return
            }
            val portBytes = readExactly(input, 2)
            val port = ((portBytes[0].toInt() and 0xFF) shl 8) or
                (portBytes[1].toInt() and 0xFF)
            val upstream: Socket = if (DomesticDirect.isDomestic(host)) {
                Socket().apply {
                    connect(InetSocketAddress(host, port), 15_000)
                }
            } else {
                Socket().apply {
                    connect(InetSocketAddress("127.0.0.1", daemonPort), 10_000)
                    soTimeout = 30_000
                    val upOut = getOutputStream()
                    val upIn = getInputStream()
                    upOut.write(byteArrayOf(5, 1, 0)); upOut.flush()
                    val greet = readExactly(upIn, 2)
                    check(greet[0].toInt() == 5 && greet[1].toInt() == 0) {
                        "Tor SOCKS greeting refused"
                    }
                    upOut.write(
                        byteArrayOf(5, 1, 0, atyp.toByte()) + addressBytes + portBytes,
                    )
                    upOut.flush()
                    val reply = readExactly(upIn, 4)
                    check(reply[1].toInt() == 0) {
                        "Tor SOCKS CONNECT failed, reply code ${reply[1].toInt()}"
                    }
                    when (reply[3].toInt()) {
                        1 -> readExactly(upIn, 4)
                        3 -> readExactly(
                            upIn, readExactly(upIn, 1)[0].toInt() and 0xFF,
                        )
                        4 -> readExactly(upIn, 16)
                    }
                    readExactly(upIn, 2)
                }
            }
            out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0)); out.flush()
            // See FragmentProxy: streams are obtained inside
            // handle()'s try, never inside the relay thread lambda
            // (uncaught SocketException killed the process on device).
            val upstreamIn = upstream.getInputStream()
            val down = Thread {
                runCatching { relay(upstreamIn, out) }
                runCatching { client.close() }
            }.apply { isDaemon = true; start() }
            relay(input, upstream.getOutputStream())
            runCatching { upstream.close() }
            down.join(2_000)
        } catch (_: Exception) {
            runCatching {
                client.getOutputStream().apply {
                    write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0)); flush()
                }
            }
        } finally {
            runCatching { client.close() }
        }
    }

    private fun relay(input: InputStream, out: OutputStream) {
        try {
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                out.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val bytes = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(bytes, read, count - read)
            if (n < 0) throw java.io.EOFException("short SOCKS read")
            read += n
        }
        return bytes
    }
}
