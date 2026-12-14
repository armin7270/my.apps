package com.tipstopnetwork.app.vpn

import com.tipstopnetwork.app.engine.direct.DirectStatusStore

import android.content.Context
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeStore
import com.tipstopnetwork.app.engine.auto.AutoModeStore
import com.tipstopnetwork.app.engine.auto.AutoRaceStore
import com.tipstopnetwork.app.engine.pow.PowCoreConfig
import com.tipstopnetwork.app.engine.pow.PowEngineStore
import com.tipstopnetwork.app.engine.pow.PowLiveExit
import com.tipstopnetwork.app.engine.tor.TorEngineStore
import com.tipstopnetwork.app.logging.AppLogRepository
import com.tipstopnetwork.app.logging.LogSource
import com.tipstopnetwork.app.mci.MciConfig
import com.tipstopnetwork.app.settings.AdvancedSettingsStore
import com.tipstopnetwork.app.settings.CONNECTION_MODE_PROXY
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class ExitIpInfo(
    val ipAddress: String,
    val isp: String,
    val city: String,
    val region: String,
    val country: String,
    val countryCode: String,
    val provider: String,
    val fetchedAtMs: Long,
    /** Exit-point coordinates for the home "My Location" map card (0.0 = unknown). */
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
)

data class ExitIpInfoState(
    val profileId: String? = null,
    val info: ExitIpInfo? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)






class ExitIpInfoRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val settingsStore = AdvancedSettingsStore(appContext)
    private val engineModeStore = EngineModeStore.get(appContext)
    private val torEngineStore = TorEngineStore.get(appContext)
    private val powEngineStore = PowEngineStore.get(appContext)
    private val refreshMutex = Mutex()
    @Volatile private var seededEngine: EngineMode? = null
    @Volatile private var seededInfo: ExitIpInfo? = null
    @Volatile private var lastFailureAtMs = 0L
    @Volatile private var lastFailureLogMs = 0L

    /**
     * The service already verified this exit through the active tunnel
     * (Auto lock verification); reuse it for the location card instead
     * of a second lookup that can fail or hit the wrong SOCKS port.
     */
    fun seedVerifiedExit(engine: EngineMode, info: ExitIpInfo) {
        seededEngine = engine
        seededInfo = info
    }

    @Volatile private var activeSocksEngine: EngineMode? = null
    @Volatile private var activeSocksPort: Int = 0

    /**
     * The service registers the LIVE engine's real SOCKS port on every
     * connect (Auto winner included). Refresh must use it: deriving the
     * port from stored settings sent Tor-winner lookups to the Xray
     * port, where they failed while Tor was carrying traffic (US log).
     */
    fun registerActiveSocks(engine: EngineMode, port: Int) {
        activeSocksEngine = engine
        activeSocksPort = port
    }

    fun clearActiveSocks(engine: EngineMode? = null) {
        if (engine == null || activeSocksEngine == engine) {
            activeSocksEngine = null
            activeSocksPort = 0
        }
    }

    /** Auto winner when Auto is on, else the stored engine selection. */
    private fun activeEngine(): EngineMode {
        // Live registered SOCKS wins: during Auto fast-reconnect the
        // race winner is not published yet, so stored/Xray was used
        // for Tor lookups and failed on the wrong port.
        activeSocksEngine?.takeIf { activeSocksPort > 0 }?.let { return it }
        val stored = engineModeStore.snapshot()
        return if (AutoModeStore.get(appContext).snapshot()) {
            AutoRaceStore.snapshot.value.winner ?: stored
        } else {
            stored
        }
    }
    private val mutableState = MutableStateFlow(ExitIpInfoState())

    val state: StateFlow<ExitIpInfoState> = mutableState.asStateFlow()

    suspend fun refresh(profileId: String, force: Boolean = false) {
        refreshMutex.withLock {
            val engine = activeEngine()
            val powWarpOnly = engine.isPow && PowLiveExit.warpOnly
            val exitCountry = when {
                engine.isTor -> torEngineStore.snapshot().exitCountryCode
                powWarpOnly -> ""
                engine.isPow -> powEngineStore.snapshot().exitCountryCode
                else -> ""
            }
            val lookupId = lookupId(
                profileId = profileId,
                torEngine = engine.isTor,
                exitCountryCode = exitCountry,
                powEngine = engine.isPow,
                powWarpOnly = powWarpOnly,
                directModeKey = DirectStatusStore.status.value.exitLookupKey.takeIf { engine.isDirect },
                panelEngine = engine.isPanel,
                sshEngine = engine.isSsh,
            )
            val now = System.currentTimeMillis()
            val memoryInfo = mutableState.value
                .takeIf { it.profileId == lookupId }
                ?.info
            val cachedInfo = memoryInfo ?: readCache(lookupId)
            if (!force && cachedInfo != null && now - cachedInfo.fetchedAtMs <= CACHE_TTL_MS) {
                mutableState.value = ExitIpInfoState(profileId = lookupId, info = cachedInfo)
                return
            }

            val seeded = seededInfo?.takeIf {
                seededEngine == engine &&
                    now - it.fetchedAtMs <= CACHE_TTL_MS
            }
            if (seeded != null) {
                writeCache(lookupId, seeded)
                mutableState.value = ExitIpInfoState(profileId = lookupId, info = seeded)
                return
            }
            if (!force && now - lastFailureAtMs < FAILURE_BACKOFF_MS) {
                mutableState.value = ExitIpInfoState(
                    profileId = lookupId,
                    info = cachedInfo,
                    errorMessage = mutableState.value.errorMessage,
                )
                return
            }
            mutableState.value = ExitIpInfoState(
                profileId = lookupId,
                info = cachedInfo,
                isLoading = true,
            )
            val socks = when {
                activeSocksEngine == engine && activeSocksPort > 0 ->
                    MciConfig.LOCAL_SOCKS_ADDRESS to activeSocksPort
                engine.isTor -> {
                    val tor = torEngineStore.snapshot()
                    MciConfig.LOCAL_SOCKS_ADDRESS to tor.socksPort
                }
                engine.isPow -> {
                    val settings = settingsStore.snapshot().validated()
                    val port = if (settings.connectionMode == CONNECTION_MODE_PROXY) {
                        settings.socksPort
                    } else {
                        PowLiveExit.tunSocksPort()
                    }
                    MciConfig.LOCAL_SOCKS_ADDRESS to port
                }
                else -> {
                    val settings = settingsStore.snapshot().validated()
                    settings.socksAddress to settings.socksPort
                }
            }
            val timeoutMs = if (engine.isTor || engine.isPow) TOR_LOOKUP_TIMEOUT_MS else LOOKUP_TIMEOUT_MS
            val via = when {
                engine.isTor -> "Tor SOCKS"
                powWarpOnly -> "TIP PoW WARP SOCKS"
                engine.isPow -> "TIP PoW SOCKS"
                engine.isPanel -> "TIP Panel SOCKS"
                engine.isSsh -> "TIP SSH SOCKS"
                else -> "Xray SOCKS"
            }
            try {
                val result = withContext(Dispatchers.IO) {
                    lookupThroughSocks(socks.first, socks.second, timeoutMs)
                }
                val wanted = exitCountry.trim().lowercase()
                val got = result.countryCode.trim().lowercase()
                val mismatch = (engine.isTor || engine.isPow) && wanted.isNotEmpty() && got.isNotEmpty() && got != wanted
                if (!mismatch) {
                    writeCache(lookupId, result)
                }
                mutableState.value = ExitIpInfoState(profileId = lookupId, info = result)
                AppLogRepository.info(
                    LogSource.APP,
                    "Exit IP info refreshed via $via: ip=${result.ipAddress} country=${result.countryCode} " +
                        "provider=${result.provider}" + if (mismatch) " (waiting for ExitNodes {$wanted})" else "",
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val detail = error.message.orEmpty().replace(Regex("\\s+"), " ").trim().take(120)
                val message = if (detail.isBlank()) error.javaClass.simpleName else detail
                mutableState.value = ExitIpInfoState(
                    profileId = lookupId,
                    info = cachedInfo,
                    errorMessage = message,
                )
                lastFailureAtMs = System.currentTimeMillis()
                if (lastFailureAtMs - lastFailureLogMs >= FAILURE_LOG_THROTTLE_MS) {
                    lastFailureLogMs = lastFailureAtMs
                    AppLogRepository.warning(LogSource.APP, "Exit IP lookup through $via failed", error)
                }
            }
        }
    }

    /** One-off exit lookup through an arbitrary loopback SOCKS port (Geph verification). */
    fun lookupViaBlocking(socksPort: Int): ExitIpInfo? =
        runCatching { lookupThroughSocks("127.0.0.1", socksPort, 4_000) }.getOrNull()

    /**
     * Fast country verdict for scan/probe verification: race the geo
     * providers AND Cloudflare trace in parallel, first real answer
     * wins, hard-capped. Sequential providers (4s each, then trace,
     * then enrichment) blew the scan's 10s verify budget and reported
     * a working exit as "unknown" (US log).
     */
    fun lookupCountryFastBlocking(socksPort: Int, budgetMs: Long = 4_500L): ExitIpInfo? {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
        val perTryMs = budgetMs.coerceIn(1_000L, 6_000L).toInt()
        val attempts: List<() -> ExitIpInfo> = listOf(
            { parseIpWhoIs(fetchJson("https://ipwho.is/", proxy, perTryMs)) },
            { parseIpApi(fetchJson("https://ipapi.co/json/", proxy, perTryMs)) },
            {
                val body = fetchJson("https://www.cloudflare.com/cdn-cgi/trace", proxy, perTryMs)
                var ip = ""; var loc = ""
                body.lineSequence().forEach { line ->
                    when {
                        line.startsWith("ip=") -> ip = line.substringAfter("=").trim()
                        line.startsWith("loc=") -> loc = line.substringAfter("=").trim().uppercase()
                    }
                }
                check(ip.isNotBlank() && loc.isNotBlank()) { "trace incomplete" }
                ExitIpInfo(ip, "", "", "", countryNameFor(loc), loc,
                    "cloudflare-trace", System.currentTimeMillis())
            },
        )
        val pool = java.util.concurrent.Executors.newFixedThreadPool(attempts.size) { r ->
            Thread(r, "exit-lookup").apply { isDaemon = true }
        }
        return try {
            val futures = attempts.map { attempt ->
                pool.submit<ExitIpInfo?> { runCatching { attempt() }.getOrNull() }
            }
            val deadline = System.currentTimeMillis() + budgetMs
            var result: ExitIpInfo? = null
            while (result == null && System.currentTimeMillis() < deadline) {
                result = futures.firstNotNullOfOrNull { f ->
                    if (f.isDone) runCatching { f.get() }.getOrNull() else null
                }
                if (result == null) {
                    if (futures.all { it.isDone }) break
                    Thread.sleep(50)
                }
            }
            result
        } finally {
            pool.shutdownNow()
        }
    }

    private fun lookupThroughSocks(socksAddress: String, socksPort: Int, timeoutMs: Int): ExitIpInfo {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(socksAddress, socksPort))
        // Full-geo providers first: one request returns everything when they work.
        val who = runCatchingNonCancellation {
            parseIpWhoIs(fetchJson("https://ipwho.is/", proxy, timeoutMs))
        }
        if (who.isSuccess) return who.getOrThrow()
        val api = runCatchingNonCancellation {
            parseIpApi(fetchJson("https://ipapi.co/json/", proxy, timeoutMs))
        }
        if (api.isSuccess) return api.getOrThrow()
        // Both geo providers refused (e.g. HTTP 403 from a WARP exit — seen with the
        // Direct engine on 2026-12-08). Fall back to Cloudflare's trace, which answers
        // from the same network the exit lives on: it yields the exit IP + country
        // code, then by-IP providers enrich it with city/region/coordinates.
        var ip = ""
        var countryCode = ""
        runCatchingNonCancellation {
            fetchJson("https://www.cloudflare.com/cdn-cgi/trace", proxy, timeoutMs)
        }.getOrNull()?.let { body ->
            for (line in body.lineSequence()) {
                val idx = line.indexOf('=')
                if (idx <= 0) continue
                when (line.substring(0, idx).trim()) {
                    "ip" -> ip = line.substring(idx + 1).trim()
                    "loc" -> countryCode = line.substring(idx + 1).trim().uppercase()
                }
            }
        }
        if (ip.isBlank()) {
            ip = runCatchingNonCancellation {
                fetchJson("https://api.ipify.org", proxy, timeoutMs).trim()
            }.getOrNull().orEmpty()
        }
        check(ip.isNotBlank()) { "Exit IP providers unreachable" }
        enrichByIp(ip, proxy, timeoutMs)?.let { enriched ->
            return if (enriched.countryCode.isBlank() && countryCode.isNotBlank()) {
                enriched.copy(
                    countryCode = countryCode,
                    country = enriched.country.ifBlank { countryNameFor(countryCode) },
                )
            } else {
                enriched
            }
        }
        return ExitIpInfo(
            ipAddress = ip,
            isp = "",
            city = "",
            region = "",
            country = countryNameFor(countryCode),
            countryCode = countryCode,
            provider = "cloudflare-trace",
            fetchedAtMs = System.currentTimeMillis(),
        )
    }

    /** Best-effort geo enrichment for an already-known exit IP; null when all refuse. */
    private fun enrichByIp(ip: String, proxy: Proxy, timeoutMs: Int): ExitIpInfo? {
        val attempts: List<() -> ExitIpInfo> = listOf(
            { parseIpWhoIs(fetchJson("https://ipwho.is/$ip", proxy, timeoutMs)) },
            {
                parseIpApiCom(
                    fetchJson(
                        "http://ip-api.com/json/$ip?fields=status,message,country,countryCode,regionName,city,lat,lon,isp,query",
                        proxy,
                        timeoutMs,
                    ),
                )
            },
            { parseIpInfo(fetchJson("https://ipinfo.io/$ip/json", proxy, timeoutMs)) },
        )
        for (attempt in attempts) {
            val result = runCatchingNonCancellation(attempt)
            if (result.isSuccess) return result.getOrThrow()
        }
        return null
    }

    private fun parseIpApiCom(payload: String): ExitIpInfo {
        val json = JSONObject(payload)
        check(json.optString("status") == "success") { json.optString("message", "Lookup failed") }
        return requireUsable(
            ExitIpInfo(
                ipAddress = json.optString("query"),
                isp = json.optString("isp"),
                city = json.optString("city"),
                region = json.optString("regionName"),
                country = json.optString("country"),
                countryCode = json.optString("countryCode").uppercase(),
                provider = "ip-api.com",
                fetchedAtMs = System.currentTimeMillis(),
                latitude = json.optDouble("lat", 0.0),
                longitude = json.optDouble("lon", 0.0),
            ),
        )
    }

    private fun parseIpInfo(payload: String): ExitIpInfo {
        val json = JSONObject(payload)
        val loc = json.optString("loc")
        val latitude = loc.substringBefore(",").toDoubleOrNull() ?: 0.0
        val longitude = if (loc.contains(",")) loc.substringAfter(",").toDoubleOrNull() ?: 0.0 else 0.0
        val code = json.optString("country").uppercase()
        return requireUsable(
            ExitIpInfo(
                ipAddress = json.optString("ip"),
                isp = json.optString("org"),
                city = json.optString("city"),
                region = json.optString("region"),
                country = countryNameFor(code),
                countryCode = code,
                provider = "ipinfo.io",
                fetchedAtMs = System.currentTimeMillis(),
                latitude = latitude,
                longitude = longitude,
            ),
        )
    }

    private fun countryNameFor(code: String): String =
        if (code.isBlank()) "" else java.util.Locale("", code).getDisplayCountry(java.util.Locale.ENGLISH)
    private fun fetchJson(url: String, proxy: Proxy, timeoutMs: Int): String {
        val connection = URL(url).openConnection(proxy) as HttpURLConnection
        return try {
            connection.requestMethod = "GET"
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("User-Agent", "TipsTopNetwork/0.1")
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val payload = stream?.buffered()?.use { input ->
                val output = ByteArrayOutputStream(2_048)
                val buffer = ByteArray(2_048)
                while (output.size() < MAX_RESPONSE_BYTES) {
                    val read = input.read(buffer, 0, minOf(buffer.size, MAX_RESPONSE_BYTES - output.size()))
                    if (read < 0) break
                    if (read > 0) output.write(buffer, 0, read)
                }
                output.toString(Charsets.UTF_8.name())
            }.orEmpty()
            check(code in 200..299) { "HTTP $code" }
            check(payload.isNotBlank()) { "Empty response" }
            payload
        } finally {
            connection.disconnect()
        }
    }

    private fun parseIpWhoIs(payload: String): ExitIpInfo {
        val json = JSONObject(payload)
        check(json.optBoolean("success", false)) { json.optString("message", "Lookup failed") }
        val connection = json.optJSONObject("connection")
        return requireUsable(
            ExitIpInfo(
                ipAddress = json.optString("ip"),
                isp = connection?.optString("isp").orEmpty()
                    .ifBlank { connection?.optString("org").orEmpty() },
                city = json.optString("city"),
                region = json.optString("region"),
                country = json.optString("country"),
                countryCode = json.optString("country_code").uppercase(),
                provider = "ipwho.is",
                fetchedAtMs = System.currentTimeMillis(),
                latitude = json.optDouble("latitude", 0.0),
                longitude = json.optDouble("longitude", 0.0),
            ),
        )
    }

    private fun parseIpApi(payload: String): ExitIpInfo {
        val json = JSONObject(payload)
        check(!json.optBoolean("error", false)) { json.optString("reason", "Lookup failed") }
        return requireUsable(
            ExitIpInfo(
                ipAddress = json.optString("ip"),
                isp = json.optString("org"),
                city = json.optString("city"),
                region = json.optString("region"),
                country = json.optString("country_name"),
                countryCode = json.optString("country_code").uppercase(),
                provider = "ipapi.co",
                fetchedAtMs = System.currentTimeMillis(),
                latitude = json.optDouble("latitude", 0.0),
                longitude = json.optDouble("longitude", 0.0),
            ),
        )
    }

    private fun requireUsable(info: ExitIpInfo): ExitIpInfo {
        check(info.ipAddress.isNotBlank()) { "Missing public IP" }
        return info
    }

    private fun readCache(profileId: String): ExitIpInfo? {
        val raw = prefs.getString(cacheKey(profileId), null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            ExitIpInfo(
                ipAddress = json.optString("ip"),
                isp = json.optString("isp"),
                city = json.optString("city"),
                region = json.optString("region"),
                country = json.optString("country"),
                countryCode = json.optString("countryCode"),
                provider = json.optString("provider"),
                fetchedAtMs = json.optLong("fetchedAtMs"),
                latitude = json.optDouble("lat", 0.0),
                longitude = json.optDouble("lon", 0.0),
            ).takeIf { it.ipAddress.isNotBlank() && it.fetchedAtMs > 0L }
        }.getOrNull()
    }

    private fun writeCache(profileId: String, info: ExitIpInfo) {
        prefs.edit().putString(
            cacheKey(profileId),
            JSONObject()
                .put("ip", info.ipAddress)
                .put("isp", info.isp)
                .put("city", info.city)
                .put("region", info.region)
                .put("country", info.country)
                .put("countryCode", info.countryCode)
                .put("provider", info.provider)
                .put("fetchedAtMs", info.fetchedAtMs)
                .put("lat", info.latitude)
                .put("lon", info.longitude)
                .toString(),
        ).apply()
    }

    private fun cacheKey(profileId: String): String = "$CACHE_PREFIX${profileId.hashCode().toUInt().toString(16)}"

    companion object {
        private const val PREFS = "exit_ip_info_cache_v1"
        private const val CACHE_PREFIX = "profile:"
        private const val LOOKUP_TIMEOUT_MS = 5_000
        private const val TOR_LOOKUP_TIMEOUT_MS = 15_000
        private const val MAX_RESPONSE_BYTES = 128 * 1_024
        private const val CACHE_TTL_MS = 10L * 60L * 1_000L
        private const val FAILURE_BACKOFF_MS = 30_000L
        private const val FAILURE_LOG_THROTTLE_MS = 60_000L
        const val TOR_LOOKUP_ID = "engine:tor_webtunnel"
        const val POW_LOOKUP_ID = "engine:uac_pow"

        fun lookupId(
            profileId: String,
            torEngine: Boolean,
            exitCountryCode: String = "",
            powEngine: Boolean = false,
            powWarpOnly: Boolean = false,
            directModeKey: String? = null,
            panelEngine: Boolean = false,
            sshEngine: Boolean = false,
        ): String = when {
            torEngine -> {
                val country = exitCountryCode.trim().lowercase().ifBlank { "auto" }
                "$TOR_LOOKUP_ID:$country"
            }
            powEngine && powWarpOnly -> "$POW_LOOKUP_ID:warp"
            powEngine -> {
                val country = exitCountryCode.trim().lowercase().ifBlank { "auto" }
                "$POW_LOOKUP_ID:$country"
            }
            directModeKey != null -> "engine:uac_direct:$directModeKey"
            panelEngine -> "engine:panel"
            sshEngine -> "engine:ssh"
            else -> profileId
        }

        @Volatile private var instance: ExitIpInfoRepository? = null

        fun get(context: Context): ExitIpInfoRepository = instance ?: synchronized(this) {
            instance ?: ExitIpInfoRepository(context.applicationContext).also { instance = it }
        }

        private inline fun <T> runCatchingNonCancellation(block: () -> T): Result<T> = try {
            Result.success(block())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        }
    }
}
