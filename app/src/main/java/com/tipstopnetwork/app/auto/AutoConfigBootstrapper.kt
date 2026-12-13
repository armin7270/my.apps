package com.tipstopnetwork.app.auto

import android.content.Context
import android.os.SystemClock
import com.tipstopnetwork.app.core.ConnectionStateStore
import com.tipstopnetwork.app.engine.scanner.CleanIpProbe
import com.tipstopnetwork.app.engine.scanner.CleanIpRanges
import com.tipstopnetwork.app.engine.scanner.CleanIpScoring
import com.tipstopnetwork.app.engine.scanner.CleanIpStore
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.mci.MciEdge
import com.tipstopnetwork.app.mci.MciXrayBatchRoute
import com.tipstopnetwork.app.mci.MciXrayCore
import com.tipstopnetwork.app.mci.MciXrayRuntimeOptions
import com.tipstopnetwork.app.profiles.DirectCompatProfile
import com.tipstopnetwork.app.profiles.DirectCompatProfileParser
import com.tipstopnetwork.app.profiles.LocalForwardProfile
import com.tipstopnetwork.app.profiles.ProfileUriParser
import com.tipstopnetwork.app.profiles.ProxyProfile
import com.tipstopnetwork.app.settings.AdvancedSettingsData
import com.tipstopnetwork.app.settings.CONNECTION_MODE_PROXY
import com.tipstopnetwork.app.vpn.ConnectEdgePoolStore
import com.tipstopnetwork.app.vpn.ExitIpInfoRepository
import com.tipstopnetwork.app.vpn.UnderlyingNetworkSnapshot
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/**
 * Engine 1 Auto mode: picks a working Freeport alive config for this network. Runs only inside a connect
 * (no background work): operator/DPI type -> list -> clean-IP copies -> capped batch real-delay test
 * (about 24 configs per Xray process, ~6 s) -> top 10 kept per network.
 */
class AutoConfigBootstrapper(context: Context) {
    private val appContext = context.applicationContext
    val store = AutoConfigStore(appContext)
    private val edgePoolStore = ConnectEdgePoolStore(appContext)
    private val cleanIpStore = CleanIpStore(appContext)

    // Single-flight: the parallel scan and the Xray race probe (and the
    // stability rescan) share ONE bootstrap per network+location instead
    // of screening identical 24-config batches twice at the same time
    // (Armin's DE log: two duplicate batches, both all-timeout).
    private val flightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flights = ConcurrentHashMap<String, Deferred<List<AutoRankedEntry>>>()

    // Recent completed scan per network+location+carrier, INCLUDING an
    // empty result. Single-flight alone did not stop the duplicate:
    // the parallel scan finished (empty) before the Xray probe ran, the
    // flight was removed, and the probe re-screened the identical set
    // (US log: two identical 4/72 scans). Reuse for a short window;
    // the stability rescan passes force=true on its slow cadence.
    private val recentScans = ConcurrentHashMap<String, Pair<Long, List<AutoRankedEntry>>>()

    private data class Prepared(val candidate: AutoCandidate, val profile: ProxyProfile, val direct: DirectCompatProfile)

    fun networkKey(snapshot: UnderlyingNetworkSnapshot): String = snapshot.fingerprint.learningKey()

    fun healthy(
        snapshot: UnderlyingNetworkSnapshot,
        now: Long = System.currentTimeMillis(),
        lockCountry: String = "",
    ): List<AutoRankedEntry> =
        AutoRanking.healthy(
            store.ranking(AutoLockScan.rankingKey(networkKey(snapshot), lockCountry)),
            now,
        )

    fun recordFailure(snapshot: UnderlyingNetworkSnapshot, uri: String, lockCountry: String = "") =
        store.update(AutoLockScan.rankingKey(networkKey(snapshot), lockCountry)) {
            AutoRanking.markFailure(it, uri)
        }

    fun recordSuccess(snapshot: UnderlyingNetworkSnapshot, uri: String, lockCountry: String = "") =
        store.update(AutoLockScan.rankingKey(networkKey(snapshot), lockCountry)) {
            AutoRanking.markSuccess(it, uri)
        }

    /** The concrete profile Auto connects with; ECH links get a freshly fetched key. */
    suspend fun profileFor(
        uri: String,
        snapshot: UnderlyingNetworkSnapshot,
        systemDns: List<InetAddress>,
    ): ProxyProfile? {
        val runtimeUri = withEchKey(uri, snapshot, systemDns, HashMap())
        return runCatching {
            ProfileUriParser.parse(
                runtimeUri,
                id = ProxyProfile.AUTO_RUN_PREFIX + Integer.toHexString(uri.hashCode()),
                nameOverride = "Auto · " + PatternihaList.displayName(uri),
            )
        }.getOrNull()
    }

