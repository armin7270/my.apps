"""Contract tests for the approved Stitch-based Android design
(3.0.34, preview approved by Armin 2026-12-21).

Visual layer only: preview tokens, raised disc + three-state halo,
single-row brand header, five-tab nav, FA/EN, and the behaviours
that must survive (cancel while connecting, diagnostic report).
"""
import pathlib
import unittest

MAIN = (pathlib.Path(__file__).resolve().parent.parent / "lib" / "main.dart").read_text()


class PremiumDesignContract(unittest.TestCase):
    def test_light_and_dark_tokens(self):
        for token in ("0xFFF6F8FB", "0xFF0E2A5C", "0xFF0A1F44",
                      "0xFF2196F3", "0xFFFF8A1E"):
            self.assertIn(token, MAIN)

    def test_raised_disc_state_gradients(self):
        for token in ("0xFFBDE6FF", "0xFF7FC4FF", "0xFF2F7FE0",
                      "0xFF174A9E", "Icons.power_settings_new"):
            self.assertIn(token, MAIN)

    def test_round_lang_and_theme_buttons(self):
        self.assertIn("_roundDeco", MAIN)
        self.assertIn("0xFF42A5F5", MAIN)
        self.assertIn("0xFF1976D2", MAIN)
        self.assertIn("_circleLabel(widget.fa ? 'EN' : 'فا'", MAIN)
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
                      "گزارش تشخیصی برای آنا"):
            self.assertIn(token, MAIN)

    def test_state_halo_three_states(self):
        self.assertIn("ValueKey('state-halo')", MAIN)
        self.assertIn("0xFFFF3344", MAIN)
        self.assertIn("0xFFF59E0B", MAIN)
        self.assertIn("0xFF22C55E", MAIN)
        self.assertIn("0xFF16A34A", MAIN)

    def test_brand_header_tipfree_vivid(self):
        self.assertIn("ValueKey('brand-header')", MAIN)
        self.assertIn("ValueKey('brand-subheader')", MAIN)
        self.assertIn("'TipsTop'", MAIN)
        self.assertIn("'Network'", MAIN)
        self.assertIn("0xFFFFA040", MAIN)
        self.assertIn("0xFFF57C00", MAIN)
        self.assertNotIn("'AUTO ENGINE'", MAIN)

    def test_no_icon_font(self):
        self.assertNotIn("fontFamily: 'MaterialIcons'", MAIN)


if __name__ == "__main__":
    unittest.main()
