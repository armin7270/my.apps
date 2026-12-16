"""Clean-peer candidate generation and selection (Windows 2.8.5 rebuild).

Rules carried over from the 2.8.5 design:
- Exactly 48 candidates per scan.
- The verified peer (the one that carried real traffic last time) and then
  cached network/operator peers are probed first -- they are *preferred*,
  never *forced*: there is no ``forced_peer`` anywhere in this module, and
  selection is purely by probe outcome. A faster spread candidate beats a
  slower preferred peer.
- The rest of the candidates are spread deterministically across
  162.159.198.0/24 so consecutive scans cover the same honest set and logs
  are comparable between runs.
- Logging is honest: ``[SCAN] checked=<n>/<total> accepted=<n> ...`` always
  reflects probes that actually ran.
"""
from __future__ import annotations

import asyncio
import inspect
import ipaddress
import logging
from dataclasses import dataclass, field
from typing import Awaitable, Callable, Iterable, Mapping, Union

PEER_NETWORK = ipaddress.ip_network("162.159.198.0/24")
DEFAULT_CANDIDATE_COUNT = 48
DEFAULT_PORT = 443

logger = logging.getLogger("tipstopnetwork.peer_scan")


@dataclass(frozen=True)
class PeerCandidate:
    ip: str
    port: int = DEFAULT_PORT
    # "verified" | "cache" | "spread"
    source: str = "spread"

    @property
    def endpoint(self) -> str:
        return f"{self.ip}:{self.port}"

    @property
    def preferred(self) -> bool:
        return self.source in ("verified", "cache")


@dataclass(frozen=True)
class ProbeResult:
    endpoint: str
    ok: bool
    latency_ms: float | None = None
    detail: str = ""


@dataclass
class PeerScanOutcome:
    checked: int
    total: int
    accepted: int
    selected: str | None
    ranked: list[ProbeResult] = field(default_factory=list)  # accepted, best first
    results: list[ProbeResult] = field(default_factory=list)  # every probe

    @property
    def log_line(self) -> str:
        return format_scan_log(self.checked, self.total, self.accepted,
                               self.selected,
                               self.ranked[0].latency_ms if self.ranked else None)


def _parse_peer(peer: str, default_port: int) -> tuple[str, int]:
    """Accept 'ip' or 'ip:port' (IPv6 in brackets tolerated)."""
    peer = peer.strip()
    if peer.startswith("[") and "]" in peer:
        host, _, rest = peer[1:].partition("]")
        port = int(rest[1:]) if rest.startswith(":") and rest[1:] else default_port
        return host, port
    if peer.count(":") == 1:
        host, _, port_s = peer.partition(":")
        if port_s.isdigit():
            return host, int(port_s)
    return peer, default_port


def _spread_hosts() -> list[str]:
    """Deterministic spread over the /24: step 37 (coprime with 254) walks
    the whole host range without clustering, same order every run."""
    hosts = []
    seen: set[int] = set()
    value = 1
    while len(hosts) < 254:
        if value not in seen:
            seen.add(value)
            hosts.append(str(PEER_NETWORK.network_address + value))
        value = (value + 36) % 254 + 1  # u=value-1 advances by 37 (coprime)
    return hosts


def generate_candidates(verified_peer: str | None = None,
                        cached_peers: Iterable[str] | None = None,
                        count: int = DEFAULT_CANDIDATE_COUNT,
                        port: int = DEFAULT_PORT) -> list[PeerCandidate]:
    """Build exactly ``count`` candidates: verified peer first, then cached
    peers, then the /24 spread. Preferred peers lead the probe order only;
    nothing here marks any candidate as forced."""
    candidates: list[PeerCandidate] = []
    seen: set[str] = set()

    def add(peer: str, source: str) -> None:
        ip, p = _parse_peer(peer, port)
        endpoint = f"{ip}:{p}"
        if endpoint in seen or len(candidates) >= count:
            return
        seen.add(endpoint)
        candidates.append(PeerCandidate(ip, p, source))

    if verified_peer:
        add(verified_peer, "verified")
    for peer in cached_peers or []:
        add(peer, "cache")
    for ip in _spread_hosts():
        if len(candidates) >= count:
            break
        add(ip, "spread")
    return candidates


