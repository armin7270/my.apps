"""Real-traffic + exit proof (branch 6).

"Connected" is earned only here: a real HTTPS request to
``https://one.one.one.one/cdn-cgi/trace`` (1.1.1.1:443, verified TLS,
SNI + hostname check) through the engine's OWN SOCKS exit — never
through another engine's path (the 2026-12-16 bug class). The trace
carries the exit ``ip=`` and ``loc=`` country; unknown/T1 country is
unverifiable and never satisfies a country lock. Endpoint parameters
are injectable so integration tests can prove the same code path
against a local SOCKS upstream + local trace server.
"""

from __future__ import annotations

import ipaddress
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
                 started: float) -> TraceResult:
    sock.settimeout(timeout)
    if use_tls:
        context = ssl.create_default_context()
        sock = context.wrap_socket(sock, server_hostname=server_hostname)
    request = (f"GET /cdn-cgi/trace HTTP/1.1\r\nHost: {server_hostname}\r\n"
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
    trace = parse_trace(body, ping_ms)
    if not trace.ip:
        raise ProofError("trace response carried no ip= line",
                         code="EXIT_UNVERIFIABLE")
    return trace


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
