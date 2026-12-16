"""Engine adapters behind the unified connection contract.

Every engine talks to its native core through one narrow bridge:

    await bridge.call(method, params) -> dict

The bridge (Dart/platform side in the real app, FakeBridge in tests) returns
a dict; ``{"ok": False, "error_code": ..., "error": ...}`` is a failure.
Adapters translate bridge results into the orchestrator contract
(scan/start/probe_traffic/prove_exit/start_tun/stop) and never bypass a phase:

- scan is always real and visible, for every engine, on every network;
- "connected" requires a real request through the tunnel (probe_traffic);
- exit country is proven only through THIS engine's own SOCKS endpoint --
  the endpoint returned by its own start() is the only one ever passed to
  prove_exit, never another engine's;
- an unverifiable exit ("T1"/None) is returned as-is so the orchestrator can
  retry on a new circuit, and is never silently accepted for a lock;
- stop() is idempotent and best-effort.
"""
from __future__ import annotations

import asyncio
import base64
import logging
from dataclasses import dataclass, field
from typing import Protocol, runtime_checkable
from urllib.parse import parse_qsl, unquote, urlparse

from orchestrator import EngineAdapter, ExitProof, ScanResult, dedupe_bridges
from peer_scan import (PeerCandidate, ProbeResult, generate_candidates,
                       rank_candidates, scan_peers)

logger = logging.getLogger("tipstopnetwork.engines")


@runtime_checkable
class NativeBridge(Protocol):
    """Async call into the native engine core. One method namespace per
    engine, e.g. "uac_direct.scan", "tor_webtunnel.new_circuit"."""

    async def call(self, method: str, params: dict) -> dict: ...


class EngineError(Exception):
    """Adapter failure with a stable machine-readable code."""

    SCAN_EMPTY = "scan_empty"
    START_FAILED = "start_failed"
    TRAFFIC_FAILED = "traffic_failed"
    EXIT_UNVERIFIABLE = "exit_unverifiable"
    EXIT_MISMATCH = "exit_mismatch"
    TUN_FAILED = "tun_failed"
    CANCELLED = "cancelled"
    NOT_CONFIGURED = "not_configured"
    UNSUPPORTED_COUNTRY = "unsupported_country"
    TIMEOUT = "timeout"

    CODES = frozenset({SCAN_EMPTY, START_FAILED, TRAFFIC_FAILED,
                       EXIT_UNVERIFIABLE, EXIT_MISMATCH, TUN_FAILED,
                       CANCELLED, NOT_CONFIGURED, UNSUPPORTED_COUNTRY,
                       TIMEOUT})

    def __init__(self, code: str, message: str = "", detail: str = ""):
        self.code = code
        self.detail = detail
        super().__init__(message or code)


@dataclass
class PhaseTimeouts:
    scan: float = 60.0
    start: float = 30.0
    traffic: float = 20.0
    exit: float = 20.0
    tun: float = 20.0
    stop: float = 10.0


def _candidate_id(candidate) -> str:
    if isinstance(candidate, str):
        return candidate
    if isinstance(candidate, dict):
        for key in ("id", "name", "endpoint"):
            if candidate.get(key):
                return str(candidate[key])
        host, port = candidate.get("host"), candidate.get("port")
        if host:
            return f"{host}:{port}" if port else str(host)
    return str(candidate)


def _candidate_country(candidate) -> str | None:
    if isinstance(candidate, dict):
        country = candidate.get("country") or candidate.get("exit_country")
        return str(country).upper() if country else None
    return None