    suspend fun bootstrap(
        snapshot: UnderlyingNetworkSnapshot,
        settings: AdvancedSettingsData,
        systemDns: List<InetAddress>,
        lockCountry: String = "",
        force: Boolean = false,
    ): List<AutoRankedEntry> {
        val flightKey = AutoLockScan.rankingKey(networkKey(snapshot), lockCountry) +
            "|" + snapshot.fingerprint.carrierClass
        if (!force) {
            recentScans[flightKey]?.let { (at, ranked) ->
                if (System.currentTimeMillis() - at < RECENT_SCAN_TTL_MS) {
                    log(
                        "AUTO scan reused recent result lock=" +
                            "${lockCountry.trim().uppercase().ifBlank { "auto" }} " +
                            "ranked=${ranked.size} ageMs=${System.currentTimeMillis() - at}",
                    )
                    return ranked
                }
            }
        }
        val flight = flights.computeIfAbsent(flightKey) {
            flightScope.async { bootstrapOnce(snapshot, settings, systemDns, lockCountry) }
        }
        try {
            // Awaiting a shared flight: cancelling one caller (race moved
            // on) does not cancel the scan the other caller still needs.
            val ranked = flight.await()
            recentScans[flightKey] = System.currentTimeMillis() to ranked
            return ranked
        } finally {
            if (flight.isCompleted) flights.remove(flightKey, flight)
        }
    }

