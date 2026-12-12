"""Visible connection steps: model derives only from real events."""
import os
import pathlib

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from uac_desktop.connect_steps import ConnectStepsModel

ROOT = pathlib.Path(__file__).resolve().parents[1]
UI = (ROOT / "uac_desktop" / "ui.py").read_text(encoding="utf-8")


def _auto_model():
    model = ConnectStepsModel()
    model.apply_visual("connecting")
    for line in (
        "[auto] country lock=NL",
        "[auto] race order=panel>ssh>geph>xray>pow>direct>tor "
        "lock=NL previous=- probes=xray,pow",
        "[auto] probe engine=panel skipped: not configured",
        "[auto] probe engine=ssh skipped: no NL exit",
        "[auto] probing engine=xray budget=15s lock=NL",
        "[auto] probe engine=xray failed (timeout)",
        "[auto] probing engine=pow budget=45s lock=NL",
        "[auto] probe engine=pow ping=210ms verified exit=NL",
        "[auto] early exit: pow at 210ms is good enough",
        "[auto] probe engine=direct skipped: early exit on pow",
        "[auto] probe engine=tor skipped: early exit on pow",
        "[auto] winner=pow",
        "[auto] connected via pow",
    ):
        model.apply_log(line)
    return model


def test_auto_race_rows_queued_probing_done_skipped_failed_winner():
    model = _auto_model()
    rows = model.rows
    assert rows["engine:panel"].state == "skipped"
    assert "تنظیم نشده" in rows["engine:panel"].detail("fa")
    assert "not configured" in rows["engine:panel"].detail("en")
    assert rows["engine:ssh"].state == "skipped"
    assert "خروجی این کشور را ندارد" in rows["engine:ssh"].detail("fa")
    assert rows["engine:xray"].state == "failed"
    assert "مهلتش" in rows["engine:xray"].detail("fa")
    assert rows["engine:pow"].state == "winner"
    assert rows["engine:direct"].state == "skipped"
    assert "نیازی به سنجشش نشد" in rows["engine:direct"].detail("fa")
    assert model.lock == "NL" and model.winner == "pow"
    assert "هلند" in model.header("fa") or "NL" in model.header("fa")


def test_typed_auto_steps_and_echo_are_idempotent():
    model = ConnectStepsModel()
    model.apply_auto_step("xray", "pending")
    model.apply_auto_step("xray", "probing")
    model.apply_auto_step("xray", "done", 180, "DE")
    # ui.py also logs the echo; it must not downgrade the settled row.
    model.apply_log("[auto] xray done 180ms exit=DE")
    model.apply_auto_step("xray", "probing")
    row = model.rows["engine:xray"]
    assert row.state == "done" and "180ms" in row.detail("en")
    assert model.exit_country == "DE"


def test_memory_and_cached_paths():
    model = ConnectStepsModel()
    model.apply_log("[auto] fast reconnect via pow exit=NL (budget 20s)")
    assert model.rows["engine:pow"].state == "running"
    model.apply_log("[auto] fast reconnect pow failed (RuntimeError: x); "
                    "strike recorded; racing")
    assert model.rows["engine:pow"].state == "failed"
    model2 = ConnectStepsModel()
    model2.apply_log("[auto] cached winner=direct for this network")
    assert model2.rows["engine:direct"].state == "running"
    model2.apply_log("[auto] winner=direct (cached)")
    assert model2.rows["engine:direct"].state == "winner"


