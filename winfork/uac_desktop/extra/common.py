"""Shared chassis for the extra engines.

Every extra engine follows the same contract as the built-in engines:

1. a core process serves a local SOCKS5 port,
2. real HTTPS traffic is verified *through* that SOCKS port,
3. only then is the Windows system proxy applied (via the transactional
   :class:`uac_desktop.engine.WindowsProxy`, so the previous proxy is
   restored on disconnect, exactly like engines 1-3),
4. an HTTP relay on the paired port forwards WinINET ``http=`` traffic
   through the same SOCKS port (the built-in engines get both ports from
   Xray; the extra cores are SOCKS-only, hence the relay).
"""
from __future__ import annotations

import socket
import ssl
import subprocess
import threading
import time
from pathlib import Path
from typing import Callable

from ..engine import WindowsProxy
from ..paths import BIN, DATA_DIR

StatusFn = Callable[[str, str, str], None]  # (phase, fa_text, en_text)


class EngineError(RuntimeError):
    """Precise, user-facing engine failure (shown verbatim in the UI)."""


def missing_binary(name: str) -> EngineError:
    return EngineError(
        f"Core binary is not bundled: bin\\{name} is missing. "
        "Reinstall TipsTopNetwork or rebuild with install-engine.ps1."
    )


def require_binary(name: str) -> Path:
    path = BIN / name
    if not path.is_file():
        raise missing_binary(name)
    return path


# --------------------------------------------------------------------------
# SOCKS5 client helpers
# --------------------------------------------------------------------------

def socks5_connect(socks_port: int, host: str, port: int, timeout: float = 10.0) -> socket.socket:
    sock = socket.create_connection(("127.0.0.1", socks_port), timeout=timeout)
    try:
        sock.sendall(b"\x05\x01\x00")
        resp = sock.recv(2)
        if len(resp) != 2 or resp[0] != 5 or resp[1] != 0:
            raise EngineError("SOCKS5 handshake failed")
        try:
            addr = b"\x01" + socket.inet_aton(host)
        except OSError:
            encoded = host.encode("idna")
            addr = b"\x03" + bytes([len(encoded)]) + encoded
        sock.sendall(b"\x05\x01\x00" + addr + int(port).to_bytes(2, "big"))
        head = sock.recv(4)
        if len(head) != 4 or head[1] != 0:
            raise EngineError(f"SOCKS5 connect to {host}:{port} refused (code {head[1] if len(head) > 1 else '?'})")
        atyp = head[3]
        if atyp == 1:
            sock.recv(4)
        elif atyp == 3:
            sock.recv(sock.recv(1)[0])
        elif atyp == 4:
            sock.recv(16)
        sock.recv(2)
        return sock
    except Exception:
        sock.close()
        raise


def verify_through_socks(socks_port: int, timeout: float = 8.0) -> bool:
    """One real HTTPS request through the tunnel; True only on a 204/200."""
    try:
        raw = socks5_connect(socks_port, "www.gstatic.com", 443, timeout=timeout)
        ctx = ssl.create_default_context()
        tls = ctx.wrap_socket(raw, server_hostname="www.gstatic.com")
        try:
            tls.sendall(b"GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nConnection: close\r\n\r\n")
            head = tls.recv(64).decode("latin-1", "replace")
            return " 204" in head.split("\r\n", 1)[0] or " 200" in head.split("\r\n", 1)[0]
        finally:
            tls.close()
    except Exception:
        return False


def _https_body_through_socks(socks_port: int, host: str, path: str,
                              timeout: float) -> str:
    raw = socks5_connect(socks_port, host, 443, timeout=timeout)
    ctx = ssl.create_default_context()
    tls = ctx.wrap_socket(raw, server_hostname=host)
    try:
        tls.sendall(f"GET {path} HTTP/1.1\r\nHost: {host}\r\n"
                    "Connection: close\r\n\r\n".encode("ascii"))
        buf = b""
        while len(buf) < 65536:
            chunk = tls.recv(8192)
            if not chunk:
                break
            buf += chunk
    finally:
        tls.close()
    return buf.split(b"\r\n\r\n", 1)[1].decode("utf-8", "replace") \
        if b"\r\n\r\n" in buf else ""


