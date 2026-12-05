package com.tipstopnetwork.desktop.engines

import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.tipstopnetwork.desktop.net.Http

/**
 * Firefox Accounts (FxA) auth for the Foxy engine — desktop port of the
 * Android app's FxaAuthRepository.
 *
 * Android captures the sessionToken inside a WebView via the FxA
 * WebChannel. A desktop app has no WebView into accounts.firefox.com, so
 * the user pastes the session token (or a refresh token from a previous
 * sign-in); everything after that point — Hawk signing, the
 * fxa-credentials token grant, the PKCE authorization fallback and token
 * refresh — is byte-for-byte the Android flow.
 */
object Hawk {
    private fun hkdfSha256(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val salt = ByteArray(32) // empty salt -> zeros (RFC 5869)
        val prkMac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(salt, "HmacSHA256")) }
        val prk = prkMac.doFinal(ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(prk, "HmacSHA256")) }
            mac.update(t); mac.update(info); mac.update(counter.toByte())
            t = mac.doFinal()
            val n = minOf(t.size, length - offset)
            System.arraycopy(t, 0, out, offset, n)
            offset += n; counter++
        }
        return out
    }

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    /** Returns (tokenId, hmacKey) derived from a hex sessionToken for [context]. */
    fun credentials(sessionTokenHex: String, context: String): Pair<String, ByteArray> {
        val tokenBytes = sessionTokenHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val derived = hkdfSha256(tokenBytes, context.toByteArray(Charsets.UTF_8), 64)
        return hex(derived.copyOfRange(0, 32)) to derived.copyOfRange(32, 64)
    }

    fun authorizationHeader(
        method: String, url: String, sessionTokenHex: String,
        context: String = "identity.mozilla.com/picl/v1/sessionToken",
    ): String {
        val (id, key) = credentials(sessionTokenHex, context)
        val uri = URI(url)
        val ts = System.currentTimeMillis() / 1000
        val nonce = Base64.getEncoder().encodeToString(ByteArray(6).also { SecureRandom().nextBytes(it) }).take(6)
        val resource = buildString {
            append(uri.rawPath ?: "/")
            if (!uri.rawQuery.isNullOrEmpty()) append("?").append(uri.rawQuery)
        }
        val port = when {
            uri.port > 0 -> uri.port
            uri.scheme == "https" -> 443
            else -> 80
        }
        val normalized = "hawk.1.header\n$ts\n$nonce\n${method.uppercase()}\n$resource\n${uri.host}\n$port\n\n\n"
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        val macB64 = Base64.getEncoder().encodeToString(mac.doFinal(normalized.toByteArray(Charsets.UTF_8)))
        return "Hawk id=\"$id\", ts=\"$ts\", nonce=\"$nonce\", mac=\"$macB64\""
    }
}

data class FxaTokens(val accessToken: String, val refreshToken: String)

object FxaClient {
    const val CLIENT_ID = "5882386c6d801776"
    const val SCOPE = "profile https://identity.mozilla.com/apps/vpn"
    private val json = Json { ignoreUnknownKeys = true }

    private fun parseTokens(body: String, previousRefresh: String = ""): FxaTokens {
        val o = json.parseToJsonElement(body).jsonObject
        val access = o["access_token"]?.jsonPrimitive?.content
            ?: throw IllegalStateException("FxA token response had no access_token: ${body.take(200)}")
        val refresh = o["refresh_token"]?.jsonPrimitive?.content ?: previousRefresh
        return FxaTokens(access, refresh)
    }

    /** Preferred Android path: sessionToken (Hawk) -> fxa-credentials grant. */
    fun tokensFromSessionToken(sessionTokenHex: String): FxaTokens {
        val hawk = Hawk.authorizationHeader("POST", "https://oauth.accounts.firefox.com/v1/token", sessionTokenHex)
        val body = """{"client_id":"$CLIENT_ID","grant_type":"fxa-credentials","scope":"$SCOPE","access_type":"offline"}"""
        return try {
            parseTokens(Http.postJson("https://oauth.accounts.firefox.com/v1/token", body, mapOf("Authorization" to hawk)))
        } catch (e: Exception) {
            // Android falls back to the api.accounts host on 406/invalid.
            val hawk2 = Hawk.authorizationHeader("POST", "https://api.accounts.firefox.com/v1/oauth/token", sessionTokenHex)
            parseTokens(Http.postJson("https://api.accounts.firefox.com/v1/oauth/token", body, mapOf("Authorization" to hawk2)))
        }
    }

