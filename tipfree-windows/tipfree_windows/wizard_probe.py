"""Connection wizard ("جادوی اتصال") network probe + recommendation.

3.2.7 fix: the quick-start wizard used to ask the user to pick an
engine blind — no network evidence at all, so its "recommendation"
was whatever happened to be saved before. The wizard now probes the
real bootstrap path of every free engine before suggesting one:

- TIP PoW: real TLS handshakes to Cloudflare clean-peer candidates
  (the same scan the engine itself runs, smaller wave);
- Tor+WebTunnel: real TLS + WebSocket-upgrade probes to bundled
  WebTunnel bridges (the same probe the Tor scan runs);
- Geph: real TLS handshakes to the broker front hosts the client
  itself races (gcore / bunny / cdn77 fronts).

The fastest proven path wins, with a small penalty per engine for
known session overhead (Tor circuits are slower than a raw bridge
handshake suggests). If nothing proves reachable, the honest
recommendation is Auto (the race re-proves everything at connect
time) — never a fabricated "best engine". Probers are injectable
for tests; production defaults do the real network work. A probe
is reachability evidence only: "connected" still requires the
coordinator's real-traffic + exit proof at connect time.
"""

from __future__ import annotations

import threading
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from typing import Callable

from . import helpers, scan

Progress = Callable[[str], None]

# Session-overhead penalty applied to the raw probe latency when
# ranking: a Tor bridge handshake does not include circuit build,
# a Geph front handshake does not include broker/session setup.
_PENALTY = {"pow": 1.0, "geph": 1.2, "tor": 2.0}
GEPH_FRONTS = ("gcore.com", "fonts.bunny.net", "www.cdn77.com")


@dataclass(frozen=True)
class EngineProbe:
    key: str
    ok: bool
    ms: float = 0.0
    detail: str = ""

    @property
    def score(self) -> float:
        return self.ms * _PENALTY.get(self.key, 1.0)


def recommend(probes: list[EngineProbe]) -> str:
    """Fastest proven engine key, or "auto" when none proved."""
    proven = [p for p in probes if p.ok]
    if not proven:
        return "auto"
    return min(proven, key=lambda p: p.score).key


def probe_pow(progress: Progress | None = None,
              cancel: threading.Event | None = None,
              scanner=scan.scan_clean_peers) -> EngineProbe:
    try:
        result = scanner(progress=progress, cancel=cancel,
                         candidates=scan.default_candidates()[:12],
                         timeout=10.0, probe_timeout=2.0, label="wizard")
    except Exception as exc:  # probe failure is evidence, not a crash
        return EngineProbe("pow", False, detail=str(exc)[:120])
    if result.accepted:
        ms = min(item[1] for item in result.accepted)
        return EngineProbe(
            "pow", True, ms,
            f"clean peers {len(result.accepted)}/{result.checked}")
    return EngineProbe("pow", False,
                       detail=f"clean peers 0/{result.checked}")


def probe_tor(progress: Progress | None = None,
              cancel: threading.Event | None = None,
              bridges_loader=None,
              scanner=scan.scan_bridges) -> EngineProbe:
    if bridges_loader is None:
        def bridges_loader():
            path = helpers.find_helper("tor-bridges-webtunnel.txt")
            if path is None:
                return []
            return scan.parse_bridges(
                path.read_text(encoding="utf-8", errors="replace"))
    try:
        bridges = bridges_loader()
    except Exception as exc:
        return EngineProbe("tor", False, detail=str(exc)[:120])
    if not bridges:
        return EngineProbe("tor", False, detail="bridges not packaged")
    try:
        result = scanner(bridges, progress=progress, cancel=cancel,
                         max_probe=12, timeout=8.0)
    except Exception as exc:
        return EngineProbe("tor", False, detail=str(exc)[:120])
    if result.live:
        ms = min(item[1] for item in result.live)
        return EngineProbe(
            "tor", True, ms,
            f"bridges live {len(result.live)}/{result.checked}")
    return EngineProbe("tor", False,
                       detail=f"bridges live 0/{result.checked}")


def probe_geph(progress: Progress | None = None,
               cancel: threading.Event | None = None,
               prober=scan.tls_probe,
               fronts: tuple[str, ...] = GEPH_FRONTS) -> EngineProbe:
    best: float | None = None
    reached = 0
    for host in fronts:
        if cancel is not None and cancel.is_set():
            break
        try:
            ms = prober(host, host, 2.5)
        except Exception:
            ms = None
        if ms is not None:
            reached += 1
            best = ms if best is None else min(best, ms)
    if best is not None:
        return EngineProbe("geph", True, best,
                           f"broker fronts {reached}/{len(fronts)}")
    return EngineProbe("geph", False,
                       detail=f"broker fronts 0/{len(fronts)}")


def probe_all(progress: Progress | None = None,
              cancel: threading.Event | None = None,
              probers: dict | None = None) -> list[EngineProbe]:
    """Probe every engine in parallel; order pow/tor/geph."""
    probers = probers or {"pow": probe_pow, "tor": probe_tor,
                          "geph": probe_geph}
    keys = [k for k in ("pow", "tor", "geph") if k in probers]
    with ThreadPoolExecutor(max_workers=max(1, len(keys))) as pool:
        futures = {key: pool.submit(probers[key], progress, cancel)
                   for key in keys}
        results = []
        for key in keys:
            try:
                results.append(futures[key].result())
            except Exception as exc:  # a prober must never kill the wizard
                results.append(EngineProbe(key, False,
                                           detail=str(exc)[:120]))
    return results
