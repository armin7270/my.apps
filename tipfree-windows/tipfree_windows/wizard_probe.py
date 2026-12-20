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

from . import helpers, scan, xray_links

Progress = Callable[[str], None]

# Session-overhead penalty applied to the raw probe latency when
# ranking: a Tor bridge handshake does not include circuit build,
# a Geph front handshake does not include broker/session setup.
_PENALTY = {"direct": 0.9, "clean_ip": 0.95, "pow": 1.0,
            "xray": 1.1, "geph": 1.2, "tor": 2.0}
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
    # GameDNS is DNS-only; it never wins the wizard recommendation.
    proven = [p for p in probes if p.ok and p.key != "gamedns"]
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


def _probe_clean(key: str, progress=None, cancel=None,
                 scanner=scan.scan_clean_peers) -> EngineProbe:
    try:
        result = scanner(progress=progress, cancel=cancel,
                         candidates=scan.default_candidates()[:12],
                         timeout=10.0, probe_timeout=2.0, label="wizard")
    except Exception as exc:
        return EngineProbe(key, False, detail=str(exc)[:120])
    if result.accepted:
        ms = min(item[1] for item in result.accepted)
        return EngineProbe(key, True, ms,
                           f"clean peers {len(result.accepted)}/"
                           f"{result.checked}")
    return EngineProbe(key, False,
                       detail=f"clean peers 0/{result.checked}")


def probe_direct(progress=None, cancel=None, **kw) -> EngineProbe:
    return _probe_clean("direct", progress, cancel, **kw)


def probe_clean_ip(progress=None, cancel=None, **kw) -> EngineProbe:
    return _probe_clean("clean_ip", progress, cancel, **kw)


def probe_xray(progress=None, cancel=None, fetcher=None,
               ranker=None) -> EngineProbe:
    fetcher = fetcher or xray_links.fetch_auto_links
    ranker = ranker or xray_links.rank_links
    try:
        links = fetcher(progress=progress)
        if not links:
            return EngineProbe("xray", False,
                               detail="auto config feed empty")
        ranked = ranker(links, limit=24, progress=progress)
    except Exception as exc:
        return EngineProbe("xray", False, detail=str(exc)[:120])
    if ranked:
        return EngineProbe("xray", True, ranked[0].ms or 0.0,
                           f"configs reachable {len(ranked)}, "
                           f"best {ranked[0].label}")
    return EngineProbe("xray", False,
                       detail=f"configs 0 reachable of {len(links)}")


def probe_gamedns(progress=None, cancel=None, racer=scan.race_dns
                  ) -> EngineProbe:
    try:
        ranked = racer(list(scan.DEFAULT_DNS_SERVERS),
                       progress=progress, cancel=cancel)
    except Exception as exc:
        return EngineProbe("gamedns", False, detail=str(exc)[:120])
    if ranked and ranked[0].median_ms is not None:
        return EngineProbe("gamedns", True, ranked[0].median_ms,
                           f"resolver {ranked[0].server.name} "
                           f"{ranked[0].server.ip}")
    return EngineProbe("gamedns", False, detail="no resolver answered")


def probe_all(progress: Progress | None = None,
              cancel: threading.Event | None = None,
              probers: dict | None = None) -> list[EngineProbe]:
    """Probe every engine in parallel (GameDNS shown, never wins)."""
    probers = probers or {"xray": probe_xray, "direct": probe_direct,
                          "pow": probe_pow, "tor": probe_tor,
                          "geph": probe_geph,
                          "clean_ip": probe_clean_ip,
                          "gamedns": probe_gamedns}
    keys = [k for k in ("xray", "direct", "pow", "tor", "geph",
                        "clean_ip", "gamedns") if k in probers]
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


def detect_operator_dpi(progress: Progress | None = None,
                        fetcher=None, plain_prober=None,
                        fragment_prober=None, ech_fetcher=None) -> dict:
    """Operator (ASN/org) + DPI behaviour for the magic wizard.

    Plain ClientHello vs fragmented ClientHello vs ECH availability
    decides the recommendation (Irancell/IP-style vs MCI/SNI-style),
    exactly the upstream wizard idea, with injectable probers.
    """
    from . import advanced
    progress = progress or (lambda _m: None)
    info = {}
    try:
        info = (fetcher or advanced.fetch_public_ip)()
    except Exception as exc:
        progress(f"operator detect failed: {exc}")
    carrier = advanced.operator_from_asn(
        info.get("org", ""), info.get("asn", "")) if info else "other"
    plain = plain_prober or (lambda: scan.tls_probe(
        "chatgpt.com", "chatgpt.com", 2.5))
    fragment = fragment_prober or plain
    try:
        plain_ok = plain() is not None
    except Exception:
        plain_ok = False
    try:
        fragment_ok = fragment() is not None
    except Exception:
        fragment_ok = False
    ech_ok = False
    try:
        ech_ok = bool((ech_fetcher or advanced.fetch_ech_config)(
            "chatgpt.com"))
    except Exception:
        ech_ok = False
    dpi = advanced.dpi_classify(fragment_ok, plain_ok, ech_ok)
    result = {"carrier": carrier, "public_ip": info, "dpi": dpi,
              "plain_ok": plain_ok, "fragment_ok": fragment_ok,
              "ech_ok": ech_ok}
    progress(f"wizard operator={carrier} dpi={dpi}")
    return result