    private suspend fun bootstrapOnce(
        snapshot: UnderlyingNetworkSnapshot,
        settings: AdvancedSettingsData,
        systemDns: List<InetAddress>,
        lockCountry: String = "",
    ): List<AutoRankedEntry> {
        val fingerprint = snapshot.fingerprint
        val key = AutoLockScan.rankingKey(networkKey(snapshot), lockCountry)

        // 1. Operator + DPI type
        val carrier = fingerprint.carrierClass.ifBlank { "unknown" }
        AutoBootstrapStore.stage(AutoStage.OPERATOR, AutoStageState.RUNNING, carrier)
        XrayLiveFlow.done(XrayFlowStageId.OPERATOR, carrier, listOf("IPv6" to fingerprint.hasIpv6.toString()))
        val cachedDpi = store.dpi(networkKey(snapshot))
        XrayLiveFlow.start(XrayFlowStageId.DPI, if (cachedDpi != null) "از حافظه" else "تست SNI و IP")
        val dpi = cachedDpi ?: run {
            val counts = DpiProbe(snapshot.network).run()
            val decision = DpiDecision.classify(counts.reachable, counts.fragOk, carrier)
            log("AUTO DPI reachable=${counts.reachable} fragOk=${counts.fragOk} carrier=$carrier -> ${decision.dpi} (${decision.confidence}, ${decision.by})")
            if (decision.dpi != DpiType.UNKNOWN) store.saveDpi(networkKey(snapshot), decision.dpi)
            decision.dpi
        }
        AutoBootstrapStore.stage(AutoStage.OPERATOR, AutoStageState.DONE, "$carrier · ${dpiLabel(dpi)}")
        XrayLiveFlow.done(XrayFlowStageId.DPI, dpiLabel(dpi), listOf("DPI" to dpi.name, "cache" to (cachedDpi != null).toString()))
        XrayLiveFlow.start(XrayFlowStageId.LIST, "GitHub → jsDelivr → API")
        coroutineContext.ensureActive()

        // 2. List
        AutoBootstrapStore.stage(AutoStage.LIST, AutoStageState.RUNNING)
        val list = PatternihaFetcher(store, snapshot.network).load()
        val fetched = list?.let { PatternihaList.parse(it.text) }.orEmpty()
        // Bundled/cached fallback: when every mirror fails, screen the
        // per-network ranked configs we already know instead of failing
        // in 100ms with an empty list.
        val parsedAll = fetched.ifEmpty {
            healthy(snapshot, lockCountry = lockCountry).mapNotNull { PatternihaList.classify(it.uri) }
                .also { if (it.isNotEmpty()) log("AUTO list mirrors unreachable; using ${it.size} cached ranked configs") }
        }
        // Location-general lock handling (any selected country): keep
        // metadata matches first, then name/SNI/flag hints for that
        // country; when neither exists (Cloudflare configs usually
        // carry no country metadata — 0 of 311 for DE in Armin's log)
        // screen the full list and let real-exit verification decide.
        // A hint only reorders; it never admits a wrong-country exit.
        val lock = lockCountry.trim().uppercase()
        val metadataMatch = if (lock.isEmpty()) emptyList() else parsedAll.filter { candidate ->
            runCatching {
                ProfileUriParser.parse(candidate.uri).country.countryCode
            }.getOrNull()?.trim()?.uppercase() == lock
        }
        val hintMatch = if (lock.isEmpty()) emptyList() else parsedAll.filter {
            it !in metadataMatch && AutoLockScan.countryHint(it.uri, lock)
        }
        val parsed = when {
            lock.isEmpty() -> parsedAll
            metadataMatch.isNotEmpty() || hintMatch.isNotEmpty() ->
                metadataMatch + hintMatch + parsedAll.filter {
                    it !in metadataMatch && it !in hintMatch
                }
            else -> parsedAll
        }
        if (lock.isNotEmpty()) {
            log(
                "AUTO country lock $lock operator=$carrier: metadata=${metadataMatch.size} " +
                    "hint=${hintMatch.size} of ${parsedAll.size} Xray candidates; " +
                    "screening ${parsed.size} and verifying real $lock exit",
            )
        }
        if (parsed.isEmpty()) {
            AutoBootstrapStore.fail(
                if (lock.isEmpty()) {
                    "لیست کانفیگ دریافت نشد (GitHub/jsDelivr)"
                } else {
                    "کانفیگ Xray برای کشور قفل‌شده ($lock) پیدا نشد"
                },
                AutoStage.LIST,
            )
            XrayLiveFlow.fail(XrayFlowStageId.LIST, if (parsedAll.isEmpty()) "GitHub / jsDelivr / API در دسترس نبود" else "کانفیگ کشور قفل‌شده پیدا نشد")
            return emptyList()
        }
        AutoBootstrapStore.stage(AutoStage.LIST, AutoStageState.DONE, "${parsed.size} · ${list?.source}")
        XrayLiveFlow.done(
            XrayFlowStageId.LIST,
            "${parsed.size} کانفیگ",
            listOf(
                "source" to (list?.source ?: "-"),
                "ECH" to parsed.count { it.variant == AutoVariant.ECH }.toString(),
                "fm+cs" to parsed.count { it.variant == AutoVariant.FM }.toString(),
            ),
        )
        XrayLiveFlow.start(XrayFlowStageId.CLEAN_IP)
        coroutineContext.ensureActive()

        // 3. Clean-IP scan for THIS operator + selected location, then
        // remap eligible configs onto the measured-clean addresses.
        // Pool sources: per-network champion/pool, the user's own
        // scanner results, operator-aware seeds, and a deterministic
        // sample of Cloudflare's published ranges. Every candidate is
        // measured on the user's line (TCP+TLS+real trace answer, colo
        // recorded); ingress in the locked country is prioritised.
        // Previously this was 3 hardcoded IPs, FM-only copies appended
        // after 311 originals (capped away), and "remapped=0" whenever
        // no ECH loopback placeholder existed.
        AutoBootstrapStore.stage(AutoStage.CLEAN_IP, AutoStageState.RUNNING)
        fun isLoopbackHost(address: String): Boolean =
            address.equals(LocalForwardProfile.HOST, ignoreCase = true) ||
                address.equals("localhost", ignoreCase = true)
        val poolCandidates = buildList {
            edgePoolStore.champion(fingerprint, ProxyProfile.AUTO_ID)?.address?.let(::add)
            edgePoolStore.pool(fingerprint, ProxyProfile.AUTO_ID)?.map(MciEdge::address)?.let(::addAll)
            cleanIpStore.last()?.ips?.let(::addAll)
            addAll(AutoLockScan.operatorSeeds(carrier))
            val seed = (key + carrier).hashCode().toLong()
            addAll(CleanIpRanges.sampleV4(CleanIpRanges.V4, CLEAN_IP_SAMPLE, Random(seed)))
        }.filter { !it.contains(':') && CleanIpRanges.isIpv4(it) }
            .distinct().take(CLEAN_IP_POOL)
        val measured = runCatching {
            CleanIpProbe.measureAll(
                poolCandidates,
                CleanIpProbe.Options(rounds = 1, timeoutMs = CLEAN_IP_TIMEOUT_MS),
                parallel = 16,
            ) { }
        }.getOrDefault(emptyList())
        val rankedIps = CleanIpScoring.rank(measured).sortedWith(
            compareByDescending<com.tipstopnetwork.app.engine.scanner.CleanIpResult> {
                lock.isNotEmpty() && AutoLockScan.coloCountry(it.sample.colo) == lock
            }.thenByDescending { it.score },
        )
        val cleanIps = rankedIps.map { it.sample.ip }.take(CLEAN_IP_ALTERNATES)
            .ifEmpty { AutoLockScan.operatorSeeds(carrier).take(CLEAN_IP_ALTERNATES) }
        log(
            "AUTO clean-IP scan operator=$carrier lock=${lock.ifBlank { "auto" }}: " +
                "pool=${poolCandidates.size} measured=${measured.size} " +
                "clean=${rankedIps.size} using=${cleanIps.size} " +
                "colo=${rankedIps.take(4).map { it.sample.ip + "/" + (it.sample.colo ?: "?") }}",
        )
        val maxCandidates = if (lock.isEmpty()) MAX_CANDIDATES else MAX_LOCK_CANDIDATES
        // Metadata/hint matches for the selected location must survive
        // the cap even when variant ordering would push them out.
        val base = (metadataMatch + hintMatch +
            PatternihaList.order(parsed, dpi, fingerprint.hasIpv6, maxCandidates))
            .distinctBy(AutoCandidate::uri).take(maxCandidates)
        // Remap sources: location-hinted configs first, then FM/ECH/OTHER
        // Cloudflare-fronted shapes. ECH loopback placeholders MUST remap
        // (DirectCompat drops loopback); other ECH/FM remap as copies.
        val hintedFirst = base.sortedByDescending {
            lock.isNotEmpty() && AutoLockScan.countryHint(it.uri, lock)
        }
        val remapSources = hintedFirst.filter { it.variant != AutoVariant.IPV6 }
            .take(if (lock.isEmpty()) CLEAN_IP_SOURCES else LOCK_CLEAN_IP_SOURCES)
        val copies = remapSources.flatMap { c ->
            cleanIps.filter { it != c.address }
                .take(if (isLoopbackHost(c.address)) CLEAN_IP_ALTERNATES else 2)
                .map { ip ->
                    c.copy(uri = PatternihaList.withAddress(c.uri, ip), address = ip, cleanIp = true)
                }
        }
        val echPlaceholders = base.count { it.variant == AutoVariant.ECH && isLoopbackHost(it.address) }
        val stripped = parsed.filterNot { it.variant == AutoVariant.ECH && isLoopbackHost(it.address) }
        // Copies and hinted originals lead the screening order explicitly
        // (they used to be appended behind the whole list and capped out).
        // Reserve pool beyond the screening cap: preparation silently
        // dropped most candidates (US log: prepared 4/72, screened 4),
        // so keep up to 4x ranked candidates and backfill below until
        // the full screening set (72 locked / 48 unlocked) is prepared.
        val ordered = (copies + hintedFirst + PatternihaList.order(
            stripped, dpi, fingerprint.hasIpv6, maxCandidates * PREPARE_RESERVE_FACTOR,
        )).distinctBy(AutoCandidate::uri).take(maxCandidates * PREPARE_RESERVE_FACTOR)
        val remappedInOrder = ordered.count { it.cleanIp }
        log(
            "AUTO clean-IP remap: sources=${remapSources.size} copies=${copies.size} " +
                "ECH placeholders=$echPlaceholders remapped=$remappedInOrder " +
                "screeningTarget=$maxCandidates reserve=${ordered.size} " +
                    "for lock=${lock.ifBlank { "auto" }}",
        )
        AutoBootstrapStore.stage(
            AutoStage.CLEAN_IP, AutoStageState.DONE,
            "${cleanIps.size} IP · $remappedInOrder نسخه",
        )
        XrayLiveFlow.done(
            XrayFlowStageId.CLEAN_IP,
            "${cleanIps.size} IP تمیز · $remappedInOrder نسخه" +
                if (lock.isEmpty()) "" else " · مقصد $lock",
            listOf(
                "IPs" to cleanIps.take(4).joinToString(", "),
                "operator" to carrier,
                "lock" to lock.ifBlank { "auto" },
            ),
        )
        XrayLiveFlow.start(XrayFlowStageId.ECH, "UDP type-65 → DoH → cache")

        // 4. Batch real-delay test
        AutoBootstrapStore.stage(AutoStage.TEST, AutoStageState.RUNNING, "0/${ordered.size}")
        val echCache = HashMap<String, String>()
        var droppedLoopback = 0
        val dropReasons = HashMap<String, Int>()
        val prepared = ArrayList<Prepared>()
        var considered = 0
        for (c in ordered) {
            if (prepared.size >= maxCandidates) break
            considered++
            val testUri = withEchKey(c.uri, snapshot, systemDns, echCache)
            val parsedPrepared = runCatching {
                val profile = ProfileUriParser.parse(testUri)
                val direct = DirectCompatProfileParser.parse(profile)
                if (direct == null) {
                    if (isLoopbackHost(c.address)) droppedLoopback++
                    dropReasons.merge("direct-compat-null", 1, Int::plus)
                    return@runCatching null
                }
                Prepared(c, profile, direct)
            }.onFailure { error ->
                dropReasons.merge(
                    error.javaClass.simpleName + ":" +
                        error.message.orEmpty().take(48), 1, Int::plus,
                )
            }.getOrNull()
            if (parsedPrepared != null) prepared += parsedPrepared
        }
        val total = prepared.size
        val echReady = prepared.count { it.candidate.variant == AutoVariant.ECH }
        log(
            "AUTO prepared $total/$maxCandidates (considered=$considered/${ordered.size}, " +
                "ECH=$echReady, keys=${echCache.size}, loopback-dropped=$droppedLoopback, " +
                "drops=$dropReasons)",
        )
        XrayLiveFlow.done(XrayFlowStageId.ECH, "${echCache.size} کلید", listOf("domains" to echCache.keys.take(3).joinToString(", ")))
        XrayLiveFlow.start(XrayFlowStageId.BATCH, "0/$total", listOf("batch" to "$BATCH_SIZE", "probe" to "gstatic 204"))
        XrayLiveFlow.progress(0, total, "0/$total")
        val tested = AtomicInteger(0)
        val ok = ArrayList<Pair<AutoCandidate, Long>>()
        // Under a lock, screening alone is not enough: verify the real
        // exit of working candidates (batch core, parallel lookups) and
        // keep screening further batches until a verified locked exit
        // is found or the capped batches run out.
        val verifiedLock = ArrayList<Pair<AutoCandidate, Long>>()
        val exitChecked = HashSet<String>()
        val maxBatches = if (lock.isEmpty()) MAX_BATCHES else MAX_LOCK_BATCHES
        for (batch in prepared.chunked(BATCH_SIZE).take(maxBatches)) {
            coroutineContext.ensureActive()
            val batchOk = testBatch(batch, settings, depth = 0) {
                val done = tested.incrementAndGet()
                ConnectionStateStore.updateConnectRouteProgress(done, total)
                AutoBootstrapStore.stage(AutoStage.TEST, AutoStageState.RUNNING, "$done/$total")
                XrayLiveFlow.progress(done, total, "$done/$total")
            }
            ok += batchOk
            AutoBootstrapStore.stage(AutoStage.TEST, AutoStageState.RUNNING, "${tested.get()}/$total · ${ok.size} OK")
            XrayLiveFlow.start(XrayFlowStageId.BATCH, "${tested.get()}/$total · ${ok.size} OK")
            if (lock.isEmpty()) {
                if (ok.size >= ENOUGH_WORKING) break
            } else if (batchOk.isNotEmpty()) {
                val toVerify = batchOk.sortedBy { it.second }
                    .filter { exitChecked.add(it.first.uri) }
                    .take(LOCK_VERIFY_PER_BATCH)
                val countries = verifyExitCountries(
                    toVerify.map { it.first }, prepared, settings,
                )
                toVerify.forEach { (candidate, delay) ->
                    val country = countries[candidate.uri]
                    log(
                        "AUTO lock $lock exit verify ${PatternihaList.displayName(candidate.uri)}" +
                            " -> ${country ?: "unknown"} (${delay}ms)",
                    )
                    if (country == lock) verifiedLock += candidate to delay
                }
                AutoBootstrapStore.stage(
                    AutoStage.TEST, AutoStageState.RUNNING,
                    "${tested.get()}/$total · ${verifiedLock.size} خروجی $lock تأییدشده",
                )
                if (verifiedLock.size >= ENOUGH_WORKING) break
            }
        }
        val winners = if (lock.isEmpty()) ok else verifiedLock
        if (winners.isEmpty()) {
            val message = if (lock.isEmpty()) {
                "هیچ کانفیگ سالمی پیدا نشد"
            } else {
                "کانفیگ با خروجی تأییدشده $lock پیدا نشد " +
                    "(${ok.size} سالم، ${exitChecked.size} بررسی خروجی)"
            }
            AutoBootstrapStore.fail(message, AutoStage.TEST)
            XrayLiveFlow.fail(XrayFlowStageId.BATCH, message)
            log(
                "AUTO scan lock=${lock.ifBlank { "auto" }} operator=$carrier: " +
                    "screened=${tested.get()}/$total working=${ok.size} " +
                    "exitChecked=${exitChecked.size} verified=${verifiedLock.size}",
            )
            return emptyList()
        }
        val now = System.currentTimeMillis()
        val fresh = winners.sortedBy { it.second }.map { (c, delay) -> AutoRankedEntry(c.uri, delay, now) }
        val merged = AutoRanking.merge(store.ranking(key), fresh, now)
        store.saveRanking(key, merged)
        winners.minByOrNull { it.second }?.first?.takeIf { it.cleanIp }?.let { best ->
            edgePoolStore.saveChampion(fingerprint, ProxyProfile.AUTO_ID, MciEdge(best.address, 443, "auto-clean", 1))
        }
        AutoBootstrapStore.stage(AutoStage.TEST, AutoStageState.DONE, "${winners.size} OK · ${fresh.first().delayMs} ms")
        XrayLiveFlow.done(XrayFlowStageId.BATCH, "${tested.get()}/$total · ${winners.size} OK")
        XrayLiveFlow.done(
            XrayFlowStageId.RANKING,
            "${merged.size} کانفیگ · بهترین ${fresh.first().delayMs} ms",
            fresh.take(3).mapIndexed { i, e -> "#${i + 1}" to "${e.delayMs} ms · ${PatternihaList.displayName(e.uri)}" },
        )
        log("AUTO ranked ${merged.size} configs for network+lock=${lock.ifBlank { "auto" }} operator=$carrier; best=${fresh.first().delayMs}ms ${PatternihaList.displayName(fresh.first().uri)}")
        return merged
    }