def exit_info_through_socks(socks_port: int, timeout: float = 8.0):
    """Real exit IP + country code through the tunnel.

    ipwho.is and the Cloudflare trace endpoint race in parallel with a
    short per-try cap: one slow/filtered endpoint must not tax every
    locked probe/connect with its full timeout. Returns
    (ip, country_code) or None. Parity with the Android app's
    verified-exit report: the UI shows the *verified* exit, not the
    merely selected one."""
    import json as _json

    per_try = max(1.0, min(4.0, float(timeout)))

    def via_ipwho():
        text = _https_body_through_socks(socks_port, "ipwho.is", "/",
                                         per_try)
        try:
            data = _json.loads(text)
        except Exception:
            a, b = text.find("{"), text.rfind("}")
            if a < 0 or b <= a:
                return None
            data = _json.loads(text[a:b + 1])
        ip = str(data.get("ip", "")).strip()
        cc = str(data.get("country_code", "")).strip().upper()
        return (ip, cc) if ip else None

    def via_trace():
        text = _https_body_through_socks(
            socks_port, "www.cloudflare.com", "/cdn-cgi/trace", per_try)
        fields = dict(line.split("=", 1) for line in text.splitlines()
                      if "=" in line)
        ip = str(fields.get("ip", "")).strip()
        cc = str(fields.get("loc", "")).strip().upper()
        return (ip, cc) if ip else None

    results: dict[str, tuple] = {}
    lock = threading.Lock()
    done = threading.Event()

    def _run(name, fn):
        try:
            value = fn()
        except Exception:
            value = None
        with lock:
            if value:
                results.setdefault(name, value)
                done.set()

    threads = [threading.Thread(target=_run, args=(name, fn), daemon=True,
                                 name=f"exit-info-{name}")
               for name, fn in (("ipwho", via_ipwho), ("trace", via_trace))]
    for thread in threads:
        thread.start()
    deadline = time.monotonic() + per_try + 0.5
    while time.monotonic() < deadline and not done.is_set():
        done.wait(timeout=min(0.1, max(0.0, deadline - time.monotonic())))
        if not any(thread.is_alive() for thread in threads):
            break
    with lock:
        return results.get("ipwho") or results.get("trace")


def wait_for_socks(socks_port: int, proc: "CoreProcess | None", timeout: float = 20.0) -> bool:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if proc is not None and proc.poll() is not None:
            return False
        try:
            with socket.create_connection(("127.0.0.1", socks_port), timeout=1.0):
                return True
        except OSError:
            time.sleep(0.25)
    return False


# --------------------------------------------------------------------------
# Core process wrapper
# --------------------------------------------------------------------------

