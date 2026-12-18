"""Native Windows lifecycle (branch 3).

Single instance with raise-existing-window handoff, pre-UI recovery of
proxy/TUN/gateway/helper leftovers (only what the owner record proves is
ours), a kill-on-close Job Object so helpers die with the app even on a
hard crash, a detached proxy watchdog that restores the system proxy if
the app is killed, and an ordered shutdown with per-step time caps.

Architecture follows UAC-SNI-Spoofer-Windows 1.1.4 (Floxu1, GPL-3.0):
named mutex + recovery before UI + guaranteed final restore. Everything
Windows-specific is guarded; the decision logic is platform-independent
and unit-tested with injected backends/checkers.
"""

from __future__ import annotations

import os
import subprocess
import sys
import threading
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

from . import paths
from .owner import (CorruptOwnerRecord, OwnerStore, identity_alive,
                    process_exe_name)
from .proxy import default_backend, restore_from_record

Log = Callable[[str], None]
HELPER_EXE_NAMES = frozenset({
    "sing-box.exe", "uac-direct.exe", "uac-psiphon.exe", "tor.exe",
    "lyrebird.exe", "geph5-client.exe", "tipfree-wfp-guard.exe",
    "tipfree.exe",
})


def _noop_log(_msg: str) -> None:
    pass


# ---------- single instance ----------
class SingleInstance:
    """One TipFree window per user session.

    Windows: named mutex (Local\\...) is the hard guarantee, a QLocalServer
    carries the "show" handoff so a second launch raises the existing
    window instead of stacking a new one. Elsewhere the local socket
    alone decides (dev/tests).
    """

    def __init__(self, name: str = "TipFree-Windows-single-instance",
                 on_show: Callable[[], None] | None = None):
        self.name = name
        self.on_show = on_show or (lambda: None)
        self._server = None
        self._mutex_handle = None
        self.is_primary = False

    def acquire(self, wait_seconds: float = 0.0) -> bool:
        """True for the first instance; False after notifying it.

        ``wait_seconds`` is the elevated-handoff path (3.1.1): the
        admin copy starts while the normal copy is still shutting
        down, so it must wait for the lock instead of notifying the
        dying instance and exiting (which lost the connect).
        """
        if wait_seconds > 0:
            deadline = time.monotonic() + wait_seconds
            while time.monotonic() < deadline:
                if self._try_acquire_quiet():
                    return True
                time.sleep(0.25)
            return self._try_acquire_quiet()
        if self._notify_existing():
            return False
        if sys.platform == "win32" and not self._acquire_mutex():
            # Another instance owns the mutex but its socket was not
            # reachable yet (starting up): retry the handoff briefly.
            for _ in range(10):
                time.sleep(0.2)
                if self._notify_existing():
                    return False
            return False
        return self._listen()

    def _listen(self) -> bool:
        from PySide6.QtNetwork import QLocalServer
        QLocalServer.removeServer(self.name)  # stale socket from a crash
        server = QLocalServer()
        if not server.listen(self.name):
            # Lost a race: treat the winner as primary and notify it.
            self._notify_existing()
            return False
        server.newConnection.connect(self._on_connection)
        self._server = server
        self.is_primary = True
        return True

    def _try_acquire_quiet(self) -> bool:
        """Acquire without notifying the previous (dying) instance."""
        if sys.platform == "win32" and not self._acquire_mutex():
            return False
        # Probe without writing: a live previous instance (even a
        # dying one) means "not yet"; a stale socket file from a
        # crash is not connectable and may be removed.
        from PySide6.QtNetwork import QLocalServer, QLocalSocket
        probe = QLocalSocket()
        probe.connectToServer(self.name)
        if probe.waitForConnected(200):
            probe.disconnectFromServer()
            if self._mutex_handle:
                import ctypes
                ctypes.windll.kernel32.CloseHandle(
                    ctypes.c_void_p(self._mutex_handle))
                self._mutex_handle = None
            return False
        QLocalServer.removeServer(self.name)
        server = QLocalServer()
        if not server.listen(self.name):
            if self._mutex_handle:
                import ctypes
                ctypes.windll.kernel32.CloseHandle(
                    ctypes.c_void_p(self._mutex_handle))
                self._mutex_handle = None
            return False
        server.newConnection.connect(self._on_connection)
        self._server = server
        self.is_primary = True
        return True

    def _notify_existing(self) -> bool:
        from PySide6.QtNetwork import QLocalSocket
        sock = QLocalSocket()
        sock.connectToServer(self.name)
        if not sock.waitForConnected(400):
            return False
        sock.write(b"show\n")
        sock.flush()
        sock.waitForBytesWritten(400)
        sock.disconnectFromServer()
        return True

    def _on_connection(self) -> None:
        if self._server is None:
            return
        conn = self._server.nextPendingConnection()
        if conn is not None:
            conn.waitForReadyRead(200)
            conn.readAll()
            conn.disconnectFromServer()
        self.on_show()

    def _acquire_mutex(self) -> bool:
        import ctypes
        kernel32 = ctypes.windll.kernel32
        kernel32.CreateMutexW.argtypes = [ctypes.c_void_p, ctypes.c_bool,
                                          ctypes.c_wchar_p]
        kernel32.CreateMutexW.restype = ctypes.c_void_p
        handle = kernel32.CreateMutexW(None, False, f"Local\\{self.name}")
        if not handle:
            return True  # mutex unavailable: socket still guards us
        already = kernel32.GetLastError() == 183  # ERROR_ALREADY_EXISTS
        if already:
            kernel32.CloseHandle(ctypes.c_void_p(handle))
            return False
        self._mutex_handle = handle
        return True

    def release(self) -> None:
        if self._server is not None:
            self._server.close()
            self._server = None
            from PySide6.QtNetwork import QLocalServer
            QLocalServer.removeServer(self.name)
        if self._mutex_handle:
            import ctypes
            ctypes.windll.kernel32.CloseHandle(
                ctypes.c_void_p(self._mutex_handle))
            self._mutex_handle = None
        self.is_primary = False


