"""Windows-only updater against the Drive manifest (branch 7).

Reads ONLY the manifest ``windows`` section ({version, code, fileId,
sha256, size, fileName}); the Android/top-level fields are never used
for a Windows decision. A manifest without a windows section is an
honest ``incomplete`` result, never a fallback to the APK (the 3.0.18
bug). Downloads are verified by size + SHA-256 before anything runs.

Branch 7 completes the flow: a verified download becomes a *pending
update* record in the data folder. Installing it is done by a
separate update worker process (``--update-worker``) that

1. is staged outside the install folder (a copy of the bundle in
   %TEMP%), so the running worker never locks the files Setup must
   replace;
2. waits for the main app process to exit completely;
3. re-verifies the Setup size + SHA-256;
4. runs Setup silently in place (same AppId = upgrade, settings and
   %APPDATA%\\TipFree data preserved);
5. relaunches TipFree and clears the pending record.

The UI spawns the worker only after the ordered shutdown reported
every step ok — a pending update never installs over a live tunnel,
proxy or Kill Switch state.
"""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import subprocess
import sys
import time
import urllib.request
from dataclasses import asdict, dataclass
from pathlib import Path

from . import paths
from .console import emit_line
from .version import VERSION, VERSION_CODE

# Stable Drive file id of tipstopnetwork-version.json (same manifest the
# Android app and the branch-0 Windows build read).
MANIFEST_FILE_ID = "1Qe-lbUQw531CfzkQKGUOfERHfYylW-CJ"

SETUP_SILENT_ARGS = ("/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART",
                     "/CLOSEAPPLICATIONS")


def drive_direct_url(file_id: str) -> str:
    return ("https://drive.usercontent.google.com/download"
            f"?id={file_id}&export=download&confirm=t")


@dataclass(frozen=True)
class WindowsUpdate:
    version: str
    code: int
    file_id: str
    sha256: str
    size: int
    file_name: str

    @property
    def is_newer(self) -> bool:
        return self.code > VERSION_CODE

    @property
    def is_complete(self) -> bool:
        return bool(self.file_id) and len(self.sha256) == 64 and self.size > 0

    @property
    def download_name(self) -> str:
        return self.file_name or f"TipFree-{self.version}-Setup.exe"


def parse_manifest(data: object) -> WindowsUpdate | None:
    """Return the windows update, or None if the section is absent."""
    if not isinstance(data, dict):
        return None
    section = data.get("windows")
    if not isinstance(section, dict):
        return None
    try:
        code = int(section.get("code") or 0)
        size = int(section.get("size") or 0)
    except (TypeError, ValueError):
        code, size = 0, 0
    return WindowsUpdate(
        version=str(section.get("version") or ""),
        code=code,
        file_id=str(section.get("fileId") or section.get("apkFileId") or ""),
        sha256=str(section.get("sha256") or "").lower(),
        size=size,
        file_name=str(section.get("fileName") or ""),
    )


def fetch_manifest(timeout: float = 30.0,
                   opener=None) -> WindowsUpdate | None:
    req = urllib.request.Request(
        drive_direct_url(MANIFEST_FILE_ID),
        headers={"User-Agent": f"TipFree-Windows/{VERSION}"})
    open_fn = opener or urllib.request.urlopen
    with open_fn(req, timeout=timeout) as resp:  # noqa: S310
        return parse_manifest(json.loads(resp.read().decode("utf-8")))


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest().lower()


def verify_file(path: Path, update: WindowsUpdate) -> bool:
    try:
        if path.stat().st_size != update.size:
            return False
    except OSError:
        return False
    return sha256_file(path) == update.sha256


def download_update(update: WindowsUpdate, dest_dir: Path,
                    timeout: float = 120.0, opener=None) -> Path:
    """Download + verify; raises ValueError on size/SHA mismatch."""
    if not update.is_complete:
        raise ValueError("windows update manifest incomplete")
    dest_dir.mkdir(parents=True, exist_ok=True)
    dest = dest_dir / update.download_name
    part = dest.with_suffix(dest.suffix + ".part")
    req = urllib.request.Request(
        drive_direct_url(update.file_id),
        headers={"User-Agent": f"TipFree-Windows/{VERSION}"})
    open_fn = opener or urllib.request.urlopen
    try:
        with open_fn(req, timeout=timeout) as resp, \
                part.open("wb") as fh:  # noqa: S310
            while True:
                chunk = resp.read(1024 * 1024)
                if not chunk:
                    break
                fh.write(chunk)
    except BaseException:
        part.unlink(missing_ok=True)
        raise
    if not verify_file(part, update):
        part.unlink(missing_ok=True)
        raise ValueError("downloaded Setup failed size/SHA-256 verification")
    part.replace(dest)
    return dest


# ---------- pending update record ----------

