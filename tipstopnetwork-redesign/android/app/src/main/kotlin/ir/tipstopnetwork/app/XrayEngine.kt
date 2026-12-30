package ir.tipstopnetwork.app

import android.content.Context
import android.content.Intent
import android.util.Base64
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Xray engine (restored, Armin 2026-12-20 22:47): user profiles
 * (vless/vmess/trojan/ss links or a subscription URL) run on the
 * libv2ray core (Xray, MPL-2.0 — licence shipped in APK assets;
 * core packaging adapted from the original app, AGPL-3.0, Floxu1,
 * see NOTICE.md). SOCKS-inbound mode: hev forwards the TUN into
 * Xray's local SOCKS and our package is disallowed from the TUN
 * so Xray's own dials bypass it (same pattern as Tor/Geph).
 * Iranian (.ir) domains route direct in the Xray routing rules.
 * No profile = honest scan result with accepted=0; connected is
 * only after real traffic + exit proof + post-TUN domain proof.
 */
class XrayEngine(private val context: Context) : NativeEngine {
    override val name: String = "xray"

    companion object {
        // Exactly 32 bytes, required by xray common/xudp.
        const val XUDP_BASE_KEY = "dGlwc3RvcG5ldHdvcmsteHJheS1iYXNla2V5LTAwMDE"
    }

    @Volatile private var controller: CoreController? = null
    @Volatile private var socksPort = -1
    @Volatile private var running = false
    @Volatile private var runningProfileRaw: String? = null
    @Volatile private var tunOwner = false
    @Volatile private var selectedProfile: XrayProfile? = null
    @Volatile private var lastPingMs = 0
    @Volatile private var traceCache: Map<String, String>? = null

    data class XrayProfile(
        val raw: String,
        val protocol: String,
        val host: String,
        val port: Int,
        val label: String,
    )

    // ------------------------------------------------------------------
    // scan: parse profiles (fetch subscription if a URL line exists),
    // real TCP latency probe per server, fastest selected.
    // ------------------------------------------------------------------
    override fun scan(lock: String?, timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        val profiles = loadProfiles(timeoutMs, cancelled)
        if (profiles.isEmpty()) {
            return mapOf(
                "checked" to 0, "total" to 0, "accepted" to 0,
                "selected" to null,
                "detail" to "no Xray profile saved; add one in Settings",
            )
        }
        // Country lock (3.0.48, device log 2026-12-30): a US lock
        // probed all 63 auto-fetched configs serially (7.5s) and
        // still selected a non-US profile. Known other-country
        // profiles are now excluded, matching-country profiles are
        // preferred over unknown-country ones, and probes run in
        // parallel so the race is not parked on Xray scanning.
        val lockCode = lock?.uppercase()?.takeIf { it.isNotBlank() && it != "BEST" }
        val tiered = profiles.map { it to countryTier(it.label, lockCode) }
        val candidates = if (lockCode == null) {
            tiered
        } else {
            tiered.filter { it.second >= 0 }
        }
        if (candidates.isEmpty()) {
            selectedProfile = null
            return mapOf(
                "checked" to 0, "total" to profiles.size, "accepted" to 0,
                "selected" to null,
                "detail" to "no Xray profile for lock $lockCode",
            )
        }
        val t0 = System.nanoTime()
        val pool = Executors.newFixedThreadPool(16)
        val probed = mutableListOf<Triple<XrayProfile, Long, Int>>()
        try {
            val futures = candidates.map { (profile, tier) ->
                pool.submit(Callable {
                    if (cancelled()) null
                    else tcpProbe(profile.host, profile.port, 1_500)
                        ?.let { Triple(profile, it, tier) }
                })
            }
            val deadlineMs = minOf(timeoutMs, 8_000L).coerceAtLeast(1_000L)
            for (future in futures) {
                if (cancelled()) throw EngineException("CANCELLED", "xray scan cancelled")
                val left = deadlineMs - (System.nanoTime() - t0) / 1_000_000
                if (left <= 0) break
                runCatching { future.get(left, TimeUnit.MILLISECONDS) }
                    .getOrNull()?.let { probed.add(it) }
            }
        } finally {
            pool.shutdownNow()
        }
        probed.sortWith(compareBy({ it.third }, { it.second }))
        selectedProfile = probed.firstOrNull()?.first
        val elapsed = (System.nanoTime() - t0) / 1_000_000
        EngineProgress.emit(
            name,
            "xray probe summary checked=${candidates.size}/${profiles.size} " +
                "reachable=${probed.size} lock=${lockCode ?: "none"} " +
                "selected=${selectedProfile?.label ?: "none"} elapsedMs=$elapsed",
        )
        return mapOf(
            "checked" to candidates.size,
            "total" to profiles.size,
            "accepted" to probed.size,
            "selected" to selectedProfile?.label,
            "detail" to if (probed.isEmpty()) {
                "no Xray server reachable"
            } else {
                "xray fastest ${selectedProfile?.label} ${probed.first().second}ms"
            },
            "acceptedPeers" to probed.take(12).map {
                mapOf("peer" to it.first.label, "pingMs" to it.second.toInt())
            },
        )
    }

