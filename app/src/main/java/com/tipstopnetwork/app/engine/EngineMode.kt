package com.tipstopnetwork.app.engine

import com.tipstopnetwork.app.core.ConnectionState

enum class EngineMode(val id: String) {
    XRAY_CF("xray_cf"),
    TOR_WEBTUNNEL("tor_webtunnel"),
    UAC_POW("uac_pow"),
    /** Engine 4: UAC Direct, serverless direct DPI bypass on the bundled Xray core. */
    UAC_DIRECT("uac_direct"),
    /** Engine 5: TIP Falcon, the user's own VMess/VLESS link or manual server over the bundled Xray core. */
    FALCON("falcon"),
    /** Engine 6: Foxy, Mozilla's Firefox VPN with the user's own Firefox account (sing-box MASQUE). Ported from Blackdey (AGPL-3.0). */
    FOXY_FIREFOX("foxy_firefox"),
    /** Engine 7: WireGuard on Xray's userspace outbound (own configs, Proton VPN, Windscribe). Ported from Blackdey (AGPL-3.0). */
    WIREGUARD("wireguard"),
    /** Engine 8: Geph (geph5-client), free anonymous account made in the app, or the user's own. Ported from Blackdey (AGPL-3.0). */
    GEPH("geph");

    val isTor: Boolean get() = this == TOR_WEBTUNNEL
    val isXray: Boolean get() = this == XRAY_CF
    val isPow: Boolean get() = this == UAC_POW
    val isDirect: Boolean get() = this == UAC_DIRECT
    val isFalcon: Boolean get() = this == FALCON
    val isFoxy: Boolean get() = this == FOXY_FIREFOX
    val isWireGuard: Boolean get() = this == WIREGUARD
    val isGeph: Boolean get() = this == GEPH

    fun next(): EngineMode = when (this) {
        XRAY_CF -> TOR_WEBTUNNEL
        TOR_WEBTUNNEL -> UAC_POW
        UAC_POW -> UAC_DIRECT
        UAC_DIRECT -> FALCON
        FALCON -> FOXY_FIREFOX
        FOXY_FIREFOX -> WIREGUARD
        WIREGUARD -> GEPH
        GEPH -> XRAY_CF
    }

    fun toggled(): EngineMode = next()

    companion object {
        fun fromStored(raw: String?): EngineMode {
            val key = raw?.trim().orEmpty()
            // Old uncommitted engine-4 id from the ACT WIP; keep the user's engine-4 selection.
            if (key.equals("act_hitch", ignoreCase = true)) return UAC_DIRECT
            return entries.firstOrNull { it.id.equals(key, ignoreCase = true) } ?: XRAY_CF
        }
    }
}

enum class EngineModeChangeResult {
    APPLIED,
    BLOCKED_WHILE_ACTIVE,
}

fun canChangeEngineMode(state: ConnectionState): Boolean =
    state == ConnectionState.DISCONNECTED || state == ConnectionState.ERROR
