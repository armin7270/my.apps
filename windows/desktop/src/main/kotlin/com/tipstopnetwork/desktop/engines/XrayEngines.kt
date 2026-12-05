package com.tipstopnetwork.desktop.engines

import com.tipstopnetwork.desktop.model.DesktopEngine
import com.tipstopnetwork.desktop.store.AppStore
import com.tipstopnetwork.desktop.xray.LinkParser
import com.tipstopnetwork.desktop.xray.WgConfParser
import com.tipstopnetwork.desktop.xray.XrayConfigBuilder

/** Engine 1 — Xray: the selected imported profile, exactly as on Android. */
class XrayEngineController : EngineController(DesktopEngine.XRAY) {
    override suspend fun connect(): EngineSession {
        val st = AppStore.state
        val profile = st.profiles.firstOrNull { it.id == st.selectedProfileId } ?: st.profiles.firstOrNull()
            ?: fail("No config imported yet. Open the “Configs” page and import a vless/vmess/trojan/ss link or a subscription first.")
        val parsed = runCatching { LinkParser.parse(profile.link) }
            .getOrElse { fail("Saved config “${profile.name}” can no longer be parsed: ${it.message}") }
        if (parsed.protocol == "wireguard") {
            fail("That profile is a WireGuard link — connect it from the WireGuard page instead.")
        }
        val config = XrayConfigBuilder.buildForProfile(
            parsed,
            XrayConfigBuilder.Options(
                socksPort = socksPort,
                edgeAddress = st.cleanIpPool.firstOrNull() ?: "104.26.13.100",
            ),
        )
        return XrayRunner.run(engine, "xray", config, socksPort, onStage = { stage(it) })
    }
}

/** Engine 6 — WireGuard: selected tunnel (.conf / WARP / Proton / Windscribe) via Xray's userspace WG outbound. */
class WireGuardEngineController : EngineController(DesktopEngine.WIREGUARD) {
    override suspend fun connect(): EngineSession {
        val st = AppStore.state
        val tunnel = st.wgTunnels.firstOrNull { it.id == st.selectedWgId } ?: st.wgTunnels.firstOrNull()
            ?: fail("No WireGuard tunnel yet. Open the “WireGuard” page to import a .conf file, paste a config, or create a free WARP tunnel.")
        val confText = if (tunnel.conf.trimStart().startsWith("wireguard://") || tunnel.conf.trimStart().startsWith("wg://")) {
            runCatching { WgConfParser.fromLink(tunnel.conf.trim()) }
                .getOrElse { fail("WireGuard link could not be converted: ${it.message}") }
        } else tunnel.conf
        var wg = runCatching { WgConfParser.parse(confText) }
            .getOrElse { fail("WireGuard config “${tunnel.name}” is invalid: ${it.message}") }
        if (wg.hasAmneziaParams) {
            fail("“${tunnel.name}” is a non-neutral AmneziaWG config (junk parameters Jc/Jmin/…). Xray's WireGuard outbound cannot reproduce it — same limitation as the Android app. Import a plain WireGuard/WARP config instead.")
        }
        // Pre-resolve peer endpoint hostnames (DNS would deadlock once the tunnel is the only route).
        val resolvedPeers = wg.peers.map { peer ->
            val host = peer.endpoint.substringBeforeLast(':')
            val port = peer.endpoint.substringAfterLast(':', "51820")
            if (host.matches(Regex("[0-9.]+")) || host.contains(':')) peer
            else peer.copy(endpoint = "${XrayRunner.resolveHost(host)}:$port")
        }
        wg = wg.copy(peers = resolvedPeers)
        val config = XrayConfigBuilder.buildForWireGuard(wg, XrayConfigBuilder.Options(socksPort = socksPort))
        return XrayRunner.run(engine, "wireguard", config, socksPort, onStage = { stage(it) })
    }
}

fun controllerFor(engine: DesktopEngine): EngineController = when (engine) {
    DesktopEngine.XRAY -> XrayEngineController()
    DesktopEngine.TOR_WEBTUNNEL -> TorEngineController()
    DesktopEngine.UAC_POW -> UacPowEngineController()
    DesktopEngine.UAC_DIRECT -> UacDirectEngineController()
    DesktopEngine.FOXY_FIREFOX -> FoxyEngineController()
    DesktopEngine.WIREGUARD -> WireGuardEngineController()
    DesktopEngine.GEPH -> GephEngineController()
}
