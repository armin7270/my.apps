"""Settings persistence for the extra engines.

Kept in its own JSON file next to the main settings (``extra-engines.json``
in the app data dir) so the built-in Storage migrations never see it.
"""
from __future__ import annotations

import json
import threading
from pathlib import Path

from ..paths import DATA_DIR

STORE_FILE = DATA_DIR / "extra-engines.json"

_DEFAULTS: dict = {
    "tor": {"bridges": "", "use_builtin_bridges": True},
    "wireguard": {"tunnels": [], "selected": ""},
    "geph": {"secret": "", "country": ""},
    "foxy": {"refresh_token": "", "access_token": "", "country": ""},
}


class ExtraStore:
    def __init__(self, path: Path = STORE_FILE) -> None:
        self._path = path
        self._lock = threading.Lock()
        self.data: dict = json.loads(json.dumps(_DEFAULTS))
        try:
            raw = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                for key, value in raw.items():
                    if key in self.data and isinstance(value, dict):
                        self.data[key].update(value)
                    else:
                        self.data[key] = value
        except (OSError, ValueError):
            pass

    def section(self, engine: str) -> dict:
        return self.data.setdefault(engine, {})

    def save(self) -> None:
        with self._lock:
            try:
                self._path.parent.mkdir(parents=True, exist_ok=True)
                tmp = self._path.with_suffix(".tmp")
                tmp.write_text(json.dumps(self.data, ensure_ascii=False, indent=1), encoding="utf-8")
                tmp.replace(self._path)
            except OSError:
                pass


STORE = ExtraStore()
