"""Windows system proxy (WinINET) with transactional safe restore.

Adapted from the UAC-SNI-Spoofer-Windows 1.1.4 WindowsProxy architecture
(Floxu1, GPL-3.0 — see NOTICE.md), rebuilt on TipFree's unified owner
record: the user's previous ProxyEnable/ProxyServer/ProxyOverride values
(including "value did not exist") are snapshotted into the owner record
*before* the registry is touched. Restore happens only while the current
registry values are still exactly the ones we applied — if the user (or
another program) changed the proxy after us, their newer setting wins and
we leave it alone. The registry backend is injectable so the whole
transaction is unit-tested without touching a real registry; on Windows
the real backend reads/writes HKCU Internet Settings and broadcasts the
WinINET settings-changed notification.
"""

from __future__ import annotations

import sys
from typing import Callable

from .owner import OwnerStore, identity_alive, new_record

INTERNET_SETTINGS = r"Software\Microsoft\Windows\CurrentVersion\Internet Settings"
NAMES = ("ProxyEnable", "ProxyServer", "ProxyOverride")
REG_SZ = 1
REG_DWORD = 4
DEFAULT_BYPASS = "<local>;localhost;127.*"


class ProxyError(RuntimeError):
    pass


class ProxyOwnedError(ProxyError):
    """A live TipFree instance already owns the system proxy."""


# ---------- backends ----------
class MemoryBackend:
    """In-memory registry stand-in with the real backend's contract."""

    def __init__(self, initial: dict | None = None):
        self.values: dict[str, dict] = {}
        for name, entry in (initial or {}).items():
            self.values[name] = dict(entry)
        self.refresh_count = 0
        self.fail_on_write: str | None = None  # test hook

    def read_entry(self, name: str) -> dict:
        entry = self.values.get(name)
        return dict(entry) if entry else {"exists": False}

    def write_entry(self, name: str, value, value_type: int) -> None:
        if self.fail_on_write == name:
            raise OSError(f"simulated registry failure on {name}")
        self.values[name] = {"exists": True, "value": value,
                             "type": int(value_type)}

    def delete_entry(self, name: str) -> None:
        self.values.pop(name, None)

    def refresh(self) -> None:
        self.refresh_count += 1


class WinRegBackend:
    """Real HKCU WinINET proxy values (Windows only)."""

    def __init__(self):
        if sys.platform != "win32":
            raise ProxyError("Windows system proxy requires Windows")
        import winreg
        self._winreg = winreg

    def read_entry(self, name: str) -> dict:
        winreg = self._winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER,
                            INTERNET_SETTINGS) as key:
            try:
                value, value_type = winreg.QueryValueEx(key, name)
            except FileNotFoundError:
                return {"exists": False}
        return {"exists": True, "value": value, "type": int(value_type)}

    def write_entry(self, name: str, value, value_type: int) -> None:
        winreg = self._winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, INTERNET_SETTINGS, 0,
                            winreg.KEY_SET_VALUE) as key:
            winreg.SetValueEx(key, name, 0, int(value_type), value)

    def delete_entry(self, name: str) -> None:
        winreg = self._winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, INTERNET_SETTINGS, 0,
                            winreg.KEY_SET_VALUE) as key:
            try:
                winreg.DeleteValue(key, name)
            except FileNotFoundError:
                pass

    def refresh(self) -> None:
        import ctypes
        try:
            wininet = ctypes.windll.Wininet
            # INTERNET_OPTION_SETTINGS_CHANGED / INTERNET_OPTION_REFRESH
            wininet.InternetSetOptionW(0, 39, 0, 0)
            wininet.InternetSetOptionW(0, 37, 0, 0)
        except Exception:
            pass


def default_backend():
    return WinRegBackend() if sys.platform == "win32" else MemoryBackend()


# ---------- value helpers ----------
def applied_values(http_port: int, socks_port: int,
                   bypass: str = DEFAULT_BYPASS, enabled: bool = True) -> dict:
    server = (f"http=127.0.0.1:{int(http_port)};"
              f"https=127.0.0.1:{int(http_port)};"
              f"socks=127.0.0.1:{int(socks_port)}")
    return {
        "ProxyEnable": {"exists": True, "value": 1 if enabled else 0,
                        "type": REG_DWORD},
        "ProxyServer": {"exists": True, "value": server, "type": REG_SZ},
        "ProxyOverride": {"exists": True, "value": bypass, "type": REG_SZ},
    }


def snapshot_values(backend) -> dict:
    return {name: backend.read_entry(name) for name in NAMES}


def entries_equal(a: dict, b: dict) -> bool:
    for name in NAMES:
        ea, eb = a.get(name) or {"exists": False}, b.get(name) or {"exists": False}
        if bool(ea.get("exists")) != bool(eb.get("exists")):
            return False
        if ea.get("exists") and ea.get("value") != eb.get("value"):
            return False
    return True


