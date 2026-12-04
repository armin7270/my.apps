package com.tipstopnetwork.app.engine.wireguard

import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import com.tipstopnetwork.app.profiles.Base64Codec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Windscribe's client API, as the official open-source clients use it:
 *  - wsnet (github.com/Windscribe/wsnet): request factory (`Session`, `AuthToken/login`,
 *    `WgConfigs/init`, `WgConfigs/connect`, `serverlist/mob-v2`), `api.`/`assets.` sub-domains,
 *    platform + app_version on every request, `Authorization: Bearer <session_auth_hash>`,
 *    captcha `secure_token_sig = sha256(token + signatureToken)`, failover order in its README.
 *  - browser-extension-mv3 (github.com/Windscribe/browser-extension-mv3): `time` and
 *    `client_auth_hash = md5(secret + time)` on every request, DoH TXT discovery.
 *  - Android-App (github.com/Windscribe/Android-App): session_type_id 4, response models,
 *    WireGuard port 443 on the node's ip3, LAN address derived from the key and HashedCIDR.
 *
 * Everything here is pure (no Android, no network) so it is covered by JVM tests.
 */
object WsApi {
    const val PLATFORM = "android"
    const val APP_VERSION = "4.4"
    const val SESSION_TYPE_ID = "4"
    /** Published in wsnet `settings.h` (serverSharedKey) and the extension's constants. */
    const val CLIENT_AUTH_SECRET = "952b4412f002315aa50751032fcaab03"
    /** Published in wsnet `settings.h` (signatureToken), used for `secure_token_sig`. */
    const val SIGNATURE_TOKEN = "if_you_copy_this_you_might_die_a_painful_death"
    const val WG_PORT = 443
    const val DEFAULT_DNS = "10.255.255.1"
    /** Android/iOS TXT record that names the current dynamic API domain (wsnet README). */
    const val DOH_NAME = "dynamic-api-host3.windscribe.com"
    val DOH_URLS = listOf(
        "https://1.1.1.1/dns-query?name=$DOH_NAME&type=TXT",
        "https://dns.google/resolve?name=$DOH_NAME&type=TXT",
    )
    const val PRIMARY_DOMAIN = "windscribe.com"
    const val BACKUP_DOMAIN = "totallyacdn.com"
    /** Fastly fronting (wsnet README): connect to a fronting site, real host in `Host`. */
    const val FRONTED_ROOT = "pizdets.ca"
    val FRONTS = listOf("www.esquire.com", "cdn.yelp.com", "pypi.org")

    // Error codes from the official clients (NetworkErrorCodes.kt, extension SESSION_ERRORS).
    const val ERR_ARGUMENT = 502
    const val ERR_SESSION_INVALID = 701
    const val ERR_TOO_MANY_FAILURES = 703
    const val ERR_RATE_LIMITED = 707
    const val ERR_BAD_CAPTCHA = 708
    const val ERR_WG_PSK = 1310
    const val ERR_WG_BAD_KEY = 1311
    const val ERR_WG_NO_IP = 1312
    const val ERR_WG_KEY_LIMIT = 1313
    const val ERR_2FA_REQUIRED = 1340
    const val ERR_2FA_INVALID = 1341
    const val ERR_BANNED = 1700

    // ── routes ──────────────────────────────────────────────────────────────────────────────

    enum class Kind { API, ASSETS }

    /** One way to reach the API: a domain (api.<d>) or a fronting site with the real host in Host. */
    data class Route(val id: String, val domain: String, val front: String? = null) {
        fun host(kind: Kind): String {
            val sub = if (kind == Kind.API) "api" else "assets"
            return if (front != null) "$sub.$FRONTED_ROOT" else "$sub.$domain"
        }
        fun connectHost(kind: Kind): String = front ?: host(kind)
        fun hostHeader(kind: Kind): String? = if (front != null) host(kind) else null
    }

    val PRIMARY = Route("primary", PRIMARY_DOMAIN)
    val BACKUP = Route("backup", BACKUP_DOMAIN)
    fun dynamicRoute(domain: String) = Route("dyn:$domain", domain)
    val FRONTED: List<Route> = FRONTS.map { Route("front:$it", FRONTED_ROOT, it) }

