"""Engine registry — TipFree engines (restored set, 3.2.7).

Armin cancelled the clean-version decision on 2026-12-20: Xray,
TIP Direct, Clean IP and GameDNS return alongside TIP PoW,
Tor+WebTunnel and Geph. The registry is the single source the UI
switch, Auto and the coordinators read from.
"""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class Engine:
    key: str
    label_fa: str
    label_en: str
    color: str  # identity color (TipsTopNetwork UI skill)
    core_ref: str


ENGINES: tuple[Engine, ...] = (
    Engine("auto", "خودکار", "Auto", "#35B6E9",
           "orchestrator over the engines below"),
    Engine("xray", "Xray", "Xray", "#006687",
           "Xray-core helper; auto alive configs + user link/subscription"),
    Engine("direct", "TIP Direct", "TIP Direct", "#10B981",
           "uac-direct.exe WARP/MASQUE outer, no inner layer"),
    Engine("pow", "TIP PoW", "TIP PoW", "#FF8A1E",
           "aether WARP/MASQUE outer + Psiphon inner"),
    Engine("tor", "Tor+WebTunnel", "Tor+WebTunnel", "#944B00",
           "tor.exe + lyrebird WebTunnel bridges"),
    Engine("geph", "Geph", "Geph", "#E99831",
           "geph5-client.exe broker fronts"),
    Engine("clean_ip", "Clean IP", "Clean IP", "#9BE7FB",
           "uac-direct.exe with clean-peer scan candidates"),
    Engine("gamedns", "GameDNS", "GameDNS", "#EF4444",
           "DNS-only resolver race; manual, never in Auto"),
)

ENGINE_KEYS: tuple[str, ...] = tuple(e.key for e in ENGINES)

# Names that are features, not engines (subscription/config import
# live inside the Xray engine settings).
FORBIDDEN_ENGINE_KEYS = frozenset(
    {"sni", "pattern", "panel", "ssh", "subscription", "config"})


def get_engine(key: str) -> Engine:
    for e in ENGINES:
        if e.key == key:
            return e
    raise KeyError(f"unknown TipFree engine: {key!r}")


def is_valid_engine(key: object) -> bool:
    return isinstance(key, str) and key in ENGINE_KEYS
