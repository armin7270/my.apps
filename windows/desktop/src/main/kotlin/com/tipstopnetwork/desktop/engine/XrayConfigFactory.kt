package com.tipstopnetwork.desktop.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

/**
 * Builds a minimal xray-core config from what the user pastes:
 *  - a full JSON config (used as-is, after a parse check),
 *  - a vless:// / vmess:// / trojan:// share link (basics: address, port,
 *    id/password, transport tcp/ws/grpc, security tls/reality/none).
 *
 * The generated config always exposes a SOCKS inbound on
 * 127.0.0.1:[SOCKS_PORT] — that is what the Windows system proxy points at.
 */
object XrayConfigFactory {

    const val SOCKS_PORT = 10808
    const val SOCKS_ADDRESS = "127.0.0.1:$SOCKS_PORT"

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    /** Returns the config JSON text, or null when the input cannot be parsed. */
    fun build(input: String): String? {
        val text = input.trim()
        if (text.isEmpty()) return null
        return when {
            text.startsWith("{") -> runCatching {
                // Validate, then keep the user's config untouched.
                json.parseToJsonElement(text).jsonObject
                text
            }.getOrNull()

            text.startsWith("vless://") -> wrap(withVless(text))
            text.startsWith("trojan://") -> wrap(withTrojan(text))
            text.startsWith("vmess://") -> wrap(withVmess(text))
            else -> null
        }
    }

    private fun wrap(outbound: JsonObject?): String? {
        if (outbound == null) return null
        val config = buildJsonObject {
            putJsonObject("log") { put("loglevel", "warning") }
            putJsonArray("inbounds") {
                add(
                    buildJsonObject {
                        put("tag", "socks-in")
                        put("listen", "127.0.0.1")
                        put("port", SOCKS_PORT)
                        put("protocol", "socks")
                        putJsonObject("settings") { put("udp", true) }
                    },
                )
            }
            putJsonArray("outbounds") {
                add(outbound)
                add(buildJsonObject { put("tag", "direct"); put("protocol", "freedom") })
                add(buildJsonObject { put("tag", "block"); put("protocol", "blackhole") })
            }
        }
        return json.encodeToString(JsonObject.serializer(), config)
    }

    // ---- vless://uuid@host:port?params#name --------------------------------

    private fun withVless(link: String): JsonObject? = runCatching {
        val uri = URI(link)
        val uuid = uri.userInfo?.let { urlDecode(it) } ?: return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val params = queryParams(uri.rawQuery)
        buildJsonObject {
            put("tag", "proxy")
            put("protocol", "vless")
            putJsonObject("settings") {
                putJsonArray("vnext") {
                    add(
                        buildJsonObject {
                            put("address", host)
                            put("port", port)
                            putJsonArray("users") {
                                add(
                                    buildJsonObject {
                                        put("id", uuid)
                                        put("encryption", params["encryption"] ?: "none")
                                        params["flow"]?.let { put("flow", it) }
                                    },
                                )
                            }
                        },
                    )
                }
            }
            put("streamSettings", streamSettings(params, host))
        }
    }.getOrNull()

    // ---- trojan://password@host:port?params#name ---------------------------

    private fun withTrojan(link: String): JsonObject? = runCatching {
        val uri = URI(link)
        val password = uri.userInfo?.let { urlDecode(it) } ?: return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val params = queryParams(uri.rawQuery).toMutableMap()
        if (!params.containsKey("security")) params["security"] = "tls"
        buildJsonObject {
            put("tag", "proxy")
            put("protocol", "trojan")
            putJsonObject("settings") {
                putJsonArray("servers") {
                    add(
                        buildJsonObject {
                            put("address", host)
                            put("port", port)
                            put("password", password)
                        },
                    )
                }
            }
            put("streamSettings", streamSettings(params, host))
        }
    }.getOrNull()

    // ---- vmess://base64(json) ----------------------------------------------

    private fun withVmess(link: String): JsonObject? = runCatching {
        var b64 = link.removePrefix("vmess://").trim()
        while (b64.length % 4 != 0) b64 += "="
        val decoded = String(Base64.getDecoder().decode(b64), Charsets.UTF_8)
        val root = json.parseToJsonElement(decoded).jsonObject
        fun field(name: String): String? = root[name]?.jsonPrimitive?.contentOrNull
        val host = field("add") ?: return null
        val port = field("port")?.toIntOrNull() ?: 443
        val uuid = field("id") ?: return null
        val params = mutableMapOf<String, String>()
        params["type"] = field("net") ?: "tcp"
        params["security"] = if (field("tls") == "tls") "tls" else "none"
        field("sni")?.let { params["sni"] = it }
        field("host")?.let { params["host"] = it }
        field("path")?.let { params["path"] = it }
        buildJsonObject {
            put("tag", "proxy")
            put("protocol", "vmess")
            putJsonObject("settings") {
                putJsonArray("vnext") {
                    add(
                        buildJsonObject {
                            put("address", host)
                            put("port", port)
                            putJsonArray("users") {
                                add(
                                    buildJsonObject {
                                        put("id", uuid)
                                        put("alterId", field("aid")?.toIntOrNull() ?: 0)
                                        put("security", field("scy") ?: "auto")
                                    },
                                )
                            }
                        },
                    )
                }
            }
            put("streamSettings", streamSettings(params, host))
        }
    }.getOrNull()

    // ---- shared stream settings (tcp / ws / grpc × none / tls / reality) ---

    private fun streamSettings(params: Map<String, String>, address: String): JsonObject =
        buildJsonObject {
            val network = params["type"] ?: "tcp"
            put("network", network)
            val security = params["security"] ?: "none"
            put("security", security)
            when (security) {
                "tls" -> putJsonObject("tlsSettings") {
                    put("serverName", params["sni"] ?: params["host"] ?: address)
                    params["fp"]?.let { put("fingerprint", it) }
                    params["alpn"]?.let { alpn ->
                        putJsonArray("alpn") {
                            alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                                .forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                        }
                    }
                }

                "reality" -> putJsonObject("realitySettings") {
                    put("serverName", params["sni"] ?: address)
                    put("publicKey", params["pbk"] ?: "")
                    put("shortId", params["sid"] ?: "")
                    put("fingerprint", params["fp"] ?: "chrome")
                }
            }
            when (network) {
                "ws" -> putJsonObject("wsSettings") {
                    put("path", params["path"] ?: "/")
                    val hostHeader = params["host"]
                    if (!hostHeader.isNullOrBlank()) {
                        putJsonObject("headers") { put("Host", hostHeader) }
                    }
                }

                "grpc" -> putJsonObject("grpcSettings") {
                    put("serviceName", params["serviceName"] ?: params["path"] ?: "")
                }
            }
        }

    private fun queryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else urlDecode(pair.substring(0, idx)) to urlDecode(pair.substring(idx + 1))
        }.toMap()
    }

    private fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, Charsets.UTF_8.name()) }.getOrDefault(value)
}
