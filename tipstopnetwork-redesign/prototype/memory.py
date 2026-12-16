"""Persistent memory of the last healthy connection, per network + lock.

Keyed by (network_fp, lock): the same engine can be the right answer on home
Wi-Fi with no lock and the wrong answer on mobile data locked to US. The
orchestrator uses this only to order the race and to avoid serially starting
a network-decided engine (Direct/WARP) whose remembered exit on this network
already mismatches the lock -- remembered state is never trusted blindly; the
engine still scans and still has to prove traffic and exit.

Storage is a single JSON file written atomically (temp file + rename), so a
crash mid-write cannot corrupt the previous memory. A corrupt or missing
file reads as empty memory rather than crashing startup.
"""
from __future__ import annotations

import json
import os
import tempfile
from datetime import datetime, timezone
from pathlib import Path


def _key(network_fp: str, lock: str | None) -> str:
    return f"{network_fp}|{lock or ''}"


class ConnectionMemory:
    def __init__(self, path: str | Path):
        self.path = Path(path)
        self._data: dict[str, dict] = {}
        self.load()

    # -- persistence -----------------------------------------------------
    def load(self) -> None:
        try:
            raw = json.loads(self.path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            self._data = {}
            return
        self._data = raw if isinstance(raw, dict) else {}

    def save(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        fd, tmp = tempfile.mkstemp(dir=str(self.path.parent),
                                   prefix=self.path.name + ".", suffix=".tmp")
        try:
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                json.dump(self._data, f, ensure_ascii=False, indent=2,
                          sort_keys=True)
                f.write("\n")
            os.replace(tmp, self.path)
        except BaseException:
            try:
                os.unlink(tmp)
            except OSError:
                pass
            raise

    # -- access ----------------------------------------------------------
    def get(self, network_fp: str, lock: str | None = None) -> dict | None:
        entry = self._data.get(_key(network_fp, lock))
        return dict(entry) if isinstance(entry, dict) else None

    def remember(self, network_fp: str, lock: str | None, engine: str,
                 exit_country: str | None = None, exit_ip: str | None = None,
                 selected: str | None = None) -> dict:
        """Record a proven-healthy (or proven-mismatching) exit for this
        network+lock and persist immediately."""
        entry = {
            "engine": engine,
            "exit_country": exit_country,
            "exit_ip": exit_ip,
            "selected": selected,
            "network_fp": network_fp,
            "lock": lock,
            "updated_at": datetime.now(timezone.utc).isoformat(),
        }
        self._data[_key(network_fp, lock)] = entry
        self.save()
        return dict(entry)

    def forget(self, network_fp: str, lock: str | None = None) -> bool:
        if self._data.pop(_key(network_fp, lock), None) is None:
            return False
        self.save()
        return True

    def clear(self) -> None:
        self._data = {}
        self.save()

    def __len__(self) -> int:
        return len(self._data)

    def as_orchestrator_dict(self) -> dict[tuple[str, str | None], dict]:
        """Shape Orchestrator(memory=...) expects: {(network_fp, lock): entry}.
        A snapshot -- the orchestrator may mutate its copy during a race;
        callers persist the outcome via remember() afterwards."""
        out: dict[tuple[str, str | None], dict] = {}
        for entry in self._data.values():
            if not isinstance(entry, dict):
                continue
            out[(entry.get("network_fp", "default"), entry.get("lock"))] = dict(entry)
        return out
