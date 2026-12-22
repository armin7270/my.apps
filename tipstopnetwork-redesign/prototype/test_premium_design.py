"""Contract tests for the EXACT Stitch Android design (3.0.36,
exact preview approved by Armin 2026-12-21 23:50 Tehran).

Stitch output exactly: raw design-system tokens, 160 disc with
timer inside, three-state halo (#E53935/#FF8A1E/#10B981), logo +
TipFree header (no wordmark text, no orange chip), five-tab nav,
FA/EN, and behaviours that must survive (cancel while
connecting, diagnostic report).
"""
import pathlib
import unittest

MAIN = (pathlib.Path(__file__).resolve().parent.parent / "lib" / "main.dart").read_text()


class PremiumDesignContract(unittest.TestCase):
    def test_light_and_dark_tokens(self):
        for token in ("0xFFF6F8FB", "0xFF0A1F44", "0xFF163468",
                      "0xFFE9F0FA", "0xFF1E427E", "0xFFC7D6EA",
                      "0xFF2C5496", "0xFF1565C0", "0xFF63B0FF",
                      "0xFFD1E4FF", "0xFF00497D", "0xFF2196F3",
                      "0xFFFF8A1E", "0xFF1668C4", "0xFF0D47A1"):
            self.assertIn(token, MAIN)

    def test_raised_disc_state_gradients(self):
        for token in ("0xFF7FC4FF", "0xFF2F7FE0", "0xFF174A9E",
                      "Icons.power_settings_new", "connect-timer",
                      "00:00:00"):
            self.assertIn(token, MAIN)
        self.assertNotIn("0xFFBDE6FF", MAIN)

    def test_round_lang_and_theme_buttons(self):
        self.assertIn("_circleLabel(widget.fa ? 'EN' : 'FA'", MAIN)
        self.assertIn("Icons.light_mode", MAIN)
        self.assertIn("Icons.dark_mode", MAIN)
        self.assertIn("onThemeModeChanged", MAIN)

    def test_fa_en_and_cancel_survive(self):
        self.assertIn("لغو اتصال", MAIN)
        self.assertIn("'Cancel'", MAIN)
        self.assertIn("connect cancelled by user", MAIN)

    def test_structure_survives(self):
        for token in ("power-disc", "_connectChecklist", "_enginesTab",
                      "_configsTab", "_magicCard", "_countryLockCard",
                      "_navBar", "DoublePeakPainter", "BackdropFilter",
                      "گزارش تشخیصی برای آنا", "_statePills",
                      "_openQrScanner", "_openXrayProfiles",
                      "_pickSplitApps", "_speedResultCard"):
            self.assertIn(token, MAIN)

    def test_state_halo_three_states(self):
        self.assertIn("ValueKey('state-halo')", MAIN)
        self.assertIn("0xFFE53935", MAIN)
        self.assertIn("0xFFFF8A1E", MAIN)
        self.assertIn("0xFF10B981", MAIN)

    def test_brand_header_exact_stitch(self):
        self.assertIn("ValueKey('brand-header')", MAIN)
        self.assertIn("ValueKey('brand-title')", MAIN)
        self.assertIn("'TipFree'", MAIN)
        self.assertNotIn("brand-subheader", MAIN)
        self.assertNotIn("'AUTO ENGINE'", MAIN)
        self.assertNotIn("country-all-button", MAIN)

    def test_no_icon_font(self):
        self.assertNotIn("fontFamily: 'MaterialIcons'", MAIN)

    def test_no_upstream_name_customer_facing(self):
        self.assertNotIn("UAC", MAIN)


if __name__ == "__main__":
    unittest.main()
