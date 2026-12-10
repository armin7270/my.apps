package com.tipstopnetwork.app.engine.panel

import com.tipstopnetwork.app.profiles.Base64Codec
import com.tipstopnetwork.app.profiles.ProfileUriParser
import com.tipstopnetwork.app.profiles.ProxyProfile
import com.tipstopnetwork.app.profiles.SubscriptionConfigParser
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class PanelParseResult(
    val configs: List<PanelConfig>,
    val invalidCount: Int,
)

/**
 * Parses a BPB-style panel subscription payload into [PanelConfig]s.
 *
 * Verified against our panel source (~/workspace/bpb-panel/our-panel):
 *  - `sub/raw`  -> Base64 list of `vless://` / `trojan://` URIs (WS transport).
 *  - `sub/warp`, `sub/normal`, `sub/fragment` (app=xray) -> full Xray JSON
 *    whose proxy outbounds are VLESS/Trojan/WireGuard (WARP carries
 *    `reserved` bytes + `secretKey`); app=sing-box returns sing-box JSON.
 * Generic subscriptions are also accepted: raw newline URI lists, Base64
 * (standard/urlsafe, padded or not), `wireguard://` / `wg://`, `ss://`,
 * `vmess://`, and WireGuard `.conf` text.
 *
 * VLESS/Trojan/VMess URI parsing is reused from [SubscriptionConfigParser] /
 * [ProfileUriParser]; only the endpoint (which those replace with a local
 * forward placeholder) is re-read from the raw URI here.
 */
object PanelSubscriptionParser {
    private val EXTRA_URI = Regex("(?i)(?:wireguard|wg|ss)://[^\\s<>\\\"']+")
    private val SUPPORTED_JSON_PROTOCOLS = setOf("vless", "trojan", "vmess", "shadowsocks", "wireguard")

