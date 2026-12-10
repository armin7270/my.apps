package com.tipstopnetwork.app.engine.sni

import com.tipstopnetwork.app.mci.IranDirectRules
import com.tipstopnetwork.app.settings.DirectDomainWhitelist
import com.tipstopnetwork.app.vpn.VpnPauseStore

/**
 * Engine 6 (TIP SNI) Xray config: serverless freedom outbounds only, with the
 * TLS-hello fragment (Xray finalmask) applied on the [TAG_PROXY] outbound.
 * Mirrors DirectXrayConfig's structure (log/policy/stats, DNS, inbounds,
 * sniffing, sockopt and routing shape) for the bundled Xray core.
 */
internal object SniXrayConfig {
    const val TAG_PROXY = "proxy"
    const val TAG_PLAIN = "sni-plain"
    const val TAG_UDP = "sni-udp"

    val trafficTags = listOf(TAG_PROXY, TAG_PLAIN, TAG_UDP)

    private const val DEFAULT_DOMESTIC_DNS = "localhost"

    fun build(
        settings: SniEngineSettings,
        socksAddress: String,
        socksPort: Int,
        tunMtu: Int,
        nativeTun: Boolean,
        iranDirect: Boolean,
    ): String {
        val s = settings.validated()
        val paused = VpnPauseStore.isPaused()
        val sockopt = """"sockopt":{"domainStrategy":"ForceIPv4","happyEyeballs":{"tryDelayMs":300,"prioritizeIPv6":false,"interleave":4,"maxConcurrentTry":20}}"""
        val useFrag = s.fragmentEnabled && !paused
        val intensity = s.intensity
        val stages = if (useFrag) buildList {
            add(fragment("tlshello", intensity.lengths, intensity.delays, intensity.maxSplit))
            if (intensity.secondStageEnabled) {
                add(fragment("1-1", intensity.secondLengths, intensity.secondDelays, intensity.secondMaxSplit))
            }
        }.joinToString(",") else ""
        val proxyStream = if (useFrag) {
            """"streamSettings":{"finalmask":{"tcp":[$stages]},$sockopt}"""
        } else {
            """"streamSettings":{$sockopt}"""
        }
        val outbounds = buildList {
            add("""{"tag":"block","protocol":"blackhole","settings":{}}""")
            add("""{"tag":"dns-out","protocol":"dns","settings":{"rewriteNetwork":"tcp","rules":[{"qType":"1,28","action":"hijack"},{"action":"return","rCode":0}]}}""")
            add("""{"tag":"$TAG_PROXY","protocol":"freedom","settings":{},$proxyStream}""")
            add("""{"tag":"$TAG_PLAIN","protocol":"freedom","settings":{},"streamSettings":{$sockopt}}""")
            add("""{"tag":"$TAG_UDP","protocol":"freedom","settings":{},"streamSettings":{"sockopt":{"domainStrategy":"ForceIPv4"}}}""")
        }.joinToString(",\n")
        val inboundTags = if (nativeTun) "[\"socks-in\",\"tun-in\"]" else "[\"socks-in\"]"
        val iranDomains = IranDirectRules.domainsJson()
        val privateIps = IranDirectRules.ipsJson()
        val irIps = IranDirectRules.irIpsJson()
        val tlsTag = if (useFrag) TAG_PROXY else TAG_PLAIN
        val rules = buildList {
            add("""{"type":"field","inboundTag":$inboundTags,"port":"53","outboundTag":"dns-out"}""")
            add("""{"type":"field","inboundTag":["dns-unfiltered"],"outboundTag":"$tlsTag"}""")
            add("""{"type":"field","inboundTag":["dns-cloudflare"],"outboundTag":"$tlsTag"}""")
            add("""{"type":"field","inboundTag":["dns-mozilla"],"outboundTag":"$tlsTag"}""")
            add("""{"type":"field","inboundTag":["dns-google"],"outboundTag":"$tlsTag"}""")
            add("""{"type":"field","inboundTag":["dns-domestic","dns-fallback"],"outboundTag":"$TAG_PLAIN"}""")
            if (paused) {
                add("""{"type":"field","network":"tcp,udp","outboundTag":"$TAG_PLAIN"}""")
            }
            val wlJson = DirectDomainWhitelist.xrayDomainsJson(DirectDomainWhitelist.snapshotOrEmpty())
            if (wlJson.isNotEmpty()) {
                add("""{"type":"field","network":"tcp,udp","domain":[$wlJson],"outboundTag":"$TAG_PLAIN"}""")
            }
            if (iranDirect) {
                add("""{"type":"field","network":"tcp","domain":[$iranDomains],"outboundTag":"$TAG_PLAIN"}""")
                add("""{"type":"field","network":"udp","domain":[$iranDomains],"outboundTag":"$TAG_UDP"}""")
                add("""{"type":"field","network":"tcp","ip":[$irIps],"outboundTag":"$TAG_PLAIN"}""")
                add("""{"type":"field","network":"udp","ip":[$irIps],"outboundTag":"$TAG_UDP"}""")
            }
            add("""{"type":"field","ip":["10.10.34.0/24"],"outboundTag":"block"}""")
            add("""{"type":"field","network":"tcp","ip":[$privateIps],"outboundTag":"$TAG_PLAIN"}""")
            add("""{"type":"field","network":"udp","ip":[$privateIps],"outboundTag":"$TAG_UDP"}""")
            add("""{"type":"field","ip":["::/0"],"outboundTag":"block"}""")
            add("""{"type":"field","network":"udp","protocol":["quic"],"outboundTag":"block"}""")
            add("""{"type":"field","network":"udp","port":"443","outboundTag":"block"}""")
            add("""{"type":"field","network":"tcp","protocol":["tls"],"outboundTag":"$tlsTag"}""")
            add("""{"type":"field","network":"tcp","port":"443","outboundTag":"$tlsTag"}""")
            add("""{"type":"field","network":"udp","outboundTag":"$TAG_UDP"}""")
            add("""{"type":"field","network":"tcp","outboundTag":"$TAG_PLAIN"}""")
        }.joinToString(",\n")
        val sniffing = """"sniffing":{"enabled":true,"destOverride":["tls","http","quic"],"routeOnly":true}"""
        val inbounds = buildList {
            add("""{"tag":"socks-in","listen":"${q(socksAddress)}","port":$socksPort,"protocol":"socks","settings":{"auth":"noauth","udp":true,"ip":"${q(socksAddress)}","userLevel":8},$sniffing}""")
            if (nativeTun) add("""{"tag":"tun-in","protocol":"tun","settings":{"name":"xray0","MTU":$tunMtu,"userLevel":8},$sniffing}""")
        }.joinToString(",\n")
        val domestic = if (iranDirect) listOf(
            """{"tag":"dns-domestic","address":"${q(DEFAULT_DOMESTIC_DNS)}","domains":[$iranDomains],"timeoutMs":3000,"skipFallback":true,"finalQuery":true}""",
        ) else emptyList()
        val dnsServers = (domestic + listOf(
            """{"tag":"dns-cloudflare","address":"https://cloudflare-dns.com/dns-query","timeoutMs":1800}""",
            """{"tag":"dns-google","address":"https://dns.google/dns-query","timeoutMs":1800}""",
            """{"tag":"dns-mozilla","address":"https://mozilla.cloudflare-dns.com/dns-query","timeoutMs":1800}""",
            """{"tag":"dns-unfiltered","address":"https+local://1.1.1.1/dns-query","timeoutMs":1800}""",
            """{"tag":"dns-fallback","address":"${q(DEFAULT_DOMESTIC_DNS)}","timeoutMs":1200,"unexpectedIPs":["10.10.34.0/24"]}""",
        )).joinToString(",")
        val dnsHosts = mapOf(
            "cloudflare-dns.com" to listOf("104.16.248.249", "104.16.249.249"),
            "mozilla.cloudflare-dns.com" to listOf("172.64.41.4", "162.159.61.4"),
            "dns.google" to listOf("8.8.8.8", "8.8.4.4"),
        ).entries.joinToString(",") { (host, addresses) ->
            val values = addresses.joinToString(",") { "\"${q(it)}\"" }
            "\"${q(host)}\":[$values]"
        }
        val dns = """"dns":{"hosts":{$dnsHosts},"servers":[$dnsServers],"queryStrategy":"UseIPv4","serveStale":true,"tag":"dns-query"},"""
        val stats = if (nativeTun) {
            """"stats":{},"policy":{"levels":{"8":{"handshake":8,"connIdle":300,"uplinkOnly":2,"downlinkOnly":5}},"system":{"statsInboundUplink":true,"statsInboundDownlink":true,"statsOutboundUplink":true,"statsOutboundDownlink":true}},"""
        } else """"policy":{"levels":{"8":{"handshake":8,"connIdle":300,"uplinkOnly":2,"downlinkOnly":5}}},"""
        return """{"log":{"loglevel":"warning","dnsLog":false},$stats$dns"inbounds":[$inbounds],"outbounds":[$outbounds],"routing":{"domainStrategy":"IPOnDemand","rules":[$rules]}}"""
    }

    private fun fragment(packets: String, lengths: String, delays: String, maxSplit: Int): String {
        fun arr(v: String) = v.split(',').joinToString(",") { "\"${q(it.trim())}\"" }
        return """{"type":"fragment","settings":{"packets":"$packets","lengths":[${arr(lengths)}],"delays":[${arr(delays)}],"maxSplit":"$maxSplit"}}"""
    }

    private fun q(v: String) = v.replace("\\", "\\\\").replace("\"", "\\\"")
}
