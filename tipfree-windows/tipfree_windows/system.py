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
    """Strip secret-looking values and personal paths from a report.

    Delegates to the problem-report masker (idea 1) so every copyable
    surface shares the same mandatory masking.
    """
    from .report import mask_secrets
    out = mask_secrets(text)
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


# ---------- diagnostic report for Ana (3.2.8) ----------
# One-tap report Armin can paste/send to Ana: app+core versions,
# device/OS, last actions and where it got stuck, error code/text,
# network/exit/ping, settings with every secret masked, self-test
# result, config count+protocol only (never a link/key), and exact
# event timestamps. Copy + save happen in the UI; this builds text.

_CONFIG_URI = re.compile(
    r"(?i)\b(?:vless|vmess|trojan|ss|ssr|hysteria2?|tuic|wireguard|"
    r"wg|anytls|shadowtls)://\S+")
_URL_CREDENTIAL = re.compile(r"(?i)\bhttps?://[^\s/@]+(?::[^\s/@]*)?@\S*")
_LONG_TOKEN = re.compile(r"\b[A-Za-z0-9_\-]{40,}\b")
_ERROR_CODE = re.compile(
    r"(?i)\b(?:winerror|errno|error code|code|http|status)\s*[:=#]?\s*"
    r"(\d{2,6})\b|\[(\d{2,6})\]")