    /**
     * Real exit countries of several screened candidates through ONE
     * throwaway batch core, lookups in parallel. This is the locked
     * scan's verdict step for any selected country: only a candidate
     * whose traffic really exits in the lock may be ranked for it.
     */
    private suspend fun verifyExitCountries(
        candidates: List<AutoCandidate>,
        prepared: List<Prepared>,
        settings: AdvancedSettingsData,
    ): Map<String, String?> {
        val byUri = prepared.associateBy { it.candidate.uri }
        val targets = candidates.mapNotNull { byUri[it.uri] }
        if (targets.isEmpty()) return emptyMap()
        val ports = targets.map { ServerSocket(0).use { s -> s.localPort } }
        val routes = targets.mapIndexed { i, p ->
            MciXrayBatchRoute(
                tag = "exitverify$i",
                edge = MciEdge(p.direct.address, p.direct.port, "auto", 1),
                settings = settings.copy(
                    connectionMode = CONNECTION_MODE_PROXY,
                    socksAddress = "127.0.0.1",
                    socksPort = ports[i],
                    socksUdp = false,
                ).validated(),
                runtimeOptions = MciXrayRuntimeOptions(
                    identityOverride = p.direct.identity,
                    finalmaskEnabled = false,
                    preserveEmptyAlpn = true,
                    preserveTransportFields = true,
                    quietLogging = true,
                ),
            )
        }
        val core = MciXrayCore(appContext)
        return try {
            core.startBatch(routes, targets.first().profile)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val jobs = targets.mapIndexed { i, p ->
                    scope.async {
                        p.candidate.uri to runCatching {
                            ExitIpInfoRepository.get(appContext)
                                .lookupCountryFastBlocking(ports[i], LOCK_VERIFY_BUDGET_MS)
                                ?.countryCode?.trim()?.uppercase()?.ifBlank { null }
                        }.getOrNull()
                    }
                }
                withTimeoutOrNull(LOCK_VERIFY_BUDGET_MS) {
                    jobs.map { it.await() }.toMap()
                } ?: emptyMap<String, String?>().also {
                    log("AUTO exit verify budget ${LOCK_VERIFY_BUDGET_MS}ms reached for ${targets.size} candidates")
                }
            } finally {
                scope.cancel()
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log("AUTO exit verify batch failed: ${e.message}")
            emptyMap()
        } finally {
            runCatching { core.stop() }
        }
    }

