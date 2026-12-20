"""Contract tests for the approved preview Android design (3.0.26,
preview approved 2026-12-20, implemented after Armin device report).

Visual layer only: tokens, raised disc, round buttons, FA/EN, and the
behaviours that must survive (cancel while connecting, engine switch,
engine grid, four tabs, floating nav).
"""
import pathlib
import unittest

MAIN = (pathlib.Path(__file__).resolve().parent.parent / "lib" / "main.dart").read_text()


class PremiumDesignContract(unittest.TestCase):
    def test_light_and_dark_tokens(self):
        for token in ("0xFFF7FAFF", "0xFFEAF1FF", "0xFFE3ECFF",
                      "0xFF0D1530", "0xFF0A0F24", "0xFF120B2E",
                      "alpha: 0.72", "alpha: 0.06"):
            self.assertIn(token, MAIN)

    def test_raised_disc_state_gradients(self):
        # Fixed blue preview disc in every state; only halo recolours.
        for token in ("0xFF7DD3FC", "0xFF2563EB", "0xFF1E3A8A",
                      "_discTitle", "_discSubtitle", "وصل شو"):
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
        for token in ("engine-grid", "power-disc", "disc-sheen",
                      "_connectChecklist", "_enginesCard", "_magicCard",
                      "_countryLockCard", "_homeLogCard", "_locationCard",
                      "_trafficRow", "_navBar", "DoublePeakPainter",
                      "BackdropFilter"):
            self.assertIn(token, MAIN)

    def test_state_halo_three_states(self):
        # Armin 2026-12-20: disconnected clean calm red halo,
        # connecting spinning amber, connected luminous green slow
        # pulse; light and dark.
        self.assertIn("ValueKey('state-halo')", MAIN)
        self.assertIn("connected ? tk.green : (busy ? tk.amber : tk.red)", MAIN)
        self.assertIn("0xFFFF3344", MAIN)  # clean red
        self.assertIn("0xFFF59E0B", MAIN)  # amber
        self.assertIn("scale: connected ? 1 + 0.04 * _breathe.value : 1.0", MAIN)
        # Spinning particle halo only while connecting.
        self.assertIn("if (busy)\n                CustomPaint(", MAIN)
        # Expanding pulse rings only once connected.
        self.assertIn("if (connected)\n                for (final phase", MAIN)
        # Preview halo ring: 10px ring at 16% + soft coloured glow.
        self.assertIn("alpha: 0.32), width: 10", MAIN)
        self.assertIn("blurRadius: 42", MAIN)

    def test_brand_header_tipfree_vivid(self):
        # Armin 2026-12-20: TipFree under TipsTopNetwork must be
        # clear, vivid and brand-level, not cramped or dull.
        self.assertIn("ValueKey('brand-header')", MAIN)
        self.assertIn("ValueKey('brand-subheader')", MAIN)
        self.assertIn("text: 'TipsTop'", MAIN)
        self.assertIn("text: 'Network'", MAIN)
        # Preview TipFree pill: orange -> rose gradient, one row.
        self.assertIn("0xFFFB923C", MAIN)
        self.assertIn("0xFFF43F5E", MAIN)
        self.assertNotIn("'AUTO ENGINE'", MAIN)

    def test_no_icon_font(self):
        self.assertNotIn("fontFamily: 'MaterialIcons'", MAIN)


if __name__ == "__main__":
    unittest.main()
