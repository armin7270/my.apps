package com.tipstopnetwork.app.engine.bpb

/**
 * Pure JSON-fragment builders for the BPB-VPN starter package, in the same
 * string-template style as MciXrayConfigBuilder. Every function returns an empty
 * string when its feature is off, so callers can splice results in without
 * changing a single byte of today's config.
 *
 * Inspired by BPB-VPN (bia-pain-bache/BPB-VPN, GPL-3.0): finalmask fragment/noise
 * shapes and the sanction-bypass DNS + direct-routing layout. Original code.
 */
object BpbXrayConfig {

    /** Inbound tag Xray gives sanction DNS queries; routed direct (never via tunnel). */
    const val SANCTION_DNS_TAG = "dns-sanction"

    /** Inbound tag Xray gives block-list DNS queries; routed to blackhole. */
    const val BLOCK_DNS_TAG = "dns-block"

    /**
     * `"finalmask":{"tcp":[{"type":"fragment",…}]}` with ranged lengths/delays,
     * or empty when ranged fragmentation is off. [edgeMaxSplit] is the edge's own
     * cap, kept unless the user set an explicit maxSplit range.
     */
    fun fragmentFinalMaskField(settings: BpbSettings, edgeMaxSplit: Int): String {
        val s = settings.validated()
        if (!s.fragmentEnabled) return ""
        val maxSplit = if (s.fragmentMaxSplit.max > 0) {
            s.fragmentMaxSplit.xray
        } else {
            edgeMaxSplit.toString()
        }
        return """"finalmask":{"tcp":[{"type":"fragment","settings":{"packets":"${q(s.fragmentPackets)}","lengths":["${s.fragmentLength.xray}"],"delays":["${s.fragmentDelayMs.xray}"],"maxSplit":"$maxSplit"}}]}"""
    }

    /**
     * `"finalmask":{"udp":[{"type":"noise",…}]}` for UDP outbounds (WARP/MASQUE-style),
     * or empty when UDP noise is off. The Xray engine's TCP outbound does not use
     * this; there the native [UdpNoiseMaker] burst runs before connect instead.
     */
    fun udpNoiseFinalMaskField(settings: BpbSettings): String {
        val s = settings.validated()
        if (!s.udpNoiseEnabled) return ""
        val packet =
            """{"rand":"${s.udpNoiseSize.xray}","randRange":"0-255","delay":"${s.udpNoiseDelayMs.xray}"}"""
        val packets = List(s.udpNoiseCount) { packet }.joinToString(",")
        return """"finalmask":{"udp":[{"type":"noise","settings":{"reset":"${s.udpNoiseResetSeconds.xray}","noise":[$packets]}}]}"""
    }

    /**
     * One combined `"finalmask"` field carrying BOTH the TCP fragment mask and
     * the UDP noise mask, for a freedom/direct outbound (TIP Serverless, the
     * equivalent of BPB-VPN's Serverless Packet mode). The two single-mask
     * helpers above cannot be spliced into one streamSettings object because
     * both use the key `"finalmask"`.
     *
     * Fragment is emitted only when [BpbSettings.fragmentEnabled] is on and
     * noise only when [BpbSettings.udpNoiseEnabled] is on; empty when both are
     * off. A zero maxSplit omits `maxSplit` entirely (BPB-VPN's default shape)
     * instead of inventing an edge cap — Serverless has no edge.
     */
    fun combinedFinalMaskField(settings: BpbSettings): String {
        val s = settings.validated()
        val masks = buildList {
            if (s.fragmentEnabled) {
                val maxSplit = if (s.fragmentMaxSplit.max > 0) {
                    ""","maxSplit":"${s.fragmentMaxSplit.xray}""""
                } else {
                    ""
                }
                add(
                    """"tcp":[{"type":"fragment","settings":{"packets":"${q(s.fragmentPackets)}","lengths":["${s.fragmentLength.xray}"],"delays":["${s.fragmentDelayMs.xray}"]$maxSplit}}]""",
                )
            }
            if (s.udpNoiseEnabled) {
                val packet =
                    """{"rand":"${s.udpNoiseSize.xray}","randRange":"0-255","delay":"${s.udpNoiseDelayMs.xray}"}"""
                val packets = List(s.udpNoiseCount) { packet }.joinToString(",")
                add(
                    """"udp":[{"type":"noise","settings":{"reset":"${s.udpNoiseResetSeconds.xray}","noise":[$packets]}}]""",
                )
            }
        }
        if (masks.isEmpty()) return ""
        return """"finalmask":{${masks.joinToString(",")}}"""
    }

    /** `"geosite:openai","domain:example.com",…` or empty when inactive. */
    fun sanctionDomainsJson(settings: BpbSettings): String =
        settings.validated().sanctionDomainEntries()
            .joinToString(",") { "\"${q(it)}\"" }