    /**
     * Real exit country of one candidate through a throwaway batch core
     * (SOCKS-only). Cloudflare configs have no country metadata, so under
     * a lock this is the only honest way to know where they exit.
     */
    suspend fun verifyExitCountry(
        uri: String,
        snapshot: UnderlyingNetworkSnapshot,
        settings: AdvancedSettingsData,
        systemDns: List<InetAddress>,
    ): String? {
        val runtimeUri = withEchKey(uri, snapshot, systemDns, HashMap())
        val profile = runCatching { ProfileUriParser.parse(runtimeUri) }.getOrNull() ?: return null
        val direct = runCatching { DirectCompatProfileParser.parse(profile) }.getOrNull() ?: return null
        val port = ServerSocket(0).use { it.localPort }
        val route = MciXrayBatchRoute(
            tag = "exitverify",
            edge = MciEdge(direct.address, direct.port, "auto", 1),
            settings = settings.copy(
                connectionMode = CONNECTION_MODE_PROXY,
                socksAddress = "127.0.0.1",
                socksPort = port,
                socksUdp = false,
            ).validated(),
            runtimeOptions = MciXrayRuntimeOptions(
                identityOverride = direct.identity,
                finalmaskEnabled = false,
                preserveEmptyAlpn = true,
                preserveTransportFields = true,
                quietLogging = true,
            ),
        )
        val core = MciXrayCore(appContext)
        return try {
            core.startBatch(listOf(route), profile)
            val info = ExitIpInfoRepository.get(appContext)
                .lookupCountryFastBlocking(port, LOCK_VERIFY_BUDGET_MS)
            info?.countryCode?.trim()?.uppercase()?.ifBlank { null }
                .also { log("AUTO Xray exit verify ${PatternihaList.displayName(uri)} -> ${it ?: "unknown"}") }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log("AUTO Xray exit verify failed: ${e.message}")
            null
        } finally {
            runCatching { core.stop() }
        }
    }

