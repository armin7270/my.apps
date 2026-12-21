"""Real-traffic + exit proof (branch 6, strengthened 3.2.4).

"Connected" is earned only here: real HTTPS requests through the
engine's OWN SOCKS exit — never through another engine's path (the
2026-12-16 bug class). Several independent providers are asked in
turn (Cloudflare trace first): on 2026-12-20 a healthy Tor tunnel
with proven traffic was killed because the single Cloudflare
endpoint answered ``loc=T1`` three times. T1 means "country
unknown", not "wrong country", so one provider's T1 must not veto
a working tunnel — but a verifiable wrong country still rejects
under a lock, and if every provider is unverifiable the exit is
rejected honestly. Endpoint parameters are injectable so tests can
prove the same code path against a local SOCKS upstream.
"""

from __future__ import annotations

import ipaddress
import json
import os
import socket
import ssl
import struct
import time
from dataclasses import dataclass


class ProofError(RuntimeError):
    def __init__(self, message: str, code: str = "TRAFFIC_FAILED"):
        super().__init__(message)
        self.code = code


@dataclass(frozen=True)
class TraceResult:
    ip: str
    country: str          # ISO code, "" or "T1" when unverifiable
    ping_ms: float

    @property
    def verifiable(self) -> bool:
        return bool(self.ip) and len(self.country) == 2 \
            and self.country != "T1" and self.country.isalpha()


def parse_trace(body: str, ping_ms: float) -> TraceResult:
    fields: dict[str, str] = {}
    for line in body.splitlines():
        if "=" in line:
            key, value = line.split("=", 1)
            fields[key.strip()] = value.strip()
    return TraceResult(ip=fields.get("ip", ""),
                       country=fields.get("loc", "").upper(),
                       ping_ms=ping_ms)


def judge_exit(trace: TraceResult, lock: str | None) -> tuple[bool, str]:
    """Country-lock judgement: unknown/T1 and wrong country reject."""
    if not trace.ip:
        return False, "exit proof carried no IP"
    if not trace.verifiable:
        return False, f"exit country unverifiable ({trace.country or 'missing'})"
    if lock and trace.country != lock.upper():
        return False, f"exit {trace.country} != locked {lock.upper()}"
    return True, f"exit {trace.country} {trace.ip}"


def _recv_exact(sock: socket.socket, count: int) -> bytes:
    data = b""
    while len(data) < count:
        chunk = sock.recv(count - len(data))
        if not chunk:
            raise ProofError("SOCKS connection closed early")
        data += chunk
    return data


def socks_connect(socks_port: int, host: str, port: int,
                  timeout: float = 15.0) -> socket.socket:
    """SOCKS5 no-auth CONNECT; host may be an IP or a domain name."""
    sock = socket.create_connection(("127.0.0.1", int(socks_port)),
                                    timeout=timeout)
    try:
        sock.settimeout(timeout)
        sock.sendall(b"\x05\x01\x00")
        greeting = _recv_exact(sock, 2)
        if greeting != b"\x05\x00":
            raise ProofError(f"SOCKS greeting refused: {greeting.hex()}")
        try:
            packed = ipaddress.ip_address(host).packed
            atyp = 1 if len(packed) == 4 else 4
            address = bytes([atyp]) + packed
        except ValueError:
            encoded = host.encode("idna")
            address = b"\x03" + bytes([len(encoded)]) + encoded
        sock.sendall(b"\x05\x01\x00" + address + struct.pack("!H", port))
        head = _recv_exact(sock, 4)
        if head[0] != 5 or head[1] != 0:
            raise ProofError(f"SOCKS CONNECT refused (reply {head[1]})")
        atyp = head[3]
        if atyp == 1:
            _recv_exact(sock, 4)
        elif atyp == 3:
            _recv_exact(sock, _recv_exact(sock, 1)[0])
        elif atyp == 4:
            _recv_exact(sock, 16)
        else:
            raise ProofError(f"SOCKS reply has bad address type {atyp}")
        _recv_exact(sock, 2)
        return sock
    except BaseException:
        sock.close()
        raise


def socks_connect_probe(socks_port: int, host: str = "1.1.1.1",
                        port: int = 443, timeout: float = 10.0) -> bool:
    try:
        with socks_connect(socks_port, host, port, timeout):
            return True
    except (OSError, ProofError):
        return False


