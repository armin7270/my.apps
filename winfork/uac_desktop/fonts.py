"""Bundled UI fonts.

* Rubik (OFL, same files as the Android build) for Latin/heading text —
  the Android design language typeface; Plus Jakarta Sans / Outfit (OFL)
  stay registered as fallbacks,
* Inter (OFL) kept registered for legacy painters that still ask for it,
* Vazirmatn UI FD (OFL, same files as the Android build) for Persian,
* JetBrains Mono (OFL) for numbers: IP, ping, speed, stats and counters.

The files live in ``assets/fonts`` which the PyInstaller spec ships as part of
the ``assets`` tree; ``paths.ASSETS`` already resolves to ``sys._MEIPASS`` in a
frozen build.
"""
from __future__ import annotations

import base64
import re

from PySide6.QtCore import QByteArray
from PySide6.QtGui import QColor, QFont, QFontDatabase

from .paths import ASSETS

LATIN = "Rubik"
HEADING = "Rubik"
INTER = "Inter"
PERSIAN = "Vazirmatn UI FD"
MONO = "JetBrains Mono"

FONT_FILES = (
    "Rubik-Regular.ttf", "Rubik-Medium.ttf", "Rubik-SemiBold.ttf",
    "Rubik-Bold.ttf",
    "PlusJakartaSans-Regular.ttf", "PlusJakartaSans-Medium.ttf", "PlusJakartaSans-SemiBold.ttf",
    "Outfit-SemiBold.ttf", "Outfit-Bold.ttf",
    "Inter-Regular.ttf", "Inter-Medium.ttf", "Inter-SemiBold.ttf", "Inter-Bold.ttf",
    "vazirmatn_ui_fd_regular.ttf", "vazirmatn_ui_fd_medium.ttf",
    "vazirmatn_ui_fd_semibold.ttf", "vazirmatn_ui_fd_bold.ttf",
    "vazirmatn_ui_fd_extrabold.ttf",
    "JetBrainsMono-Regular.ttf", "JetBrainsMono-Medium.ttf",
    # Legacy family kept registered for any code that still asks for it.
    "Vazirmatn-Regular.ttf", "Vazirmatn-Bold.ttf",
)

# The Aurora fonts also ship through the text-only sync channel as base64
# siblings (``<name>.b64`` next to the .ttf). When the .ttf itself is absent
# but the sibling is present, the font is registered from the decoded bytes
# so the family names ("Outfit", "Plus Jakarta Sans") resolve identically.
B64_FALLBACK_FILES = frozenset({
    "Rubik-Regular.ttf", "Rubik-Medium.ttf", "Rubik-SemiBold.ttf",
    "Rubik-Bold.ttf",
    "PlusJakartaSans-Regular.ttf", "PlusJakartaSans-Medium.ttf",
    "PlusJakartaSans-SemiBold.ttf",
    "Outfit-SemiBold.ttf", "Outfit-Bold.ttf",
})

# QSS family stacks. The fa stylesheet swaps the first two entries.
UI_STACK_EN = f'"{LATIN}", "{PERSIAN}", "Segoe UI"'
UI_STACK_FA = f'"{PERSIAN}", "{LATIN}", "Segoe UI"'
HEADING_STACK_EN = f'"{HEADING}", "{LATIN}", "{PERSIAN}", "Segoe UI"'
HEADING_STACK_FA = f'"{PERSIAN}", "{HEADING}", "{LATIN}", "Segoe UI"'
MONO_STACK = f'"{MONO}", "{PERSIAN}", "Consolas"'

DASHBOARD_WEIGHT = QFont.Weight.DemiBold
DASHBOARD_LABEL_QSS = f"font-size: 12px; font-weight: {DASHBOARD_WEIGHT.value};"
DASHBOARD_HEADING_QSS = f"font-size: 13px; font-weight: {DASHBOARD_WEIGHT.value};"


def dashboard_text_color(color):
    red, green, blue, alpha = QColor(color).getRgbF()
    lifted = tuple(channel + (1 - channel) * .12 for channel in (red, green, blue))
    return QColor.fromRgbF(*lifted, alpha)


_LOADED: dict[str, list[str]] = {}

_PERSIAN_LETTER = re.compile(r"[ء-غف-يپچژکگۀهی]")
_ASCII_WORD = r"[A-Za-z0-9]+(?:[-_./:+@&?=%#][A-Za-z0-9]+)*"
_LTR_RUN = re.compile(rf"[\u2066-\u2068][^\u2069]*\u2069|{_ASCII_WORD}(?:(?:[ \t]+|[ \t]+/[ \t]+){_ASCII_WORD})*")
_HTML_TAG = re.compile(r"</?[A-Za-z][^>]*>")


