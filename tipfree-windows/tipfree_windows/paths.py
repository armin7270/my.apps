"""Windows data paths — separate from Android and from winfork.

Data lives in ``%APPDATA%\\TipFree`` (roaming), never beside the exe and
never in the old ``%APPDATA%\\TipsTopNetwork`` folder of the winfork app.
``TIPFREE_DATA_DIR`` overrides the location for tests and portable runs.
"""

from __future__ import annotations

import os
import sys
from pathlib import Path

from .version import APP_NAME


def bundle_root() -> Path:
    if getattr(sys, "frozen", False):
        return Path(getattr(sys, "_MEIPASS", Path(sys.executable).parent))
    return Path(__file__).resolve().parent.parent


def app_dir() -> Path:
    """Folder holding TipFree.exe (helpers live beside it when wired)."""
    if getattr(sys, "frozen", False):
        return Path(sys.executable).resolve().parent
    return bundle_root()


def data_dir() -> Path:
    override = os.environ.get("TIPFREE_DATA_DIR", "").strip()
    if override:
        return Path(override)
    appdata = os.environ.get("APPDATA", "").strip()
    if appdata:
        return Path(appdata) / APP_NAME
    return Path.home() / ".tipfree"


def settings_file() -> Path:
    return data_dir() / "settings.json"


def log_file() -> Path:
    return data_dir() / "tipfree-windows.log"


def owner_file() -> Path:
    """Ownership marker for TUN/proxy state (branch 3/4 deepen this)."""
    return data_dir() / "output-owner.json"


def ensure_data_dir() -> Path:
    d = data_dir()
    d.mkdir(parents=True, exist_ok=True)
    return d