def _mask_value(key: str, value):
    """Settings value safe for the report: secrets/links never pass."""
    name = str(key).lower()
    secret_hints = ("token", "password", "passwd", "secret", "credential",
                    "api_key", "apikey", "private", "cookie", "uuid",
                    "config_link", "subscription", "link", "uri", "url",
                    "public_key", "private_key", "short_id", "spider",
                    "auth", "bridge", "resolver")
    if any(hint in name for hint in secret_hints):
        if isinstance(value, (list, tuple)):
            return f"<{len(value)} item(s), masked>"
        return "<set, masked>" if value not in (None, "", False) \
            else "<empty>"
    if isinstance(value, dict):
        return {k: _mask_value(k, v) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        if name in ("profiles", "verified_configs", "bookmarks",
                    "candidates", "custom_resolvers", "bridges"):
            return f"<{len(value)} item(s), masked>"
        return [_mask_value(key, v) for v in value]
    if isinstance(value, str) and (_CONFIG_URI.search(value)
                                   or "://" in value):
        return "<masked>"
    return value


def _protocol_of(item) -> str:
    if isinstance(item, dict):
        for field in ("protocol", "type", "scheme", "transport"):
            val = item.get(field)
            if isinstance(val, str) and val:
                return val.lower()
        for field in ("uri", "link", "config_link", "url"):
            val = item.get(field)
            if isinstance(val, str) and "://" in val:
                return val.split("://", 1)[0].lower()
    if isinstance(item, str) and "://" in item:
        return item.split("://", 1)[0].lower()
    return "unknown"


def _config_summary(engine_settings: dict) -> list[str]:
    lines = []
    total = 0
    for engine, data in sorted((engine_settings or {}).items()):
        if not isinstance(data, dict):
            continue
        counts: dict[str, int] = {}
        n = 0
        for field in ("profiles", "verified_configs", "bookmarks"):
            items = data.get(field)
            if isinstance(items, list):
                for item in items:
                    counts[_protocol_of(item)] = \
                        counts.get(_protocol_of(item), 0) + 1
                    n += 1
        link = data.get("config_link")
        if isinstance(link, str) and link:
            counts[_protocol_of(link)] = counts.get(_protocol_of(link), 0) + 1
            n += 1
        sub = data.get("subscription_url")
        if n or sub:
            proto = ", ".join(f"{k}×{v}" for k, v in sorted(counts.items()))
            lines.append(f"  {engine}: {n} config(s)"
                         + (f" [{proto}]" if proto else "")
                         + f"; subscription={'set (masked)' if sub else 'none'}")
            total += n
    lines.append(f"  total: {total} config(s) (links/keys never included)")
    return lines


def _iso(ts) -> str:
    try:
        ts = float(ts)
    except (TypeError, ValueError):
        return "-"
    if not ts:
        return "-"
    return time.strftime("%Y-%m-%d %H:%M:%S %z", time.localtime(ts))


def ana_report(*, settings: dict | None = None,
               engine_settings: dict | None = None,
               state: dict | None = None,
               session: dict | None = None,
               log_lines: list | None = None,
               now: float | None = None) -> str:
    """Full diagnostic report for Ana; secrets are masked throughout."""
    now = now or time.time()
    state = state or {}
    session = session or {}
    log_lines = [str(x) for x in (log_lines or [])]
    out: list[str] = []
    out.append("=== TipFree diagnostic report for Ana ===")
    out.append(f"generated_at: {_iso(now)}")
    out.append("")
    out.append("[app]")
    out.append(f"app: TipFree Windows {VERSION} code {VERSION_CODE}")
    try:
        from . import output as output_mod
        out.append(f"core: sing-box {output_mod.SING_BOX_VERSION}")
    except Exception:
        out.append("core: sing-box (version unknown)")
    try:
        from . import install as install_mod
        out.append(f"install_type: {install_mod.detect_install_type()}")
    except Exception:
        pass
    out.append(f"python: {platform.python_version()} "
               f"frozen={bool(getattr(sys, 'frozen', False))}")
    out.append("")
    out.append("[device]")
    out.append(f"os: {platform.system()} {platform.release()} "
               f"build={platform.version()}")
    out.append(f"machine: {platform.machine()} "
               f"processor={platform.processor() or '-'}")
    try:
        import ctypes
        admin = bool(ctypes.windll.shell32.IsUserAnAdmin()) \
            if sys.platform == "win32" else None
    except Exception:
        admin = None
    out.append(f"running_as_admin: {admin}")
    out.append("")
    out.append("[state / where it got stuck]")
    for key in ("phase", "engine", "step", "done_steps"):
        if state.get(key) not in (None, "", []):
            out.append(f"{key}: {state[key]}")
    summary = state.get("summary") if isinstance(state.get("summary"),
                                                 dict) else {}
    merged = {**session, **{k: v for k, v in summary.items()
                             if v not in (None, "")}}
    out.append("")
    out.append("[network]")
    out.append(f"exit_country: {merged.get('exit_country') or '-'}")
    out.append(f"exit_ip: {merged.get('exit_ip') or '-'}")
    out.append(f"ping_ms: {merged.get('ping_ms')}")
    out.append(f"traffic_down_bytes: {merged.get('download_bytes', 0)}")
    out.append(f"traffic_up_bytes: {merged.get('upload_bytes', 0)}")
    out.append(f"session_started_at: {_iso(merged.get('started_at'))}")
    out.append(f"session_ended_at: {_iso(merged.get('ended_at'))}")
    out.append(f"connect_seconds: {merged.get('connect_seconds')}")
    out.append(f"attempts: {merged.get('attempts', 0)}")
    out.append("")
    out.append("[error]")
    last_error = str(merged.get("last_error") or "")
    # Only errors from the CURRENT attempt count: an old log error
    # from a previous connect must not resurrect as "last error"
    # after a later clean connect (Android 3.0.38/39).
    attempt_start = 0
    for i, ln in enumerate(log_lines):
        if "connect attempt" in ln or "connected via" in ln:
            attempt_start = i
    error_lines = [ln for ln in log_lines[attempt_start:]
                   if "[ERROR]" in ln or "error" in ln.lower()][-5:]
    if not last_error and error_lines:
        last_error = error_lines[-1]
    code_match = _ERROR_CODE.search(last_error or "")
    code = ""
    if code_match:
        code = code_match.group(1) or code_match.group(2) or ""
    out.append(f"error_code: {code or '-'}")
    out.append(f"error_text: {last_error or '-'}")
    for ln in error_lines:
        out.append(f"  {ln}")
    out.append("")
    out.append("[configs: count + protocol only]")
    out.extend(_config_summary(engine_settings or {}))
    out.append("")
    out.append("[settings: secrets masked]")
    safe_settings = {}
    for k, v in sorted((settings or {}).items()):
        if k in ("bypass_apps", "direct_domains", "direct_ips",
                 "coach_seen"):
            safe_settings[k] = f"<{len(v) if isinstance(v, list) else 0} item(s)>"
        else:
            safe_settings[k] = _mask_value(k, v)
    out.append(json.dumps(safe_settings, ensure_ascii=False,
                          indent=1, sort_keys=True, default=str))
    out.append("[engine settings: secrets masked]")
    safe_engines = {k: _mask_value(k, v) for k, v in
                    sorted((engine_settings or {}).items())}
    out.append(json.dumps(safe_engines, ensure_ascii=False,
                          indent=1, sort_keys=True, default=str))
    out.append("")
    out.append("[self-test]")
    try:
        rows = run_diagnostics()
        bad = [r for r in rows if not r[1]]
        out.append(f"result: {len(rows) - len(bad)}/{len(rows)} OK")
        for name, ok, detail in rows:
            out.append(f"{'OK ' if ok else '!! '} {name}: {detail}")
    except Exception as exc:
        out.append(f"self-test failed to run: {exc}")
    out.append("")
    out.append("[last actions: exact timestamps]")
    out.extend(log_lines[-80:] if log_lines else ["(no log lines)"])
    text = "\n".join(out)
    text = _CONFIG_URI.sub("<config-link masked>", text)
    text = _URL_CREDENTIAL.sub("<url masked>", text)
    text = _LONG_TOKEN.sub("<token masked>", text)
    return redact(text)


def save_ana_report(text: str, folder: Path | None = None,
                    now: float | None = None) -> Path:
    """Save the report as a .txt the user can send; returns the path."""
    stamp = time.strftime("%Y%m%d-%H%M%S", time.localtime(now or time.time()))
    candidates = []
    if folder is not None:
        candidates.append(Path(folder))
    candidates.append(Path.home() / "Documents")
    candidates.append(paths.data_dir())
    last_exc: Exception | None = None
    for dest_dir in candidates:
        try:
            dest_dir.mkdir(parents=True, exist_ok=True)
            dest = dest_dir / f"TipFree-diagnostic-{stamp}.txt"
            dest.write_text(text, encoding="utf-8")
            return dest
        except OSError as exc:
            last_exc = exc
    raise OSError(f"could not save diagnostic report: {last_exc}")
