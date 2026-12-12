"""Android UI skill tokens applied to Windows (synthetic, no Qt)."""
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from uac_desktop import theme  # noqa: E402
from uac_desktop import desktop_layout as layout  # noqa: E402
from uac_desktop import __version__  # noqa: E402


def test_version_bumped():
    assert __version__ == "2.7.10"


def test_dark_tokens_exact():
    d = theme.ORBITAL_DARK
    assert d["background"] == "#0B1220" and d["surface"] == "rgba(24,38,64,0.86)"  # dark glass, never flat white (2.7.4)
    assert d["accent"] == "#2196F3" and d["success"] == "#22C55E"
    assert d["warning"] == "#F59E0B" and d["danger"] == "#FF3344"
    assert d["text"] == "#E8EEF7" and d["muted"] == "#8CA3BF"
    assert d["border"] == "rgba(99,176,255,0.24)"


def test_light_tokens_exact():
    light = theme.ORBITAL_LIGHT
    assert light["background"] == "#E9F1FB" and light["surface"] == "rgba(255,255,255,0.78)"  # light glass over brand gradient
    assert light["accent"] == "#2196F3" and light["success"] == "#16A34A"
    assert light["warning"] == "#F59E0B" and light["danger"] == "#FF3344"
    assert light["text"] == "#0E1A2B" and light["muted"] == "#575F6A"
    assert light["border"] == "rgba(33,150,243,0.22)"


def test_state_colors_exact():
    assert theme.ORBITAL_STATE_COLORS["dark"] == {
        "connected": "#22C55E", "connecting": "#F59E0B",
        "disconnecting": "#FBBF24", "disconnected": "#2196F3",
        "error": "#FF3344"}
    assert theme.ORBITAL_STATE_COLORS["light"]["connected"] == "#16A34A"
    assert theme.ORBITAL_STATE_COLORS["light"]["disconnecting"] == "#D97706"


def test_engine_identity_blues():
    assert theme.ENGINE_ACCENTS == {
        "auto": "#2196F3", "xray": "#7EE4FF", "geph": "#29B6F6",
        "direct": "#64B5F6", "panel": "#1E88E5", "ssh": "#1565C0",
        "pow": "#4FC3F7", "tor": "#90CAF9"}


def test_layout_radii_and_sizes():
    assert layout.MIN_WINDOW_SIZE == (1024, 640)
    assert layout.RAIL_CARD_RADIUS == 20
    assert layout.METRIC_PANEL_RADIUS == 28
    assert layout.METRIC_RADIUS == 12
    assert layout.ROUND_BUTTON_SIZE == 52


def test_no_off_token_literals_in_key_files():
    for name in ("ui.py", "theme.py", "engine_switch.py", "orbital_orb.py"):
        text = (ROOT / "uac_desktop" / name).read_text(encoding="utf-8")
        for bad in ("#00DAF3", "#7C4DFF", "#5203D5", "#23f5e0", "#23f5a6"):
            assert bad not in text, (name, bad)


def test_disc_motion_and_tokens():
    text = (ROOT / "uac_desktop" / "orbital_orb.py").read_text(encoding="utf-8")
    for needle in ("#1D3A66", "#0D1B33", "#FFFFFF", "#C7DFF8",
                   "#26334F", "#4A5F8A", "#D9E4F2", "#22D3EE",
                   "_REV_SECONDS = 1.35", "265 * 16", "2.6", "7.0"):
        assert needle in text, needle


def test_brand_peak_intact():
    text = (ROOT / "uac_desktop" / "ui.py").read_text(encoding="utf-8")
    for needle in ("#9BE7FB", "#35B6E9", "#FFFFFF", "#C9EFFF", "#38BDF8"):
        assert needle in text, needle


def test_fonts_qss_fstring_braces_escaped():
    # Regression (2.4.0 crash): QLabel#brand rule inside the FONT_QSS
    # f-string had single braces, so Python evaluated
    # { font-family: ... } as an expression -> NameError: 'font'.
    # Evaluate the assignment in isolation (no Qt import needed).
    import ast
    src = (ROOT / "uac_desktop" / "fonts.py").read_text(encoding="utf-8")
    ns = {"HEADING_STACK_EN": "H", "MONO_STACK": "M", "UI_STACK_EN": "U"}
    for node in ast.parse(src).body:
        if isinstance(node, ast.Assign) and getattr(node.targets[0], "id", "") == "FONT_QSS":
            exec(compile(ast.Module(body=[node], type_ignores=[]), "fonts.py", "exec"), ns)
            break
    assert 'QLabel#brand { font-family: "Rubik"' in ns["FONT_QSS"]


def test_system_theme_coerced_dark():
    # Android AppThemeStore parity: SYSTEM never resolves from OS light
    # theme (that opened light panels over the dark premium background).
    assert theme.set_theme_mode("system") == "dark"
    assert theme.effective_mode() == "dark" and theme.theme_mode() == "dark"
    assert theme.set_theme_mode("light") == "light"
    assert theme.set_theme_mode("dark") == "dark"