    /** TXT answer of a JSON DoH reply → the dynamic domain, or null. */
    fun parseDoh(body: String): String? = runCatching {
        val answers = JSONObject(body).optJSONArray("Answer") ?: return null
        (0 until answers.length()).asSequence()
            .map { answers.optJSONObject(it)?.optString("data").orEmpty().trim().trim('"').trim().lowercase() }
            .firstOrNull { DOMAIN.matches(it) }
    }.getOrNull()

    private val DOMAIN = Regex("^(?=.{4,200}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,24}$")

    // ── requests ────────────────────────────────────────────────────────────────────────────

    data class Request(
        val method: String,
        val path: String,
        val params: List<Pair<String, String>> = emptyList(),
        val bearer: String? = null,
        val kind: Kind = Kind.API,
        /** wsnet sends no platform/version/auth parameters with the assets server list. */
        val signed: Boolean = true,
    ) {
        override fun toString(): String = "$method $path" // never the parameters (password, token)
    }

    /** The parameters as sent: the call's own (empty ones dropped) + platform, version, time, hash. */
    fun finalParams(req: Request, timeSec: Long): List<Pair<String, String>> {
        val own = req.params.filter { it.second.isNotEmpty() }
        if (!req.signed) return own
        val t = timeSec.toString()
        return own + listOf(
            "platform" to PLATFORM,
            "app_version" to APP_VERSION,
            "time" to t,
            "client_auth_hash" to clientAuthHash(t),
        )
    }

    fun clientAuthHash(time: String): String = hex(MessageDigest.getInstance("MD5").digest((CLIENT_AUTH_SECRET + time).toByteArray()))

    fun secureTokenSig(token: String): String = hex(MessageDigest.getInstance("SHA-256").digest((token + SIGNATURE_TOKEN).toByteArray()))

    fun encode(params: List<Pair<String, String>>): String =
        params.joinToString("&") { (k, v) -> "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}" }

    /** What goes on the wire for [req] over [route]. */
    data class Http(val method: String, val url: String, val hostHeader: String?, val body: String?, val bearer: String?) {
        override fun toString(): String = "$method ${url.substringBefore('?')}"
    }

    fun toHttp(req: Request, route: Route, timeSec: Long): Http {
        val query = encode(finalParams(req, timeSec))
        val base = "https://${route.connectHost(req.kind)}/${req.path.trimStart('/')}"
        val hasBody = req.method == "POST" || req.method == "PUT"
        val url = if (!hasBody && query.isNotEmpty()) "$base?$query" else base
        return Http(req.method, url, route.hostHeader(req.kind), if (hasBody) query else null, req.bearer)
    }

    fun authToken(username: String) = Request(
        "POST", "AuthToken/login", listOf("username" to username.trim(), "captcha_type" to "ascii"),
    )

    fun login(username: String, password: String, code2fa: String, secureToken: String, captchaSolution: String): Request {
        val p = mutableListOf(
            "username" to username.trim(),
            "password" to password,
            "2fa_code" to code2fa.trim(),
            "session_type_id" to SESSION_TYPE_ID,
        )
        if (secureToken.isNotEmpty()) {
            p += "secure_token" to secureToken
            p += "secure_token_sig" to secureTokenSig(secureToken)
            p += "captcha_solution" to captchaSolution.trim()
        }
        return Request("POST", "Session", p)
    }

    fun session(token: String) = Request("GET", "Session", bearer = token)
    fun logout(token: String) = Request("DELETE", "Session", bearer = token)

    fun serverList(premium: Boolean, revision: String) =
        Request("GET", "serverlist/mob-v2/${if (premium) 1 else 0}/${revision.ifBlank { "0" }}", kind = Kind.ASSETS, signed = false)

    fun wgInit(token: String, publicKey: String, deviceId: String, force: Boolean) = Request(
        "POST", "WgConfigs/init",
        listOf("wg_pubkey" to publicKey, "device_id" to deviceId, "force_init" to if (force) "1" else ""),
        bearer = token,
    )