class BaseNativeAdapter(EngineAdapter):
    """Shared bridge plumbing: per-phase timeouts, error translation,
    own-endpoint exit proof, idempotent stop."""

    name = "engine"

    def __init__(self, bridge: NativeBridge, config: dict | None = None,
                 timeouts: PhaseTimeouts | None = None,
                 max_parallel: int = 16):
        self.bridge = bridge
        self.config = dict(config or {})
        self.timeouts = timeouts or PhaseTimeouts()
        self.max_parallel = max(1, max_parallel)
        self.lock: str | None = None
        self.socks_endpoint: str | None = None
        self._started = False
        self._tun_started = False
        self._stopped = True  # nothing to stop until start() succeeds
        self._last_ranked: list[str] = []

    # -- bridge ----------------------------------------------------------
    async def _call(self, method: str, params: dict | None = None,
                    timeout: float | None = None,
                    error_code: str = EngineError.START_FAILED) -> dict:
        try:
            result = await asyncio.wait_for(
                self.bridge.call(method, dict(params or {})),
                timeout=timeout if timeout is not None else self.timeouts.start)
        except asyncio.TimeoutError:
            raise EngineError(EngineError.TIMEOUT,
                              f"{method} timed out") from None
        # CancelledError propagates untouched: the orchestrator race relies
        # on it to stop losing engines.
        if not isinstance(result, dict):
            raise EngineError(error_code, f"{method} returned non-dict result")
        if result.get("ok") is False or result.get("error"):
            code = result.get("error_code") or error_code
            if code not in EngineError.CODES:
                code = error_code
            raise EngineError(code, str(result.get("error") or code),
                              detail=str(result.get("detail", "")))
        return result

    def _method(self, action: str) -> str:
        return f"{self.name}.{action}"

    # -- contract phases ---------------------------------------------------
    async def scan(self, lock: str | None) -> ScanResult:
        self.lock = lock
        result = await self._call(
            self._method("scan"),
            {"lock": lock, "config": self.config},
            timeout=self.timeouts.scan, error_code=EngineError.SCAN_EMPTY)
        return self._scan_result(result)

    def _scan_result(self, result: dict, total_fallback: int = 0) -> ScanResult:
        selected = result.get("selected")
        accepted = int(result.get("accepted", 1 if selected else 0))
        return ScanResult(
            checked=int(result.get("checked", total_fallback)),
            total=int(result.get("total", total_fallback)),
            accepted=accepted,
            selected=str(selected) if selected else None)

    async def start(self, scan: ScanResult) -> None:
        if scan.accepted == 0 or not scan.selected:
            raise EngineError(EngineError.SCAN_EMPTY,
                              f"{self.name}: no clean candidate to start")
        result = await self._call(
            self._method("start"),
            {"selected": scan.selected, "lock": self.lock,
             "config": self.config, **self._start_params(scan)},
            timeout=self.timeouts.start, error_code=EngineError.START_FAILED)
        # The engine's OWN socks endpoint: the only path exit proof may use.
        self.socks_endpoint = (result.get("socks_endpoint")
                               or result.get("socks")
                               or result.get("endpoint"))
        self._started = True
        self._stopped = False
        self._on_started()

    def _start_params(self, scan: ScanResult) -> dict:
        return {}

    def _on_started(self) -> None:
        pass

    async def probe_traffic(self) -> int:
        """Real request through this engine's tunnel; returns ping ms.
        No ping in the response means no proof -- that is a failure."""
        result = await self._call(
            self._method("probe_traffic"),
            {"socks_endpoint": self.socks_endpoint},
            timeout=self.timeouts.traffic,
            error_code=EngineError.TRAFFIC_FAILED)
        ping = result.get("ping_ms", result.get("latency_ms"))
        if ping is None:
            raise EngineError(EngineError.TRAFFIC_FAILED,
                              f"{self.name}: traffic probe returned no ping")
        return int(ping)

    async def prove_exit(self, lock: str | None = None) -> ExitProof:
        """Prove exit IP/country through this engine's own SOCKS endpoint
        only. Without a lock, an unverifiable/mismatching proof is returned
        for the orchestrator to judge (and retry); with an explicit lock it
        raises exit_unverifiable / exit_mismatch."""
        if not self.socks_endpoint:
            proof = ExitProof(None, None)
            if lock:
                raise EngineError(
                    EngineError.EXIT_UNVERIFIABLE,
                    f"{self.name}: no own socks endpoint to prove exit through")
            return proof
        try:
            result = await self._call(
                self._method("prove_exit"),
                {"socks_endpoint": self.socks_endpoint},
                timeout=self.timeouts.exit,
                error_code=EngineError.EXIT_UNVERIFIABLE)
        except EngineError as e:
            if e.code == EngineError.EXIT_UNVERIFIABLE and not lock:
                return ExitProof(None, "T1")
            raise
        country = result.get("country") or result.get("exit_country")
        proof = ExitProof(result.get("ip") or result.get("exit_ip"),
                          str(country).upper() if country else None)
        if lock:
            if not proof.country or proof.country == "T1":
                raise EngineError(EngineError.EXIT_UNVERIFIABLE,
                                  f"{self.name}: exit country unverifiable")
            if proof.country != lock:
                raise EngineError(
                    EngineError.EXIT_MISMATCH,
                    f"{self.name}: exit {proof.country} != {lock}")
        return proof

    async def start_tun(self) -> None:
        await self._call(self._method("start_tun"),
                         {"socks_endpoint": self.socks_endpoint},
                         timeout=self.timeouts.tun,
                         error_code=EngineError.TUN_FAILED)
        self._tun_started = True

    async def stop(self) -> None:
        """Idempotent, best-effort: repeated calls hit the bridge once per
        lifecycle, and a failing stop never masks the real outcome."""
        if self._stopped:
            return
        self._stopped = True
        self._started = False
        self._tun_started = False
        try:
            await self._call(self._method("stop"), {},
                             timeout=self.timeouts.stop,
                             error_code=EngineError.CANCELLED)
        except asyncio.CancelledError:
            raise
        except Exception as e:
            logger.warning("%s stop failed (ignored): %s", self.name, e)

    # -- helpers -----------------------------------------------------------
    def _check_lock_deliverable(self, lock: str | None) -> None:
        if (lock and self.deliverable_countries is not None
                and lock not in self.deliverable_countries):
            raise EngineError(EngineError.UNSUPPORTED_COUNTRY,
                              f"{self.name} cannot deliver {lock}")

    async def _scan_candidates_parallel(self, candidates: list,
                                        lock: str | None) -> ScanResult:
        """Probe candidates concurrently through the bridge; fastest
        accepted wins. A candidate whose probe errors counts as checked
        and rejected."""
        semaphore = asyncio.Semaphore(self.max_parallel)

        async def probe(candidate) -> ProbeResult:
            endpoint = _candidate_id(candidate)
            async with semaphore:
                try:
                    result = await self._call(
                        self._method("scan"),
                        {"candidate": candidate, "lock": lock},
                        timeout=self.timeouts.scan,
                        error_code=EngineError.SCAN_EMPTY)
                except asyncio.CancelledError:
                    raise
                except EngineError as e:
                    if e.code == EngineError.TIMEOUT:
                        raise
                    return ProbeResult(endpoint, False, None, str(e))
            ok = bool(result.get("ok", result.get("accepted", True)))
            latency = result.get("latency_ms", result.get("ping_ms"))
            return ProbeResult(endpoint, ok,
                               float(latency) if latency is not None else None)

        async def run_all() -> list[ProbeResult]:
            return await asyncio.gather(*(probe(c) for c in candidates))

        try:
            results = await asyncio.wait_for(run_all(),
                                             timeout=self.timeouts.scan)
        except asyncio.TimeoutError:
            raise EngineError(EngineError.TIMEOUT,
                              f"{self.name} scan timed out") from None
        peers = [PeerCandidate(_candidate_id(c), source="spread")
                 for c in candidates]
        ranked = rank_candidates(peers, results)
        self._last_ranked = [r.endpoint for r in ranked]
        return ScanResult(checked=len(results), total=len(candidates),
                          accepted=len(ranked),
                          selected=ranked[0].endpoint if ranked else None)

    @staticmethod
    def _filter_by_lock(candidates: list, lock: str | None) -> list:
        """With a lock, only candidates known to exit in that country are
        scanned; unknown-country candidates cannot honestly promise it."""
        if not lock:
            return list(candidates)
        return [c for c in candidates if _candidate_country(c) == lock]


