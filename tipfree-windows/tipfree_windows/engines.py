"""Engine registry — only TipFree's own free engines.

Hard rule (Armin): Xray, TIP SNI / Pattern SNI spoofing, user configs,
subscriptions and paid/panel engines never come back into TipFree.
The registry is the single source the UI switch, Auto and the future
coordinators (branch 6) read from, so a removed engine cannot sneak
back through a stray UI tile.
"""

from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class Engine:
    key: str
    label_fa: str
    label_en: str
    color: str  # identity color (TipsTopNetwork UI skill)
    # Healthy native cores/helpers from the current Windows build that
    # branch 6 will drive through coordinators. Paths are repo-relative
    # references, not copies.
    core_ref: str


ENGINES: tuple[Engine, ...] = (
    Engine("auto", "خودکار", "Auto", "#2196F3", "orchestrator over the engines below"),
    Engine("direct", "TIP Direct", "TIP Direct", "#64B5F6",
           "tipstopnetwork-redesign/windows/runner/direct_engine.cpp"),
    Engine("pow", "TIP PoW", "TIP PoW", "#4FC3F7",
           "tipstopnetwork-redesign/windows/runner/pow_engine.cpp"),
    Engine("tor", "Tor", "Tor", "#90CAF9",
           "tipstopnetwork-redesign/windows/runner/tor_engine.cpp"),
    Engine("geph", "Geph", "Geph", "#29B6F6",
           "tipstopnetwork-redesign/windows/runner/geph_engine.cpp"),
    Engine("clean_ip", "Clean IP", "Clean IP", "#22D3EE",
           "tipstopnetwork-redesign/windows/runner/clean_ip_engine.h"),
    Engine("gamedns", "GameDNS", "GameDNS", "#38BDF8",
           "tipstopnetwork-redesign/lib/core (GameDNS resolver)"),
)

ENGINE_KEYS: tuple[str, ...] = tuple(e.key for e in ENGINES)

# Names that must never appear as TipFree engines again.
FORBIDDEN_ENGINE_KEYS = frozenset(
    {"xray", "sni", "pattern", "panel", "ssh", "subscription", "config"}
)


def get_engine(key: str) -> Engine:
    for e in ENGINES:
        if e.key == key:
            return e
    raise KeyError(f"unknown TipFree engine: {key!r}")


def is_valid_engine(key: object) -> bool:
    return isinstance(key, str) and key in ENGINE_KEYS