def persian_ui_text(text: str) -> str:
    """Give mixed Persian labels an RTL base and keep their Latin terms intact."""
    if not _PERSIAN_LETTER.search(text) or _HTML_TAG.search(text) or not re.search(r"[A-Za-z]", text):
        return text
    text = text.removeprefix("\u200f")
    return "\u200f" + _LTR_RUN.sub(
        lambda match: match[0] if match[0].endswith("\u2069") else f"\u2066{match[0]}\u2069",
        text,
    )


def font_dir():
    return ASSETS / "fonts"


def load_fonts() -> dict[str, list[str]]:
    """Register the bundled fonts once; returns {file: [families]}."""
    if _LOADED:
        return dict(_LOADED)
    for name in FONT_FILES:
        path = font_dir() / name
        font_id = -1
        if path.exists():
            font_id = QFontDatabase.addApplicationFont(str(path))
        elif name in B64_FALLBACK_FILES:
            encoded = font_dir() / (name + ".b64")
            if encoded.exists():
                try:
                    data = base64.b64decode(encoded.read_bytes())
                except ValueError:
                    data = b""
                if data:
                    font_id = QFontDatabase.addApplicationFontFromData(QByteArray(data))
        if font_id >= 0:
            _LOADED[name] = list(QFontDatabase.applicationFontFamilies(font_id))
    # Glyph fallback in both directions (Latin inside Persian text and back).
    QFont.insertSubstitutions(LATIN, [PERSIAN, "Segoe UI"])
    QFont.insertSubstitutions(HEADING, [LATIN, PERSIAN, "Segoe UI"])
    QFont.insertSubstitutions(PERSIAN, [LATIN, "Segoe UI"])
    QFont.insertSubstitutions(MONO, [PERSIAN, "Consolas"])
    missing = [n for n in FONT_FILES if n not in _LOADED]
    try:
        from .paths import LOG_FILE
        with open(LOG_FILE, "a", encoding="utf-8") as fh:
            fh.write(f"[fonts] loaded={sorted(_LOADED)} missing={missing}\n")
    except Exception:
        pass
    return dict(_LOADED)


def ui_families(language: str) -> list[str]:
    if language == "fa":
        return [PERSIAN, LATIN, "Segoe UI"]
    return [LATIN, PERSIAN, "Segoe UI"]


def mono_families() -> list[str]:
    return [MONO, PERSIAN, "Consolas"]


def _tune(font: QFont) -> QFont:
    font.setStyleStrategy(QFont.StyleStrategy(
        QFont.StyleStrategy.PreferAntialias | QFont.StyleStrategy.PreferQuality))
    font.setHintingPreference(QFont.HintingPreference.PreferVerticalHinting)
    font.setKerning(True)
    return font


LATIN_TRACKING = 101.5  # percent; never negative, never on Persian


def make_font(language: str = "en", point_size: float = 10,
              weight: QFont.Weight = QFont.Weight.Normal) -> QFont:
    font = QFont()
    font.setFamilies(ui_families(language))
    font.setPointSizeF(point_size)
    font.setWeight(weight)
    font.setLetterSpacing(QFont.SpacingType.PercentageSpacing,
                          100.0 if language == "fa" else LATIN_TRACKING)
    return _tune(font)


def make_mono_font(point_size: float = 10,
                   weight: QFont.Weight = QFont.Weight.Medium) -> QFont:
    font = QFont()
    font.setFamilies(mono_families())
    font.setPointSizeF(point_size)
    font.setWeight(weight)
    return _tune(font)


def apply_app_font(app, language: str = "en") -> None:
    load_fonts()
    wanted = ui_families(language)
    current = app.font()
    tracking = 100.0 if language == "fa" else LATIN_TRACKING
    if (list(current.families()) == wanted
            and current.hintingPreference() == QFont.HintingPreference.PreferVerticalHinting
            and abs(current.letterSpacing() - tracking) < 0.01
            and current.letterSpacingType() == QFont.SpacingType.PercentageSpacing):
        return
    app.setFont(make_font(language))


def _weight(value: int) -> int:
    """Light, airy hierarchy: nothing heavier than Medium (real 500 cut)."""
    return 500 if value >= 500 else 400


