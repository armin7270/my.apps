"""Install-type detection (branch 7): Setup / Portable / Dev.

The updater must know how TipFree got onto the machine before it
decides what an update means:

- ``setup``    — installed by the Inno Setup package (same AppId as
  the previous Windows app). Updates run the new Setup silently
  in place through the separate update worker, then relaunch.
- ``portable`` — a frozen bundle that was unzipped/copied, or one
  carrying the portable marker. Updates are downloaded + verified
  and handed to the user; a Setup is never run over a portable
  folder behind their back (that would silently convert it).
- ``dev``      — running from source. Updates are reported only.

Detection is evidence-based and injectable for tests: frozen flag,
portable marker file, the Inno uninstaller beside the exe, and the
Inno uninstall registry entry whose InstallLocation matches the app
folder. Nothing is guessed from the folder name alone.
"""

from __future__ import annotations

import os
import sys
from pathlib import Path

from . import paths
from .version import APP_ID, VERSION, VERSION_CODE

PORTABLE_MARKER = "tipfree-portable.json"
INSTALL_TYPES = ("setup", "portable", "dev")


def _registry_install_location() -> str:
    """Inno uninstall InstallLocation for our AppId, '' when absent."""
    if sys.platform != "win32":
        return ""
    try:
        import winreg
    except ImportError:
        return ""
    subkey = (r"Software\Microsoft\Windows\CurrentVersion\Uninstall"
              f"\\{APP_ID}_is1")
    for hive in (winreg.HKEY_CURRENT_USER, winreg.HKEY_LOCAL_MACHINE):
        try:
            with winreg.OpenKey(hive, subkey) as key:
                value, _ = winreg.QueryValueEx(key, "InstallLocation")
                if value:
                    return str(value)
        except OSError:
            continue
    return ""


def detect_install_type(app_dir: Path | None = None,
                        frozen: bool | None = None,
                        registry_location: str | None = None,
                        environ: dict | None = None) -> str:
    """Return 'setup' | 'portable' | 'dev' from on-disk evidence."""
    env = os.environ if environ is None else environ
    is_frozen = bool(getattr(sys, "frozen", False)) if frozen is None \
        else bool(frozen)
    if not is_frozen:
        return "dev"
    folder = Path(app_dir) if app_dir is not None else paths.app_dir()
    if env.get("TIPFREE_PORTABLE", "").strip() in ("1", "true", "yes"):
        return "portable"
    if (folder / PORTABLE_MARKER).exists():
        return "portable"
    # Inno Setup leaves unins000.exe (+ .dat) beside the app exe.
    try:
        uninstallers = list(folder.glob("unins*.exe"))
    except OSError:
        uninstallers = []
    if uninstallers:
        return "setup"
    location = _registry_install_location() if registry_location is None \
        else registry_location
    if location:
        try:
            if Path(location).resolve() == folder.resolve():
                return "setup"
        except OSError:
            if location.rstrip("\\/").lower() == \
                    str(folder).rstrip("\\/").lower():
                return "setup"
    # Frozen bundle with no installer evidence: unzipped portable.
    return "portable"


def install_info(app_dir: Path | None = None) -> dict:
    """Safe install summary for diagnostics / support page / CLI."""
    folder = Path(app_dir) if app_dir is not None else paths.app_dir()
    return {
        "app": "TipFree",
        "platform": "windows",
        "version": VERSION,
        "version_code": VERSION_CODE,
        "install_type": detect_install_type(folder),
        "app_dir_name": folder.name,
        "data_dir_name": paths.data_dir().name,
        "frozen": bool(getattr(sys, "frozen", False)),
    }
