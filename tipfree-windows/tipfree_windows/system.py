"""Windows system integration + diagnostics (real, local checks).

Start-with-Windows writes the per-user Run key on Windows and reports
honestly elsewhere. Diagnostics checks the data folder, settings file,
helper presence and stale output-owner markers; it never includes
tokens, configs or personal paths beyond the app data folder name.
Pre-UI recovery (branch 3) runs at startup; diagnostics only reports.
"""

from __future__ import annotations

import json
import os
import re
import platform
import sys
import time
from pathlib import Path

from . import paths
from .version import VERSION, VERSION_CODE

RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
RUN_VALUE = "TipFree"


def set_start_with_windows(enabled: bool) -> tuple[bool, str]:
    if sys.platform != "win32":
        return False, "not-windows"
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY, 0,
                            winreg.KEY_SET_VALUE) as key:
            if enabled:
                exe = sys.executable if getattr(sys, "frozen", False) else \
                    f'"{sys.executable}" "{Path(sys.argv[0]).resolve()}"'
                winreg.SetValueEx(key, RUN_VALUE, 0, winreg.REG_SZ,
                                  f'"{exe}"' if getattr(sys, "frozen", False) else exe)
            else:
                try:
                    winreg.DeleteValue(key, RUN_VALUE)
                except FileNotFoundError:
                    pass
        return True, "ok"
    except OSError as exc:
        return False, str(exc)


# Helper binaries branch 6 ships in bin/ beside the exe (bundle:
# _internal/bin). Presence is reported, never faked: a missing helper
# is a diagnostic line and that engine fails honestly.
EXPECTED_HELPERS = (
    "sing-box.exe", "tipfree-wfp-guard.exe", "uac-direct.exe",
    "uac-psiphon.exe", "server_entries.txt", "tor.exe", "lyrebird.exe",
    "geoip", "geoip6", "tor-bridges-webtunnel.txt", "geph5-client.exe",
)


def run_diagnostics() -> list[tuple[str, bool, str]]:
    rows: list[tuple[str, bool, str]] = []
    rows.append(("version", True, f"TipFree Windows {VERSION} code {VERSION_CODE}"))
    rows.append(("os", True, f"{platform.system()} {platform.release()} "
                             f"{platform.machine()}"))
    data = paths.data_dir()
    try:
        data.mkdir(parents=True, exist_ok=True)
        probe = data / ".write-probe"
        probe.write_text("ok", encoding="utf-8")
        probe.unlink()
        rows.append(("data_dir", True, f"%APPDATA%\\TipFree writable ({data.name})"))
    except OSError as exc:
        rows.append(("data_dir", False, f"data folder not writable: {exc}"))
    settings = paths.settings_file()
    if settings.exists():
        try:
            json.loads(settings.read_text(encoding="utf-8"))
            rows.append(("settings", True, "settings.json valid"))
        except (OSError, ValueError) as exc:
            rows.append(("settings", False, f"settings.json invalid: {exc}"))
    else:
        rows.append(("settings", True, "settings.json not created yet (defaults)"))
    from .owner import CorruptOwnerRecord, OwnerStore, identity_alive
    try:
        record = OwnerStore().read()
    except CorruptOwnerRecord:
        record = "corrupt"  # type: ignore[assignment]
    if record == "corrupt":
        rows.append(("stale_output", False,
                     "owner record corrupt; quarantined at startup, "
                     "system state left untouched"))
    elif record:
        alive = identity_alive(record.get("pid"), record.get("create_time"))
        parts = [name for name in ("proxy", "tun", "gateway",
                                   "kill_switch")
                 if record.get(name)]
        if record.get("helpers"):
            parts.append(f"{len(record['helpers'])} helper(s)")
        rows.append(("stale_output", alive,
                     f"owner record mode={record.get('mode') or '-'} "
                     f"state={'+'.join(parts) or 'none'} "
                     f"owner={'alive' if alive else 'dead; recovery pending'}"))
    else:
        rows.append(("stale_output", True, "no stale TUN/proxy owner marker"))
    try:
        from . import output as output_mod
        from .settings import SettingsStore
        settings = SettingsStore().settings
        req = output_mod.OutputRequest.from_settings(
            settings, upstream_socks_port=19090)
        summary = output_mod.config_summary(req)
        rows.append(("output_config", True,
                     f"{summary['mode']}/{summary['routing_mode']} "
                     f"final={summary['final']} rules={summary['rules']} "
                     f"inbounds={','.join(summary['inbounds'])}"))
        binary = output_mod.find_singbox()
        rows.append(("singbox", binary is not None,
                     f"sing-box {output_mod.SING_BOX_VERSION} present"
                     if binary else
                     "sing-box helper missing from bin/; "
                     "output start fails honestly"))
    except Exception as exc:
        rows.append(("output_config", False, f"config build failed: {exc}"))
    from .helpers import find_helper
    for helper in EXPECTED_HELPERS:
        present = find_helper(helper) is not None
        rows.append((f"helper:{helper}", present,
                     "present in bin/" if present
                     else "missing from bin/ (that engine fails honestly)"))
    try:
        from . import install as install_mod
        rows.append(("install_type", True,
                     install_mod.detect_install_type()))
    except Exception as exc:
        rows.append(("install_type", False, f"detection failed: {exc}"))
    try:
        from . import updater
        pending = updater.load_pending()
        rows.append(("pending_update", True,
                     f"v{pending.version} code {pending.code} ready"
                     if pending else "none"))
    except Exception as exc:
        rows.append(("pending_update", False, f"check failed: {exc}"))
    log_path = paths.log_file()
    try:
        log_size = log_path.stat().st_size
    except OSError:
        log_size = 0
    rows.append(("log_file", True,
                 f"tipfree-windows.log {log_size} bytes "
                 f"(rotates at 1 MiB, one .1 kept)"))
    start_state = start_with_windows_enabled()
    rows.append(("start_with_windows", True,
                 "registry Run value present" if start_state
                 else "registry Run value absent" if start_state is False
                 else "not Windows"))
    rows.append(("appdata_env", bool(os.environ.get("APPDATA")) or sys.platform != "win32",
                 "APPDATA set" if os.environ.get("APPDATA") else "APPDATA unset (dev)"))
    return rows


