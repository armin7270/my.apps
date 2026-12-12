"""TIP SSH engine (Windows parity with Android ``engine/ssh/``, build 2.0.123).

An SSH session to the user's *own* server, exposed as a loopback SOCKS5
(dynamic forwarding: every SOCKS CONNECT becomes one SSH ``direct-tcpip``
channel), then plugged into the same chassis as the extra engines
(``extra/common.py``): real HTTPS traffic is verified *through* the SOCKS
port, only then is the Windows system proxy applied through the
transactional :class:`uac_desktop.engine.WindowsProxy` (previous proxy
restored on disconnect), and an HTTP relay serves the WinINET ``http=``
slot. The verified exit IP/country is reported after connect, like
Geph/Panel on Android. ``socks_port`` is also exposed so the parent can
chain a sing-box TUN inbound onto it exactly like the PoW/Tor pattern.

Auth is private key and/or password (keyboard-interactive answers the
password, like Android/BPB). The host key is TOFU-pinned by its OpenSSH
SHA256 fingerprint: the first key seen is learned and shown in settings,
a later mismatch is a hard failure *before* any credential is sent, and
the pin is resettable from the settings widget. Changing host/port drops
the pin (it belongs to the old server), mirroring Android.

SSH carries TCP only, honestly: SOCKS UDP ASSOCIATE is refused with
"command not supported" (QUIC/UDP apps fall back or fail, they never leak
around the tunnel through this engine), and domain CONNECTs are passed to
the SSH server unresolved, so names are resolved by the server, never by
the ISP resolver (the Windows system-proxy equivalent of Android's
fake-DNS map; there is no local DNS to fake in proxy mode).

Secrets (password, private key, passphrase) live only in
``%APPDATA%\\TipsTopNetwork\\ssh-engine.json`` (app-private storage, atomic
writes, owner-only permissions where the OS honours them), are never
logged, never pre-filled into the UI, and only presence flags reach the
settings state. The library is paramiko (LGPL-2.1-or-later; see
requirements.txt / TipsTopNetwork.spec) — imported lazily so a packaging
problem surfaces as a precise engine error, not an app crash.
"""

from __future__ import annotations

import base64
import hashlib
import io
import json
import os
import socket
import threading
import time
from dataclasses import dataclass, replace
from pathlib import Path
from typing import Callable

from .extra.common import EngineError, HttpRelay, StatusFn, exit_info_through_socks, verify_through_socks
from .paths import DATA_DIR

ENGINE_SSH = "ssh"
# Extra-engine port family: tor 21808, geph 21828, panel 21848, ssh 21858.
SOCKS_PORT = 21858
HTTP_PORT = 21859
STORE_FILE = DATA_DIR / "ssh-engine.json"

_CONNECT_TIMEOUT = 20.0
_PROBE_CONNECT_TIMEOUT = 15.0
_CHANNEL_TIMEOUT = 10.0
_DIAL_WAIT = 20.0
_VERIFY_TIMEOUT = 30.0

# Bilingual UI strings (fa, en). TIP naming, like the Android engine.
STRINGS = {
    "title": ("TIP SSH — سرور خودتان", "TIP SSH — your own server"),
    "desc": (
        "اتصال SSH به سرور خودتان؛ خروجی اینترنت از همان سرور می‌شود. فقط TCP است (UDP پشتیبانی نمی‌شود) و نام دامنه‌ها روی سرور حل می‌شوند.",
        "SSH to your own server; your exit becomes that server. TCP only (no UDP), and domain names are resolved on the server.",
    ),
    "setup_banner": (
        "هنوز سرور SSH تنظیم نشده است — میزبان، نام کاربری و رمز یا کلید خصوصی را وارد کنید.",
        "No SSH server yet — add host, username and a password or private key.",
    ),
    "host": ("میزبان (آدرس سرور)", "Host (server address)"),
    "port": ("پورت", "Port"),
    "username": ("نام کاربری", "Username"),
    "password": ("رمز عبور (خالی = بدون تغییر)", "Password (empty = keep saved)"),
    "password_saved": ("رمز ذخیره شده است؛ برای جایگزینی بنویسید", "Password saved; type to replace"),
    "private_key": ("کلید خصوصی (PEM؛ خالی = بدون تغییر)", "Private key (PEM; empty = keep saved)"),
    "private_key_saved": ("کلید ذخیره شده است؛ برای جایگزینی بچسبانید", "Key saved; paste to replace"),
    "passphrase": ("رمز کلید خصوصی (اگر دارد)", "Key passphrase (if any)"),
    "keepalive": ("Keepalive (ثانیه، ۰ = خاموش)", "Keepalive (seconds, 0 = off)"),
    "fingerprint": ("اثر انگشت کلید میزبان (TOFU)", "Pinned host-key fingerprint (TOFU)"),
    "fingerprint_none": ("هنوز ثبت نشده — در اولین اتصال ثبت می‌شود", "Not pinned yet — learned on first connect"),
    "reset_pin": ("پاک کردن اثر انگشت ثبت‌شده", "Reset pinned fingerprint"),
    "clear_password": ("حذف رمز ذخیره‌شده", "Clear saved password"),
    "clear_key": ("حذف کلید ذخیره‌شده", "Clear saved key"),
    "save": ("ذخیره تنظیمات SSH", "Save SSH settings"),
    "saved": ("تنظیمات SSH ذخیره شد", "SSH settings saved"),
    "starting": ("در حال اتصال SSH به {label}…", "Connecting SSH to {label}…"),
    "verifying": ("در حال بررسی ترافیک واقعی…", "Verifying real traffic…"),
    "connected": ("متصل شد · TIP SSH · {label}", "Connected · TIP SSH · {label}"),
    "connected_exit": (
        "متصل شد · TIP SSH · {label} · خروجی واقعی: {ip}{suffix}",
        "Connected · TIP SSH · {label} · verified exit: {ip}{suffix}",
    ),
    "disconnected": ("قطع شد", "Disconnected"),
}