    /**
     * Routing rule sending sanction domains direct, or empty when inactive.
     * [inboundTagJson] is the caller's inbound list, e.g. `["socks-in","tun-in"]`.
     */
    fun sanctionRoutingRuleJson(settings: BpbSettings, inboundTagJson: String): String {
        val domains = sanctionDomainsJson(settings)
        if (domains.isEmpty()) return ""
        return """{"type":"field","inboundTag":$inboundTagJson,"domain":[$domains],"outboundTag":"direct"}"""
    }

    /**
     * Routing rule sending the anti-sanction DNS server's own queries direct, so
     * Shecan-style resolvers see the phone's Iranian address — not the tunnel exit.
     * Must precede any `dns-query → proxy` rule. Empty when inactive.
     */
    fun sanctionDnsRoutingRuleJson(settings: BpbSettings): String {
        if (!settings.validated().sanctionActive) return ""
        return """{"type":"field","inboundTag":["$SANCTION_DNS_TAG"],"outboundTag":"direct"}"""
    }

    /**
     * DNS-module server entry resolving sanction domains via the anti-sanction DNS,
     * with a trailing comma ready to splice before the normal resolvers.
     * Empty when inactive.
     */
    fun sanctionDnsServerJson(settings: BpbSettings): String {
        val s = settings.validated()
        val domains = sanctionDomainsJson(s)
        if (domains.isEmpty()) return ""
        return """{"tag":"$SANCTION_DNS_TAG","address":"${q(s.sanctionDns)}","domains":[$domains],"timeoutMs":3000,"skipFallback":true,"finalQuery":true},"""
    }

    /**
     * Block routing rules (domain rule + IP rule) sending preset matches to
     * the `block` blackhole outbound every engine config already carries.
     * Empty when the plan is inactive. Callers place these AFTER whitelist /
     * sanction / Iran-direct rules so those keep priority and Iranian sites
     * are never swallowed. [inboundTagJson] e.g. `["socks-in","tun-in"]`,
     * or empty for no inbound restriction (Direct's rule style).
     */
    fun blockRoutingRulesJson(plan: BlockPlan, inboundTagJson: String): List<String> {
        if (!plan.isActive) return emptyList()
        val inbound = if (inboundTagJson.isEmpty()) {
            ""
        } else {
            """"inboundTag":$inboundTagJson,"""
        }
        return buildList {
            if (plan.domainEntries.isNotEmpty()) {
                val domains = plan.domainEntries.joinToString(",") { "\"${q(it)}\"" }
                add("""{"type":"field",$inbound"domain":[$domains],"outboundTag":"block"}""")
            }
            if (plan.ipEntries.isNotEmpty()) {
                val ips = plan.ipEntries.joinToString(",") { "\"${q(it)}\"" }
                add("""{"type":"field",$inbound"ip":[$ips],"outboundTag":"block"}""")
            }
        }
    }

    /**
     * Routing rule sending the block DNS server's own queries to blackhole,
     * so blocked names fail at resolution instead of leaking to a resolver.
     * Must exist whenever [blockDnsServerJson] is emitted. Empty when inactive.
     */
    fun blockDnsRoutingRuleJson(plan: BlockPlan): String {
        if (plan.domainEntries.isEmpty()) return ""
        return """{"type":"field","inboundTag":["$BLOCK_DNS_TAG"],"outboundTag":"block"}"""
    }

    /**
     * DNS-module server entry matching blocked domains, with a trailing
     * comma ready to splice after the Iran-direct/sanction servers and
     * before the normal resolvers (those keep priority). The address is
     * never dialed: [blockDnsRoutingRuleJson] blackholes its queries, and
     * skipFallback keeps a blocked name from falling through to real
     * resolvers. Empty when inactive.
     */
    fun blockDnsServerJson(plan: BlockPlan): String {
        if (plan.domainEntries.isEmpty()) return ""
        val domains = plan.domainEntries.joinToString(",") { "\"${q(it)}\"" }
        return """{"tag":"$BLOCK_DNS_TAG","address":"1.1.1.1","domains":[$domains],"timeoutMs":1000,"skipFallback":true,"finalQuery":true},"""
    }

    /**
     * Final user-traffic rules when a Chain Proxy exit is active: TCP always
     * leaves via `chain-exit`; UDP too, except HTTP chains (TCP-only), whose
     * UDP stays on the engine's [mainTag] outbound instead of being dropped.
     * Empty when the chain is off — callers then emit their usual final rule.
     * [inboundTagJson] e.g. `["socks-in","tun-in"]`.
     */
    fun chainFinalRulesJson(
        plan: ChainPlan,
        inboundTagJson: String,
        mainTag: String,
    ): List<String> {
        if (!plan.isActive) return emptyList()
        val udpTag = if (plan.supportsUdp) ChainPlan.TAG else mainTag
        return listOf(
            """{"type":"field","inboundTag":$inboundTagJson,"network":"tcp","outboundTag":"${ChainPlan.TAG}"}""",
            """{"type":"field","inboundTag":$inboundTagJson,"network":"udp","outboundTag":"$udpTag"}""",
        )
    }

    private fun q(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
}
