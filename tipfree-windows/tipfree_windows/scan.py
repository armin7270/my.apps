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

import socket
import ssl
import threading
import time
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


def scan_clean_peers(progress: Progress | None = None,
                     cancel: threading.Event | None = None,
                     prober: Callable[[str, str, float], float | None]
                     = tls_probe,
                     candidates: list[str] | None = None,
                     snis: tuple[str, ...] = ("chatgpt.com", "chess.com"),
                     timeout: float = 45.0,
                     probe_timeout: float = 2.5,
                     label: str = "PoW") -> CleanScan:
    progress = progress or (lambda _m: None)
    cancel = cancel or threading.Event()
    candidates = candidates or default_candidates()
    result = CleanScan(total=len(candidates))
    deadline = time.monotonic() + timeout
    accepted_ips: set[str] = set()
    for sni_index, sni in enumerate(snis):
        if sni_index > 0 and len(result.accepted) >= 3:
            break
        targets = [ip for ip in candidates if ip not in accepted_ips]
        for base in range(0, len(targets), 12):
            if cancel.is_set():
                raise ScanCancelled(f"{label} scan cancelled")
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError(f"{label} scan timed out")
            wave = targets[base:base + 12]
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
            progress(f"{label} scan {result.checked}/{result.total} "
                     f"accepted={len(result.accepted)} sni={sni}")
    rank = {sni: i for i, sni in enumerate(snis)}
    result.accepted.sort(key=lambda item: (item[1], rank.get(item[2], 9)))
    if result.accepted:
        result.selected_peer, _ms, result.selected_sni = result.accepted[0]
    result.detail = (f"checked={result.checked}/{result.total} "
                     f"accepted={len(result.accepted)} "
                     f"selected={result.selected_peer or '-'} "
                     f"sni={result.selected_sni}")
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
