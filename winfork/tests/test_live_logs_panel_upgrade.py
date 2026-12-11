"""Live Logs Android-parity upgrade: thread-safe streaming, copy-all,
share/export, level filter, pause pill, token theming."""

from __future__ import annotations

import os
import threading

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
pytest.importorskip("PySide6.QtWidgets")

from PySide6.QtWidgets import QApplication

from uac_desktop import ui as ui_module
from uac_desktop.log_panel import LOG_TOKENS
from uac_desktop.pow_ui import ENGINE_POW


@pytest.fixture(scope="module")
def app():
    yield QApplication.instance() or QApplication([])


@pytest.fixture()
def window(app, tmp_path, monkeypatch):
    from uac_desktop import paths, storage
    import uac_desktop.pow_ui as pow_ui

    (tmp_path / "data").mkdir(parents=True, exist_ok=True)
    monkeypatch.setattr(ui_module, "DATA_DIR", tmp_path / "data")
    monkeypatch.setattr(ui_module, "LOG_FILE", tmp_path / "data" / "test.log")
    monkeypatch.setattr(paths, "DATA_DIR", tmp_path / "data")
    monkeypatch.setattr(pow_ui, "DATA_DIR", tmp_path / "data")
    monkeypatch.setattr(storage, "SETTINGS_FILE", tmp_path / "data" / "settings.json")
    monkeypatch.setattr(ui_module.MainWindow, "_queue_target_latency_probe", lambda _window: None)
    win = ui_module.MainWindow()
    win.engine_mode = ENGINE_POW
    win.language = "en"
    win._apply_language()
    yield win
    win.shutdown()
    win._force_quit = True
    win.close()
    win.deleteLater()


def _pump(app, rounds=20):
    for _ in range(rounds):
        app.processEvents()


def test_append_from_worker_thread_is_marshalled(app, window):
    worker = threading.Thread(
        target=lambda: [window._append_log(f"Network: worker line {i}", ENGINE_POW)
                        for i in range(5)]
        + [window.append_log_threadsafe("Network: threadsafe line", ENGINE_POW)]
    )
    worker.start(); worker.join(); _pump(app)
    raws = [e.raw for e in window.log_model.entries]
    assert sum("worker line" in r for r in raws) == 5
    assert any("threadsafe line" in r for r in raws)


def test_copy_all_ignores_filter_and_search(window):
    window._append_log("Psiphon connected via F", ENGINE_POW)
    window._append_log("Connection failed: boom error", ENGINE_POW)
    window._set_log_filter_mode("error")
    window.log_filter.setText("boom")
    window._render_logs()
    assert window._copy_logs() is True
    copied = QApplication.clipboard().text()
    assert "boom" in copied and "Psiphon connected" in copied  # all, not visible-only
    assert "---- raw lines ----" in copied


def test_level_filter_chips(window):
    window._append_log("Connection failed: boom error", ENGINE_POW)
    window._append_log("Network: retry after timeout", ENGINE_POW)
    window._append_log("Network: plain status", ENGINE_POW)
    modes = [mode for mode, _btn, _fa, _en in window._log_filter_chips]
    assert modes == ["all", "core", "problems", "error", "warning", "info"]
    window._set_log_filter_mode("error")
    text = window.logs.toPlainText()
    assert "boom" in text and "plain status" not in text
    window._set_log_filter_mode("warning")
    text = window.logs.toPlainText()
    assert "timeout" in text and "boom" not in text
    window._set_log_filter_mode("info")
    assert "plain status" in window.logs.toPlainText()


def test_share_writes_file_and_clipboard_file_url(window, tmp_path, monkeypatch):
    window._append_log("Psiphon connected via F", ENGINE_POW)
    opened = []
    monkeypatch.setattr(window, "_open_log_folder", lambda p: opened.append(p) or True)
    path = window._share_logs(directory=tmp_path / "share")
    assert path is not None and path.exists() and path.suffix == ".txt"
    assert opened == [path]
    mime = QApplication.clipboard().mimeData()
    assert mime.hasUrls() and mime.urls()[0].toLocalFile() == str(path)
    body = path.read_text(encoding="utf-8")
    assert "TipsTopNetwork Live Logs" in body and "Psiphon connected" in body


def test_pause_counts_pending_lines(window):
    window.log_pause.setChecked(True)
    window._append_log("Network: while paused", ENGINE_POW)
    window._append_log("Network: still paused", ENGINE_POW)
    assert window._log_paused_count == 2
    assert not window.log_paused_pill.isHidden()
    assert "2" in window.log_paused_pill.text()
    window.log_pause.setChecked(False)
    assert window._log_paused_count == 0 and window.log_paused_pill.isHidden()
    assert "while paused" in window.logs.toPlainText()


def test_token_stylesheet_dark_and_light(window):
    from uac_desktop import theme

    window._refresh_log_theme(force=True)
    sheet = window.log_terminal.styleSheet()
    mode = "light" if theme.is_light() else "dark"
    assert LOG_TOKENS[mode]["bg"] in sheet and LOG_TOKENS[mode]["surface"] in sheet
    assert LOG_TOKENS[mode]["text"] in sheet and LOG_TOKENS[mode]["accent"] in sheet
    other = "dark" if mode == "light" else "light"
    theme.set_theme_mode(other)
    try:
        window._refresh_log_theme()
        sheet = window.log_terminal.styleSheet()
        assert LOG_TOKENS[other]["bg"] in sheet and LOG_TOKENS[other]["text"] in sheet
        assert LOG_TOKENS[other]["muted"] in window._log_chips_row.styleSheet()
    finally:
        theme.set_theme_mode(mode)
        window._refresh_log_theme()


def test_fa_labels_on_chips_and_tools(window):
    window.language = "fa"
    window._refresh_log_labels()
    chip_texts = [btn.text() for _m, btn, _fa, _en in window._log_filter_chips]
    assert any(x.startswith("همه") for x in chip_texts)
    assert any(x.startswith("خطاها") for x in chip_texts)
    tips = [b.toolTip() for b, _fa, _en in window._log_tip_buttons]
    assert any("کپی همه" in t for t in tips)
    assert any("اشتراک" in t for t in tips)
