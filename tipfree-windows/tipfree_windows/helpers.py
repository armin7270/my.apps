"""Helper-process plumbing for engine coordinators (branch 6).

Binaries live in ``bin\\`` beside TipFree.exe (PyInstaller bundle:
``_internal\\bin``). Every helper runs inside the branch-3 kill-on-close
Job Object, so an app crash cannot orphan an engine. A missing binary
fails honestly, naming the expected path — never a fake connection.
"""

from __future__ import annotations

import os
import re
import socket
import subprocess
import threading
from pathlib import Path
from typing import Callable

from . import lifecycle, paths

Log = Callable[[str], None]


class EngineError(RuntimeError):
    def __init__(self, message: str, code: str = "START_FAILED"):
        super().__init__(message)
        self.code = code


def search_roots(app_dir: Path | None = None) -> list[Path]:
    roots: list[Path] = []
    override = os.environ.get("TIPFREE_BIN_DIR", "").strip()
    if override:
        roots.append(Path(override))
    root = app_dir or paths.app_dir()
    bundle = paths.bundle_root()
    for candidate in (root / "bin", root, bundle / "bin", bundle):
        if candidate not in roots:
            roots.append(candidate)
    return roots


def find_helper(name: str, app_dir: Path | None = None) -> Path | None:
    for root in search_roots(app_dir):
        candidate = root / name
        if candidate.exists():
            return candidate
    return None


def require_helper(name: str, label: str,
                   app_dir: Path | None = None) -> Path:
    found = find_helper(name, app_dir)
    if found is None:
        expected = search_roots(app_dir)[0] / name
        raise EngineError(
            f"{label} helper {name} is not packaged; expected at "
            f"{expected} (bin/ beside TipFree.exe)",
            code="HELPER_MISSING")
    return found


def free_port() -> int:
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


def port_bindable(port: int) -> bool:
    try:
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", int(port)))
            return True
    except OSError:
        return False


def socks_greeting_ok(port: int, timeout: float = 1.5) -> bool:
    try:
        with socket.create_connection(("127.0.0.1", int(port)),
                                      timeout=timeout) as sock:
            sock.settimeout(timeout)
            sock.sendall(b"\x05\x01\x00")
            return sock.recv(2) == b"\x05\x00"
    except OSError:
        return False


def sanitize_line(line: str, secret: str = "") -> str:
    """Log-safe helper line: no secrets, bounded length."""
    text = line.strip()
    if secret and secret in text:
        return ""
    text = re.sub(r"\b\d{16,40}\b", "<redacted>", text)
    return text[:300]


class ManagedProcess:
    """One helper in a kill-on-close job with a line reader."""

    def __init__(self, command: list[str], *, log: Log | None = None,
                 on_line: Callable[[str], None] | None = None,
                 cwd: Path | None = None, stdin_pipe: bool = True,
                 env: dict | None = None, secret: str = ""):
        self.command = [str(c) for c in command]
        self.log = log or (lambda _m: None)
        self.on_line = on_line or (lambda _l: None)
        self.secret = secret
        self.lines: list[str] = []
        self._lock = threading.Lock()
        self._job = lifecycle.JobObject(self.log)
        self._proc = self._job.spawn(
            self.command, cwd=str(cwd) if cwd else None,
            stdin=subprocess.PIPE if stdin_pipe else subprocess.DEVNULL,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            env=env, text=True)
        self._reader = threading.Thread(
            target=self._read, name=f"helper-{Path(self.command[0]).name}",
            daemon=True)
        self._reader.start()

    @property
    def pid(self) -> int:
        return self._proc.pid

    @property
    def running(self) -> bool:
        return self._proc.poll() is None

    @property
    def returncode(self) -> int | None:
        return self._proc.poll()

    def tail(self, count: int = 3) -> str:
        with self._lock:
            return " | ".join(self.lines[-count:])[:300]

    def _read(self) -> None:
        try:
            assert self._proc.stdout is not None
            for raw in self._proc.stdout:
                line = raw.strip()
                if not line:
                    continue
                clean = sanitize_line(line, self.secret)
                if clean:
                    with self._lock:
                        self.lines.append(clean)
                        del self.lines[:-60]
                try:
                    self.on_line(line)
                except Exception:
                    pass
        except Exception:
            pass

    def wait(self, timeout: float) -> int | None:
        try:
            return self._proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            return None

    def stop(self, timeout: float = 3.0) -> None:
        """Close stdin (the helpers' stop signal), wait, then kill."""
        proc = self._proc
        try:
            if proc.stdin is not None:
                proc.stdin.close()
        except Exception:
            pass
        if proc.poll() is None:
            try:
                proc.wait(timeout=timeout)
            except subprocess.TimeoutExpired:
                proc.kill()
                try:
                    proc.wait(timeout=timeout)
                except subprocess.TimeoutExpired:
                    self.log("helper did not exit; job close will "
                             "terminate it")
        try:
            if proc.stdout is not None:
                proc.stdout.close()
        except Exception:
            pass
        self._job.close()
