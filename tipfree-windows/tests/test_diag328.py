"""3.2.10: diagnostic report for Ana — content, masking, copy+save."""
import os

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from tipfree_windows import system
from tipfree_windows.state import LogBuffer

SECRETS = [
    "vless://11111111-2222-3333-4444-555555555555@1.2.3.4:443?security=reality#x",
    "https://sub.example.com/path?token=supersecrettokenvalue123",
    "my-password-123",
    "ghp_1234567890abcdefghijklmnopqrstuv",
    "reality-public-key-value",
]


def _report(tmp_path, monkeypatch):
    monkeypatch.setenv("APPDATA", str(tmp_path))
    log = LogBuffer(file=tmp_path / "log.txt")
    log.add("connect attempt engine=pow mode=tun")
    log.add("connect error: [WinError 10060] timed out "
            + SECRETS[0], "ERROR")
    return system.ana_report(
        settings={"engine": "pow", "kill_switch": True,
                  "connection_mode": "tun", "country": "US",
                  "country_lock": True, "bypass_apps": ["a.exe"]},
        engine_settings={"xray": {
            "config_link": SECRETS[0],
            "subscription_url": SECRETS[1],
            "reality_public_key": SECRETS[4],
            "profiles": [{"protocol": "vless", "uri": SECRETS[0]},
                         {"protocol": "trojan", "password": SECRETS[2]}],
            "verified_configs": [{"protocol": "vless"}]},
            "tor": {"custom_bridges": ["bridge secret line"]}},
        state={"phase": "error", "engine": "pow", "step": "traffic",
               "done_steps": ["scan", "engine"],
               "summary": {"exit_country": "US", "exit_ip": "9.9.9.9",
                           "ping_ms": 321, "attempts": 2,
                           "started_at": 1700000000,
                           "last_error": "[WinError 10060] timed out"}},
        session=None, log_lines=list(log.lines), now=1700000100)


def test_ana_report_has_everything_and_no_secrets(tmp_path, monkeypatch):
    report = _report(tmp_path, monkeypatch)
    for needle in ("TipFree Windows 3.2.10 code 35", "sing-box",
                   "[device]", "os:", "phase: error", "step: traffic",
                   "exit_country: US", "exit_ip: 9.9.9.9",
                   "ping_ms: 321", "error_code: 10060",
                   "error_text:", "xray: 4 config(s)",
                   "vless×3", "trojan×1", "subscription=set (masked)",
                   "[settings: secrets masked]", "kill_switch",
                   "[self-test]", "result:",
                   "[last actions: exact timestamps]",
                   "connect attempt engine=pow"):
        assert needle in report, needle
    for secret in SECRETS + ["supersecrettokenvalue123",
                             "11111111-2222", "bridge secret"]:
        assert secret not in report, secret


def test_save_ana_report_writes_file(tmp_path):
    dest = system.save_ana_report("hello report", folder=tmp_path,
                                  now=1700000100)
    assert dest.exists() and dest.suffix == ".txt"
    assert dest.read_text(encoding="utf-8") == "hello report"
    assert "TipFree-diagnostic-" in dest.name


def test_log_lines_carry_exact_date(tmp_path):
    log = LogBuffer(file=tmp_path / "log.txt")
    line = log.add("hello")
    # [YYYY-MM-DD HH:MM:SS] [INFO] hello
    assert line[5] == "-" and line[8] == "-" and line[11] == " "