def raise_window(window) -> None:
    window.showNormal()
    window.raise_()
    window.activateWindow()


# ---------- close decision (pure, tested) ----------
def close_decision(behavior: str, phase: str, tray_available: bool) -> str:
    """What closing the window means: dialog-connected | dialog-ask |
    tray | quit. While connecting/connected we always ask, so a stray
    close never silently drops (or silently keeps) a live tunnel."""
    if phase in ("connected", "connecting"):
        return "dialog-connected"
    if behavior == "ask":
        return "dialog-ask"
    if behavior == "tray" and tray_available:
        return "tray"
    return "quit"


# ---------- Job Object / managed helpers ----------
class JobObject:
    """Kill-on-close job: helpers cannot outlive the app.

    Windows: real Job Object with JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
    the handle is held by this process, so even a hard crash closes it
    and Windows terminates every assigned helper (TUN routes vanish with
    sing-box). POSIX dev equivalent: process-group kill on close.
    """

    def __init__(self, log: Log | None = None):
        self.log = log or _noop_log
        self._handle = None
        self._pgids: set[int] = set()
        self.supported = False
        if sys.platform == "win32":
            self._handle = self._create_win_job()
            self.supported = self._handle is not None
        else:
            self.supported = True  # process-group equivalent

    @staticmethod
    def _create_win_job():
        import ctypes
        from ctypes import wintypes

        class BasicLimit(ctypes.Structure):
            _fields_ = [
                ("PerProcessUserTimeLimit", ctypes.c_int64),
                ("PerJobUserTimeLimit", ctypes.c_int64),
                ("LimitFlags", wintypes.DWORD),
                ("MinimumWorkingSetSize", ctypes.c_size_t),
                ("MaximumWorkingSetSize", ctypes.c_size_t),
                ("ActiveProcessLimit", wintypes.DWORD),
                ("Affinity", ctypes.c_size_t),
                ("PriorityClass", wintypes.DWORD),
                ("SchedulingClass", wintypes.DWORD),
            ]

        class IoCounters(ctypes.Structure):
            _fields_ = [(name, ctypes.c_uint64) for name in (
                "ReadOperationCount", "WriteOperationCount",
                "OtherOperationCount", "ReadTransferCount",
                "WriteTransferCount", "OtherTransferCount")]

        class ExtendedLimit(ctypes.Structure):
            _fields_ = [
                ("BasicLimitInformation", BasicLimit),
                ("IoInfo", IoCounters),
                ("ProcessMemoryLimit", ctypes.c_size_t),
                ("JobMemoryLimit", ctypes.c_size_t),
                ("PeakProcessMemoryUsed", ctypes.c_size_t),
                ("PeakJobMemoryUsed", ctypes.c_size_t),
            ]

        kernel32 = ctypes.windll.kernel32
        kernel32.CreateJobObjectW.argtypes = [ctypes.c_void_p,
                                              ctypes.c_wchar_p]
        kernel32.CreateJobObjectW.restype = ctypes.c_void_p
        handle = kernel32.CreateJobObjectW(None, None)
        if not handle:
            return None
        info = ExtendedLimit()
        info.BasicLimitInformation.LimitFlags = 0x00002000  # KILL_ON_JOB_CLOSE
        kernel32.SetInformationJobObject.argtypes = [
            ctypes.c_void_p, ctypes.c_int, ctypes.c_void_p, wintypes.DWORD]
        kernel32.SetInformationJobObject.restype = wintypes.BOOL
        if not kernel32.SetInformationJobObject(
                ctypes.c_void_p(handle), 9, ctypes.byref(info),
                ctypes.sizeof(info)):  # JobObjectExtendedLimitInformation
            kernel32.CloseHandle(ctypes.c_void_p(handle))
            return None
        return handle

    def assign(self, proc: subprocess.Popen) -> bool:
        if sys.platform == "win32":
            if not self._handle:
                return False
            import ctypes
            kernel32 = ctypes.windll.kernel32
            kernel32.AssignProcessToJobObject.argtypes = [ctypes.c_void_p,
                                                          ctypes.c_void_p]
            kernel32.AssignProcessToJobObject.restype = ctypes.c_int
            return bool(kernel32.AssignProcessToJobObject(
                ctypes.c_void_p(self._handle),
                ctypes.c_void_p(int(proc._handle))))  # type: ignore[attr-defined]
        try:
            self._pgids.add(os.getpgid(proc.pid))
            return True
        except OSError:
            return False

    def spawn(self, command: list[str], cwd: str | None = None,
              stdout=None, stderr=None, env=None, stdin=None,
              text: bool = False) -> subprocess.Popen:
        """Start a helper already inside the job (suspended until assigned
        on Windows, so there is no window where a crash orphans it)."""
        if sys.platform == "win32":
            CREATE_SUSPENDED = 0x00000004
            CREATE_NO_WINDOW = 0x08000000
            proc = subprocess.Popen(
                command, cwd=cwd, stdin=stdin, stdout=stdout, stderr=stderr,
                env=env, text=text, bufsize=1 if text else -1,
                creationflags=CREATE_SUSPENDED | CREATE_NO_WINDOW)
            try:
                if not self.assign(proc):
                    raise OSError("could not assign helper to job object")
                self._resume_win(proc)
            except BaseException:
                proc.kill()
                raise
            return proc
        proc = subprocess.Popen(command, cwd=cwd, stdin=stdin, stdout=stdout,
                                stderr=stderr, env=env, text=text,
                                bufsize=1 if text else -1,
                                start_new_session=True)
        self.assign(proc)
        return proc

    @staticmethod
    def _resume_win(proc: subprocess.Popen) -> None:
        import ctypes
        ntdll = ctypes.windll.ntdll
        ntdll.NtResumeProcess.argtypes = [ctypes.c_void_p]
        ntdll.NtResumeProcess.restype = ctypes.c_long
        status = int(ntdll.NtResumeProcess(
            ctypes.c_void_p(int(proc._handle))))  # type: ignore[attr-defined]
        if status:
            raise OSError(
                f"NtResumeProcess failed: 0x{status & 0xFFFFFFFF:08X}")

    def close(self) -> None:
        if sys.platform == "win32":
            if self._handle:
                import ctypes
                ctypes.windll.kernel32.CloseHandle(
                    ctypes.c_void_p(self._handle))
                self._handle = None
            return
        import signal
        for pgid in list(self._pgids):
            for sig in (signal.SIGTERM, signal.SIGKILL):
                try:
                    os.killpg(pgid, sig)
                except OSError:
                    break
                time.sleep(0.05)
        self._pgids.clear()


