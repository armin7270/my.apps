package com.tipstopnetwork.app.engine.panel

import com.tipstopnetwork.app.engine.bpb.BlockLists
import com.tipstopnetwork.app.engine.bpb.ChainProxy
import com.tipstopnetwork.app.engine.bpb.BpbSettings
import com.tipstopnetwork.app.engine.bpb.BpbXrayConfig
import com.tipstopnetwork.app.mci.IranDirectRules
import com.tipstopnetwork.app.settings.AdvancedSettingsData
import com.tipstopnetwork.app.settings.DirectDomainWhitelist
import com.tipstopnetwork.app.vpn.AdaptiveDnsResolvers
import com.tipstopnetwork.app.vpn.TunLanBypass
import org.json.JSONObject

/**
 * Xray config for TIP Panel: the selected panel config as the `proxy`
 * outbound behind a loopback SOCKS inbound (TUN relay / proxy mode), with
 * the same routing/DNS layout TIP Serverless proved on the bundled core —
 * Iran-direct, manual whitelist, private LAN and pause go `direct`; BPB
 * sanction bypass is honored when enabled; everything else goes `proxy`.
 *
 * BPB fragment/noise: when the user enabled ranged fragment and the config
 * is a TLS outbound without its own finalmask, the fragment mask is added;
 * WireGuard (WARP) outbounds get the UDP-noise finalmask when noise is on.
 * A config that ships its own finalmask (panel fragment sub / `fm`) is
 * left exactly as imported.
 */
internal object PanelXrayConfig {
    const val TAG_PROXY = "proxy"
    const val TAG_DIRECT = "direct"

    fun build(
        config: PanelConfig,
        advanced: AdvancedSettingsData,
        iranDirect: Boolean,
        paused: Boolean,
        bpbSettings: BpbSettings = BpbSettings.DEFAULT,
        whitelistHosts: List<String> = DirectDomainWhitelist.snapshotOrEmpty(),
    ): String {
        val s = advanced.validated()
        val ipStrategy = if (s.ipv4Only) "ForceIPv4" else "ForceIP"
        val proxyOutbound = prepareOutbound(config, bpbSettings)
        // Chain Proxy exit: dialed through the panel config; pause stays direct.
        val chainOutbound = if (paused) null else ChainProxy.snapshot().outboundJson(TAG_PROXY)
        val outbounds = listOfNotNull(
            proxyOutbound,
            chainOutbound,
            """{"tag":"$TAG_DIRECT","protocol":"freedom","settings":{},"streamSettings":{"sockopt":{"domainStrategy":"$ipStrategy"}}}""",
            """{"tag":"dns-out","protocol":"dns","settings":{"rewriteNetwork":"tcp","rules":[{"qType":"1,28","action":"hijack"},{"action":"return","rCode":0}]}}""",
            """{"tag":"block","protocol":"blackhole","settings":{}}""",
        ).joinToString(",\n")

        val wlJson = DirectDomainWhitelist.xrayDomainsJson(whitelistHosts)
        val rules = buildList {
            add("""{"type":"field","inboundTag":["socks-in"],"ip":[${TunLanBypass.privateIpsJson()}],"outboundTag":"$TAG_DIRECT"}""")
            add("""{"type":"field","inboundTag":["socks-in"],"network":"tcp,udp","port":"53","outboundTag":"dns-out"}""")
            BpbXrayConfig.sanctionDnsRoutingRuleJson(bpbSettings)
                .takeIf { it.isNotEmpty() }?.let(::add)
            // Block-list DNS queries go to blackhole; empty when block is off.
            BpbXrayConfig.blockDnsRoutingRuleJson(BlockLists.snapshot())
                .takeIf { it.isNotEmpty() }?.let(::add)
            if (paused) {
                add("""{"type":"field","inboundTag":["dns-query"],"outboundTag":"$TAG_DIRECT"}""")
                add("""{"type":"field","inboundTag":["socks-in"],"network":"tcp,udp","outboundTag":"$TAG_DIRECT"}""")
            } else {
                add("""{"type":"field","inboundTag":["dns-query"],"outboundTag":"$TAG_PROXY"}""")
                if (wlJson.isNotEmpty()) {
                    add("""{"type":"field","inboundTag":["socks-in"],"domain":[$wlJson],"outboundTag":"$TAG_DIRECT"}""")
                }
                BpbXrayConfig.sanctionRoutingRuleJson(bpbSettings, """["socks-in"]""")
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
        val sanctionDns = BpbXrayConfig.sanctionDnsServerJson(bpbSettings)
        // Block-list names fail at the DNS module; after local/sanction servers.
        val blockDns = BpbXrayConfig.blockDnsServerJson(BlockLists.snapshot())
        val dns =
            """"dns":{"hosts":{$resolverHosts},"servers":[$localDns$sanctionDns$blockDns$resolverServers],"queryStrategy":"${if (s.ipv4Only) "UseIPv4" else "UseIP"}","disableCache":false,"serveStale":${s.dnsServeStale},"tag":"dns-query"},"""
        val domainStrategy =
            if (iranDirect || wlJson.isNotEmpty() || bpbSettings.sanctionActive ||
                BlockLists.snapshot().isActive
            ) {
                "IPIfNonMatch"
            } else {
                "AsIs"
            }
        return """{"log":{"loglevel":"warning","dnsLog":false},"policy":{"levels":{"8":{"handshake":8,"connIdle":300,"uplinkOnly":2,"downlinkOnly":5}}},$dns"inbounds":[$inbound],"outbounds":[$outbounds],"routing":{"domainStrategy":"$domainStrategy","rules":[$rules]}}"""
    }

    /**
     * Retags the imported outbound to `proxy` and applies the user's BPB
     * fragment/noise when the config does not already carry a finalmask.
     * Falls back to the raw JSON if it somehow does not parse.
     */
    internal fun prepareOutbound(config: PanelConfig, bpbSettings: BpbSettings): String {
        val outbound = runCatching { JSONObject(config.outboundJson) }.getOrNull()
            ?: return config.outboundJson
        outbound.put("tag", TAG_PROXY)
        val stream = outbound.optJSONObject("streamSettings")
        val hasFinalMask = stream?.has("finalmask") == true
        if (!hasFinalMask) {
            val maskField = when {
                config.protocol == PanelProtocol.WIREGUARD ->
                    BpbXrayConfig.udpNoiseFinalMaskField(bpbSettings)
                stream?.optString("security") == "tls" ->
                    BpbXrayConfig.fragmentFinalMaskField(bpbSettings, edgeMaxSplit = 2)
                else -> ""
            }
            if (maskField.isNotEmpty()) {
                // maskField is `"finalmask":{...}`; wrap to parse the value.
                val mask = runCatching {
                    JSONObject("{$maskField}").getJSONObject("finalmask")
                }.getOrNull()
                if (mask != null) {
                    val target = stream ?: JSONObject().also {
                        outbound.put("streamSettings", it)
                    }
                    target.put("finalmask", mask)
                }
            }
        }
        return outbound.toString()
    }

    private fun q(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
}
