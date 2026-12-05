package com.tipstopnetwork.desktop.store

import java.io.File
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.tipstopnetwork.desktop.core.CorePaths

/** One imported proxy profile (Xray engine): the raw share link is kept and re-parsed on connect. */
@Serializable
data class Profile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val link: String = "",
    val protocol: String = "",
    val server: String = "",
    val port: Int = 0,
)

@Serializable
data class Subscription(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val url: String = "",
    val updatedAtEpochMs: Long = 0,
)

/** One stored WireGuard tunnel (raw .conf text), used by WireGuard + Foxy-Mozilla paths. */
@Serializable
data class WgTunnel(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val conf: String = "",
    val source: String = "import", // import | warp | proton | windscribe | mozilla
)

@Serializable
data class AppState(
    val engineId: String = "xray_cf",
    val darkTheme: Boolean = true,
    /** Base local SOCKS port; engines offset from here so they never collide. */
    val socksPort: Int = 10808,
    val profiles: List<Profile> = emptyList(),
    val subscriptions: List<Subscription> = emptyList(),
    val selectedProfileId: String = "",
    // WireGuard engine
    val wgTunnels: List<WgTunnel> = emptyList(),
    val selectedWgId: String = "",
    // Tor engine: user-supplied bridge lines (webtunnel/obfs4/snowflake), one per line.
    val torBridges: String = "",
    val torUseBridges: Boolean = true,
    // Geph engine (secret stored encrypted via Secrets)
    val gephSecretEnc: String = "",
    val gephExit: String = "", // "" = automatic
    // Foxy engine
    val foxyFxaRefreshEnc: String = "",
    val foxyFxaAccessEnc: String = "",
    val foxyFpnPassEnc: String = "",
    val foxyExitCountry: String = "",
    val foxyUseMasque: Boolean = true,
    // UAC PoW exit mode: warp | chain (Psiphon over WARP) | psiphon (direct)
    val powExitMode: String = "warp",
    // TUN mode (sing-box frontend, needs administrator + bundled sing-box.exe):
    // captures all traffic into the active engine's SOCKS instead of setting
    // the Windows system proxy. Bypass list = process exe names, one per line.
    val tunMode: Boolean = false,
    val bypassProcesses: String = "",
    // Mozilla VPN (paid) path inside Foxy
    val mozTokenEnc: String = "",
    val mozDeviceWgId: String = "",
    // Tools
    val gameDnsServer: String = "",
    val cleanIpPool: List<String> = emptyList(),
    // WireGuard providers
    val wsAuthEnc: String = "",       // Windscribe session_auth_hash (encrypted)
    val wsPremium: Boolean = false,
    val wsLocHash: String = "",
    val wsDeviceId: String = "",
    val protonCookieEnc: String = "", // Proton session Cookie header (encrypted)
    val protonUid: String = "",
    // Mozilla VPN device identity (stable per install)
    val mozUniqueId: String = "",
    val mozPrivKeyEnc: String = "",
)

/**
 * JSON-file-backed app state at <dataDir>/state.json. All mutations go
 * through [update], which persists immediately (small file, cheap).
 */
object AppStore {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val file = File(CorePaths.dataDir, "state.json")

    @Volatile
    var state: AppState = load()
        private set

    private fun load(): AppState = runCatching {
        if (file.exists()) json.decodeFromString(AppState.serializer(), file.readText()) else AppState()
    }.getOrElse { AppState() }

    @Synchronized
    fun update(block: (AppState) -> AppState) {
        state = block(state)
        runCatching { file.writeText(json.encodeToString(AppState.serializer(), state)) }
    }
}
