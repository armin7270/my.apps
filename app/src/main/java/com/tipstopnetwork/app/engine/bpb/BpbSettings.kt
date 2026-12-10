package com.tipstopnetwork.app.engine.bpb

import com.tipstopnetwork.app.settings.DirectDomainWhitelist

/**
 * BPB-VPN starter-package settings (ranged fragment, UDP noise, sanction bypass),
 * reimplemented in Kotlin for TipsTopNetwork's existing Xray core.
 *
 * Inspired by BPB-VPN (bia-pain-bache/BPB-VPN, GPL-3.0) — behavior and config shapes
 * only; this is original code. Everything here is off by default: with [DEFAULT],
 * generated Xray configs are byte-identical to builds without this package.
 */

/** An inclusive `min-max` range, written to Xray as `"100-200"` (or `"5"` when equal). */
data class BpbRange(val min: Int, val max: Int) {
    fun validated(bounds: IntRange): BpbRange {
        val lo = min.coerceIn(bounds)
        val hi = max.coerceIn(bounds)
        return if (lo <= hi) BpbRange(lo, hi) else BpbRange(hi, lo)
    }

    /** Xray's range notation. */
    val xray: String get() = if (min == max) min.toString() else "$min-$max"

    override fun toString(): String = xray

    companion object {
        /** Parses `"100-200"`, `"100–200"` or a single `"100"`; null when unusable. */
        fun parse(raw: String): BpbRange? {
            val parts = raw.trim().replace('–', '-').split('-')
                .map { it.trim() }.filter { it.isNotEmpty() }
            return when (parts.size) {
                1 -> parts[0].toIntOrNull()?.let { BpbRange(it, it) }
                2 -> {
                    val lo = parts[0].toIntOrNull() ?: return null
                    val hi = parts[1].toIntOrNull() ?: return null
                    if (lo <= hi) BpbRange(lo, hi) else BpbRange(hi, lo)
                }
                else -> null
            }
        }
    }
}

/** One sanction-bypass preset group: a geosite tag from Iran-v2ray-rules. */
data class SanctionCategory(val key: String, val geosite: String)

object SanctionCategories {
    // Same preset groups BPB-VPN ships; tags verified present in the bundled
    // geosite.dat (Chocolate4U/Iran-v2ray-rules, the app's existing geo source).
    val ALL: List<SanctionCategory> = listOf(
        SanctionCategory("openai", "geosite:openai"),
        SanctionCategory("googleAi", "geosite:google-deepmind"),
        SanctionCategory("microsoft", "geosite:microsoft"),
        SanctionCategory("oracle", "geosite:oracle"),
        SanctionCategory("docker", "geosite:docker"),
        SanctionCategory("adobe", "geosite:adobe"),
        SanctionCategory("epicGames", "geosite:epicgames"),
        SanctionCategory("intel", "geosite:intel"),
        SanctionCategory("amd", "geosite:amd"),
        SanctionCategory("nvidia", "geosite:nvidia"),
        SanctionCategory("asus", "geosite:asus"),
        SanctionCategory("hp", "geosite:hp"),
        SanctionCategory("lenovo", "geosite:lenovo"),
    )

    val KEYS: Set<String> = ALL.map { it.key }.toSet()
}

