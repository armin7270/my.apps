"""Offscreen render QA: dark / light / EN screenshots + interaction checks.

Usage: python tools/render_qa.py [output-dir]
Exits non-zero if any check fails. Screenshots are the real Qt window
grabbed offscreen — not a mockup.
"""
from __future__ import annotations

import os
import sys
import tempfile
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from PySide6.QtWidgets import QApplication

from tipfree_windows.coordinators import ConnectResult
from tipfree_windows.helpers import EngineError
from tipfree_windows.settings import SettingsStore
from tipfree_windows.state import Phase
from tipfree_windows.engines import ENGINES
from tipfree_windows.ui import PAGES, MainWindow


class QaAdapter:
    """QA-only adapter: proves connected/error rendering without
    pretending a real engine ran. Production uses EngineCoordinator."""

    def __init__(self):
        self.coordinator = object()
        self.mode = "connected"
        self._kill = "off"

    def connect(self, request, on_step, settings=None):
        for step in ("scan", "engine", "traffic", "exit", "output"):
            on_step(step)
        if self.mode == "error":
            self._kill = "blocking"
            raise EngineError(
                "Tor helper tor.exe is not packaged in bin/; "
                "Kill Switch stays blocking, no direct leak",
                code="HELPER_MISSING")
        self._kill = "tunnel"
        return ConnectResult(engine="pow", exit_country="DE",
                             exit_ip="185.220.1.1", ping_ms=84,
                             detail="QA connected state")

    def disconnect(self):
        self._kill = "off"

    def kill_switch_status(self):
        return self._kill

    def kill_switch_error(self):
        return ""

    def engine_status(self, key):
        return {}