    fun wgConnect(token: String, publicKey: String, hostname: String, deviceId: String) = Request(
        "POST", "WgConfigs/connect",
        listOf("wg_pubkey" to publicKey, "hostname" to hostname, "device_id" to deviceId),
        bearer = token,
    )

    // ── answers ─────────────────────────────────────────────────────────────────────────────

    sealed class Answer {
        data class Data(val data: Any, val root: JSONObject) : Answer()
        data class Error(val code: Int, val message: String) : Answer()
    }

    /**
     * An API answer is a JSON object with `data` or `errorCode` (wsnet BaseRequest::handle), even
     * on HTTP 403/429. Anything else (an HTML block page, 5xx) is a broken route: null.
     */
    fun parseAnswer(httpCode: Int, body: String): Answer? {
        if (httpCode in 500..599) return null
        val o = runCatching { JSONObject(body.trim()) }.getOrNull() ?: return null
        if (o.has("errorCode")) {
            return Answer.Error(o.optInt("errorCode"), o.optString("errorMessage").ifBlank { o.optString("errorDescription") })
        }
        if (!o.has("data") || o.isNull("data")) return null
        return Answer.Data(o.get("data"), o)
    }

    data class AuthToken(val token: String, val asciiCaptcha: String?, val puzzleCaptcha: Boolean) {
        override fun toString(): String = "AuthToken(captcha=${asciiCaptcha != null || puzzleCaptcha})"
    }

