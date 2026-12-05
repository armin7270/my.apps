"""Extra engines merged from the Blackdey feature set (TipsTopNetwork
Android parity): Tor + WebTunnel, WireGuard, Geph and Foxy (Firefox VPN).

These engines plug into the same chassis rules as the built-in engines:
each one serves a local SOCKS5 port, real traffic is verified through that
port before the Windows system proxy is applied, and the proxy is restored
through :class:`uac_desktop.engine.WindowsProxy` on disconnect.
"""
from __future__ import annotations

ENGINE_TOR = "tor"
ENGINE_WIREGUARD = "wireguard"
ENGINE_GEPH = "geph"
ENGINE_FOXY = "foxy"

EXTRA_ENGINES = (ENGINE_TOR, ENGINE_WIREGUARD, ENGINE_GEPH, ENGINE_FOXY)

ENGINE_NAMES = {
    ENGINE_TOR: ("Tor + WebTunnel", "Tor + WebTunnel"),
    ENGINE_WIREGUARD: ("WireGuard", "WireGuard"),
    ENGINE_GEPH: ("Geph", "Geph"),
    ENGINE_FOXY: ("Firefox VPN (Foxy)", "Firefox VPN (Foxy)"),
}