class DirectAdapter(BaseNativeAdapter):
    """TIP Direct (WARP): exit country is decided by the network, so a lock
    can only be honoured from a remembered proof or a live exit check --
    never promised up front. Pre-scan: 48 candidates from 162.159.198.0/24,
    verified/cached peer first but never forced."""

    name = "uac_direct"
    network_decided_exit = True

    def __init__(self, bridge: NativeBridge, verified_peer: str | None = None,
                 cached_peers: list[str] | None = None, probe_fn=None,
                 **kwargs):
        super().__init__(bridge, **kwargs)
        self.verified_peer = verified_peer
        self.cached_peers = list(cached_peers or [])
        self.probe_fn = probe_fn  # optional local prober instead of bridge

    async def scan(self, lock: str | None) -> ScanResult:
        self.lock = lock
        candidates = generate_candidates(self.verified_peer, self.cached_peers)
        if self.probe_fn is not None:
            outcome = await scan_peers(candidates, self.probe_fn,
                                       max_parallel=self.max_parallel)
            return ScanResult(outcome.checked, outcome.total,
                              outcome.accepted, outcome.selected)
        result = await self._call(
            self._method("scan"),
            {"lock": lock,
             "candidates": [c.endpoint for c in candidates],
             "preferred_peer": candidates[0].endpoint
             if candidates and candidates[0].preferred else None,
             # deliberately no "forced_peer": preferred is probed first,
             # selection is by probe outcome only.
             },
            timeout=self.timeouts.scan, error_code=EngineError.SCAN_EMPTY)
        if "results" in result:  # per-candidate probe results: rank here
            ranked = rank_candidates(candidates, result["results"])
            return ScanResult(
                checked=int(result.get("checked", len(candidates))),
                total=int(result.get("total", len(candidates))),
                accepted=len(ranked),
                selected=ranked[0].endpoint if ranked else None)
        scan = self._scan_result(result, total_fallback=len(candidates))
        if scan.selected and scan.selected not in {c.endpoint for c in candidates}:
            raise EngineError(
                EngineError.SCAN_EMPTY,
                f"direct selected {scan.selected} outside scanned candidates")
        return scan


