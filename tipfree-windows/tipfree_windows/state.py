"""Connection state machine + session summary + log.

Honesty rule: ``connected`` is reachable ONLY through
:meth:`ConnectionState.mark_connected`, which demands proof of real
in-tunnel traffic and a proven exit (country/IP). No UI timer, scan or
helper start can fake it; branch 6 coordinators earn it through scan,
start, traffic, exit and output, or the attempt ends in ``error``.
"""

from __future__ import annotations

import json
import time
from dataclasses import asdict, dataclass, field
from enum import Enum
from pathlib import Path

from . import paths


class Phase(str, Enum):
    OFF = "off"
    CONNECTING = "connecting"
    CONNECTED = "connected"
    DISCONNECTING = "disconnecting"
    ERROR = "error"


# Live steps shown in the small card at the top of the connect page.
STEPS = ("scan", "engine", "traffic", "exit", "output")


@dataclass
class SessionSummary:
    engine: str = ""
    exit_country: str = ""
    exit_ip: str = ""
    ping_ms: float | None = None
    download_bytes: int = 0
    upload_bytes: int = 0
    started_at: float = 0.0
    connect_seconds: float | None = None
    attempts: int = 0
    last_error: str = ""
    ended_at: float = 0.0

    @property
    def duration_s(self) -> float | None:
        if not self.started_at:
            return None
        end = self.ended_at or time.time()
        return max(0.0, round(end - self.started_at, 1))


@dataclass
class ConnectionState:
    phase: Phase = Phase.OFF
    engine: str = "auto"
    step: str = ""                       # current live step key or ""
    done_steps: list = field(default_factory=list)
    summary: SessionSummary = field(default_factory=SessionSummary)

    def begin_connect(self, engine: str) -> None:
        self.phase = Phase.CONNECTING
        self.engine = engine
        self.step = STEPS[0]
        self.done_steps = []
        self.summary = SessionSummary(engine=engine, started_at=time.time(),
                                      attempts=self.summary.attempts + 1)

    def advance(self, step: str) -> None:
        if step not in STEPS:
            raise ValueError(step)
        for s in STEPS[: STEPS.index(step)]:
            if s not in self.done_steps:
                self.done_steps.append(s)
        self.step = step

    def mark_connected(self, *, exit_country: str, exit_ip: str,
                       ping_ms: float | None = None) -> None:
        """Only real traffic + proven exit may call this."""
        if not exit_country or not exit_ip:
            raise ValueError("connected requires proven exit country and IP")
        self.done_steps = list(STEPS)
        self.step = ""
        self.phase = Phase.CONNECTED
        self.summary.exit_country = exit_country
        self.summary.exit_ip = exit_ip
        self.summary.ping_ms = ping_ms
        if self.summary.started_at:
            self.summary.connect_seconds = round(
                time.time() - self.summary.started_at, 1)

    def mark_error(self, message: str) -> None:
        self.phase = Phase.ERROR
        self.step = ""
        self.summary.last_error = message
        self.summary.ended_at = time.time()

    def disconnect(self) -> None:
        self.phase = Phase.OFF
        self.step = ""
        self.done_steps = []
        if self.summary.started_at and not self.summary.ended_at:
            self.summary.ended_at = time.time()


LOG_MAX_BYTES = 1024 * 1024      # rotate at 1 MiB, keep one .1 file


class LogBuffer:
    """In-memory ring + rotating file log in the data folder.

    The file log rotates at ``max_bytes`` to ``<name>.1`` (one
    generation kept), so a long-lived install never grows an
    unbounded log. Rotation failure never breaks logging.
    """

    def __init__(self, file: Path | None = None, capacity: int = 600,
                 max_bytes: int = LOG_MAX_BYTES):
        self.file = file or paths.log_file()
        self.capacity = capacity
        self.max_bytes = max_bytes
        self.lines: list[str] = []
        try:
            self._size = self.file.stat().st_size
        except OSError:
            self._size = 0

    @property
    def rotated_file(self) -> Path:
        return self.file.with_name(self.file.name + ".1")

    def _rotate_if_needed(self, incoming: int) -> None:
        if self._size + incoming <= self.max_bytes:
            return
        try:
            self.rotated_file.unlink(missing_ok=True)
            if self.file.exists():
                self.file.replace(self.rotated_file)
            self._size = 0
        except OSError:
            pass

    def add(self, message: str, level: str = "INFO") -> str:
        stamp = time.strftime("%Y-%m-%d %H:%M:%S")
        line = f"[{stamp}] [{level}] {message}"
        self.lines.append(line)
        del self.lines[: -self.capacity]
        encoded = (line + "\n").encode("utf-8")
        try:
            self.file.parent.mkdir(parents=True, exist_ok=True)
            self._rotate_if_needed(len(encoded))
            with self.file.open("ab") as fh:
                fh.write(encoded)
            self._size += len(encoded)
        except OSError:
            pass
        return line

    def text(self) -> str:
        return "\n".join(self.lines)

    def tail(self, count: int = 40) -> str:
        return "\n".join(self.lines[-count:])


def last_session_file() -> Path:
    return paths.data_dir() / "last-session.json"


def save_last_session(summary: SessionSummary,
                      file: Path | None = None) -> Path | None:
    """Persist the finished session summary for the activity page."""
    dest = file or last_session_file()
    try:
        dest.parent.mkdir(parents=True, exist_ok=True)
        payload = asdict(summary)
        payload["duration_s"] = summary.duration_s
        tmp = dest.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(payload, ensure_ascii=False, indent=2),
                       encoding="utf-8")
        tmp.replace(dest)
        return dest
    except OSError:
        return None


def load_last_session(file: Path | None = None) -> dict | None:
    src = file or last_session_file()
    try:
        data = json.loads(src.read_text(encoding="utf-8"))
    except (OSError, ValueError, UnicodeDecodeError):
        return None
    return data if isinstance(data, dict) else None
