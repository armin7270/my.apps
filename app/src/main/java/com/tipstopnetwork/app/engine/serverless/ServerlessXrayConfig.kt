package com.tipstopnetwork.app.engine.serverless

import com.tipstopnetwork.app.engine.bpb.BlockLists
import com.tipstopnetwork.app.engine.bpb.ChainProxy
import com.tipstopnetwork.app.engine.bpb.BpbSettings
import com.tipstopnetwork.app.engine.bpb.BpbXrayConfig
import com.tipstopnetwork.app.mci.IranDirectRules
import com.tipstopnetwork.app.vpn.TunLanBypass
import com.tipstopnetwork.app.settings.AdvancedSettingsData
import com.tipstopnetwork.app.settings.DirectDomainWhitelist
import com.tipstopnetwork.app.vpn.AdaptiveDnsResolvers

/**
 * Xray config for TIP Serverless (BPB-VPN Serverless Packet equivalent;
 * bia-pain-bache/BPB-VPN, GPL-3.0 — behavior/config shape only, original code).
 *
 * Shape, mirroring the proven DirectXrayConfig/MciXrayConfigBuilder precedents
 * on the same bundled core:
 *  - one loopback SOCKS inbound (UDP on) that the TUN relay / proxy mode use;
 *  - a `proxy` freedom outbound carrying the combined finalmask (TCP fragment
 *    + UDP noise) and happy-eyeballs sockopt — this is the whole engine;
 *  - a plain `direct` freedom outbound for pause, the manual whitelist,
 *    Iran-direct and private LAN (all bypass fragment/noise);
 *  - DNS hijack into the Xray DNS module: Iranian/whitelisted names via the
 *    phone resolver (`localhost`, the Xray process sits outside the VPN),
 *    everything else via the user's DoH resolvers dialed through `proxy`
 *    (fragmented, from the user's own IP — Serverless never changes the IP);
 *  - optional BPB sanction bypass (anti-sanction DNS + direct) when enabled
 *    in the BPB settings, exactly as on the Xray engine.
 */
internal object ServerlessXrayConfig {
    const val TAG_PROXY = "proxy"
    const val TAG_DIRECT = "direct"

