"""Visible scans — mandatory, observable, honest.

TIP PoW scans before it starts and reports checked/total/accepted
live: 48 Cloudflare candidates with real TLS handshakes (SNI
chatgpt.com -> chess.com, waves of 12 — a plain TCP probe would
accept IPs whose ClientHello the filter kills) for its internal
WARP outer layer. Tor probes WebTunnel bridges with a real
WebSocket-upgrade handshake. Probers are injectable for tests;
production defaults do the real network work.
"""

from __future__ import annotations

import hashlib
import json
import socket
import ssl
import threading
import time
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from typing import Callable
from urllib.parse import urlparse

from . import proof

Progress = Callable[[str], None]


class ScanCancelled(RuntimeError):
    pass


@dataclass
class CleanScan:
    checked: int = 0
    total: int = 0
    accepted: list = field(default_factory=list)  # [(peer, ms, sni)]
    selected_peer: str = ""
    selected_sni: str = "chatgpt.com"
    detail: str = ""
    # UAC-parity evidence (2026-12-21 device log): every probed
    # endpoint is classified, never just accepted/rejected, and a
    # fragmented-ClientHello retry is recorded when it is what got
    # through (adaptive fragment, like the original's H2 fragment
    # mode=auto effective=true).
    outcomes: dict = field(default_factory=dict)  # category -> count
    fragment_effective: bool = False
    fragment_tried: int = 0


# Cloudflare ranges the original scans (its 2026-12-21 log shows
# 162.159.192-204.x, 162.159.36/46.x, 188.114.96-99.x and
# 172.65.251.x).  Our old scan only tried 48 addresses inside a
# single /24 (162.159.198.x), so one filtered slice killed PoW.
WIDE_RANGES = (
    ("162.159.192.", 0, 255), ("162.159.193.", 0, 255),
    ("162.159.194.", 0, 255), ("162.159.195.", 0, 255),
    ("162.159.196.", 0, 255), ("162.159.197.", 0, 255),
    ("162.159.198.", 0, 255), ("162.159.199.", 0, 255),
    ("162.159.204.", 0, 255), ("162.159.36.", 0, 255),
    ("162.159.46.", 0, 255), ("188.114.96.", 0, 255),
    ("188.114.97.", 0, 255), ("188.114.98.", 0, 255),
    ("188.114.99.", 0, 255), ("172.65.251.", 0, 255),
)


def wide_candidates(count: int = 288, seed: str = "tipfree-pow") -> list[str]:
    """Deterministic wide sample across all WIDE_RANGES.

    Round-robin over ranges with a hashed offset per range, so the
    sample covers every range the original scans instead of one
    /24, and is stable between runs (learned-cache friendly)."""
    pools: list[list[str]] = []
    for prefix, lo, hi in WIDE_RANGES:
        offset = int(hashlib.sha256(
            f"{seed}:{prefix}".encode()).hexdigest()[:8], 16)
        span = hi - lo + 1
        pools.append([f"{prefix}{lo + (offset + i * 37) % span}"
                      for i in range(span)])
    out: list[str] = []
    seen: set[str] = set()
    index = 0
    while len(out) < count:
        progressed = False
        for pool in pools:
            if index < len(pool):
                progressed = True
                ip = pool[index]
                if ip not in seen:
                    seen.add(ip)
                    out.append(ip)
                    if len(out) >= count:
                        break
        if not progressed:
            break
        index += 1
    return out