def diagnostics_report() -> str:
    lines = [f"TipFree Windows {VERSION} (code {VERSION_CODE}) diagnostics"]
    for name, ok, detail in run_diagnostics():
        lines.append(f"{'OK ' if ok else '!! '} {name}: {detail}")
    return "\n".join(lines)


# ---------- safe (copyable) report ----------
_SECRET_PATTERNS = (
    (re.compile(r"(?i)\b(token|password|passwd|secret|credential|"
                r"api[_-]?key|authorization|cookie)\b\s*[:=]\s*\S+"),
     r"\1=<redacted>"),
    (re.compile(r"(?i)\bbearer\s+[A-Za-z0-9._~+/=-]+"),
     "Bearer <redacted>"),
    (re.compile(r"\bghp_[A-Za-z0-9]{20,}\b"), "<redacted>"),
    (re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}\b"), "<redacted>"),
    (re.compile(r"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-"
                r"[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b"), "<uuid>"),
    (re.compile(r"(?i)([A-Za-z]:\\Users\\)[^\\\s]+"), r"\1<user>"),
    (re.compile(r"/home/[^/\s]+"), "/home/<user>"),
)


def redact(text: str) -> str:
    """Strip secret-looking values and personal paths from a report."""
    out = str(text)
    for pattern, replacement in _SECRET_PATTERNS:
        out = pattern.sub(replacement, out)
    return out


def safe_report(log_tail: str = "", session: dict | None = None) -> str:
    """Copyable diagnostics: no tokens, configs or personal paths."""
    lines = [diagnostics_report()]
    try:
        from . import install as install_mod
        info = install_mod.install_info()
        lines.append(f"install_type: {info['install_type']}")
    except Exception:
        pass
    try:
        from . import updater
        pending = updater.load_pending()
        lines.append("pending_update: " + (
            f"v{pending.version} code {pending.code}"
            if pending else "none"))
    except Exception:
        pass
    if session:
        lines.append("last_session: " + ", ".join(
            f"{k}={session.get(k)}" for k in
            ("engine", "exit_country", "exit_ip", "ping_ms",
             "download_bytes", "upload_bytes", "duration_s",
             "attempts", "last_error") if session.get(k) not in (None, "")))
    if log_tail:
        lines.append("--- log tail (redacted) ---")
        lines.append(redact(log_tail))
    return redact("\n".join(lines))


# ---------- running apps (split-tunnel picker) ----------
def running_process_names(limit: int = 400) -> list[str]:
    """Unique .exe names of running processes, sorted.

    Windows: Toolhelp snapshot via ctypes (no psutil). Elsewhere:
    /proc comm names with .exe appended for shape parity in tests.
    Helper processes are excluded by the caller/UI.
    """
    names: set[str] = set()
    if sys.platform == "win32":
        try:
            import ctypes
            from ctypes import wintypes

            class PROCESSENTRY32W(ctypes.Structure):
                _fields_ = [("dwSize", wintypes.DWORD),
                            ("cntUsage", wintypes.DWORD),
                            ("th32ProcessID", wintypes.DWORD),
                            ("th32DefaultHeapID", ctypes.POINTER(
                                ctypes.c_ulong)),
                            ("th32ModuleID", wintypes.DWORD),
                            ("cntThreads", wintypes.DWORD),
                            ("th32ParentProcessID", wintypes.DWORD),
                            ("pcPriClassBase", ctypes.c_long),
                            ("dwFlags", wintypes.DWORD),
                            ("szExeFile", wintypes.WCHAR * 260)]

            kernel32 = ctypes.windll.kernel32
            snapshot = kernel32.CreateToolhelp32Snapshot(0x2, 0)
            if snapshot == -1:
                return []
            try:
                entry = PROCESSENTRY32W()
                entry.dwSize = ctypes.sizeof(entry)
                ok = kernel32.Process32FirstW(snapshot,
                                              ctypes.byref(entry))
                while ok:
                    if entry.szExeFile:
                        names.add(entry.szExeFile)
                    ok = kernel32.Process32NextW(snapshot,
                                                 ctypes.byref(entry))
            finally:
                kernel32.CloseHandle(snapshot)
        except Exception:
            return []
    else:
        try:
            for proc in Path("/proc").iterdir():
                if not proc.name.isdigit():
                    continue
                try:
                    comm = (proc / "comm").read_text(
                        encoding="utf-8").strip()
                except OSError:
                    continue
                if comm:
                    names.add(comm if comm.lower().endswith(".exe")
                              else comm + ".exe")
        except OSError:
            return []
    return sorted(names, key=str.lower)[:limit]


def start_with_windows_enabled() -> bool | None:
    """Registry truth for the Run value; None when not Windows."""
    if sys.platform != "win32":
        return None
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as key:
            value, _ = winreg.QueryValueEx(key, RUN_VALUE)
            return bool(value)
    except OSError:
        return False