class CoreProcess:
    def __init__(self, argv: list[str], cwd: Path | None = None,
                 on_line: Callable[[str], None] | None = None) -> None:
        self._proc = subprocess.Popen(
            argv,
            cwd=str(cwd) if cwd else None,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            stdin=subprocess.DEVNULL,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        self._tail: list[str] = []
        self._on_line = on_line
        self._reader = threading.Thread(target=self._drain, daemon=True)
        self._reader.start()

    def _drain(self) -> None:
        stream = self._proc.stdout
        if stream is None:
            return
        for raw in stream:
            line = raw.decode("utf-8", "replace").rstrip()
            self._tail.append(line)
            if len(self._tail) > 200:
                del self._tail[:100]
            if self._on_line is not None:
                try:
                    self._on_line(line)
                except Exception:
                    pass

    def poll(self) -> int | None:
        return self._proc.poll()

    def tail(self, limit: int = 800) -> str:
        return "\n".join(self._tail)[-limit:]

    def stop(self) -> None:
        if self._proc.poll() is None:
            try:
                self._proc.terminate()
                self._proc.wait(timeout=5)
            except Exception:
                try:
                    self._proc.kill()
                except Exception:
                    pass


# --------------------------------------------------------------------------
# HTTP proxy relay -> SOCKS5 (for the WinINET http= slot)
# --------------------------------------------------------------------------

class HttpRelay:
    def __init__(self, listen_port: int, socks_port: int) -> None:
        self._listen_port = listen_port
        self._socks_port = socks_port
        self._server: socket.socket | None = None
        self._thread: threading.Thread | None = None
        self._stopped = threading.Event()

    def start(self) -> None:
        server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        server.bind(("127.0.0.1", self._listen_port))
        server.listen(64)
        server.settimeout(0.5)
        self._server = server
        self._thread = threading.Thread(target=self._accept_loop, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stopped.set()
        if self._server is not None:
            try:
                self._server.close()
            except OSError:
                pass

    def _accept_loop(self) -> None:
        assert self._server is not None
        while not self._stopped.is_set():
            try:
                client, _ = self._server.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            threading.Thread(target=self._handle, args=(client,), daemon=True).start()

    def _handle(self, client: socket.socket) -> None:
        upstream: socket.socket | None = None
        try:
            client.settimeout(30)
            buf = b""
            while b"\r\n\r\n" not in buf and len(buf) < 65536:
                chunk = client.recv(8192)
                if not chunk:
                    return
                buf += chunk
            head, _, rest = buf.partition(b"\r\n\r\n")
            lines = head.decode("latin-1").split("\r\n")
            method, target, _version = lines[0].split(" ", 2)
            if method.upper() == "CONNECT":
                host, _, port = target.partition(":")
                upstream = socks5_connect(self._socks_port, host, int(port or 443), timeout=15)
                client.sendall(b"HTTP/1.1 200 Connection Established\r\n\r\n")
                if rest:
                    upstream.sendall(rest)
            else:
                # Absolute-form http://host[:port]/path -> origin form via SOCKS.
                stripped = target.split("://", 1)[-1]
                hostport, _, path = stripped.partition("/")
                host, _, port = hostport.partition(":")
                upstream = socks5_connect(self._socks_port, host, int(port or 80), timeout=15)
                lines[0] = f"{method} /{path} {_version}"
                upstream.sendall(("\r\n".join(lines) + "\r\n\r\n").encode("latin-1") + rest)
            self._pump(client, upstream)
        except Exception:
            pass
        finally:
            for s in (client, upstream):
                if s is not None:
                    try:
                        s.close()
                    except OSError:
                        pass

    @staticmethod
    def _pump(a: socket.socket, b: socket.socket) -> None:
        def forward(src: socket.socket, dst: socket.socket) -> None:
            try:
                while True:
                    data = src.recv(65536)
                    if not data:
                        break
                    dst.sendall(data)
            except OSError:
                pass
            try:
                dst.shutdown(socket.SHUT_WR)
            except OSError:
                pass

        t = threading.Thread(target=forward, args=(a, b), daemon=True)
        t.start()
        forward(b, a)
        t.join(timeout=5)


# --------------------------------------------------------------------------
# Coordinator base
# --------------------------------------------------------------------------

# Warm probe slot: a verified SOCKS-only probe core kept alive briefly
# so the winner connect adopts it instead of restarting (Tor bootstrap
# is the expensive one). Keyed by engine; an entry is only adopted for
# the same lock + launch fingerprint (Tor: same winning bridges), is
# re-verified with real traffic before Connected, and expires on a
# timer when another engine wins. Never touches the system proxy.
_WARM_PROBES: dict = {}
_WARM_LOCK = threading.Lock()


def _expire_warm(engine_id: str, proc) -> None:
    with _WARM_LOCK:
        entry = _WARM_PROBES.get(engine_id)
        if entry is None or entry.get("proc") is not proc:
            return
        _WARM_PROBES.pop(engine_id, None)
    try:
        proc.stop()
    except Exception:
        pass


class SocksEngineCoordinator:
    """Base: launch core -> wait for SOCKS -> verify real traffic -> apply
    the Windows proxy -> (on stop) restore the proxy and kill the core."""

    engine_id = "extra"
    socks_port = 21808
    http_port = 21809
    #: Tor only: keep a verified probe warm for winner adoption.
    warm_probe_reuse = False
    warm_ttl_s = 180.0

    def __init__(self, on_log: Callable[[str], None] | None = None) -> None:
        self._log = on_log or (lambda _text: None)
        self._proxy = WindowsProxy(self._log)
        self._proc: CoreProcess | None = None
        self._relay: HttpRelay | None = None
        self._lock = threading.Lock()
        self.connected = False
        self._cleanup_files: list[Path] = []
        # Auto country lock for this session only ("" = any country);
        # subclasses constrain their launch with it when they can.
        self._session_lock = ""

    # -- subclass hooks ----------------------------------------------------
    def _launch(self, status: StatusFn) -> CoreProcess:
        raise NotImplementedError

    def _verify_timeout(self) -> float:
        return 30.0

    def _warm_fingerprint(self) -> str:
        """Identity of the launch config a warm probe was started with
        (Tor overrides with its bridge list hash)."""
        return self.engine_id

    # -- warm probe reuse (Tor) -------------------------------------------
    def _take_warm(self, lock: str):
        """Pop the warm probe core if it matches lock+fingerprint and is
        still running; a stale/mismatched core is stopped, never adopted."""
        if not self.warm_probe_reuse:
            return None
        with _WARM_LOCK:
            entry = _WARM_PROBES.pop(self.engine_id, None)
        if entry is None:
            return None
        timer = entry.get("timer")
        if timer is not None:
            timer.cancel()
        proc = entry.get("proc")
        if (entry.get("lock") != lock
                or entry.get("fingerprint") != self._warm_fingerprint()
                or proc is None or proc.poll() is not None
                or time.monotonic() > float(entry.get("expires", 0))):
            if proc is not None:
                try:
                    proc.stop()
                except Exception:
                    pass
            return None
        return proc

    def _store_warm(self, proc, lock: str) -> None:
        timer = threading.Timer(
            self.warm_ttl_s, _expire_warm, args=(self.engine_id, proc))
        timer.daemon = True
        with _WARM_LOCK:
            old = _WARM_PROBES.pop(self.engine_id, None)
            _WARM_PROBES[self.engine_id] = {
                "proc": proc, "lock": lock,
                "fingerprint": self._warm_fingerprint(),
                "expires": time.monotonic() + self.warm_ttl_s,
                "timer": timer}
        if old is not None:
            if old.get("timer") is not None:
                old["timer"].cancel()
            old_proc = old.get("proc")
            if old_proc is not None and old_proc is not proc:
                try:
                    old_proc.stop()
                except Exception:
                    pass
        timer.start()

    def _discard_warm(self) -> None:
        with _WARM_LOCK:
            entry = _WARM_PROBES.pop(self.engine_id, None)
        if entry is None:
            return
        if entry.get("timer") is not None:
            entry["timer"].cancel()
        proc = entry.get("proc")
        if proc is not None and proc is not self._proc:
            try:
                proc.stop()
            except Exception:
                pass

    # -- lifecycle ---------------------------------------------------------
    def start(self, status: StatusFn, lock_country: str = "") -> None:
        with self._lock:
            if self.connected:
                return
            self._session_lock = str(lock_country or "").strip().upper()
            # Adopt a verified warm probe (Tor) instead of restarting
            # its bootstrap; real traffic + lock exit are re-verified
            # below before Connected, and a warm core that no longer
            # verifies falls back to one fresh launch.
            warm = self._take_warm(self._session_lock)
            for attempt in range(2):
                if warm is not None and attempt == 0:
                    status("starting",
                           "استفاده از تور گرمِ سنجش قبلی…",
                           "Reusing warm Tor probe…")
                    self._log(f"[auto] {self.engine_id} warm probe "
                              f"reused; no restart")
                    proc = warm
                else:
                    if attempt:
                        warm = None
                    status("starting", "در حال شروع موتور…",
                           "Starting engine…")
                    proc = self._launch(status)
                self._proc = proc
                try:
                    self._start_verified(status, proc)
                    return
                except Exception:
                    self._teardown()
                    if warm is None or attempt:
                        raise
                    self._log(f"[auto] {self.engine_id} warm probe no "
                              f"longer verifies; launching fresh")

    def _start_verified(self, status: StatusFn, proc) -> None:
        """Wait for SOCKS, verify real traffic (+ lock exit), then proxy.
        Raises on any failure; the caller tears down / retries fresh."""
        if not wait_for_socks(self.socks_port, proc, timeout=25.0):
            raise EngineError(
                f"Core did not open its SOCKS port ({self.socks_port}).\n{proc.tail()}"
            )
        status("verifying", "در حال بررسی ترافیک واقعی…",
               "Verifying real traffic…")
        deadline = time.monotonic() + self._verify_timeout()
        verified = False
        while time.monotonic() < deadline:
            if proc.poll() is not None:
                break
            if verify_through_socks(self.socks_port):
                verified = True
                break
            time.sleep(1.0)
        if not verified:
            raise EngineError(
                "The core started but no real traffic passed through the tunnel.\n"
                + proc.tail()
            )
        if self._session_lock:
            # Country lock: verify the real exit before the system
            # proxy is touched — never publish Connected (or route
            # traffic) through the wrong country.
            info = exit_info_through_socks(self.socks_port)
            country = str(info[1]).strip().upper() if info else ""
            if country != self._session_lock:
                raise EngineError(
                    f"خروجی واقعی {country or 'نامشخص'} است، نه "
                    f"{self._session_lock}؛ اتصال برقرار نشد. / "
                    f"Verified exit is {country or 'unknown'}, not "
                    f"{self._session_lock}; not connected.")
        self._relay = HttpRelay(self.http_port, self.socks_port)
        self._relay.start()
        self._proxy.enable(socks_port=self.socks_port,
                           http_port=self.http_port)
        self.connected = True
        status("connected", "متصل شد", "Connected")

        def _report_exit() -> None:
            info = exit_info_through_socks(self.socks_port)
            if info:
                ip, cc = info
                suffix = f" ({cc})" if cc else ""
                status("connected",
                       f"متصل شد · خروجی واقعی: {ip}{suffix}",
                       f"Connected · verified exit: {ip}{suffix}")

        threading.Thread(target=_report_exit, daemon=True).start()

    def stop(self, status: StatusFn | None = None) -> None:
        with self._lock:
            self._discard_warm()
            self._teardown()
            self.connected = False
            if status is not None:
                status("disconnected", "قطع شد", "Disconnected")

    def probe(self, timeout: float = 25.0, lock_country: str = ""):
        """Auto-race probe: SOCKS-only, real ping, teardown (or warm).

        Never touches the system proxy, never publishes Connected;
        skipped (None) while a session is live. Geph/Tor inherit this;
        Panel/SSH carry their own equivalents. Under a country lock the
        launch is constrained (subclass hook) and the real exit country
        must verify through the probe SOCKS. Returns
        (ping_ms, exit_country, probe_ms, verified=True) where ping_ms
        is one timed real HTTPS request (NOT bootstrap duration, which
        is probe_ms), or None on any failure/mismatch. Tor keeps a
        verified probe warm for winner adoption (same bridges + lock).
        """
        if self.connected:
            self._log(f"[auto] {self.engine_id} probe skipped: session already active")
            return None
        lock = str(lock_country or "").strip().upper()
        self._session_lock = lock
        proc = None
        keep_warm = False
        started = time.monotonic()
        deadline = started + max(1.0, float(timeout))
        try:
            warm = self._take_warm(lock)
            if warm is not None:
                proc = warm
                self._log(f"[auto] {self.engine_id} warm probe reused; "
                          f"no restart")
            else:
                proc = self._launch(lambda *_a: None)
            while time.monotonic() < deadline:
                if proc.poll() is not None:
                    self._log(f"[auto] {self.engine_id} probe failed: core exited "
                              f"code={proc.poll()} (binary/config/secret?)")
                    return None
                remaining = deadline - time.monotonic()
                ping_started = time.perf_counter()
                if verify_through_socks(
                        self.socks_port, timeout=min(4.0, remaining)):
                    ping = max(1, int(
                        (time.perf_counter() - ping_started) * 1000))
                    country = ""
                    if lock:
                        info = exit_info_through_socks(self.socks_port)
                        country = str(info[1]).strip().upper() if info else ""
                        if country != lock:
                            self._log(
                                f"[auto] {self.engine_id} probe exit="
                                f"{country or 'unknown'} != lock {lock}")
                            if not country and self.warm_probe_reuse:
                                # Real traffic verified; only the exit
                                # lookup failed transiently. Keep the
                                # warm core (no Tor restart) — adoption
                                # re-verifies the locked exit before
                                # Connected, so honesty is unchanged.
                                self._store_warm(proc, lock)
                                keep_warm = True
                                self._log(
                                    f"[auto] {self.engine_id} warm probe "
                                    f"kept despite exit-lookup failure")
                            return None
                    probe_ms = int((time.monotonic() - started) * 1000)
                    if self.warm_probe_reuse:
                        self._store_warm(proc, lock)
                        keep_warm = True
                        self._log(
                            f"[auto] {self.engine_id} warm probe kept "
                            f"for winner connect (ping={ping}ms)")
                    return (ping, country, probe_ms, True)
                time.sleep(0.5)
            self._log(f"[auto] {self.engine_id} probe failed: no verified traffic "
                      f"within {timeout:.0f}s (lock={lock or 'any'})")
            return None
        except Exception as exc:  # noqa: BLE001 - probe failure is a race result
            self._log(f"[auto] {self.engine_id} probe failed: "
                      f"{type(exc).__name__}: {exc}")
            return None
        finally:
            if proc is not None and not keep_warm:
                try:
                    proc.stop()
                except Exception:
                    pass
            for path in self._cleanup_files:
                try:
                    path.unlink(missing_ok=True)
                except OSError:
                    pass
            self._cleanup_files = []

    def _teardown(self) -> None:
        try:
            self._proxy.disable()
        except Exception:
            pass
        if self._relay is not None:
            self._relay.stop()
            self._relay = None
        if self._proc is not None:
            self._proc.stop()
            self._proc = None
        for path in self._cleanup_files:
            try:
                path.unlink(missing_ok=True)
            except OSError:
                pass
        self._cleanup_files = []

    def workdir(self, name: str) -> Path:
        folder = DATA_DIR / "extra" / name
        folder.mkdir(parents=True, exist_ok=True)
        return folder
