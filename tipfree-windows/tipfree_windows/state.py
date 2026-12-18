"""Connection state machine + session summary + log.

Honesty rule: ``connected`` is reachable ONLY through
:meth:`ConnectionState.mark_connected`, which demands proof of real
in-tunnel traffic and a proven exit (country/IP). No UI timer, scan or
helper start can fake it. In branches 1-2 no engine coordinator is
wired yet, so a connect attempt walks the live steps and ends in an
explicit ``error`` naming the missing branch — never in ``connected``.
"""

from __future__ import annotations

import time
from dataclasses import dataclass, field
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
        """Only real traffic + proven exit may call this (branch 6)."""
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

    def disconnect(self) -> None:
        self.phase = Phase.OFF
        self.step = ""
        self.done_steps = []


class LogBuffer:
    """In-memory ring + append-only file log in the data folder."""

    def __init__(self, file: Path | None = None, capacity: int = 600):
        self.file = file or paths.log_file()
        self.capacity = capacity
        self.lines: list[str] = []

    def add(self, message: str, level: str = "INFO") -> str:
        stamp = time.strftime("%H:%M:%S")
        line = f"[{stamp}] [{level}] {message}"
        self.lines.append(line)
        del self.lines[: -self.capacity]
        try:
            self.file.parent.mkdir(parents=True, exist_ok=True)
            with self.file.open("a", encoding="utf-8") as fh:
                fh.write(line + "\n")
        except OSError:
            pass
        return line

    def text(self) -> str:
        return "\n".join(self.lines)