class XrayAdapter(BaseNativeAdapter):
    """Xray configs: candidates filtered by country lock, scanned in
    parallel, fastest accepted wins."""

    name = "xray"

    def __init__(self, bridge: NativeBridge, configs: list | None = None,
                 **kwargs):
        super().__init__(bridge, **kwargs)
        self.configs = list(configs or [])
        labelled = [_candidate_country(c) for c in self.configs]
        # Only claim deliverable countries when every config is labelled.
        self.deliverable_countries = (
            set(labelled) if labelled and all(labelled) else None)

    async def scan(self, lock: str | None) -> ScanResult:
        self.lock = lock
        if not self.configs:
            raise EngineError(EngineError.NOT_CONFIGURED,
                              "xray: no configs configured")
        self._check_lock_deliverable(lock)
        candidates = self._filter_by_lock(self.configs, lock)
        if not candidates:
            raise EngineError(EngineError.UNSUPPORTED_COUNTRY,
                              f"xray: no config exits in {lock}")
        return await self._scan_candidates_parallel(candidates, lock)


class PowAdapter(BaseNativeAdapter):
    """TIP PoW (Psiphon): honest deliverable-country set; preferred peer is
    probed first, never forced."""

    name = "uac_pow"

    def __init__(self, bridge: NativeBridge,
                 deliverable_countries: set[str] | None = None,
                 preferred_peer: str | None = None, **kwargs):
        super().__init__(bridge, **kwargs)
        self.deliverable_countries = (
            {c.upper() for c in deliverable_countries}
            if deliverable_countries else None)
        self.preferred_peer = preferred_peer

    async def scan(self, lock: str | None) -> ScanResult:
        self.lock = lock
        self._check_lock_deliverable(lock)
        result = await self._call(
            self._method("scan"),
            {"lock": lock, "preferred_peer": self.preferred_peer},
            # no "forced_peer" key, ever
            timeout=self.timeouts.scan, error_code=EngineError.SCAN_EMPTY)
        return self._scan_result(result)


