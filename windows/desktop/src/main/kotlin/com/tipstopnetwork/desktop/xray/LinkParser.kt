package com.tipstopnetwork.desktop.xray

import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Share-link parser for vless://, vmess://, trojan://, ss:// and
 * wireguard:// links — same link families and field semantics as the
 * Android app's profile parser (profiles/ package).
 */
data class ParsedProfile(
    val name: String,
    val protocol: String, // vless | vmess | trojan | shadowsocks | wireguard
    val server: String,
    val port: Int,
    val id: String = "",        // uuid (vless/vmess)
    val password: String = "",  // trojan password / ss password
    val method: String = "",    // ss method / vmess security
    val alterId: Int = 0,
    val network: String = "tcp",
    val security: String = "",  // "", none, tls, reality
    val sni: String = "",
    val host: String = "",
    val path: String = "",
    val flow: String = "",
    val fingerprint: String = "",
    val publicKey: String = "", // reality pbk
    val shortId: String = "",   // reality sid
    val alpn: String = "",
    val rawLink: String = "",
)

object LinkParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(link: String): ParsedProfile {
        val l = link.trim()
        return when {
            l.startsWith("vless://") -> parseVless(l)
            l.startsWith("vmess://") -> parseVmess(l)
            l.startsWith("trojan://") -> parseTrojan(l)
            l.startsWith("ss://") -> parseShadowsocks(l)
            l.startsWith("wireguard://") || l.startsWith("wg://") ->
                ParsedProfile(name = "WireGuard", protocol = "wireguard", server = "", port = 0, rawLink = l)
            else -> throw IllegalArgumentException("Unsupported link: ${l.take(24)}…")
        }
    }

    private fun dec(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun b64decode(s: String): String {
        val norm = s.replace('-', '+').replace('_', '/')
        val padded = norm + "=".repeat((4 - norm.length % 4) % 4)
        return String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
    }

    private fun queryOf(uri: URI): Map<String, String> =
        (uri.rawQuery ?: "").split("&").filter { it.isNotEmpty() }.mapNotNull {
            val i = it.indexOf('=')
            if (i < 0) it to "" else it.substring(0, i) to dec(it.substring(i + 1))
        }.toMap()

    private fun parseVless(link: String): ParsedProfile {
        val uri = URI(link)
        val q = queryOf(uri)
        return ParsedProfile(
            name = dec(uri.fragment ?: "VLESS"),
            protocol = "vless",
            server = uri.host ?: "",
            port = if (uri.port > 0) uri.port else 443,
            id = uri.userInfo ?: "",
            network = q["type"] ?: "tcp",
            security = q["security"] ?: "",
            sni = q["sni"] ?: q["peer"] ?: "",
            host = q["host"] ?: "",
            path = q["path"] ?: "",
            flow = q["flow"] ?: "",
            fingerprint = q["fp"] ?: "chrome",
            publicKey = q["pbk"] ?: "",
            shortId = q["sid"] ?: "",
            alpn = q["alpn"] ?: "",
            rawLink = link,
        )
    }

    private fun parseTrojan(link: String): ParsedProfile {
        val uri = URI(link)
        val q = queryOf(uri)
        return ParsedProfile(
            name = dec(uri.fragment ?: "Trojan"),
            protocol = "trojan",
            server = uri.host ?: "",
            port = if (uri.port > 0) uri.port else 443,
            password = dec(uri.userInfo ?: ""),
            network = q["type"] ?: "tcp",
            security = q["security"] ?: "tls",
            sni = q["sni"] ?: q["peer"] ?: "",
            host = q["host"] ?: "",
            path = q["path"] ?: "",
            fingerprint = q["fp"] ?: "chrome",
            alpn = q["alpn"] ?: "",
            rawLink = link,
        )
    }

    private fun parseVmess(link: String): ParsedProfile {
        val obj = json.parseToJsonElement(b64decode(link.removePrefix("vmess://"))).jsonObject
        fun s(k: String) = obj[k]?.jsonPrimitive?.content ?: ""
        return ParsedProfile(
            name = s("ps").ifEmpty { "VMess" },
            protocol = "vmess",
            server = s("add"),
            port = s("port").toIntOrNull() ?: 443,
            id = s("id"),
            alterId = s("aid").toIntOrNull() ?: 0,
            method = s("scy").ifEmpty { "auto" },
            network = s("net").ifEmpty { "tcp" },
            security = if (s("tls") == "tls") "tls" else "",
            sni = s("sni"),
            host = s("host"),
            path = s("path"),
            fingerprint = s("fp").ifEmpty { "chrome" },
            alpn = s("alpn"),
            rawLink = link,
        )
    }

    private fun parseShadowsocks(link: String): ParsedProfile {
        // SIP002: ss://base64(method:password)@host:port/?plugin=…#name  |  legacy ss://base64(all)#name
        val noFrag = link.substringBefore('#')
        val name = dec(link.substringAfter('#', "Shadowsocks"))
        val body = noFrag.removePrefix("ss://").substringBefore('?').substringBefore('/')
        return if (body.contains('@')) {
            val userInfo = body.substringBefore('@')
            val hostPort = body.substringAfter('@')
            val creds = runCatching { b64decode(userInfo) }.getOrDefault(userInfo)
            val method = creds.substringBefore(':')
            val password = creds.substringAfter(':', "")
            val host = hostPort.substringBefore(':')
            val port = hostPort.substringAfter(':', "8388").toIntOrNull() ?: 8388
            ParsedProfile(name, "shadowsocks", host, port, password = dec(password), method = method, rawLink = link)
        } else {
            val all = b64decode(body)
            val creds = all.substringBefore('@')
            val hostPort = all.substringAfter('@')
            ParsedProfile(
                name, "shadowsocks",
                hostPort.substringBefore(':'), hostPort.substringAfter(':', "8388").toIntOrNull() ?: 8388,
                password = creds.substringAfter(':', ""), method = creds.substringBefore(':'), rawLink = link,
            )
        }
    }

    /** Decode a subscription body: base64 blob or plain text, one link per line. */
    fun parseSubscriptionBody(body: String): List<String> {
        // Android import semantics: plain parse first, then keep
        // base64-decoding (up to 3 passes) while the result still looks
        // encoded and contains no "://" — bodies are often double-encoded.
        var text = body.trim()
        repeat(3) {
            if (!text.contains("://")) {
                val decoded = runCatching { b64decode(text.replace(Regex("\\s"), "")) }.getOrNull()
                if (!decoded.isNullOrBlank() && decoded != text) text = decoded.trim()
            }
        }
        return text.lineSequence().map { it.trim() }
            .filter { it.contains("://") }.toList()
    }
}