    /**
     * The API sends the text captcha base64-encoded (Android-App AccessibleCaptchaDialog decodes it
     * with Base64.DEFAULT before showing it). Decoded when it is valid base64 of readable text;
     * an already-plain drawing is kept as is.
     */
    fun decodeCaptchaArt(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty() || !BASE64.matches(t.filterNot(Char::isWhitespace))) return raw
        val text = runCatching { String(Base64Codec.decode(t), Charsets.UTF_8) }.getOrNull() ?: return raw
        val readable = text.isNotBlank() && text.count { it == '\n' || it == '\r' || it == '\t' || (it.code in 32..0x7E) || it.code > 0x9F } == text.length
        return if (readable && text.contains('\n')) text else raw
    }

    private val BASE64 = Regex("^[A-Za-z0-9+/]+={0,2}$")

    /** The User-Agent wsnet's curl manager sends: `Windscribe/<app version> (<platform>)`. */
    const val USER_AGENT = "Windscribe/$APP_VERSION ($PLATFORM)"

    fun parseAuthToken(data: JSONObject): AuthToken {
        val c = data.optJSONObject("captcha")
        val ascii = c?.optString("ascii_art")?.takeIf { it.isNotBlank() }?.let(::decodeCaptchaArt)
        val puzzle = ascii == null && c != null && c.has("background")
        return AuthToken(data.optString("token"), ascii, puzzle)
    }

    data class Session(
        val authHash: String,
        val username: String,
        val trafficUsed: Long,
        val trafficMax: Long,
        val premium: Boolean,
        val status: Int,
        val locHash: String,
    ) {
        override fun toString(): String = "Session($username, premium=$premium, status=$status)"
    }

    fun parseSession(data: JSONObject): Session = Session(
        authHash = data.optString("session_auth_hash"),
        username = data.optString("username"),
        trafficUsed = num(data.opt("traffic_used")),
        trafficMax = num(data.opt("traffic_max")),
        premium = num(data.opt("is_premium")) == 1L,
        status = num(data.opt("status")).toInt(),
        locHash = data.optString("loc_hash"),
    )

    data class WgInit(val presharedKey: String, val allowedIps: String, val hashedCidr: List<String>)

    fun parseWgInit(data: JSONObject): WgInit {
        val c = data.optJSONObject("config") ?: throw IOException("WgConfigs/init: no config")
        val psk = c.optString("PresharedKey")
        if (!WgKeys.isKey(psk)) throw IOException("WgConfigs/init: bad PresharedKey")
        return WgInit(psk, c.optString("AllowedIPs").ifBlank { "0.0.0.0/0" }, strings(c.optJSONArray("HashedCIDR")))
    }

    data class WgConnect(val address: String, val dns: String)

    fun parseWgConnect(data: JSONObject): WgConnect {
        val c = data.optJSONObject("config") ?: throw IOException("WgConfigs/connect: no config")
        val address = c.optString("Address").trim()
        if (address.isEmpty()) throw IOException("WgConfigs/connect: no Address")
        return WgConnect(address, c.optString("DNS").ifBlank { DEFAULT_DNS })
    }

    data class Node(val hostname: String, val ip3: String, val health: Int)

    data class Location(
        val datacenterId: Int,
        val countryCode: String,
        val region: String,
        val city: String,
        val nick: String,
        val wgPublicKey: String,
        val nodes: List<Node>,
    ) {
        val label: String get() = listOf(city, nick).filter { it.isNotBlank() }.joinToString(" ")
        /** Least loaded node (health is the load figure the official app sorts by). */
        val best: Node? get() = nodes.minByOrNull { it.health }
    }

    /**
     * `serverlist/mob-v2` body → connectable WireGuard locations. Free accounts get only free
     * locations (`premium_only` 0) and free datacenters (`pro` 0).
     */
    fun parseServerList(body: String, premium: Boolean): List<Location> {
        val arr = runCatching { JSONObject(body).getJSONArray("data") }.getOrElse { throw IOException("server list unreadable") }
        val out = mutableListOf<Location>()
        for (i in 0 until arr.length()) {
            val loc = arr.optJSONObject(i) ?: continue
            if (!premium && num(loc.opt("premium_only")) != 0L) continue
            if (loc.has("status") && num(loc.opt("status")) != 1L) continue
            val groups = loc.optJSONArray("groups") ?: continue
            for (j in 0 until groups.length()) {
                val g = groups.optJSONObject(j) ?: continue
                if (!premium && num(g.opt("pro")) != 0L) continue
                val key = g.optString("wg_pubkey")
                if (!WgKeys.isKey(key)) continue
                val nodesArr = g.optJSONArray("nodes") ?: JSONArray()
                val nodes = (0 until nodesArr.length()).mapNotNull { k ->
                    val n = nodesArr.optJSONObject(k) ?: return@mapNotNull null
                    val ip3 = n.optString("ip3").trim()
                    val host = n.optString("hostname").trim()
                    if (ip3.isEmpty() || host.isEmpty()) null else Node(host, ip3, num(n.opt("health")).toInt())
                }
                if (nodes.isEmpty()) continue
                out += Location(
                    datacenterId = num(g.opt("id")).toInt(),
                    countryCode = loc.optString("country_code").uppercase(),
                    region = loc.optString("name"),
                    city = g.optString("city"),
                    nick = g.optString("nick"),
                    wgPublicKey = key,
                    nodes = nodes,
                )
            }
        }
        return out
    }

    // ── WireGuard ───────────────────────────────────────────────────────────────────────────

    /**
     * LAN address the official Android client derives from the public key (WireguardUtil):
     * network part of [cidr] + host part from the first 4 bytes of SHA-256(public key), /32.
     */
    fun deriveAddress(publicKeyB64: String, cidr: String): String {
        val parts = cidr.trim().split('/')
        require(parts.size == 2) { "bad CIDR" }
        val prefix = parts[1].toInt()
        require(prefix in 0..32) { "bad prefix" }
        val oct = parts[0].split('.').map { it.toInt() }
        require(oct.size == 4 && oct.all { it in 0..255 }) { "bad IP" }
        val network = (oct[0] shl 24) or (oct[1] shl 16) or (oct[2] shl 8) or oct[3]
        val hostBits = 32 - prefix
        val hostMask = if (hostBits == 32) -1 else (1 shl hostBits) - 1
        val d = MessageDigest.getInstance("SHA-256").digest(Base64Codec.decode(publicKeyB64))
        val hash = ((d[0].toInt() and 0xFF) shl 24) or ((d[1].toInt() and 0xFF) shl 16) or ((d[2].toInt() and 0xFF) shl 8) or (d[3].toInt() and 0xFF)
        val ip = (network and hostMask.inv()) or (hash and hostMask)
        return "${(ip ushr 24) and 0xFF}.${(ip ushr 16) and 0xFF}.${(ip ushr 8) and 0xFF}.${ip and 0xFF}/32"
    }

    const val TUNNEL_PREFIX = "wsapi-"

    fun tunnelId(loc: Location) = "$TUNNEL_PREFIX${loc.datacenterId}"

    fun buildTunnel(loc: Location, privateKey: String, init: WgInit, address: String, dns: String, now: Long): WgTunnel {
        val node = loc.best ?: throw IOException("no node")
        return WgTunnel(
            id = tunnelId(loc),
            name = loc.label.ifBlank { loc.region },
            privateKey = privateKey,
            addresses = address.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { if ('/' in it) it else "$it/32" },
            dns = dns.split(',').map { it.trim() }.filter { it.isNotEmpty() },
            peers = listOf(
                WgPeer(
                    publicKey = loc.wgPublicKey,
                    presharedKey = init.presharedKey,
                    endpointHost = node.ip3,
                    endpointPort = WG_PORT,
                    allowedIps = init.allowedIps.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                ),
            ),
            source = WgSource.WINDSCRIBE,
            countryCode = loc.countryCode.takeIf { it.length == 2 },
            server = node.hostname,
            addedAt = now,
        )
    }

    // ── text for the page ───────────────────────────────────────────────────────────────────

    /** "3.2 GB از 10 GB · 6.8 GB مانده"; unlimited (max ≤ 0) → "نامحدود". */
    fun usageText(used: Long, max: Long): String {
        if (max <= 0) return "مصرف: ${gb(used)} · حجم نامحدود"
        val left = (max - used).coerceAtLeast(0)
        return "${gb(used)} از ${gb(max)} مصرف شده · ${gb(left)} مانده"
    }

    private fun gb(bytes: Long): String {
        val g = bytes / 1_073_741_824.0
        return if (g >= 10 || g == Math.floor(g)) "${"%.0f".format(java.util.Locale.US, g)} GB" else "${"%.1f".format(java.util.Locale.US, g)} GB"
    }

    /** Persian text for an API error (the server's English message kept for unknown codes). */
    fun errorFa(code: Int, message: String): String = when (code) {
        ERR_2FA_REQUIRED -> "این حساب تأیید دومرحله‌ای دارد؛ کد ۶ رقمی را وارد کنید."
        ERR_2FA_INVALID -> "کد تأیید دومرحله‌ای درست نیست."
        ERR_BAD_CAPTCHA -> "پاسخ کپچا درست نبود؛ کپچای تازه را حل کنید."
        ERR_RATE_LIMITED -> "Windscribe موقتاً درخواست‌ها را محدود کرده؛ چند دقیقه بعد دوباره امتحان کنید."
        ERR_TOO_MANY_FAILURES -> "تلاش ناموفق زیاد بود؛ کمی صبر کنید و دوباره وارد شوید."
        ERR_SESSION_INVALID -> "نشست Windscribe منقضی شده؛ دوباره وارد شوید."
        ERR_ARGUMENT -> "نام کاربری یا رمز عبور معتبر نیست (طول یا قالب)."
        ERR_BANNED -> "حساب Windscribe منقضی یا مسدود شده است."
        ERR_WG_KEY_LIMIT -> "سقف کلیدهای WireGuard حساب پر شده است."
        ERR_WG_PSK, ERR_WG_BAD_KEY, ERR_WG_NO_IP -> "Windscribe نتوانست کانفیگ WireGuard بسازد؛ دوباره امتحان کنید."
        else -> when {
            message.contains("credentials", true) || message.contains("password", true) -> "نام کاربری یا رمز عبور اشتباه است."
            message.isBlank() -> "خطای Windscribe (کد $code)"
            else -> "خطای Windscribe: ${message.take(140)}"
        }
    }

    const val UNREACHABLE_FA =
        "به سرور Windscribe وصل نشد (همه‌ی مسیرها، از جمله دامنه‌های پشتیبان، بسته بودند). " +
            "اینترنت را بررسی کنید یا با یک موتور دیگر وصل شوید و دوباره امتحان کنید؛ وارد کردن فایل .conf همچنان کار می‌کند."

    // ── helpers ─────────────────────────────────────────────────────────────────────────────

    private fun num(v: Any?): Long = when (v) {
        null, JSONObject.NULL -> 0L
        is Number -> v.toLong()
        is String -> v.trim().toLongOrNull() ?: v.trim().toDoubleOrNull()?.toLong() ?: 0L
        is Boolean -> if (v) 1L else 0L
        else -> 0L
    }

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() }

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}