    // 0 = label country matches the lock, 1 = country unknown,
    // -1 = known other country (excluded under a lock).
    private fun countryTier(label: String, lockCode: String?): Int {
        if (lockCode == null) return 0
        val country = labelCountry(label) ?: return 1
        return if (country == lockCode) 0 else -1
    }

    private fun labelCountry(label: String): String? {
        // Flag emoji: regional indicator pairs. More than one flag
        // (anycast lists) means the exit country is not certain.
        val points = label.codePoints().toArray()
        val flags = mutableListOf<String>()
        var i = 0
        while (i + 1 < points.size) {
            if (points[i] in 0x1F1E6..0x1F1FF && points[i + 1] in 0x1F1E6..0x1F1FF) {
                flags.add(
                    "" + ('A' + (points[i] - 0x1F1E6)) +
                        ('A' + (points[i + 1] - 0x1F1E6)),
                )
                i += 2
            } else {
                i++
            }
        }
        if (flags.size == 1) return if (flags[0] == "UK") "GB" else flags[0]
        if (flags.size > 1) return null
        val upper = label.uppercase()
        val names = listOf(
            "UNITED STATES" to "US", "USA" to "US", "JAPAN" to "JP",
            "SINGAPORE" to "SG", "GERMANY" to "DE", "NETHERLANDS" to "NL",
            "FRANCE" to "FR", "UNITED KINGDOM" to "GB", "CANADA" to "CA",
            "POLAND" to "PL", "LITHUANIA" to "LT", "INDONESIA" to "ID",
            "TURKEY" to "TR", "KOREA" to "KR", "AUSTRALIA" to "AU",
        )
        for ((name, code) in names) if (upper.contains(name)) return code
        val token = Regex(
            "\\b(US|JP|SG|DE|NL|FR|GB|UK|CA|PL|LT|ID|TR|AE|KR|AU|CH|SE|FI|NO|DK|ES|IT|AT|BE|CZ|RO|BG|HU|IE|NZ|BR|IN|HK|TW)\\b",
        ).find(upper)?.value
        return if (token == "UK") "GB" else token
    }

    private fun loadProfiles(timeoutMs: Long, cancelled: () -> Boolean): List<XrayProfile> {
        val raw = EngineSettings.xrayProfiles(context)
        val lines = mutableListOf<String>()
        for (line in raw.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            if (line.startsWith("http://") || line.startsWith("https://")) {
                // Subscription URL: fetch and decode (plain or base64).
                val body = fetchSubscription(line, timeoutMs, cancelled)
                lines.addAll(body)
            } else {
                lines.add(line)
            }
        }
        return lines.mapNotNull { parseProfile(it) }.distinctBy { it.raw }
    }

