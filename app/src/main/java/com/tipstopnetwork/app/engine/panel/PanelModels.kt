package com.tipstopnetwork.app.engine.panel

import androidx.compose.runtime.Immutable

/**
 * TIP Panel data model: configs imported from a BPB-style panel subscription
 * (VLESS / Trojan / VMess / Shadowsocks URIs, WireGuard URIs, and the full
 * Xray JSON the panel's warp/normal subscriptions return).
 *
 * Inspired by BPB-VPN (bia-pain-bache/BPB-VPN, GPL-3.0) — behavior only;
 * this is original Kotlin.
 */
enum class PanelProtocol(val wireName: String, val badge: String) {
    VLESS("vless", "VLESS"),
    TROJAN("trojan", "Trojan"),
    VMESS("vmess", "VMess"),
    SHADOWSOCKS("shadowsocks", "SS"),
    WIREGUARD("wireguard", "WARP"),
    ;

    companion object {
        fun fromWire(raw: String?): PanelProtocol? =
            entries.firstOrNull { it.wireName.equals(raw?.trim(), ignoreCase = true) }
    }
}

@Immutable
data class PanelConfig(
    /** Stable id: hash of source + raw URI / outbound JSON. */
    val id: String,
    val name: String,
    val protocol: PanelProtocol,
    /** Original URI when the config came from a URI list ("" for JSON imports). */
    val rawUri: String = "",
    /** Ready Xray outbound JSON object (tag is rewritten to "proxy" at connect). */
    val outboundJson: String,
    val serverHost: String = "",
    val serverPort: Int = 0,
    /** Hash of the subscription URL this config came from (never the URL itself in logs). */
    val sourceKey: String = "",
) {
    /** Pasted by hand on the Panel page (not from a subscription). */
    val isManual: Boolean get() = sourceKey == PanelStore.MANUAL_SOURCE_KEY

    val endpointLabel: String
        get() = when {
            serverHost.isBlank() -> protocol.badge
            serverPort > 0 -> "$serverHost:$serverPort"
            else -> serverHost
        }
}

@Immutable
data class PanelSubscription(
    val url: String,
    val lastFetchedAtMs: Long = 0L,
    val lastError: String = "",
    val configCount: Int = 0,
) {
    val isPlainHttp: Boolean get() = url.trim().startsWith("http://", ignoreCase = true)

    /** Display form with any query secret stripped — safe for UI and logs. */
    val displayUrl: String
        get() {
            val clean = url.trim()
            val cut = clean.indexOfFirst { it == '?' || it == '#' }
            return if (cut > 0) clean.substring(0, cut) + "…" else clean
        }
}

@Immutable
data class PanelUsage(
    val totalRequests24h: Long = 0L,
    val workerRequests24h: Long = 0L,
    val fetchedAtMs: Long = 0L,
) {
    companion object {
        const val FREE_DAILY_CAP = 100_000L
    }
}

@Immutable
data class PanelState(
    val subscriptions: List<PanelSubscription> = emptyList(),
    val configs: List<PanelConfig> = emptyList(),
    val selectedId: String = "",
    val refreshing: Boolean = false,
    val refreshError: String = "",
    // Cloudflare usage card (optional). Token lives only in app-private prefs,
    // is never logged, and is sent only to api.cloudflare.com.
    val cfAccountId: String = "",
    val cfWorkerName: String = "",
    val hasCfToken: Boolean = false,
    val usage: PanelUsage? = null,
    val usageError: String = "",
    val usageLoading: Boolean = false,
) {
    val selectedConfig: PanelConfig?
        get() = configs.firstOrNull { it.id == selectedId } ?: configs.firstOrNull()

    val oldestFetchMs: Long
        get() = subscriptions.minOfOrNull { it.lastFetchedAtMs } ?: 0L
}
