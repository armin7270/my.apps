package com.tipstopnetwork.app.engine.panel

import com.tipstopnetwork.app.profiles.ProfileNetworks
import com.tipstopnetwork.app.profiles.ProxyProfile
import com.tipstopnetwork.app.profiles.ProxyProtocol
import com.tipstopnetwork.app.profiles.TlsAlpnResolver
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the Xray outbound JSON for a parsed VLESS/Trojan/VMess profile at
 * its real endpoint. Mirrors the stream-settings shape MciXrayConfigBuilder
 * already proves on the bundled core (ws/httpupgrade/grpc/xhttp/tcp, TLS,
 * REALITY, ECH, per-link finalmask), without the Cloudflare-edge machinery
 * (clean-IP swaps, adaptive candidates) that panel configs do not want —
 * a panel config dials exactly the address it carries.
 */
internal object PanelOutboundBuilder {

    fun fromProfile(profile: ProxyProfile, host: String, port: Int): String {
        val identity = profile.runtimeIdentity(
            com.tipstopnetwork.app.settings.AdvancedSettingsData.DEFAULT,
        )
        val settings = when (identity.protocol) {
            ProxyProtocol.TROJAN -> JSONObject().put(
                "servers",
                JSONArray().put(
                    JSONObject()
                        .put("address", host)
                        .put("port", port)
                        .put("password", identity.credential),
                ),
            )
            ProxyProtocol.VLESS -> vnext(host, port, identity.packetEncoding) {
                put("id", identity.credential)
                put("encryption", identity.encryption.ifBlank { "none" })
                if (identity.flow.isNotBlank()) put("flow", identity.flow)
            }
            ProxyProtocol.VMESS -> vnext(host, port, identity.packetEncoding) {
                put("id", identity.credential)
                put("alterId", identity.alterId)
                put("security", identity.encryption.ifBlank { "auto" })
            }
        }
        return JSONObject()
            .put("tag", "proxy")
            .put("protocol", identity.protocol.wireName)
            .put("settings", settings)
            .put("streamSettings", streamSettings(profile, identity))
            .toString()
    }

    private fun vnext(
        host: String,
        port: Int,
        packetEncoding: String,
        user: JSONObject.() -> Unit,
    ): JSONObject {
        val settings = JSONObject().put(
            "vnext",
            JSONArray().put(
                JSONObject()
                    .put("address", host)
                    .put("port", port)
                    .put("users", JSONArray().put(JSONObject().apply(user))),
            ),
        )
        if (packetEncoding.isNotBlank()) settings.put("packetEncoding", packetEncoding)
        return settings
    }

    private fun streamSettings(
        profile: ProxyProfile,
        identity: com.tipstopnetwork.app.profiles.RuntimeProxyIdentity,
    ): JSONObject {
        val stream = JSONObject()
            .put("network", identity.network)
            .put("security", identity.security)
        when {
            identity.usesTls -> {
                val tls = JSONObject()
                    .put("allowInsecure", identity.allowInsecure)
                if (identity.sni.isNotBlank()) tls.put("serverName", identity.sni)
                val alpn = TlsAlpnResolver.resolveForXray(
                    network = identity.network,
                    rawAlpn = identity.alpn,
                    preserveEmptyAlpn = false,
                )
                if (alpn.isNotEmpty()) tls.put("alpn", JSONArray(alpn))
                if (identity.fingerprint.isNotBlank()) tls.put("fingerprint", identity.fingerprint)
                if (identity.cipherSuites.isNotBlank()) tls.put("cipherSuites", identity.cipherSuites)
                if (identity.ech.isNotBlank()) tls.put("echConfigList", identity.ech)
                stream.put("tlsSettings", tls)
            }
            identity.usesReality -> {
                val reality = JSONObject()
                    .put("serverName", identity.sni)
                    .put("fingerprint", identity.fingerprint.ifBlank { "chrome" })
                    .put("publicKey", identity.realityPublicKey)
                    .put("shortId", identity.realityShortId)
                if (identity.realitySpiderX.isNotBlank()) {
                    reality.put("spiderX", identity.realitySpiderX)
                }
                stream.put("realitySettings", reality)
            }
        }
        when (identity.network) {
            "ws" -> stream.put(
                "wsSettings",
                JSONObject()
                    .put("path", identity.path.ifBlank { "/" })
                    .apply {
                        if (identity.host.isNotBlank()) {
                            put("host", identity.host)
                            put("headers", JSONObject().put("Host", identity.host))
                        }
                    },
            )
            "httpupgrade" -> stream.put(
                "httpupgradeSettings",
                JSONObject()
                    .put("path", identity.path.ifBlank { "/" })
                    .apply { if (identity.host.isNotBlank()) put("host", identity.host) },
            )
            "grpc" -> stream.put(
                "grpcSettings",
                JSONObject()
                    .put("serviceName", identity.serviceName)
                    .apply {
                        if (identity.authority.isNotBlank()) put("authority", identity.authority)
                    },
            )
            "xhttp" -> stream.put(
                "xhttpSettings",
                JSONObject()
                    .put("path", identity.path.ifBlank { "/" })
                    .apply {
                        if (identity.host.isNotBlank()) put("host", identity.host)
                        put("mode", identity.xhttpMode.ifBlank { "auto" })
                        if (identity.xhttpExtra.isNotBlank()) {
                            runCatching { put("extra", JSONObject(identity.xhttpExtra)) }
                        }
                    },
            )
            "tcp" -> if (identity.headerType == "http") {
                stream.put("tcpSettings", httpObfsHeader(identity.host.ifBlank { identity.sni }, identity.path))
            }
            else -> Unit
        }
        // A link that ships its own finalmask (fm) knows its path best; the
        // BPB ranged-fragment toggle is only applied when there is none
        // (see PanelXrayConfig).
        if (identity.finalmask.isNotBlank()) {
            runCatching { stream.put("finalmask", JSONObject(identity.finalmask)) }
        }
        stream.put(
            "sockopt",
            JSONObject()
                .put("domainStrategy", "UseIP")
                .put("tcpNoDelay", true),
        )
        return stream
    }

    private fun httpObfsHeader(host: String, path: String): JSONObject =
        JSONObject().put(
            "header",
            JSONObject()
                .put("type", "http")
                .put(
                    "request",
                    JSONObject()
                        .put("version", "1.1")
                        .put("method", "GET")
                        .put("path", JSONArray().put(path.ifBlank { "/" }))
                        .put(
                            "headers",
                            JSONObject()
                                .put("Host", JSONArray().put(host))
                                .put(
                                    "User-Agent",
                                    JSONArray().put(
                                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                                            "AppleWebKit/537.36 (KHTML, like Gecko) " +
                                            "Chrome/120.0.0.0 Safari/537.36",
                                    ),
                                )
                                .put("Accept-Encoding", JSONArray().put("gzip, deflate"))
                                .put("Connection", JSONArray().put("keep-alive"))
                                .put("Pragma", "no-cache"),
                        ),
                ),
        )

    /** True when [network] is one the profile parser already vetted. */
    fun isSupportedNetwork(network: String): Boolean = network in ProfileNetworks.SUPPORTED
}
