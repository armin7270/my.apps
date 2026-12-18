"""Unified output-owner record (branch 3 lifecycle, branch 4 output).

One JSON file in the data folder proves which system state belongs to
TipFree: the WinINET proxy snapshot + the values we applied, helper
processes (sing-box TUN / engine helpers), the TUN interface and the LAN
gateway state. The record is written *before* the first system mutation
and cleared only after everything it describes has been restored, so a
crash at any point leaves enough proof for the next start (or the proxy
watchdog) to restore exactly our state — and nothing of the user's or
another program's. Ownership is pid + process create-time + a random
token, so a reused pid can never impersonate a dead TipFree instance.
"""

from __future__ import annotations

import json
import os
import sys
import time
import uuid
from pathlib import Path

from . import paths
from .version import VERSION, VERSION_CODE

RECORD_VERSION = 1
APP_TAG = "TipFree"


class CorruptOwnerRecord(RuntimeError):
    pass


# ---------- process identity (no psutil dependency) ----------
def process_create_time(pid: int) -> float | None:
    """Unix time the process started, or None if it cannot be proven."""
    pid = int(pid)
    if pid <= 0:
        return None
    if sys.platform == "win32":
        return _win_create_time(pid)
    try:
        stat = Path(f"/proc/{pid}/stat").read_text(encoding="utf-8")
        # comm may contain spaces/parens; fields after the last ')'
        fields = stat.rsplit(")", 1)[1].split()
        start_ticks = int(fields[19])  # field 22 overall
        btime = 0
        for line in Path("/proc/stat").read_text(encoding="utf-8").splitlines():
            if line.startswith("btime "):
                btime = int(line.split()[1])
                break
        hz = os.sysconf("SC_CLK_TCK") if hasattr(os, "sysconf") else 100
        if btime and hz:
            return btime + start_ticks / hz
    except (OSError, ValueError, IndexError):
        return None
    return None


def _win_create_time(pid: int) -> float | None:
    import ctypes
    from ctypes import wintypes

    kernel32 = ctypes.windll.kernel32
    kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel32.OpenProcess.restype = wintypes.HANDLE
    handle = kernel32.OpenProcess(0x1000, False, pid)  # QUERY_LIMITED_INFORMATION
    if not handle:
        return None
    try:
        creation = wintypes.FILETIME()
        exit_t = wintypes.FILETIME()
        kernel_t = wintypes.FILETIME()
        user_t = wintypes.FILETIME()
        ok = kernel32.GetProcessTimes(
            handle, ctypes.byref(creation), ctypes.byref(exit_t),
            ctypes.byref(kernel_t), ctypes.byref(user_t))
        if not ok:
            return None
        ticks = (creation.dwHighDateTime << 32) | creation.dwLowDateTime
        # FILETIME epoch 1601 -> Unix epoch, 100ns units
        return ticks / 10_000_000 - 11644473600
    finally:
        kernel32.CloseHandle(handle)


def process_exe_name(pid: int) -> str:
    """Basename of the process image, '' when it cannot be proven."""
    pid = int(pid)
    if sys.platform == "win32":
        import ctypes
        from ctypes import wintypes

        kernel32 = ctypes.windll.kernel32
        kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL,
                                         wintypes.DWORD]
        kernel32.OpenProcess.restype = wintypes.HANDLE
        handle = kernel32.OpenProcess(0x1000, False, pid)
        if not handle:
            return ""
        try:
            buf = ctypes.create_unicode_buffer(32768)
            size = wintypes.DWORD(len(buf))
            if kernel32.QueryFullProcessImageNameW(handle, 0, buf,
                                                   ctypes.byref(size)):
                return Path(buf.value).name
            return ""
        finally:
            kernel32.CloseHandle(handle)
    try:
        return Path(os.readlink(f"/proc/{pid}/exe")).name
    except OSError:
        try:
            return Path(f"/proc/{pid}/comm").read_text(
                encoding="utf-8").strip()
        except OSError:
            return ""


def current_identity() -> dict:
    pid = os.getpid()
    return {"pid": pid, "create_time": process_create_time(pid) or time.time()}


def identity_alive(pid: object, create_time: object,
                   tolerance: float = 1.0) -> bool:
    """True only if that exact process instance is still running."""
    try:
        pid_i = int(pid)  # type: ignore[arg-type]
        created = float(create_time)  # type: ignore[arg-type]
    except (TypeError, ValueError):
        return False
    actual = process_create_time(pid_i)
    if actual is None:
        return False
    return abs(actual - created) <= tolerance


def helper_identity(pid: int, exe_path: str = "") -> dict:
    return {
        "pid": int(pid),
        "create_time": process_create_time(pid) or time.time(),
        "exe": Path(exe_path).name if exe_path else process_exe_name(pid),
    }


# ---------- the record ----------
def new_record(mode: str = "") -> dict:
    identity = current_identity()
    return {
        "version": RECORD_VERSION,
        "app": APP_TAG,
        "platform": "windows",
        "app_version": VERSION,
        "version_code": VERSION_CODE,
        "token": uuid.uuid4().hex,
        "pid": identity["pid"],
        "create_time": identity["create_time"],
        "started_at": int(time.time()),
        "mode": mode,               # tun | proxy | local | gateway combos
        "proxy": None,              # {snapshot, applied, http_port, socks_port}
        "helpers": [],              # [{pid, create_time, exe}]
        "tun": None,                # {interface, address, stack, mtu}
        "gateway": None,            # LAN gateway restore state (branch 4)
        "kill_switch": None,        # WFP guard state (branch 5)
    }


def is_our_record(record: object) -> bool:
    return (isinstance(record, dict)
            and record.get("app") == APP_TAG
            and record.get("platform") == "windows"
            and bool(record.get("token")))


class OwnerStore:
    """Atomic read/write/clear of output-owner.json."""

    def __init__(self, file: Path | None = None):
        self.file = file or paths.owner_file()

    def read(self) -> dict | None:
        """Record dict, None when absent; raises CorruptOwnerRecord."""
        try:
            raw = self.file.read_text(encoding="utf-8")
        except FileNotFoundError:
            return None
        except OSError as exc:
            raise CorruptOwnerRecord(str(exc)) from exc
        try:
            data = json.loads(raw)
        except ValueError as exc:
            raise CorruptOwnerRecord(str(exc)) from exc
        if not is_our_record(data):
            raise CorruptOwnerRecord("owner record is not a TipFree record")
        return data

    def read_or_none(self) -> dict | None:
        try:
            return self.read()
        except CorruptOwnerRecord:
            return None

    def write(self, record: dict) -> Path:
        if not is_our_record(record):
            raise ValueError("refusing to write a non-TipFree owner record")
        self.file.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.file.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(record, ensure_ascii=False, indent=2),
                       encoding="utf-8")
        tmp.replace(self.file)
        return self.file

    def update(self, mutator) -> dict | None:
        record = self.read_or_none()
        if record is None:
            return None
        mutator(record)
        self.write(record)
        return record

    def clear(self, token: str | None = None) -> bool:
        """Remove the record; with a token, only if it is still ours."""
        if token is not None:
            record = self.read_or_none()
            if record is None:
                return True
            if record.get("token") != token:
                return False
        try:
            self.file.unlink()
            return True
        except FileNotFoundError:
            return True
        except OSError:
            return False

    def quarantine_corrupt(self) -> Path | None:
        """Move an unreadable record aside; never touch system state."""
        if not self.file.exists():
            return None
        dest = self.file.with_name(
            f"output-owner.corrupt-{int(time.time())}.json")
        try:
            self.file.replace(dest)
            return dest
        except OSError:
            return None