    fun build(
        serverless: ServerlessSettings,
        advanced: AdvancedSettingsData,
        iranDirect: Boolean,
        paused: Boolean,
        sanctionSettings: BpbSettings = BpbSettings.DEFAULT,
        whitelistHosts: List<String> = DirectDomainWhitelist.snapshotOrEmpty(),
    ): String {
        val s = advanced.validated()
        val effective = serverless.toBpbSettings()
        val ipStrategy = if (s.ipv4Only) "ForceIPv4" else "ForceIP"
        // DNS mode (BPB Serverless DNS): plain freedom proxy, no fragment /
        // noise — resolution through encrypted DNS is the whole trick. Pause
        // keeps the Packet shape (all-direct rules make the mask moot) so a
        // paused config is unchanged whichever mode is selected.
        val dnsMode = serverless.mode == ServerlessMode.DNS && !paused
        val dnsPlan = if (dnsMode) ServerlessDns.plan(serverless, s.ipv4Only) else null
        val finalMask = if (dnsMode) "" else BpbXrayConfig.combinedFinalMaskField(effective)
        val proxyStream = buildList {
            if (finalMask.isNotEmpty()) add(finalMask)
            add(
                """"sockopt":{"domainStrategy":"$ipStrategy","happyEyeballs":{"tryDelayMs":300,"prioritizeIPv6":${!s.ipv4Only},"interleave":4,"maxConcurrentTry":20}}""",
            )
        }.joinToString(",")
        // Chain Proxy exit: dialed through the fragmented freedom outbound, so
        // the chain handshake is fragmented and the exit IP becomes the chain
        // server's (plain Serverless keeps the user's own IP). Pause: direct.
        val chainOutbound = if (paused) null else ChainProxy.snapshot().outboundJson(TAG_PROXY)
        val outbounds = (listOfNotNull(
            """{"tag":"$TAG_PROXY","protocol":"freedom","settings":{},"streamSettings":{$proxyStream}}""",
            chainOutbound,
        ) + (dnsPlan?.wrapperOutbounds ?: emptyList()) + listOf(
            """{"tag":"$TAG_DIRECT","protocol":"freedom","settings":{},"streamSettings":{"sockopt":{"domainStrategy":"$ipStrategy"}}}""",
            """{"tag":"dns-out","protocol":"dns","settings":{"rewriteNetwork":"tcp","rules":[{"qType":"1,28","action":"hijack"},{"action":"return","rCode":0}]}}""",
            """{"tag":"block","protocol":"blackhole","settings":{}}""",
        )).joinToString(",\n")

        val wlJson = DirectDomainWhitelist.xrayDomainsJson(whitelistHosts)
        val rules = buildList {
            add("""{"type":"field","inboundTag":["socks-in"],"ip":[${TunLanBypass.privateIpsJson()}],"outboundTag":"$TAG_DIRECT"}""")
            add("""{"type":"field","inboundTag":["socks-in"],"network":"tcp,udp","port":"53","outboundTag":"dns-out"}""")
            BpbXrayConfig.sanctionDnsRoutingRuleJson(sanctionSettings)
                .takeIf { it.isNotEmpty() }?.let(::add)
            // Block-list DNS queries go to blackhole; empty when block is off.
            BpbXrayConfig.blockDnsRoutingRuleJson(BlockLists.snapshot())
                .takeIf { it.isNotEmpty() }?.let(::add)
            if (paused) {
                // Pause: everything (user traffic + Xray DNS module) goes plain direct.
                add("""{"type":"field","inboundTag":["dns-query"],"outboundTag":"$TAG_DIRECT"}""")
                add("""{"type":"field","inboundTag":["socks-in"],"network":"tcp,udp","outboundTag":"$TAG_DIRECT"}""")
            } else {
                // DNS mode fake-SNI: each h2c DoH server tag dials through its
                // TLS wrapper; must precede the generic dns-query rule.
                dnsPlan?.let { addAll(it.wrapperRules) }
                add("""{"type":"field","inboundTag":["dns-query"],"outboundTag":"$TAG_PROXY"}""")
                if (wlJson.isNotEmpty()) {
                    add("""{"type":"field","inboundTag":["socks-in"],"domain":[$wlJson],"outboundTag":"$TAG_DIRECT"}""")
                }
                BpbXrayConfig.sanctionRoutingRuleJson(sanctionSettings, """["socks-in"]""")
                    .takeIf { it.isNotEmpty() }?.let(::add)
                if (iranDirect) {
                    add("""{"type":"field","inboundTag":["socks-in"],"domain":[${IranDirectRules.domainsJson()}],"outboundTag":"$TAG_DIRECT"}""")
                    add("""{"type":"field","inboundTag":["socks-in"],"ip":[${IranDirectRules.allDirectIpsJson()}],"outboundTag":"$TAG_DIRECT"}""")
                }
                // Block presets after whitelist/sanction/Iran-direct (priority).
                addAll(BpbXrayConfig.blockRoutingRulesJson(BlockLists.snapshot(), """["socks-in"]"""))
                if (s.ipv4Only) {
                    add("""{"type":"field","inboundTag":["socks-in"],"network":"tcp,udp","ip":["::/0"],"outboundTag":"block"}""")
                }
                if (s.blockUdp443) {
                    add("""{"type":"field","inboundTag":["socks-in"],"network":"udp","protocol":["quic"],"outboundTag":"block"}""")
                    add("""{"type":"field","inboundTag":["socks-in"],"network":"udp","port":"443","outboundTag":"block"}""")
                }
                val chainRules = BpbXrayConfig.chainFinalRulesJson(
                    ChainProxy.snapshot(), """["socks-in"]""", TAG_PROXY,
                )
                if (chainRules.isNotEmpty() && chainOutbound != null) {
                    addAll(chainRules)
                } else {
                    add("""{"type":"field","inboundTag":["socks-in"],"network":"tcp,udp","outboundTag":"$TAG_PROXY"}""")
                }
            }
        }.joinToString(",\n")

        // Sniffed names are for routing only; the dial target stays the SOCKS
        // destination (domain or fake-DNS-mapped name from the TUN relay).
        val sniffing =
            """"sniffing":{"enabled":true,"destOverride":["http","tls","quic","fakedns"],"routeOnly":true}"""
        val inbound =
            """{"tag":"socks-in","listen":"${q(s.socksAddress)}","port":${s.socksPort},"protocol":"socks","settings":{"auth":"noauth","udp":true,"ip":"${q(s.socksAddress)}","userLevel":8},$sniffing}"""

        val resolvers = AdaptiveDnsResolvers.ordered(s.dnsResolverUrl)
        val resolverHosts = resolvers
            .flatMap { it.bootstrapHosts.entries }
            .groupBy({ it.key }, { it.value })
            .mapValues { (_, values) -> values.flatten().distinct() }
            .entries
            .joinToString(",") { (host, addresses) ->
                val encoded = addresses.joinToString(",") { "\"${q(it)}\"" }
                "\"${q(host)}\":[$encoded]"
            }
        val resolverServers = resolvers.joinToString(",") { resolver ->
            """{"address":"${q(resolver.url)}","queryStrategy":"${if (s.ipv4Only) "UseIPv4" else "UseIP"}","timeoutMs":3000,"skipFallback":false}"""
        }
        val localDns = when {
            paused -> """{"address":"localhost","skipFallback":true},"""
            iranDirect && wlJson.isNotEmpty() ->
                """{"address":"localhost","domains":[${IranDirectRules.domainsJson()},$wlJson],"skipFallback":true},"""
            iranDirect ->
                """{"address":"localhost","domains":[${IranDirectRules.domainsJson()}],"skipFallback":true},"""
            wlJson.isNotEmpty() ->
                """{"address":"localhost","domains":[$wlJson],"skipFallback":true},"""
            else -> ""
        }
        val sanctionDns = BpbXrayConfig.sanctionDnsServerJson(sanctionSettings)
        // Block-list names fail at the DNS module; after local/sanction servers.
        val blockDns = BpbXrayConfig.blockDnsServerJson(BlockLists.snapshot())
        // DNS mode: encrypted resolvers from the plan (selected DoH +local,
        // fake-SNI h2c trio) with parallel query, as BPB builds it. Packet
        // mode keeps the adaptive DoH list dialed through the fragmented
        // proxy — byte-identical to before.
        val dns = if (dnsPlan != null) {
            """"dns":{"hosts":{${dnsPlan.hostsJson}},"servers":[$localDns$sanctionDns$blockDns${dnsPlan.serversJson}],"queryStrategy":"${if (s.ipv4Only) "UseIPv4" else "UseIP"}","disableCache":false,"serveStale":${s.dnsServeStale},"enableParallelQuery":true,"tag":"dns-query"},"""
        } else {
            """"dns":{"hosts":{$resolverHosts},"servers":[$localDns$sanctionDns$blockDns$resolverServers],"queryStrategy":"${if (s.ipv4Only) "UseIPv4" else "UseIP"}","disableCache":false,"serveStale":${s.dnsServeStale},"tag":"dns-query"},"""
        }
        val domainStrategy =
            if (iranDirect || wlJson.isNotEmpty() || sanctionSettings.sanctionActive ||
                BlockLists.snapshot().isActive
            ) {
                "IPIfNonMatch"
            } else {
                "AsIs"
            }
        return """{"log":{"loglevel":"warning","dnsLog":false},"policy":{"levels":{"8":{"handshake":8,"connIdle":300,"uplinkOnly":2,"downlinkOnly":5}}},$dns"inbounds":[$inbound],"outbounds":[$outbounds],"routing":{"domainStrategy":"$domainStrategy","rules":[$rules]}}"""
    }

    private fun q(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
}
