package com.tipstopnetwork.app.engine

import com.tipstopnetwork.app.core.ConnectionState

enum class EngineMode(val id: String) {
    XRAY_CF("xray_cf"),
    TOR_WEBTUNNEL("tor_webtunnel"),
    UAC_POW("uac_pow"),
    /** Engine 4: UAC Direct, serverless direct DPI bypass on the bundled Xray core. */
    UAC_DIRECT("uac_direct"),
    /** Engine 5: Geph (geph5-client), free anonymous account made in the app, or the user's own. Ported from Blackdey (AGPL-3.0). */
    GEPH("geph"),
    /** Engine 6: TIP Serverless — no server/account; Xray freedom outbound with TLS fragment + UDP noise (BPB-VPN Packet mode equivalent). Exit IP stays the user's own. */
    SERVERLESS("serverless"),
    /** Engine 7: TIP Panel — configs from a BPB-style panel subscription (VLESS/Trojan/WARP). */
    PANEL("panel"),
    /** Engine 8: TIP SSH — the user's own SSH server as exit (BPB SSH mode). TCP only. */
    SSH("ssh");

    val isTor: Boolean get() = this == TOR_WEBTUNNEL
    val isXray: Boolean get() = this == XRAY_CF
    val isPow: Boolean get() = this == UAC_POW
    val isDirect: Boolean get() = this == UAC_DIRECT
    val isGeph: Boolean get() = this == GEPH
    val isServerless: Boolean get() = this == SERVERLESS
    val isPanel: Boolean get() = this == PANEL
    val isSsh: Boolean get() = this == SSH

    fun next(): EngineMode = when (this) {
        XRAY_CF -> TOR_WEBTUNNEL
        TOR_WEBTUNNEL -> UAC_POW
        UAC_POW -> UAC_DIRECT
        UAC_DIRECT -> GEPH
        GEPH -> SERVERLESS
        SERVERLESS -> PANEL
        PANEL -> SSH
        SSH -> XRAY_CF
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