@dataclass(frozen=True)
class PendingUpdate:
    version: str
    code: int
    setup_path: str
    sha256: str
    size: int
    created_at: int = 0

    @property
    def is_newer(self) -> bool:
        return self.code > VERSION_CODE

    def verify(self) -> bool:
        path = Path(self.setup_path)
        try:
            if path.stat().st_size != self.size:
                return False
        except OSError:
            return False
        return sha256_file(path) == self.sha256.lower()


def updates_dir(data_dir: Path | None = None) -> Path:
    return (data_dir or paths.data_dir()) / "updates"


def pending_file(data_dir: Path | None = None) -> Path:
    return updates_dir(data_dir) / "pending-update.json"


def save_pending(update: WindowsUpdate, setup_path: Path,
                 data_dir: Path | None = None) -> Path:
    """Record a verified download as the pending update."""
    if not verify_file(setup_path, update):
        raise ValueError("refusing to pend an unverified Setup")
    pending = PendingUpdate(
        version=update.version, code=update.code,
        setup_path=str(setup_path), sha256=update.sha256,
        size=update.size, created_at=int(time.time()))
    dest = pending_file(data_dir)
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(".json.tmp")
    tmp.write_text(json.dumps(asdict(pending), ensure_ascii=False,
                              indent=2), encoding="utf-8")
    tmp.replace(dest)
    return dest


def load_pending(data_dir: Path | None = None,
                 file: Path | None = None) -> PendingUpdate | None:
    src = file or pending_file(data_dir)
    try:
        data = json.loads(src.read_text(encoding="utf-8"))
    except (OSError, ValueError, UnicodeDecodeError):
        return None
    if not isinstance(data, dict):
        return None
    try:
        return PendingUpdate(
            version=str(data["version"]), code=int(data["code"]),
            setup_path=str(data["setup_path"]),
            sha256=str(data["sha256"]).lower(), size=int(data["size"]),
            created_at=int(data.get("created_at") or 0))
    except (KeyError, TypeError, ValueError):
        return None


def clear_pending(data_dir: Path | None = None,
                  file: Path | None = None) -> None:
    try:
        (file or pending_file(data_dir)).unlink(missing_ok=True)
    except OSError:
        pass


def reconcile_pending(data_dir: Path | None = None) -> PendingUpdate | None:
    """Pending update that is still installable, else clean it up.

    After a successful update the record points at the now-current
    (or older) version: it is cleared so the app never offers to
    reinstall itself in a loop. A record whose Setup vanished or no
    longer verifies is cleared too.
    """
    pending = load_pending(data_dir)
    if pending is None:
        return None
    if not pending.is_newer or not pending.verify():
        clear_pending(data_dir)
        return None
    return pending


# ---------- separate update worker ----------

def worker_command(pending_path: Path, wait_pid: int,
                   relaunch: str = "", exe: str | None = None,
                   stage2: bool = False) -> list[str]:
    """Command line for the worker (frozen exe or dev main.py)."""
    if exe:
        cmd = [exe]
    elif getattr(sys, "frozen", False):
        cmd = [sys.executable]
    else:
        cmd = [sys.executable, str(paths.bundle_root() / "main.py")]
    cmd += ["--update-worker", str(pending_path),
            "--wait-pid", str(int(wait_pid))]
    if relaunch:
        cmd += ["--relaunch", relaunch]
    if stage2:
        cmd.append("--stage2")
    return cmd


def stage_worker_bundle(app_dir: Path | None = None,
                        temp_root: Path | None = None) -> Path:
    """Copy the frozen bundle to %TEMP% so Setup can replace the
    original while the worker runs from the copy. Returns the staged
    TipFree.exe path. Dev runs stage nothing (source tree)."""
    folder = Path(app_dir) if app_dir is not None else paths.app_dir()
    root = temp_root or Path(os.environ.get("TEMP") or
                             os.environ.get("TMP") or "/tmp")
    dest = root / f"TipFreeUpdateWorker-{os.getpid()}"
    if dest.exists():
        shutil.rmtree(dest, ignore_errors=True)
    shutil.copytree(folder, dest,
                    ignore=shutil.ignore_patterns("updates", "*.log"))
    exe = dest / "TipFree.exe"
    if not exe.exists():
        raise FileNotFoundError(f"staged worker exe missing: {exe}")
    return exe


def cleanup_stale_worker_dirs(temp_root: Path | None = None,
                              max_age_s: float = 3600.0) -> int:
    """Best-effort removal of old staged worker copies in %TEMP%."""
    root = temp_root or Path(os.environ.get("TEMP") or
                             os.environ.get("TMP") or "/tmp")
    removed = 0
    try:
        candidates = list(root.glob("TipFreeUpdateWorker-*"))
    except OSError:
        return 0
    for folder in candidates:
        try:
            if time.time() - folder.stat().st_mtime < max_age_s:
                continue
            shutil.rmtree(folder, ignore_errors=True)
            if not folder.exists():
                removed += 1
        except OSError:
            continue
    return removed