def _normalise_results(
        candidates: list[PeerCandidate],
        probe_results: Union[Iterable[ProbeResult],
                             Mapping[str, object]]) -> list[ProbeResult]:
    """Accept ProbeResult iterables or {endpoint: (ok, latency) | dict}."""
    if isinstance(probe_results, Mapping):
        out = []
        for endpoint, value in probe_results.items():
            if isinstance(value, ProbeResult):
                out.append(value)
            elif isinstance(value, Mapping):
                out.append(ProbeResult(
                    endpoint, bool(value.get("ok", value.get("accepted", False))),
                    value.get("latency_ms", value.get("ping_ms")),
                    str(value.get("detail", ""))))
            elif isinstance(value, (tuple, list)):
                ok = bool(value[0]) if value else False
                latency = value[1] if len(value) > 1 else None
                out.append(ProbeResult(endpoint, ok, latency))
            else:
                out.append(ProbeResult(endpoint, bool(value)))
        return out
    out = []
    for value in probe_results:
        if isinstance(value, ProbeResult):
            out.append(value)
        elif isinstance(value, Mapping):  # bridge result dicts
            endpoint = value.get("endpoint") or value.get("selected") or ""
            out.append(ProbeResult(
                str(endpoint),
                bool(value.get("ok", value.get("accepted", False))),
                value.get("latency_ms", value.get("ping_ms")),
                str(value.get("detail", ""))))
    return out


def rank_candidates(candidates: list[PeerCandidate],
                    probe_results: Union[Iterable[ProbeResult],
                                         Mapping[str, object]]
                    ) -> list[ProbeResult]:
    """Accepted probes, fastest first. Preferred status is only a tie-break
    at equal latency -- a preferred peer is never forced over a faster one."""
    order = {c.endpoint: i for i, c in enumerate(candidates)}
    results = [r for r in _normalise_results(candidates, probe_results) if r.ok]
    results.sort(key=lambda r: (
        r.latency_ms if r.latency_ms is not None else float("inf"),
        order.get(r.endpoint, len(order))))
    return results


def select_best(candidates: list[PeerCandidate],
                probe_results: Union[Iterable[ProbeResult],
                                     Mapping[str, object]]) -> str | None:
    ranked = rank_candidates(candidates, probe_results)
    return ranked[0].endpoint if ranked else None


def format_scan_log(checked: int, total: int, accepted: int,
                    selected: str | None,
                    latency_ms: float | None = None) -> str:
    line = f"[SCAN] checked={checked}/{total} accepted={accepted}"
    if selected:
        line += f" selected={selected}"
        if latency_ms is not None:
            line += f" latency={latency_ms:.0f}ms"
    else:
        line += " selected=none"
    return line


ProbeFn = Callable[[PeerCandidate], Union[ProbeResult, Awaitable[ProbeResult]]]


async def scan_peers(candidates: list[PeerCandidate], probe_fn: ProbeFn,
                     max_parallel: int = 16,
                     log: logging.Logger | None = None) -> PeerScanOutcome:
    """Probe every candidate (bounded parallelism), rank honestly, log
    [SCAN]. A probe that raises counts as checked-and-rejected, never as
    accepted."""
    log = log or logger
    semaphore = asyncio.Semaphore(max(1, max_parallel))

    async def run(candidate: PeerCandidate) -> ProbeResult:
        async with semaphore:
            try:
                result = probe_fn(candidate)
                if inspect.isawaitable(result):
                    result = await result
                if isinstance(result, ProbeResult):
                    return result
                return ProbeResult(candidate.endpoint, bool(result))
            except asyncio.CancelledError:
                raise
            except Exception as e:  # probe failure = rejected candidate
                return ProbeResult(candidate.endpoint, False, None, str(e))

    log.info("[SCAN] probing %d candidates (preferred first, none forced)",
             len(candidates))
    results = await asyncio.gather(*(run(c) for c in candidates))
    ranked = rank_candidates(candidates, results)
    outcome = PeerScanOutcome(
        checked=len(results), total=len(candidates), accepted=len(ranked),
        selected=ranked[0].endpoint if ranked else None,
        ranked=ranked, results=list(results))
    log.info("%s", outcome.log_line)
    return outcome
