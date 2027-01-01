"""Idea 1: one-tap problem report — masking is mandatory."""

from tipfree_windows import report, system

SECRETS = [
    "hunter2pass",
    "tok_live_abcdef123456",
    "Bearer abcDEF123456._-xyz",
    "vless://11111111-2222-3333-4444-555555555555@de.example.com:443"
    "?security=tls#Germany",
    "trojan://s3cr3tpass@nl.example.com:443#NL",
    "ss://YWVzLTI1Ni1nY206cGFzc3dvcmQ=@1.2.3.4:8388#x",
    "https://panel.example.com/sub/abcdef1234567890abcdef",
    "https://x.example.com/get?token=abcdef123456&v=1",
    "11111111-2222-3333-4444-555555555555",
    "user.name+tag@example.com",
    "09123456789",
    "+98 912 345 6789",
    "185.220.10.5",
    "ghp_abcdefghijklmnopqrstuvwxyz0123456789",
]


def test_mask_removes_every_secret():
    log = "\n".join(
        [f"password={SECRETS[0]}", f"token: {SECRETS[1]}"]
        + [f"line {i}: {s}" for i, s in enumerate(SECRETS[2:], 2)])
    out = report.mask_secrets(log)
    for secret in SECRETS:
        # Bearer keeps its label; the credential part must be gone.
        needle = secret.split(" ", 1)[-1] if " " in secret else secret
        assert needle not in out, secret
    assert "***" in out


def test_mask_keeps_protocol_and_private_ip():
    out = report.mask_secrets(
        "vless://u@h:443#Germany via 192.168.1.1 gw 10.0.0.1")
    assert out.startswith("vless://***")
    assert "192.168.1.1" in out and "10.0.0.1" in out


def test_report_fixed_format_and_masked():
    log = "\n".join(["start ok", f"password={SECRETS[0]}",
                     f"cfg {SECRETS[3]}", "exit 185.220.10.5"])
    text = report.build_report(log, status="قطع", network="Wi-Fi")
    assert text.startswith("TipsTopNetwork — گزارش مشکل")
    assert "اپ: TipFree ویندوز" in text
    assert "نسخه: 3.2." in text
    assert "وضعیت: قطع" in text
    assert text.rstrip().endswith("--- پایان گزارش ---")
    for secret in (SECRETS[0], "11111111-2222", "185.220.10.5",
                   "de.example.com"):
        assert secret not in text


def test_report_caps_log_at_300_lines():
    log = "\n".join(f"line-{i}" for i in range(500))
    text = report.build_report(log)
    assert "line-499" in text and "line-200" in text
    assert "line-199" not in text


def test_report_empty_log_is_explicit():
    assert "لاگی ثبت نشده" in report.build_report("")
    assert "No log recorded" in report.build_report("  \n ", lang="en")


def test_mask_keeps_labelled_exit_ip_only():
    out = report.mask_secrets(
        "exit_ip: 9.9.9.9\nexit_ip=185.220.10.5 user ip 8.8.8.8")
    assert "exit_ip: 9.9.9.9" in out
    assert "exit_ip=185.220.10.5" in out
    assert "8.8.8.8" not in out


def test_system_redact_uses_same_masking():
    out = system.redact("token=abc123 mail a@b.com ip 8.8.8.8")
    assert "abc123" not in out and "a@b.com" not in out
    assert "8.8.8.8" not in out