class LearnedEndpoints:
    """Successful endpoints remembered with expiry (original:
    "Expired N learned WARP endpoint cache(s)").  Learned peers are
    tried first next time; stale entries are dropped, failures
    demote.  Plain JSON in the app data dir, no secrets."""

    TTL_SECONDS = 24 * 3600

    def __init__(self, path: Path, ttl: float = TTL_SECONDS):
        self.path = Path(path)
        self.ttl = ttl
        self.entries: dict[str, dict] = {}
        self.expired = 0
        self._load()

    def _load(self) -> None:
        try:
            raw = json.loads(self.path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return
        if not isinstance(raw, dict):
            return
        now = time.time()
        for peer, entry in raw.items():
            if not isinstance(entry, dict):
                continue
            seen = float(entry.get("seen", 0) or 0)
            if now - seen > self.ttl:
                self.expired += 1
                continue
            self.entries[str(peer)] = {
                "seen": seen,
                "ms": float(entry.get("ms", 9999) or 9999),
                "fails": int(entry.get("fails", 0) or 0),
            }

    def ordered(self) -> list[str]:
        items = sorted(self.entries.items(),
                       key=lambda kv: (kv[1]["fails"], kv[1]["ms"]))
        return [peer.split(":")[0] for peer, _e in items]

    def record_success(self, peer: str, ms: float = 0.0) -> None:
        ip = peer.split(":")[0]
        self.entries[ip] = {"seen": time.time(),
                            "ms": float(ms or 9999), "fails": 0}

    def record_failure(self, peer: str) -> None:
        ip = peer.split(":")[0]
        entry = self.entries.get(ip)
        if entry is not None:
            entry["fails"] = int(entry.get("fails", 0)) + 1
            if entry["fails"] >= 3:
                del self.entries[ip]

    def save(self) -> None:
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self.path.with_suffix(".json.tmp")
            tmp.write_text(json.dumps(self.entries), encoding="utf-8")
            tmp.replace(self.path)
        except OSError:
            pass


def default_candidates() -> list[str]:
    return [f"162.159.198.{2 + i * 5}" for i in range(48)]


def tls_probe(ip: str, sni: str, timeout: float = 2.5) -> float | None:
    """TLS handshake to ip:443 with SNI; chain not verified (the core
    does verified TLS when it connects) — same acceptance as the
    current Windows/Android scan."""
    started = time.monotonic()
    try:
        raw = socket.create_connection((ip, 443), timeout=timeout)
    except OSError:
        return None
    try:
        raw.settimeout(timeout)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.check_hostname = False
        context.verify_mode = ssl.CERT_NONE
        with context.wrap_socket(raw, server_hostname=sni):
            return (time.monotonic() - started) * 1000.0
    except (OSError, ssl.SSLError):
        try:
            raw.close()
        except OSError:
            pass
        return None


def classify_tls_error(exc: BaseException) -> str:
    """Original scan vocabulary: certificate/timeout/reset/eof/other
    (its 400s come from the MASQUE connect-ip layer, logged by the
    outer core itself)."""
    text = str(exc).lower()
    if isinstance(exc, ssl.SSLCertVerificationError) or \
            "certificate" in text:
        return "certificate"
    if isinstance(exc, (TimeoutError, socket.timeout)) or \
            "timed out" in text or "timeout" in text:
        return "timeout"
    if isinstance(exc, ConnectionResetError) or "reset" in text:
        return "reset"
    if isinstance(exc, ssl.SSLEOFError) or "eof" in text or \
            "unexpected end" in text:
        return "eof"
    return "other"


def tls_probe_classified(ip: str, sni: str,
                         timeout: float = 2.5) -> tuple[float | None, str]:
    started = time.monotonic()
    try:
        raw = socket.create_connection((ip, 443), timeout=timeout)
    except BaseException as exc:
        return None, classify_tls_error(exc)
    try:
        raw.settimeout(timeout)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.check_hostname = False
        context.verify_mode = ssl.CERT_NONE
        with context.wrap_socket(raw, server_hostname=sni):
            return (time.monotonic() - started) * 1000.0, "ok"
    except BaseException as exc:
        try:
            raw.close()
        except OSError:
            pass
        return None, classify_tls_error(exc)


def tls_probe_fragmented(ip: str, sni: str,
                         timeout: float = 3.0) -> float | None:
    """TLS handshake with the ClientHello sent in small TCP pieces
    (adaptive fragment).  The SNI never appears whole in one packet,
    which is what gets past SNI filters that kill the plain hello."""
    started = time.monotonic()
    try:
        raw = socket.create_connection((ip, 443), timeout=timeout)
    except OSError:
        return None
    try:
        raw.settimeout(timeout)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.check_hostname = False
        context.verify_mode = ssl.CERT_NONE
        incoming, outgoing = ssl.MemoryBIO(), ssl.MemoryBIO()
        obj = context.wrap_bio(incoming, outgoing,
                               server_side=False, server_hostname=sni)
        deadline = time.monotonic() + timeout
        hello_sent = False
        while time.monotonic() < deadline:
            try:
                obj.do_handshake()
                return (time.monotonic() - started) * 1000.0
            except ssl.SSLWantReadError:
                data = outgoing.read()
                if data:
                    if not hello_sent:
                        # First flight = ClientHello: split it.
                        pieces = [data[i:i + 8]
                                  for i in range(0, len(data), 8)]
                        for piece in pieces:
                            raw.sendall(piece)
                            time.sleep(0.01)
                        hello_sent = True
                    else:
                        raw.sendall(data)
                chunk = raw.recv(16384)
                if not chunk:
                    return None
                incoming.write(chunk)
            except (OSError, ssl.SSLError):
                return None
        return None
    except (OSError, ssl.SSLError):
        return None
    finally:
        try:
            raw.close()
        except OSError:
            pass


def scan_clean_peers(progress: Progress | None = None,
                     cancel: threading.Event | None = None,
                     prober: Callable[[str, str, float], float | None]
                     = tls_probe,
                     candidates: list[str] | None = None,
                     snis: tuple[str, ...] = ("chatgpt.com", "chess.com"),
                     timeout: float = 45.0,
                     probe_timeout: float = 2.5,
                     label: str = "PoW",
                     wave_size: int = 12,
                     adaptive_fragment: bool = False,
                     fragment_prober=None) -> CleanScan:
    progress = progress or (lambda _m: None)
    cancel = cancel or threading.Event()
    candidates = candidates or default_candidates()
    result = CleanScan(total=len(candidates))
    deadline = time.monotonic() + timeout
    accepted_ips: set[str] = set()
    failed: list[str] = []
    for sni_index, sni in enumerate(snis):
        if sni_index > 0 and len(result.accepted) >= 3:
            break
        targets = [ip for ip in candidates if ip not in accepted_ips]
        for base in range(0, len(targets), wave_size):
            if cancel.is_set():
                raise ScanCancelled(f"{label} scan cancelled")
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError(f"{label} scan timed out")
            wave = targets[base:base + wave_size]
            budget = min(remaining, probe_timeout)
            with ThreadPoolExecutor(max_workers=len(wave)) as pool:
                futures = [pool.submit(prober, ip, sni, budget)
                           for ip in wave]
                for ip, future in zip(wave, futures):
                    try:
                        ms = future.result()
                    except Exception:
                        ms = None
                    if sni_index == 0:
                        result.checked = min(result.checked + 1,
                                             result.total)
                    if ms is not None:
                        result.accepted.append((f"{ip}:443", ms, sni))
                        accepted_ips.add(ip)
                        result.outcomes["ok"] = \
                            result.outcomes.get("ok", 0) + 1
                    elif sni_index == 0:
                        if ip not in failed:
                            failed.append(ip)
            progress(f"{label} scan {result.checked}/{result.total} "
                     f"accepted={len(result.accepted)} sni={sni}")
    # Adaptive fragment (original: H2 fragment mode=auto
    # effective=true): when the plain ClientHello is being killed,
    # retry a slice of the failures with a fragmented hello before
    # giving up on the scan.
    if adaptive_fragment and len(result.accepted) < 3 and failed:
        frag = fragment_prober or tls_probe_fragmented
        sni = snis[0] if snis else "chatgpt.com"
        retry = [ip for ip in failed if ip not in accepted_ips][:96]
        result.fragment_tried = len(retry)
        progress(f"{label} fragment: mode=auto retrying "
                 f"{len(retry)} endpoints with fragmented ClientHello")
        for base in range(0, len(retry), wave_size):
            if cancel.is_set():
                raise ScanCancelled(f"{label} scan cancelled")
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                break
            wave = retry[base:base + wave_size]
            budget = min(remaining, probe_timeout + 1.0)
            with ThreadPoolExecutor(max_workers=len(wave)) as pool:
                futures = [pool.submit(frag, ip, sni, budget)
                           for ip in wave]
                for ip, future in zip(wave, futures):
                    try:
                        ms = future.result()
                    except Exception:
                        ms = None
                    if ms is not None and ip not in accepted_ips:
                        result.accepted.append((f"{ip}:443", ms, sni))
                        accepted_ips.add(ip)
                        result.fragment_effective = True
            if len(result.accepted) >= 3:
                break
        progress(f"{label} fragment: mode=auto "
                 f"effective={str(result.fragment_effective).lower()} "
                 f"accepted={len(result.accepted)}")
    rank = {sni: i for i, sni in enumerate(snis)}
    result.accepted.sort(key=lambda item: (item[1], rank.get(item[2], 9)))
    if result.accepted:
        result.selected_peer, _ms, result.selected_sni = result.accepted[0]
    result.detail = (f"checked={result.checked}/{result.total} "
                     f"accepted={len(result.accepted)} "
                     f"selected={result.selected_peer or '-'} "
                     f"sni={result.selected_sni}"
                     + (f" fragment=effective"
                        if result.fragment_effective else ""))
    progress(f"{label} scan done: {result.detail}")
    return result


# ---------- Tor WebTunnel bridges ----------
@dataclass
class Bridge:
    line: str
    endpoint: str
    url: str
    host: str
    port: int = 443
    path: str = "/"
    fingerprint: str = ""


def parse_bridges(text: str) -> list[Bridge]:
    """Dedupe by endpoint, last fingerprint wins (current app rule)."""
    ordered: list[Bridge] = []
    by_endpoint: dict[str, int] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line.startswith("webtunnel "):
            continue
        tokens = line.split()
        if len(tokens) < 3:
            continue
        endpoint = tokens[1]
        url = ""
        fingerprint = ""
        for token in tokens:
            if token.startswith("url="):
                url = token[4:]
            elif len(token) == 40 and all(
                    c in "0123456789abcdefABCDEF" for c in token):
                fingerprint = token
        if not url:
            continue
        parsed = urlparse(url)
        host = parsed.hostname or ""
        if not host:
            continue
        if endpoint.startswith("[2001:db8:"):
            placeholder = f"192.0.2.{(len(ordered) % 250) + 1}:443"
            line = line.replace(endpoint, placeholder, 1)
            endpoint = placeholder
        bridge = Bridge(line=line, endpoint=endpoint, url=url, host=host,
                        port=parsed.port or 443,
                        path=parsed.path or "/", fingerprint=fingerprint)
        if endpoint in by_endpoint:
            ordered[by_endpoint[endpoint]] = bridge
        else:
            by_endpoint[endpoint] = len(ordered)
            ordered.append(bridge)
    return ordered


def probe_bridge(bridge: Bridge, timeout: float = 3.0) -> float | None:
    """Real TLS + WebSocket upgrade to the exact bridge path; 101 wins."""
    started = time.monotonic()
    try:
        raw = socket.create_connection((bridge.host, bridge.port),
                                       timeout=timeout)
    except OSError:
        return None
    try:
        raw.settimeout(timeout)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.check_hostname = False
        context.verify_mode = ssl.CERT_NONE
        with context.wrap_socket(raw, server_hostname=bridge.host) as tls:
            request = (
                f"GET {bridge.path} HTTP/1.1\r\nHost: {bridge.host}\r\n"
                "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                "Sec-WebSocket-Version: 13\r\n\r\n")
            tls.sendall(request.encode("ascii"))
            response = b""
            while b"\r\n" not in response and len(response) < 8192:
                chunk = tls.recv(4096)
                if not chunk:
                    break
                response += chunk
            first = response.split(b"\r\n", 1)[0].decode("latin1")
            if " 101" not in first:
                return None
            return (time.monotonic() - started) * 1000.0
    except (OSError, ssl.SSLError):
        try:
            raw.close()
        except OSError:
            pass
        return None


@dataclass
class BridgeScan:
    checked: int = 0
    total: int = 0
    live: list = field(default_factory=list)      # [(Bridge, ms)]
    ranked: list = field(default_factory=list)    # [Bridge] live first
    detail: str = ""


def scan_bridges(bridges: list[Bridge], warm_line: str = "",
                 progress: Progress | None = None,
                 cancel: threading.Event | None = None,
                 prober: Callable[[Bridge, float], float | None]
                 = probe_bridge,
                 max_probe: int = 48, timeout: float = 6.0) -> BridgeScan:
    progress = progress or (lambda _m: None)
    cancel = cancel or threading.Event()
    ordered = list(bridges)
    if warm_line:
        ordered.sort(key=lambda b: 0 if b.line == warm_line else 1)
    probe_count = min(len(ordered), max_probe)
    live: list[tuple[Bridge, float]] = []
    if probe_count >= 4:
        deadline = time.monotonic() + timeout
        targets = ordered[:probe_count]
        with ThreadPoolExecutor(max_workers=8) as pool:
            futures = {pool.submit(prober, b, 3.0): b for b in targets}
            for future, bridge in futures.items():
                if cancel.is_set():
                    raise ScanCancelled("Tor bridge scan cancelled")
                if time.monotonic() >= deadline:
                    break
                try:
                    ms = future.result(timeout=max(
                        0.1, deadline - time.monotonic()))
                except Exception:
                    ms = None
                if ms is not None:
                    live.append((bridge, ms))
        live.sort(key=lambda item: item[1])
    live_lines = {b.line for b, _ms in live}
    ranked = [b for b, _ms in live] + [b for b in ordered
                                       if b.line not in live_lines]
    result = BridgeScan(checked=probe_count, total=len(ordered),
                        live=live, ranked=ranked)
    result.detail = (f"bridges={len(ordered)} probed={probe_count} "
                     f"live={len(live)}"
                     + (" warm=last-good-first" if warm_line else "")
                     + (" probe found none live; launching unprobed batch"
                        if not live else ""))
    progress(f"Tor bridges {probe_count}/{len(ordered)} checked, "
             f"{len(live)} live")
    return result

# ---------- GameDNS resolver race ----------
@dataclass(frozen=True)
class DnsServer:
    ip: str
    name: str
    category: str


DEFAULT_DNS_SERVERS = (
    DnsServer("10.202.10.10", "Radar Game", "gaming-ir"),
    DnsServer("10.202.10.11", "Radar Game 2", "gaming-ir"),
    DnsServer("78.157.42.100", "Electro", "gaming-ir"),
    DnsServer("78.157.42.101", "Electro 2", "gaming-ir"),
    DnsServer("178.22.122.100", "Shecan", "bypass-ir"),
    DnsServer("185.51.200.2", "Shecan 2", "bypass-ir"),
    DnsServer("10.202.10.202", "403.online", "bypass-ir"),
    DnsServer("10.202.10.102", "403.online 2", "bypass-ir"),
    DnsServer("185.55.226.26", "Begzar", "bypass-ir"),
    DnsServer("185.55.225.25", "Begzar 2", "bypass-ir"),
    DnsServer("1.1.1.1", "Cloudflare", "public"),
    DnsServer("8.8.8.8", "Google", "public"),
    DnsServer("9.9.9.9", "Quad9", "public"),
)
DEFAULT_DNS_DOMAINS = ("api.steampowered.com", "epicgames.com",
                       "pubgmobile.com", "callofduty.com", "ea.com")


@dataclass
class DnsRaceResult:
    server: DnsServer
    samples: list = field(default_factory=list)  # [ms|None]

    @property
    def ok(self) -> list:
        return [s for s in self.samples if s is not None]

    @property
    def median_ms(self) -> float | None:
        values = sorted(self.ok)
        return values[(len(values) - 1) // 2] if values else None

    @property
    def cost(self) -> float:
        median = self.median_ms
        if median is None:
            return float("inf")
        rate = len(self.ok) / len(self.samples) if self.samples else 0.0
        return median + (1.0 - rate) * 1000.0


def race_dns(servers, domains=DEFAULT_DNS_DOMAINS,
             progress: Progress | None = None,
             cancel: threading.Event | None = None,
             query: Callable[[str, str, float], float | None]
             = proof.dns_probe,
             timeout: float = 1.5) -> list[DnsRaceResult]:
    progress = progress or (lambda _m: None)
    cancel = cancel or threading.Event()
    domains = list(domains)[:6] or list(DEFAULT_DNS_DOMAINS)

    def measure(server: DnsServer) -> DnsRaceResult:
        samples = []
        for domain in domains:
            if cancel.is_set():
                raise ScanCancelled("GameDNS race cancelled")
            samples.append(query(server.ip, domain, timeout))
        result = DnsRaceResult(server=server, samples=samples)
        median = result.median_ms
        progress(f"GameDNS {server.name} {server.ip}: "
                 + (f"{median:.0f} ms ({len(result.ok)}/{len(samples)})"
                    if median is not None else "no answer"))
        return result

    with ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(measure, list(servers)))
    ranked = [r for r in results if r.ok]
    ranked.sort(key=lambda r: r.cost)
    return ranked


# ---------- SNI scanner (UAC SNI Lab / finder parity) ----------
DEFAULT_SNI_CANDIDATES = (
    "chatgpt.com", "chess.com", "www.google.com", "www.microsoft.com",
    "www.cloudflare.com", "speed.cloudflare.com", "www.amazon.com",
    "www.wikipedia.org", "github.com", "www.youtube.com",
    "fonts.googleapis.com", "ajax.googleapis.com",
)


@dataclass
class SniProbeResult:
    sni: str
    peer: str
    ms: float | None


def scan_snis(snis=DEFAULT_SNI_CANDIDATES,
              peers: list[str] | None = None,
              progress: Progress | None = None,
              cancel: threading.Event | None = None,
              prober: Callable[[str, str, float], float | None]
              = tls_probe,
              timeout: float = 30.0) -> list[SniProbeResult]:
    """Real TLS ClientHello RTT per candidate SNI on clean peers.

    Ranked fastest-first; dead SNIs (filter kills the handshake)
    sort last with ms=None — never faked.
    """
    progress = progress or (lambda _m: None)
    cancel = cancel or threading.Event()
    peers = peers or default_candidates()[:6]
    deadline = time.monotonic() + timeout
    results: list[SniProbeResult] = []
    for sni in snis:
        if cancel.is_set():
            raise ScanCancelled("SNI scan cancelled")
        best: SniProbeResult | None = None
        for peer in peers:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                break
            try:
                ms = prober(peer, sni, min(2.5, remaining))
            except Exception:
                ms = None
            if ms is not None and (best is None or ms < (best.ms or 1e9)):
                best = SniProbeResult(sni, peer, ms)
        results.append(best or SniProbeResult(sni, "", None))
        progress(f"SNI {sni}: "
                 + (f"{best.ms:.0f}ms via {best.peer}"
                    if best else "no handshake"))
    results.sort(key=lambda r: (r.ms is None, r.ms or 0.0))
    return results
