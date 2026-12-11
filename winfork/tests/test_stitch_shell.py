"""Stitch 2.7.0 Windows shell markers (synthetic, no Qt)."""
import pathlib

ROOT = pathlib.Path(__file__).resolve().parents[1]
UI = (ROOT / "uac_desktop" / "ui.py").read_text(encoding="utf-8")
LOG = (ROOT / "uac_desktop" / "log_panel.py").read_text(encoding="utf-8")


def test_bottom_pill_nav_entries():
    for fa, en in (("اتصال", "Connect"), ("کانفیگ‌ها", "Configs"),
                   ("گزارش زنده", "Live Logs"), ("تنظیمات", "Settings"),
                   ("پشتیبانی", "Support")):
        assert fa in UI and en in UI
    assert "bottomNavButton" in UI and "_stitch_shell" in UI


def test_engine_rail_stitch_order():
    assert 'order = ("auto", "pow", "tor", "xray", "direct", "geph", "panel", "ssh")' in UI


def test_home_stitch_anatomy():
    for needle in ("قفل کشور", "اسکن آی‌پی تمیز", "تست سرعت", "تنظیمات سریع",
                   "وصل نیست", "برای وصل شدن، دکمه رو بزن", "AUTO ENGINE",
                   "waveDivider", "selectedRow"):
        assert needle in UI, needle


def test_live_logs_labelled_actions():
    for needle in ("گزارش زنده سیستم", "کپی همه", "ذخیره فایل",
                   "اشتراک‌گذاری", "پاک کردن", 'action="copy"'):
        assert needle in LOG, needle


def test_selected_row_refreshes_on_language_switch():
    # _set_state is Xray-only; _apply_language must refresh the row too,
    # or PoW/Direct keep the previous language's selected-engine text.
    apply_language = UI.split("def _apply_language", 1)[1].split("\n    def ", 1)[0]
    assert "_refresh_selected_row()" in apply_language


def test_no_999px_pill_radius():
    # Qt renders radius > half height as square corners.
    assert "border-radius: 999px" not in UI
    assert "border-radius: 999px" not in LOG
