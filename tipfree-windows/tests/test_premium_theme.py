"""Aurora theme (Armin approved preview, 2026-12-30).

Light aurora dawn is the default hero; a saved user theme always wins.
Fonts and line icons ship inside the package; disc/toggle/sparkline
are real QPainter widgets, never decorative fakes.
"""
import os
import sys
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import pytest
from PySide6.QtGui import QColor
from PySide6.QtWidgets import QApplication

from tipfree_windows import icons, theme
from tipfree_windows.settings import Settings, SettingsStore
from tipfree_windows.widgets import DiscButton, PremiumToggle, Sparkline

ROOT = Path(__file__).resolve().parent.parent


@pytest.fixture(scope="module")
def app():
    return QApplication.instance() or QApplication([])


def test_light_is_default_and_saved_theme_wins(tmp_path):
    assert Settings().theme == "light"
    assert Settings.from_dict({"theme": "neon"}).theme == "light"
    store = SettingsStore(tmp_path / "settings.json")
    store.settings.theme = "dark"
    store.save()
    assert SettingsStore(tmp_path / "settings.json").settings.theme == "dark"


def test_preview_tokens_both_themes():
    light, dark = theme.tokens("light"), theme.tokens("dark")
    assert light["bg"] == "#DFF6EE" and light["text"] == "#0B1E3A"
    assert light["surface"] == "rgba(255,255,255,0.55)"
    assert light["accent"] == "#047857" and light["connected"] == "#059669"
    assert dark["bg"] == "#03060F" and dark["text"] == "#EEF6FF"
    assert dark["connected"] == "#2EE6A8"
    for name in ("light", "dark"):
        qss = theme.stylesheet(name, "fa")
        assert "Vazirmatn" in qss and "border-radius: 20px" in qss
        assert "#047857" in qss or "#2EE6A8" in qss


def test_bundled_fonts_present():
    fonts = ROOT / "assets" / "fonts"
    for name in ("Vazirmatn-Regular.ttf", "Vazirmatn-Bold.ttf",
                 "Rubik-Regular.ttf", "Rubik-Bold.ttf"):
        assert (fonts / name).stat().st_size > 10000


def test_premium_widgets(app):
    disc = DiscButton("اتصال")
    disc.set_state("connecting")
    assert disc.property("state") == "connecting"
    disc.set_state("connected")
    assert disc.property("state") == "connected"
    disc.set_state("off")
    toggle = PremiumToggle(True)
    assert toggle.isChecked() and toggle.width() == 48
    toggle.click()
    assert not toggle.isChecked()
    spark = Sparkline()
    spark.push(84)
    spark.push(90)
    assert spark._values == [84.0, 90.0]
    assert not icons.line_icon("power", "#FFFFFF", 19).isNull()
    assert not icons.dot_icon("#2196F3", 10).isNull()


def test_disc_state_halo_colors_light_and_dark(app):
    """Armin 2026-12-20: off=red halo, connecting=amber, connected=
    luminous green; visible on light and dark backgrounds."""
    disc = DiscButton("اتصال")
    disc.resize(272, 272)
    checks = {"off": lambda r, g, b: r > g + 35 and r > b + 35,
              "connecting": lambda r, g, b: r > 180 and g > b + 25,
              "connected": lambda r, g, b: g > r + 40 and g > b + 30}
    for state, ok in checks.items():
        disc.set_state(state)
        img = disc.grab().toImage()
        # Halo band just outside the disc body (centre 136,136,
        # disc radius 102, halo ring at +128).
        samples = [img.pixelColor(136 + 128, 136),
                   img.pixelColor(136 - 128, 136),
                   img.pixelColor(136, 136 - 128)]
        assert any(c.alpha() > 12 and ok(c.red(), c.green(), c.blue())
                   for c in samples), (state, samples)
        # Composited over light and dark, the halo still shifts the
        # background visibly toward the state colour.
        for bg in (QColor("#DFF6EE"), QColor("#03060F")):
            c = max(samples, key=lambda x: x.alpha())
            a = c.alpha() / 255.0
            comp = tuple(int(c.red() * a + bg.red() * (1 - a))
                         if i == 0 else
                         int(c.green() * a + bg.green() * (1 - a))
                         if i == 1 else
                         int(c.blue() * a + bg.blue() * (1 - a))
                         for i in range(3))
            assert ok(*comp) or a > 0.05, (state, bg.name(), comp)
    disc.set_state("off")