/** Raised when no route reached the API at all. */
class WsUnreachable(detail: String) : IOException(detail)

/**
 * Sends [WsApi.Request]s with failover: last working route first, then primary, backup,
 * the DoH-discovered dynamic domain and the fronted routes. Short timeouts live in [transport].
 */
class WsClient(
    private val transport: Transport,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
    private var preferred: String? = null,
    private val onWorking: (String) -> Unit = {},
    /** One line per attempt (route, method + path, HTTP status or error). Never parameters. */
    private val onAttempt: (String) -> Unit = {},
) {
    fun interface Transport {
        /** Returns HTTP status and body; throws IOException when the route did not answer. */
        fun send(http: WsApi.Http, accept: String?): Pair<Int, String>
    }

    private var dynamic: String? = null
    private var dynamicTried = false

    fun call(req: WsApi.Request): WsApi.Answer = callRaw(req) { code, body -> WsApi.parseAnswer(code, body) }

    /** For bodies that are API envelopes but also needed raw (the server list). */
    fun <T : Any> callRaw(req: WsApi.Request, accept: (Int, String) -> T?): T {
        val tried = mutableSetOf<String>()
        var last: String = "no route"
        val order = buildList {
            preferred?.let { p ->
                if (p.startsWith("dyn:")) add(WsApi.dynamicRoute(p.removePrefix("dyn:")))
                else staticRoutes().firstOrNull { it.id == p }?.let(::add)
            }
            addAll(staticRoutes().take(2))
        }
        fun attempt(route: WsApi.Route): T? {
            if (!tried.add(route.id)) return null
            val result = runCatching {
                val (code, body) = transport.send(WsApi.toHttp(req, route, clock()), null)
                val parsed = accept(code, body)
                val err = (parsed as? WsApi.Answer.Error)?.let { " errorCode=${it.code}" }.orEmpty()
                onAttempt("$req via ${route.id}: HTTP $code$err${if (parsed == null) " (not an API answer)" else ""}")
                parsed ?: throw IOException("route ${route.id}: HTTP $code, not an API answer")
            }
            result.exceptionOrNull()?.let {
                last = it.message ?: it.javaClass.simpleName
                if (it !is IOException || it.message?.startsWith("route ") != true) {
                    onAttempt("$req via ${route.id}: ${it.javaClass.simpleName} ${it.message.orEmpty().take(80)}")
                }
            }
            val ok = result.getOrNull() ?: return null
            if (preferred != route.id) { preferred = route.id; onWorking(route.id) }
            return ok
        }
        for (r in order) attempt(r)?.let { return it }
        resolveDynamic()?.let { d -> attempt(WsApi.dynamicRoute(d))?.let { return it } }
        for (r in WsApi.FRONTED) attempt(r)?.let { return it }
        throw WsUnreachable(last)
    }

    private fun staticRoutes(): List<WsApi.Route> = buildList {
        add(WsApi.PRIMARY); add(WsApi.BACKUP)
        dynamic?.let { add(WsApi.dynamicRoute(it)) }
        addAll(WsApi.FRONTED)
    }

    private fun resolveDynamic(): String? {
        if (dynamicTried) return dynamic
        dynamicTried = true
        for (u in WsApi.DOH_URLS) {
            val d = runCatching {
                val (code, body) = transport.send(WsApi.Http("GET", u, null, null, null), "application/dns-json")
                if (code in 200..299) WsApi.parseDoh(body) else null
            }.getOrNull()
            if (d != null) { dynamic = d; return d }
        }
        return null
    }
}