def terminate_pid(pid: int, timeout: float = 3.0) -> bool:
    """Terminate one proven-ours helper pid; True when it is gone."""
    pid = int(pid)
    if sys.platform == "win32":
        import ctypes
        kernel32 = ctypes.windll.kernel32
        handle = kernel32.OpenProcess(0x0001 | 0x00100000, False, pid)
        if not handle:
            return True
        try:
            kernel32.TerminateProcess(ctypes.c_void_p(handle), 1)
            waited = kernel32.WaitForSingleObject(
                ctypes.c_void_p(handle), int(timeout * 1000))
            return waited == 0  # WAIT_OBJECT_0
        finally:
            kernel32.CloseHandle(ctypes.c_void_p(handle))
    import signal
    for sig in (signal.SIGTERM, signal.SIGKILL):
        try:
            os.kill(pid, sig)
        except ProcessLookupError:
            return True
        except OSError:
            return False
        deadline = time.time() + timeout
        while time.time() < deadline:
            try:
                os.kill(pid, 0)
            except OSError:
                return True
            # A zombie child of this process is already dead.
            try:
                done, _ = os.waitpid(pid, os.WNOHANG)
                if done == pid:
                    return True
            except OSError:
                pass
            time.sleep(0.05)
    return False


# ---------- pre-UI recovery ----------
@dataclass
class RecoveryReport:
    actions: list[str] = field(default_factory=list)
    ok: bool = True
    skipped: str = ""       # live-owner | no-record | corrupt | token-mismatch

    def summary(self) -> str:
        if self.skipped:
            return f"recovery skipped: {self.skipped}"
        return "recovery: " + ("; ".join(self.actions) or "nothing to do")


