package com.tipstopnetwork.desktop.engines

import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.XECPrivateKey
import java.security.interfaces.XECPublicKey
import java.security.spec.NamedParameterSpec
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.tipstopnetwork.desktop.net.Http
import com.tipstopnetwork.desktop.store.WgTunnel

/** X25519 key pair (WireGuard keys), generated with the JDK's XDH support. */
object WgKeys {
    data class Pair(val privateB64: String, val publicB64: String)

    fun generate(): Pair {
        val kpg = KeyPairGenerator.getInstance("XDH")
        kpg.initialize(NamedParameterSpec.X25519)
        val kp = kpg.generateKeyPair()
        // JCA returns the X25519 scalar already in little-endian wire order.
        val privRaw = (kp.private as XECPrivateKey).scalar.get()
        val priv = ByteArray(32)
        System.arraycopy(privRaw, 0, priv, 0, minOf(32, privRaw.size))
        // getU() is the u-coordinate as an integer whose little-endian form is
        // the wire encoding; BigInteger.toByteArray() is big-endian signed.
        val uBytes = (kp.public as XECPublicKey).u.toByteArray()
        val pub = ByteArray(32)
        val reversed = uBytes.reversedArray()
        System.arraycopy(reversed, 0, pub, 0, minOf(32, reversed.size))
        return Pair(
            Base64.getEncoder().encodeToString(priv),
            Base64.getEncoder().encodeToString(pub),
        )
    }
}

fun b64Url(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

/**
 * Mozilla VPN (paid subscription) — desktop port of MozillaBrowserLogin /
 * MozillaVpnAccount / MozillaWg.
 *
 * Login: PKCE in the system browser. Android returns via the
 * mozilla-vpn:// deep link; the desktop build asks the user to paste the
 * `code` from the success page URL (the page shows it / it is in the
 * address bar), then exchanges it at /api/v2/vpn/login/verify.
 */
object MozillaVpnClient {
    private val json = Json { ignoreUnknownKeys = true }
    private const val BASE = "https://vpn.mozilla.org"

    @Volatile var pendingVerifier: String? = null
        private set

    fun beginLogin(): String {
        val verifier = b64Url(ByteArray(48).also { SecureRandom().nextBytes(it) })
        pendingVerifier = verifier
        val challenge = b64Url(java.security.MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        return "$BASE/api/v2/vpn/login/android?code_challenge=$challenge&code_challenge_method=S256" +
            "&utm_medium=vpn-client&utm_source=windows-customtab-flow"
    }

    /** Exchange a pasted code (or a full success URL containing code=) for the long-lived Guardian token. */
    fun completeLogin(codeOrUrl: String): String {
        val verifier = pendingVerifier ?: throw IllegalStateException("Start the Mozilla VPN sign-in first.")
        val code = if (codeOrUrl.contains("code=")) {
            codeOrUrl.substringAfter("code=").substringBefore('&').substringBefore('#')
                .let { java.net.URLDecoder.decode(it, "UTF-8") }
        } else codeOrUrl.trim()
        val body = """{"code":${JsonPrimitive(code)},"code_verifier":${JsonPrimitive(verifier)}}"""
        val resp = Http.postJson("$BASE/api/v2/vpn/login/verify", body)
        val o = json.parseToJsonElement(resp).jsonObject
        return o["token"]?.jsonPrimitive?.content
            ?: throw IllegalStateException("Mozilla VPN login returned no token")
    }

    data class MozServer(
        val countryCode: String, val countryName: String, val city: String,
        val hostname: String, val publicKey: String,
        val ipv4AddrIn: String, val ipv6AddrIn: String, val ipv4Gateway: String,
    )

    fun servers(token: String): List<MozServer> {
        val root = json.parseToJsonElement(
            Http.get("$BASE/api/v1/vpn/servers", mapOf("Authorization" to "Bearer $token"))
        ).jsonObject
        val countries = root["countries"] as? JsonArray ?: return emptyList()
        val out = mutableListOf<MozServer>()
        for (cEl in countries) {
            val c = cEl as? JsonObject ?: continue
            val cCode = c["code"]?.jsonPrimitive?.content ?: continue
            val cName = c["name"]?.jsonPrimitive?.content ?: cCode
            val cities = c["cities"] as? JsonArray ?: continue
            for (cityEl in cities) {
                val city = cityEl as? JsonObject ?: continue
                val cityName = city["name"]?.jsonPrimitive?.content ?: ""
                val servers = city["servers"] as? JsonArray ?: continue
                for (sEl in servers) {
                    val s = sEl as? JsonObject ?: continue
                    out += MozServer(
                        countryCode = cCode, countryName = cName, city = cityName,
                        hostname = s["hostname"]?.jsonPrimitive?.content ?: continue,
                        publicKey = s["public_key"]?.jsonPrimitive?.content ?: continue,
                        ipv4AddrIn = s["ipv4_addr_in"]?.jsonPrimitive?.content ?: continue,
                        ipv6AddrIn = s["ipv6_addr_in"]?.jsonPrimitive?.content ?: "",
                        ipv4Gateway = s["ipv4_gateway"]?.jsonPrimitive?.content ?: "10.64.0.1",
                    )
                }
            }
        }
        return out
    }

    data class Device(val ipv4Address: String, val ipv6Address: String)

    /** Register this PC as a Mozilla VPN device; returns our assigned tunnel addresses. */
    fun registerDevice(token: String, pubkey: String, uniqueId: String): Device {
        val body = """{"name":"TipsTopNetwork Windows","unique_id":${JsonPrimitive(uniqueId)},"pubkey":${JsonPrimitive(pubkey)}}"""
        val resp = Http.postJson("$BASE/api/v1/vpn/device", body, mapOf("Authorization" to "Bearer $token"))
        val o = json.parseToJsonElement(resp).jsonObject
        return Device(
            ipv4Address = o["ipv4_address"]?.jsonPrimitive?.content ?: "",
            ipv6Address = o["ipv6_address"]?.jsonPrimitive?.content ?: "",
        )
    }

    /** Build the stored WG tunnel for [server] once the device is registered (Android MozillaWg shape). */
    fun buildTunnel(server: MozServer, keys: WgKeys.Pair, device: Device): WgTunnel {
        val conf = buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = ${keys.privateB64}")
            appendLine("Address = ${device.ipv4Address}/32${if (device.ipv6Address.isNotEmpty()) ", ${device.ipv6Address}/128" else ""}")
            appendLine("DNS = ${server.ipv4Gateway}")
            appendLine("MTU = 1280")
            appendLine()
            appendLine("[Peer]")
            appendLine("PublicKey = ${server.publicKey}")
            appendLine("Endpoint = ${server.ipv4AddrIn}:51820")
            appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
            appendLine("PersistentKeepalive = 25")
        }
        return WgTunnel(
            name = "Mozilla VPN — ${server.countryName} / ${server.city}",
            conf = conf,
            source = "mozilla",
        )
    }

    fun stableDeviceId(): String = UUID.randomUUID().toString()
}
