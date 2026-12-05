package com.tipstopnetwork.desktop.xray

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Builds Xray-core JSON configs for the desktop app, mirroring the Android
 * app's MciXrayConfigBuilder (mci/MciXrayConfigBuilder.kt):
 *
 *  - SOCKS inbound on the configured port (default 10808), userLevel 8,
 *    sniffing http/tls/fakedns; policy level 8 like Android.
 *  - The proxy outbound DIALS A CLOUDFLARE EDGE (default 104.26.13.100:443,
 *    or the best Clean-IP scan winner) while SNI/Host/credentials come from
 *    the profile — the Android app's domain-fronting addressing model.
 *    REALITY and Shadowsocks profiles are exempt (they dial their server).
 *  - streamSettings carry Android's sockopt block and, for TLS, the generic
 *    finalmask TLS-hello fragment (packets tlshello, length 5, delay 0,
 *    maxSplit 2 — MciConfig defaults). Requires a current Xray-core
 *    (CI pins v26.11.9; finalmask does not exist in old cores).
 *  - DNS: DoH cloudflare-dns.com with hosts bootstrap, localhost resolver
 *    for Iranian domains (skipFallback), tag dns-query routed to proxy.
 *  - Routing (IPIfNonMatch): private → direct, :53 → dns-out,
 *    dns-query → proxy, Iran domains (geosite:category-ir,
 *    geosite:category-bank-ir, domain:ir, regexp \.ir$, bmi.ir) → direct,
 *    geoip:ir → direct, tcp ::/0 → block, catch-all → proxy.
 *    Geo data comes from Chocolate4U/Iran-v2ray-rules (bundled by CI),
 *    the same source the Android app ships.
 */
object XrayConfigBuilder {

    data class Options(
        val socksPort: Int,
        /** Cloudflare edge to dial for frontable profiles; null disables fronting. */
        val edgeAddress: String? = "104.26.13.100",
        val edgePort: Int = 443,
        val finalmask: Boolean = true,
        val iranDirect: Boolean = true,
    )

    val IRAN_DOMAINS = listOf(
        "geosite:category-ir", "geosite:category-bank-ir", "domain:ir",
        "regexp:\\.ir$", "domain:bmi.ir", "full:www.bmi.ir",
    )

    fun buildForProfile(p: ParsedProfile, opts: Options): JsonObject {
        val outbound = profileOutbound(p, "proxy", opts)
        return assemble(listOf(outbound), opts.socksPort, opts.iranDirect)
    }