def write_values(backend, values: dict) -> None:
    """Write a full value set; ProxyEnable goes last (never point an
    enabled proxy at a half-written server string)."""
    backend.write_entry("ProxyEnable", 0, REG_DWORD)
    for name in ("ProxyServer", "ProxyOverride"):
        entry = values.get(name) or {"exists": False}
        if entry.get("exists"):
            backend.write_entry(name, entry.get("value"),
                                int(entry.get("type", REG_SZ)))
        else:
            backend.delete_entry(name)
    entry = values.get("ProxyEnable") or {"exists": False}
    if entry.get("exists"):
        backend.write_entry("ProxyEnable", entry.get("value"),
                            int(entry.get("type", REG_DWORD)))
    else:
        backend.delete_entry("ProxyEnable")
    backend.refresh()


def restore_from_record(record: dict, backend,
                        log: Callable[[str], None] | None = None) -> str:
    """Restore the snapshot in an owner record if it is still ours to undo.

    Returns "restored", "already-restored", "conflict-left" (the user or
    another program changed the proxy after us — left untouched) or
    "none" (record carries no proxy section).
    """
    log = log or (lambda _msg: None)
    section = record.get("proxy") if isinstance(record, dict) else None
    if not isinstance(section, dict) or not section.get("snapshot"):
        return "none"
    snapshot = section["snapshot"]
    applied = section.get("applied") or {}
    current = snapshot_values(backend)
    if entries_equal(current, snapshot):
        return "already-restored"
    if applied and not entries_equal(current, applied):
        log("system proxy changed after TipFree applied it; "
            "leaving the newer setting untouched")
        return "conflict-left"
    write_values(backend, snapshot)
    log("Windows system proxy restored to previous values")
    return "restored"


# ---------- the transactional proxy owner ----------
class WindowsProxy:
    def __init__(self, backend=None, owner_store: OwnerStore | None = None,
                 log: Callable[[str], None] | None = None):
        self.backend = backend if backend is not None else default_backend()
        self.store = owner_store or OwnerStore()
        self.log = log or (lambda _msg: None)
        self._token: str | None = None

    @property
    def token(self) -> str | None:
        return self._token

    @property
    def active(self) -> bool:
        record = self.store.read_or_none()
        return bool(record and self._token
                    and record.get("token") == self._token
                    and record.get("proxy"))

    def enable(self, http_port: int, socks_port: int,
               bypass: str = DEFAULT_BYPASS, mode: str = "proxy") -> str:
        """Snapshot -> owner record -> apply -> verify. Returns the token."""
        return self._apply(http_port, socks_port, bypass, mode, True)

    def suspend_for_tun(self, http_port: int, socks_port: int,
                        bypass: str = DEFAULT_BYPASS) -> str:
        """TUN mode: snapshot the user's proxy and disable WinINET proxy
        so TUN is the single output; restore brings the snapshot back."""
        return self._apply(http_port, socks_port, bypass, "tun", False)

    def _apply(self, http_port: int, socks_port: int, bypass: str,
               mode: str, enabled: bool) -> str:
        existing = self.store.read_or_none()
        if existing is not None:
            if identity_alive(existing.get("pid"),
                              existing.get("create_time")):
                if existing.get("pid") != _own_pid():
                    raise ProxyOwnedError(
                        "system proxy is owned by a running TipFree instance")
                record = existing  # same process: reuse our record/token
            else:
                # Stale record from a crashed instance: undo it first so
                # the snapshot we take is the user's real previous state.
                result = restore_from_record(existing, self.backend, self.log)
                self.log(f"recovered stale proxy before enable: {result}")
                self.store.clear(existing.get("token"))
                record = new_record(mode)
        else:
            record = new_record(mode)
        snapshot = snapshot_values(self.backend)
        applied = applied_values(http_port, socks_port, bypass, enabled)
        record["mode"] = mode
        record["proxy"] = {
            "snapshot": snapshot,
            "applied": applied,
            "http_port": int(http_port),
            "socks_port": int(socks_port),
        }
        # Owner record first: a crash after this line is recoverable.
        self.store.write(record)
        self._token = record["token"]
        try:
            write_values(self.backend, applied)
            if not entries_equal(snapshot_values(self.backend), applied):
                raise ProxyError("Windows did not apply the proxy values")
        except BaseException:
            try:
                write_values(self.backend, snapshot)
            except Exception as rollback_exc:  # keep record for recovery
                self.log(f"proxy rollback pending: {rollback_exc}")
                raise
            record["proxy"] = None
            if not record.get("helpers") and not record.get("tun") \
                    and not record.get("gateway") \
                    and not record.get("kill_switch"):
                self.store.clear(record["token"])
                self._token = None
            else:
                self.store.write(record)
            raise
        self.log(f"Windows system proxy {'enabled' if enabled else 'suspended for TUN'} "
                 f"http={http_port} socks={socks_port}")
        return record["token"]

    def disable(self) -> str:
        """Restore our snapshot (see restore_from_record outcomes)."""
        record = self.store.read_or_none()
        if record is None or not record.get("proxy"):
            return "none"
        if self._token and record.get("token") != self._token:
            self.log("proxy restore skipped: owner record changed hands")
            return "conflict-left"
        result = restore_from_record(record, self.backend, self.log)
        record["proxy"] = None
        if not record.get("helpers") and not record.get("tun") \
                and not record.get("gateway") \
                and not record.get("kill_switch"):
            self.store.clear(record["token"])
        else:
            self.store.write(record)
        if result in ("restored", "already-restored"):
            self._token = None
        return result


def _own_pid() -> int:
    import os
    return os.getpid()