    fun refresh(refreshToken: String): FxaTokens {
        val body = """{"client_id":"$CLIENT_ID","grant_type":"refresh_token","refresh_token":${json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(refreshToken))},"scope":"$SCOPE"}"""
        return parseTokens(Http.postJson("https://oauth.accounts.firefox.com/v1/token", body), refreshToken)
    }

    fun destroyRefreshToken(refreshToken: String) {
        runCatching {
            Http.postJson("https://oauth.accounts.firefox.com/v1/destroy", """{"refresh_token":${kotlinx.serialization.json.JsonPrimitive(refreshToken)}}""")
        }
    }

    fun profile(accessToken: String): String {
        val body = Http.get("https://profile.accounts.firefox.com/v1/profile", mapOf("Authorization" to "Bearer $accessToken"))
        val o = json.parseToJsonElement(body).jsonObject
        return o["email"]?.jsonPrimitive?.content ?: o["uid"]?.jsonPrimitive?.content ?: "Firefox account"
    }

    fun sha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/** Guardian (vpn.mozilla.org) — the Firefox IP Protection proxy pass + entitlement. */
object GuardianClient {
    private val json = Json { ignoreUnknownKeys = true }
    private const val BASE = "https://vpn.mozilla.org"

    fun fpnToken(accessToken: String): String {
        val body = Http.get("$BASE/api/v1/fpn/token", mapOf("Authorization" to "Bearer $accessToken"))
        val o = json.parseToJsonElement(body).jsonObject
        return o["token"]?.jsonPrimitive?.content
            ?: throw IllegalStateException("Guardian returned no proxy pass")
    }

    fun fpnActivate(accessToken: String) {
        Http.postJson("$BASE/api/v1/fpn/activate", "", mapOf("Authorization" to "Bearer $accessToken"))
    }

    /** token, activating first if Guardian says the account is not entitled yet. */
    fun tokenWithActivation(accessToken: String): String = try {
        fpnToken(accessToken)
    } catch (e: Exception) {
        fpnActivate(accessToken)
        fpnToken(accessToken)
    }
}

/** Firefox IP Protection server list (Remote Settings, unauthenticated). */
object FoxyServerList {
    private val json = Json { ignoreUnknownKeys = true }
    private const val URL =
        "https://firefox.settings.services.mozilla.com/v1/buckets/main/collections/vpn-serverlist/records"

    data class Candidate(val countryCode: String, val countryName: String, val city: String, val host: String, val port: Int)

    fun fetch(): List<Candidate> {
        val root = json.parseToJsonElement(Http.get(URL)).jsonObject
        val data = root["data"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        val out = mutableListOf<Candidate>()
        for (rec in data) {
            val country = (rec as? kotlinx.serialization.json.JsonObject)?.get("country") as? kotlinx.serialization.json.JsonObject ?: continue
            val cCode = country["code"]?.jsonPrimitive?.content ?: continue
            val cName = country["name"]?.jsonPrimitive?.content ?: cCode
            val cities = country["cities"] as? kotlinx.serialization.json.JsonArray ?: continue
            for (cityEl in cities) {
                val city = cityEl as? kotlinx.serialization.json.JsonObject ?: continue
                val cityName = city["name"]?.jsonPrimitive?.content ?: ""
                val servers = city["servers"] as? kotlinx.serialization.json.JsonArray ?: continue
                for (srvEl in servers) {
                    val srv = srvEl as? kotlinx.serialization.json.JsonObject ?: continue
                    if (srv["quarantined"]?.jsonPrimitive?.content == "true") continue
                    val hostname = srv["hostname"]?.jsonPrimitive?.content ?: continue
                    var host = hostname
                    var port = srv["port"]?.jsonPrimitive?.content?.toIntOrNull() ?: 2499
                    val protocols = srv["protocols"] as? kotlinx.serialization.json.JsonArray
                    protocols?.forEach { p ->
                        val po = p as? kotlinx.serialization.json.JsonObject ?: return@forEach
                        if (po["name"]?.jsonPrimitive?.content == "connect") {
                            host = po["host"]?.jsonPrimitive?.content ?: host
                            port = po["port"]?.jsonPrimitive?.content?.toIntOrNull() ?: port
                        }
                    }
                    out += Candidate(cCode, cName, cityName, host, port)
                }
            }
        }
        return out
    }
}
