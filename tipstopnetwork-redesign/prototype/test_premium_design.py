"""Contract tests for the approved premium Android design (2026-12-19).

Visual layer only: tokens, raised disc, round buttons, FA/EN, and the
behaviours that must survive (cancel while connecting, engine switch,
rail, four tabs, floating nav).
"""
import pathlib
import unittest

MAIN = (pathlib.Path(__file__).resolve().parent.parent / "lib" / "main.dart").read_text()


class PremiumDesignContract(unittest.TestCase):
    def test_light_and_dark_tokens(self):
        for token in ("0xFFF4F7FB", "0xFFE7EFF8", "0xFF0A1F44", "0xFF071733",
                      "alpha: 0.84", "alpha: 0.64"):
            self.assertIn(token, MAIN)

    def test_raised_disc_state_gradients(self):
        for token in ("0xFFB7E0FF", "0xFF7FC4FF", "0xFF2F7FE0", "0xFF174A9E",
                      "0xFFFFE7B8", "0xFFF5B544", "0xFFD97706",
                      "0xFF9BF3BC", "0xFF2FCB6B", "0xFF128A43", "tk.orange"):
            self.assertIn(token, MAIN)

    def test_round_lang_and_theme_buttons(self):
        self.assertIn("_roundDeco", MAIN)
        self.assertIn("0xFF2FA5F8", MAIN)
        self.assertIn("0xFF1773C9", MAIN)
        self.assertIn("_circleLabel(widget.fa ? 'EN' : 'فا'", MAIN)
        self.assertIn("Icons.light_mode", MAIN)
        self.assertIn("Icons.dark_mode", MAIN)
        self.assertIn("onThemeModeChanged", MAIN)

    def test_fa_en_and_cancel_survive(self):
        self.assertIn("لغو اتصال", MAIN)
        self.assertIn("'Cancel'", MAIN)
        self.assertIn("connect cancelled by user", MAIN)

    def test_structure_survives(self):
        for token in ("engine-rail-top", "power-disc", "disc-sheen",
                      "_liveStepsCard", "_locationCard", "_trafficRow",
                      "_tiles", "_navBar", "DoublePeakPainter"):
            self.assertIn(token, MAIN)

    def test_state_halo_three_states(self):
        # Armin 2026-12-20: disconnected clean calm red halo,
        # connecting spinning amber, connected luminous green slow
        # pulse; light and dark.
        self.assertIn("ValueKey('state-halo')", MAIN)
        self.assertIn("connected ? tk.green : (busy ? tk.amber : tk.red)", MAIN)
        self.assertIn("0xFFFF3344", MAIN)  # clean red
        self.assertIn("0xFFF59E0B", MAIN)  # amber
        self.assertIn("scale: connected ? 1 + 0.05 * _breathe.value : 1.0", MAIN)
        # Spinning particle halo only while connecting.
        self.assertIn("if (busy)\n                CustomPaint(", MAIN)
        # Expanding pulse rings only once connected.
        self.assertIn("if (connected)\n                for (final phase", MAIN)
        # Halo alpha differs for light vs dark so it shows in both.
        self.assertIn("alpha: tk.dark ? 0.30 : 0.36", MAIN)

    def test_brand_header_tipfree_vivid(self):
        # Armin 2026-12-20: TipFree under TipsTopNetwork must be
        # clear, vivid and brand-level, not cramped or dull.
        self.assertIn("ValueKey('brand-header')", MAIN)
        self.assertIn("ValueKey('brand-subheader')", MAIN)
        self.assertIn("text: 'TipsTop'", MAIN)
        self.assertIn("text: 'Network'", MAIN)
        self.assertIn("fontSize: 13.5", MAIN)
        self.assertIn("color: tk.cyan", MAIN)
        self.assertNotIn("'AUTO ENGINE'", MAIN)

    def test_no_icon_font(self):
        self.assertNotIn("fontFamily: 'MaterialIcons'", MAIN)


if __name__ == "__main__":
    unittest.main()