def _t(key: str, language: str = "fa", **fmt: object) -> str:
    fa, en = STRINGS[key]
    text = en if language == "en" else fa
    return text.format(**fmt) if fmt else text


class SshAuthError(EngineError):
    """Fatal: wrong credentials/key. Reconnecting will not fix it."""

    fatal = True


class SshHostKeyMismatch(EngineError):
    """Fatal: server key differs from the TOFU pin. Hard fail, pre-auth."""

    fatal = True


# --------------------------------------------------------------------------
# Settings + secrets store (Android SshSettings/SshSettingsStore parity)
# --------------------------------------------------------------------------

@dataclass(frozen=True)
class SshSettings:
    host: str = ""
    port: int = 22
    username: str = ""
    pinned_host_key: str = ""          # "SHA256:…" or "" = trust on first use
    keepalive_seconds: int = 15
    has_password: bool = False         # presence flags only, never values
    has_private_key: bool = False

    @property
    def is_configured(self) -> bool:
        return bool(self.host.strip() and self.username.strip()
                    and (self.has_password or self.has_private_key))

    @property
    def server_label(self) -> str:
        """``host:port`` for labels/logs (never carries credentials)."""
        return f"{self.host}:{self.port}" if self.host.strip() else ""

    def validated(self) -> "SshSettings":
        return replace(
            self,
            host=self.host.strip(),
            port=max(1, min(65535, int(self.port or 22))),
            username=self.username.strip(),
            pinned_host_key=self.pinned_host_key.strip(),
            keepalive_seconds=max(0, min(300, int(self.keepalive_seconds or 0))),
        )


@dataclass(frozen=True)
class SshSecrets:
    password: str = ""
    private_key: str = ""
    passphrase: str = ""

    def __repr__(self) -> str:  # never leak into logs/tracebacks
        return "SshSecrets(<redacted>)"