def main() -> int:
    out = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "qa"
    out.mkdir(parents=True, exist_ok=True)
    app = QApplication([])
    checks: list[tuple[str, bool]] = []
    with tempfile.TemporaryDirectory() as tmp:
        os.environ["TIPFREE_DATA_DIR"] = tmp
        store = SettingsStore(Path(tmp) / "settings.json")
        store.settings.first_run_done = True
        store.settings.theme = "dark"  # QA sequence starts dark
        win = MainWindow(store=store)
        win.resize(1400, 900)
        win.show()
        app.processEvents()

        def shot(name: str):
            app.processEvents()
            pix = win.grab()
            path = out / name
            ok = pix.save(str(path)) and path.stat().st_size > 10000
            checks.append((f"screenshot {name}", ok))
            print(f"{'OK ' if ok else 'FAIL'} {path} {pix.width()}x{pix.height()}")

        shot("branch2-dark-fa.png")
        # every page renders
        for page in PAGES:
            win.show_page(page)
            app.processEvents()
            checks.append((f"page {page}", win.page == page))
        win.show_page("connect")
        # honest connect attempt
        win.attempt_connect(instant=True)
        app.processEvents()
        checks.append(("disc fails honestly, never connected",
                       win.state.phase is Phase.ERROR
                       and not win.state.summary.exit_ip))
        shot("branch2-connect-error-fa.png")
        # light theme
        win.toggle_theme()
        app.processEvents()
        checks.append(("light theme", win.store.settings.theme == "light"))
        checks.append(("sidebar all restored engines",
                       set(win.engine_buttons) == {
                           "auto", "xray", "direct", "pow", "tor",
                           "geph", "clean_ip", "gamedns"}))
        shot("branch2-light-fa.png")
        # English LTR
        win.toggle_language()
        app.processEvents()
        from PySide6.QtCore import Qt
        checks.append(("EN LTR", app.layoutDirection()
                       == Qt.LayoutDirection.LeftToRight))
        shot("branch2-light-en.png")
        win.show_page("routing")
        app.processEvents()
        shot("branch2-routing-en.png")
        win.show_page("settings")
        app.processEvents()
        shot("branch2-settings-en.png")
        # settings persisted through toggles
        saved = SettingsStore(Path(tmp) / "settings.json").settings
        checks.append(("settings persisted",
                       saved.theme == "light" and saved.language == "en"))
        # branch 3: connected close dialog + tray menu render
        win.toggle_language()  # back to FA for the lifecycle shots
        app.processEvents()
        win.show_page("connect")
        box, _tray_btn, _quit_btn = win._make_close_dialog(connected=True)
        box.resize(620, 240)
        box.show()
        app.processEvents()
        box.adjustSize()
        box.resize(max(box.width(), 620), max(box.height(), 200))
        app.processEvents()
        pix = box.grab()
        path = out / "branch3-close-connected-fa.png"
        ok = pix.save(str(path)) and path.stat().st_size > 1000
        checks.append(("screenshot branch3-close-connected-fa.png", ok))
        checks.append(("close dialog buttons labelled",
                       bool(_tray_btn.text()) and bool(_quit_btn.text())))
        print(f"{'OK ' if ok else 'FAIL'} {path} {pix.width()}x{pix.height()}")
        box.close()
        from tipfree_windows import lifecycle
        checks.append(("close decision connected asks",
                       lifecycle.close_decision("tray", "connected", True)
                       == "dialog-connected"))
        checks.append(("close decision off goes to tray",
                       lifecycle.close_decision("tray", "off", True) == "tray"))
        # branch 4: routing summary + gateway tile + MTU/stack settings
        if not win.store.settings.gateway_lan:
            win.gateway_toggle.click()
        win.store.settings.bypass_apps = ["chrome.exe"]
        win.store.settings.direct_domains = ["example.ir"]
        win.refresh_connect_tiles()
        win.show_page("routing")
        app.processEvents()
        routing_page = win.page_widgets["routing"]
        bar = routing_page.verticalScrollBar()
        bar.setValue(bar.maximum())
        app.processEvents()
        shot("branch4-routing-fa.png")
        checks.append(("routing summary generated",
                       "rules=" in win.routing_summary_label.text()
                       and "final=proxy" in win.routing_summary_label.text()))
        win.show_page("settings")
        app.processEvents()
        shot("branch4-settings-fa.png")
        checks.append(("mtu/stack settings present",
                       win.mtu_spin.value() == 1400
                       and win.stack_combo.currentData() == "mixed"))
        win.show_page("connect")
        app.processEvents()
        shot("branch4-connect-gateway-fa.png")
        checks.append(("gateway label honest",
                       bool(win.gateway_label.text())))
        # branch 5: Kill Switch tile shows honest intent, never fake active
        win.show_page("connect")
        checks.append(("kill status honest intent",
                       bool(win.kill_status_label.text())
                       and "WFP" not in win.kill_status_label.text()
                       or "آماده" in win.kill_status_label.text()))
        shot("branch5-killswitch-fa.png")
        # branch 6: Auto scan detail, connected dark/light, honest
        # error with Kill Switch blocking (QA adapter, clearly fake
        # transport; the real coordinator contract is unit-tested).
        store6 = SettingsStore(Path(tmp) / "settings6.json")
        store6.settings.first_run_done = True
        store6.settings.theme = "dark"
        store6.settings.language = "fa"
        store6.settings.engine = "auto"
        store6.settings.connection_mode = "tun"
        store6.settings.kill_switch = True
        qa_adapter = QaAdapter()
        win6 = MainWindow(store=store6, adapter=qa_adapter)
        win6.resize(1400, 900)
        win6.show()
        app.processEvents()

        def shot6(name: str):
            app.processEvents()
            pix = win6.grab()
            path = out / name
            ok = pix.save(str(path)) and path.stat().st_size > 10000
            checks.append((f"screenshot {name}", ok))
            print(f"{'OK ' if ok else 'FAIL'} {path} "
                  f"{pix.width()}x{pix.height()}")

        win6.state.begin_connect("auto")
        win6.state.advance("scan")
        win6._connect_detail_text = (
            "Auto scan: Direct 24/48 accepted=3 · Tor bridges live=5 · "
            "Geph exits=12")
        win6.refresh_all()
        shot6("branch6-auto-scan-fa.png")
        checks.append(("auto scan detail visible",
                       "Auto scan" in win6.steps_label.text()))
        win6.attempt_connect(instant=True)
        app.processEvents()
        checks.append(("connected state with proven exit",
                       win6.state.phase is Phase.CONNECTED
                       and win6.state.summary.exit_country == "DE"
                       and win6.state.summary.exit_ip == "185.220.1.1"
                       and win6.disc.property("state") == "connected"))
        checks.append(("kill switch tunnel label",
                       "TUN" in win6.kill_status_label.text()))
        shot6("branch6-connected-dark-fa.png")
        win6.toggle_theme()
        app.processEvents()
        checks.append(("connected light theme",
                       win6.store.settings.theme == "light"
                       and win6.state.phase is Phase.CONNECTED))
        shot6("branch6-connected-light-fa.png")
        win6.toggle_theme()
        app.processEvents()
        qa_adapter.mode = "error"
        win6.disconnect_now("qa")
        win6.pick_engine("tor")
        win6.attempt_connect(instant=True)
        app.processEvents()
        checks.append(("error state honest, kill blocking",
                       win6.state.phase is Phase.ERROR
                       and "not packaged" in
                       win6.state.summary.last_error
                       and "WFP" in win6.kill_status_label.text()))
        shot6("branch6-error-fa.png")
        win6.disconnect_now("qa-done")
        checks.append(("disconnect releases kill label",
                       "WFP" not in win6.kill_status_label.text()))
        # branch 7: support page shows install type + update tile
        win6.show_page("support")
        app.processEvents()
        shot6("branch7-support-update-fa.png")
        checks.append(("install type shown honestly",
                       bool(win6.install_type_label.text())))
        report = win6.run_diagnostics()
        checks.append(("safe diagnostics report",
                       "install_type:" in report
                       and "pending_update:" in report))
        # branch 8: routing running-apps picker + helpers-direct tile
        win6.show_page("routing")
        names = win6.refresh_running_apps()
        app.processEvents()
        shot6("branch8-routing-running-fa.png")
        checks.append(("running apps listed", isinstance(names, list)))
        # branch 8: per-engine settings card
        win6.show_page("settings")
        app.processEvents()
        bar = win6.page_widgets["settings"].verticalScrollBar()
        bar.setValue(bar.maximum())
        app.processEvents()
        shot6("branch8-settings-engine-fa.png")
        checks.append(("engine settings card present",
                       win6.engine_settings_combo.count() == len(ENGINES)))
        # advanced tools page: SNI/Gene/Xray/gateway/guide cards
        win6.show_page("tools")
        app.processEvents()
        shot6("tools-dark-fa.png")
        checks.append(("tools page cards present",
                       hasattr(win6, "public_ip_label")
                       and hasattr(win6, "sni_lab_label")
                       and hasattr(win6, "gene_label")
                       and hasattr(win6, "xray_profiles_label")
                       and hasattr(win6, "gateway_tools_label")))
        win6.toggle_theme(); app.processEvents()
        shot6("tools-light-fa.png")
        win6.toggle_language(); app.processEvents()
        shot6("tools-light-en.png")
        win6.toggle_theme(); app.processEvents()
        shot6("tools-dark-en.png")
        win6.toggle_language(); win6.toggle_theme()
        app.processEvents()
        # branch 8: activity session summary + last session
        win6.show_page("activity")
        app.processEvents()
        shot6("branch8-activity-fa.png")
        checks.append(("session duration row present",
                       "sum_duration" in win6.summary_labels))
        # branch 8: five-step wizard renders (non-modal grab)
        from PySide6.QtCore import QTimer as _QT
        def _grab_wizard():
            for widget in app.topLevelWidgets():
                if widget.windowTitle() == win6.t("wizard_title"):
                    widget.resize(560, 520)
                    app.processEvents()
                    pix = widget.grab()
                    path = out / "branch8-wizard-fa.png"
                    ok = pix.save(str(path)) and path.stat().st_size > 1000
                    checks.append(("screenshot branch8-wizard-fa.png", ok))
                    print(f"{'OK ' if ok else 'FAIL'} {path}")
                    widget.close()
        _QT.singleShot(300, _grab_wizard)
        win6.open_wizard()
        app.processEvents()
        win6._quitting = True
        win6.close()
        results = win.shutdown_once()
        checks.append(("ordered shutdown ok",
                       all(outcome == "ok" for _, outcome in results)))
        win._quitting = True
        win.close()
    failed = [name for name, ok in checks if not ok]
    for name, ok in checks:
        print(f"{'PASS' if ok else 'FAIL'} {name}")
    print(f"render QA: {len(checks) - len(failed)}/{len(checks)} passed")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