    fun parse(raw: String, sourceKey: String): PanelParseResult {
        if (raw.isBlank()) return PanelParseResult(emptyList(), 0)
        val configs = LinkedHashMap<String, PanelConfig>()
        var invalid = 0

        fun add(config: PanelConfig?) {
            if (config == null) {
                invalid++
                return
            }
            configs.putIfAbsent(config.id, config)
        }

        for (payload in payloadCandidates(raw)) {
            val trimmed = payload.trim()
            if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                val (jsonConfigs, jsonInvalid) = parseJsonPayload(trimmed, sourceKey)
                jsonConfigs.forEach(::add)
                invalid += jsonInvalid
                continue
            }
            if (trimmed.contains("[Interface]", ignoreCase = true)) {
                parseWireGuardConf(trimmed, sourceKey).forEach(::add)
                continue
            }
            // Existing parser: Base64 expansion + vless/trojan/vmess URIs.
            val parsed = SubscriptionConfigParser.parse(payload)
            invalid += parsed.invalidCount
            parsed.profiles.forEach { profile -> add(fromProfile(profile, sourceKey)) }
            // Schemes the existing parser does not know.
            EXTRA_URI.findAll(payload).forEach { match ->
                val uri = match.value.trim().trimEnd(',', ';', ')', ']', '}')
                add(
                    when {
                        uri.startsWith("ss://", ignoreCase = true) -> parseShadowsocks(uri, sourceKey)
                        else -> parseWireGuardUri(uri, sourceKey)
                    },
                )
            }
        }
        return PanelParseResult(configs.values.toList(), invalid)
    }

    /** Raw text plus its Base64 decoding (whole-payload), when it decodes to text. */
    private fun payloadCandidates(raw: String): List<String> {
        val out = mutableListOf(raw)
        val collapsed = raw.filterNot(Char::isWhitespace)
        if (!raw.contains("://") && collapsed.length >= 24 &&
            collapsed.all { it.isLetterOrDigit() || it in "+/-_=" }
        ) {
            runCatching { Base64Codec.decode(collapsed).toString(Charsets.UTF_8) }
                .getOrNull()
                ?.takeIf { it.contains("://") || it.trimStart().startsWith("{") || it.trimStart().startsWith("[") }
                ?.let(out::add)
        }
        return out
    }

    // ── URI configs via the existing profile parser ─────────────────────────

    private fun fromProfile(profile: ProxyProfile, sourceKey: String): PanelConfig? {
        val (host, port) = endpointOf(profile) ?: return null
        val protocol = PanelProtocol.fromWire(profile.protocol.wireName) ?: return null
        val outbound = PanelOutboundBuilder.fromProfile(profile, host, port)
        return PanelConfig(
            id = PanelStore.configId(sourceKey, profile.rawUri.ifBlank { outbound }),
            name = profile.name.ifBlank { "${protocol.badge} · $host" },
            protocol = protocol,
            rawUri = profile.rawUri,
            outboundJson = outbound,
            serverHost = host,
            serverPort = port,
            sourceKey = sourceKey,
        )
    }

    /** The real endpoint; [ProxyProfile] itself carries a local-forward placeholder. */
    private fun endpointOf(profile: ProxyProfile): Pair<String, Int>? {
        val raw = profile.rawUri.trim()
        if (raw.startsWith("vmess://", ignoreCase = true)) {
            val encoded = raw.substringAfter("://").substringBefore('#').trim()
            val json = runCatching {
                JSONObject(Base64Codec.decode(encoded).toString(Charsets.UTF_8))
            }.getOrNull() ?: return null
            val host = json.optString("add").trim()
            val port = json.optString("port", "443").toIntOrNull() ?: json.optInt("port", 443)
            return if (host.isNotBlank() && port in 1..65_535) host to port else null
        }
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val host = uri.host?.trim()?.removePrefix("[")?.removeSuffix("]").orEmpty()
        val port = if (uri.port == -1) 443 else uri.port
        return if (host.isNotBlank() && port in 1..65_535) host to port else null
    }

    // ── Shadowsocks ──────────────────────────────────────────────────────────

    private fun parseShadowsocks(raw: String, sourceKey: String): PanelConfig? {
        return runCatching {
            val name = decode(raw.substringAfter('#', "")).ifBlank { "" }
            val body = raw.substringAfter("://").substringBefore('#')
            val query = body.substringAfter('?', "")
            require(!query.contains("plugin", ignoreCase = true)) { "ss plugin unsupported" }
            val authority = body.substringBefore('?')
            val decodedAuthority = if ('@' in authority) {
                authority
            } else {
                Base64Codec.decode(authority).toString(Charsets.UTF_8)
            }
            val userInfo = decodedAuthority.substringBeforeLast('@')
            val hostPort = decodedAuthority.substringAfterLast('@')
            val credentials = if (':' in userInfo) {
                decode(userInfo)
            } else {
                Base64Codec.decode(userInfo).toString(Charsets.UTF_8)
            }
            val method = credentials.substringBefore(':').trim()
            val password = credentials.substringAfter(':', "")
            require(method.isNotBlank() && password.isNotEmpty()) { "ss credentials missing" }
            val (host, port) = splitHostPort(hostPort) ?: error("ss endpoint invalid")
            val outbound = JSONObject()
                .put("tag", "proxy")
                .put("protocol", "shadowsocks")
                .put(
                    "settings",
                    JSONObject().put(
                        "servers",
                        JSONArray().put(
                            JSONObject()
                                .put("address", host)
                                .put("port", port)
                                .put("method", method)
                                .put("password", password)
                                .put("network", "tcp,udp"),
                        ),
                    ),
                )
                .toString()
            PanelConfig(
                id = PanelStore.configId(sourceKey, raw),
                name = name.ifBlank { "SS · $host" },
                protocol = PanelProtocol.SHADOWSOCKS,
                rawUri = raw,
                outboundJson = outbound,
                serverHost = host,
                serverPort = port,
                sourceKey = sourceKey,
            )
        }.getOrNull()
    }

    // ── WireGuard URI / conf ─────────────────────────────────────────────────

    private fun parseWireGuardUri(raw: String, sourceKey: String): PanelConfig? {
        return runCatching {
            val uri = URI(raw)
            val privateKey = decode(uri.rawUserInfo.orEmpty()).trim()
            require(privateKey.isNotBlank()) { "wireguard private key missing" }
            val host = uri.host?.trim()?.removePrefix("[")?.removeSuffix("]").orEmpty()
            val port = if (uri.port == -1) 2408 else uri.port
            require(host.isNotBlank() && port in 1..65_535) { "wireguard endpoint invalid" }
            val query = parseQuery(uri.rawQuery)
            val publicKey = (query["publickey"] ?: query["publicKey"] ?: query["peerpublickey"]).orEmpty().trim()
            require(publicKey.isNotBlank()) { "wireguard public key missing" }
            val addresses = (query["address"] ?: query["addresses"] ?: query["localaddress"])
                .orEmpty().split(',').map { it.trim() }.filter { it.isNotBlank() }
                .ifEmpty { listOf("172.16.0.2/32") }
            val name = decode(uri.rawFragment.orEmpty()).trim()
            val outbound = wireGuardOutbound(
                privateKey = privateKey,
                addresses = addresses,
                mtu = query["mtu"]?.toIntOrNull() ?: 1280,
                endpoint = if (':' in host && !host.startsWith("[")) "[$host]:$port" else "$host:$port",
                publicKey = publicKey,
                presharedKey = (query["presharedkey"] ?: query["presharedKey"]).orEmpty().trim(),
                keepAlive = (query["keepalive"] ?: query["persistentkeepalive"])?.toIntOrNull() ?: 25,
                reserved = parseReserved(query["reserved"]),
            )
            PanelConfig(
                id = PanelStore.configId(sourceKey, raw),
                name = name.ifBlank { "WARP · $host" },
                protocol = PanelProtocol.WIREGUARD,
                rawUri = raw,
                outboundJson = outbound,
                serverHost = host,
                serverPort = port,
                sourceKey = sourceKey,
            )
        }.getOrNull()
    }

    private fun parseWireGuardConf(text: String, sourceKey: String): List<PanelConfig> {
        val blocks = text.split(Regex("(?i)(?=\\[Interface\\])"))
            .filter { it.contains("[Interface]", ignoreCase = true) }
        return blocks.mapNotNull { block ->
            runCatching {
                val fields = HashMap<String, String>()
                var section = ""
                block.lineSequence().forEach { line ->
                    val clean = line.substringBefore('#').trim()
                    when {
                        clean.startsWith("[") -> section = clean.lowercase()
                        '=' in clean -> {
                            val key = clean.substringBefore('=').trim().lowercase()
                            fields["$section/$key"] = clean.substringAfter('=').trim()
                        }
                    }
                }
                val privateKey = fields["[interface]/privatekey"].orEmpty()
                val publicKey = fields["[peer]/publickey"].orEmpty()
                val endpoint = fields["[peer]/endpoint"].orEmpty()
                require(privateKey.isNotBlank() && publicKey.isNotBlank() && endpoint.isNotBlank()) {
                    "wireguard conf incomplete"
                }
                val (host, port) = splitHostPort(endpoint) ?: error("wireguard endpoint invalid")
                val addresses = fields["[interface]/address"].orEmpty()
                    .split(',').map { it.trim() }.filter { it.isNotBlank() }
                    .ifEmpty { listOf("172.16.0.2/32") }
                val outbound = wireGuardOutbound(
                    privateKey = privateKey,
                    addresses = addresses,
                    mtu = fields["[interface]/mtu"]?.toIntOrNull() ?: 1280,
                    endpoint = endpoint,
                    publicKey = publicKey,
                    presharedKey = fields["[peer]/presharedkey"].orEmpty(),
                    keepAlive = fields["[peer]/persistentkeepalive"]?.toIntOrNull() ?: 25,
                    reserved = parseReserved(fields["[peer]/reserved"] ?: fields["[interface]/reserved"]),
                )
                PanelConfig(
                    id = PanelStore.configId(sourceKey, outbound),
                    name = "WARP · $host",
                    protocol = PanelProtocol.WIREGUARD,
                    outboundJson = outbound,
                    serverHost = host,
                    serverPort = port,
                    sourceKey = sourceKey,
                )
            }.getOrNull()
        }
    }

    /**
     * Xray WireGuard outbound, same shape the BPB panel emits for WARP
     * (address incl. WARP IPv6, mtu 1280, reserved bytes, secretKey).
     */
    internal fun wireGuardOutbound(
        privateKey: String,
        addresses: List<String>,
        mtu: Int,
        endpoint: String,
        publicKey: String,
        presharedKey: String,
        keepAlive: Int,
        reserved: List<Int>,
    ): String {
        val peer = JSONObject()
            .put("endpoint", endpoint)
            .put("publicKey", publicKey)
            .put("keepAlive", keepAlive.coerceIn(0, 65_535))
        if (presharedKey.isNotBlank()) peer.put("preSharedKey", presharedKey)
        val settings = JSONObject()
            .put("address", JSONArray(addresses))
            .put("mtu", mtu.coerceIn(576, 1500))
            .put("peers", JSONArray().put(peer))
            .put("secretKey", privateKey)
        if (reserved.isNotEmpty()) settings.put("reserved", JSONArray(reserved))
        return JSONObject()
            .put("tag", "proxy")
            .put("protocol", "wireguard")
            .put("settings", settings)
            .toString()
    }

    /** `1,2,3` decimal bytes, or a Base64 WARP client_id (3 bytes). */
    private fun parseReserved(raw: String?): List<Int> {
        val value = raw?.trim().orEmpty()
        if (value.isBlank()) return emptyList()
        val decimal = value.split(',').map { it.trim().toIntOrNull() }
        if (decimal.all { it != null && it in 0..255 }) return decimal.filterNotNull()
        return runCatching {
            Base64Codec.decode(value).map { it.toInt() and 0xff }
        }.getOrDefault(emptyList())
    }

    // ── Full Xray / sing-box JSON (panel normal/fragment/warp subs) ─────────

    private fun parseJsonPayload(text: String, sourceKey: String): Pair<List<PanelConfig>, Int> {
        val roots: List<JSONObject> = runCatching {
            when {
                text.startsWith("[") -> {
                    val array = JSONArray(text)
                    List(array.length()) { array.optJSONObject(it) }.filterNotNull()
                }
                else -> listOf(JSONObject(text))
            }
        }.getOrDefault(emptyList())
        if (roots.isEmpty()) return emptyList<PanelConfig>() to 1

        val configs = mutableListOf<PanelConfig>()
        var invalid = 0
        for (root in roots) {
            val remarks = root.optString("remarks").ifBlank { root.optString("ps") }
                .ifBlank { root.optString("name") }.trim()
            val outbounds = root.optJSONArray("outbounds")
            if (outbounds == null) {
                // A bare outbound object.
                fromJsonOutbound(root, remarks, sourceKey)?.let(configs::add) ?: invalid++
                continue
            }
            val candidates = List(outbounds.length()) { outbounds.optJSONObject(it) }
                .filterNotNull()
                .filter { outboundProtocol(it) in SUPPORTED_JSON_PROTOCOLS }
            for (outbound in candidates) {
                // Chained outbounds dial through another outbound we are not
                // importing; alone they cannot connect, so skip them.
                val dialer = outbound.optJSONObject("streamSettings")
                    ?.optJSONObject("sockopt")?.optString("dialerProxy").orEmpty()
                if (dialer.isNotBlank()) {
                    invalid++
                    continue
                }
                val tag = outbound.optString("tag").trim()
                val name = when {
                    remarks.isNotBlank() && candidates.size > 1 && tag.isNotBlank() -> "$remarks · $tag"
                    remarks.isNotBlank() -> remarks
                    tag.isNotBlank() -> tag
                    else -> ""
                }
                fromJsonOutbound(outbound, name, sourceKey)?.let(configs::add) ?: invalid++
            }
        }
        return configs to invalid
    }

    private fun outboundProtocol(outbound: JSONObject): String =
        outbound.optString("protocol").ifBlank { outbound.optString("type") }
            .trim().lowercase()

    private fun fromJsonOutbound(
        outbound: JSONObject,
        name: String,
        sourceKey: String,
    ): PanelConfig? {
        val protocolName = outboundProtocol(outbound)
        val protocol = PanelProtocol.fromWire(protocolName) ?: return null
        // sing-box shape (type/server/server_port/…) needs translation.
        val normalized = if (outbound.has("type") && !outbound.has("protocol")) {
            singBoxToXrayOutbound(outbound, protocol) ?: return null
        } else {
            JSONObject(outbound.toString()).put("tag", "proxy")
        }
        val (host, port) = jsonEndpoint(normalized, protocol)
        val material = normalized.toString()
        return PanelConfig(
            id = PanelStore.configId(sourceKey, material),
            name = name.ifBlank { "${protocol.badge} · ${host.ifBlank { "panel" }}" }.take(80),
            protocol = protocol,
            outboundJson = material,
            serverHost = host,
            serverPort = port,
            sourceKey = sourceKey,
        )
    }

    private fun jsonEndpoint(outbound: JSONObject, protocol: PanelProtocol): Pair<String, Int> {
        val settings = outbound.optJSONObject("settings") ?: return "" to 0
        return when (protocol) {
            PanelProtocol.WIREGUARD -> {
                val endpoint = settings.optJSONArray("peers")
                    ?.optJSONObject(0)?.optString("endpoint").orEmpty()
                splitHostPort(endpoint) ?: ("" to 0)
            }
            PanelProtocol.VLESS, PanelProtocol.VMESS -> {
                val first = settings.optJSONArray("vnext")?.optJSONObject(0)
                first?.optString("address").orEmpty() to (first?.optInt("port") ?: 0)
            }
            else -> {
                val first = settings.optJSONArray("servers")?.optJSONObject(0)
                first?.optString("address").orEmpty() to (first?.optInt("port") ?: 0)
            }
        }
    }

    /** Minimal sing-box -> Xray outbound translation for panel sing-box subs. */
    private fun singBoxToXrayOutbound(outbound: JSONObject, protocol: PanelProtocol): JSONObject? {
        return runCatching {
            val host = outbound.optString("server").trim()
            val port = outbound.optInt("server_port", 443)
            when (protocol) {
                PanelProtocol.WIREGUARD -> {
                    val addresses = outbound.optJSONArray("local_address")
                        ?.let { array -> List(array.length()) { array.optString(it) } }
                        .orEmpty().filter { it.isNotBlank() }
                        .ifEmpty { listOf("172.16.0.2/32") }
                    val reserved = outbound.optJSONArray("reserved")
                        ?.let { array -> List(array.length()) { array.optInt(it) } }
                        .orEmpty()
                    JSONObject(
                        wireGuardOutbound(
                            privateKey = outbound.optString("private_key").trim()
                                .ifBlank { error("sing-box wg private_key missing") },
                            addresses = addresses,
                            mtu = outbound.optInt("mtu", 1280),
                            endpoint = if (':' in host && !host.startsWith("[")) "[$host]:$port" else "$host:$port",
                            publicKey = outbound.optString("peer_public_key").trim()
                                .ifBlank { error("sing-box wg peer_public_key missing") },
                            presharedKey = outbound.optString("pre_shared_key").trim(),
                            keepAlive = 25,
                            reserved = reserved,
                        ),
                    )
                }
                PanelProtocol.VLESS, PanelProtocol.TROJAN, PanelProtocol.VMESS -> {
                    require(host.isNotBlank()) { "sing-box server missing" }
                    val tls = outbound.optJSONObject("tls")
                    val transport = outbound.optJSONObject("transport")
                    val network = transport?.optString("type")?.trim()?.lowercase()
                        .takeIf { !it.isNullOrBlank() } ?: "tcp"
                    val stream = JSONObject()
                        .put("network", if (network == "httpupgrade") "httpupgrade" else network)
                        .put("security", if (tls?.optBoolean("enabled") == true) "tls" else "none")
                    if (tls?.optBoolean("enabled") == true) {
                        val tlsSettings = JSONObject()
                            .put("serverName", tls.optString("server_name").ifBlank { host })
                            .put("allowInsecure", tls.optBoolean("insecure"))
                        tls.optJSONObject("utls")?.optString("fingerprint")
                            ?.takeIf { it.isNotBlank() }
                            ?.let { tlsSettings.put("fingerprint", it) }
                        stream.put("tlsSettings", tlsSettings)
                    }
                    if (network == "ws" || network == "httpupgrade") {
                        val ws = JSONObject().put("path", transport?.optString("path")?.ifBlank { "/" } ?: "/")
                        val wsHost = transport?.optJSONObject("headers")?.optString("Host").orEmpty()
                        if (wsHost.isNotBlank()) {
                            ws.put("host", wsHost)
                            ws.put("headers", JSONObject().put("Host", wsHost))
                        }
                        stream.put(if (network == "ws") "wsSettings" else "httpupgradeSettings", ws)
                    }
                    val settings = when (protocol) {
                        PanelProtocol.TROJAN -> JSONObject().put(
                            "servers",
                            JSONArray().put(
                                JSONObject().put("address", host).put("port", port)
                                    .put("password", outbound.optString("password")),
                            ),
                        )
                        else -> JSONObject().put(
                            "vnext",
                            JSONArray().put(
                                JSONObject().put("address", host).put("port", port).put(
                                    "users",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("id", outbound.optString("uuid"))
                                            .put(
                                                "encryption",
                                                if (protocol == PanelProtocol.VMESS) {
                                                    outbound.optString("security", "auto")
                                                } else {
                                                    "none"
                                                },
                                            )
                                            .apply {
                                                outbound.optString("flow").takeIf { it.isNotBlank() }
                                                    ?.let { put("flow", it) }
                                                if (protocol == PanelProtocol.VMESS) {
                                                    put("alterId", outbound.optInt("alter_id"))
                                                }
                                            },
                                    ),
                                ),
                            ),
                        )
                    }
                    JSONObject()
                        .put("tag", "proxy")
                        .put("protocol", protocol.wireName)
                        .put("settings", settings)
                        .put("streamSettings", stream)
                }
                PanelProtocol.SHADOWSOCKS -> {
                    require(host.isNotBlank()) { "sing-box server missing" }
                    JSONObject()
                        .put("tag", "proxy")
                        .put("protocol", "shadowsocks")
                        .put(
                            "settings",
                            JSONObject().put(
                                "servers",
                                JSONArray().put(
                                    JSONObject().put("address", host).put("port", port)
                                        .put("method", outbound.optString("method"))
                                        .put("password", outbound.optString("password"))
                                        .put("network", "tcp,udp"),
                                ),
                            ),
                        )
                }
            }
        }.getOrNull()
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private fun splitHostPort(value: String): Pair<String, Int>? {
        val clean = value.trim()
        if (clean.isBlank()) return null
        if (clean.startsWith("[")) {
            val close = clean.indexOf(']')
            if (close < 0) return null
            val host = clean.substring(1, close)
            val port = clean.substring(close + 1).removePrefix(":").toIntOrNull() ?: return null
            return if (host.isNotBlank() && port in 1..65_535) host to port else null
        }
        val host = clean.substringBeforeLast(':', "")
        val port = clean.substringAfterLast(':', "").toIntOrNull() ?: return null
        return if (host.isNotBlank() && port in 1..65_535) host to port else null
    }

    private fun parseQuery(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        raw.split('&').filter { it.isNotBlank() }.forEach { part ->
            val key = decode(part.substringBefore('=')).trim()
            if (key.isNotBlank() && result[key].isNullOrBlank()) {
                result[key] = decode(part.substringAfter('=', ""))
            }
        }
        return result
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrElse { value }
}
