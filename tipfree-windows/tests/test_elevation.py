"""3.1.1: TUN/Kill Switch elevation gate (Armin device bug).

Non-admin + TUN + Kill Switch used to die with a raw error and no
UAC prompt. Now: choice dialog before connecting, real runas
relaunch with auto-connect handoff, session-only fallback that
never rewrites saved settings, declined UAC returns to the dialog.
"""
import os
import sys
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import pytest
from PySide6.QtWidgets import QApplication

from tipfree_windows import elevation
from tipfree_windows.adapter import EngineAdapter
from tipfree_windows.coordinators import ConnectResult
from tipfree_windows.lifecycle import SingleInstance
from tipfree_windows.settings import SettingsStore
from tipfree_windows.state import Phase
from tipfree_windows.ui import MainWindow


# ---------- pure decision layer ----------

def test_need_matrix_windows_non_admin():
    both = elevation.needs_elevation("tun", True, is_admin=False,
                                     platform="win32")
    assert both.required and both.tun and both.kill_switch
    tun = elevation.needs_elevation("tun", False, is_admin=False,
                                    platform="win32")
    assert tun.required and tun.tun and not tun.kill_switch
    # Proxy/local never need admin; KS only arms in TUN.
    for mode in ("proxy", "local"):
        for ks in (True, False):
            assert not elevation.needs_elevation(
                mode, ks, is_admin=False, platform="win32").required


def test_no_prompt_when_admin_or_not_windows():
    assert not elevation.needs_elevation(
        "tun", True, is_admin=True, platform="win32").required
    assert not elevation.needs_elevation(
        "tun", True, is_admin=False, platform="linux").required


def test_session_fallback_steps_down_from_tun():
    # "Without Kill Switch" in TUN must also leave TUN, else it hits
    # the same admin wall the dialog exists to avoid.
    assert elevation.session_fallback("tun", True) == ("proxy", False)
    assert elevation.session_fallback("tun", False) == ("proxy", False)
    assert elevation.session_fallback("proxy", True) == ("proxy", False)


def test_handoff_args_roundtrip():
    args = elevation.relaunch_args(pid=4242)
    assert elevation.parse_handoff(["TipFree.exe", *args]) == (True, True)
    assert elevation.parse_handoff(["TipFree.exe"]) == (False, False)


def test_relaunch_non_windows_is_honest_error():
    if sys.platform == "win32":
        pytest.skip("windows covered by CI/device")
    assert elevation.relaunch_as_admin().status == "error"


# ---------- UI gate ----------

@pytest.fixture(scope="module")
def app():
    return QApplication.instance() or QApplication([])


class RecordingAdapter(EngineAdapter):
    def __init__(self):
        super().__init__(coordinator=object())
        self.requests = []
        self.snapshots = []

    def connect(self, request, on_step, settings=None):
        self.requests.append(request)
        self.snapshots.append(settings)
        return ConnectResult(engine="pow", exit_country="DE",
                             exit_ip="185.220.1.1", ping_ms=84,
                             detail="test")

    def disconnect(self):
        pass

    def kill_switch_status(self):
        return "off"

    def kill_switch_error(self):
        return ""


def make_window(app, tmp_path, monkeypatch, *, choices, launcher=None,
                mode="tun", kill=True, admin=False):
    monkeypatch.setenv("TIPFREE_DATA_DIR", str(tmp_path))
    store = SettingsStore(tmp_path / "settings.json")
    store.settings.first_run_done = True
    store.settings.connection_mode = mode
    store.settings.kill_switch = kill
    store.settings.check_updates_on_start = False
    store.save()
    adapter = RecordingAdapter()
    win = MainWindow(store=store, adapter=adapter, platform="win32",
                     admin_check=lambda: admin,
                     elevation_launcher=launcher or (
                         lambda: elevation.RelaunchResult("started")))
    seen = []
    queue = list(choices)

    def fake_dialog(need, note=""):
        seen.append((need, note))
        return queue.pop(0)

    win._elevation_dialog = fake_dialog
    win.show()
    app.processEvents()
    return win, adapter, seen


def close(win):
    win._quitting = True
    win.close()


def test_cancel_starts_nothing(app, tmp_path, monkeypatch):
    win, adapter, seen = make_window(
        app, tmp_path, monkeypatch, choices=[elevation.CHOICE_CANCEL])
    win.attempt_connect(instant=True)
    assert len(seen) == 1 and seen[0][0].kill_switch
    assert adapter.requests == []
    assert win.state.phase is Phase.OFF
    close(win)


