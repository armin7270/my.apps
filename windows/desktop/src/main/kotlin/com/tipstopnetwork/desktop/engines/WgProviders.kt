package com.tipstopnetwork.desktop.engines

import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.math.ec.rfc8032.Ed25519
import com.tipstopnetwork.desktop.net.Http
import com.tipstopnetwork.desktop.store.WgTunnel

private val json = Json { ignoreUnknownKeys = true }
private fun JsonObject.s(k: String): String = (this[k] as? JsonPrimitive)?.content ?: ""
private fun JsonObject.o(k: String): JsonObject? = this[k] as? JsonObject
private fun JsonObject.a(k: String): JsonArray? = this[k] as? JsonArray

/**
 * Cloudflare WARP free account — the single registration POST the Android
 * Pow core performs (api.cloudflareclient.com/v0a4471/reg), producing a
 * plain WireGuard tunnel the WireGuard engine consumes.
 */
object WarpClient {
    fun register(): WgTunnel {
        val keys = WgKeys.generate()
        val serial = UUID.randomUUID().toString().replace("-", "").take(16)
        val body = """{"key":${JsonPrimitive(keys.publicB64)},"install_id":"","fcm_token":"","tos":${JsonPrimitive(Instant.now().toString())},"model":"PC","serial_number":${JsonPrimitive(serial)},"os_version":"","key_type":"curve25519","tunnel_type":"wireguard","locale":"en_US"}"""
        val resp = Http.postJson("https://api.cloudflareclient.com/v0a4471/reg", body)
        val root = json.parseToJsonElement(resp).jsonObject
        val config = root.o("config") ?: throw IllegalStateException("WARP registration returned no config")
        val peer = (config.a("peers")?.firstOrNull() as? JsonObject) ?: throw IllegalStateException("WARP: no peer")
        val endpoint = peer.o("endpoint")?.s("v4") ?: "162.159.192.1:2408"
        val addrs = config.o("interface")?.o("addresses") ?: throw IllegalStateException("WARP: no addresses")
        val v4 = addrs.s("v4"); val v6 = addrs.s("v6")
        val clientId = config.s("client_id")
        val reserved = runCatching {
            Base64.getDecoder().decode(clientId).map { it.toInt() and 0xFF }
        }.getOrDefault(emptyList())
        val conf = buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = ${keys.privateB64}")
            appendLine("Address = $v4/32${if (v6.isNotEmpty()) ", $v6/128" else ""}")
            appendLine("DNS = 1.1.1.1, 1.0.0.1")
            appendLine("MTU = 1280")
            if (reserved.size == 3) appendLine("Reserved = ${reserved.joinToString(", ")}")
            appendLine()
            appendLine("[Peer]")
            appendLine("PublicKey = ${peer.s("public_key")}")
            appendLine("Endpoint = $endpoint")
            appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
            appendLine("PersistentKeepalive = 25")
        }
        return WgTunnel(name = "Cloudflare WARP (free)", conf = conf, source = "warp")
    }
}

/**
 * Proton VPN — desktop port of the Android client with one change: the
 * WebView cookie harvest is replaced by the user pasting the Cookie header
 * of their logged-in account.protonvpn.com session (browser dev tools).
 * Key: Ed25519 pair; the WG private key is its X25519 twin
 * (SHA-512(seed)[0..32] clamped), exactly as Android computes it.
 */
object ProtonClient {
    private const val BASE = "https://account.protonvpn.com/api/"

    private fun headers(cookie: String, uid: String): Map<String, String> = mapOf(
        "Cookie" to cookie,
        "x-pm-uid" to uid,
        "x-pm-appversion" to "web-vpn-settings@5.0.421.0",
        "Accept" to "application/vnd.protonmail.v1+json",
    )

    data class EdKey(val seed: ByteArray, val publicRaw: ByteArray) {
        fun x25519PrivateB64(): String {
            val h = MessageDigest.getInstance("SHA-512").digest(seed)
            val b = h.copyOfRange(0, 32)
            b[0] = (b[0].toInt() and 248).toByte()
            b[31] = (b[31].toInt() and 127).toByte()
            b[31] = (b[31].toInt() or 64).toByte()
            return Base64.getEncoder().encodeToString(b)
        }
        fun publicB64(): String = Base64.getEncoder().encodeToString(publicRaw)
    }

