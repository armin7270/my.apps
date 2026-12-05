package com.tipstopnetwork.desktop.model

import androidx.compose.ui.graphics.Color

/**
 * Desktop mirror of the Android app's EngineMode — same ids as
 * app/src/main/java/com/tipstopnetwork/app/engine/EngineMode.kt.
 * All 7 engines are functional on Windows in v2 (see engines/ package):
 * every engine ultimately exposes a local SOCKS5 endpoint that the
 * Windows system proxy is pointed at.
 */
enum class DesktopEngine(
    val id: String,
    val displayName: String,
    val subtitle: String,
    /** Blue-family accent (Hiddify theme: no pink/purple anywhere). */
    val accent: Color,
    /** Name of the bundled core binary that powers this engine. */
    val coreBinary: String,
) {
    XRAY(
        id = "xray_cf",
        displayName = "Xray",
        subtitle = "VLESS / VMess / Trojan / Shadowsocks",
        accent = Color(0xFF2196F3),
        coreBinary = "xray.exe",
    ),
    TOR_WEBTUNNEL(
        id = "tor_webtunnel",
        displayName = "Tor + WebTunnel",
        subtitle = "Tor network via WebTunnel bridges",
        accent = Color(0xFF64B5F6),
        coreBinary = "tor.exe",
    ),
    UAC_POW(
        id = "uac_pow",
        displayName = "UAC PoW",
        subtitle = "Cloudflare edge + fragmentation (Xray strategy)",
        accent = Color(0xFF22D3EE),
        coreBinary = "xray.exe",
    ),
    UAC_DIRECT(
        id = "uac_direct",
        displayName = "UAC Direct",
        subtitle = "Direct DPI bypass — SNI/fragment Xray strategy",
        accent = Color(0xFF67E8F9),
        coreBinary = "xray.exe",
    ),
    FOXY_FIREFOX(
        id = "foxy_firefox",
        displayName = "Firefox VPN",
        subtitle = "Mozilla MASQUE / WireGuard — your Firefox account",
        accent = Color(0xFF7FB2E5),
        coreBinary = "foxybox.exe",
    ),
    WIREGUARD(
        id = "wireguard",
        displayName = "WireGuard",
        subtitle = "WireGuard / WARP / Proton / Windscribe / AmneziaWG",
        accent = Color(0xFF90CAF9),
        coreBinary = "xray.exe",
    ),
    GEPH(
        id = "geph",
        displayName = "Geph",
        subtitle = "Free anonymous account or your own Geph account",
        accent = Color(0xFF38BDF8),
        coreBinary = "geph5-client.exe",
    );

    companion object {
        fun fromId(id: String?): DesktopEngine =
            entries.firstOrNull { it.id == id } ?: XRAY
    }
}

enum class ConnectionStatus { DISCONNECTED, CONNECTING, CONNECTED, ERROR }