class TorAdapter(BaseNativeAdapter):
    """Tor + WebTunnel bridges: deduped by address (last fingerprint wins),
    scanned in batches, ExitNodes pinned strict when locked, and a fresh
    circuit is requested between exit-proof retries."""

    name = "tor_webtunnel"

    def __init__(self, bridge: NativeBridge, bridges: list[str] | None = None,
                 batch_size: int = 16, **kwargs):
        super().__init__(bridge, **kwargs)
        self.bridges = dedupe_bridges(list(bridges or []))
        self.batch_size = max(1, batch_size)
        self._exit_attempts = 0

    async def scan(self, lock: str | None) -> ScanResult:
        self.lock = lock
        if not self.bridges:
            raise EngineError(EngineError.NOT_CONFIGURED,
                              "tor: no WebTunnel bridges configured")
        checked = accepted = 0
        selected = None
        for i in range(0, len(self.bridges), self.batch_size):
            batch = self.bridges[i:i + self.batch_size]
            result = await self._call(
                self._method("scan"),
                {"lock": lock, "bridges": batch},
                timeout=self.timeouts.scan,
                error_code=EngineError.SCAN_EMPTY)
            checked += int(result.get("checked", len(batch)))
            accepted += int(result.get("accepted", 0))
            if selected is None and result.get("selected"):
                selected = str(result["selected"])
        return ScanResult(checked=checked, total=len(self.bridges),
                          accepted=accepted, selected=selected)

    def _start_params(self, scan: ScanResult) -> dict:
        params = {"bridges": self.bridges}
        if self.lock:
            params["exit_nodes"] = "{" + self.lock + "}"
            params["strict_nodes"] = True
        else:
            params["exit_nodes"] = None
            params["strict_nodes"] = False
        return params

    def _on_started(self) -> None:
        self._exit_attempts = 0

    async def prove_exit(self, lock: str | None = None) -> ExitProof:
        if self._exit_attempts > 0:
            # Retry only on a genuinely new circuit, never re-ask the same
            # exit and hope the answer changes.
            await self._call(self._method("new_circuit"), {},
                             timeout=self.timeouts.exit,
                             error_code=EngineError.EXIT_UNVERIFIABLE)
        self._exit_attempts += 1
        return await super().prove_exit(lock)


class GephAdapter(BaseNativeAdapter):
    name = "geph"

    def __init__(self, bridge: NativeBridge,
                 deliverable_countries: set[str] | None = None,
                 exit_country: str | None = None, **kwargs):
        super().__init__(bridge, **kwargs)
        self.deliverable_countries = (
            {c.upper() for c in deliverable_countries}
            if deliverable_countries else None)
        self.exit_country = exit_country.upper() if exit_country else None
        if self.exit_country:
            self.config.setdefault("exit_country", self.exit_country)

    async def scan(self, lock: str | None) -> ScanResult:
        self.lock = lock
        self._check_lock_deliverable(lock)
        if lock and self.exit_country and self.exit_country != lock:
            raise EngineError(EngineError.UNSUPPORTED_COUNTRY,
                              f"geph exit {self.exit_country} != {lock}")
        return await super().scan(lock)


class PanelAdapter(BaseNativeAdapter):
    """TIP Panel: configs loaded from the user's own free panel, scanned in
    parallel like Xray, filtered by lock when countries are known."""

    name = "tip_panel"

    def __init__(self, bridge: NativeBridge, configs: list | None = None,
                 **kwargs):
        super().__init__(bridge, **kwargs)
        self.configs = list(configs or [])

    async def scan(self, lock: str | None) -> ScanResult:
        self.lock = lock
        if not self.configs:
            raise EngineError(EngineError.NOT_CONFIGURED,
                              "panel: no configs loaded (set panel address)")
        candidates = self._filter_by_lock(self.configs, lock)
        if lock and not candidates and any(
                _candidate_country(c) for c in self.configs):
            raise EngineError(EngineError.UNSUPPORTED_COUNTRY,
                              f"panel: no config exits in {lock}")
        return await self._scan_candidates_parallel(
            candidates or self.configs, lock)