    fun generateEdKey(): EdKey {
        // Exactly the Android implementation (ProtonVpn.Keys): a random
        // 32-byte seed, public key derived with BouncyCastle's Ed25519.
        // (The JDK's EdECPrivateKey seed access did not resolve under the
        // CI Kotlin/JDK combo, and the JDK cannot derive an Ed25519 public
        // key from a private key anyway — BC matches Android byte-for-byte.)
        val seed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val pub = ByteArray(Ed25519.PUBLIC_KEY_SIZE)
        Ed25519.generatePublicKey(seed, 0, pub, 0)
        return EdKey(seed, pub)
    }

    fun fetchTunnels(cookie: String, uid: String, key: EdKey): List<WgTunnel> {
        val h = headers(cookie, uid)
        val info = json.parseToJsonElement(Http.get(BASE + "vpn/v2", h)).jsonObject
        val maxTier = (info.o("VPN")?.get("MaxTier") as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
        // Certificate first (persistent mode), as Android does.
        val certBody = """{"ClientPublicKey":${JsonPrimitive(key.publicB64())},"Mode":"persistent","DeviceName":"TipsTopNetwork","Features":{"SplitTCP":true}}"""
        Http.postJson(BASE + "vpn/v1/certificate", certBody, h)
        val logicals = json.parseToJsonElement(Http.get(BASE + "vpn/v1/logicals?WithIpV6=1", h)).jsonObject
        val servers = logicals.a("LogicalServers") ?: return emptyList()
        val privB64 = key.x25519PrivateB64()
        val byCountry = LinkedHashMap<String, JsonObject>()
        for (el in servers) {
            val s = el as? JsonObject ?: continue
            val tier = (s["Tier"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
            if (tier > maxTier) continue
            if (((s["Features"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0) and 3 != 0) continue
            if (((s["Status"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0) == 0) continue
            val phys = (s.a("Servers")?.firstOrNull() as? JsonObject) ?: continue
            if (phys.s("X25519PublicKey").isEmpty() || phys.s("EntryIP").isEmpty()) continue
            val cc = s.s("EntryCountry").ifEmpty { s.s("Country") }
            val cur = byCountry[cc]
            val score = (s["Score"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 9e9
            val curScore = (cur?.get("Score") as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 9e9
            if (cur == null || score < curScore) byCountry[cc] = s
        }
        return byCountry.values.take(60).map { s ->
            val phys = (s.a("Servers")!!.first() as JsonObject)
            val name = s.s("Name").ifEmpty { "Proton ${s.s("EntryCountry")}" }
            val conf = buildString {
                appendLine("[Interface]")
                appendLine("PrivateKey = $privB64")
                appendLine("Address = 10.2.0.2/32")
                appendLine("DNS = 10.2.0.1")
                appendLine("MTU = 1280")
                appendLine()
                appendLine("[Peer]")
                appendLine("PublicKey = ${phys.s("X25519PublicKey")}")
                appendLine("Endpoint = ${phys.s("EntryIP")}:51820")
                appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
                appendLine("PersistentKeepalive = 25")
            }
            WgTunnel(name = "Proton — $name", conf = conf, source = "proton")
        }
    }
}

/**
 * Windscribe — compact desktop port of WsApi/WsClient (primary + backup +
 * DoH-discovered dynamic routes; the domain-fronted routes are omitted —
 * they need raw Host-header control OkHttp does not offer).
 * Published client constants are the same ones the Android app ships.
 */
object WindscribeClient {
    private const val CLIENT_AUTH_SECRET = "952b4412f002315aa50751032fcaab03"
    private const val SIGNATURE_TOKEN = "if_you_copy_this_you_might_die_a_painful_death"
    private const val UA = "Windscribe/4.4 (android)"

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    private fun md5(s: String): String = hex(MessageDigest.getInstance("MD5").digest(s.toByteArray()))
    private fun sha256(s: String): String = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))

    private val domains = listOf("windscribe.com", "totallyacdn.com")
    @Volatile private var dynamicDomain: String? = null

    private fun signedParams(own: List<Pair<String, String>>): List<Pair<String, String>> {
        val t = (System.currentTimeMillis() / 1000).toString()
        return own.filter { it.second.isNotEmpty() } + listOf(
            "platform" to "android", "app_version" to "4.4", "time" to t,
            "client_auth_hash" to md5(CLIENT_AUTH_SECRET + t),
        )
    }

    private fun encode(params: List<Pair<String, String>>): String =
        params.joinToString("&") { (k, v) -> "${java.net.URLEncoder.encode(k, "UTF-8")}=${java.net.URLEncoder.encode(v, "UTF-8")}" }

    /** POST/GET against api.<domain> with failover; returns parsed envelope root. */
    private fun call(method: String, path: String, params: List<Pair<String, String>>, bearer: String? = null, signed: Boolean = true, assets: Boolean = false): JsonObject {
        val finalParams = if (signed) signedParams(params) else params
        val query = encode(finalParams)
        val allDomains = domains + listOfNotNull(dynamicDomain)
        var lastError: Exception? = null
        for (d in allDomains) {
            val sub = if (assets) "assets" else "api"
            val url = "https://$sub.$d/${path.trimStart('/')}"
            try {
                val body = if (method == "GET") {
                    Http.get(if (query.isEmpty()) url else "$url?$query", headers(bearer))
                } else {
                    Http.postForm(url, finalParams.toMap(), headers(bearer))
                }
                val root = json.parseToJsonElement(body).jsonObject
                if (root.containsKey("errorCode")) {
                    val code = (root["errorCode"] as? JsonPrimitive)?.content?.toIntOrNull() ?: -1
                    val msg = root.s("errorMessage")
                    throw WindscribeException(code, msg)
                }
                return root
            } catch (e: WindscribeException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        if (dynamicDomain == null) {
            dynamicDomain = discoverDynamic()
            if (dynamicDomain != null) return call(method, path, params, bearer, signed, assets)
        }
        throw IllegalStateException("Windscribe API unreachable on all routes (${lastError?.message}). Check your internet or connect another engine first.")
    }

    private fun headers(bearer: String?): Map<String, String> = buildMap {
        put("User-Agent", UA)
        if (bearer != null) put("Authorization", "Bearer $bearer")
    }

    private fun discoverDynamic(): String? {
        for (u in listOf(
            "https://1.1.1.1/dns-query?name=dynamic-api-host3.windscribe.com&type=TXT",
            "https://dns.google/resolve?name=dynamic-api-host3.windscribe.com&type=TXT",
        )) {
            runCatching {
                val root = json.parseToJsonElement(Http.get(u, mapOf("Accept" to "application/dns-json"))).jsonObject
                val answers = root.a("Answer") ?: return@runCatching null
                for (a in answers) {
                    val data = (a as? JsonObject)?.s("data")?.trim()?.trim('"')?.lowercase().orEmpty()
                    if (data.matches(Regex("^([a-z0-9-]+\\.)+[a-z]{2,}$"))) return data
                }
            }
        }
        return null
    }

    class WindscribeException(val code: Int, serverMessage: String) :
        Exception("Windscribe error $code${if (serverMessage.isNotEmpty()) ": $serverMessage" else ""}")

    data class AuthTokenResult(val token: String, val captchaArt: String?)
    data class SessionResult(val authHash: String, val premium: Boolean, val locHash: String, val username: String)

    fun authToken(username: String): AuthTokenResult {
        val root = call("POST", "AuthToken/login", listOf("username" to username, "captcha_type" to "ascii"))
        val data = root.o("data") ?: throw IllegalStateException("Windscribe: no data in AuthToken answer")
        val captcha = data.o("captcha")?.s("ascii_art")?.takeIf { it.isNotBlank() }?.let { decodeCaptcha(it) }
        return AuthTokenResult(data.s("token"), captcha)
    }

    private fun decodeCaptcha(raw: String): String {
        val t = raw.filterNot { it.isWhitespace() }
        if (!t.matches(Regex("^[A-Za-z0-9+/]+={0,2}$"))) return raw
        val text = runCatching { String(Base64.getDecoder().decode(t), Charsets.UTF_8) }.getOrNull() ?: return raw
        return if (text.contains('\n')) text else raw
    }

    fun login(username: String, password: String, code2fa: String, secureToken: String, captchaSolution: String): SessionResult {
        val params = mutableListOf(
            "username" to username, "password" to password,
            "2fa_code" to code2fa, "session_type_id" to "4",
        )
        if (secureToken.isNotEmpty()) {
            params += "secure_token" to secureToken
            params += "secure_token_sig" to sha256(secureToken + SIGNATURE_TOKEN)
            params += "captcha_solution" to captchaSolution
        }
        val root = call("POST", "Session", params)
        val data = root.o("data") ?: throw IllegalStateException("Windscribe: no data in Session answer")
        return SessionResult(
            authHash = data.s("session_auth_hash"),
            premium = data.s("is_premium") == "1",
            locHash = data.s("loc_hash"),
            username = data.s("username"),
        )
    }

    data class WsLocation(val id: Int, val countryCode: String, val label: String, val wgPubKey: String, val nodeHost: String, val nodeIp3: String)

    fun locations(authHash: String, premium: Boolean, locHash: String): List<WsLocation> {
        val root = call("GET", "serverlist/mob-v2/${if (premium) 1 else 0}/${locHash.ifBlank { "0" }}",
            emptyList(), signed = false, assets = true)
        val arr = root.a("data") ?: return emptyList()
        val out = mutableListOf<WsLocation>()
        for (locEl in arr) {
            val loc = locEl as? JsonObject ?: continue
            if (!premium && loc.s("premium_only") == "1") continue
            val groups = loc.a("groups") ?: continue
            for (gEl in groups) {
                val g = gEl as? JsonObject ?: continue
                if (!premium && g.s("pro") == "1") continue
                val key = g.s("wg_pubkey"); if (key.isEmpty()) continue
                val nodes = g.a("nodes") ?: continue
                val best = nodes.mapNotNull { it as? JsonObject }
                    .filter { it.s("ip3").isNotEmpty() && it.s("hostname").isNotEmpty() }
                    .minByOrNull { (it["health"] as? JsonPrimitive)?.content?.toIntOrNull() ?: Int.MAX_VALUE } ?: continue
                val label = listOf(g.s("city"), g.s("nick")).filter { it.isNotBlank() }.joinToString(" ").ifEmpty { loc.s("name") }
                out += WsLocation(
                    id = (g["id"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
                    countryCode = loc.s("country_code").uppercase(),
                    label = label, wgPubKey = key,
                    nodeHost = best.s("hostname"), nodeIp3 = best.s("ip3"),
                )
            }
        }
        return out
    }

    /** Register our WG key and build the tunnel for [loc] (address derived from HashedCIDR, as the official client does). */
    fun buildTunnel(authHash: String, deviceId: String, loc: WsLocation): WgTunnel {
        val keys = WgKeys.generate()
        var init: JsonObject? = null
        for (force in listOf(false, true)) {
            val root = call("POST", "WgConfigs/init", listOf(
                "wg_pubkey" to keys.publicB64, "device_id" to deviceId,
                "force_init" to if (force) "1" else "",
            ), bearer = authHash)
            init = root.o("data")?.o("config")
            if (init != null) break
        }
        val cfg = init ?: throw IllegalStateException("Windscribe WgConfigs/init returned no config")
        val psk = cfg.s("PresharedKey")
        val allowed = cfg.s("AllowedIPs").ifBlank { "0.0.0.0/0" }
        val cidr = (cfg.a("HashedCIDR")?.firstOrNull() as? JsonPrimitive)?.content
            ?: throw IllegalStateException("Windscribe: no HashedCIDR")
        val address = deriveAddress(keys.publicB64, cidr)
        val conf = buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = ${keys.privateB64}")
            appendLine("Address = $address")
            appendLine("DNS = 10.255.255.1")
            appendLine("MTU = 1280")
            appendLine()
            appendLine("[Peer]")
            appendLine("PublicKey = ${loc.wgPubKey}")
            if (psk.isNotEmpty()) appendLine("PresharedKey = $psk")
            appendLine("Endpoint = ${loc.nodeIp3}:443")
            appendLine("AllowedIPs = $allowed")
            appendLine("PersistentKeepalive = 25")
        }
        return WgTunnel(name = "Windscribe — ${loc.label}", conf = conf, source = "windscribe")
    }

    fun deriveAddress(publicKeyB64: String, cidr: String): String {
        val parts = cidr.trim().split('/')
        val prefix = parts[1].toInt()
        val oct = parts[0].split('.').map { it.toInt() }
        val network = (oct[0] shl 24) or (oct[1] shl 16) or (oct[2] shl 8) or oct[3]
        val hostMask = (1 shl (32 - prefix)) - 1
        val d = MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(publicKeyB64))
        val hash = ((d[0].toInt() and 0xFF) shl 24) or ((d[1].toInt() and 0xFF) shl 16) or
            ((d[2].toInt() and 0xFF) shl 8) or (d[3].toInt() and 0xFF)
        val ip = (network and hostMask.inv()) or (hash and hostMask)
        return "${(ip ushr 24) and 0xFF}.${(ip ushr 16) and 0xFF}.${(ip ushr 8) and 0xFF}.${ip and 0xFF}/32"
    }
}
