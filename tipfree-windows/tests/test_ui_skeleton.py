"""Branch 2: desktop skeleton renders and interacts (offscreen Qt)."""
import os
import sys
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import pytest
from PySide6.QtWidgets import QApplication

from tipfree_windows.settings import SettingsStore
from tipfree_windows.state import Phase
from tipfree_windows.ui import PAGES, MainWindow


@pytest.fixture(scope="module")
def app():
    return QApplication.instance() or QApplication([])


@pytest.fixture()
def window(app, tmp_path, monkeypatch):
    monkeypatch.setenv("TIPFREE_DATA_DIR", str(tmp_path))
    store = SettingsStore(tmp_path / "settings.json")
    store.settings.first_run_done = True
    win = MainWindow(store=store)
    win.resize(1400, 900)
    win.show()
    app.processEvents()
    yield win
    win._quitting = True
    win.close()


def test_sidebar_engines_and_pages(window):
    assert set(window.engine_buttons) == {
        "auto", "direct", "pow", "tor", "geph", "clean_ip", "gamedns"}
    assert set(window.nav_buttons) == set(PAGES)
    for page in PAGES:
        window.show_page(page)
        assert window.page == page
        assert window.stack.currentWidget() is window.page_widgets[page]


def test_engine_switch_persists(window, tmp_path):
    window.pick_engine("tor")
    assert SettingsStore(tmp_path / "settings.json").settings.engine == "tor"
    with pytest.raises(KeyError):
        window.pick_engine("xray")


def test_disc_attempt_fails_honestly_never_connected(window):
    window.attempt_connect(instant=True)
    assert window.state.phase is Phase.ERROR
    assert window.state.summary.exit_ip == ""
    assert "شاخه ۶" in window.state.summary.last_error
    assert window.disc.property("state") == "error"


def test_theme_and_language_toggle(window, app):
    assert window.store.settings.theme == "dark"
    window.toggle_theme()
    app.processEvents()
    assert window.store.settings.theme == "light"
    window.toggle_language()
    app.processEvents()
    assert window.store.settings.language == "en"
    from PySide6.QtCore import Qt
    assert app.layoutDirection() == Qt.LayoutDirection.LeftToRight
    window.toggle_language()
    assert app.layoutDirection() == Qt.LayoutDirection.RightToLeft


def test_tiles_persist(window, tmp_path):
    window.kill_toggle.setChecked(False)
    window.mode_segment.buttons["proxy"].click()
    window.routing_segment.buttons["only"].click()
    saved = SettingsStore(tmp_path / "settings.json").settings
    assert saved.kill_switch is False
    assert saved.connection_mode == "proxy"
    assert saved.routing_mode == "only"


def test_diagnostics_report(window):
    report = window.run_diagnostics()
    assert "TipFree Windows 3.1.0" in report
    assert "data_dir" in report