def _fetch_trace(sock: socket.socket, *, server_hostname: str,
                 use_tls: bool, timeout: float,
                 started: float, path: str = "/cdn-cgi/trace",
                 parser=None) -> TraceResult:
    sock.settimeout(timeout)
    if use_tls:
        context = ssl.create_default_context()
        sock = context.wrap_socket(sock, server_hostname=server_hostname)
    request = (f"GET {path} HTTP/1.1\r\nHost: {server_hostname}\r\n"
               "User-Agent: TipFree-Windows\r\nConnection: close\r\n\r\n")
    sock.sendall(request.encode("ascii"))
    chunks: list[bytes] = []
    total = 0
    while total < 65536:
        chunk = sock.recv(8192)
        if not chunk:
            break
        chunks.append(chunk)
        total += len(chunk)
    ping_ms = (time.monotonic() - started) * 1000.0
    raw = b"".join(chunks).decode("utf-8", "replace")
    head, _, body = raw.partition("\r\n\r\n")
    status_line = head.splitlines()[0] if head else ""
    if " 200" not in status_line:
        raise ProofError(f"trace request failed: {status_line!r}",
                         code="EXIT_UNVERIFIABLE")
    trace = (parser or parse_trace)(body, ping_ms)
    if not trace.ip:
        raise ProofError("exit proof response carried no IP",
                         code="EXIT_UNVERIFIABLE")
    return trace


def _parse_json_exit(body: str, ping_ms: float) -> TraceResult:
    try:
        data = json.loads(body)
    except ValueError:
        return TraceResult(ip="", country="", ping_ms=ping_ms)
    if not isinstance(data, dict):
        return TraceResult(ip="", country="", ping_ms=ping_ms)
    ip = str(data.get("ip") or data.get("ipAddress") or "")
    country = str(data.get("country_code") or data.get("countryCode")
                  or data.get("country") or "").upper()
    if len(country) != 2:
        country = ""
    return TraceResult(ip=ip, country=country, ping_ms=ping_ms)


# (dest, host, path, parser) — asked in order through the engine
# SOCKS. Hostnames resolve inside the tunnel (SOCKS domain CONNECT),
# so no DNS leaks and the answer describes the real exit; the first
# provider keeps its literal-IP destination so it needs no DNS.
EXIT_PROVIDERS = (
    ("1.1.1.1", "one.one.one.one", "/cdn-cgi/trace", parse_trace),
    ("ipwho.is", "ipwho.is", "/", _parse_json_exit),
    ("ipapi.co", "ipapi.co", "/json/", _parse_json_exit),
    ("freeipapi.com", "freeipapi.com", "/api/json", _parse_json_exit),
)


def fetch_trace_via_socks(socks_port: int, timeout: float = 20.0, *,
                          dest_host: str = "1.1.1.1", dest_port: int = 443,
                          server_hostname: str = "one.one.one.one",
                          use_tls: bool = True) -> TraceResult:
    started = time.monotonic()
    try:
        sock = socks_connect(socks_port, dest_host, dest_port, timeout)
    except (OSError, ProofError) as exc:
        raise ProofError(f"real traffic through SOCKS failed: {exc}") from exc
    try:
        return _fetch_trace(sock, server_hostname=server_hostname,
                            use_tls=use_tls, timeout=timeout,
                            started=started)
    except (OSError, ssl.SSLError) as exc:
        raise ProofError(f"trace through SOCKS failed: {exc}",
                         code="EXIT_UNVERIFIABLE") from exc
    finally:
        try:
            sock.close()
        except OSError:
            pass


def fetch_exit_via_socks(socks_port: int, timeout: float = 20.0, *,
                         providers=EXIT_PROVIDERS) -> TraceResult:
    """Ask independent providers until one gives a verifiable country.

    A provider answering T1/unknown (or failing) never vetoes the
    tunnel by itself; the first verifiable answer wins. If none is
    verifiable but at least one carried an exit IP, that result is
    returned so judge_exit rejects it honestly as unverifiable. If
    every provider failed outright, the traffic itself is unproven
    and ProofError is raised.
    """
    per_provider = max(4.0, timeout / max(1, len(providers)))
    best: TraceResult | None = None
    errors: list[str] = []
    for dest, host, path, parser in providers:
        started = time.monotonic()
        try:
            sock = socks_connect(socks_port, dest, 443, per_provider)
        except (OSError, ProofError) as exc:
            errors.append(f"{host}: {exc}")
            continue
        try:
            trace = _fetch_trace(sock, server_hostname=host,
                                 use_tls=True, timeout=per_provider,
                                 started=started, path=path,
                                 parser=parser)
        except (OSError, ssl.SSLError, ProofError) as exc:
            errors.append(f"{host}: {exc}")
            continue
        finally:
            try:
                sock.close()
            except OSError:
                pass
        if trace.verifiable:
            return trace
        if best is None:
            best = trace
    if best is not None:
        return best
    raise ProofError(
        "real traffic through SOCKS failed: " + "; ".join(errors[:3]))