class SshAdapter(BaseNativeAdapter):
    """TIP SSH: exactly one endpoint, scanned honestly as 1/1 -- no fake
    candidate counts. Traffic probe is a real request through the tunnel."""

    name = "tip_ssh"

    def __init__(self, bridge: NativeBridge, host: str | None = None,
                 port: int = 22, username: str | None = None, **kwargs):
        super().__init__(bridge, **kwargs)
        self.host = host
        self.port = port
        if username:
            self.config.setdefault("username", username)

    @property
    def endpoint(self) -> str | None:
        return f"{self.host}:{self.port}" if self.host else None

    async def scan(self, lock: str | None) -> ScanResult:
        self.lock = lock
        if not self.host:
            raise EngineError(EngineError.NOT_CONFIGURED,
                              "ssh: no host configured")
        result = await self._call(
            self._method("scan"),
            {"lock": lock, "candidate": self.endpoint},
            timeout=self.timeouts.scan, error_code=EngineError.SCAN_EMPTY)
        ok = bool(result.get("ok", result.get("accepted", True)))
        return ScanResult(checked=1, total=1, accepted=1 if ok else 0,
                          selected=self.endpoint if ok else None)


class CleanIpScanner:
    """Clean-IP scan layer (not an engine): probes candidates in parallel
    and ranks them; engines consume the ranked list. Counts are honest."""

    name = "clean_ip"

    def __init__(self, bridge: NativeBridge | None = None, probe_fn=None,
                 timeouts: PhaseTimeouts | None = None,
                 max_parallel: int = 16):
        self.bridge = bridge
        self.probe_fn = probe_fn
        self.timeouts = timeouts or PhaseTimeouts()
        self.max_parallel = max(1, max_parallel)
        self.ranked_endpoints: list[str] = []
        self.last_scan: ScanResult | None = None

    async def scan(self, candidates: list[str],
                   lock: str | None = None) -> ScanResult:
        peers = [PeerCandidate(c.rsplit(":", 1)[0],
                               int(c.rsplit(":", 1)[1])
                               if c.rsplit(":", 1)[-1].isdigit() else 443,
                               source="spread") if ":" in c
                 else PeerCandidate(c) for c in candidates]
        if self.probe_fn is not None:
            outcome = await scan_peers(peers, self.probe_fn,
                                       max_parallel=self.max_parallel)
            self.ranked_endpoints = [r.endpoint for r in outcome.ranked]
            self.last_scan = ScanResult(outcome.checked, outcome.total,
                                        outcome.accepted, outcome.selected)
            return self.last_scan
        if self.bridge is None:
            raise EngineError(EngineError.NOT_CONFIGURED,
                              "clean_ip: no bridge or probe function")
        helper = BaseNativeAdapter(self.bridge, timeouts=self.timeouts,
                                   max_parallel=self.max_parallel)
        helper.name = self.name
        scan = await helper._scan_candidates_parallel(list(candidates), lock)
        self.ranked_endpoints = list(getattr(helper, "_last_ranked", []))
        self.last_scan = scan
        return scan


class GameDnsAdapter(BaseNativeAdapter):
    """GameDNS: DNS servers scanned in parallel. DNS does not move the exit
    country, so the exit is network-decided and a lock is only honoured via
    remembered/live proof, exactly like Direct."""

    name = "game_dns"
    network_decided_exit = True

    def __init__(self, bridge: NativeBridge,
                 dns_servers: list[str] | None = None, **kwargs):
        super().__init__(bridge, **kwargs)
        self.dns_servers = list(dns_servers or [])

    async def scan(self, lock: str | None) -> ScanResult:
        self.lock = lock
        if not self.dns_servers:
            raise EngineError(EngineError.NOT_CONFIGURED,
                              "game_dns: no DNS servers configured")
        return await self._scan_candidates_parallel(self.dns_servers, lock)