MIN_PX = 12          # ~9pt captions; body stays 13px+ (~10pt)
MAX_TRACKING_PX = 1.2  # uppercase micro labels: ~110% at 12px


FONT_QSS = f"""
QLabel#pageTitle, QLabel#heroStatus, QLabel#heroStatusOn, QLabel#heroStatusError,
QLabel#modalTitle, QLabel#settingsTitle, QLabel#toolTitle, QLabel#supportTitle, QLabel#helpTitle,
QLabel#powCardTitle, QLabel#powState, QLabel#brand, QLabel#globalSettingsHeading,
QLabel#gatewayPopupTitle, QLabel#closeChoiceTitle, QLabel#updateTitle, QLabel#updateNotificationTitle,
QLabel#powDialogTitle {{ font-family: {HEADING_STACK_EN}; }}
QLabel#brand {{ font-family: "Rubik", "Vazirmatn UI FD", "Segoe UI"; font-weight: 700; font-size: 19px; letter-spacing: 0.2px; }}
QLabel#metricLabel, QLabel#fieldLabel, QLabel#pageSubtitle, QLabel#powExitSubtitle,
QLabel#powDialogSubtitle, QLabel#gatewayPopupSubtitle, QLabel#powRowDesc {{ font-weight: 500; }}
QLabel#metricValue[numeric="true"] {{ font-family: {MONO_STACK}; font-weight: 500; font-size: 18px; }}
QLabel#profileRowPing, QLabel#scanDomain, QLabel#powPickerCount {{ font-family: {MONO_STACK}; font-weight: 500; }}
QLabel#metricSecondary {{ font-family: {UI_STACK_EN}; font-weight: 400; }}
QLabel#powRowDesc, QLabel#powHint, QLabel#powDetail, QLabel#heroHint, QLabel#helperText,
QLabel#powDialogSubtitle, QLabel#powExitSubtitle, QLabel#metricSecondary {{ padding-top: 2px; padding-bottom: 1px; }}
QLineEdit#numericEdit {{ font-family: {MONO_STACK}; font-weight: 500; }}
"""


def finish_style(css: str) -> str:
    css = re.sub(r"font-weight:\s*(\d+|bold|bolder)",
                 lambda m: f"font-weight: {_weight(700 if not m.group(1).isdigit() else int(m.group(1)))}", css)
    css = re.sub(r"font-size:\s*(\d+)px", lambda m: f"font-size: {max(MIN_PX, int(m.group(1)))}px", css)
    css = re.sub(r"letter-spacing:\s*(-?[\d.]+)px",
                 lambda m: f"letter-spacing: {min(MAX_TRACKING_PX, max(0.0, float(m.group(1)))):g}px", css)
    return css + FONT_QSS


def localize_style(css: str, language: str) -> str:
    if language == "fa":
        # Persian: Vazirmatn first and no tracking (letter spacing breaks joining).
        css = css.replace(UI_STACK_EN, UI_STACK_FA)
        css = css.replace(HEADING_STACK_EN, HEADING_STACK_FA)
        # Actual base stack in ui.py carries Plus Jakarta Sans between Rubik
        # and Vazirmatn; without this the FA swap never matched and Persian
        # fell back to Segoe UI (Rubik has no Persian glyphs).
        css = css.replace(
            '"Rubik", "Plus Jakarta Sans", "Vazirmatn UI FD", "Segoe UI"',
            '"Vazirmatn UI FD", "Rubik", "Plus Jakarta Sans", "Segoe UI"')
        css = css.replace(
            '"Plus Jakarta Sans", "Vazirmatn UI FD", "Segoe UI"',
            '"Vazirmatn UI FD", "Plus Jakarta Sans", "Segoe UI"')
        css = re.sub(r"\s*letter-spacing:\s*[^;}]+;?", " ", css)
        # Live Logs body is Persian prose; JetBrains Mono first breaks Arabic joining.
        css = css.replace(
            'QTextEdit#logs { font-family: "JetBrains Mono", "Vazirmatn UI FD", "Consolas";',
            'QTextEdit#logs { font-family: "Vazirmatn UI FD", "JetBrains Mono", "Consolas";',
        )
    return css


def airy_html(text: str, rtl: bool = False, line_height: int = 145) -> str:
    """Rich text with a taller line height for wrapped descriptions."""
    import html as _html
    direction = " dir='rtl'" if rtl else ""
    body = _html.escape(text).replace("\n", "<br>")
    return f"<div{direction} style='line-height:{line_height}%'>{body}</div>"
