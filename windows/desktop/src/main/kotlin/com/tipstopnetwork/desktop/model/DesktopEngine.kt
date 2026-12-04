package com.tipstopnetwork.desktop.model

/** How far an engine is on Windows (v1). */
enum class EngineSupport {
    /** Connect works today. */
    READY,

    /** Listed and selectable, connect arrives in v1.1 (runner slot reserved). */
    COMING_SOON,

    /** Android-only engine — shown greyed out, exactly like the Android list. */
    ANDROID_ONLY,
}

/**
 * Desktop mirror of the Android app's EngineMode (same ids as
 * app/src/main/java/com/tipstopnetwork/app/engine/EngineMode.kt),
 * extended with Windows support status. Each engine owns a runner slot:
 * see engine/EngineRunner.kt — XrayRunner is implemented in v1, the other
 * READY-planned engines get their runners in v1.1.
 */
enum class DesktopEngine(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val support: EngineSupport,
) {
    XRAY(
        id = "xray_cf",
        displayName = "Xray",
        subtitle = "VLESS / VMess / Trojan — xray.exe core",
        support = EngineSupport.READY,
    ),
    WIREGUARD(
        id = "wireguard",
        displayName = "WireGuard",
        subtitle = "WireGuard / WARP / Proton / Windscribe / AmneziaWG",
        support = EngineSupport.COMING_SOON,
    ),
    GEPH(
        id = "geph",
        displayName = "Geph",
        subtitle = "geph5-client core",
        support = EngineSupport.COMING_SOON,
    ),
    FOXY(
        id = "foxy_firefox",
        displayName = "Foxy",
        subtitle = "Firefox VPN — sing-box.exe core",
        support = EngineSupport.COMING_SOON,
    ),
    TOR(
        id = "tor_webtunnel",
        displayName = "Tor",
        subtitle = "Tor + WebTunnel — tor.exe",
        support = EngineSupport.COMING_SOON,
    ),
    UAC_POW(
        id = "uac_pow",
        displayName = "UAC PoW",
        subtitle = "Android only",
        support = EngineSupport.ANDROID_ONLY,
    ),
    UAC_DIRECT(
        id = "uac_direct",
        displayName = "UAC Direct",
        subtitle = "Android only",
        support = EngineSupport.ANDROID_ONLY,
    ),
    ;

    /** Selectable in the list (everything except Android-only engines). */
    val availableOnWindows: Boolean get() = support != EngineSupport.ANDROID_ONLY

    /** Connect button actually starts this engine in v1. */
    val connectable: Boolean get() = support == EngineSupport.READY

    companion object {
        fun byId(id: String?): DesktopEngine =
            entries.firstOrNull { it.id == id } ?: XRAY
    }
}