    /**
     * Parallel clean-IP/config scan while Auto connects (Armin's request):
     * refreshes the config list, screens candidates and records the
     * ranking + clean-IP champion so engines and the next connect feed
     * on verified results. Best-effort; never blocks the race.
     */
    suspend fun backgroundScan(
        snapshot: UnderlyingNetworkSnapshot,
        settings: AdvancedSettingsData,
        systemDns: List<InetAddress>,
        lockCountry: String,
        onNote: (String) -> Unit,
        force: Boolean = false,
    ) {
        val lock = lockCountry.trim().uppercase()
        val carrier = snapshot.fingerprint.carrierClass.ifBlank { "unknown" }
        onNote(
            if (lock.isEmpty()) {
                "در حال اسکن آی‌پی تمیز و کانفیگ برای اینترنت شما ($carrier)… / " +
                    "Scanning clean IPs & configs for your network ($carrier)…"
            } else {
                "در حال اسکن آی‌پی تمیز و کانفیگ $lock برای اینترنت شما ($carrier)… / " +
                    "Scanning clean IPs & $lock configs for your network ($carrier)…"
            },
        )
        log("AUTO parallel clean-IP/config scan started lock=${lock.ifBlank { "auto" }} operator=$carrier")
        val ranked = runCatching { bootstrap(snapshot, settings, systemDns, lockCountry, force) }
            .getOrDefault(emptyList())
        if (ranked.isNotEmpty()) {
            onNote(
                "اسکن موازی: ${ranked.size} کانفیگ تأییدشده" +
                    (if (lock.isEmpty()) "" else " با خروجی $lock") +
                    " · بهترین ${ranked.first().delayMs}ms / ${ranked.size} verified configs" +
                    (if (lock.isEmpty()) "" else " exiting in $lock") +
                    ", best ${ranked.first().delayMs}ms",
            )
            log("AUTO background scan ranked ${ranked.size} configs (best ${ranked.first().delayMs}ms)")
        } else {
            onNote(
                if (lock.isEmpty()) {
                    "اسکن موازی: کانفیگ سالمی پیدا نشد / no verified config found"
                } else {
                    "اسکن موازی: کانفیگ با خروجی تأییدشده $lock پیدا نشد / no verified $lock-exit config found"
                },
            )
            log("AUTO parallel clean-IP/config scan finished: 0 verified")
        }
    }