data class BpbSettings(
    // 1) Ranged TLS ClientHello fragmentation (Xray finalmask "fragment").
    val fragmentEnabled: Boolean = false,
    /** `tlshello`, `1-1`, `1-2`, `1-3` or `1-5`. */
    val fragmentPackets: String = "tlshello",
    val fragmentLength: BpbRange = BpbRange(100, 200),
    val fragmentDelayMs: BpbRange = BpbRange(10, 20),
    /** 0 = keep the edge's own maxSplit; otherwise a fixed/range cap. */
    val fragmentMaxSplit: BpbRange = BpbRange(0, 0),

    // 2) UDP noise maker (native burst before connect; see UdpNoiseMaker).
    val udpNoiseEnabled: Boolean = false,
    val udpNoiseCount: Int = 4,
    val udpNoiseSize: BpbRange = BpbRange(40, 70),
    val udpNoiseDelayMs: BpbRange = BpbRange(1, 5),
    /** Seconds between noise repeats when emitted as an Xray finalmask (UDP outbounds). */
    val udpNoiseResetSeconds: BpbRange = BpbRange(30, 60),

    // 3) Sanction bypass: foreign services that block Iran resolve via an
    //    anti-sanction DNS and route direct. Orthogonal to Iran-direct (Iranian
    //    sites bypassing the tunnel); the two never share rules or DNS servers.
    val sanctionEnabled: Boolean = false,
    /** Anti-sanction DNS (Shecan by default, as in BPB-VPN). IP, `tcp://IP` or DoH URL. */
    val sanctionDns: String = DEFAULT_SANCTION_DNS,
    val sanctionCategories: Set<String> = SanctionCategories.KEYS,
    val sanctionCustomDomains: List<String> = emptyList(),

    // 4) Block presets (BPB-VPN routing "Block"): matching domains/IPs go to
    //    the blackhole outbound and blocked names fail at the DNS module.
    //    Categories resolve via BlockLists against the on-device geo data.
    val blockAds: Boolean = false,
    val blockMalware: Boolean = false,
    val blockPhishing: Boolean = false,

    // 5) Chain Proxy exit (BPB-VPN): a second proxy dialed through the main
    //    outbound; final exit = the chain server. See ChainProxy. The URI
    //    carries credentials: app-private prefs only, never logged.
    val chainEnabled: Boolean = false,
    val chainUri: String = "",
) {
    /** True when any block preset is switched on (category may still be missing). */
    val blockEnabled: Boolean get() = blockAds || blockMalware || blockPhishing
    /** True only when sanction bypass would actually emit rules/DNS. */
    val sanctionActive: Boolean
        get() = sanctionEnabled &&
            (sanctionCategories.isNotEmpty() || sanctionCustomDomains.isNotEmpty())

    /** Xray domain entries: preset geosite tags plus `domain:`/`full:` custom hosts. */
    fun sanctionDomainEntries(): List<String> {
        if (!sanctionActive) return emptyList()
        val presets = SanctionCategories.ALL
            .filter { it.key in sanctionCategories }
            .map { it.geosite }
        return presets + DirectDomainWhitelist.xrayDomainEntries(sanctionCustomDomains)
    }

    fun validated(): BpbSettings = copy(
        fragmentPackets = fragmentPackets.trim().lowercase()
            .takeIf { it in FRAGMENT_PACKETS } ?: "tlshello",
        fragmentLength = fragmentLength.validated(1..2_000),
        fragmentDelayMs = fragmentDelayMs.validated(0..1_000),
        fragmentMaxSplit = fragmentMaxSplit.validated(0..1_000),
        udpNoiseCount = udpNoiseCount.coerceIn(1, MAX_NOISE_COUNT),
        udpNoiseSize = udpNoiseSize.validated(1..MAX_NOISE_SIZE),
        udpNoiseDelayMs = udpNoiseDelayMs.validated(0..50),
        udpNoiseResetSeconds = udpNoiseResetSeconds.validated(5..300),
        sanctionDns = sanctionDns.trim().take(256)
            .takeIf { isUsableDnsAddress(it) } ?: DEFAULT_SANCTION_DNS,
        sanctionCategories = sanctionCategories intersect SanctionCategories.KEYS,
        sanctionCustomDomains = sanctionCustomDomains
            .mapNotNull { DirectDomainWhitelist.normalize(it) }
            .distinct()
            .sorted()
            .take(MAX_CUSTOM_DOMAINS),
        // One URI, one line; full parse/validation happens in ChainProxy.
        chainUri = chainUri.trim().take(MAX_CHAIN_URI)
            .takeIf { uri ->
                uri.none { it.isWhitespace() } &&
                    uri.substringBefore("://", "").lowercase() in ChainProxy.SCHEMES
            } ?: "",
    )

    companion object {
        val DEFAULT = BpbSettings()
        const val DEFAULT_SANCTION_DNS = "178.22.122.100"
        const val MAX_NOISE_COUNT = 12
        const val MAX_NOISE_SIZE = 512
        const val MAX_CUSTOM_DOMAINS = 200
        const val MAX_CHAIN_URI = 4096
        val FRAGMENT_PACKETS = setOf("tlshello", "1-1", "1-2", "1-3", "1-5")

        /** IP literal, `tcp://IP`, or an `https://…/dns-query` DoH URL. Nothing else. */
        fun isUsableDnsAddress(raw: String): Boolean {
            val value = raw.trim()
            if (value.isEmpty() || value.any { it.isWhitespace() || it == '"' || it == '\\' }) {
                return false
            }
            if (value.startsWith("https://")) return value.contains("/dns-query")
            val host = value.removePrefix("tcp://").removePrefix("udp://")
                .removePrefix("[").removeSuffix("]")
            if (':' in host) return host.all { it.isLetterOrDigit() || it == ':' || it == '.' }
            val parts = host.split('.')
            return parts.size == 4 && parts.all { octet ->
                octet.toIntOrNull()?.let { it in 0..255 } == true
            }
        }
    }
}
