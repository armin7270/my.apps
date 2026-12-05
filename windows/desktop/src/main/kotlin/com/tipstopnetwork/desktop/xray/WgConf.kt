package com.tipstopnetwork.desktop.xray

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * WireGuard .conf parser + conversion to an Xray `wireguard` outbound —
 * mirrors the Android app (engine/wireguard): the tunnel runs userspace
 * inside xray.exe (noKernelTun), so no driver/admin rights are needed.
 */
data class WgPeer(
    val publicKey: String,
    val preSharedKey: String = "",
    val endpoint: String = "",
    val allowedIPs: List<String> = listOf("0.0.0.0/0", "::/0"),
    val keepAlive: Int = 0,
)

data class WgConfig(
    val privateKey: String,
    val addresses: List<String>,
    val dns: List<String> = emptyList(),
    val mtu: Int = 1280,
    /** AmneziaWG/WARP reserved bytes (client_id), 3 ints 0..255. */
    val reserved: List<Int> = emptyList(),
    val peers: List<WgPeer>,
    /** AmneziaWG junk params present (Jc/Jmin/…) → non-neutral config. */
    val hasAmneziaParams: Boolean = false,
)

object WgConfParser {
    fun parse(text: String): WgConfig {
        var section = ""
        var privateKey = ""
        var addresses = listOf<String>()
        var dns = listOf<String>()
        var mtu = 1280
        var reserved = listOf<Int>()
        var amnezia = false
        val peers = mutableListOf<MutableMap<String, String>>()
        var cur: MutableMap<String, String>? = null

        fun flushPeer() { cur?.let { peers += it }; cur = null }

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[")) {
                if (section == "peer") flushPeer()
                section = line.trim('[', ']').lowercase()
                if (section == "peer") cur = mutableMapOf()
                continue
            }
            val idx = line.indexOf('=')
            if (idx < 0) continue
            val key = line.substring(0, idx).trim().lowercase()
            val value = line.substring(idx + 1).trim()
            if (key in setOf("jc", "jmin", "jmax", "s1", "s2", "h1", "h2", "h3", "h4")) amnezia = true
            when (section) {
                "interface" -> when (key) {
                    "privatekey" -> privateKey = value
                    "address" -> addresses = value.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    "dns" -> dns = value.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    "mtu" -> mtu = value.toIntOrNull() ?: mtu
                    "reserved" -> reserved = value.split(",").mapNotNull { it.trim().toIntOrNull() }
                }
                "peer" -> cur?.put(key, value)
            }
        }
        if (section == "peer") flushPeer()
        require(privateKey.isNotEmpty()) { "WireGuard config has no PrivateKey" }
        require(peers.isNotEmpty()) { "WireGuard config has no [Peer] section" }
        return WgConfig(
            privateKey = privateKey,
            addresses = addresses.ifEmpty { listOf("172.16.0.2/32") },
            dns = dns,
            mtu = mtu,
            reserved = reserved,
            hasAmneziaParams = amnezia,
            peers = peers.map { m ->
                WgPeer(
                    publicKey = m["publickey"].orEmpty(),
                    preSharedKey = m["presharedkey"].orEmpty(),
                    endpoint = m["endpoint"].orEmpty(),
                    allowedIPs = m["allowedips"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                        ?: listOf("0.0.0.0/0", "::/0"),
                    keepAlive = m["persistentkeepalive"]?.toIntOrNull() ?: 0,
                )
            },
        )
    }

    /** Accepts a `wireguard://` link and converts it to .conf text (subset the Android app supports). */
    fun fromLink(link: String): String {
        val uri = java.net.URI(link)
        val privateKey = java.net.URLDecoder.decode(uri.userInfo ?: "", "UTF-8")
        val host = uri.host ?: ""
        val port = if (uri.port > 0) uri.port else 51820
        val q = (uri.query ?: "").split("&").mapNotNull {
            val i = it.indexOf('='); if (i < 0) null else it.substring(0, i) to java.net.URLDecoder.decode(it.substring(i + 1), "UTF-8")
        }.toMap()
        return buildString {
            appendLine("[Interface]")
            appendLine("PrivateKey = $privateKey")
            appendLine("Address = ${q["address"] ?: "172.16.0.2/32"}")
            appendLine("DNS = ${q["dns"] ?: "1.1.1.1"}")
            appendLine("MTU = ${q["mtu"] ?: "1280"}")
            q["reserved"]?.let { appendLine("Reserved = ${it.replace("/", ",")}") }
            appendLine()
            appendLine("[Peer]")
            appendLine("PublicKey = ${q["publickey"] ?: ""}")
            q["presharedkey"]?.let { appendLine("PresharedKey = $it") }
            appendLine("Endpoint = $host:$port")
            appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
        }
    }
}

/** Convert to the Xray wireguard outbound settings object (Android-identical shape). */
fun WgConfig.toXrayOutbound(tag: String = "proxy"): JsonObject = buildJsonObject {
    put("tag", tag)
    put("protocol", "wireguard")
    putJsonObject("settings") {
        put("secretKey", privateKey)
        putJsonArray("address") { addresses.forEach { add(JsonPrimitive(it)) } }
        put("mtu", mtu)
        put("noKernelTun", true)
        put("domainStrategy", "ForceIPv4")
        if (reserved.size == 3) putJsonArray("reserved") { reserved.forEach { add(JsonPrimitive(it)) } }
        putJsonArray("peers") {
            peers.forEach { p ->
                add(buildJsonObject {
                    put("publicKey", p.publicKey)
                    put("endpoint", p.endpoint)
                    if (p.preSharedKey.isNotEmpty()) put("preSharedKey", p.preSharedKey)
                    if (p.keepAlive > 0) put("keepAlive", p.keepAlive)
                    putJsonArray("allowedIPs") { p.allowedIPs.forEach { add(JsonPrimitive(it)) } }
                })
            }
        }
    }
}
