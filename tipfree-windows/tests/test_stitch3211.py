"""3.2.12: UI exactly as Armin's Google Stitch output (frames
01-12) — 264px sidebar, 8 engine pills, 8 pages, three-state disc,
no existing control removed."""
import os
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
import pytest
from tipfree_windows import theme
from tipfree_windows.ui import PAGES, MainWindow
from tipfree_windows.version import VERSION, VERSION_CODE


def test_version():
    assert (VERSION, VERSION_CODE) == ("3.2.12", 37)


def test_eight_preview_pages():
    assert PAGES == ("connect", "engine", "xray", "tools", "routing",
                     "activity", "settings", "support")


def test_stitch_tokens():
    light, dark = theme.tokens("light"), theme.tokens("dark")
    assert light["bg"] == "#FAF9FF" and light["side"] == "#E9EDFF"
    assert light["accent"] == "#006687" and light["ring"] == "#FF8A1E"
    assert dark["bg"] == "#081329"


@pytest.fixture(scope="module")
def win(tmp_path_factory):
    from PySide6.QtWidgets import QApplication
    QApplication.instance() or QApplication([])
    from tipfree_windows.settings import SettingsStore
    store = SettingsStore(tmp_path_factory.mktemp("s") / "s.json")
    store.settings.first_run_done = True
    w = MainWindow(store=store)
    w.resize(1280, 860)
    w.show()
    yield w
    w._quitting = True
    w.close()


def test_all_pages_and_features_present(win):
    assert set(win.page_widgets) == set(PAGES)
    assert len(win.engine_buttons) == 8
    for page in PAGES:
        win.show_page(page)
        assert win.stack.currentWidget() is win.page_widgets[page]
    # nothing removed: diagnostic, kill switch, split, gateway, xray,
    # country lock, output mode, deep engine settings, tools, magic
    for attr in ("diag_view", "diag_summary_label", "kill_toggle",
                 "kill_status_label", "split_label", "gateway_toggle",
                 "gateway_label", "iran_toggle", "xray_profile_edit",
                 "xray_profiles_label", "engine_settings_combo",
                 "sni_scan_btn", "disc", "status_pill", "country_combo",
                 "country_lock_toggle", "mode_segment", "mode_pill",
                 "lock_chip", "ping_spark", "traffic_chart", "log_view",
                 "public_ip_label", "sni_lab_label", "gene_label",
                 "gateway_tools_label", "magic_rows", "mtu_spin",
                 "stack_combo", "routing_segment", "running_list",
                 "routing_summary_label", "summary_labels",
                 "install_type_label"):
        assert hasattr(win, attr), attr
    assert win.disc.property("state") == "off"


def test_stitch_sidebar_and_engine_pills(win):
    assert win.engine_buttons["tor"].text() == "Tor+WebTunnel"
    assert win.engine_buttons["auto"].isChecked()
    win.pick_engine("tor")
    assert win.engine_buttons["tor"].isChecked()
    assert win.selected_engine_label.text() == "Tor+WebTunnel"
    win.pick_engine("auto")


def test_disc_three_states(win):
    win.show_page("connect")
    assert "متصل نیست" in win.status_pill.text()
    win.state.begin_connect("auto")
    win.refresh_all()
    assert win.disc.property("state") == "connecting"
    assert win.disc.text() == "لغو اتصال"
    win.state.mark_connected(exit_country="DE",
                             exit_ip="185.220.1.1", ping_ms=38)
    win.refresh_all()
    assert win.disc.property("state") == "connected"
    assert "متصل و امن" in win.status_pill.text()
    assert win.exit_ip_value.text() == "185.220.1.1"
    win.disconnect_now("test")
    assert win.disc.property("state") == "off"
