"""Contract tests for the TipPro-like premium Android design
(3.0.44, preview approved by Armin 2026-12-26 Tehran).

Deep-navy dark (#0A1F44 -> #071633) and clean light/white
(#F6F8FB -> #E8F1FC) tokens, centred connect disc with timer
inside, one symmetric halo with orange/amber/green state ring
(#FF8A1E disconnected / #F59E0B connecting / #22C55E connected),
logo + TipFree header, floating pill nav, FA/EN, and behaviours
that must survive (cancel while connecting, diagnostic report).
"""
import pathlib
import unittest

MAIN = (pathlib.Path(__file__).resolve().parent.parent / "lib" / "main.dart").read_text()


class PremiumDesignContract(unittest.TestCase):
    def test_light_and_dark_tokens(self):
        # Dark: bg gradient, surface / elevated / variant, text,
        # muted, brand + cyan + ice accents, state colours.
        # Light: bg gradient, variant / elevated surfaces, navy
        # text, muted, darker green. Primary pair both modes.
        # Aurora design (approved 2026-12-30): polar-night dark,
        # aurora-dawn light, green/cyan/violet ribbons.
        for token in ("0xFF050B1A", "0xFF0A1E38", "0xFF0C2340",
                      "0xFF123058", "0xFF163A5E", "0xFFEEF6FF",
                      "0xFF9DB4D0", "0xFF2196F3", "0xFF22D3EE",
                      "0xFFC9EFFF", "0xFF2EE6A8", "0xFFF59E0B",
                      "0xFFFF8A1E", "0xFFF472B6", "0xFFA394FF",
                      "0xFFE8F4FF", "0xFFEEFBF4", "0xFFDFF6EC",
                      "0xFFE9FFF4", "0xFF5B718C", "0xFF07976A",
                      "0xFF0284C7", "0xFF38BDF8", "0xFFD9F2E6",
                      "0xFF0B2A4A"):
            self.assertIn(token, MAIN)

    def test_raised_disc_state_gradients(self):
        for token in ("0xFF2EE6A8", "0xFF22D3EE", "0xFF8B7CF6",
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
        # _connectChecklist became the compact _liveStepBox (the
        # only live-step surface on home, key 'connect-checklist');
        # frosted-glass BackdropFilter became solid surfaces with
        # the layered cardShadow. Everything else survives as-is.
        for token in ("power-disc", "_liveStepBox",
                      "ValueKey('connect-checklist')", "_enginesTab",
                      "_configsTab", "_magicCard", "_countryLockCard",
                      "_navBar", "DoublePeakPainter", "cardShadow",
                      "گزارش تشخیصی برای آنا", "_statePills",
                      "_openQrScanner", "_openXrayProfiles",
                      "_pickSplitApps", "_speedResultCard"):
            self.assertIn(token, MAIN)

    def test_state_halo_three_states(self):
        # State ring law: disconnected orange, connecting/paused
        # amber, connected green — same in light and dark.
        self.assertIn("ValueKey('state-halo')", MAIN)
        self.assertIn("_haloColor", MAIN)
        self.assertIn("0xFFFF8A1E", MAIN)  # ringOrange, disconnected
        self.assertIn("0xFFF59E0B", MAIN)  # amber, connecting
        self.assertIn("0xFF22C55E", MAIN)  # green, connected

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