@dataclass
class SubscriptionConfig:
    protocol: str  # vless | trojan | shadowsocks
    name: str
    host: str
    port: int
    credential: str  # uuid (vless) / password (trojan, ss)
    method: str | None = None  # shadowsocks cipher
    params: dict = field(default_factory=dict)
    raw: str = ""

    def to_candidate(self, country: str | None = None) -> dict:
        """Shape XrayAdapter/PanelAdapter consume. Country is never guessed
        from the display name."""
        return {"id": self.name or f"{self.host}:{self.port}",
                "protocol": self.protocol, "host": self.host,
                "port": self.port, "country": country,
                "credential": self.credential, "method": self.method,
                "params": dict(self.params)}


class SubscriptionParser:
    """Independent parser for vless://, trojan:// and ss:// share links,
    including whole-subscription base64 blobs. Invalid lines are skipped,
    never guessed at."""

    @staticmethod
    def parse(text: str) -> list[SubscriptionConfig]:
        lines = [ln.strip() for ln in (text or "").splitlines() if ln.strip()]
        if lines and not any("://" in ln for ln in lines):
            decoded = SubscriptionParser._b64decode("".join(lines))
            if decoded:
                lines = [ln.strip() for ln in decoded.splitlines() if ln.strip()]
        configs = []
        for line in lines:
            config = SubscriptionParser._parse_line(line)
            if config is not None:
                configs.append(config)
        return configs

    @staticmethod
    def _b64decode(value: str) -> str | None:
        value = value.strip().replace("-", "+").replace("_", "/")
        value += "=" * (-len(value) % 4)
        try:
            return base64.b64decode(value, validate=False).decode(
                "utf-8", errors="strict")
        except Exception:
            return None

    @staticmethod
    def _parse_line(line: str) -> SubscriptionConfig | None:
        scheme = line.split("://", 1)[0].lower() if "://" in line else ""
        try:
            if scheme == "vless":
                return SubscriptionParser._parse_url(line, "vless")
            if scheme == "trojan":
                return SubscriptionParser._parse_url(line, "trojan")
            if scheme == "ss":
                return SubscriptionParser._parse_ss(line)
        except Exception:
            return None
        return None

    @staticmethod
    def _parse_url(line: str, protocol: str) -> SubscriptionConfig | None:
        parsed = urlparse(line)
        if not parsed.hostname or not parsed.port or not parsed.username:
            return None
        return SubscriptionConfig(
            protocol=protocol,
            name=unquote(parsed.fragment or ""),
            host=parsed.hostname,
            port=parsed.port,
            credential=unquote(parsed.username),
            params=dict(parse_qsl(parsed.query, keep_blank_values=True)),
            raw=line)

    @staticmethod
    def _parse_ss(line: str) -> SubscriptionConfig | None:
        # ss://base64(method:password)@host:port#name
        # ss://base64(method:password@host:port)#name   (legacy)
        rest = line[5:]
        name = ""
        if "#" in rest:
            rest, name = rest.split("#", 1)
            name = unquote(name)
        params: dict = {}
        if "?" in rest:
            rest, query = rest.split("?", 1)
            params = dict(parse_qsl(query, keep_blank_values=True))
        if "@" in rest:
            userinfo, _, hostport = rest.rpartition("@")
            decoded = SubscriptionParser._b64decode(unquote(userinfo))
            if decoded is None or ":" not in decoded:
                # plain method:password form
                decoded = unquote(userinfo)
                if ":" not in decoded:
                    return None
            method, _, password = decoded.partition(":")
        else:
            decoded = SubscriptionParser._b64decode(unquote(rest))
            if not decoded or "@" not in decoded:
                return None
            creds, _, hostport = decoded.rpartition("@")
            if ":" not in creds:
                return None
            method, _, password = creds.partition(":")
        parsed = urlparse(f"//{hostport}")
        if not parsed.hostname or not parsed.port:
            return None
        return SubscriptionConfig(
            protocol="shadowsocks", name=name, host=parsed.hostname,
            port=parsed.port, credential=password, method=method,
            params=params, raw=line)