def test_manual_pow_phases_from_real_log_lines():
    model = ConnectStepsModel()
    model.apply_visual("connecting")
    for line in (
        "Key: validating saved WARP identity and MASQUE certificate",
        "Cert MASQUE certificate saved with the key",
        "Clean list empty. HTTP/2 scan is starting.",
        "Scan 1.2.3.4:443 trying",
        "Scan 1.2.3.4:443 timeout",
        "Scan 5.6.7.8:443 trying",
        "Saved clean HTTP/2 address 5.6.7.8:443",
        "MASQUE start via 5.6.7.8:443",
        "HTTP/3 started",
        "Psiphon region: user choice Netherlands (NL)",
        "Psiphon connected via FRONTED-MEEK",
        "Connected in nearby country Netherlands (NL)",
        "Exit IP 9.9.9.9 (NL)",
        "TUN verified: DNS 12 ms, HTTPS 90 ms, exit 9.9.9.9 (NL)",
    ):
        assert model.apply_log(line), line
    rows = model.rows
    assert rows["key"].state == "done"
    assert rows["scan"].state == "done"
    assert rows["clean_ip"].state == "done"
    assert rows["clean_ip"].detail("en") == "5.6.7.8:443"
    assert rows["masque"].state == "done"
    assert rows["psiphon"].state == "done"
    assert "Netherlands (NL)" in rows["psiphon"].detail("en")
    assert rows["exit"].state == "done" and model.exit_country == "NL"
    assert rows["tun"].state == "done"


def test_manual_xray_config_tries():
    model = ConnectStepsModel()
    model.apply_visual("connecting")
    model.apply_log("AUTO PICK: quick latency probe of 12 configs "
                    "(real request, 4s)")
    model.apply_log("CONFIG TRY 1/3 nl-1 SNI 1/2=example.com")
    model.apply_log("CONFIG FAIL nl-1 fakeSni=example.com: timeout")
    model.apply_log("CONFIG TRY 2/3 nl-2 SNI 1/1=example.org")
    model.apply_log("CONFIG WIN nl-2 fakeSni=example.org: ok")
    assert model.rows["autopick"].state == "running"
    assert model.rows["config"].state == "done"
    assert model.rows["config"].detail("en") == "nl-2"


def test_no_fake_steps_while_idle_and_summary_collapse():
    model = ConnectStepsModel()
    assert not model.apply_log("Accepted 1.1.1.1:443")
    assert not model.visible
    model = _auto_model()
    model.apply_visual("connected")
    assert model.rows["connected"].state == "done"
    # Queued engines were never probed once the winner connected.
    assert model.rows["engine:geph"].state == "skipped"
    summary_fa = model.summary("fa")
    assert "وصل شد" in summary_fa and "TIP PoW" in summary_fa
    assert "Connected" in model.summary("en")
    model.apply_visual("disconnected")
    assert not model.visible and not model.rows


def test_error_keeps_rows_and_marks_failure():
    model = ConnectStepsModel()
    model.apply_visual("connecting")
    model.apply_log("[auto] race order=xray>pow lock=any previous=- "
                    "probes=xray,pow")
    model.apply_log("[auto] failed: Auto: every engine probe failed")
    assert model.finished == "error"
    assert model.rows["connected"].state == "failed"
    assert "ناموفق" in model.summary("fa")


def test_ui_wiring_markers():
    assert "ConnectStepsCard" in UI
    assert "bridge.auto_step.emit(step)" in UI
    assert "bridge.log.connect(self._connect_steps_log)" in UI
    assert "card.apply_visual(state)" in UI
    assert "_position_connect_steps" in UI


def test_card_widget_renders_rows_and_collapses():
    try:
        from PySide6.QtWidgets import QApplication, QWidget
    except Exception:
        import pytest
        pytest.skip("PySide6 unavailable")
    app = QApplication.instance() or QApplication([])
    from uac_desktop.connect_steps import ConnectStepsCard
    host = QWidget()
    host.resize(1280, 860)
    card = ConnectStepsCard(host, language="fa")
    card.apply_visual("connecting")
    card.apply_log("[auto] race order=xray>pow lock=NL previous=- "
                   "probes=xray,pow")
    card.apply_auto_step("xray", "probing")
    host.show()
    app.processEvents()
    assert card.isVisible()
    assert card.title_label.text()
    assert len(card._row_widgets) == 2
    card.apply_log("[auto] winner=pow")
    card.apply_visual("connected")
    app.processEvents()
    card._set_collapsed(True)
    assert not card.scroll.isVisible()
    assert "وصل شد" in card.title_label.text()
    card.set_language("en")
    assert "Connected" in card.title_label.text()
    host.close()