def spawn_update_worker(pending_path: Path, relaunch: str = "",
                        spawner=None, stager=None) -> list[str]:
    """Spawn the detached worker; returns the command used.

    Frozen installs stage a bundle copy first (the worker must not
    lock the install folder). The caller must already have shut the
    app down cleanly; the worker additionally waits for this pid.
    """
    exe = None
    if getattr(sys, "frozen", False):
        stage = stager or stage_worker_bundle
        exe = str(stage())
    cmd = worker_command(pending_path, os.getpid(), relaunch,
                         exe=exe, stage2=bool(exe))
    if spawner is not None:
        spawner(cmd)
    elif sys.platform == "win32":
        subprocess.Popen(cmd, stdin=subprocess.DEVNULL,
                         stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL,
                         creationflags=0x00000008 | 0x00000200)
    else:
        subprocess.Popen(cmd, stdin=subprocess.DEVNULL,
                         stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL,
                         start_new_session=True)
    return cmd


def _pid_alive(pid: int) -> bool:
    if pid <= 0 or pid == os.getpid():
        return False
    if sys.platform == "win32":
        import ctypes
        handle = ctypes.windll.kernel32.OpenProcess(0x1000, False, pid)
        if not handle:
            return False
        ctypes.windll.kernel32.CloseHandle(handle)
        return True
    try:
        os.kill(pid, 0)
        return True
    except OSError:
        return False


def _worker_log(message: str) -> None:
    try:
        log_path = paths.ensure_data_dir() / "update-worker.log"
        with log_path.open("a", encoding="utf-8") as fh:
            fh.write(f"[{time.strftime('%Y-%m-%d %H:%M:%S')}] {message}\n")
    except OSError:
        pass


def run_update_worker(pending_path: Path, wait_pid: int = 0,
                      relaunch: str = "", dry_run: bool = False,
                      out_file: str = "",
                      runner=None, waiter=None, spawner=None,
                      wait_timeout_s: float = 120.0) -> int:
    """Worker body. Exit codes: 0 ok, 2 no/invalid pending,
    3 verification failed, 4 main app did not exit, 5 Setup failed.
    Never logs secrets — only version, size and outcome."""
    pending = load_pending(file=Path(pending_path))
    if pending is None:
        _worker_log("update worker: no valid pending record")
        return 2
    if not pending.verify():
        _worker_log(f"update worker: Setup v{pending.version} failed "
                    "size/SHA-256 verification; nothing installed")
        return 3
    setup = Path(pending.setup_path)
    plan = {"version": pending.version, "code": pending.code,
            "setup": setup.name, "size": pending.size,
            "args": list(SETUP_SILENT_ARGS), "relaunch": bool(relaunch)}
    if dry_run:
        emit_line(json.dumps(plan, ensure_ascii=False), out_file)
        return 0
    _worker_log(f"update worker: installing v{pending.version} "
                f"code {pending.code} ({pending.size} bytes)")
    if wait_pid:
        wait = waiter or _pid_alive
        deadline = time.time() + wait_timeout_s
        while wait(wait_pid):
            if time.time() > deadline:
                _worker_log("update worker: main app did not exit; "
                            "update postponed, pending kept")
                return 4
            time.sleep(0.25)
    # Re-verify after the wait: the file must still be the verified one.
    if not pending.verify():
        _worker_log("update worker: Setup changed while waiting; "
                    "nothing installed")
        return 3
    run = runner or (lambda cmd: subprocess.run(cmd).returncode)
    try:
        code = int(run([str(setup), *SETUP_SILENT_ARGS]))
    except OSError as exc:
        _worker_log(f"update worker: Setup could not start: {exc}")
        return 5
    if code != 0:
        _worker_log(f"update worker: Setup exited {code}; "
                    "pending kept for retry")
        return 5
    clear_pending(file=Path(pending_path))
    _worker_log(f"update worker: v{pending.version} installed")
    if relaunch and Path(relaunch).exists():
        try:
            if spawner is not None:
                spawner([relaunch])
            elif sys.platform == "win32":
                subprocess.Popen([relaunch], stdin=subprocess.DEVNULL,
                                 stdout=subprocess.DEVNULL,
                                 stderr=subprocess.DEVNULL,
                                 creationflags=0x00000008 | 0x00000200)
            else:
                subprocess.Popen([relaunch], stdin=subprocess.DEVNULL,
                                 stdout=subprocess.DEVNULL,
                                 stderr=subprocess.DEVNULL,
                                 start_new_session=True)
            _worker_log("update worker: relaunched TipFree")
        except OSError as exc:
            _worker_log(f"update worker: relaunch failed: {exc}")
    return 0
