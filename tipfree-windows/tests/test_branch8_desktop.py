"""Branch 8: desktop completeness — log rotation, safe report,
traffic counters, running apps, session summary, tile audit."""
import io
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from tipfree_windows import output as output_mod, system
from tipfree_windows.state import (LogBuffer, SessionSummary,
                                   load_last_session, save_last_session)

ROOT = Path(__file__).resolve().parent.parent


def test_log_rotation_keeps_one_generation(tmp_path):
    log = LogBuffer(tmp_path / "app.log", capacity=100, max_bytes=300)
    for i in range(30):
        log.add(f"line {i} " + "x" * 20)
    assert (tmp_path / "app.log").stat().st_size <= 300 + 80
    rotated = tmp_path / "app.log.1"
    assert rotated.exists()
    assert "line 29" in (tmp_path / "app.log").read_text(encoding="utf-8")


def test_redact_strips_secrets_and_paths():
    raw = ("token=abc123 password: hunter2 Bearer xyz.123 "
           "ghp_1234567890abcdefghij "
           "uuid 123e4567-e89b-12d3-a456-426614174000 "
           r"C:\Users\armin\file /home/armin/file")
    out = system.redact(raw)
    for secret in ("abc123", "hunter2", "xyz.123",
                   "1234567890abcdefghij", "123e4567", "armin"):
        assert secret not in out, secret
    assert "<redacted>" in out


def test_safe_report_has_no_secret(tmp_path, monkeypatch):
    monkeypatch.setenv("TIPFREE_DATA_DIR", str(tmp_path))
    report = system.safe_report(
        log_tail="started token=should-not-appear",
        session={"engine": "tor", "exit_country": "DE",
                 "exit_ip": "185.220.1.1", "duration_s": 42})
    assert "should-not-appear" not in report
    assert "install_type:" in report
    assert "pending_update:" in report
    assert "engine=tor" in report


def test_traffic_counters_config_loopback_only():
    req = output_mod.OutputRequest(upstream_socks_port=19090,
                                   stats_port=19091,
                                   stats_secret="s3cret-session")
    config = output_mod.build_singbox_config(req)
    clash = config["experimental"]["clash_api"]
    assert clash["external_controller"] == "127.0.0.1:19091"
    assert output_mod.validate_config(config) == []
    # Non-loopback controller is rejected by structural validation.
    config["experimental"]["clash_api"]["external_controller"] = \
        "0.0.0.0:19091"
    assert any("loopback" in e
               for e in output_mod.validate_config(config))
    # Dry-run builds carry no secret.
    plain = output_mod.build_singbox_config(
        output_mod.OutputRequest(upstream_socks_port=19090))
    assert "clash_api" not in plain.get("experimental", {})
    assert plain["experimental"]["cache_file"]["enabled"] is True


def test_traffic_totals_reads_clash_api():
    manager = output_mod.OutputManager.__new__(output_mod.OutputManager)
    manager._proc = type("P", (), {"poll": lambda self: None})()
    manager._stats_port = 19091
    manager._stats_secret = "s3cret-session"
    seen = {}

    class Resp(io.BytesIO):
        def __enter__(self):
            return self

        def __exit__(self, *exc):
            self.close()

    def opener(req, timeout=0):
        seen["url"] = req.full_url
        seen["auth"] = req.headers.get("Authorization")
        return Resp(json.dumps({"downloadTotal": 12345,
                                "uploadTotal": 678}).encode())

    assert manager.traffic_totals(opener=opener) == (12345, 678)
    assert seen["url"].startswith("http://127.0.0.1:19091/")
    assert seen["auth"] == "Bearer s3cret-session"
    # Failure is None (unknown), never a fabricated zero.
    def boom(req, timeout=0):
        raise OSError("down")
    assert manager.traffic_totals(opener=boom) is None


def test_running_process_names_shape():
    names = system.running_process_names()
    assert isinstance(names, list)
    assert all(isinstance(n, str) and n for n in names)
    assert names == sorted(names, key=str.lower)


def test_last_session_roundtrip(tmp_path):
    summary = SessionSummary(engine="pow", exit_country="DE",
                             exit_ip="185.220.1.1", ping_ms=84,
                             download_bytes=1000, upload_bytes=200,
                             started_at=1000.0, ended_at=1060.0,
                             attempts=2)
    assert summary.duration_s == 60.0
    dest = tmp_path / "last-session.json"
    save_last_session(summary, dest)
    loaded = load_last_session(dest)
    assert loaded["engine"] == "pow" and loaded["duration_s"] == 60.0
    assert load_last_session(tmp_path / "missing.json") is None


def test_preview_tiles_present_in_ui_source():
    """Every Stitch-frame tile has a real UI home (branch 8 audit,
    updated for the exact-Stitch layout 3.2.11)."""
    ui = (ROOT / "tipfree_windows" / "ui.py").read_text(encoding="utf-8")
    i18n = (ROOT / "tipfree_windows" / "i18n.py").read_text(encoding="utf-8")
    for key in ("country_lock_pill", "ping_title", "traffic_down",
                "mode_tun", "kill_title", "apps_title", "iran_title",
                "gateway_title", "update_title", "running_apps_title",
                "helpers_direct_title", "routing_title", "domains_title",
                "ips_title", "summary_title", "auto_connect",
                "start_windows", "close_behavior", "dns_title",
                "tun_filters", "proxy_port", "backup_title",
                "engine_settings_title", "wizard_title", "diag_title",
                "about_title", "data_folder"):
        assert key in i18n, key
        assert key in ui, key
    # Gateway ARP limitation stays explicit, never faked.
    gateway = (ROOT / "tipfree_windows" / "gateway.py").read_text(
        encoding="utf-8")
    assert "arp_auto_gateway" in gateway and "Npcap" in gateway
    # Wizard is the complete five-step assistant.
    for step in ("wizard_step_engine", "wizard_step_mode",
                 "wizard_step_lang", "wizard_step_safety",
                 "wizard_step_finish"):
        assert step in ui, step