class SshStore:
    """App-private JSON store; secrets and settings in one owner-only file."""

    def __init__(self, path: Path = STORE_FILE) -> None:
        self._path = Path(path)
        self._lock = threading.Lock()
        self._data: dict = {}
        try:
            raw = json.loads(self._path.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                self._data = raw
        except (OSError, ValueError):
            pass

    # -- reads -------------------------------------------------------------
    def settings(self) -> SshSettings:
        d = self._data
        return SshSettings(
            host=str(d.get("host", "")),
            port=int(d.get("port", 22) or 22),
            username=str(d.get("username", "")),
            pinned_host_key=str(d.get("pinned_host_key", "")),
            keepalive_seconds=int(d.get("keepalive_seconds", 15) or 0),
            has_password=bool(d.get("password")),
            has_private_key=bool(d.get("private_key")),
        ).validated()

    def secrets(self) -> SshSecrets:
        """Credentials. Coordinator use only; never log the result."""
        d = self._data
        return SshSecrets(
            password=str(d.get("password", "")),
            private_key=str(d.get("private_key", "")),
            passphrase=str(d.get("passphrase", "")),
        )

    # -- writes ------------------------------------------------------------
    def update(self, settings: SshSettings) -> SshSettings:
        """Persist non-secret settings.

        Changing host/port drops the pinned host key unless the new value
        pins a different one (Android/BPB rule).
        """
        with self._lock:
            old = self.settings()
            nxt = settings.validated()
            if (nxt.host != old.host or nxt.port != old.port) \
                    and nxt.pinned_host_key == old.pinned_host_key:
                nxt = replace(nxt, pinned_host_key="")
            self._data.update(
                host=nxt.host, port=nxt.port, username=nxt.username,
                pinned_host_key=nxt.pinned_host_key,
                keepalive_seconds=nxt.keepalive_seconds,
            )
            self._save_locked()
            return self.settings()

    def save_secrets(self, password: str | None = None,
                     private_key: str | None = None,
                     passphrase: str | None = None) -> SshSettings:
        """None keeps the stored value, "" clears it (Android semantics)."""
        with self._lock:
            if password is not None:
                self._data["password"] = password
            if private_key is not None:
                self._data["private_key"] = private_key
            if passphrase is not None:
                self._data["passphrase"] = passphrase
            self._save_locked()
            return self.settings()

    def pin_host_key(self, fingerprint: str) -> None:
        """TOFU: remember the first host key seen for the current server."""
        if not fingerprint.strip() or self.settings().pinned_host_key:
            return
        self.update(replace(self.settings(), pinned_host_key=fingerprint.strip()))

    def clear_pinned_host_key(self) -> SshSettings:
        return self.update(replace(self.settings(), pinned_host_key=""))

    def _save_locked(self) -> None:
        self._path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self._path.with_suffix(".tmp")
        tmp.write_text(json.dumps(self._data, ensure_ascii=False, indent=1),
                       encoding="utf-8")
        try:
            os.chmod(tmp, 0o600)  # honoured on POSIX; Windows keeps the ACL
        except OSError:
            pass
        tmp.replace(self._path)
        try:
            os.chmod(self._path, 0o600)
        except OSError:
            pass


_STORE: SshStore | None = None


def get_store() -> SshStore:
    global _STORE
    if _STORE is None:
        _STORE = SshStore()
    return _STORE


def is_configured(store: SshStore | None = None) -> bool:
    """True when host + username + (password or key) are present."""
    return (store or get_store()).settings().is_configured


def setup_banner_text(language: str = "fa",
                      store: SshStore | None = None) -> str | None:
    """Setup banner for the UI, or None when SSH is already configured."""
    if is_configured(store):
        return None
    return _t("setup_banner", language)


def host_key_fingerprint(key_bytes: bytes) -> str:
    """OpenSSH SHA256 fingerprint format, same as Android/BPB/OpenSSH."""
    digest = hashlib.sha256(key_bytes).digest()
    return "SHA256:" + base64.b64encode(digest).decode("ascii").rstrip("=")


def validate_private_key_pem(key: str) -> None:
    """Android/BPB sanity checks, same user-facing wording. Raises EngineError."""
    trimmed = key.strip()
    if "PuTTY-User-Key-File" in trimmed:
        raise EngineError(
            "PuTTY (.ppk) keys aren't supported: in PuTTYgen, export it as an OpenSSH key")
    if trimmed.startswith(("ssh-", "ecdsa-", "sk-")):
        raise EngineError("That is a public key: paste the private key in TIP SSH settings")
    if "PRIVATE KEY" not in trimmed:
        raise EngineError(
            "The private key isn't valid: paste the whole key, with its BEGIN and END lines")


# --------------------------------------------------------------------------
# Paramiko session (lazy import; TOFU checked before any auth attempt)
# --------------------------------------------------------------------------

def _paramiko():
    try:
        import paramiko
    except Exception as exc:  # packaging problem must be a precise error
        raise EngineError(
            "TIP SSH library (paramiko) is not available in this build; "
            f"reinstall TipsTopNetwork. ({type(exc).__name__})") from exc
    return paramiko


def _load_private_key(paramiko, pem: str, passphrase: str):
    validate_private_key_pem(pem)
    classes = [getattr(paramiko, name, None)
               for name in ("Ed25519Key", "ECDSAKey", "RSAKey", "DSSKey")]
    last: Exception | None = None
    for cls in classes:
        if cls is None:
            continue
        try:
            return cls.from_private_key(io.StringIO(pem),
                                        password=passphrase or None)
        except Exception as exc:  # wrong class for this key; try the next
            last = exc
    password_required = getattr(paramiko, "PasswordRequiredException", None)
    if last is not None and ("passphrase" in str(last).lower()
                             or (password_required is not None
                                 and isinstance(last, password_required))):
        raise SshAuthError(
            "The private key is encrypted or the passphrase is wrong") from last
    raise SshAuthError(
        "The private key can't be read: check that it is complete and unchanged") from last


def _open_transport(store: SshStore, settings: SshSettings,
                    timeout: float, log: Callable[[str], None]):
    """Connect + TOFU-check + authenticate one SSH transport.

    The host key is verified (and learned on first use) *before* any
    credential is offered; a mismatch closes the socket unauthenticated.
    """
    paramiko = _paramiko()
    secrets = store.secrets()
    label = settings.server_label
    try:
        sock = socket.create_connection((settings.host, settings.port),
                                        timeout=timeout)
    except OSError as exc:
        raise EngineError(
            f"SSH server {label} did not answer ({type(exc).__name__})") from exc
    sock.settimeout(timeout)
    transport = paramiko.Transport(sock)
    transport.banner_timeout = timeout
    transport.auth_timeout = timeout
    try:
        transport.start_client(timeout=timeout)
        server_key = transport.get_remote_server_key()
        fingerprint = host_key_fingerprint(server_key.asbytes())
        pinned = settings.pinned_host_key
        if pinned and pinned != fingerprint:
            raise SshHostKeyMismatch(
                f"SSH host key changed for {label} (pinned {pinned}, "
                f"server sent {fingerprint}). If you trust the new key, "
                "reset the pinned key in TIP SSH settings.")
        if not pinned:
            store.pin_host_key(fingerprint)
            log(f"[ssh] pinned host key for {label}: {fingerprint}")

        # Auth order mirrors Android: key first when both are present,
        # then password, then keyboard-interactive answering the password.
        errors: list[str] = []
        if secrets.private_key.strip():
            pkey = _load_private_key(paramiko, secrets.private_key,
                                     secrets.passphrase)
            try:
                transport.auth_publickey(settings.username, pkey)
            except Exception as exc:
                errors.append(type(exc).__name__)
        if not transport.is_authenticated() and secrets.password:
            try:
                transport.auth_password(settings.username, secrets.password)
            except Exception as exc:
                errors.append(type(exc).__name__)
        if not transport.is_authenticated() and secrets.password:
            def _interactive(_title, _instructions, prompts):
                return [secrets.password for _ in prompts]
            try:
                transport.auth_interactive(settings.username, _interactive)
            except Exception as exc:
                errors.append(type(exc).__name__)
        if not transport.is_authenticated():
            raise SshAuthError(
                f"SSH login failed for {label} — wrong username, password or key")
    except EngineError:
        transport.close()
        raise
    except Exception as exc:
        transport.close()
        raise EngineError(
            f"SSH connect to {label} failed: {type(exc).__name__}") from exc
    if settings.keepalive_seconds > 0:
        try:
            transport.set_keepalive(settings.keepalive_seconds)
        except Exception:
            pass
    sock.settimeout(None)
    return transport


# --------------------------------------------------------------------------
# Local SOCKS5 front (CONNECT only; UDP refused honestly)
# --------------------------------------------------------------------------

class _SocksServer:
    def __init__(self, dial: Callable[[str, int], object | None]) -> None:
        self._dial = dial
        self._server: socket.socket | None = None
        self._stopped = threading.Event()
        self._live: set[socket.socket] = set()
        self._lock = threading.Lock()

    def start(self, port: int) -> bool:
        self.stop()
        server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            server.bind(("127.0.0.1", port))
            server.listen(128)
        except OSError:
            server.close()
            return False
        server.settimeout(0.5)
        self._server = server
        self._stopped.clear()
        threading.Thread(target=self._accept_loop, name="ssh-socks-accept",
                         daemon=True).start()
        return True

    def stop(self) -> None:
        self._stopped.set()
        if self._server is not None:
            try:
                self._server.close()
            except OSError:
                pass
            self._server = None
        with self._lock:
            live, self._live = list(self._live), set()
        for client in live:
            try:
                client.close()
            except OSError:
                pass

    @property
    def running(self) -> bool:
        return self._server is not None and not self._stopped.is_set()

    def _accept_loop(self) -> None:
        server = self._server
        assert server is not None
        while not self._stopped.is_set():
            try:
                client, _ = server.accept()
            except socket.timeout:
                continue
            except OSError:
                break
            with self._lock:
                self._live.add(client)
            threading.Thread(target=self._handle, args=(client,),
                             name="ssh-socks", daemon=True).start()

    @staticmethod
    def _read_exact(client: socket.socket, count: int) -> bytes:
        data = b""
        while len(data) < count:
            chunk = client.recv(count - len(data))
            if not chunk:
                raise ConnectionError("socks eof")
            data += chunk
        return data

    @staticmethod
    def _reply(client: socket.socket, rep: int) -> None:
        client.sendall(bytes([5, rep, 0, 1, 0, 0, 0, 0, 0, 0]))

    def _handle(self, client: socket.socket) -> None:
        channel = None
        try:
            client.settimeout(10.0)  # handshake deadline (Android: 10 s)
            greet = self._read_exact(client, 2)
            if greet[0] != 5:
                return
            if greet[1]:
                self._read_exact(client, greet[1])
            client.sendall(b"\x05\x00")
            head = self._read_exact(client, 4)
            if head[0] != 5:
                return
            atyp = head[3]
            if atyp == 1:
                host = socket.inet_ntoa(self._read_exact(client, 4))
            elif atyp == 3:
                length = self._read_exact(client, 1)[0]
                if length == 0:
                    return
                host = self._read_exact(client, length).decode("ascii", "strict")
            elif atyp == 4:
                host = socket.inet_ntop(socket.AF_INET6,
                                        self._read_exact(client, 16))
            else:
                self._reply(client, 8)  # address type not supported
                return
            port = int.from_bytes(self._read_exact(client, 2), "big")
            if head[1] != 1:  # CONNECT only; UDP ASSOCIATE/BIND refused
                self._reply(client, 7)  # command not supported (TCP only)
                return
            client.settimeout(None)
            channel = self._dial(host, port)
            if channel is None:
                self._reply(client, 4)  # host unreachable
                return
            self._reply(client, 0)
            self._relay(client, channel)
        except Exception:
            pass  # client resets / dead channels are normal; stay quiet
        finally:
            if channel is not None:
                try:
                    channel.close()  # type: ignore[attr-defined]
                except Exception:
                    pass
            with self._lock:
                self._live.discard(client)
            try:
                client.close()
            except OSError:
                pass

    @staticmethod
    def _relay(client: socket.socket, channel) -> None:
        def pump(src, dst) -> None:
            try:
                while True:
                    data = src.recv(65536)
                    if not data:
                        break
                    dst.sendall(data)
            except Exception:
                pass
            try:
                dst.shutdown(socket.SHUT_WR)
            except Exception:
                pass

        up = threading.Thread(target=pump, args=(client, channel), daemon=True)
        up.start()
        pump(channel, client)
        up.join(timeout=5)


def _free_port() -> int:
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


# --------------------------------------------------------------------------
# Coordinator (extra-engine contract: start(status)/stop(status)/connected)
# --------------------------------------------------------------------------

class SshCoordinator:
    """TIP SSH coordinator; same surface as Geph/Tor coordinators."""

    engine_id = ENGINE_SSH
    socks_port = SOCKS_PORT
    http_port = HTTP_PORT

    def __init__(self, on_log: Callable[[str], None] | None = None,
                 store: SshStore | None = None) -> None:
        self._log = on_log or (lambda _text: None)
        self._store = store or get_store()
        self._lock = threading.Lock()
        self._transport = None
        self._socks = _SocksServer(self._dial)
        self._relay: HttpRelay | None = None
        self._proxy = None  # WindowsProxy, created lazily (winreg import)
        self._stopping = threading.Event()
        self._stopping.set()
        self._fatal: str | None = None
        self.connected = False
        self.exit_ip = ""
        self.country_code = ""
        self.latency_ms: int | None = None
        self.server_label = ""

    # -- helpers -----------------------------------------------------------
    def is_configured(self) -> bool:
        return self._store.settings().is_configured

    @property
    def pinned_host_key(self) -> str:
        return self._store.settings().pinned_host_key

    def _windows_proxy(self):
        if self._proxy is None:
            from .engine import WindowsProxy
            self._proxy = WindowsProxy(self._log)
        return self._proxy

    def _check_configured(self, settings: SshSettings) -> None:
        if not (settings.host and settings.username):
            raise EngineError(
                "No SSH server yet — add host and username in TIP SSH settings")
        if not (settings.has_password or settings.has_private_key):
            raise EngineError(
                "No SSH password or private key yet — add one in TIP SSH settings")

    # -- lifecycle ---------------------------------------------------------
    def start(self, status: StatusFn, lock_country: str = "") -> None:
        # Verify-only engine: the exit is the user's server country;
        # under a lock it must verify before the proxy is enabled.
        lock = str(lock_country or "").strip().upper()
        with self._lock:
            if self.connected:
                return
            settings = self._store.settings()
            self._check_configured(settings)
            self.server_label = settings.server_label
            self._stopping.clear()
            self._fatal = None
            status("starting",
                   _t("starting", "fa", label=settings.server_label),
                   _t("starting", "en", label=settings.server_label))
            try:
                self._transport = _open_transport(
                    self._store, settings, _CONNECT_TIMEOUT, self._log)
                if not self._socks.start(self.socks_port):
                    raise EngineError(
                        f"SSH SOCKS could not listen on {self.socks_port}")
                status("verifying", _t("verifying", "fa"), _t("verifying", "en"))
                self.latency_ms = self._verify()
                if self.latency_ms is None:
                    raise EngineError(
                        f"no answer through SSH server {settings.server_label}")
                if lock:
                    info = exit_info_through_socks(self.socks_port)
                    country = str(info[1]).strip().upper() if info else ""
                    if country != lock:
                        raise EngineError(
                            f"خروجی سرور SSH {country or 'نامشخص'} است، نه "
                            f"{lock}؛ اتصال برقرار نشد. / SSH server exit is "
                            f"{country or 'unknown'}, not {lock}; not connected.")
                    self.country_code = country
                self._relay = HttpRelay(self.http_port, self.socks_port)
                self._relay.start()
                self._windows_proxy().enable(socks_port=self.socks_port,
                                             http_port=self.http_port)
                self.connected = True
                status("connected",
                       _t("connected", "fa", label=settings.server_label),
                       _t("connected", "en", label=settings.server_label))
                self._log(f"[ssh] connected {settings.server_label} "
                          f"{self.latency_ms}ms")
                threading.Thread(target=self._reconnect_watcher,
                                 args=(settings,), name="ssh-reconnect",
                                 daemon=True).start()
                threading.Thread(target=self._report_exit, args=(status,),
                                 name="ssh-exit-verify", daemon=True).start()
            except Exception:
                self._teardown_locked()
                raise

    def stop(self, status: StatusFn | None = None) -> None:
        with self._lock:
            self._teardown_locked()
            self.connected = False
            if status is not None:
                status("disconnected", _t("disconnected", "fa"),
                       _t("disconnected", "en"))

    def _teardown_locked(self) -> None:
        self._stopping.set()
        if self._proxy is not None:
            try:
                self._proxy.disable()
            except Exception:
                pass
        if self._relay is not None:
            self._relay.stop()
            self._relay = None
        self._socks.stop()
        if self._transport is not None:
            try:
                self._transport.close()
            except Exception:
                pass
            self._transport = None
        self._fatal = None

    def _verify(self) -> int | None:
        """Real HTTPS through the SOCKS path; latency ms or None."""
        deadline = time.monotonic() + _VERIFY_TIMEOUT
        while time.monotonic() < deadline and not self._stopping.is_set():
            started = time.perf_counter()
            if verify_through_socks(self.socks_port):
                return max(1, int((time.perf_counter() - started) * 1000))
            time.sleep(1.0)
        return None

    def _report_exit(self, status: StatusFn) -> None:
        info = exit_info_through_socks(self.socks_port)
        if not info or not self.connected:
            return
        self.exit_ip, self.country_code = info
        suffix = f" ({self.country_code})" if self.country_code else ""
        self._log(f"[ssh] verified exit {self.exit_ip}{suffix} "
                  f"server={self.server_label}")
        status("connected",
               _t("connected_exit", "fa", label=self.server_label,
                  ip=self.exit_ip, suffix=suffix),
               _t("connected_exit", "en", label=self.server_label,
                  ip=self.exit_ip, suffix=suffix))

    # -- dial + reconnect ----------------------------------------------------
    def _dial(self, host: str, port: int):
        """SOCKS dial: wait briefly for a reconnect, then open a channel."""
        deadline = time.monotonic() + _DIAL_WAIT
        while True:
            if self._stopping.is_set() or self._fatal:
                return None
            transport = self._transport
            if transport is not None and transport.is_active():
                try:
                    channel = transport.open_channel(
                        "direct-tcpip", (host, port), ("127.0.0.1", 0),
                        timeout=_CHANNEL_TIMEOUT)
                    channel.settimeout(None)
                    return channel
                except Exception:
                    return None
            if time.monotonic() >= deadline:
                return None
            time.sleep(0.2)

    def _reconnect_watcher(self, settings: SshSettings) -> None:
        backoff = 1.0
        while not self._stopping.is_set() and self.connected:
            time.sleep(2.0)
            if self._stopping.is_set() or not self.connected:
                break
            transport = self._transport
            if transport is not None and transport.is_active():
                backoff = 1.0
                continue
            if self._fatal:
                break
            self._log(f"[ssh] session lost; reconnecting to "
                      f"{settings.server_label}")
            while not self._stopping.is_set() and self.connected \
                    and not self._fatal:
                try:
                    nxt = _open_transport(self._store, settings,
                                          _CONNECT_TIMEOUT, self._log)
                except EngineError as exc:
                    if getattr(exc, "fatal", False):
                        self._fatal = str(exc)
                        self._log(f"[ssh] reconnect stopped: {exc}")
                        break
                    time.sleep(backoff)
                    backoff = min(backoff * 2, 30.0)
                    continue
                if self._stopping.is_set() or not self.connected:
                    nxt.close()
                    break
                old, self._transport = self._transport, nxt
                if old is not None:
                    try:
                        old.close()
                    except Exception:
                        pass
                backoff = 1.0
                self._log(f"[ssh] reconnected to {settings.server_label}")
                break

    # -- Auto-race probe -----------------------------------------------------
    def probe(self, timeout: float = 25.0, lock_country: str = ""):
        """One real SSH connect + SOCKS ping, clean teardown.

        Skipped (None) when unconfigured or a session is live; never
        publishes Connected and never touches the system proxy.
        """
        if self.connected:
            return None
        settings = self._store.settings()
        if not settings.is_configured:
            return None
        transport = None
        server = None
        probe_started = time.monotonic()
        try:
            transport = _open_transport(self._store, settings,
                                        min(_PROBE_CONNECT_TIMEOUT, timeout),
                                        self._log)

            def dial(host: str, port: int):
                try:
                    channel = transport.open_channel(
                        "direct-tcpip", (host, port), ("127.0.0.1", 0),
                        timeout=_CHANNEL_TIMEOUT)
                    channel.settimeout(None)
                    return channel
                except Exception:
                    return None

            server = _SocksServer(dial)
            port = _free_port()
            if not server.start(port):
                return None
            started = time.perf_counter()
            if not verify_through_socks(port, timeout=min(10.0, timeout)):
                return None
            ping = max(1, int((time.perf_counter() - started) * 1000))
            if ping > timeout * 1000:
                return None
            lock = str(lock_country or "").strip().upper()
            probe_ms = int((time.monotonic() - probe_started) * 1000)
            if not lock:
                return (ping, "", probe_ms, True)
            info = exit_info_through_socks(port)
            country = str(info[1]).strip().upper() if info else ""
            if country != lock:
                self._log(f"[auto] ssh probe exit={country or 'unknown'} "
                          f"!= lock {lock}")
                return None
            return (ping, country, probe_ms, True)
        except Exception:
            return None
        finally:
            if server is not None:
                server.stop()
            if transport is not None:
                try:
                    transport.close()
                except Exception:
                    pass

    def healthy(self) -> bool:
        return bool(self.connected and not self._fatal
                    and self._transport is not None
                    and self._transport.is_active()
                    and verify_through_socks(self.socks_port, timeout=8.0))


# --------------------------------------------------------------------------
# Settings widget for the parent to embed (masked secrets, FA/EN)
# --------------------------------------------------------------------------

try:
    from PySide6.QtCore import Qt as _Qt
    from PySide6.QtWidgets import (
                                   QHBoxLayout as _QHBoxLayout,
                                   QLabel as _QLabel, QLineEdit as _QLineEdit,
                                   QPlainTextEdit as _QPlainTextEdit,
                                   QPushButton as _QPushButton,
                                   QSpinBox as _QSpinBox,
                                   QVBoxLayout as _QVBoxLayout,
                                   QWidget as _QWidget)
    _HAS_QT = True
except Exception:  # headless import (tests) must not require Qt
    _HAS_QT = False


if _HAS_QT:
    class SshSettingsWidget(_QWidget):
        """TIP SSH settings card. Secrets are write-only in the UI:
        saved values are never shown back, only presence placeholders."""

        def __init__(self, parent=None, *, language: str = "fa",
                     store: SshStore | None = None,
                     show_setup_banner: bool = True,
                     on_saved: Callable[[SshSettings], None] | None = None) -> None:
            super().__init__(parent)
            self._language = "en" if language == "en" else "fa"
            self._store = store or get_store()
            self._on_saved = on_saved
            self._show_setup_banner = show_setup_banner
            self._build()
            self.refresh()

        def _tr(self, key: str) -> str:
            return _t(key, self._language)

        def set_language(self, language: str) -> None:
            self._language = "en" if language == "en" else "fa"
            self.refresh()

        def _build(self) -> None:
            layout = _QVBoxLayout(self)
            layout.setContentsMargins(0, 0, 0, 0)
            layout.setSpacing(8)
            self.banner = _QLabel()
            self.banner.setObjectName("sshSetupBanner")
            self.banner.setWordWrap(True)
            layout.addWidget(self.banner)
            self.desc = _QLabel()
            self.desc.setWordWrap(True)
            layout.addWidget(self.desc)

            row = _QHBoxLayout()
            self.host = _QLineEdit()
            self.port = _QSpinBox()
            self.port.setRange(1, 65535)
            row.addWidget(self.host, 1)
            row.addWidget(self.port)
            layout.addLayout(row)
            self.username = _QLineEdit()
            layout.addWidget(self.username)
            self.password = _QLineEdit()
            self.password.setEchoMode(_QLineEdit.Password)
            layout.addWidget(self.password)
            self.private_key = _QPlainTextEdit()
            self.private_key.setMaximumHeight(90)
            layout.addWidget(self.private_key)
            self.passphrase = _QLineEdit()
            self.passphrase.setEchoMode(_QLineEdit.Password)
            layout.addWidget(self.passphrase)

            row = _QHBoxLayout()
            self.keepalive_label = _QLabel()
            self.keepalive = _QSpinBox()
            self.keepalive.setRange(0, 300)
            row.addWidget(self.keepalive_label)
            row.addWidget(self.keepalive)
            row.addStretch(1)
            layout.addLayout(row)

            self.fingerprint_label = _QLabel()
            self.fingerprint_label.setWordWrap(True)
            self.fingerprint_label.setTextInteractionFlags(
                _Qt.TextSelectableByMouse)
            layout.addWidget(self.fingerprint_label)
            row = _QHBoxLayout()
            self.reset_pin_btn = _QPushButton()
            self.reset_pin_btn.clicked.connect(self._reset_pin)
            self.clear_password_btn = _QPushButton()
            self.clear_password_btn.clicked.connect(
                lambda: self._clear_secret("password"))
            self.clear_key_btn = _QPushButton()
            self.clear_key_btn.clicked.connect(
                lambda: self._clear_secret("private_key"))
            row.addWidget(self.reset_pin_btn)
            row.addWidget(self.clear_password_btn)
            row.addWidget(self.clear_key_btn)
            row.addStretch(1)
            layout.addLayout(row)

            row = _QHBoxLayout()
            self.save_btn = _QPushButton()
            self.save_btn.setObjectName("sshSaveButton")
            self.save_btn.clicked.connect(self.save)
            self.note = _QLabel()
            row.addWidget(self.save_btn)
            row.addWidget(self.note, 1)
            layout.addLayout(row)

        def refresh(self) -> None:
            settings = self._store.settings()
            banner = setup_banner_text(self._language, self._store) \
                if self._show_setup_banner else None
            self.banner.setText(banner or "")
            self.banner.setVisible(bool(banner))
            self.desc.setText(self._tr("desc"))
            self.host.setPlaceholderText(self._tr("host"))
            self.host.setText(settings.host)
            self.port.setValue(settings.port)
            self.username.setPlaceholderText(self._tr("username"))
            self.username.setText(settings.username)
            self.password.clear()
            self.password.setPlaceholderText(
                self._tr("password_saved") if settings.has_password
                else self._tr("password"))
            self.private_key.clear()
            self.private_key.setPlaceholderText(
                self._tr("private_key_saved") if settings.has_private_key
                else self._tr("private_key"))
            self.passphrase.clear()
            self.passphrase.setPlaceholderText(self._tr("passphrase"))
            self.keepalive_label.setText(self._tr("keepalive"))
            self.keepalive.setValue(settings.keepalive_seconds)
            pin = settings.pinned_host_key or self._tr("fingerprint_none")
            self.fingerprint_label.setText(f"{self._tr('fingerprint')}: {pin}")
            self.reset_pin_btn.setText(self._tr("reset_pin"))
            self.reset_pin_btn.setEnabled(bool(settings.pinned_host_key))
            self.clear_password_btn.setText(self._tr("clear_password"))
            self.clear_password_btn.setEnabled(settings.has_password)
            self.clear_key_btn.setText(self._tr("clear_key"))
            self.clear_key_btn.setEnabled(settings.has_private_key)
            self.save_btn.setText(self._tr("save"))

        def save(self) -> SshSettings:
            settings = self._store.settings()
            settings = self._store.update(replace(
                settings,
                host=self.host.text(), port=self.port.value(),
                username=self.username.text(),
                keepalive_seconds=self.keepalive.value()))
            password = self.password.text()
            key = self.private_key.toPlainText().strip()
            passphrase = self.passphrase.text()
            settings = self._store.save_secrets(
                password=password if password else None,
                private_key=key if key else None,
                passphrase=passphrase if passphrase else None)
            self.note.setText(self._tr("saved"))
            self.refresh()
            if self._on_saved is not None:
                self._on_saved(settings)
            return settings

        def _reset_pin(self) -> None:
            self._store.clear_pinned_host_key()
            self.refresh()

        def _clear_secret(self, which: str) -> None:
            if which == "password":
                self._store.save_secrets(password="")
            else:
                self._store.save_secrets(private_key="", passphrase="")
            self.refresh()
else:
    class SshSettingsWidget:  # type: ignore[no-redef]
        """Placeholder when Qt is unavailable (headless import)."""

        def __init__(self, *args, **kwargs) -> None:
            raise RuntimeError("PySide6 is required for SshSettingsWidget")


__all__ = [
    "ENGINE_SSH", "SOCKS_PORT", "HTTP_PORT", "STRINGS",
    "SshSettings", "SshSecrets", "SshStore", "SshCoordinator",
    "SshSettingsWidget", "SshAuthError", "SshHostKeyMismatch",
    "get_store", "is_configured", "setup_banner_text",
    "host_key_fingerprint", "validate_private_key_pem",
]