def recover_stale_output(
        log: Log | None = None,
        owner_store: OwnerStore | None = None,
        proxy_backend=None,
        killer: Callable[[int], bool] | None = None,
        gateway_recoverer: Callable[[dict], bool] | None = None,
        expected_token: str | None = None,
        alive_check: Callable[[object, object], bool] = identity_alive,
        exe_name: Callable[[int], str] = process_exe_name,
) -> RecoveryReport:
    """Undo a dead instance's system state — only what the record proves.

    A live owner is never touched. A helper is killed only when pid +
    create-time + exe name all match the record. The proxy snapshot is
    restored only while the registry still holds our applied values.
    The record is cleared only when every action succeeded, so a failed
    recovery retries on the next start instead of forgetting the debt.
    """
    log = log or _noop_log
    store = owner_store or OwnerStore()
    report = RecoveryReport()
    try:
        record = store.read()
    except CorruptOwnerRecord:
        dest = store.quarantine_corrupt()
        report.skipped = "corrupt"
        report.actions.append(
            f"corrupt owner record quarantined ({dest.name if dest else '?'})"
            "; system state left untouched")
        log(report.actions[-1])
        return report
    if record is None:
        report.skipped = "no-record"
        return report
    if expected_token and record.get("token") != expected_token:
        report.skipped = "token-mismatch"
        return report
    if alive_check(record.get("pid"), record.get("create_time")):
        report.skipped = "live-owner"
        return report

    kill = killer or terminate_pid
    # 1) helpers (sing-box TUN / engine helpers): proven identity only
    for helper in record.get("helpers") or []:
        if not isinstance(helper, dict):
            continue
        pid, created = helper.get("pid"), helper.get("create_time")
        exe = str(helper.get("exe") or "")
        if not alive_check(pid, created):
            report.actions.append(f"helper {exe or pid} already gone")
            continue
        actual_exe = exe_name(int(pid)) if pid else ""
        if exe.lower() not in HELPER_EXE_NAMES or \
                actual_exe.lower() != exe.lower():
            report.ok = False
            report.actions.append(
                f"helper pid={pid} exe mismatch (record={exe!r} "
                f"actual={actual_exe!r}); left untouched")
            continue
        if kill(int(pid)):
            report.actions.append(f"stopped stale helper {exe} pid={pid}")
        else:
            report.ok = False
            report.actions.append(f"could not stop stale helper {exe} pid={pid}")
    if record.get("tun"):
        iface = (record["tun"] or {}).get("interface", "TipFree")
        report.actions.append(
            f"TUN interface {iface} released with its helper process")
    # 1b) WFP Kill Switch guard (branch 5): the dynamic session should
    # already be gone with the dead owner (kill-on-close job); if the
    # guard somehow survives, stop only the proven-identity process so
    # its filters are removed and the internet comes back.
    ks = record.get("kill_switch")
    if isinstance(ks, dict) and isinstance(ks.get("helper"), dict):
        helper = ks["helper"]
        pid, created = helper.get("pid"), helper.get("create_time")
        exe = str(helper.get("exe") or "")
        if not alive_check(pid, created):
            report.actions.append("kill switch guard already gone; "
                                  "WFP filters removed with its session")
        elif exe.lower() != "tipfree-wfp-guard.exe" or \
                exe_name(int(pid)).lower() != exe.lower():
            report.ok = False
            report.actions.append(
                f"kill switch guard pid={pid} exe mismatch; left untouched")
        elif kill(int(pid)):
            report.actions.append(
                f"stopped stale kill switch guard pid={pid}; "
                "WFP filters removed, internet restored")
        else:
            report.ok = False
            report.actions.append(
                f"could not stop stale kill switch guard pid={pid}")
    elif ks:
        report.actions.append("kill switch record without helper identity; "
                              "dynamic WFP session ends with its process")
    # 2) LAN gateway (ARP state) via the branch-4 recoverer
    if record.get("gateway"):
        if gateway_recoverer is not None and gateway_recoverer(record):
            report.actions.append("LAN gateway state restored")
        elif gateway_recoverer is None:
            report.ok = False
            report.actions.append(
                "gateway record present but no recoverer wired; kept")
        else:
            report.ok = False
            report.actions.append("LAN gateway restore failed; kept")
    # 3) system proxy snapshot
    if record.get("proxy"):
        backend = proxy_backend if proxy_backend is not None \
            else default_backend()
        result = restore_from_record(record, backend, log)
        report.actions.append(f"system proxy: {result}")
        if result == "conflict-left":
            # The user's newer setting wins; the debt is settled by
            # leaving it, not by retrying forever.
            pass
    if report.ok:
        store.clear(record.get("token"))
        report.actions.append("owner record cleared")
    else:
        report.actions.append("owner record kept for next-start retry")
    for action in report.actions:
        log(f"recovery: {action}")
    return report