def test_without_ks_is_session_only_and_settings_kept(
        app, tmp_path, monkeypatch):
    win, adapter, _ = make_window(
        app, tmp_path, monkeypatch, choices=[elevation.CHOICE_WITHOUT])
    win.attempt_connect(instant=True)
    assert len(adapter.requests) == 1
    req = adapter.requests[0]
    assert req.connection_mode == "proxy" and req.kill_switch is False
    snap = adapter.snapshots[0]
    assert snap.connection_mode == "proxy" and snap.kill_switch is False
    # Saved settings untouched: next launch still TUN + KS.
    saved = SettingsStore(tmp_path / "settings.json").settings
    assert saved.connection_mode == "tun" and saved.kill_switch is True
    assert win.store.settings.connection_mode == "tun"
    assert win.store.settings.kill_switch is True
    close(win)


def test_admin_choice_relaunches_and_quits(app, tmp_path, monkeypatch):
    calls = []
    quit_calls = []
    win, adapter, _ = make_window(
        app, tmp_path, monkeypatch, choices=[elevation.CHOICE_ADMIN],
        launcher=lambda: calls.append(1) or
        elevation.RelaunchResult("started"))
    monkeypatch.setattr(QApplication, "quit",
                        staticmethod(lambda: quit_calls.append(1)))
    win.attempt_connect(instant=True)
    assert calls == [1] and quit_calls == [1]
    assert adapter.requests == []  # elevated copy continues it
    close(win)


def test_declined_uac_returns_to_dialog_then_cancel(
        app, tmp_path, monkeypatch):
    win, adapter, seen = make_window(
        app, tmp_path, monkeypatch,
        choices=[elevation.CHOICE_ADMIN, elevation.CHOICE_CANCEL],
        launcher=lambda: elevation.RelaunchResult("cancelled"))
    win.attempt_connect(instant=True)
    assert len(seen) == 2
    assert "رد شد" in seen[1][1]  # declined note shown on return
    assert adapter.requests == []
    assert win.state.phase is Phase.OFF
    close(win)


def test_declined_uac_then_without_connects(app, tmp_path, monkeypatch):
    win, adapter, _ = make_window(
        app, tmp_path, monkeypatch,
        choices=[elevation.CHOICE_ADMIN, elevation.CHOICE_WITHOUT],
        launcher=lambda: elevation.RelaunchResult("cancelled"))
    win.attempt_connect(instant=True)
    assert len(adapter.requests) == 1
    assert adapter.requests[0].connection_mode == "proxy"
    close(win)


def test_proxy_mode_never_prompts(app, tmp_path, monkeypatch):
    win, adapter, seen = make_window(
        app, tmp_path, monkeypatch, choices=[], mode="proxy", kill=True)
    win.attempt_connect(instant=True)
    assert seen == [] and len(adapter.requests) == 1
    close(win)


def test_admin_never_prompts(app, tmp_path, monkeypatch):
    win, adapter, seen = make_window(
        app, tmp_path, monkeypatch, choices=[], admin=True)
    win.attempt_connect(instant=True)
    assert seen == [] and adapter.requests[0].connection_mode == "tun"
    assert adapter.requests[0].kill_switch is True
    close(win)


def test_dialog_renders_fa_and_en(app, tmp_path, monkeypatch):
    # Real dialog construction (not exec): grab both languages.
    monkeypatch.setenv("TIPFREE_DATA_DIR", str(tmp_path))
    for lang, needle in (("fa", "مدیر"), ("en", "administrator")):
        store = SettingsStore(tmp_path / f"s-{lang}.json")
        store.settings.first_run_done = True
        store.settings.language = lang
        store.settings.check_updates_on_start = False
        win = MainWindow(store=store, adapter=RecordingAdapter(),
                         platform="win32",
                         admin_check=lambda: False)
        need = elevation.needs_elevation("tun", True, is_admin=False,
                                         platform="win32")
        # Build without blocking: patch exec to capture + accept.
        from PySide6.QtWidgets import QDialog, QPushButton
        orig_exec = QDialog.exec
        grabbed = {}

        def fake_exec(self):
            grabbed["texts"] = [b.text() for b in
                                self.findChildren(QPushButton)]
            grabbed["title"] = self.windowTitle()
            return 1

        monkeypatch.setattr(QDialog, "exec", fake_exec)
        try:
            choice = win._elevation_dialog(need)
        finally:
            monkeypatch.setattr(QDialog, "exec", orig_exec)
        assert choice == elevation.CHOICE_CANCEL  # default, no click
        assert needle in " ".join(grabbed["texts"] + [grabbed["title"]])
        assert len(grabbed["texts"]) == 3  # admin / without / cancel
        close(win)


# ---------- single-instance handoff ----------

def test_handoff_waits_for_previous_instance(app):
    name = "TipFree-test-handoff-elevation"
    first = SingleInstance(name=name)
    assert first.acquire()
    second = SingleInstance(name=name)
    # Previous still alive: quiet acquire must not steal it.
    assert second.acquire(wait_seconds=0.6) is False
    first.release()
    assert second.acquire(wait_seconds=2.0) is True
    second.release()