    private fun fetchSubscription(
        url: String,
        timeoutMs: Long,
        cancelled: () -> Boolean,
    ): List<String> {
        if (cancelled()) throw EngineException("CANCELLED", "xray subscription cancelled")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = minOf(timeoutMs, 20_000L).toInt()
        conn.setRequestProperty("User-Agent", "TipsTopNetwork")
        val body = try {
            conn.inputStream.bufferedReader().readText()
        } catch (e: Exception) {
            throw EngineException(
                "START_FAILED", "Xray subscription fetch failed: ${e.message}",
            )
        } finally {
            conn.disconnect()
        }
        val decoded = runCatching {
            String(Base64.decode(body.trim(), Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull()
        val text = if (decoded != null && decoded.contains("://")) decoded else body
        return text.lines().map { it.trim() }.filter { it.contains("://") }
    }

    private fun parseProfile(raw: String): XrayProfile? {
        return try {
            when {
                raw.startsWith("vless://") || raw.startsWith("trojan://") -> {
                    val uri = URI(raw)
                    val host = uri.host ?: return null
                    val port = if (uri.port > 0) uri.port else 443
                    XrayProfile(
                        raw, raw.substringBefore("://"), host, port,
                        labelOf(uri, host, port),
                    )
                }
                raw.startsWith("vmess://") -> {
                    val json = JSONObject(
                        String(
                            Base64.decode(
                                raw.removePrefix("vmess://").trim(),
                                Base64.DEFAULT,
                            ),
                            Charsets.UTF_8,
                        ),
                    )
                    val host = json.optString("add").ifBlank { return null }
                    val port = json.optInt("port", 443)
                    XrayProfile(
                        raw, "vmess", host, port,
                        json.optString("ps").ifBlank { "$host:$port" },
                    )
                }
                raw.startsWith("ss://") -> {
                    val uri = URI(raw)
                    val host = uri.host ?: return null
                    val port = if (uri.port > 0) uri.port else 8388
                    XrayProfile(raw, "shadowsocks", host, port, labelOf(uri, host, port))
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun labelOf(uri: URI, host: String, port: Int): String {
        val frag = uri.fragment?.let {
            runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull()
        }
        return frag?.takeIf { it.isNotBlank() } ?: "$host:$port"
    }

    private fun tcpProbe(host: String, port: Int, budgetMs: Int): Long? {
        val t0 = System.nanoTime()
        return try {
            Socket().use { it.connect(InetSocketAddress(host, port), budgetMs) }
            (System.nanoTime() - t0) / 1_000_000
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------
    // start: libv2ray core with SOCKS inbound + profile outbound.
    // ------------------------------------------------------------------
    override fun start(selected: String?, timeoutMs: Long, cancelled: () -> Boolean) {
        val wanted = selectedProfile
        // A core running a different profile (different exit country)
        // must never be reused after a rescan picks another server.
        if (running && socksListening(socksPort) &&
            (wanted == null || runningProfileRaw == wanted.raw)
        ) return
        if (running) stop()
        val profile = selectedProfile
            ?: loadProfiles(timeoutMs, cancelled).firstOrNull()
            ?: throw EngineException(
                "START_FAILED", "no Xray profile saved; add one in Settings",
            )
        selectedProfile = profile
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            .use { it.localPort }
        val config = buildConfig(profile, port)
        try {
            // Second argument is the xudp BaseKey. The core
            // base64url-decodes it and requires exactly 32 bytes
            // after decoding (device log 2026-12-30 3.0.48: the
            // 32-char plain name decoded to 24 bytes and Xray
            // still never started). This 43-char raw-base64url
            // value decodes to exactly 32 bytes.
            Libv2ray.initCoreEnv(
                File(context.filesDir, "xray").apply { mkdirs() }.absolutePath,
                XUDP_BASE_KEY,
            )
        } catch (_: Throwable) {
            // Already initialised in this process; startLoop decides.
        }
        val core = Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun startup(): Long = 0L
            override fun shutdown(): Long = 0L
            override fun onEmitStatus(code: Long, message: String?): Long {
                if (!message.isNullOrBlank()) {
                    EngineProgress.emit(name, "xray core: $message")
                }
                return 0L
            }
        })
        try {
            core.startLoop(config.toString(), 0)
        } catch (e: Throwable) {
            throw EngineException(
                "START_FAILED", "Xray core failed to start: ${e.message}",
            )
        }
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, 20_000L)
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) {
                runCatching { core.stopLoop() }
                throw EngineException("CANCELLED", "xray start cancelled")
            }
            if (socksListening(port)) {
                controller = core
                socksPort = port
                running = true
                runningProfileRaw = profile.raw
                traceCache = null
                EngineProgress.emit(
                    name, "xray core up profile=${profile.label} socks=$port",
                )
                return
            }
            Thread.sleep(100)
        }
        runCatching { core.stopLoop() }
        throw EngineException(
            "START_FAILED", "Xray SOCKS did not listen within budget",
        )
    }

    private fun buildConfig(profile: XrayProfile, socksPort: Int): JSONObject {
        val outbound = when (profile.protocol) {
            "vless" -> vlessOutbound(profile)
            "trojan" -> trojanOutbound(profile)
            "vmess" -> vmessOutbound(profile)
            "shadowsocks" -> shadowsocksOutbound(profile)
            else -> throw EngineException(
                "START_FAILED", "unsupported Xray protocol ${profile.protocol}",
            )
        }
        return JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put(
                "inbounds",
                JSONArray().put(
                    JSONObject()
                        .put("tag", "socks-in")
                        .put("listen", "127.0.0.1")
                        .put("port", socksPort)
                        .put("protocol", "socks")
                        .put(
                            "settings",
                            JSONObject().put("udp", true).put("auth", "noauth"),
                        ),
                ),
            )
            .put(
                "outbounds",
                JSONArray()
                    .put(outbound.put("tag", "proxy"))
                    .put(
                        JSONObject().put("tag", "direct")
                            .put("protocol", "freedom"),
                    )
                    .put(
                        JSONObject().put("tag", "block")
                            .put("protocol", "blackhole"),
                    ),
            )
            .put(
                "routing",
                JSONObject()
                    .put("domainStrategy", "IPIfNonMatch")
                    .put(
                        "rules",
                        JSONArray()
                            .apply {
                                // Tracker blocklist (toggle in
                                // Settings): known tracker domains
                                // go to the blackhole outbound.
                                if (ExtrasStore.trackerBlock(context)) {
                                    put(
                                        JSONObject().put("type", "field")
                                            .put(
                                                "domain",
                                                JSONArray(
                                                    TrackerBlocklist.domains
                                                        .map { "domain:$it" },
                                                ),
                                            )
                                            .put("outboundTag", "block"),
                                    )
                                }
                            }
                            // Iranian domains direct (original app
                            // behaviour): faster and no exit change
                            // for domestic services.
                            .put(
                                JSONObject().put("type", "field")
                                    .put(
                                        "domain",
                                        JSONArray().put("domain:ir"),
                                    )
                                    .put("outboundTag", "direct"),
                            )
                            .put(
                                JSONObject().put("type", "field")
                                    .put("port", "0-65535")
                                    .put("outboundTag", "proxy"),
                            ),
                    ),
            )
            .put(
                "dns",
                JSONObject().put(
                    "servers",
                    JSONArray().put("https://1.1.1.1/dns-query").put("1.1.1.1"),
                ),
            )
    }

    private fun queryParams(uri: URI): Map<String, String> =
        (uri.rawQuery ?: "").split("&").mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) null else {
                pair.substring(0, eq) to runCatching {
                    URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                }.getOrDefault(pair.substring(eq + 1))
            }
        }.toMap()

    private fun streamSettings(
        params: Map<String, String>,
        host: String,
        defaultSecurity: String,
    ): JSONObject {
        val network = params["type"] ?: "tcp"
        val security = params["security"] ?: defaultSecurity
        val stream = JSONObject().put("network", network)
        if (security == "tls" || security == "reality") {
            stream.put("security", security)
            val tls = JSONObject()
                .put("serverName", params["sni"] ?: params["host"] ?: host)
                .put("fingerprint", params["fp"] ?: "chrome")
            params["alpn"]?.let {
                tls.put("alpn", JSONArray(it.split(",")))
            }
            if (security == "tls") {
                // ECH: the link's own ech= config list wins; else
                // the key resolved via DoH HTTPS records and cached
                // by the auto-config fetch (ExtrasStore). Without a
                // key the field is omitted, never faked.
                val ech = params["ech"]?.takeIf {
                    it.isNotBlank() && it != "none"
                } ?: ExtrasStore.echFor(
                    context,
                    (params["sni"] ?: params["host"] ?: host).lowercase(),
                )
                if (!ech.isNullOrBlank()) {
                    tls.put("echConfigList", ech)
                }
            }
            if (security == "reality") {
                tls.put("publicKey", params["pbk"] ?: "")
                tls.put("shortId", params["sid"] ?: "")
                tls.put("spiderX", params["spx"] ?: "/")
                stream.put("realitySettings", tls)
            } else {
                stream.put("tlsSettings", tls)
            }
        }
        when (network) {
            "ws" -> stream.put(
                "wsSettings",
                JSONObject()
                    .put("path", params["path"] ?: "/")
                    .put(
                        "headers",
                        JSONObject().put("Host", params["host"] ?: host),
                    ),
            )
            "grpc" -> stream.put(
                "grpcSettings",
                JSONObject().put("serviceName", params["serviceName"] ?: ""),
            )
            "httpupgrade" -> stream.put(
                "httpupgradeSettings",
                JSONObject()
                    .put("path", params["path"] ?: "/")
                    .put("host", params["host"] ?: host),
            )
            "xhttp" -> stream.put(
                "xhttpSettings",
                JSONObject()
                    .put("path", params["path"] ?: "/")
                    .put("host", params["host"] ?: host)
                    .put("mode", params["mode"] ?: "auto"),
            )
        }
        return stream
    }

    private fun vlessOutbound(profile: XrayProfile): JSONObject {
        val uri = URI(profile.raw)
        val params = queryParams(uri)
        val user = JSONObject()
            .put("id", uri.userInfo ?: "")
            .put("encryption", params["encryption"] ?: "none")
        params["flow"]?.takeIf { it.isNotBlank() }?.let { user.put("flow", it) }
        return JSONObject()
            .put("protocol", "vless")
            .put(
                "settings",
                JSONObject().put(
                    "vnext",
                    JSONArray().put(
                        JSONObject()
                            .put("address", profile.host)
                            .put("port", profile.port)
                            .put("users", JSONArray().put(user)),
                    ),
                ),
            )
            .put("streamSettings", streamSettings(params, profile.host, "none"))
    }

    private fun trojanOutbound(profile: XrayProfile): JSONObject {
        val uri = URI(profile.raw)
        val params = queryParams(uri)
        return JSONObject()
            .put("protocol", "trojan")
            .put(
                "settings",
                JSONObject().put(
                    "servers",
                    JSONArray().put(
                        JSONObject()
                            .put("address", profile.host)
                            .put("port", profile.port)
                            .put(
                                "password",
                                runCatching {
                                    URLDecoder.decode(uri.userInfo ?: "", "UTF-8")
                                }.getOrDefault(uri.userInfo ?: ""),
                            ),
                    ),
                ),
            )
            .put("streamSettings", streamSettings(params, profile.host, "tls"))
    }

    private fun vmessOutbound(profile: XrayProfile): JSONObject {
        val json = JSONObject(
            String(
                Base64.decode(
                    profile.raw.removePrefix("vmess://").trim(), Base64.DEFAULT,
                ),
                Charsets.UTF_8,
            ),
        )
        val params = mapOf(
            "type" to json.optString("net", "tcp"),
            "security" to if (json.optString("tls") == "tls") "tls" else "none",
            "sni" to json.optString("sni").ifBlank { json.optString("host") },
            "host" to json.optString("host"),
            "path" to json.optString("path", "/"),
            "alpn" to json.optString("alpn"),
        ).filterValues { it.isNotBlank() }
        return JSONObject()
            .put("protocol", "vmess")
            .put(
                "settings",
                JSONObject().put(
                    "vnext",
                    JSONArray().put(
                        JSONObject()
                            .put("address", profile.host)
                            .put("port", profile.port)
                            .put(
                                "users",
                                JSONArray().put(
                                    JSONObject()
                                        .put("id", json.optString("id"))
                                        .put("alterId", json.optInt("aid", 0))
                                        .put(
                                            "security",
                                            json.optString("scy", "auto"),
                                        ),
                                ),
                            ),
                    ),
                ),
            )
            .put("streamSettings", streamSettings(params, profile.host, "none"))
    }

    private fun shadowsocksOutbound(profile: XrayProfile): JSONObject {
        val uri = URI(profile.raw)
        val userInfo = uri.userInfo ?: ""
        val decoded = runCatching {
            String(Base64.decode(userInfo, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrDefault(userInfo)
        val method = decoded.substringBefore(":", "aes-256-gcm")
        val password = decoded.substringAfter(":", "")
        return JSONObject()
            .put("protocol", "shadowsocks")
            .put(
                "settings",
                JSONObject().put(
                    "servers",
                    JSONArray().put(
                        JSONObject()
                            .put("address", profile.host)
                            .put("port", profile.port)
                            .put("method", method)
                            .put("password", password),
                    ),
                ),
            )
    }

    // ------------------------------------------------------------------
    override fun probeTraffic(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.nanoTime()
        val trace = SocksTrace.fetch(
            socksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", "Xray",
        )
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED", "trace through Xray SOCKS carried no ip=",
            )
        }
        traceCache = trace
        lastPingMs = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
        ConnectionState.updateProof(context, trace["ip"], trace["loc"], lastPingMs)
        return lastPingMs
    }

    override fun probeSpeed(timeoutMs: Long, cancelled: () -> Boolean): Double =
        SocksTrace.downloadSpeed(socksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", "Xray")

    override fun proveExit(timeoutMs: Long, cancelled: () -> Boolean): Map<String, Any?> {
        val trace = traceCache ?: SocksTrace.fetch(
            socksPort, timeoutMs, cancelled, "EXIT_UNVERIFIABLE", "Xray",
        ).also { traceCache = it }
        return mapOf("ip" to trace["ip"], "country" to trace["loc"])
    }

    override fun probeThroughTun(timeoutMs: Long, cancelled: () -> Boolean): Int {
        val t0 = System.nanoTime()
        val trace = SocksTrace.fetch(
            socksPort, timeoutMs, cancelled, "TRAFFIC_FAILED", "Xray",
            domainConnect = true,
        )
        if (trace["ip"].isNullOrBlank()) {
            throw EngineException(
                "TRAFFIC_FAILED", "Xray post-TUN domain proof carried no ip=",
            )
        }
        return ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
    }

    override fun startTun(
        mtu: Int,
        dns: List<String>,
        timeoutMs: Long,
        cancelled: () -> Boolean,
    ) {
        if (!running || socksPort <= 0) {
            throw EngineException(
                "TUN_FAILED", "Xray core is not running; TUN has nowhere to forward",
            )
        }
        if (cancelled()) throw EngineException("CANCELLED", "xray startTun cancelled")
        val service = ensureVpnService(timeoutMs, cancelled)
        // Own package disallowed: Xray dials bypass the TUN.
        service.startTun(mtu, dns, socksPort, disallowOwnPackage = true, udpBlocked = false)
        tunOwner = true
        ConnectionState.markConnected(
            context, name, traceCache?.get("ip"), traceCache?.get("loc"), lastPingMs,
        )
    }

    @Synchronized
    override fun stop() {
        val was = tunOwner
        if (tunOwner) {
            tunOwner = false
            TipsVpnService.instance?.let { runCatching { it.stopTun() } }
        }
        runCatching { controller?.stopLoop() }
        controller = null
        socksPort = -1
        running = false
        runningProfileRaw = null
        traceCache = null
        if (was) ConnectionState.markDisconnected(context, name)
    }

    private fun socksListening(port: Int): Boolean =
        port > 0 && runCatching {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 250) }
        }.isSuccess

    private fun ensureVpnService(timeoutMs: Long, cancelled: () -> Boolean): TipsVpnService {
        TipsVpnService.instance?.let { return it }
        try {
            context.startService(Intent(context, TipsVpnService::class.java))
        } catch (e: Exception) {
            throw EngineException(
                "TUN_FAILED", "could not start TipsVpnService for Xray TUN: ${e.message}",
            )
        }
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, 10_000L)
        while (System.currentTimeMillis() < deadline) {
            if (cancelled()) throw EngineException("CANCELLED", "xray startTun cancelled")
            TipsVpnService.instance?.let { return it }
            Thread.sleep(50)
        }
        throw EngineException("TUN_FAILED", "TipsVpnService did not come up for Xray TUN")
    }
}