def fetch_trace_direct(timeout: float = 15.0, *,
                       dest_host: str = "1.1.1.1", dest_port: int = 443,
                       server_hostname: str = "one.one.one.one",
                       use_tls: bool = True) -> TraceResult:
    """Unchanged-exit measurement for GameDNS (DNS-only, no tunnel)."""
    started = time.monotonic()
    try:
        sock = socket.create_connection((dest_host, dest_port),
                                        timeout=timeout)
    except OSError as exc:
        raise ProofError(f"direct trace failed: {exc}") from exc
    try:
        return _fetch_trace(sock, server_hostname=server_hostname,
                            use_tls=use_tls, timeout=timeout,
                            started=started)
    except (OSError, ssl.SSLError) as exc:
        raise ProofError(f"direct trace failed: {exc}",
                         code="EXIT_UNVERIFIABLE") from exc
    finally:
        try:
            sock.close()
        except OSError:
            pass


# ---------- DNS wire probe (GameDNS race + proof) ----------
def dns_query_packet(query_id: int, name: str) -> bytes:
    labels = [part for part in name.strip(".").split(".") if part]
    if not labels or any(not (1 <= len(part) <= 63) for part in labels):
        raise ValueError(f"bad DNS name {name!r}")
    packet = struct.pack("!HHHHHH", query_id & 0xFFFF, 0x0100, 1, 0, 0, 0)
    for label in labels:
        encoded = label.encode("ascii")
        packet += bytes([len(encoded)]) + encoded
    return packet + b"\x00" + struct.pack("!HH", 1, 1)


def dns_answer_ok(data: bytes, query_id: int) -> bool:
    if len(data) < 12:
        return False
    rid, flags, _qd, answers = struct.unpack("!HHHH", data[:8])
    return (rid == (query_id & 0xFFFF) and bool(flags & 0x8000)
            and (flags & 0x000F) == 0 and answers > 0)


def dns_probe(server_ip: str, domain: str, timeout: float = 1.5,
              server_port: int = 53) -> float | None:
    """One real UDP A query; measured ms or None (never faked)."""
    query_id = int.from_bytes(os.urandom(2), "big") or 1
    started = time.monotonic()
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.settimeout(timeout)
            sock.sendto(dns_query_packet(query_id, domain),
                        (server_ip, server_port))
            data, _addr = sock.recvfrom(1500)
    except (OSError, ValueError):
        return None
    if not dns_answer_ok(data, query_id):
        return None
    return (time.monotonic() - started) * 1000.0


# Names primed at the exit after connect (original: "DNS warm:
# 24/26 names primed at the PoW exit" + "Page Turbo primed the
# exit"). Resolution happens inside the tunnel via SOCKS domain
# CONNECT, so warming never leaks DNS and the first real page
# load reuses a hot resolver/route at the exit.
WARM_NAMES = (
    "www.google.com", "www.youtube.com", "www.cloudflare.com",
    "one.one.one.one", "chatgpt.com", "web.telegram.org",
    "www.instagram.com", "www.microsoft.com", "github.com",
    "www.wikipedia.org", "fonts.gstatic.com", "ssl.gstatic.com",
    "play.google.com", "mtalk.google.com", "www.apple.com",
    "www.amazon.com", "www.netflix.com", "discord.com",
    "www.reddit.com", "x.com", "www.bing.com", "outlook.live.com",
    "login.microsoftonline.com", "www.msftconnecttest.com",
    "connectivitycheck.gstatic.com", "captive.apple.com",
)


def warm_exit(socks_port: int, names=WARM_NAMES,
              timeout: float = 6.0, connector=None) -> tuple[int, int]:
    """Prime DNS/route at the exit; returns (primed, total).

    Each name is CONNECTed by domain through the engine SOCKS
    (resolution inside the tunnel). Failures are counted, never
    raised: warming is an optimisation after proof, not a gate.
    ``connector`` is injectable for tests.
    """
    connect = connector or socks_connect
    primed = 0
    for name in names:
        try:
            with connect(socks_port, name, 443, timeout):
                primed += 1
        except Exception:
            pass
    return primed, len(names)