    fun buildForWireGuard(wg: WgConfig, opts: Options): JsonObject {
        // Android WgXrayConfig shape: tunnel DNS, routeOnly sniffing incl.
        // quic, dns-out with the :53 rule, private ranges direct.
        val outbound = wg.toXrayOutbound("proxy")
        return buildJsonObject {
            putJsonObject("log") { put("loglevel", "warning") }
            putJsonObject("dns") {
                putJsonArray("servers") {
                    val dns = wg.dns.filter { it.matches(Regex("[0-9.]+")) }
                    (if (dns.isNotEmpty()) dns else listOf("1.1.1.1", "9.9.9.9")).forEach { add(JsonPrimitive(it)) }
                }
                put("queryStrategy", "UseIPv4")
                put("tag", "dns-query")
            }
            putJsonArray("inbounds") { add(socksInbound(opts.socksPort, routeOnly = true)) }
            putJsonArray("outbounds") {
                add(outbound)
                add(dnsOutbound())
                add(blockOutbound())
                add(directOutbound())
            }
            putJsonObject("routing") {
                put("domainStrategy", "IPIfNonMatch")
                putJsonArray("rules") {
                    add(port53Rule())
                    add(buildJsonObject {
                        put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("dns-query")) }
                        put("outboundTag", "proxy")
                    })
                    add(buildJsonObject {
                        put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("socks-in")) }
                        putJsonArray("ip") { add(JsonPrimitive("geoip:private")) }
                        put("outboundTag", "direct")
                    })
                    add(buildJsonObject {
                        put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("socks-in")) }
                        put("network", "tcp,udp"); put("outboundTag", "proxy")
                    })
                }
            }
        }
    }

    fun assemble(outbounds: List<JsonObject>, socksPort: Int, iranDirect: Boolean): JsonObject = buildJsonObject {
        putJsonObject("log") {
            put("loglevel", "warning"); put("dnsLog", false); put("maskAddress", "quarter")
        }
        putJsonObject("policy") {
            putJsonObject("levels") {
                putJsonObject("8") {
                    put("handshake", 8); put("connIdle", 300)
                    put("uplinkOnly", 2); put("downlinkOnly", 5); put("bufferSize", 256)
                }
            }
        }
        putJsonObject("dns") {
            putJsonObject("hosts") {
                putJsonArray("cloudflare-dns.com") { add(JsonPrimitive("1.1.1.1")); add(JsonPrimitive("1.0.0.1")) }
            }
            putJsonArray("servers") {
                if (iranDirect) {
                    add(buildJsonObject {
                        put("address", "localhost")
                        putJsonArray("domains") { IRAN_DOMAINS.forEach { add(JsonPrimitive(it)) } }
                        put("skipFallback", true)
                    })
                }
                add(buildJsonObject {
                    put("address", "https://cloudflare-dns.com/dns-query")
                    put("queryStrategy", "UseIPv4"); put("timeoutMs", 3000); put("skipFallback", false)
                })
            }
            put("queryStrategy", "UseIPv4")
            put("disableCache", false); put("serveStale", true); put("serveExpiredTTL", 3600)
            put("enableParallelQuery", false)
            put("tag", "dns-query")
        }
        putJsonArray("inbounds") { add(socksInbound(socksPort, routeOnly = false)) }
        putJsonArray("outbounds") {
            outbounds.forEach { add(it) }
            add(dnsOutbound())
            add(blockOutbound())
            add(directOutbound())
        }
        putJsonObject("routing") {
            put("domainStrategy", "IPIfNonMatch")
            putJsonArray("rules") {
                add(buildJsonObject {
                    put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("socks-in")) }
                    putJsonArray("ip") { add(JsonPrimitive("geoip:private")) }
                    put("outboundTag", "direct")
                })
                add(port53Rule())
                add(buildJsonObject {
                    put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("dns-query")) }
                    put("outboundTag", "proxy")
                })
                if (iranDirect) {
                    add(buildJsonObject {
                        put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("socks-in")) }
                        putJsonArray("domain") { IRAN_DOMAINS.forEach { add(JsonPrimitive(it)) } }
                        put("outboundTag", "direct")
                    })
                    add(buildJsonObject {
                        put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("socks-in")) }
                        putJsonArray("ip") { add(JsonPrimitive("geoip:ir")) }
                        put("outboundTag", "direct")
                    })
                }
                add(buildJsonObject {
                    put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("socks-in")) }
                    put("network", "tcp")
                    putJsonArray("ip") { add(JsonPrimitive("::/0")) }
                    put("outboundTag", "block")
                })
                add(buildJsonObject {
                    put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("socks-in")) }
                    put("network", "tcp,udp"); put("outboundTag", "proxy")
                })
            }
        }
    }

    fun socksInbound(port: Int, routeOnly: Boolean): JsonObject = buildJsonObject {
        put("tag", "socks-in"); put("listen", "127.0.0.1"); put("port", port); put("protocol", "socks")
        putJsonObject("settings") {
            put("auth", "noauth"); put("udp", true); put("ip", "127.0.0.1"); put("userLevel", 8)
        }
        putJsonObject("sniffing") {
            put("enabled", true)
            putJsonArray("destOverride") {
                add(JsonPrimitive("http")); add(JsonPrimitive("tls")); add(JsonPrimitive("fakedns"))
            }
            put("metadataOnly", false)
            if (routeOnly) put("routeOnly", true)
        }
    }

    fun dnsOutbound(): JsonObject = buildJsonObject {
        put("tag", "dns-out"); put("protocol", "dns")
        putJsonObject("settings") {
            put("rewriteNetwork", "tcp")
            putJsonArray("rules") { add(buildJsonObject { put("action", "hijack") }) }
        }
    }

    fun blockOutbound(): JsonObject = buildJsonObject {
        put("tag", "block"); put("protocol", "blackhole"); putJsonObject("settings") {}
    }

    fun directOutbound(): JsonObject = buildJsonObject {
        put("tag", "direct"); put("protocol", "freedom")
        putJsonObject("settings") { put("domainStrategy", "AsIs") }
        putJsonObject("streamSettings") {
            putJsonObject("sockopt") { put("tcpNoDelay", true) }
        }
    }

    private fun port53Rule(): JsonObject = buildJsonObject {
        put("type", "field"); putJsonArray("inboundTag") { add(JsonPrimitive("socks-in")) }
        put("network", "tcp,udp"); put("port", "53"); put("outboundTag", "dns-out")
    }

    fun profileOutbound(p: ParsedProfile, tag: String, opts: Options): JsonObject {
        // Cloudflare-edge fronting (Android addressing model): TLS profiles
        // dial the edge; SNI/Host stay the profile's. REALITY/ss exempt.
        val frontable = opts.edgeAddress != null && p.security != "reality" && p.protocol != "shadowsocks"
        val server = if (frontable) opts.edgeAddress!! else p.server
        val port = if (frontable) opts.edgePort else p.port
        return buildJsonObject {
            put("tag", tag)
            put("protocol", p.protocol)
            when (p.protocol) {
                "vless" -> putJsonObject("settings") {
                    putJsonArray("vnext") {
                        add(buildJsonObject {
                            put("address", server); put("port", port)
                            putJsonArray("users") {
                                add(buildJsonObject {
                                    put("id", p.id); put("encryption", "none")
                                    if (p.flow.isNotEmpty()) put("flow", p.flow)
                                })
                            }
                        })
                    }
                }
                "vmess" -> putJsonObject("settings") {
                    putJsonArray("vnext") {
                        add(buildJsonObject {
                            put("address", server); put("port", port)
                            putJsonArray("users") {
                                add(buildJsonObject {
                                    put("id", p.id); put("alterId", p.alterId)
                                    put("security", p.method.ifEmpty { "auto" })
                                })
                            }
                        })
                    }
                }
                "trojan" -> putJsonObject("settings") {
                    putJsonArray("servers") {
                        add(buildJsonObject {
                            put("address", server); put("port", port); put("password", p.password)
                        })
                    }
                }
                "shadowsocks" -> putJsonObject("settings") {
                    putJsonArray("servers") {
                        add(buildJsonObject {
                            put("address", p.server); put("port", p.port)
                            put("method", p.method); put("password", p.password)
                        })
                    }
                }
            }
            streamSettings(p, opts)?.let { put("streamSettings", it) }
            putJsonObject("mux") { put("enabled", false); put("concurrency", 8) }
        }
    }

    private fun streamSettings(p: ParsedProfile, opts: Options): JsonObject? {
        if (p.protocol == "shadowsocks") return null
        val network = when (p.network) {
            "h2", "http" -> "http"
            "xhttp", "splithttp" -> "splithttp"
            else -> p.network.ifEmpty { "tcp" }
        }
        return buildJsonObject {
            put("network", network)
            val security = p.security.ifEmpty { if (p.protocol == "trojan") "tls" else "none" }
            put("security", security)
            when (security) {
                "tls" -> putJsonObject("tlsSettings") {
                    put("serverName", p.sni.ifEmpty { p.host.ifEmpty { p.server } })
                    put("allowInsecure", false)
                    val alpn = when {
                        p.alpn.isNotEmpty() -> p.alpn.split(",").map { it.trim() }
                        network == "ws" || network == "http" || network == "httpupgrade" -> listOf("http/1.1")
                        network == "grpc" || network == "splithttp" -> listOf("h2")
                        else -> listOf("http/1.1")
                    }
                    putJsonArray("alpn") { alpn.forEach { add(JsonPrimitive(it)) } }
                    put("fingerprint", p.fingerprint.ifEmpty { "chrome" })
                }
                "reality" -> putJsonObject("realitySettings") {
                    put("serverName", p.sni)
                    put("fingerprint", p.fingerprint.ifEmpty { "chrome" })
                    put("publicKey", p.publicKey)
                    put("shortId", p.shortId)
                    put("spiderX", "")
                }
            }
            when (network) {
                "ws" -> putJsonObject("wsSettings") {
                    put("path", p.path.ifEmpty { "/" })
                    if (p.host.isNotEmpty()) {
                        put("host", p.host)
                        putJsonObject("headers") { put("Host", p.host) }
                    }
                }
                "grpc" -> putJsonObject("grpcSettings") {
                    put("serviceName", p.path); put("multiMode", false)
                }
                "http" -> putJsonObject("httpSettings") {
                    if (p.host.isNotEmpty()) putJsonArray("host") { add(JsonPrimitive(p.host)) }
                    put("path", p.path.ifEmpty { "/" })
                }
                "splithttp" -> putJsonObject("splithttpSettings") {
                    if (p.host.isNotEmpty()) put("host", p.host)
                    put("path", p.path.ifEmpty { "/" })
                }
                "httpupgrade" -> putJsonObject("httpupgradeSettings") {
                    put("path", p.path.ifEmpty { "/" })
                    if (p.host.isNotEmpty()) put("host", p.host)
                }
            }
            if (opts.finalmask && security == "tls") {
                putJsonObject("finalmask") {
                    putJsonArray("tcp") {
                        add(buildJsonObject {
                            put("type", "fragment")
                            putJsonObject("settings") {
                                put("packets", "tlshello"); put("length", "5")
                                put("delay", "0"); put("maxSplit", "2")
                            }
                        })
                    }
                }
            }
            putJsonObject("sockopt") {
                put("domainStrategy", "UseIPv4")
                put("tcpKeepAliveInterval", 15); put("tcpKeepAliveIdle", 11); put("tcpNoDelay", true)
            }
        }
    }
}
