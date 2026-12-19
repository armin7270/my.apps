"""Per-engine store + status + settings (branch 6).

Shared connection settings (mode, routing, kill switch, country) stay
in the branch-1 ``settings.json``. Everything engine-specific lives in
its own file under ``%APPDATA%\\TipFree\\engines\\<key>.json``: the
engine's settings, its last status and its healthy-route memory
(selected peer/bridge/exit/resolver, proven exit, ping). One engine's
corrupt or hand-edited file can never break another engine, and no
secret is ever stored here (the Geph account stays DPAPI-encrypted in
its own file, handled by the Geph coordinator).
"""

from __future__ import annotations

import hashlib
import itertools
import json
import os
import socket
import threading
import time
from dataclasses import asdict, dataclass, field
from pathlib import Path

from . import paths
from .engines import ENGINE_KEYS

DEFAULT_SETTINGS: dict[str, dict] = {
    "auto": {"fast_ping_ms": 1800, "race_window_s": 25,
             "race_window_mid_s": 10},
    "direct": {"scan_mode": "balanced", "sni_priority":
               ["chatgpt.com", "chess.com"]},
    "pow": {"countries": ["US", "DE", "NL", "GB", "FR", "CA", "JP", "SG"],
            "strategies": ["direct", "fronted"]},
    "tor": {"batch_size": 8, "max_batches": 3, "fragment_first": True},
    "geph": {"exit": ""},          # "" = lightest allowed / lock country
    "clean_ip": {"candidates": []},  # [] = default clean ranges
    "gamedns": {"servers": [], "domains": [], "disabled_defaults": []},
}


@dataclass
class EngineStatus:
    phase: str = "off"        # off|scan|start|traffic|exit|output|connected|error
    detail: str = ""
    checked: int = 0
    total: int = 0
    accepted: int = 0
    selected: str = ""
    ping_ms: float | None = None
    exit_country: str = ""
    exit_ip: str = ""
    attempts: int = 0
    last_error: str = ""
    updated_at: int = 0

    def touch(self) -> "EngineStatus":
        self.updated_at = int(time.time())
        return self


def engine_file(key: str) -> Path:
    if key not in ENGINE_KEYS:
        raise KeyError(f"unknown TipFree engine: {key!r}")
    return paths.data_dir() / "engines" / f"{key}.json"


# One writer lock per store file, shared across instances: progress
# callbacks fire from scan thread pools (GameDNS resolver race) and
# several EngineStore objects can point at the same file. Without
# this, concurrent saves shared one ``.json.tmp`` and Windows raised
# WinError 32 on the rename, killing the whole connect (3.2.0 log).
_FILE_LOCKS: dict[str, threading.Lock] = {}
_FILE_LOCKS_GUARD = threading.Lock()
_TMP_COUNTER = itertools.count()


def _file_lock(file: Path) -> threading.Lock:
    key = os.path.normcase(str(file.resolve()))
    with _FILE_LOCKS_GUARD:
        return _FILE_LOCKS.setdefault(key, threading.Lock())


