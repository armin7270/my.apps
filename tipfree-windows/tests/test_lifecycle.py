"""Branch 3: single instance, job object, shutdown, close decision."""
import os
import subprocess
import sys
import time
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import pytest

from tipfree_windows import lifecycle


def test_close_decision_matrix():
    d = lifecycle.close_decision
    assert d("tray", "connected", True) == "dialog-connected"
    assert d("quit", "connecting", True) == "dialog-connected"
    assert d("ask", "off", True) == "dialog-ask"
    assert d("tray", "off", True) == "tray"
    assert d("tray", "error", False) == "quit"   # no tray: never vanish
    assert d("quit", "off", True) == "quit"


def test_shutdown_order_timeout_and_idempotent():
    order = []
    logs = []
    coordinator = lifecycle.ShutdownCoordinator([
        ("engine", lambda: order.append("engine"), 1.0),
        ("hang", lambda: time.sleep(2), 0.1),
        ("boom", lambda: (_ for _ in ()).throw(RuntimeError("x")), 1.0),
        ("proxy", lambda: order.append("proxy"), 1.0),
    ], log=logs.append)
    results = coordinator.run()
    assert order == ["engine", "proxy"]
    assert dict(results)["hang"].startswith("timeout")
    assert dict(results)["boom"].startswith("error")
    assert coordinator.run() is results  # idempotent, no re-run
    assert order == ["engine", "proxy"]
    assert any("shutdown complete" in line for line in logs)


def test_job_object_kills_helpers_on_close():
    job = lifecycle.JobObject()
    assert job.supported
    proc = job.spawn([sys.executable, "-c", "import time; time.sleep(60)"])
    try:
        assert proc.poll() is None
        job.close()
        proc.wait(timeout=10)
        assert proc.poll() is not None
    finally:
        if proc.poll() is None:
            proc.kill()


@pytest.mark.skipif(sys.platform != "win32",
                    reason="real WinINET registry is Windows-only")
def test_real_registry_proxy_roundtrip_windows(tmp_path):
    """CI (windows-latest): enable on the real registry, verify, restore
    byte-identical previous values."""
    from tipfree_windows.owner import OwnerStore
    from tipfree_windows.proxy import (WinRegBackend, WindowsProxy,
                                       applied_values, entries_equal,
                                       snapshot_values)
    backend = WinRegBackend()
    before = snapshot_values(backend)
    proxy = WindowsProxy(backend, OwnerStore(tmp_path / "o.json"))
    try:
        proxy.enable(18089, 18088)
        assert entries_equal(snapshot_values(backend),
                             applied_values(18089, 18088))
    finally:
        result = proxy.disable()
    assert result in ("restored", "already-restored")
    assert entries_equal(snapshot_values(backend), before)


def test_single_instance_handoff_raises_existing():
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    from PySide6.QtWidgets import QApplication
    app = QApplication.instance() or QApplication([])
    name = f"TipFree-test-{uuid.uuid4().hex[:12]}"
    shown = []
    first = lifecycle.SingleInstance(name, on_show=lambda: shown.append(1))
    assert first.acquire() is True
    try:
        second = lifecycle.SingleInstance(name)
        assert second.acquire() is False  # notified the first, exits
        for _ in range(20):
            app.processEvents()
            if shown:
                break
            time.sleep(0.05)
        assert shown == [1]
    finally:
        first.release()
    # after release a fresh instance can take over (crash/restart path)
    third = lifecycle.SingleInstance(name)
    assert third.acquire() is True
    third.release()


def test_terminate_pid_real_process():
    proc = subprocess.Popen(
        [sys.executable, "-c", "import time; time.sleep(60)"])
    try:
        assert lifecycle.terminate_pid(proc.pid, timeout=5)
        proc.wait(timeout=5)
    finally:
        if proc.poll() is None:
            proc.kill()