def restore_own_output(log: Log | None = None,
                       owner_store: OwnerStore | None = None,
                       proxy_backend=None) -> RecoveryReport:
    """Clean-shutdown restore for state owned by *this* process."""
    store = owner_store or OwnerStore()
    record = store.read_or_none()
    if record is None or record.get("pid") != os.getpid():
        report = RecoveryReport(skipped="no-record")
        return report
    # Pretend the owner is gone: it is us, and we are shutting down.
    return recover_stale_output(
        log=log, owner_store=store, proxy_backend=proxy_backend,
        alive_check=lambda pid, created: False
        if pid == os.getpid() else identity_alive(pid, created))


# ---------- proxy watchdog ----------
def watchdog_command(token: str) -> list[str]:
    if getattr(sys, "frozen", False):
        return [sys.executable, "--proxy-watchdog", token]
    main_py = paths.bundle_root() / "main.py"
    return [sys.executable, str(main_py), "--proxy-watchdog", token]


def spawn_proxy_watchdog(token: str, log: Log | None = None,
                         spawner: Callable | None = None) -> bool:
    """Detached watchdog: restores the proxy if the app dies hard.

    Deliberately NOT in the job object — it must survive the app to do
    its one job, then exit. It only ever acts on its exact token.
    """
    log = log or _noop_log
    if os.environ.get("TIPFREE_NO_WATCHDOG"):
        return False
    command = watchdog_command(token)
    try:
        if spawner is not None:
            spawner(command)
        elif sys.platform == "win32":
            subprocess.Popen(
                command, stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                creationflags=0x00000008 | 0x00000200)  # DETACHED|NEW_GROUP
        else:
            subprocess.Popen(
                command, stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                start_new_session=True)
    except OSError as exc:
        log(f"proxy watchdog could not start: {exc}")
        return False
    log("proxy watchdog armed")
    return True


