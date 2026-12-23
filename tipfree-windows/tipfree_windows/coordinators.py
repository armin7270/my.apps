"""Per-engine coordinators (branch 6) — the real adapter contract.

Each free engine has its own coordinator, status and store
(``engines/<key>.json``); shared connection settings stay separate.
Contract for every engine, no exceptions (same as the current app):
visible scan -> start -> real traffic through the engine's OWN
SOCKS -> exit IP/country proof (unknown/T1 and wrong-country exits
reject under a lock) -> unified sing-box output -> only then
"connected". Auto races TIP PoW, Tor+WebTunnel and Geph in parallel,
keeps a limited window after a slow first proof, and the lowest
proven ping wins; losers are stopped completely. The healthy
route is remembered per network + lock and re-proven, never trusted.

Helper contracts are the healthy current Windows cores', driven
directly instead of through the Flutter MethodChannel:
``uac-direct.exe`` (direct-config/1), ``uac-psiphon.exe`` (PSIPHON
notices), ``tor.exe``+``lyrebird.exe`` (WebTunnel bridges, bootstrap %,
control NEWNYM), ``geph5-client.exe`` (control JSON-RPC, free-account
proof of work, DPAPI secret). The WARP/MASQUE outer core is an
internal layer of TIP PoW only, not a separate engine.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import sys
import threading
import time
from dataclasses import dataclass, field, replace
from pathlib import Path
from typing import Callable

from . import gateway as gateway_mod
from . import (advanced, helpers, killswitch, output as output_mod, paths,
               proof, scan, xray_links)
from .engines import get_engine
from .helpers import EngineError, ManagedProcess
from .owner import OwnerStore, helper_identity, new_record
from .stores import EngineStore, RouteMemory, network_fingerprint

Log = Callable[[str], None]
Detail = Callable[[str, str], None]  # (engine key, live detail line)

POW_COUNTRIES = ("US", "DE", "NL", "GB", "FR", "CA", "JP", "SG")


@dataclass
class ScanOutcome:
    checked: int = 0
    total: int = 0
    accepted: int = 0
    selected: str = ""
    detail: str = ""
    dns_server: str = ""         # GameDNS winner resolver


@dataclass
class Session:
    engine: str
    socks_port: int = 0          # engine SOCKS exit
    detail: str = ""
    dns_server: str = ""         # GameDNS winner resolver


@dataclass
class ConnectResult:
    engine: str
    exit_country: str
    exit_ip: str
    ping_ms: float
    detail: str = ""


class BaseCoordinator:
    key = ""
    label = ""
    deliverable: frozenset | None = None   # None = any/unknown
    network_decided = False
    resource_group: str | None = None
    scan_timeout = 60.0
    start_timeout = 90.0

    def __init__(self, log: Log | None = None,
                 store: EngineStore | None = None,
                 detail: Detail | None = None,
                 app_dir: Path | None = None,
                 trace_fetcher=None):
        self.log = log or (lambda _m: None)
        self.store = store or EngineStore(self.key)
        try:
            _carrier = str(self.store.settings.get("carrier")
                           or self.store.settings.get("operator")
                           or "auto")
            if _carrier in ("mci", "irancell"):
                _wrapped = advanced.apply_carrier_profile(
                    {self.key: dict(self.store.settings)}, _carrier)
                if isinstance(_wrapped.get(self.key), dict):
                    self.store.settings = _wrapped[self.key]
        except Exception:
            pass
        self.detail_cb = detail or (lambda _k, _m: None)
        self.app_dir = app_dir
        self.trace_fetcher = trace_fetcher or proof.fetch_exit_via_socks
        self.session: Session | None = None
        self._trace: proof.TraceResult | None = None
        self._last_log_line = ""
        # False while the Kill Switch is armed (3.2.7): in-process
        # direct legs living in TipFree.exe (Tor fragment/domestic
        # relays) are sealed at SEAL, so engines must not depend on
        # them for the session; helper-only egress survives sealing.
        self.direct_legs_allowed = True

    # -- status / progress --
    def _log_once(self, message: str) -> None:
        # The same rejection used to print three times (progress +
        # phase + exception handler, 3.2.9 Geph log). Consecutive
        # identical lines from one coordinator print once.
        line = f"[{self.key}] {message}"
        if line == self._last_log_line:
            return
        self._last_log_line = line
        self.log(line)

    def progress(self, message: str) -> None:
        self._log_once(message)
        self.detail_cb(self.key, message)
        self.store.update_status(detail=message)

    def set_phase(self, phase: str, detail: str = "") -> None:
        self.store.update_status(phase=phase, detail=detail or phase)
        if detail:
            self._log_once(detail)
            self.detail_cb(self.key, detail)

    # -- contract --
    def scan(self, lock: str | None,
             cancel: threading.Event) -> ScanOutcome:
        raise NotImplementedError

    def start(self, outcome: ScanOutcome, lock: str | None,
              cancel: threading.Event) -> Session:
        raise NotImplementedError

    def stop(self) -> None:
        self.session = None
        self._trace = None

    def helper_paths(self) -> list[Path]:
        return []

    def probe_traffic(self, timeout: float = 20.0) -> float:
        if self.session is None or not self.session.socks_port:
            raise EngineError(f"{self.label} SOCKS is not running",
                              code="TRAFFIC_FAILED")
        trace = self.trace_fetcher(self.session.socks_port, timeout)
        self._trace = trace
        self.store.update_status(ping_ms=trace.ping_ms,
                                 exit_ip=trace.ip,
                                 exit_country=trace.country)
        return trace.ping_ms

    def prove_exit(self, timeout: float = 20.0,
                   retry: bool = False) -> proof.TraceResult:
        if self._trace is not None and not retry:
            return self._trace
        if self.session is None or not self.session.socks_port:
            raise EngineError(f"{self.label} SOCKS is not running",
                              code="EXIT_UNVERIFIABLE")
        trace = self.trace_fetcher(self.session.socks_port, timeout)
        self._trace = trace
        self.store.update_status(exit_ip=trace.ip,
                                 exit_country=trace.country,
                                 ping_ms=trace.ping_ms)
        return trace

    def running(self) -> bool:
        return self.session is not None

    def death_detail(self) -> str:
        """Helper exit evidence for the death log (codes, last lines)."""
        parts = []
        for name in ("_proc",):
            proc = getattr(self, name, None)
            if proc is not None:
                parts.append(f"{name} exit={proc.returncode}")
                tail = proc.tail(2)
                if tail:
                    parts.append(f"tail={tail}")
        diag = getattr(self, "_diagnostic", "")
        if diag:
            parts.append(f"diagnostic={diag}")
        return "; ".join(parts)


def _wait_until(predicate, deadline: float, cancel: threading.Event,
                what: str) -> None:
    while time.monotonic() < deadline:
        if cancel.is_set():
            raise EngineError(f"{what} cancelled", code="CANCELLED")
        if predicate():
            return
        time.sleep(0.1)
    raise EngineError(f"{what} timed out", code="TIMEOUT")


# ---------------------------------------------------------------------
# Internal WARP/MASQUE outer layer of TIP PoW (not an engine)
# ---------------------------------------------------------------------
# The outer core parses its config with deny_unknown_fields
# (winfork/core/aether ffi NativeStartOptions). Anything outside
# this set kills it before it starts — exactly the 3.2.9 device
# log: "unknown field `sni`" from our own advanced PoW/Direct
# settings dict, so MASQUE/WARP was never even tried. Extra
# settings are therefore MAPPED onto real core fields here, and
# anything unmappable is dropped, never forwarded raw.
OUTER_CORE_FIELDS = frozenset({
    "config_path", "protocol", "listen", "wireguard_config_path",
    "masque_config_path", "forced_peer", "direct_retry_skip_ip",
    "pow_h2_sni", "direct_h2_sni", "scan_mode", "ip_scan",
    "obfuscation_profile", "obfuscation_parameters",
    "retry_obfuscation_profiles", "endpoint_cache_path",
    "endpoint_discovery", "masque_transport", "tls_curve_preset",
    "wireguard_data_check", "log_level", "perf_profile",
    "h2_fragmentation", "dns_servers", "route_block",
    "route_direct", "routes_file", "team", "access_client_id",
    "access_client_secret", "access_token", "access_email",
    "gateway", "upstream_proxy", "http_proxy", "scan_once",
    "api_camo", "renew_masque", "quic_tuned", "h2_large_windows",
    "h2_socket_tuning", "h2_speed_pick", "h2_fingerprint",
    "ip_scan_strict",
})

_KEY_FETCH_TO_API_CAMO = {
    # How a missing WARP key is requested (core api_camo:
    # auto races ECH + split ClientHello + direct; ech/fragment/
    # external force one route).
    "direct": "auto", "fragment": "fragment", "fronted": "ech",
    "doh": "external", "tor": "external",
}
_RECIPE_TO_PROFILE = {
    "balanced": "balanced", "fast": "balanced",
    "stealth": "firewall", "fronted": "firewall",
}


def sanitize_outer_config(extra: dict | None) -> dict:
    """Map advanced PoW/Direct settings onto outer-core fields.

    Only OUTER_CORE_FIELDS ever reach the core. Our own setting
    names (sni, recipe, key_fetch, ip_version, fragment_plan,
    custom_resolvers, ...) are translated; the rest (parallel,
    lowest_rtt, timeout_s, udp_noise, ...) have no core field and
    are dropped instead of killing the core at parse time.
    """
    out: dict = {}
    for key, value in (extra or {}).items():
        if key in OUTER_CORE_FIELDS:
            out[key] = value
        elif key == "sni" and value:
            out.setdefault("direct_h2_sni", value)
            out.setdefault("pow_h2_sni", value)
        elif key == "recipe":
            out["obfuscation_profile"] = _RECIPE_TO_PROFILE.get(
                str(value).lower(), "balanced")
        elif key == "key_fetch":
            out["api_camo"] = _KEY_FETCH_TO_API_CAMO.get(
                str(value).lower(), "auto")
        elif key == "ip_version":
            version = str(value).lower()
            if version in ("4", "ipv4"):
                out["ip_scan"] = "v4"
            elif version in ("6", "ipv6"):
                out["ip_scan"] = "v6"
                out["ip_scan_strict"] = True
            elif version == "auto":
                out["ip_scan"] = "both"
        elif key == "fragment_plan" and isinstance(value, dict):
            out["h2_fragmentation"] = bool(value.get("enabled", True))
        elif key == "custom_resolvers" and value:
            servers = [str(v) for v in value if str(v).strip()]
            if servers:
                out["dns_servers"] = ",".join(servers)
        elif key == "firewall_profile" and str(value).lower() in (
                "strict", "mci", "irancell"):
            out.setdefault("obfuscation_profile", "firewall")
    return out


class OuterCore:
    """Ownership-counted uac-direct.exe, exactly like the current core:
    a race loser's stop never kills the winner's core."""

    def __init__(self, log: Log | None = None, app_dir: Path | None = None,
                 detail: Detail | None = None):
        self.log = log or (lambda _m: None)
        self.app_dir = app_dir
        self.detail_cb = detail or (lambda _k, _m: None)
        self._lock = threading.Lock()
        self._start_lock = threading.Lock()
        self._owners: set[str] = set()
        self._proc: ManagedProcess | None = None
        self._connected = threading.Event()
        self._socks_port = 0
        self._selected_peer = ""
        self._last_failure = ""
        # H3 diagnostic lines arrive every few seconds for the whole
        # session (hundreds of lines in the 3.2.4 device log); keep
        # the latest for death diagnosis, log at most once a minute.
        self._diag_last_logged = 0.0
        self._diag_latest = ""
        self._diag_suppressed = 0

    @property
    def socks_port(self) -> int:
        return self._socks_port

    @property
    def running(self) -> bool:
        return (self._proc is not None and self._proc.running
                and self._connected.is_set())

    def helper_path(self) -> Path:
        return helpers.require_helper("uac-direct.exe", "TIP PoW outer core",
                                      self.app_dir)

    def _on_line(self, line: str) -> None:
        try:
            event = json.loads(line)
        except ValueError:
            self._last_failure = helpers.sanitize_line(line)
            return
        if not isinstance(event, dict):
            return
        if event.get("type") == "status" \
                and event.get("status") == "connected":
            self._connected.set()
        elif event.get("type") == "log":
            message = str(event.get("message") or "")
            match = re.match(r"Direct IP (\S+) .* selected", message)
            if match:
                self._selected_peer = match.group(1)
            if message:
                clean = helpers.sanitize_line(message)
                if clean.startswith("H3 diagnostic"):
                    self._diag_latest = clean
                    now = time.monotonic()
                    if now - self._diag_last_logged < 60.0:
                        self._diag_suppressed += 1
                        return
                    suffix = (f" (+{self._diag_suppressed} similar "
                              "suppressed)"
                              if self._diag_suppressed else "")
                    self._diag_suppressed = 0
                    self._diag_last_logged = now
                    self.log(f"[pow-outer] {clean}{suffix}")
                    return
                self.log(f"[pow-outer] {clean}")

    def acquire(self, owner: str, sni: str, cancel: threading.Event,
                timeout: float = 90.0,
                scan_mode: str = "balanced",
                peers: list[str] | None = None,
                extra_config: dict | None = None) -> int:
        with self._start_lock:
            if cancel.is_set():
                raise EngineError("PoW outer start cancelled", code="CANCELLED")
            with self._lock:
                self._owners.add(owner)
            try:
                if self.running and helpers.socks_greeting_ok(
                        self._socks_port):
                    return self._socks_port
                previous_port = self._socks_port
                self._stop_locked()
                helper = self.helper_path()
                self._verify_contract(helper)
                port = previous_port if previous_port and \
                    helpers.port_bindable(previous_port) \
                    else helpers.free_port()
                data = paths.data_dir() / "engines" / "pow-outer"
                data.mkdir(parents=True, exist_ok=True)
                # One-time migration of the WARP registration from the
                # pre-3.2.3 folder name (internal layer, same core).
                legacy = paths.data_dir() / "engines" / "direct"
                if legacy.is_dir():
                    import shutil
                    for name in ("carrier.toml", "wireguard.toml",
                                 "endpoint-cache.json"):
                        src, dst = legacy / name, data / name
                        if src.is_file() and not dst.exists():
                            try:
                                shutil.copy2(src, dst)
                            except OSError:
                                pass
                # Seed the core's clean-H2 hint list with the peers
                # our own TLS scan just proved reachable, so the
                # carrier search starts from clean edges instead of
                # seeds the filter answers 400 to (2026-12-20 log).
                if peers:
                    hints_path = data / "uac-pow-clean-h2.json"
                    existing: list[str] = []
                    try:
                        loaded = json.loads(
                            hints_path.read_text(encoding="utf-8"))
                        if isinstance(loaded, dict):
                            existing = [str(x) for x in
                                        loaded.get("peers", [])]
                    except (OSError, ValueError):
                        existing = []
                    merged: list[str] = []
                    for peer in list(peers) + existing:
                        if peer not in merged:
                            merged.append(peer)
                    try:
                        hints_path.write_text(
                            json.dumps({"peers": merged[:16]}),
                            encoding="utf-8")
                    except OSError:
                        pass
                config = {
                    "config_path": str(data / "carrier.toml"),
                    "wireguard_config_path": str(data / "wireguard.toml"),
                    "protocol": "masque",
                    "masque_transport": "h2",
                    # The direct carrier reads direct_h2_sni; the
                    # pow_h2_sni spelling belongs to the PoW route
                    # and was silently ignored here, so the carrier
                    # fell back to www.cloudflare.com and every
                    # candidate answered connect-ip 400 (3.2.3 log).
                    "direct_h2_sni": sni or "chatgpt.com",
                    "pow_h2_sni": sni or "chatgpt.com",
                    "scan_mode": scan_mode if scan_mode in
                    ("fast", "balanced", "deep") else "balanced",
                    "endpoint_cache_path": str(data / "endpoint-cache.json"),
                    "obfuscation_profile": "balanced",
                    "retry_obfuscation_profiles": True,
                    "listen": f"127.0.0.1:{port}",
                    # Healthy carrier races plain + fragmented
                    # ClientHello; fragmentation off left one shape
                    # for the filter to kill.
                    "h2_fragmentation": True,
                    "api_camo": "auto",
                    "log_level": "info",
                }
                if extra_config:
                    config.update({
                        k: v for k, v in
                        sanitize_outer_config(extra_config).items()
                        if k not in ("listen", "config_path",
                                     "wireguard_config_path")})
                # Belt and braces: nothing outside the core schema
                # may reach the config file, ever again.
                config = {k: v for k, v in config.items()
                          if k in OUTER_CORE_FIELDS}
                config_path = data / "config.json"
                tmp = config_path.with_suffix(".json.tmp")
                tmp.write_text(json.dumps(config, indent=2),
                               encoding="utf-8")
                tmp.replace(config_path)
                self._connected.clear()
                self._last_failure = ""
                self._socks_port = port
                self._proc = ManagedProcess(
                    [str(helper), "--config", str(config_path),
                     "--control-stdin"],
                    log=self.log, on_line=self._on_line)
                deadline = time.monotonic() + timeout
                while time.monotonic() < deadline:
                    if cancel.is_set():
                        raise EngineError("PoW outer start cancelled",
                                          code="CANCELLED")
                    if not self._proc.running:
                        time.sleep(0.3)
                        raise EngineError(
                            self._last_failure
                            or f"PoW outer helper exited before connected "
                               f"(code {self._proc.returncode})",
                            code="START_FAILED")
                    if self._connected.is_set() and \
                            helpers.socks_greeting_ok(port):
                        if not proof.socks_connect_probe(
                                port, timeout=min(
                                    10.0, max(1.0, deadline
                                              - time.monotonic()))):
                            raise EngineError(
                                "PoW outer SOCKS CONNECT probe failed; core "
                                "was listening but not passing traffic",
                                code="START_FAILED")
                        self.log(f"[pow-outer] connected socks={port} "
                                 f"peer={self._selected_peer or '-'}")
                        return port
                    time.sleep(0.1)
                raise EngineError(
                    "لایه بیرونی TIP PoW وصل نشد؛ مسیر MASQUE روی این "
                    "شبکه جواب نداد (PoW outer helper did not reach "
                    "connected+SOCKS in time)",
                    code="TIMEOUT")
            except BaseException:
                with self._lock:
                    self._owners.discard(owner)
                self._stop_locked()
                raise

    def _verify_contract(self, helper: Path) -> None:
        try:
            proc = subprocess.run([str(helper), "--direct-contract"],
                                  capture_output=True, text=True,
                                  timeout=4)
        except (OSError, subprocess.TimeoutExpired) as exc:
            raise EngineError(f"PoW outer helper contract check failed: {exc}",
                              code="START_FAILED") from exc
        out = (proc.stdout or "").strip()
        if proc.returncode != 0 or not re.fullmatch(
                r"direct-config/1 [0-9a-f]{64}", out):
            raise EngineError(
                f"PoW outer helper contract mismatch: {out[:120]!r}",
                code="START_FAILED")

    def death_detail(self) -> str:
        parts = []
        if self._proc is not None:
            parts.append(f"outer exit={self._proc.returncode}")
            tail = self._proc.tail(2)
            if tail:
                parts.append(f"outer tail={tail}")
        if self._diag_latest:
            parts.append(f"last {self._diag_latest}")
        if self._last_failure:
            parts.append(f"last failure={self._last_failure}")
        return "; ".join(parts)

    def release(self, owner: str) -> None:
        with self._lock:
            self._owners.discard(owner)
            empty = not self._owners
        if empty:
            self._stop_locked()

    def stop(self) -> None:
        with self._lock:
            self._owners.clear()
        self._stop_locked()

    def _stop_locked(self) -> None:
        proc, self._proc = self._proc, None
        self._connected.clear()
        if proc is not None:
            proc.stop(timeout=2.0)


class DirectCoordinator(BaseCoordinator):
    key = "direct"
    label = "TIP Direct"
    deliverable = frozenset({"IR"})
    network_decided = True
    resource_group = "warp-outer"

    def __init__(self, outer: OuterCore, **kw):
        super().__init__(**kw)
        self.outer = outer
        self._scan: scan.CleanScan | None = None

    def helper_paths(self) -> list[Path]:
        found = helpers.find_helper("uac-direct.exe", self.app_dir)
        return [found] if found else []

    def scan(self, lock, cancel):
        self.set_phase("scan", "TIP Direct clean IP+SNI scan")
        result = scan.scan_clean_peers(
            progress=self.progress, cancel=cancel, label="Direct",
            snis=tuple(self.store.settings.get(
                "sni_priority", ["chatgpt.com", "chess.com"])))
        self._scan = result
        self.store.update_status(checked=result.checked,
                                 total=result.total,
                                 accepted=len(result.accepted),
                                 selected=result.selected_peer)
        return ScanOutcome(result.checked, result.total,
                           len(result.accepted), result.selected_peer,
                           result.detail)

    def start(self, outcome, lock, cancel):
        self.set_phase("start", "starting TIP Direct core")
        sni = self._scan.selected_sni if self._scan else "chatgpt.com"
        cfg = self.store.settings
        extra = {
            "fragment_plan": advanced.fragment_plan(cfg),
            "dns_mode": cfg.get("dns_mode", "auto"),
            "custom_resolvers": advanced.parse_resolvers(
                cfg.get("custom_resolvers") or []),
            "udp_noise": bool(cfg.get("udp_noise")),
            "block_quic": bool(cfg.get("block_quic")),
            "ipv6": bool(cfg.get("ipv6")),
        }
        port = self.outer.acquire(
            self.key, sni, cancel, timeout=self.start_timeout,
            scan_mode=str(cfg.get("scan_mode", "balanced")),
            extra_config=extra)
        self.session = Session(self.key, socks_port=port,
                               detail=f"direct socks={port}")
        self.store.remember(selected_peer=outcome.selected,
                            selected_sni=sni)
        return self.session

    def stop(self):
        self.outer.release(self.key)
        super().stop()


class CleanIpCoordinator(DirectCoordinator):
    key = "clean_ip"
    label = "Clean IP"

    def scan(self, lock, cancel):
        self.set_phase("scan", "Clean IP visible scan")
        candidates = self.store.settings.get("candidates") or None
        carrier = str(self.store.settings.get("carrier") or "auto")
        cache = advanced.CleanIpCache.from_dict(
            self.store.memory.get("clean_ip_cache") or {})
        cached = cache.ordered(carrier=carrier)
        if cached:
            candidates = cached + [c for c in (candidates or [])
                                   if c not in cached]
        result = scan.scan_clean_peers(
            progress=self.progress, cancel=cancel, label="Clean IP",
            candidates=list(candidates) if candidates else None)
        self._scan = result
        for peer, _ms, _sni in result.accepted:
            cache.record_success(carrier, peer)
        if not result.accepted and cached:
            for peer in cached[:8]:
                cache.record_failure(carrier, peer)
        self.store.memory["clean_ip_cache"] = cache.to_dict()
        self.store.update_status(checked=result.checked,
                                 total=result.total,
                                 accepted=len(result.accepted),
                                 selected=result.selected_peer)
        return ScanOutcome(result.checked, result.total,
                           len(result.accepted), result.selected_peer,
                           result.detail)


# ---------------------------------------------------------------------
# TIP PoW: outer core + Psiphon inner hop
# ---------------------------------------------------------------------
POW_STRATEGIES = (
    # Android 3.0.40 fast stage: low-latency protocols only, meek
    # (HTTP polling) and tactics-meek dials stay out of the first
    # race so a slow meek server cannot win and inflate ping.
    {"label": "fast protocols through WARP", "timeout": 30,
     "protocols": ["SSH", "OSSH", "TLS-OSSH", "SHADOWSOCKS-OSSH"],
     "pool": 6, "candidates": 16, "attempts": 1,
     "disable_tactics": True, "network_latency_multiplier": 1.0},
    # Fallback restores the full SOCKS-chainable set incl. meek.
    {"label": "native selection through WARP", "timeout": 45,
     "protocols": ["SSH", "OSSH", "TLS-OSSH", "SHADOWSOCKS-OSSH",
                   "UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH",
                   "UNFRONTED-MEEK-SESSION-TICKET-OSSH",
                   "FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH"],
     "pool": 50, "candidates": 50, "attempts": 1},
    {"label": "domain-fronted (CDN)", "timeout": 40,
     "protocols": ["FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH"],
     "pool": 12, "candidates": 24, "attempts": 2},
)

# Psiphon public keys / ids from the current Windows core config
# (pow_engine.cpp BuildConfig, chained leg). Public material only.
_PSIPHON_CONFIG = {
    "PropagationChannelId": "FFFFFFFFFFFFFFFF",
    "SponsorId": "1111111111111111",
    "ClientVersion": "1",
    "TunnelProtocol": "",
    "RemoteServerListURL": "",
    "EmitBytesTransferred": True,
    "DeviceRegion": "IR",
    "EmitDiagnosticNotices": True,
    "DNSResolverPreferredAlternateServers":
        ["208.67.222.222:5353", "9.9.9.9:9953", "208.67.220.220:5353"],
    "DNSResolverPreferAlternateServerProbability": 1.0,
    "DNSResolverAttemptsPerPreferredServer": 2,
    "InproxyEnabled": False,
    "InproxyAllowClient": False,
    "EstablishTunnelServerAffinityGracePeriodMilliseconds": 1500,
    "RemoteServerListSignaturePublicKey": "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM=\\\",",
    "ServerEntrySignaturePublicKey": "sHuUVTWaRyh5pZwy4UguSgkwmBe0EHtJJkoF5WrxmvA=",
    "ExchangeObfuscationKey": "DpXzloJk1Hw6aSzmKKky0xcahsEHubch81Mi6K0XMlU=",
}


def psiphon_config(strategy: dict, outer_port: int, socks_port: int,
                   data_dir: Path, lock: str) -> dict:
    config = dict(_PSIPHON_CONFIG)
    config.update({
        "EgressRegion": lock or "",
        "EstablishTunnelTimeoutSeconds": int(strategy["timeout"]),
        "DataDirectory": str(data_dir),
        "LocalSocksProxyPort": int(socks_port),
        "ConnectionWorkerPoolSize": int(strategy["pool"]),
        "LimitTunnelProtocols": list(strategy["protocols"]),
        "InitialLimitTunnelProtocols": list(strategy["protocols"]),
        "InitialLimitTunnelProtocolsCandidateCount":
            int(strategy["candidates"]),
        # Tactics dials use meek regardless of LimitTunnelProtocols.
        "DisableTactics": bool(strategy.get("disable_tactics", False)),
    })
    if strategy.get("network_latency_multiplier") is not None:
        config["NetworkLatencyMultiplier"] = float(
            strategy["network_latency_multiplier"])
    if outer_port:
        # Chained leg: Psiphon dials through the WARP outer SOCKS.
        # outer_port=0 is the Psiphon-alone fallback (original:
        # "No WARP transport came up; Psiphon will connect on its
        # own") — no upstream at all, domain-fronted strategy.
        config["UpstreamProxyURL"] = f"socks5://127.0.0.1:{outer_port}"
    return config


class PowCoordinator(BaseCoordinator):
    key = "pow"
    label = "TIP PoW"
    deliverable = frozenset(POW_COUNTRIES)
    resource_group = "warp-outer"
    # Outer thorough search + Psiphon ladder + Psiphon-alone
    # fallback all share this budget (original MASQUE thorough is
    # 180s on its own; we cap the whole leg so Auto stays usable).
    start_timeout = 240.0

    def __init__(self, outer: OuterCore, **kw):
        super().__init__(**kw)
        self.outer = outer
        self._scan: scan.CleanScan | None = None
        self._proc: ManagedProcess | None = None
        self._connected = threading.Event()
        self._listening_port = 0
        self._region = ""
        self._diagnostic = ""
        self._outer_claimed = False
        self._psiphon_alone = False

    def helper_paths(self) -> list[Path]:
        found = [helpers.find_helper(name, self.app_dir)
                 for name in ("uac-direct.exe", "uac-psiphon.exe")]
        return [p for p in found if p]

    def _learned(self) -> scan.LearnedEndpoints:
        return scan.LearnedEndpoints(
            paths.data_dir() / "engines" / "pow-outer"
            / "learned-endpoints.json")

    def scan(self, lock, cancel):
        self.set_phase("scan", "TIP PoW peer+SNI scan")
        # Original behaviour (2026-12-21 log): learned endpoint
        # cache with expiry first, then a wide scan over hundreds
        # of Cloudflare endpoints in many ranges — not 48 addresses
        # in one /24.  A zero-accept scan no longer kills PoW: the
        # outer core searches on its own and Psiphon-alone is the
        # final fallback (see start()).
        learned = self._learned()
        if learned.expired:
            self.progress(
                f"Expired {learned.expired} learned WARP endpoint "
                "cache(s)")
        candidates = learned.ordered()
        for ip in scan.wide_candidates(288):
            if ip not in candidates:
                candidates.append(ip)
        outcomes: dict[str, int] = {}

        def classified(ip, sni, timeout):
            ms, category = scan.tls_probe_classified(ip, sni, timeout)
            outcomes[category] = outcomes.get(category, 0) + 1
            return ms

        result = scan.scan_clean_peers(
            progress=self.progress, cancel=cancel, label="PoW",
            candidates=candidates, prober=classified,
            timeout=75.0, probe_timeout=2.0, wave_size=24,
            adaptive_fragment=True,
            snis=tuple(self.store.settings.get(
                "sni_priority", ["chatgpt.com", "chess.com"])))
        result.outcomes = outcomes
        breakdown = " ".join(f"{k}={v}" for k, v in
                             sorted(outcomes.items()))
        self.progress(f"PoW scan outcomes: {breakdown or 'none'}")
        for peer, ms, _sni in result.accepted:
            learned.record_success(peer, ms)
        if not result.accepted:
            for ip in learned.ordered()[:8]:
                learned.record_failure(ip)
            self.progress(
                "PoW scan found no clean endpoint; outer core will "
                "search on its own, Psiphon-alone fallback armed")
        learned.save()
        self._scan = result
        self.store.update_status(checked=result.checked,
                                 total=result.total,
                                 accepted=len(result.accepted),
                                 selected=result.selected_peer)
        return ScanOutcome(result.checked, result.total,
                           len(result.accepted), result.selected_peer,
                           result.detail)

    def _on_line(self, line: str) -> None:
        if not line.startswith("PSIPHON "):
            self._diagnostic = helpers.sanitize_line(line)
            return
        try:
            notice = json.loads(line[len("PSIPHON "):])
        except ValueError:
            return
        if not isinstance(notice, dict):
            return
        kind = notice.get("noticeType")
        data = notice.get("data") if isinstance(
            notice.get("data"), dict) else notice
        if kind == "Tunnels":
            count = data.get("count", notice.get("count", 0))
            if isinstance(count, (int, float)) and count >= 1:
                self._connected.set()
            elif count == 0:
                self._connected.clear()
        elif kind == "ListeningSocksProxyPort":
            port = data.get("port", notice.get("port", 0))
            if isinstance(port, int) and port > 0:
                self._listening_port = port
        elif kind == "ConnectedServerRegion":
            region = data.get("region", notice.get("region", ""))
            if region:
                self._region = str(region)
                self.progress(f"Psiphon connected region={region}")
        elif kind in ("Diagnostic", "ActiveTunnel"):
            self._diagnostic = str(kind)
        elif kind == "LocalProxyError":
            # TUN coming up can emit this while the tunnel stays
            # healthy (Android 3.0.38/39); never treat as death.
            pass

    def _psiphon_ladder(self, helper, entries, strategies, outer_port,
                        lock, cancel, deadline, outcome) -> Session:
        last_error = "Psiphon did not connect"
        for strategy in strategies:
            # One core death is not a final error (3.2.9 manual
            # attempt: domain-fronted HelperExit after 61s, then
            # the same strategy connected in ~13s inside Auto).
            # Each strategy gets a second attempt with a fresh
            # core/port, inside the same overall deadline; the
            # original ladder budgets are A 40s -> F 28s.
            for attempt in range(1, int(strategy.get("attempts", 2)) + 1):
                if cancel.is_set():
                    raise EngineError("PoW start cancelled",
                                      code="CANCELLED")
                remaining = deadline - time.monotonic()
                if remaining <= 5:
                    break
                budget = min(remaining,
                             float(strategy["timeout"]) + 25.0)
                try:
                    if attempt == 2:
                        self.progress(
                            f"Psiphon {strategy['label']} retry "
                            "2/2 (fresh core)")
                    port = self._start_psiphon(
                        helper, entries, strategy, outer_port,
                        lock or "", cancel, budget)
                    self.session = Session(
                        self.key, socks_port=port,
                        detail=f"psiphon socks={port} "
                               f"region={self._region or '-'}"
                               + (" psiphon-alone" if not outer_port
                                  else ""))
                    self.store.remember(
                        selected_peer=outcome.selected,
                        region=self._region)
                    return self.session
                except EngineError as exc:
                    if exc.code == "CANCELLED":
                        raise
                    last_error = str(exc)
                    self.progress(
                        f"Psiphon {strategy['label']} attempt "
                        f"{attempt}/2 failed: {last_error}")
                    self._stop_psiphon()
                    if attempt < int(strategy.get("attempts", 2)) \
                            and not cancel.wait(2.0):
                        continue
        raise EngineError(f"TIP PoW Psiphon inner hop failed: "
                          f"{last_error}", code="START_FAILED")

    def start(self, outcome, lock, cancel):
        self.set_phase("start", "starting TIP PoW (outer + Psiphon)")
        self._stop_psiphon()
        self._psiphon_alone = False
        deadline = time.monotonic() + self.start_timeout
        sni = self._scan.selected_sni if self._scan else "chatgpt.com"
        peers = [peer for peer, _ms, _sni in
                 (self._scan.accepted if self._scan else [])][:12]
        helper = helpers.require_helper("uac-psiphon.exe", "TIP PoW",
                                        self.app_dir)
        entries = helpers.find_helper("server_entries.txt", self.app_dir)
        if entries is None:
            raise EngineError(
                "TIP PoW server entries are not packaged; expected "
                "server_entries.txt in bin/ beside TipFree.exe",
                code="HELPER_MISSING")
        # Reserve time for the Psiphon-alone fallback: the original
        # never dies when MASQUE finds no clean gateway — Psiphon
        # connects on its own, domain-fronted, region-locked.
        outer_budget = min(90.0, max(20.0,
                                     deadline - time.monotonic() - 100.0))
        outer_port = 0
        outer_error = ""
        try:
            outer_port = self.outer.acquire(
                self.key, sni, cancel, timeout=outer_budget,
                peers=peers,
                scan_mode=str(self.store.settings.get("scan_mode",
                                                      "balanced")),
                extra_config=advanced.pow_outer_config(
                    self.store.settings, sni))
            self._outer_claimed = True
            selected = getattr(self.outer, "_selected_peer", "")
            if selected:
                learned = self._learned()
                learned.record_success(selected)
                learned.save()
        except EngineError as exc:
            if exc.code == "CANCELLED":
                raise
            outer_error = str(exc)
            self.progress(
                "No usable MASQUE gateway (outer core: "
                f"{outer_error}); Psiphon will connect on its own")
        try:
            if outer_port:
                strategies = [st for st in POW_STRATEGIES
                              if "domain-fronted" not in st["label"]]
                if self.store.settings.get("direct_psiphon_first"):
                    strategies.reverse()
                try:
                    return self._psiphon_ladder(
                        helper, entries, strategies, outer_port,
                        lock, cancel, deadline, outcome)
                except EngineError as exc:
                    if exc.code == "CANCELLED":
                        raise
                    self.progress(
                        "Psiphon through WARP failed; falling back "
                        "to Psiphon on its own (domain-fronted)")
                    self.outer.release(self.key)
                    self._outer_claimed = False
                    outer_port = 0
            # Psiphon-alone fallback: strategy A domain-fronted
            # (CDN) first, exactly like the original's direct
            # ladder; region lock is passed through and the exit
            # is still proven by real traffic afterwards.
            self._psiphon_alone = True
            alone = [st for st in POW_STRATEGIES
                     if "domain-fronted" in st["label"]]
            self.progress(
                "Psiphon strategy order (direct): A domain-fronted "
                f"(CDN); region={lock or 'any'}")
            return self._psiphon_ladder(
                helper, entries, alone, 0, lock, cancel,
                deadline, outcome)
        except BaseException:
            self._stop_psiphon()
            if self._outer_claimed:
                self.outer.release(self.key)
                self._outer_claimed = False
            raise

    def _start_psiphon(self, helper, entries, strategy, outer_port,
                       lock, cancel, budget) -> int:
        port = helpers.free_port()
        data = paths.data_dir() / "engines" / "pow"
        data.mkdir(parents=True, exist_ok=True)
        config_path = data / "psiphon.json"
        config = psiphon_config(strategy, outer_port, port,
                                data / "data", lock)
        tmp = config_path.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(config), encoding="utf-8")
        tmp.replace(config_path)
        self._connected.clear()
        self._listening_port = 0
        self._region = ""
        self._diagnostic = ""
        self.progress(f"Psiphon strategy: {strategy['label']}")
        self._proc = ManagedProcess(
            [str(helper), "-config", str(config_path),
             "-serverList", str(entries)],
            log=self.log, on_line=self._on_line)
        deadline = time.monotonic() + budget
        while time.monotonic() < deadline:
            if cancel.is_set():
                raise EngineError("PoW start cancelled", code="CANCELLED")
            if not self._proc.running:
                raise EngineError(
                    f"Psiphon core exited: "
                    f"{self._diagnostic or self._proc.tail()}",
                    code="START_FAILED")
            socks = self._listening_port or port
            if self._connected.is_set() and \
                    helpers.socks_greeting_ok(socks):
                return socks
            time.sleep(0.1)
        raise EngineError(
            f"Psiphon {strategy['label']} not connected in time"
            + (f": {self._diagnostic}" if self._diagnostic else ""),
            code="TIMEOUT")

    def _stop_psiphon(self) -> None:
        proc, self._proc = self._proc, None
        self._connected.clear()
        if proc is not None:
            proc.stop(timeout=3.0)

    def stop(self):
        self._stop_psiphon()
        if self._outer_claimed:
            self.outer.release(self.key)
            self._outer_claimed = False
        super().stop()

    def running(self) -> bool:
        if self.session is None or self._proc is None \
                or not self._proc.running:
            return False
        return self._psiphon_alone or self.outer.running

    def death_detail(self) -> str:
        parts = [f"psiphon exit="
                 f"{self._proc.returncode if self._proc else None}"]
        if self._diagnostic:
            parts.append(f"psiphon diagnostic={self._diagnostic}")
        outer = self.outer.death_detail()
        if outer:
            parts.append(outer)
        return "; ".join(parts)


# ---------------------------------------------------------------------
# Tor + WebTunnel
# ---------------------------------------------------------------------
_DOMESTIC_SUFFIXES = ("digikala.com", "aparat.com", "shaparak.ir",
                      "digipay.com", "tara360.ir", "gov.ir", "ac.ir")


def is_domestic(host: str) -> bool:
    host = host.lower().rstrip(".")
    if host == "ir" or host.endswith(".ir"):
        return True
    return any(host == s or host.endswith("." + s)
               for s in _DOMESTIC_SUFFIXES)


class _SocksRelay:
    """Loopback SOCKS5 relay: fragment (ClientHello split for the PT)
    or domestic split (Iranian hosts direct, rest via Tor daemon)."""

    def __init__(self, *, fragment: bool = False, daemon_port: int = 0):
        self.fragment = fragment
        self.daemon_port = daemon_port
        self.port = 0
        self._listener = None
        self._thread: threading.Thread | None = None
        self._running = threading.Event()

    def start(self) -> int:
        import socket as _socket
        listener = _socket.socket(_socket.AF_INET, _socket.SOCK_STREAM)
        listener.setsockopt(_socket.SOL_SOCKET, _socket.SO_REUSEADDR, 1)
        listener.bind(("127.0.0.1", 0))
        listener.listen(128)
        listener.settimeout(0.5)
        self._listener = listener
        self.port = int(listener.getsockname()[1])
        self._running.set()
        self._thread = threading.Thread(target=self._accept,
                                        name="tor-relay", daemon=True)
        self._thread.start()
        return self.port

    def stop(self) -> None:
        self._running.clear()
        if self._listener is not None:
            try:
                self._listener.close()
            except OSError:
                pass
            self._listener = None

    def _accept(self) -> None:
        import socket as _socket
        while self._running.is_set() and self._listener is not None:
            try:
                client, _addr = self._listener.accept()
            except (_socket.timeout, OSError):
                continue
            threading.Thread(target=self._handle, args=(client,),
                             daemon=True).start()

    @staticmethod
    def _read_exact(sock, count: int) -> bytes:
        data = b""
        while len(data) < count:
            chunk = sock.recv(count - len(data))
            if not chunk:
                raise OSError("closed")
            data += chunk
        return data

    def _handle(self, client) -> None:
        import socket as _socket
        upstream = None
        try:
            client.settimeout(60)
            greeting = self._read_exact(client, 2)
            if greeting[0] != 5:
                raise OSError("bad greeting")
            self._read_exact(client, greeting[1])
            client.sendall(b"\x05\x00")
            head = self._read_exact(client, 4)
            if head[1] != 1:
                raise OSError("only CONNECT")
            atyp = head[3]
            if atyp == 1:
                raw = self._read_exact(client, 4)
                host = _socket.inet_ntoa(raw)
                address = bytes([atyp]) + raw
            elif atyp == 3:
                length = self._read_exact(client, 1)[0]
                raw = self._read_exact(client, length)
                host = raw.decode("idna", "replace")
                address = bytes([atyp, length]) + raw
            elif atyp == 4:
                raw = self._read_exact(client, 16)
                host = _socket.inet_ntop(_socket.AF_INET6, raw)
                address = bytes([atyp]) + raw
            else:
                raise OSError("bad atyp")
            port_raw = self._read_exact(client, 2)
            port = int.from_bytes(port_raw, "big")
            if self.fragment or is_domestic(host):
                upstream = _socket.create_connection((host, port),
                                                     timeout=15)
            else:
                upstream = proof.socks_connect(self.daemon_port, host,
                                               port, timeout=10)
            client.sendall(b"\x05\x00\x00\x01\x7f\x00\x00\x01\x00\x00")
            down = threading.Thread(target=self._relay,
                                    args=(upstream, client), daemon=True)
            down.start()
            if self.fragment:
                first = client.recv(16384)
                if first:
                    upstream.setsockopt(_socket.IPPROTO_TCP,
                                        _socket.TCP_NODELAY, 1)
                    offset, chunk = 0, 1
                    while offset < len(first):
                        take = min(chunk, len(first) - offset)
                        upstream.sendall(first[offset:offset + take])
                        offset += take
                        chunk = min(chunk * 2, 64)
                        if offset < len(first):
                            time.sleep(0.002)
                    self._relay(client, upstream)
            else:
                self._relay(client, upstream)
        except (OSError, proof.ProofError):
            try:
                client.sendall(b"\x05\x05\x00\x01\x00\x00\x00\x00\x00\x00")
            except OSError:
                pass
        finally:
            for sock in (upstream, client):
                if sock is not None:
                    try:
                        sock.close()
                    except OSError:
                        pass

    @staticmethod
    def _relay(src, dst) -> None:
        try:
            while True:
                data = src.recv(65536)
                if not data:
                    break
                dst.sendall(data)
        except OSError:
            pass
        finally:
            try:
                dst.shutdown(1)
            except OSError:
                pass


def _hashed_control_password(password: str) -> str:
    import hashlib as _hashlib
    salt = os.urandom(8)
    count_byte = 96
    count = (16 + (count_byte & 15)) << ((count_byte >> 4) + 6)
    material = salt + password.encode()
    digest = _hashlib.sha1()
    remaining = count
    while remaining > 0:
        take = min(remaining, len(material))
        digest.update(material[:take])
        remaining -= take
    return (f"16:{salt.hex().upper()}{count_byte:02X}"
            f"{digest.hexdigest().upper()}")


class _FragmentRefused(Exception):
    pass


class TorCoordinator(BaseCoordinator):
    key = "tor"
    label = "Tor+WebTunnel"
    scan_timeout = 30.0
    start_timeout = 240.0

    def __init__(self, **kw):
        super().__init__(**kw)
        self._bridges: list[scan.Bridge] = []
        self._ranked: list[scan.Bridge] = []
        self._proc: ManagedProcess | None = None
        self._fragment: _SocksRelay | None = None
        self._split: _SocksRelay | None = None
        self._daemon_port = 0
        self._control_port = 0
        self._control_password = ""
        self._prove_attempts = 0
        self._used_batch: list[scan.Bridge] = []

    def helper_paths(self) -> list[Path]:
        found = [helpers.find_helper(name, self.app_dir)
                 for name in ("tor.exe", "lyrebird.exe")]
        return [p for p in found if p]

    def _load_bridges(self) -> list[scan.Bridge]:
        path = helpers.find_helper("tor-bridges-webtunnel.txt",
                                   self.app_dir)
        if path is None:
            raise EngineError(
                "WebTunnel bridges are not packaged; expected "
                "tor-bridges-webtunnel.txt in bin/ beside TipFree.exe",
                code="HELPER_MISSING")
        bridges = scan.parse_bridges(path.read_text(encoding="utf-8",
                                                    errors="replace"))
        if not bridges:
            raise EngineError("no WebTunnel bridges bundled",
                              code="START_FAILED")
        return bridges

    def scan(self, lock, cancel):
        self.set_phase("scan", "Tor WebTunnel bridge scan")
        self._bridges = self._load_bridges()
        custom = self.store.settings.get("custom_bridges") or []
        if custom:
            lines = custom if isinstance(custom, list) else \
                str(custom).splitlines()
            parsed = scan.parse_bridges("\n".join(str(x) for x in lines))
            seen = {b.line for b in self._bridges}
            self._bridges = parsed + [b for b in self._bridges
                                      if b.line not in seen]
        fingerprint = network_fingerprint()
        warm = str(self.store.memory.get("last_good_bridge") or "")
        by_network = self.store.memory.get("live_bridges_by_network")
        cached = (by_network.get(fingerprint)
                  if isinstance(by_network, dict) else None) \
            or self.store.memory.get("live_bridges") or []
        if cached:
            order = {line: i for i, line in enumerate(cached)}
            self._bridges.sort(key=lambda b: order.get(b.line, 999))
        result = scan.scan_bridges(self._bridges, warm_line=warm,
                                   progress=self.progress, cancel=cancel)
        self._ranked = result.ranked
        if result.live:
            live = [b.line for b, _ms in result.live[:16]]
            by_network = self.store.memory.get(
                "live_bridges_by_network")
            if not isinstance(by_network, dict):
                by_network = {}
            by_network[fingerprint] = live
            self.store.remember(live_bridges=live,
                                live_bridges_by_network=by_network)
        accepted = len(result.live) if result.live else min(
            len(result.ranked), int(self.store.settings.get(
                "batch_size", 8)))
        selected = result.ranked[0].host if result.ranked else ""
        self.store.update_status(checked=result.checked,
                                 total=result.total, accepted=accepted,
                                 selected=selected)
        return ScanOutcome(result.checked, result.total, accepted,
                           selected, result.detail)

    def start(self, outcome, lock, cancel):
        self.set_phase("start", "starting Tor+WebTunnel")
        self._stop_internal()
        if not self._ranked:
            self._ranked = self._load_bridges()
        batch_size = int(self.store.settings.get("batch_size", 8))
        max_batches = int(self.store.settings.get("max_batches", 3))
        batches = min(max_batches,
                      (len(self._ranked) + batch_size - 1) // batch_size)
        fragment_first = bool(self.store.settings.get(
            "fragment_first", True)) and not self.store.memory.get(
            "pt_proxy_unsupported") and self.direct_legs_allowed
        if not self.direct_legs_allowed:
            self.progress("Kill Switch armed: Tor fragment/domestic "
                          "direct relays off (they live in TipFree.exe "
                          "and SEAL would cut them); lyrebird egress "
                          "is helper-only")
        deadline = time.monotonic() + self.start_timeout
        last_error = ""
        for index in range(batches):
            if cancel.is_set():
                raise EngineError("Tor start cancelled", code="CANCELLED")
            if time.monotonic() >= deadline:
                break
            batch = self._ranked[index * batch_size:
                                 (index + 1) * batch_size]
            self.progress(f"transport batch {index + 1}/{batches} "
                          f"({len(batch)} bridges)")
            try:
                self._start_batch(batch, fragment_first, lock, cancel,
                                  deadline)
                return self._finish_start(batch)
            except _FragmentRefused:
                self.store.remember(pt_proxy_unsupported=True)
                self.progress("fragment refused by transport; retrying "
                              "without fragment")
                self._stop_internal()
                try:
                    self._start_batch(batch, False, lock, cancel, deadline)
                    return self._finish_start(batch)
                except EngineError as exc:
                    last_error = str(exc)
                    self._stop_internal()
            except EngineError as exc:
                if exc.code == "CANCELLED":
                    self._stop_internal()
                    raise
                last_error = str(exc)
                self._stop_internal()
        raise EngineError(
            last_error or "Tor bootstrap did not finish in time",
            code="START_FAILED")

    def _finish_start(self, batch) -> Session:
        self._used_batch = batch
        self._prove_attempts = 0
        self._trace = None
        # With the Kill Switch armed there is no domestic-split
        # relay (TipFree.exe direct leg); the daemon SOCKS is the
        # session exit and sing-box .ir rules handle domestic.
        socks_port = self._split.port if self._split else self._daemon_port
        self.session = Session(self.key, socks_port=socks_port,
                               detail=f"tor socks={socks_port} "
                                      f"daemon={self._daemon_port}")
        return self.session

    def _start_batch(self, batch, fragment, lock, cancel, deadline):
        tor_exe = helpers.require_helper("tor.exe", "Tor", self.app_dir)
        lyrebird = helpers.require_helper("lyrebird.exe", "Tor",
                                          self.app_dir)
        geoip = helpers.find_helper("geoip", self.app_dir)
        geoip6 = helpers.find_helper("geoip6", self.app_dir)
        for name, found in (("geoip", geoip), ("geoip6", geoip6)):
            if found is None:
                raise EngineError(
                    f"Tor bundle file {name} is not packaged in bin/",
                    code="HELPER_MISSING")
        data_root = paths.data_dir() / "engines" / "tor"
        stamp = f"{os.getpid()}-{int(time.time() * 1000)}"
        data_dir = data_root / f"data-{stamp}"
        data_dir.mkdir(parents=True, exist_ok=True)
        daemon_port = helpers.free_port()
        control_port = helpers.free_port()
        password = os.urandom(18).hex()
        fragment_relay = None
        fragment_port = 0
        if fragment:
            fragment_relay = _SocksRelay(fragment=True)
            try:
                fragment_port = fragment_relay.start()
            except OSError:
                fragment_relay = None
        notice_log = data_root / f"notice-{stamp}.log"
        lines = [
            f"DataDirectory {data_dir}",
            f"SocksPort 127.0.0.1:{daemon_port}",
            f"ControlPort 127.0.0.1:{control_port}",
            f"HashedControlPassword {_hashed_control_password(password)}",
            f"GeoIPFile {geoip}",
            f"GeoIPv6File {geoip6}",
            "UseBridges 1",
            f"ClientTransportPlugin webtunnel exec {lyrebird}"
            + (f" Socks5Proxy=127.0.0.1:{fragment_port}"
               if fragment_port else ""),
        ]
        lines += [f"Bridge {bridge.line}" for bridge in batch]
        if len(batch) >= 2:
            lines.append("NumEntryGuards 2")
        if lock:
            lines.append(f"ExitNodes {{{lock.lower()}}}")
            lines.append("StrictNodes 1")
        lines += ["ConfluxEnabled 1", "FetchDirInfoEarly 1",
                  "SafeLogging 1", f"Log notice file {notice_log}"]
        lines += advanced.torrc_extra_lines(
            self.store.settings, lock=lock)
        torrc = data_root / f"torrc-{stamp}"
        torrc.write_text("\n".join(lines) + "\n", encoding="utf-8")
        self._daemon_port = daemon_port
        self._control_port = control_port
        self._control_password = password
        self._fragment = fragment_relay
        self._proc = ManagedProcess([str(tor_exe), "-f", str(torrc)],
                                    log=self.log)
        batch_deadline = min(deadline, time.monotonic() + 90.0)
        percent = -1
        last_progress = time.monotonic()
        pt_crashes = 0
        last_problem = ""
        offset = 0
        while True:
            if cancel.is_set():
                raise EngineError("Tor start cancelled", code="CANCELLED")
            if not self._proc.running:
                raise EngineError(
                    "Tor daemon exited during bootstrap"
                    + (f": {last_problem}" if last_problem else ""),
                    code="START_FAILED")
            try:
                text = notice_log.read_text(encoding="utf-8",
                                            errors="replace")
            except OSError:
                text = ""
            if len(text) > offset:
                chunk, offset = text[offset:], len(text)
                for line in chunk.splitlines():
                    match = re.search(r"Bootstrapped (\d+)%", line)
                    if match and int(match.group(1)) != percent:
                        percent = int(match.group(1))
                        last_progress = time.monotonic()
                        self.progress(f"Tor bootstrap {percent}%")
                    lower = line.lower()
                    if fragment and "proxy" in lower and any(
                            word in lower for word in (
                                "not supported", "could not configure",
                                "refused")):
                        raise _FragmentRefused(line)
                    if "managed proxy" in lower and "terminated" in lower:
                        pt_crashes += 1
                        if fragment and pt_crashes >= 3:
                            raise _FragmentRefused(
                                "WebTunnel transport crash-looped with "
                                "fragment proxy")
                    if "[warn]" in lower or "[err]" in lower:
                        last_problem = helpers.sanitize_line(line)
            if percent >= 100:
                break
            now = time.monotonic()
            if percent >= 0 and now - last_progress > 25:
                raise EngineError(
                    f"Tor bootstrap stalled at {percent}%"
                    + (f": {last_problem}" if last_problem else ""),
                    code="START_FAILED")
            if now >= batch_deadline:
                raise EngineError(
                    f"Tor bootstrap timed out at {max(percent, 0)}%"
                    + (f": {last_problem}" if last_problem else ""),
                    code="START_FAILED")
            time.sleep(0.25)
        if not helpers.socks_greeting_ok(daemon_port):
            raise EngineError(
                f"Tor bootstrapped but SOCKS 127.0.0.1:{daemon_port} "
                "does not answer", code="START_FAILED")
        if self.direct_legs_allowed:
            split = _SocksRelay(daemon_port=daemon_port)
            split.start()
            self._split = split
            self.progress("Tor directory/circuits ready; tunnel up "
                          "(domestic split on)")
        else:
            self._split = None
            self.progress("Tor directory/circuits ready; tunnel up "
                          "(Kill Switch: daemon SOCKS direct, no "
                          "in-process split relay)")

    def _control(self, command: str) -> str:
        import socket as _socket
        if not self._control_port:
            raise EngineError("Tor control unknown", code="START_FAILED")
        with _socket.create_connection(
                ("127.0.0.1", self._control_port), timeout=3) as sock:
            sock.settimeout(3)

            def send(line: str) -> str:
                sock.sendall((line + "\r\n").encode())
                reply = b""
                while True:
                    chunk = sock.recv(4096)
                    if not chunk:
                        break
                    reply += chunk
                    text = reply.decode("utf-8", "replace")
                    if "\n250 " in text or text.startswith("250 ") \
                            or "\n5" in text:
                        break
                return reply.decode("utf-8", "replace")

            auth = send(f'AUTHENTICATE "{self._control_password}"')
            if not auth.startswith("250"):
                raise EngineError("Tor control auth failed",
                                  code="START_FAILED")
            return send(command)

    def probe_traffic(self, timeout: float = 30.0) -> float:
        # Proof rides the daemon SOCKS directly (split would send the
        # trace host direct only if domestic — it is not — but the
        # daemon path is the unambiguous engine path).
        trace = self.trace_fetcher(self._daemon_port, timeout)
        self._trace = trace
        self.store.update_status(ping_ms=trace.ping_ms, exit_ip=trace.ip,
                                 exit_country=trace.country)
        return trace.ping_ms

    def prove_exit(self, timeout: float = 30.0,
                   retry: bool = False) -> proof.TraceResult:
        attempt = self._prove_attempts
        self._prove_attempts += 1
        if retry or attempt > 0:
            self.progress("exit not proven; requesting new Tor circuit")
            try:
                self._control("SIGNAL NEWNYM")
            except Exception:
                pass
            time.sleep(1.5)
            self._trace = None
        if self._trace is not None:
            return self._trace
        trace = self.trace_fetcher(self._daemon_port, timeout)
        self._trace = trace
        self.store.update_status(exit_ip=trace.ip,
                                 exit_country=trace.country,
                                 ping_ms=trace.ping_ms)
        if trace.verifiable and self._used_batch:
            self.store.remember(
                last_good_bridge=self._used_batch[0].line)
        return trace

    def _stop_internal(self) -> None:
        if self._split is not None:
            self._split.stop()
            self._split = None
        proc, self._proc = self._proc, None
        if proc is not None and proc.running:
            try:
                self._control("SIGNAL SHUTDOWN")
            except Exception:
                pass
            if proc.wait(2.0) is None:
                proc.stop(timeout=2.0)
            else:
                proc.stop(timeout=0.5)
        if self._fragment is not None:
            self._fragment.stop()
            self._fragment = None
        self._daemon_port = 0
        self._control_port = 0

    def stop(self):
        self._stop_internal()
        super().stop()

    def running(self) -> bool:
        return (self.session is not None and self._proc is not None
                and self._proc.running)


# ---------------------------------------------------------------------
# Geph (official geph5-client, free account by proof of work)
# ---------------------------------------------------------------------
# Broker routes/keys verbatim from geph5-app default-config.yaml at
# geph5-client-v0.5.5, as carried by the current Windows core
# (geph_engine.cpp). Public broker material only; the account secret
# is DPAPI-encrypted on disk and never logged or stored in the store.
_GEPH_BROKER = {
    "broker": {"priority_race": {
        "1500": {"aws_lambda": {
            "function_name": "geph-lambda-bouncer", "region": "us-east-1",
            "obfs_key": "855MJGAMB58MCPJBB97NADJ36D64WM2T:C4TN2M1H68VNMRVCCH57GDV2C5VN6V3RB8QMWP235D0P4RT2ACV7GVTRCHX3EC37"}},
        "1000": {"fronted": {"front": "https://gcore.com/",
                             "host": "broker-gcore.geph.io"}},
        "0": {"fronted": {"front": "https://fonts.bunny.net/",
                          "host": "geph-broker-d5ff98b7.b-cdn.net"}},
        "500": {"fronted": {"front": "https://www.cdn77.com/",
                            "host": "1826209743.rsc.cdn77.org"}},
    }},
    "tunneled_broker": {"direct": "https://broker.geph.io"},
    "broker_keys": {
        "master": "88c1d2d4197bed815b01a22cadfc6c35aa246dddb553682037a118aebfaa3954",
        "mizaru_free": "0558216cbab7a9c46f298f4c26e171add9af87d0694988b8a8fe52ee932aa754",
        "mizaru_plus": "cf6f58868c6d9459b3a63bc2bd86165631b3e916bad7f62b578cd9614e0bcb3b",
        "mizaru_bw": "3082010a0282010100d0ae53a794ea37bf2e100cb3a872177ec6c11e8375fdcbf92960ce0293465674eb1426a1841b7622a58979a5ff3f8aa2301a621545e9b90bb39d1a6bfda19d6ca1aae74a3192ddfd2b9558eb652c3c2c22f42bdde272852fb67d93cae5846213512c474bf799844aee019bf718f6fa64223be06364459fc8dec66796b141d450d730c4fffe1cac7df8f05591560afa44bcf274f6c0e2303b39c21ab09d19b459ee594512b8341f3d407c026e2509f42c6d89f82f6a3a36fd5c05ad423cd99ad39089403eb9122ea60ef6648afff65438e8e26ce41fa55b9b18741965c77a627bae947bd38fc345e9adab42d6c458f6e194e4232cfd3f04924d5a5e932fe769610203010001",
    },
}


def geph_config(secret: str, exit_constraint: str, dry_run: bool,
                socks_port: int, control_port: int,
                cache_file: Path) -> dict:
    if not exit_constraint:
        constraint: object = "auto"
    elif "|" in exit_constraint:
        country, city = exit_constraint.split("|", 1)
        constraint = {"country_city": [country.upper(), city]}
    else:
        constraint = {"country": exit_constraint.upper()}
    config = {
        "socks5_listen": (f"127.0.0.1:{socks_port}"
                          if socks_port > 0 else None),
        "http_proxy_listen": None,
        "pac_listen": None,
        "control_listen": f"127.0.0.1:{control_port}",
        "control_listen_unix": None,
        "exit_constraint": constraint,
        "allow_direct": not dry_run,
        "cache": str(cache_file).replace("\\", "/"),
        "port_forward": [],
        "spoof_dns": False,
        "passthrough_china": False,
        "allow_lan": True,
        "dry_run": dry_run,
        "credentials": {"secret": secret},
        "sess_metadata": {"filter": {"nsfw": False, "ads": False}},
        "task_limit": None,
    }
    config.update(json.loads(json.dumps(_GEPH_BROKER)))
    return config


@dataclass
class GephExit:
    country: str
    city: str = ""
    load: float = 0.0
    category: str = "core"
    levels: frozenset = frozenset()

    def allows(self, plus: bool) -> bool:
        return not self.levels or ("Plus" if plus else "Free") in self.levels


def parse_geph_exits(net_status: object) -> list[GephExit]:
    exits: list[GephExit] = []
    if not isinstance(net_status, dict):
        return exits
    raw = net_status.get("exits")
    if not isinstance(raw, dict):
        return exits
    for tuple_value in raw.values():
        if not isinstance(tuple_value, list) or len(tuple_value) < 2:
            continue
        desc = tuple_value[1]
        if not isinstance(desc, dict):
            continue
        country = str(desc.get("country") or "").upper()
        if len(country) != 2:
            continue
        category, levels = "core", frozenset()
        if len(tuple_value) >= 3 and isinstance(tuple_value[2], dict):
            meta = tuple_value[2]
            category = str(meta.get("category") or "core") or "core"
            raw_levels = meta.get("allowed_levels")
            if isinstance(raw_levels, list):
                levels = frozenset(str(v) for v in raw_levels if v)
        load = desc.get("load")
        exits.append(GephExit(
            country=country, city=str(desc.get("city") or ""),
            load=float(load) if isinstance(load, (int, float)) else 0.0,
            category=category, levels=levels))
    return exits


def _dpapi_protect(data: bytes) -> bytes:
    import ctypes
    from ctypes import wintypes

    class Blob(ctypes.Structure):
        _fields_ = [("cbData", wintypes.DWORD),
                    ("pbData", ctypes.POINTER(ctypes.c_byte))]

    buffer = ctypes.create_string_buffer(data, len(data))
    source = Blob(len(data), ctypes.cast(buffer, ctypes.POINTER(
        ctypes.c_byte)))
    dest = Blob()
    if not ctypes.windll.crypt32.CryptProtectData(
            ctypes.byref(source), "TipFree Geph", None, None, None, 0,
            ctypes.byref(dest)):
        raise EngineError("could not encrypt the Geph account (DPAPI)",
                          code="START_FAILED")
    try:
        return ctypes.string_at(dest.pbData, dest.cbData)
    finally:
        ctypes.windll.kernel32.LocalFree(dest.pbData)


def _dpapi_unprotect(data: bytes) -> bytes:
    import ctypes
    from ctypes import wintypes

    class Blob(ctypes.Structure):
        _fields_ = [("cbData", wintypes.DWORD),
                    ("pbData", ctypes.POINTER(ctypes.c_byte))]

    buffer = ctypes.create_string_buffer(data, len(data))
    source = Blob(len(data), ctypes.cast(buffer, ctypes.POINTER(
        ctypes.c_byte)))
    dest = Blob()
    if not ctypes.windll.crypt32.CryptUnprotectData(
            ctypes.byref(source), None, None, None, None, 0,
            ctypes.byref(dest)):
        return b""
    try:
        return ctypes.string_at(dest.pbData, dest.cbData)
    finally:
        ctypes.windll.kernel32.LocalFree(dest.pbData)


class _GephControl:
    def __init__(self, port: int):
        self.port = port

    def reachable(self) -> bool:
        import socket as _socket
        try:
            with _socket.create_connection(("127.0.0.1", self.port),
                                           timeout=1):
                return True
        except OSError:
            return False

    def call(self, method: str, params, timeout: float = 15.0):
        import socket as _socket
        request = json.dumps({"jsonrpc": "2.0", "method": method,
                              "params": params, "id": 1}) + "\n"
        try:
            with _socket.create_connection(
                    ("127.0.0.1", self.port), timeout=timeout) as sock:
                sock.settimeout(timeout)
                sock.sendall(request.encode())
                data = b""
                while b"\n" not in data and len(data) < 16 * 1024 * 1024:
                    chunk = sock.recv(65536)
                    if not chunk:
                        break
                    data += chunk
        except OSError as exc:
            raise EngineError(f"Geph control unreachable: {exc}",
                              code="START_FAILED") from exc
        try:
            answer = json.loads(data.split(b"\n", 1)[0])
        except ValueError as exc:
            raise EngineError("Geph control answer not JSON",
                              code="START_FAILED") from exc
        if isinstance(answer, dict) and isinstance(
                answer.get("error"), dict):
            message = helpers.sanitize_line(
                str(answer["error"].get("message") or "error"))
            raise EngineError(f"Geph: {message}", code="START_FAILED")
        return answer.get("result") if isinstance(answer, dict) else None

    def call_ok(self, method: str, params, timeout: float = 15.0):
        result = self.call(method, params, timeout)
        if isinstance(result, dict) and len(result) == 1:
            if "Ok" in result:
                return result["Ok"]
            if "Err" in result:
                raise EngineError("Geph broker error", code="START_FAILED")
        return result

    def stop(self) -> None:
        try:
            self.call("stop", [], timeout=2)
        except Exception:
            pass


class GephCoordinator(BaseCoordinator):
    key = "geph"
    label = "Geph"
    scan_timeout = 240.0
    start_timeout = 150.0

    def __init__(self, **kw):
        super().__init__(**kw)
        self._proc: ManagedProcess | None = None
        self._control: _GephControl | None = None
        self._config_file: Path | None = None
        self._selected_exit = ""

    def helper_paths(self) -> list[Path]:
        found = helpers.find_helper("geph5-client.exe", self.app_dir)
        return [found] if found else []

    def _dir(self) -> Path:
        folder = paths.data_dir() / "engines" / "geph"
        folder.mkdir(parents=True, exist_ok=True)
        return folder

    def _read_secret(self) -> str:
        try:
            data = (self._dir() / "geph-account.bin").read_bytes()
        except OSError:
            return ""
        if not data:
            return ""
        if sys.platform == "win32":
            plain = _dpapi_unprotect(data)
        else:
            plain = b""  # DPAPI only; never plaintext fallback
        digits = "".join(c for c in plain.decode("ascii", "ignore")
                         if c.isdigit())
        return digits if 16 <= len(digits) <= 40 else ""

    def _save_secret(self, secret: str) -> None:
        if sys.platform != "win32":
            raise EngineError(
                "Geph account storage needs Windows DPAPI",
                code="START_FAILED")
        (self._dir() / "geph-account.bin").write_bytes(
            _dpapi_protect(secret.encode()))

    @staticmethod
    def _cache_tag(secret: str) -> str:
        return hashlib.sha256(
            (secret or "anon").encode()).hexdigest()[:16]

    def _launch(self, secret: str, exit_constraint: str, dry_run: bool,
                socks_port: int, tag: str):
        exe = helpers.require_helper("geph5-client.exe", "Geph",
                                     self.app_dir)
        control_port = helpers.free_port()
        folder = self._dir()
        cache = folder / ("cache-query" if dry_run
                          else f"cache-{self._cache_tag(secret)}")
        config = geph_config(secret, exit_constraint, dry_run, socks_port,
                             control_port, cache)
        config_file = folder / f"config-{tag}.json"
        tmp = config_file.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(config), encoding="utf-8")
        tmp.replace(config_file)
        proc = ManagedProcess([str(exe), "--config", str(config_file)],
                              log=self.log, secret=secret)
        return proc, _GephControl(control_port), config_file

    def _await_control(self, proc, control, config_file, deadline,
                       cancel) -> _GephControl:
        limit = min(deadline, time.monotonic() + 30)
        while time.monotonic() < limit:
            if cancel.is_set():
                raise EngineError("Geph start cancelled", code="CANCELLED")
            if not proc.running:
                raise EngineError(
                    f"Geph exited during startup: {proc.tail()}",
                    code="START_FAILED")
            if control.reachable():
                # Core read its config; it carries the secret, so it
                # does not stay on disk while running.
                try:
                    config_file.unlink()
                except OSError:
                    pass
                return control
            time.sleep(0.25)
        raise EngineError(
            f"Geph control port did not come up: {proc.tail()}",
            code="START_FAILED")

    @staticmethod
    def _stop_process(proc, control, config_file) -> None:
        if config_file is not None:
            try:
                config_file.unlink()
            except OSError:
                pass
        if control is not None:
            control.stop()
        if proc is not None:
            proc.stop(timeout=2.0)

    def scan(self, lock, cancel):
        self.set_phase("scan", "Geph exit scan")
        wanted = (lock or "").upper()
        cached_countries = self.store.memory.get("countries") or []
        cached_at = float(self.store.memory.get("countries_at") or 0)
        if wanted and cached_countries and \
                wanted not in cached_countries and \
                time.time() - cached_at < 72 * 3600:
            detail = (f"no allowed Geph exit in {wanted} for this "
                      f"account (cached: {','.join(cached_countries)}); "
                      "rejected without scan")
            self.progress(detail)
            self.store.update_status(checked=0, total=0, accepted=0,
                                     selected="")
            return ScanOutcome(0, 0, 0, "", detail)
        deadline = time.monotonic() + self.scan_timeout
        secret = self._read_secret()
        proc, control, config_file = self._launch(
            secret, "", True, -1, "query")
        try:
            control = self._await_control(proc, control, config_file,
                                          deadline, cancel)
            config_file = None
            if not secret:
                self.progress("creating free Geph account (first time, "
                              "proof of work)")
                index = control.call_ok("start_registration", [],
                                        timeout=30)
                if not isinstance(index, (int, float)):
                    raise EngineError("Geph returned no registration index",
                                      code="START_FAILED")
                last_percent = -1
                while time.monotonic() < deadline:
                    if cancel.is_set():
                        raise EngineError("Geph account creation cancelled",
                                          code="CANCELLED")
                    poll = control.call_ok("poll_registration",
                                           [int(index)], timeout=10)
                    if isinstance(poll, dict):
                        fraction = poll.get("progress")
                        if isinstance(fraction, (int, float)):
                            percent = int(max(0.0, min(1.0, fraction))
                                          * 100)
                            if percent != last_percent:
                                last_percent = percent
                                self.progress(
                                    "free account proof of work "
                                    f"{percent}%")
                        raw_secret = poll.get("secret")
                        if isinstance(raw_secret, str) and raw_secret:
                            digits = "".join(
                                c for c in raw_secret if c.isdigit())
                            if not (16 <= len(digits) <= 40):
                                raise EngineError(
                                    "Geph returned a bad account code",
                                    code="START_FAILED")
                            secret = digits
                            break
                    time.sleep(1.5)
                if not secret:
                    raise EngineError(
                        "Geph free-account proof of work did not finish",
                        code="TIMEOUT")
                self._save_secret(secret)
                self.progress("free Geph account ready")
            plus = False
            try:
                info = control.call_ok(
                    "broker_rpc",
                    ["get_user_info_by_cred", [{"secret": secret}]],
                    timeout=20)
                if isinstance(info, dict):
                    expires = info.get("plus_expires_unix")
                    plus = isinstance(expires, (int, float)) \
                        and expires > time.time()
            except EngineError:
                plus = False  # unknown level = free, never claim Plus
            self.progress(f"Geph account level="
                          f"{'Plus' if plus else 'Free'}; scanning exits")
            net_status = control.call_ok("net_status", [], timeout=20)
            exits = parse_geph_exits(net_status)
            if not exits:
                raise EngineError("Geph net_status listed no exits",
                                  code="START_FAILED")
            allowed = [e for e in exits if e.allows(plus)]
            for entry in sorted(allowed, key=lambda e: e.load)[:6]:
                self.progress(f"exit {entry.country}/"
                              f"{entry.city or '-'} load={entry.load:.2f} "
                              f"category={entry.category}")
            countries = sorted({e.country for e in allowed})
            self.progress(f"exits={len(exits)} allowed={len(allowed)} "
                          f"countries={','.join(countries)}")
            wanted = (lock or "").upper()
            pool = [e for e in allowed
                    if not wanted or e.country == wanted]
            if not pool:
                detail = (f"no allowed Geph exit in "
                          f"{wanted or 'any country'} for this account "
                          f"(allowed: {','.join(countries)})")
                self.progress(detail + "; rejected before start")
                self.store.update_status(checked=len(exits),
                                         total=len(exits), accepted=0,
                                         selected="")
                return ScanOutcome(len(exits), len(exits), 0, "", detail)
            pool.sort(key=lambda e: (0 if e.category == "core" else 1,
                                     e.load))
            best = pool[0]
            selected = (f"{best.country}|{best.city}" if best.city
                        else best.country)
            self._selected_exit = selected
            self.progress(f"selected exit {best.country}/"
                          f"{best.city or '-'} load={best.load:.2f}")
            self.store.update_status(checked=len(exits), total=len(exits),
                                     accepted=min(len(pool), len(exits)),
                                     selected=selected)
            self.store.remember(selected_exit=selected,
                                countries=countries,
                                countries_at=int(time.time()))
            return ScanOutcome(
                len(exits), len(exits), min(len(pool), len(exits)),
                selected,
                f"geph exits={len(exits)} allowed={len(allowed)} "
                f"selected={best.country}/{best.city} "
                f"load={best.load:.2f}")
        finally:
            self._stop_process(proc, control, config_file)

    def start(self, outcome, lock, cancel):
        self.set_phase("start", "starting Geph")
        self.stop()
        secret = self._read_secret()
        if not secret:
            raise EngineError(
                "no Geph account yet; scan must run first (it creates "
                "the free account)", code="START_FAILED")
        exit_constraint = (outcome.selected or self._selected_exit
                           or str(self.store.settings.get("exit") or ""))
        socks_port = helpers.free_port()
        self.progress(f"starting Geph exit={exit_constraint or 'auto'}")
        proc, control, config_file = self._launch(
            secret, exit_constraint, False, socks_port, "tunnel")
        deadline = time.monotonic() + self.start_timeout
        try:
            control = self._await_control(proc, control, config_file,
                                          deadline, cancel)
            config_file = None
            last_state = ""
            connected = False
            while time.monotonic() < deadline:
                if cancel.is_set():
                    raise EngineError("Geph start cancelled",
                                      code="CANCELLED")
                if not proc.running:
                    raise EngineError(
                        f"Geph exited during start: {proc.tail()}",
                        code="START_FAILED")
                try:
                    info = control.call_ok("conn_info", [], timeout=4)
                except EngineError:
                    info = None
                if isinstance(info, dict):
                    state = str(info.get("state") or "")
                    if state and state != last_state:
                        last_state = state
                        self.progress(f"Geph session state={state}")
                    sessions = info.get("sessions")
                    if state == "Connected" and isinstance(
                            sessions, list) and sessions:
                        session = sessions[0] if isinstance(
                            sessions[0], dict) else {}
                        exit_info = session.get("exit") if isinstance(
                            session.get("exit"), dict) else {}
                        self.progress(
                            "Geph session connected exit="
                            f"{str(exit_info.get('country') or '').upper()}"
                            f"/{exit_info.get('city') or ''} protocol="
                            f"{session.get('protocol') or ''}")
                        connected = True
                        break
                time.sleep(0.5)
            if not connected:
                raise EngineError(
                    f"Geph did not open a session in time "
                    f"(state={last_state})", code="START_FAILED")
            if not helpers.socks_greeting_ok(socks_port):
                raise EngineError(
                    f"Geph session up but SOCKS 127.0.0.1:{socks_port} "
                    "does not answer", code="START_FAILED")
        except BaseException:
            self._stop_process(proc, control, config_file)
            raise
        self._proc, self._control = proc, control
        self._config_file = None
        self.session = Session(self.key, socks_port=socks_port,
                               detail=f"geph socks={socks_port} "
                                      f"exit={exit_constraint}")
        return self.session

    def stop(self):
        proc, control = self._proc, self._control
        self._proc, self._control = None, None
        if proc is not None or control is not None:
            self._stop_process(proc, control, self._config_file)
        self._config_file = None
        super().stop()

    def running(self) -> bool:
        return (self.session is not None and self._proc is not None
                and self._proc.running)


# ---------------------------------------------------------------------
# GameDNS: DNS-only (resolver race + DNS-only TUN), exit unchanged
# ---------------------------------------------------------------------
class GameDnsCoordinator(BaseCoordinator):
    key = "gamedns"
    label = "GameDNS"
    deliverable = frozenset()   # delivers no locked country, honestly
    scan_timeout = 60.0
    start_timeout = 30.0

    def __init__(self, **kw):
        super().__init__(**kw)
        self._ranked: list[scan.DnsRaceResult] = []

    def scan(self, lock, cancel):
        self.set_phase("scan", "GameDNS resolver race")
        disabled = set(self.store.settings.get("disabled_defaults") or [])
        servers = [s for s in scan.DEFAULT_DNS_SERVERS
                   if s.ip not in disabled]
        for entry in self.store.settings.get("servers") or []:
            if isinstance(entry, dict) and entry.get("ip"):
                servers.append(scan.DnsServer(
                    str(entry["ip"]), str(entry.get("name") or entry["ip"]),
                    "user"))
        domains = [d for d in (self.store.settings.get("domains") or [])
                   if isinstance(d, str) and "." in d] \
            or list(scan.DEFAULT_DNS_DOMAINS)
        ranked = scan.race_dns(servers, domains, progress=self.progress,
                               cancel=cancel)
        self._ranked = ranked
        selected = ranked[0].server.ip if ranked else ""
        detail = (f"resolvers={len(servers)} answering={len(ranked)} "
                  f"selected={selected or '-'}"
                  + (f" {ranked[0].server.name} "
                     f"{ranked[0].median_ms:.0f}ms" if ranked else ""))
        self.store.update_status(checked=len(servers), total=len(servers),
                                 accepted=len(ranked), selected=selected)
        return ScanOutcome(len(servers), len(servers), len(ranked),
                           selected, detail)

    def start(self, outcome, lock, cancel):
        self.set_phase("start", "starting GameDNS (DNS-only)")
        if not outcome.selected:
            raise EngineError("GameDNS race found no answering resolver",
                              code="START_FAILED")
        # Real DNS traffic through the winner before anything claims up.
        domains = list(scan.DEFAULT_DNS_DOMAINS)
        answered = [proof.dns_probe(outcome.selected, domain, 2.0)
                    for domain in domains[:3]]
        if not any(ms is not None for ms in answered):
            raise EngineError(
                f"GameDNS winner {outcome.selected} stopped answering",
                code="START_FAILED")
        self.session = Session(
            self.key, socks_port=0, dns_server=outcome.selected,
            detail=f"gamedns resolver={outcome.selected} (DNS-only; "
                   "exit IP/country unchanged)")
        self.store.remember(resolver=outcome.selected)
        return self.session

    def probe_traffic(self, timeout: float = 15.0) -> float:
        if self.session is None or not self.session.dns_server:
            raise EngineError("GameDNS is not running",
                              code="TRAFFIC_FAILED")
        samples = [proof.dns_probe(self.session.dns_server, domain, 2.0)
                   for domain in scan.DEFAULT_DNS_DOMAINS[:3]]
        good = [ms for ms in samples if ms is not None]
        if not good:
            raise EngineError("GameDNS resolver stopped answering",
                              code="TRAFFIC_FAILED")
        ping = sorted(good)[(len(good) - 1) // 2]
        self.store.update_status(ping_ms=ping)
        return ping

    def prove_exit(self, timeout: float = 15.0,
                   retry: bool = False) -> proof.TraceResult:
        # DNS-only: the exit is the real, unchanged direct exit.
        trace = proof.fetch_trace_direct(timeout)
        self._trace = trace
        self.store.update_status(exit_ip=trace.ip,
                                 exit_country=trace.country)
        return trace



# ---------------------------------------------------------------------
# Xray (restored 3.2.7): auto alive-config feed + user link/subscription
# ---------------------------------------------------------------------
class XrayCoordinator(BaseCoordinator):
    """Xray-core helper with ranked configs and ordered fallback.

    Scan: user link/subscription from the engine store when set,
    otherwise the public auto alive-config feeds; candidates are
    probed (real TCP/TLS) and ranked. Start tries ranked configs in
    order until the SOCKS inbound answers; the facade then proves
    real traffic + exit before anything claims connected.
    """
    key = "xray"
    label = "Xray"
    scan_timeout = 90.0
    start_timeout = 120.0

    def __init__(self, **kw):
        super().__init__(**kw)
        self._proc: ManagedProcess | None = None
        self._ranked: list[xray_links.XrayLink] = []
        self._active_link: xray_links.XrayLink | None = None

    def helper_paths(self) -> list[Path]:
        found = helpers.find_helper("xray.exe", self.app_dir)
        return [found] if found else []

    def scan(self, lock, cancel):
        self.set_phase("scan", "Xray config scan")
        settings = self.store.settings
        links: list[xray_links.XrayLink] = []
        for field in ("profiles", "bookmarks", "verified_configs"):
            for item in settings.get(field) or []:
                uri = item.get("uri") if isinstance(item, dict) else item
                if uri:
                    links += xray_links.parse_links(str(uri))
        user_link = str(settings.get("config_link") or "").strip()
        subscription = str(settings.get("subscription_url") or "").strip()
        if user_link:
            links += xray_links.parse_links(user_link)
            self.progress(f"Xray user config: {len(links)} link(s)")
        if not links and subscription:
            try:
                links = xray_links.parse_links(
                    xray_links.fetch_text(subscription))
                self.progress(f"Xray subscription: {len(links)} configs")
            except Exception as exc:
                self.progress(f"Xray subscription fetch failed: "
                              f"{str(exc)[:100]}")
        if not links:
            links = xray_links.fetch_auto_links(progress=self.progress)
        if cancel.is_set():
            raise EngineError("Xray scan cancelled", code="CANCELLED")
        if not links:
            self.store.update_status(checked=0, total=0, accepted=0,
                                     selected="")
            return ScanOutcome(0, 0, 0, "",
                               "no Xray configs from user/subscription/"
                               "auto feeds")
        operator = str(settings.get("operator") or "auto")
        ranked = xray_links.rank_links(
            links, limit=int(settings.get("probe_limit") or 60),
            operator=operator, progress=self.progress)
        self._ranked = ranked
        selected = ranked[0].label if ranked else ""
        self.store.update_status(checked=min(len(links), 60),
                                 total=len(links),
                                 accepted=len(ranked), selected=selected)
        detail = (f"configs={len(links)} reachable={len(ranked)} "
                  f"selected={selected or '-'}")
        return ScanOutcome(min(len(links), 60), len(links),
                           len(ranked), selected, detail)

    def start(self, outcome, lock, cancel):
        self.set_phase("start", "starting Xray")
        self.stop()
        if not self._ranked:
            raise EngineError("Xray scan found no reachable config",
                              code="SCAN_EMPTY")
        exe = helpers.require_helper("xray.exe", "Xray", self.app_dir)
        mux = bool(self.store.settings.get("mux"))
        attempts = int(self.store.settings.get("fallback_attempts") or 6)
        last_error = "no config tried"
        for link in self._ranked[:max(1, attempts)]:
            if cancel.is_set():
                raise EngineError("Xray start cancelled",
                                  code="CANCELLED")
            port = helpers.free_port()
            folder = paths.data_dir() / "engines" / "xray"
            folder.mkdir(parents=True, exist_ok=True)
            config_path = folder / "config.json"
            config = xray_links.build_config(link, port, mux=mux)
            ech_setting = self.store.settings.get("ech")
            if isinstance(ech_setting, dict):
                ech_value = (str(ech_setting.get("config_list") or "")
                             if ech_setting.get("enabled") else "")
            else:
                ech_value = str(ech_setting or "")
            plan = advanced.spoof_plan(
                str(self.store.settings.get("spoof_method") or "combined"),
                str(self.store.settings.get("fake_sni") or ""),
                ech=ech_value)
            config["tipfree_spoof"] = plan
            outbound = config["outbounds"][0]
            stream = outbound.setdefault("streamSettings", {})
            if plan.get("fragment"):
                stream["sockopt"] = {"tcpFastOpen": True}
            tls = stream.get("tlsSettings")
            if isinstance(tls, dict) and plan.get("ech"):
                tls["echConfigList"] = plan["ech"]
            if isinstance(tls, dict) and plan.get("fake_sni"):
                tls["serverName"] = plan["fake_sni"]
            tmp = config_path.with_suffix(".json.tmp")
            tmp.write_text(json.dumps(config), encoding="utf-8")
            tmp.replace(config_path)
            self.progress(f"Xray trying {link.label} "
                          f"({link.ms:.0f}ms)" if link.ms else
                          f"Xray trying {link.label}")
            proc = ManagedProcess(
                [str(exe), "run", "-c", str(config_path)],
                log=self.log, secret=link.credential)
            deadline = time.monotonic() + 12.0
            while time.monotonic() < deadline:
                if cancel.is_set():
                    proc.stop(timeout=2.0)
                    raise EngineError("Xray start cancelled",
                                      code="CANCELLED")
                if not proc.running:
                    break
                if helpers.socks_greeting_ok(port):
                    self._proc = proc
                    self._active_link = link
                    self.session = Session(
                        self.key, socks_port=port,
                        detail=f"xray socks={port} config={link.label}")
                    self.store.remember(selected_config=link.label)
                    return self.session
                time.sleep(0.2)
            last_error = (f"{link.label}: "
                          + (proc.tail(2) or "SOCKS did not answer"))
            proc.stop(timeout=2.0)
            self.progress(f"Xray config failed, next: {last_error[:140]}")
        raise EngineError(f"Xray configs all failed: {last_error}",
                          code="START_FAILED")

    def stop(self):
        proc, self._proc = self._proc, None
        if proc is not None:
            proc.stop(timeout=2.0)
        super().stop()

    def running(self) -> bool:
        return (self.session is not None and self._proc is not None
                and self._proc.running)


# ---------------------------------------------------------------------
# Facade: one connect/disconnect/switch contract over all engines,
# unified output + Kill Switch, Auto race, death monitor.
# ---------------------------------------------------------------------
@dataclass
class _Proven:
    coordinator: BaseCoordinator
    scan: ScanOutcome
    ping_ms: float
    trace: proof.TraceResult


class EngineCoordinator:
    """Real adapter behind the UI disc (replaces the branch-2 stub)."""

    def __init__(self, log: Log | None = None, output_manager=None,
                 kill_manager=None, detail: Detail | None = None,
                 app_dir: Path | None = None,
                 coordinators: dict | None = None,
                 owner_store: OwnerStore | None = None,
                 on_death: Callable[[str], None] | None = None,
                 on_heal: Callable[[dict], None] | None = None,
                 heal_backoff=(2.0, 5.0, 10.0, 20.0, 30.0)):
        self.log = log or (lambda _m: None)
        self.detail_cb = detail or (lambda _k, _m: None)
        self.app_dir = app_dir
        self.output = output_manager or output_mod.OutputManager(
            log=self.log)
        self.kill = kill_manager or killswitch.KillSwitchManager(
            log=self.log)
        self.store = owner_store or OwnerStore()
        self.on_death = on_death or (lambda _m: None)
        # Self-healing events for the UI: {phase: reconnecting|
        # reconnected|failed, attempt, message, result}.
        self.on_heal = on_heal or (lambda _e: None)
        self._heal_backoff = tuple(heal_backoff)
        self._heal_cancel = threading.Event()
        self._heal_thread: threading.Thread | None = None
        self._user_stop = False
        self._last_settings = None
        self._last_on_step = None
        self._connected_at = 0.0
        self._heal_streak = 0
        outer = OuterCore(log=self.log, app_dir=app_dir,
                          detail=self.detail_cb)
        self.outer = outer
        common = dict(log=self.log, detail=self.detail_cb,
                      app_dir=app_dir)
        self.coordinators: dict[str, BaseCoordinator] = coordinators or {
            "xray": XrayCoordinator(**common),
            "direct": DirectCoordinator(outer, **common),
            "pow": PowCoordinator(outer, **common),
            "tor": TorCoordinator(**common),
            "geph": GephCoordinator(**common),
            "clean_ip": CleanIpCoordinator(outer, **common),
            "gamedns": GameDnsCoordinator(**common),
        }
        self.auto_store = EngineStore("auto")
        self.memory = RouteMemory(self.auto_store)
        self.active: BaseCoordinator | None = None
        self.active_result: ConnectResult | None = None
        self._cancel = threading.Event()
        self._lock = threading.Lock()
        self._monitor_stop = threading.Event()
        self._monitor: threading.Thread | None = None
        self._kill_armed = False
        self._kill_error = ""
        self._race_backups: list = []

    # -- status for UI tiles --
    def kill_switch_status(self) -> str:
        if self.kill.running:
            return self.kill.status
        if self._kill_error:
            return "error"
        return self.kill.status

    def kill_switch_error(self) -> str:
        return self._kill_error or self.kill.last_error

    def traffic_totals(self):
        """Live sing-box byte totals while connected, else None."""
        getter = getattr(self.output, "traffic_totals", None)
        return getter() if callable(getter) else None

    def engine_status(self, key: str) -> dict:
        coord = self.coordinators.get(key)
        if coord is None:
            return {}
        status = coord.store.status
        return {"phase": status.phase, "detail": status.detail,
                "checked": status.checked, "total": status.total,
                "accepted": status.accepted, "selected": status.selected,
                "ping_ms": status.ping_ms,
                "exit_country": status.exit_country,
                "exit_ip": status.exit_ip,
                "last_error": status.last_error}

    # -- connect --
    def connect(self, settings, on_step: Callable[[str], None]
                ) -> ConnectResult:
        """Blocking connect (UI runs it on a worker thread).

        Steps reported live: scan -> engine -> traffic -> exit ->
        output. Raises EngineError with the honest reason; on ANY
        failure or cancel everything started is collected AND the
        Kill Switch is released, so a failed attempt never leaves
        the machine without internet (3.2.0/3.2.1 device bug: the
        guard stayed armed after every connect error and DNS died).
        The only sealed-without-tunnel state is a CONNECTED engine
        dying under the monitor; that stays sealed until the user
        disconnects or retries.
        """
        self._user_stop = False
        self._heal_cancel.set()  # a manual connect supersedes healing
        with self._lock:
            return self._connect_locked(settings, on_step)

    def _connect_locked(self, settings, on_step,
                        heal: bool = False) -> ConnectResult:
        if self.active is not None:
            if heal:
                # Collect the dead engine/output but keep the Kill
                # Switch guard sealed across the heal attempt.
                self._monitor_stop.set()
                self._stop_active_locked()
                try:
                    self.output.stop()
                except Exception:
                    pass
                self.active_result = None
            else:
                self._disconnect_locked("engine switch")
        import copy as _copy
        self._last_settings = _copy.copy(settings)
        self._last_on_step = on_step
        self._cancel = threading.Event()
        cancel = self._cancel
        self._kill_error = ""
        engine_key = settings.engine
        get_engine(engine_key)  # forbidden engines never start
        best_mode = (engine_key == "auto"
                     and settings.country == "BEST")
        lock = None if settings.country in ("auto", "BEST") else \
            settings.country.upper() if settings.country_lock else None
        mode = settings.connection_mode
        # Deliverability preflight BEFORE arming the Kill Switch or
        # touching the network in any way (3.2.0 device log: PoW+TR
        # was rejected only after the guard armed, and the guard
        # then stayed up and killed the whole connection).
        preflight_error = self._lock_preflight(engine_key, lock)
        if preflight_error is not None:
            self._release_kill_switch()
            raise preflight_error
        # Kill Switch first, in CONNECTING phase: everything except
        # TipFree.exe itself (in-process scans/PoW/DNS bootstrap) and
        # the helpers is hard-blocked from the first instant, so no
        # app can leak while engines bootstrap — and the bootstrap
        # itself is not sealed shut (3.2.0 device bug: scans all
        # accepted=0, Tor stuck at bootstrap 2%). Seal happens only
        # after real-traffic + exit proof and TUN output start.
        # Engines must know before bootstrap whether SEAL will cut
        # TipFree.exe direct legs (Tor relays) — see BaseCoordinator.
        ks_desired = bool(settings.kill_switch
                          and settings.connection_mode == "tun")
        for coord in self.coordinators.values():
            coord.direct_legs_allowed = not ks_desired
        try:
            self._arm_kill_switch(settings)
            if engine_key == "auto":
                proven = self._auto_race(settings, lock, cancel, on_step,
                                         best=best_mode)
            else:
                coord = self.coordinators[engine_key]
                proven = self._run_engine(coord, lock, cancel, on_step,
                                          auto=False)
            return self._finish_connect(settings, proven, lock, on_step)
        except BaseException:
            # Collect engine/output AND release the Kill Switch: a
            # failed/cancelled attempt must hand the internet back,
            # never leave WFP filters blocking everything.
            self._stop_active_locked()
            try:
                self.output.stop()
            except Exception:
                pass
            if heal and self._kill_armed and self.kill.running:
                # Between heal attempts the guard stays sealed: a
                # dead tunnel must never leak while we retry.
                try:
                    self.kill.set_tunnel(False)
                except Exception as exc:
                    self.log(f"kill switch seal failed: {exc}")
            else:
                self._release_kill_switch()
            raise

    def _lock_preflight(self, engine_key, lock) -> EngineError | None:
        """Impossible country lock -> Persian error, zero side effects."""
        if not lock:
            return None
        if engine_key != "auto":
            coord = self.coordinators[engine_key]
            if coord.deliverable is not None \
                    and lock not in coord.deliverable:
                detail = (f"«{coord.label}» نمی‌تواند خروجی {lock} "
                          "بدهد؛ قفل کشور را عوض کن یا موتور دیگری "
                          "انتخاب کن")
                coord.set_phase("error", detail)
                self.detail_cb(coord.key, detail)
                self.log(f"[{coord.key}] {detail}")
                return EngineError(detail, code="LOCK_UNDELIVERABLE")
            return None
        candidates = [self.coordinators[key] for key in
                      ("xray", "direct", "pow", "tor", "geph",
                       "clean_ip") if key in self.coordinators]
        if any(coord.deliverable is None or lock in coord.deliverable
               for coord in candidates):
            return None
        detail = (f"هیچ موتور رایگانی نمی‌تواند خروجی {lock} بدهد؛ "
                  "قفل کشور را عوض کن")
        self.detail_cb("auto", detail)
        self.log(f"[auto] {detail}")
        return EngineError(detail, code="LOCK_UNDELIVERABLE")

    def _release_kill_switch(self) -> None:
        """Drop WFP filters and restore the internet, best effort."""
        if self._kill_armed or self.kill.running:
            try:
                self.kill.stop()
            except Exception as exc:
                self.log(f"kill switch release failed: {exc}")
        self._kill_armed = False

    def _arm_kill_switch(self, settings) -> None:
        self._kill_armed = False
        desired = bool(settings.kill_switch
                       and settings.connection_mode == "tun")
        if self.kill.running and not desired:
            # A guard left blocking by a failed attempt must not leak
            # into a retry that no longer wants WFP cover.
            self.kill.stop()
            self.log("kill switch: released before retry without TUN "
                     "cover")
        if not settings.kill_switch:
            return
        if settings.connection_mode != "tun":
            self.log("kill switch: only arms in TUN mode; proceeding "
                     "without claiming WFP cover")
            self.detail_cb("kill", "Kill Switch needs TUN mode")
            return
        if self.kill.running:
            # Reuse the guard left sealed by a connected engine's death;
            # explicitly re-enter the connecting phase for this retry
            # (TUN sealed, TipFree bootstrap allowed, rest blocked).
            self.kill.begin_connect()
            self._kill_armed = True
            self.log("[kill] Kill Switch connecting phase "
                     "(bootstrap allowed, rest blocked)")
            self.detail_cb("kill", "Kill Switch connecting phase")
            return
        allowed = killswitch.allowed_helper_paths(self.app_dir)
        # The output core must exist for TUN anyway; require it in the
        # allow-list so the policy is complete before traffic starts.
        names = {p.name.lower() for p in allowed}
        if "sing-box.exe" not in names and sys.platform == "win32":
            self._kill_error = ("sing-box.exe is not packaged in bin/; "
                                "Kill Switch NOT active")
            raise EngineError(self._kill_error, code="HELPER_MISSING")
        if not allowed:
            self._kill_error = ("no engine helpers packaged in bin/; "
                                "Kill Switch NOT active")
            raise EngineError(self._kill_error, code="HELPER_MISSING")
        connect_app = killswitch.connect_app_path(self.app_dir)
        if connect_app is None and sys.platform == "win32" \
                and getattr(sys, "frozen", False):
            self._kill_error = ("TipFree.exe path not provable; Kill "
                                "Switch NOT active")
            raise EngineError(self._kill_error, code="HELPER_MISSING")
        try:
            self.kill.start(allowed, connect_app=connect_app)
        except killswitch.KillSwitchError as exc:
            self._kill_error = str(exc)
            raise EngineError(str(exc), code=exc.code) from exc
        self._kill_armed = True
        self.log("[kill] Kill Switch connecting phase "
                 "(bootstrap allowed, rest blocked)")
        self.detail_cb("kill", "Kill Switch connecting phase")

    def _run_engine(self, coord: BaseCoordinator, lock, cancel,
                    on_step, *, auto: bool) -> _Proven:
        label = coord.label
        if lock and coord.deliverable is not None \
                and lock not in coord.deliverable:
            detail = (f"«{label}» نمی‌تواند خروجی {lock} بدهد؛ "
                      "قفل کشور را عوض کن یا موتور دیگری انتخاب کن")
            coord.set_phase("error", detail)
            self.detail_cb(coord.key, detail)
            raise EngineError(detail, code="LOCK_UNDELIVERABLE")
        coord.store.update_status(
            attempts=coord.store.status.attempts + 1, last_error="")
        try:
            on_step("scan")
            coord.set_phase("scan")
            outcome = coord.scan(lock, cancel)
            if cancel.is_set():
                raise EngineError(f"{label} cancelled", code="CANCELLED")
            if outcome.accepted <= 0 and coord.key != "pow":
                detail = outcome.detail or "no candidate"
                coord.set_phase("error", detail)
                raise EngineError(f"{label}: {detail}",
                                  code="SCAN_EMPTY")
            if outcome.accepted <= 0:
                # PoW only: a dead scan slice must not kill the
                # engine (2026-12-21 log: 48/48 accepted=0 -> final
                # error, while the original fell back to Psiphon
                # alone and connected US).  start() owns the
                # outer search + Psiphon-alone fallback; traffic
                # and exit proof below still gate "connected".
                coord.progress(
                    "scan accepted=0; continuing to outer search + "
                    "Psiphon-alone fallback")
            on_step("engine")
            coord.set_phase("start")
            coord.start(outcome, lock, cancel)
            if cancel.is_set():
                raise EngineError(f"{label} cancelled", code="CANCELLED")
            on_step("traffic")
            coord.set_phase("traffic", "proving real traffic")
            ping = coord.probe_traffic()
            if cancel.is_set():
                raise EngineError(f"{label} cancelled", code="CANCELLED")
            coord.progress(f"real traffic verified ping={ping:.0f}ms")
            on_step("exit")
            coord.set_phase("exit", "proving exit country")
            trace = coord.prove_exit()
            ok, reason = proof.judge_exit(trace, lock)
            retries = 0
            while not ok and retries < 2:
                retries += 1
                coord.progress(f"exit rejected ({reason}); retry "
                               f"{retries}/2")
                trace = coord.prove_exit(retry=True)
                ok, reason = proof.judge_exit(trace, lock)
            if not ok:
                coord.set_phase("error", f"exit rejected: {reason}")
                raise EngineError(f"{label} exit rejected: {reason}",
                                  code="EXIT_REJECTED")
            coord.progress(f"exit proven {trace.country} {trace.ip} "
                           f"ping={ping:.0f}ms")
            coord.store.update_status(ping_ms=ping,
                                      exit_country=trace.country,
                                      exit_ip=trace.ip)
            return _Proven(coord, outcome, ping, trace)
        except BaseException as exc:
            if isinstance(exc, EngineError) and exc.code == "CANCELLED":
                # Normal race-loser/user cancel is not an error
                # (Android 3.0.38: last-error was a normal Tor cancel).
                coord.store.update_status(phase="idle", detail="",
                                          last_error="")
            elif not (isinstance(exc, EngineError)
                    and exc.code == "LOCK_UNDELIVERABLE"):
                coord.set_phase("error", str(exc))
                coord.store.update_status(last_error=str(exc))
            try:
                coord.stop()
            except Exception:
                pass
            raise

    # -- Auto quality + country ping cache (Android 3.0.41/42) --
    @staticmethod
    def _class_factor(key: str) -> float:
        if key == "tor":
            return 4.0
        if key == "gamedns":
            return 3.0
        if key == "geph":
            return 1.6
        return 1.0

    @classmethod
    def _quality_score(cls, key: str, ping_ms: float) -> float:
        return float(ping_ms) * cls._class_factor(key)

    def _record_country_ping(self, country, engine, ping_ms) -> None:
        country = str(country or "").upper()
        if len(country) != 2 or country in ("IR", "T1") \
                or not ping_ms or ping_ms <= 0:
            return
        cache = self.auto_store.memory.get("country_pings")
        if not isinstance(cache, dict):
            cache = {}
        old = cache.get(country)
        now = int(time.time())
        if isinstance(old, dict) and \
                now - int(old.get("at") or 0) < 72 * 3600 and \
                self._quality_score(str(old.get("engine") or ""),
                                    float(old.get("ping") or 1e9)) \
                <= self._quality_score(engine, float(ping_ms)):
            return
        cache[country] = {"engine": engine, "ping": float(ping_ms),
                          "at": now}
        if len(cache) > 32:
            for k in sorted(cache, key=lambda k: cache[k].get("at", 0)
                            )[:len(cache) - 32]:
                del cache[k]
        self.auto_store.memory["country_pings"] = cache
        self.auto_store.save()

    def _best_target(self):
        """(country, exploring, cached_ping) — GB/FR/DE/NL bounded
        exploration, one country per connect, else best fresh."""
        cache = self.auto_store.memory.get("country_pings")
        if not isinstance(cache, dict):
            cache = {}
        now = int(time.time())
        def fresh(code):
            e = cache.get(code)
            return isinstance(e, dict) and \
                now - int(e.get("at") or 0) < 72 * 3600
        for code in ("GB", "FR", "DE", "NL"):
            if not fresh(code):
                e = cache.get(code) or {}
                return code, True, e.get("ping")
        best = min(cache.items(), key=lambda kv: self._quality_score(
            str(kv[1].get("engine") or ""),
            float(kv[1].get("ping") or 1e9)))
        return best[0], False, best[1].get("ping")

    def _auto_race(self, settings, lock, cancel, on_step,
                   best: bool = False) -> _Proven:
        fingerprint = network_fingerprint()
        remembered = self.memory.lookup(fingerprint, lock)
        remembered_engine = (remembered or {}).get("engine", "")
        if remembered_engine not in self.coordinators:
            remembered_engine = ""  # removed engine: never resurrect
        if remembered_engine:
            self.log(f"[auto] remembered healthy route: "
                     f"{remembered_engine} (re-proving, never trusted)")
            self.detail_cb("auto", f"remembered route {remembered_engine}")
        if best:
            target, exploring, cached_ping = self._best_target()
            lock = target
            self.log(
                f"[auto] best-country: target {target} "
                + ("(exploring, one country per connect)"
                   if exploring else
                   f"(best cached ping {float(cached_ping):.0f}ms)")
                + "; direct/IR excluded")
            self.detail_cb("auto", f"best-country target {target}")
        candidate_keys = (("xray", "pow", "tor", "geph") if best else
                          ("xray", "direct", "pow", "tor", "geph",
                           "clean_ip"))
        candidates = [self.coordinators[key] for key in candidate_keys
                      if key in self.coordinators]
        if best:
            for key in ("direct", "clean_ip", "gamedns"):
                coord = self.coordinators.get(key)
                if coord is not None:
                    detail = "direct/IR excluded from best-country Auto"
                    coord.set_phase("error", detail)
                    self.detail_cb(key, detail)
                    self.log(f"[auto] {coord.label}: {detail}")
        # Visible lock prefilter for every engine, even ones that
        # would never run because a group-mate won first.
        runnable: list[BaseCoordinator] = []
        for coord in candidates:
            if lock and coord.deliverable is not None \
                    and lock not in coord.deliverable:
                detail = f"«{coord.label}» نمی‌تواند خروجی {lock} بدهد"
                coord.set_phase("error", detail)
                self.detail_cb(coord.key, detail)
                self.log(f"[auto] {detail}; skipped up front")
            else:
                runnable.append(coord)
        if not runnable:
            raise EngineError(
                f"هیچ موتور رایگانی نمی‌تواند خروجی {lock} بدهد؛ "
                "قفل کشور را عوض کن",
                code="LOCK_UNDELIVERABLE")

        def order(coord: BaseCoordinator) -> int:
            if coord.key == remembered_engine:
                return 0
            if lock and lock != "IR":
                return 2 if coord.network_decided else 1
            return 1 if coord.key == "pow" else 2

        groups: dict[str, list[BaseCoordinator]] = {}
        for coord in sorted(runnable, key=order):
            groups.setdefault(coord.resource_group or coord.key,
                              []).append(coord)
        race_cancel = threading.Event()
        results: dict[str, _Proven | Exception] = {}
        results_lock = threading.Lock()
        done = threading.Event()

        def run_group(members: list[BaseCoordinator]) -> None:
            for coord in members:
                if race_cancel.is_set() or cancel.is_set():
                    return
                group_cancel = _LinkedEvent(cancel, race_cancel)
                try:
                    proven = self._run_engine(
                        coord, lock, group_cancel, on_step, auto=True)
                except BaseException as exc:  # noqa: BLE001 - race result
                    with results_lock:
                        results[coord.key] = exc
                    continue
                with results_lock:
                    results[coord.key] = proven
                done.set()
                return

        threads = [threading.Thread(target=run_group, args=(members,),
                                    name=f"auto-{name}", daemon=True)
                   for name, members in groups.items()]
        for thread in threads:
            thread.start()
        fast_ping = float(self.auto_store.settings.get(
            "fast_ping_ms", 2500))
        proven_list: list[_Proven] = []
        window_end: float | None = None
        while True:
            if cancel.is_set():
                race_cancel.set()
                raise EngineError("Auto connect cancelled",
                                  code="CANCELLED")
            with results_lock:
                fresh = [v for v in results.values()
                         if isinstance(v, _Proven)
                         and v not in proven_list]
                done_keys = set(results)
            proven_list.extend(fresh)
            alive = any(t.is_alive() for t in threads)
            if proven_list and window_end is None:
                first = min(proven_list, key=lambda p: self._quality_score(
                    p.coordinator.key, p.ping_ms))
                factor = self._class_factor(first.coordinator.key)
                pending = [c for c in runnable if c.key not in done_keys]
                faster_pending = any(
                    self._class_factor(c.key) < factor for c in pending)
                if not alive or (not faster_pending
                                 and first.ping_ms <= fast_ping):
                    break
                # Android quality window: Tor first proof waits for a
                # faster class (12s, 8s when slow), Geph 8s, slow
                # full-throughput 8s; never the old ~40s park.
                win_full = float(self.auto_store.settings.get(
                    "race_window_s", 12))
                win_mid = float(self.auto_store.settings.get(
                    "race_window_mid_s", 8))
                if factor >= 4.0:
                    window = win_mid if first.ping_ms > 2000 else win_full
                elif factor > 1.0 or first.ping_ms > fast_ping:
                    window = win_mid
                else:
                    break
                window_end = time.monotonic() + window
                self.log(
                    f"[auto] first proof {first.coordinator.label} "
                    f"ping={first.ping_ms:.0f}ms score="
                    f"{self._quality_score(first.coordinator.key, first.ping_ms):.0f}; "
                    f"quality window {window:.0f}s")
                self.detail_cb(
                    "auto",
                    f"proven ping={first.ping_ms:.0f}ms; race window "
                    f"{window:.0f}s")
            if proven_list and (not alive or (
                    window_end is not None
                    and time.monotonic() >= window_end)):
                break
            if not alive and not proven_list:
                break
            time.sleep(0.1)
        race_cancel.set()
        if not proven_list:
            errors = [f"{key}: {value}" for key, value in results.items()
                      if isinstance(value, Exception)]
            raise EngineError(
                "حالت خودکار وصل نشد؛ هیچ موتوری ترافیک واقعی ثابت نکرد"
                + (f" — {'؛ '.join(errors[:4])}" if errors else ""),
                code="AUTO_FAILED")
        proven_list.sort(key=lambda p: self._quality_score(
            p.coordinator.key, p.ping_ms))
        # One bounded second probe of the top two when close, so a
        # single lucky/unlucky sample does not decide the winner.
        if len(proven_list) >= 2:
            top = proven_list[:2]
            scores = [self._quality_score(p.coordinator.key, p.ping_ms)
                      for p in top]
            if scores[1] <= scores[0] * 2:
                for proven in top:
                    try:
                        sample = proven.coordinator.probe_traffic(
                            timeout=4.0)
                        proven.ping_ms = (proven.ping_ms + sample) / 2
                        self.log(
                            f"[auto] race re-probe "
                            f"{proven.coordinator.label} "
                            f"ping={sample:.0f}ms")
                    except Exception:
                        pass
                proven_list.sort(key=lambda p: self._quality_score(
                    p.coordinator.key, p.ping_ms))
        winner = proven_list[0]
        for proven in proven_list:
            self._record_country_ping(proven.trace.country,
                                      proven.coordinator.key,
                                      proven.ping_ms)
        self.log(f"[auto] winner {winner.coordinator.label} "
                 f"ping={winner.ping_ms:.0f}ms exit="
                 f"{winner.trace.country}")
        self.detail_cb("auto", f"winner {winner.coordinator.label} "
                               f"ping={winner.ping_ms:.0f}ms")
        # Backups stay proven until post-TUN proof passes; other
        # losers stop completely.
        self._race_backups = proven_list[1:]
        for coord in candidates:
            if all(coord is not p.coordinator for p in proven_list):
                try:
                    coord.stop()
                except Exception:
                    pass
        for thread in threads:
            thread.join(timeout=2)
        self.memory.store_route(
            fingerprint, lock, engine=winner.coordinator.key,
            exit_country=winner.trace.country, exit_ip=winner.trace.ip,
            ping_ms=winner.ping_ms, selected=winner.scan.selected)
        return winner

    def _finish_connect(self, settings, proven: _Proven, lock,
                        on_step) -> ConnectResult:
        coord = proven.coordinator
        on_step("output")
        coord.set_phase("output", "starting unified output")
        gateway_listen = gateway_network = ""
        if settings.gateway_lan:
            plan = gateway_mod.gateway_plan(True)
            if plan.get("ready"):
                gateway_listen = plan.get("listen", "")
                gateway_network = plan.get("network", "")
            else:
                self.log("gateway: no LAN address found; phone gateway "
                         "not started (explicit proxy only)")
        session = coord.session
        assert session is not None
        request = output_mod.OutputRequest.from_settings(
            settings, upstream_socks_port=session.socks_port,
            gateway_listen=gateway_listen,
            gateway_network=gateway_network,
            dns_server=getattr(session, "dns_server", ""))
        # Owner record: merge engine helpers before output mutation.
        self._record_helpers(coord)
        self._start_output(request)
        # Post-TUN proof through the output itself (original:
        # "TUN verified: DNS .., HTTPS .., exit .. (US)"): the
        # displayed ping is this in-tunnel proof, and a proven
        # backup engine is kept until it passes.
        display_ping = proven.ping_ms
        try:
            dns_started = time.monotonic()
            with proof.socks_connect(request.listen_port,
                                     "one.one.one.one", 443,
                                     timeout=6.0):
                pass
            dns_ms = (time.monotonic() - dns_started) * 1000
            https_started = time.monotonic()
            trace = proof.fetch_exit_via_socks(request.listen_port,
                                               timeout=6.0)
            https_ms = (time.monotonic() - https_started) * 1000
            if trace.verifiable:
                display_ping = https_ms
                proven.trace = trace
                self.log(
                    f"{settings.connection_mode.upper()} verified: "
                    f"DNS {dns_ms:.0f} ms, HTTPS {https_ms:.0f} ms, "
                    f"exit {trace.ip} ({trace.country})")
                self._record_country_ping(trace.country, coord.key,
                                          https_ms)
            else:
                raise proof.ProofError(
                    f"exit unverifiable ({trace.country or 'missing'})")
        except Exception as exc:
            self.log(f"output verify note: {exc}")
            backups = getattr(self, "_race_backups", [])
            # A refused local inbound is an output problem, not an
            # engine problem: switching engines cannot fix it.
            if backups and "refused" not in str(exc).lower():
                backup = backups.pop(0)
                self._race_backups = backups
                self.log(
                    f"[auto] post-TUN proof failed; switching to "
                    f"proven backup {backup.coordinator.label}")
                try:
                    coord.stop()
                except Exception:
                    pass
                try:
                    self.output.stop()
                except Exception:
                    pass
                return self._finish_connect(settings, backup, lock,
                                            on_step)
        # Proof passed (or no backup): collect backups now.
        for backup in getattr(self, "_race_backups", []):
            try:
                backup.coordinator.stop()
            except Exception:
                pass
        self._race_backups = []
        if self._kill_armed:
            if settings.connection_mode == "tun":
                # Proof done + TUN up: atomically drop the TipFree.exe
                # bootstrap permit and permit the TUN interface.
                self.kill.seal_connected()
                self.log("[kill] Kill Switch sealed — TUN + helpers only")
                self.detail_cb("kill",
                               "Kill Switch sealed — TUN + helpers only")
        coord.set_phase("connected",
                        f"connected via {coord.label} "
                        f"{proven.trace.country} {proven.trace.ip}")
        self._post_connect_warm(coord, request, proven)
        self.active = coord
        self.active_result = ConnectResult(
            engine=coord.key, exit_country=proven.trace.country,
            exit_ip=proven.trace.ip, ping_ms=display_ping,
            detail=session.detail)
        self._connected_at = time.monotonic()
        self._connected_ping = display_ping
        self._start_monitor()
        return self.active_result

    def _post_connect_warm(self, coord, request, proven) -> None:
        """Page Turbo + DNS warm at the exit (original stages),
        background and best-effort after post-TUN proof."""
        socks_port = coord.session.socks_port if coord.session else 0
        if not socks_port:
            return

        def work():
            try:
                primed, total = proof.warm_exit(
                    socks_port, names=proof.WARM_NAMES[:6])
                if primed:
                    self.log("Page Turbo primed the "
                             + ("PoW exit" if coord.key == "pow"
                                else "exit"))
                primed, total = proof.warm_exit(socks_port)
                self.log(f"DNS warm: {primed}/{total} names "
                         "primed at the exit")
            except Exception as exc:
                self.log(f"DNS warm note: {exc}")

        threading.Thread(target=work, name="post-connect-warm",
                         daemon=True).start()

    def _start_output(self, request) -> None:
        """Start unified output; TUN gets the stack/MTU repair ladder.

        The Kill Switch (when armed) stays blocking across attempts, so
        a failed TUN stack never opens a direct leak while retrying.
        Helper/admin/config errors are not retried: another stack
        cannot fix a missing binary or missing elevation.
        """
        try:
            self.output.start(request)
            return
        except Exception as exc:
            message = str(exc).lower()
            if request.mode != "tun" or any(
                    marker in message for marker in (
                        "not packaged", "administrator",
                        "config check failed", "out of range",
                        "invalid", "unknown")):
                raise
            last_error = exc
            self.log(f"output TUN start failed ({exc}); trying repair "
                     "ladder")
        for stack, mtu in output_mod.TUN_ATTEMPTS:
            if (stack, mtu) == (request.stack, request.mtu):
                continue
            retry = replace(request, stack=stack, mtu=mtu)
            self.detail_cb("output",
                           f"TUN repair attempt stack={stack} mtu={mtu}")
            try:
                self.output.start(retry)
                self.log(f"output TUN repaired with stack={stack} "
                         f"mtu={mtu}")
                return
            except Exception as exc:
                last_error = exc
                self.log(f"output TUN repair stack={stack} mtu={mtu} "
                         f"failed: {exc}")
        raise last_error

    def _record_helpers(self, coord: BaseCoordinator) -> None:
        record = self.store.read_or_none()
        if record is None or record.get("pid") != os.getpid():
            record = new_record("engine")
        helpers_list = []
        for path in coord.helper_paths():
            helpers_list.append({"pid": 0, "create_time": 0,
                                 "exe": path.name})
        # Real pids are recorded by OutputManager for sing-box; engine
        # helpers die with their job objects and are named here so
        # recovery knows the full set. Zero pid = name-only entry,
        # never killed by recovery (identity cannot be proven).
        record["helpers"] = [h for h in (record.get("helpers") or [])
                             if h.get("pid")] + helpers_list
        record["engine"] = coord.key
        self.store.write(record)

    # -- disconnect / switch / death --
    def disconnect(self, reason: str = "user") -> None:
        self._user_stop = True  # manual disconnect never self-heals
        self._heal_cancel.set()
        self._cancel.set()  # unblock a connect in progress first
        with self._lock:
            self._disconnect_locked(reason)

    def _disconnect_locked(self, reason: str) -> None:
        self._cancel.set()
        self._monitor_stop.set()
        self._stop_active_locked()
        try:
            self.output.stop()
        except Exception as exc:
            self.log(f"output stop error: {exc}")
        if self._kill_armed or self.kill.running:
            self.kill.stop()
        self._kill_armed = False
        self._kill_error = ""
        record = self.store.read_or_none()
        if record is not None and record.get("pid") == os.getpid() \
                and not record.get("proxy") and not record.get("tun") \
                and not record.get("gateway") \
                and not record.get("kill_switch"):
            self.store.clear(record.get("token"))
        self.active = None
        self.active_result = None
        self.log(f"disconnected ({reason}); engine, output and Kill "
                 "Switch collected")

    def _stop_active_locked(self) -> None:
        if self.active is not None:
            try:
                self.active.stop()
            except Exception:
                pass
            self.active = None
        # Also collect any half-started engine from a failed attempt.
        for coord in self.coordinators.values():
            if coord.session is not None:
                try:
                    coord.stop()
                except Exception:
                    pass

    def _start_monitor(self) -> None:
        self._monitor_stop = threading.Event()
        stop_event = self._monitor_stop

        def watch() -> None:
            degraded = 0
            ticks = 0
            while not stop_event.wait(1.0):
                ticks += 1
                # Degradation switch (Android Auto): a tunnel whose
                # in-tunnel ping collapses vs its proven ping twice
                # in a row re-races instead of limping forever.
                if ticks % 60 == 0 and self.active is not None \
                        and not self._user_stop:
                    try:
                        ping = self.active.probe_traffic(timeout=6.0)
                        base = getattr(self, "_connected_ping", 0) or 0
                        if ping > max(3000.0, base * 3):
                            degraded += 1
                            self.log(
                                f"quality degraded ping={ping:.0f}ms "
                                f"(proven {base:.0f}ms) "
                                f"{degraded}/2")
                        else:
                            degraded = 0
                    except Exception:
                        degraded += 1
                    if degraded >= 2 and self._last_settings is not None:
                        self.log("quality degraded twice; re-racing")
                        self._start_heal("quality degraded")
                        return
                coord = self.active
                if coord is None:
                    return
                engine_dead = not coord.running()
                output_dead = not self.output.running
                if engine_dead or output_dead:
                    what = ("engine" if engine_dead else "output")
                    detail = ""
                    try:
                        detail = coord.death_detail()
                    except Exception:
                        detail = ""
                    message = (f"{coord.label} {what} died"
                               + (f" ({detail})" if detail else "")
                               + ("; Kill Switch sealed, no direct leak"
                                  if self._kill_armed else ""))
                    self.log(message)
                    if self._kill_armed and self.kill.running:
                        try:
                            self.kill.set_tunnel(False)
                        except Exception as exc:
                            self.log(f"kill switch seal failed: {exc}")
                    coord.set_phase("error", message)
                    if self._user_stop or self._last_settings is None:
                        self.on_death(message)
                    else:
                        self._start_heal(message)
                    return

        self._monitor = threading.Thread(target=watch,
                                         name="tipfree-monitor",
                                         daemon=True)
        self._monitor.start()

    # -- self-healing: a connected engine dying (3.2.4 device log:
    # PoW died after ~35 min of real traffic and nothing reconnected)
    # reconnects with the same engine/lock/mode, bounded backoff,
    # Kill Switch sealed throughout, user cancel always possible.
    def _start_heal(self, death_message: str) -> None:
        stable = time.monotonic() - self._connected_at
        self._heal_streak = 0 if stable >= 120.0 else self._heal_streak + 1
        self._heal_cancel = threading.Event()
        cancel = self._heal_cancel
        settings = self._last_settings
        on_step = self._last_on_step or (lambda _s: None)
        max_attempts = len(self._heal_backoff)
        if self._heal_streak >= max_attempts:
            self.log("self-heal: too many unstable deaths; giving up")
            self.on_death(death_message)
            return

        def heal() -> None:
            last_error = death_message
            for attempt, delay in enumerate(self._heal_backoff, 1):
                if cancel.wait(delay) or self._user_stop:
                    self.log("self-heal cancelled by user")
                    return
                self.log(f"self-heal attempt {attempt}/{max_attempts} "
                         f"engine={settings.engine} "
                         f"mode={settings.connection_mode} "
                         f"country={settings.country} "
                         f"lock={settings.country_lock}")
                self.on_heal({"phase": "reconnecting",
                              "attempt": attempt,
                              "max_attempts": max_attempts,
                              "engine": settings.engine,
                              "message": death_message})
                try:
                    with self._lock:
                        if self._user_stop or cancel.is_set():
                            self.log("self-heal cancelled by user")
                            return
                        result = self._connect_locked(
                            settings, on_step, heal=True)
                except BaseException as exc:  # retry with backoff
                    last_error = str(exc)
                    self.log(f"self-heal attempt {attempt} failed: "
                             f"{last_error}")
                    if self._user_stop or cancel.is_set():
                        return
                    continue
                self.log(f"self-heal reconnected via {result.engine} "
                         f"{result.exit_country} {result.exit_ip}")
                self.on_heal({"phase": "reconnected",
                              "attempt": attempt,
                              "engine": result.engine,
                              "result": result,
                              "message": ""})
                return
            self.log("self-heal exhausted; staying sealed until the "
                     "user disconnects or retries")
            self.on_heal({"phase": "failed", "attempt": max_attempts,
                          "engine": settings.engine,
                          "message": last_error})
            self.on_death(last_error)

        self._heal_thread = threading.Thread(
            target=heal, name="tipfree-self-heal", daemon=True)
        self._heal_thread.start()


class _LinkedEvent(threading.Event):
    """Cancel view linked to two events (user cancel + race verdict)."""

    def __init__(self, *events: threading.Event):
        super().__init__()
        self._events = events

    def is_set(self) -> bool:  # type: ignore[override]
        return any(event.is_set() for event in self._events)

    def set(self) -> None:
        for event in self._events:
            event.set()