    /**
     * After a connect: a ~256 KB download through the top cached configs in a separate batch core
     * (the active tunnel keeps its own core), so the next connect ranks by delay and real speed.
     * At most once per network per [SPEED_INTERVAL_MS]; [stillWanted] stops it on disconnect or
     * screen off.
     */
    suspend fun measureSpeeds(
        snapshot: UnderlyingNetworkSnapshot,
        settings: AdvancedSettingsData,
        systemDns: List<InetAddress>,
        stillWanted: () -> Boolean,
    ) {
        val key = networkKey(snapshot)
        val now = System.currentTimeMillis()
        if (now - store.speedTestedAt(key) in 0 until SPEED_INTERVAL_MS) return
        val top = healthy(snapshot, now).take(SPEED_CONFIGS)
        if (top.isEmpty() || !stillWanted()) return
        store.markSpeedTested(key, now)
        val prepared = top.mapNotNull { e ->
            val uri = withEchKey(e.uri, snapshot, systemDns, HashMap())
            runCatching {
                val profile = ProfileUriParser.parse(uri)
                val direct = DirectCompatProfileParser.parse(profile) ?: return@runCatching null
                e.uri to Pair(profile, direct)
            }.getOrNull()
        }
        if (prepared.isEmpty()) return
        val ports = prepared.map { ServerSocket(0).use { s -> s.localPort } }
        val routes = prepared.mapIndexed { i, (_, pd) ->
            MciXrayBatchRoute(
                tag = "speed$i",
                edge = MciEdge(pd.second.address, pd.second.port, "auto", 1),
                settings = settings.copy(
                    connectionMode = CONNECTION_MODE_PROXY,
                    socksAddress = "127.0.0.1",
                    socksPort = ports[i],
                    socksUdp = false,
                ).validated(),
                runtimeOptions = MciXrayRuntimeOptions(
                    identityOverride = pd.second.identity,
                    finalmaskEnabled = false,
                    preserveEmptyAlpn = true,
                    preserveTransportFields = true,
                    quietLogging = true,
                ),
            )
        }
        val core = MciXrayCore(appContext)
        val speeds = HashMap<String, Long>()
        try {
            core.startBatch(routes, prepared.first().second.first)
            // One at a time: low impact on the live tunnel, and each sample is not shared.
            for ((i, entry) in prepared.withIndex()) {
                coroutineContext.ensureActive()
                if (!stillWanted()) break
                val kbps = runCatching { download(ports[i]) }.getOrNull() ?: continue
                speeds[entry.first] = kbps
                log("AUTO speed ${PatternihaList.displayName(entry.first)}: $kbps kbit/s")
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log("AUTO speed test skipped: ${e.message}")
        } finally {
            runCatching { core.stop() }
        }
        if (speeds.isNotEmpty()) store.update(key) { AutoRanking.withSpeed(it, speeds) }
    }

    /** kbit/s of a [SPEED_BYTES] HTTPS download through the SOCKS port. */
    private fun download(port: Int): Long? {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
        Socket(proxy).use { raw ->
            raw.soTimeout = SPEED_TIMEOUT_MS
            raw.connect(InetSocketAddress.createUnresolved(SPEED_HOST, 443), SPEED_TIMEOUT_MS)
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(raw, SPEED_HOST, 443, true) as SSLSocket
            tls.use {
                it.startHandshake()
                it.outputStream.apply {
                    write("GET /__down?bytes=$SPEED_BYTES HTTP/1.1\r\nHost: $SPEED_HOST\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    flush()
                }
                val input = it.inputStream
                if (!statusLine(input).contains(" 200")) return null
                val started = SystemClock.elapsedRealtime()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (total < SPEED_BYTES) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                }
                val ms = (SystemClock.elapsedRealtime() - started).coerceAtLeast(1)
                if (total < SPEED_BYTES / 2) return null
                return total * 8 / ms
            }
        }
    }

    private suspend fun withEchKey(
        uri: String,
        snapshot: UnderlyingNetworkSnapshot,
        systemDns: List<InetAddress>,
        cache: MutableMap<String, String>,
    ): String {
        val ech = PatternihaList.echValue(uri)
        if (ech.isBlank() || EchDns.isBase64List(ech)) return uri
        val key = cache.getOrPut(ech) {
            EchKeyResolver(store, snapshot.network, systemDns).resolve(ech).value
        }
        return if (key.isNotBlank() && key != ech) PatternihaList.withEchKey(uri, key) else uri
    }

    private suspend fun testBatch(
        batch: List<Prepared>,
        settings: AdvancedSettingsData,
        depth: Int,
        onTested: () -> Unit,
    ): List<Pair<AutoCandidate, Long>> {
        if (batch.isEmpty()) return emptyList()
        val ports = batch.map { ServerSocket(0).use { s -> s.localPort } }
        val routes = batch.mapIndexed { i, p ->
            MciXrayBatchRoute(
                tag = "auto$i",
                edge = MciEdge(p.direct.address, p.direct.port, "auto", 1),
                settings = settings.copy(
                    connectionMode = CONNECTION_MODE_PROXY,
                    socksAddress = "127.0.0.1",
                    socksPort = ports[i],
                    socksUdp = false,
                ).validated(),
                runtimeOptions = MciXrayRuntimeOptions(
                    identityOverride = p.direct.identity,
                    finalmaskEnabled = false,
                    preserveEmptyAlpn = true,
                    preserveTransportFields = true,
                    quietLogging = true,
                ),
            )
        }
        val core = MciXrayCore(appContext)
        val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val started = runCatching { core.startBatch(routes, batch.first().profile, logLevel = BATCH_LOG_LEVEL) }
            if (started.isFailure) {
                log("AUTO batch of ${batch.size} failed to start: ${started.exceptionOrNull()?.message}")
                runCatching { core.stop() }
                if (depth >= 2 || batch.size <= 2) {
                    batch.forEach { onTested() }
                    return emptyList()
                }
                val half = batch.size / 2
                return testBatch(batch.take(half), settings, depth + 1, onTested) +
                    testBatch(batch.drop(half), settings, depth + 1, onTested)
            }
            val results = ConcurrentHashMap<Int, Long>()
            val jobs = batch.indices.map { i ->
                probeScope.launch {
                    val r = runCatching { realDelay(ports[i]) }
                    r.getOrNull()?.let { results[i] = it }
                        ?: log("AUTO probe auto$i ${batch[i].candidate.variant} ${PatternihaList.displayName(batch[i].candidate.uri)} failed: ${r.exceptionOrNull()?.let { it::class.java.simpleName + " " + it.message } ?: "bad status"}")
                    onTested()
                }
            }
            withTimeoutOrNull(TEST_BUDGET_MS) { jobs.joinAll() }
            log("AUTO batch ${batch.size}: ${results.size} OK")
            return results.map { (i, delay) -> batch[i].candidate to delay }
        } finally {
            probeScope.cancel()
            runCatching { core.stop() }
        }
    }

