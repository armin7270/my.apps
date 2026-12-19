"""Premium light/minimal theme (Armin-approved preview 2026-12-19).

Light is the default hero; a saved user theme always wins. Fonts and
line icons ship inside the package; disc/toggle/sparkline are real
QPainter widgets, never decorative fakes.
"""
import os
import sys
from pathlib import Path

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import pytest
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
    assert light["bg"] == "#F4F7FB" and light["text"] == "#0E1A2B"
    assert light["muted"] == "#5B718C" and light["connected"] == "#16A34A"
    assert dark["bg"] == "#0A1F44" and dark["text"] == "#E8EEF7"
    assert dark["connected"] == "#22C55E"
    for name in ("light", "dark"):
        qss = theme.stylesheet(name, "fa")
        assert "Vazirmatn" in qss and "border-radius: 20px" in qss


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
    assert toggle.isChecked() and toggle.width() == 50
    toggle.click()
    assert not toggle.isChecked()
    spark = Sparkline()
    spark.push(84)
    spark.push(90)
    assert spark._values == [84.0, 90.0]
    assert not icons.line_icon("power", "#FFFFFF", 19).isNull()
    assert not icons.dot_icon("#2196F3", 10).isNull()