class EngineStore:
    def __init__(self, key: str, file: Path | None = None):
        if key not in ENGINE_KEYS:
            raise KeyError(f"unknown TipFree engine: {key!r}")
        self.key = key
        self.file = file or engine_file(key)
        self.settings: dict = dict(DEFAULT_SETTINGS.get(key, {}))
        self.status = EngineStatus()
        self.memory: dict = {}
        self._load()

    def _load(self) -> None:
        try:
            raw = self.file.read_text(encoding="utf-8")
            data = json.loads(raw)
            if not isinstance(data, dict) or data.get("engine") != self.key:
                raise ValueError("not this engine's store")
        except FileNotFoundError:
            return
        except (OSError, ValueError, UnicodeDecodeError):
            try:
                backup = self.file.with_name(
                    f"{self.key}.corrupt-{int(time.time())}.json")
                self.file.replace(backup)
            except OSError:
                pass
            return
        settings = data.get("settings")
        if isinstance(settings, dict):
            merged = dict(DEFAULT_SETTINGS.get(self.key, {}))
            merged.update({k: v for k, v in settings.items()
                           if k in merged})
            self.settings = merged
        status = data.get("status")
        if isinstance(status, dict):
            known = {f for f in EngineStatus.__dataclass_fields__}
            self.status = EngineStatus(
                **{k: v for k, v in status.items() if k in known})
        memory = data.get("memory")
        if isinstance(memory, dict):
            self.memory = memory

    def save(self) -> Path:
        """Atomic, single-writer, best-effort persistence.

        Status/memory persistence must never kill a connect: a file
        error (WinError 32 sharing violation, antivirus holding the
        file, read-only data dir) is swallowed after bounded retries
        instead of surfacing as a raw connect error.
        """
        with _file_lock(self.file):
            payload = {"engine": self.key, "settings": self.settings,
                       "status": asdict(self.status.touch()),
                       "memory": self.memory}
            text = json.dumps(payload, ensure_ascii=False, indent=2)
            tmp = self.file.with_name(
                f".{self.file.name}.{os.getpid()}."
                f"{threading.get_ident()}.{next(_TMP_COUNTER)}.tmp")
            try:
                self.file.parent.mkdir(parents=True, exist_ok=True)
                tmp.write_text(text, encoding="utf-8")
                for attempt in range(6):
                    try:
                        tmp.replace(self.file)
                        break
                    except PermissionError:
                        # WinError 32/5: another process (antivirus,
                        # indexer, a second TipFree) holds the file.
                        if attempt == 5:
                            raise
                        time.sleep(0.05 * (attempt + 1))
            except OSError:
                pass
            finally:
                try:
                    tmp.unlink(missing_ok=True)
                except OSError:
                    pass
        return self.file

    def update_status(self, **fields) -> EngineStatus:
        for name, value in fields.items():
            if name in EngineStatus.__dataclass_fields__:
                setattr(self.status, name, value)
        self.save()
        return self.status

    def remember(self, **fields) -> None:
        self.memory.update(fields)
        self.save()


def network_fingerprint() -> str:
    """Stable per-network key for healthy-route memory (no SSID/PII).

    The local address the OS would use for internet egress, hashed.
    A different network (home/work/mobile) gets a different memory, so
    a route proven on one line is never trusted blindly on another.
    """
    local = ""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.connect(("8.8.8.8", 80))  # no packet is sent
            local = sock.getsockname()[0]
    except OSError:
        local = "offline"
    return hashlib.sha256(local.encode()).hexdigest()[:16]


class RouteMemory:
    """Auto's remembered healthy route, keyed network + country lock."""

    def __init__(self, store: EngineStore):
        self.store = store

    def _key(self, fingerprint: str, lock: str | None) -> str:
        return f"{fingerprint}|{lock or ''}"

    def lookup(self, fingerprint: str, lock: str | None) -> dict | None:
        routes = self.store.memory.get("routes")
        if isinstance(routes, dict):
            entry = routes.get(self._key(fingerprint, lock))
            if isinstance(entry, dict):
                return entry
        return None

    def store_route(self, fingerprint: str, lock: str | None, *,
                    engine: str, exit_country: str = "",
                    exit_ip: str = "", ping_ms: float | None = None,
                    selected: str = "") -> None:
        routes = self.store.memory.get("routes")
        if not isinstance(routes, dict):
            routes = {}
        routes[self._key(fingerprint, lock)] = {
            "engine": engine, "exit_country": exit_country,
            "exit_ip": exit_ip, "ping_ms": ping_ms, "selected": selected,
            "at": int(time.time()),
        }
        # Keep the memory bounded: newest 32 routes.
        if len(routes) > 32:
            for old in sorted(routes, key=lambda k: routes[k].get("at", 0)
                              )[:len(routes) - 32]:
                del routes[old]
        self.store.memory["routes"] = routes
        self.store.save()