    /** gstatic generate_204 through the route (its time is the real delay), then one HTTPS page. */
    private fun realDelay(port: Int): Long? {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
        val started = SystemClock.elapsedRealtime()
        Socket(proxy).use { s ->
            s.soTimeout = PROBE_TIMEOUT_MS
            s.connect(InetSocketAddress.createUnresolved("www.gstatic.com", 80), PROBE_TIMEOUT_MS)
            s.getOutputStream().apply {
                write("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                flush()
            }
            if (!statusLine(s.getInputStream()).contains(" 204")) return null
        }
        val delay = SystemClock.elapsedRealtime() - started
        // The 204 through the tunnel is the pass criterion; the HTTPS page is a best-effort extra
        // that only penalises the delay when it fails (it used to reject working routes).
        val pageOk = runCatching { pageCheck(proxy) }.getOrDefault(false)
        return if (pageOk) delay else delay + PAGE_PENALTY_MS
    }

    private fun pageCheck(proxy: Proxy): Boolean {
        Socket(proxy).use { raw ->
            raw.soTimeout = PAGE_TIMEOUT_MS
            raw.connect(InetSocketAddress.createUnresolved(PAGE_HOST, 443), PAGE_TIMEOUT_MS)
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(raw, PAGE_HOST, 443, true) as SSLSocket
            ssl.use { tls ->
                tls.startHandshake()
                tls.outputStream.apply {
                    write("GET /robots.txt HTTP/1.1\r\nHost: $PAGE_HOST\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    flush()
                }
                val status = statusLine(tls.inputStream)
                return Regex("^HTTP/\\d(?:\\.\\d)? [23]\\d\\d").containsMatchIn(status)
            }
        }
    }

    private fun statusLine(input: InputStream): String {
        val out = StringBuilder()
        while (out.length < 256) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) break
            out.append(b.toChar())
        }
        return out.toString()
    }

    private fun dpiLabel(dpi: DpiType) = when (dpi) {
        DpiType.SNI -> "SNI"
        DpiType.IP -> "IP"
        DpiType.UNKNOWN -> "?"
    }

    private fun log(message: String) = runCatching {
        AppLogRepository.info(LogSource.ADAPTIVE, message)
        android.util.Log.i("UAC-SNI", message)
    }

    companion object {
        const val BATCH_SIZE = 24
        const val MAX_BATCHES = 2
        const val MAX_LOCK_BATCHES = 3
        const val MAX_CANDIDATES = 48
        const val MAX_LOCK_CANDIDATES = 72
        const val ENOUGH_WORKING = 3
        const val LOCK_VERIFY_PER_BATCH = 8
        const val LOCK_VERIFY_BUDGET_MS = 6_000L
        const val RECENT_SCAN_TTL_MS = 120_000L
        const val PREPARE_RESERVE_FACTOR = 4
        const val TEST_BUDGET_MS = 7_000L
        // 7s made every dead config burn a full batch budget twice;
        // a working tunnel answers generate_204 well inside 4.5s.
        const val PROBE_TIMEOUT_MS = 4_500
        const val PAGE_PENALTY_MS = 1_500L
        const val PAGE_TIMEOUT_MS = 2_000
        const val SPEED_INTERVAL_MS = 6L * 60 * 60 * 1000
        const val SPEED_CONFIGS = 3
        const val SPEED_BYTES = 262_144L
        const val SPEED_TIMEOUT_MS = 12_000
        private const val SPEED_HOST = "speed.cloudflare.com"
        /** Set to "debug" to see each batch outbound error in logcat. */
        const val BATCH_LOG_LEVEL = "warning"
        const val CLEAN_IP_SOURCES = 6
        const val LOCK_CLEAN_IP_SOURCES = 10
        const val CLEAN_IP_ALTERNATES = 8
        const val CLEAN_IP_POOL = 40
        const val CLEAN_IP_SAMPLE = 24
        const val CLEAN_IP_TIMEOUT_MS = 1_500
        private const val PAGE_HOST = "www.google.com"
        val DEFAULT_CLEAN_IPS = AutoLockScan.DEFAULT_SEEDS
    }
}