def watchdog_main(token: str, owner_store: OwnerStore | None = None,
                  proxy_backend=None, poll_seconds: float = 1.0,
                  sleep: Callable[[float], None] = time.sleep,
                  alive_check: Callable = identity_alive,
                  gateway_recoverer=None,
                  max_polls: int | None = None) -> int:
    """Wait for the owner to die, then recover its exact token."""
    store = owner_store or OwnerStore()
    polls = 0
    while True:
        record = store.read_or_none()
        if record is None or record.get("token") != token:
            return 0  # restored normally, or superseded
        if not alive_check(record.get("pid"), record.get("create_time")):
            recover_stale_output(
                owner_store=store, proxy_backend=proxy_backend,
                gateway_recoverer=gateway_recoverer,
                expected_token=token, alive_check=alive_check)
            return 0
        polls += 1
        if max_polls is not None and polls >= max_polls:
            return 0
        sleep(poll_seconds)


# ---------- ordered shutdown ----------
class ShutdownCoordinator:
    """Ordered, idempotent shutdown with a time cap per step.

    A hung step is logged and skipped past its cap — quitting must never
    hang the window; the job object + watchdog cover the hard cases.
    """

    def __init__(self, steps: list[tuple[str, Callable[[], None], float]],
                 log: Log | None = None):
        self.steps = steps
        self.log = log or _noop_log
        self.done = False
        self.results: list[tuple[str, str]] = []

    def run(self) -> list[tuple[str, str]]:
        if self.done:
            return self.results
        self.done = True
        started = time.time()
        for name, fn, cap in self.steps:
            outcome = self._run_step(name, fn, cap)
            self.results.append((name, outcome))
            self.log(f"shutdown step {name}: {outcome}")
        self.log(f"shutdown complete in {time.time() - started:.2f}s")
        return self.results

    @staticmethod
    def _run_step(name: str, fn: Callable[[], None], cap: float) -> str:
        errors: list[BaseException] = []

        def target():
            try:
                fn()
            except BaseException as exc:  # shutdown must not raise
                errors.append(exc)

        worker = threading.Thread(target=target, name=f"shutdown-{name}",
                                  daemon=True)
        worker.start()
        worker.join(max(cap, 0.01))
        if worker.is_alive():
            return f"timeout after {cap:.1f}s (continuing)"
        if errors:
            return f"error: {errors[0]}"
        return "ok"
