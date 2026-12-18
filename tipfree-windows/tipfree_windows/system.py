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
    rows.append(("appdata_env", bool(os.environ.get("APPDATA")) or sys.platform != "win32",
                 "APPDATA set" if os.environ.get("APPDATA") else "APPDATA unset (dev)"))
    return rows


def diagnostics_report() -> str:
    lines = [f"TipFree Windows {VERSION} (code {VERSION_CODE}) diagnostics"]
    for name, ok, detail in run_diagnostics():
        lines.append(f"{'OK ' if ok else '!! '} {name}: {detail}")
    return "\n".join(lines)
