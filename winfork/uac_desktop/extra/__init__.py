"""Extra engines merged from the Blackdey feature set (TipsTopNetwork
Android parity): Tor + WebTunnel and Geph.

These engines plug into the same chassis rules as the built-in engines:
each one serves a local SOCKS5 port, real traffic is verified through that
port before the Windows system proxy is applied, and the proxy is restored
through :class:`uac_desktop.engine.WindowsProxy` on disconnect.

(WireGuard and Foxy/Firefox VPN were removed on 2026-12-10 for parity with
the Android app, which removed the same engines in build 2.0.97.)
"""
from __future__ import annotations

ENGINE_TOR = "tor"
ENGINE_GEPH = "geph"

EXTRA_ENGINES = (ENGINE_TOR, ENGINE_GEPH)

ENGINE_NAMES = {
    ENGINE_TOR: ("Tor + WebTunnel", "Tor + WebTunnel"),
    ENGINE_GEPH: ("Geph", "Geph"),
}
