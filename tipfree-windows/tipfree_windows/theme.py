"""TipFree Windows UI exactly as Armin's Google Stitch output
(2026-12-21, frames 01-12 + design system): premium raised glass,
bright minimal light (#FAF9FF, sidebar/inner #E9EDFF) and deep navy
dark (#081329), primary #006687, orange disc ring #FF8A1E, pill
navigation/segments, white raised selection pills. Persian RTL
Vazirmatn default, English LTR Rubik. No colour/layout/text changes
from the Stitch frames; sample data is replaced by real app data in
ui.py. Qt has no backdrop-filter, so frosted glass is compensated
with near-solid cards over the fixed background + soft cyan halo
painted by widgets.RootWidget (plus Mica on Windows 11)."""

from __future__ import annotations

TOKENS = {
    "light": dict(
        bg="#FAF9FF", bg2="#F1F3FF", surface="rgba(255,255,255,0.92)",
        surface_solid="#FFFFFF", surface2="#E9EDFF",
        elevated="#E1E8FF", text="#101B31", muted="#3E484F",
        faint="#6E7980", accent="#006687", cyan="#35B6E9",
        connecting="#F59E0B", connected="#10B981", error="#EF4444",
        border="rgba(189,200,208,0.55)", border2="rgba(189,200,208,0.40)",
        input="#E9EDFF", track="#E9EDFF",
        side="#E9EDFF", glow="rgba(56,189,248,0.14)",
        glow2="rgba(53,182,233,0.08)", word1="#101B31",
        disc1="#FFFFFF", disc2="#F1F3FF", disc3="#D9E2FF", ring="#FF8A1E",
        shadow="rgba(16,27,49,0.14)", primary="#006687",
        primary_hi="#0B86B4", primary_lo="#005F7E",
        brand_card="#0B1730", pill="rgba(255,255,255,0.92)"),
    "dark": dict(
        bg="#081329", bg2="#050D1E", surface="rgba(21,31,54,0.92)",
        surface_solid="#151F36", surface2="#1F2A41",
        elevated="#2A344C", text="#D9E2FF", muted="#BDC8D0",
        faint="#879299", accent="#72D2FF", cyan="#35B6E9",
        connecting="#F59E0B", connected="#10B981", error="#FFB4AB",
        border="rgba(135,146,153,0.38)", border2="rgba(135,146,153,0.26)",
        input="#101B31", track="#1F2A41",
        side="#0C1834", glow="rgba(56,189,248,0.12)",
        glow2="rgba(53,182,233,0.07)", word1="#FFFFFF",
        disc1="#2A344C", disc2="#151F36", disc3="#081329", ring="#FF8A1E",
        shadow="rgba(0,0,0,0.45)", primary="#006687",
        primary_hi="#0B86B4", primary_lo="#005F7E",
        brand_card="#0B1730", pill="rgba(31,42,65,0.92)"),
}

CURRENT = "light"
_fonts_loaded = False


def tokens(theme: str) -> dict:
    return TOKENS.get(theme, TOKENS["light"])


def load_fonts() -> list[str]:
    """Bundle Vazirmatn + Rubik (OFL) from assets/fonts, once."""
    global _fonts_loaded
    if _fonts_loaded:
        return []
    _fonts_loaded = True
    from PySide6.QtGui import QFontDatabase
    from . import paths
    loaded = []
    fonts_dir = paths.bundle_root() / "assets" / "fonts"
    if fonts_dir.is_dir():
        for font_file in sorted(fonts_dir.glob("*.ttf")):
            font_id = QFontDatabase.addApplicationFont(str(font_file))
            if font_id >= 0:
                loaded.extend(QFontDatabase.applicationFontFamilies(font_id))
    return loaded


def stylesheet(theme: str, lang: str) -> str:
    global CURRENT
    CURRENT = theme if theme in TOKENS else "light"
    t = tokens(CURRENT)
    dark = CURRENT == "dark"
    font = "Vazirmatn, Rubik, Segoe UI, sans-serif" if lang == "fa" \
        else "Rubik, Vazirmatn, Segoe UI, sans-serif"
    # Raised white selection pill (nav / segment / engine) exactly as
    # the frames: near-white in light, lifted navy in dark, hairline
    # border, accent text.
    sel_bg = ("qlineargradient(x1:0,y1:0,x2:0,y2:1, stop:0 #2A344C,"
              " stop:1 #1F2A41)") if dark else (
        "qlineargradient(x1:0,y1:0,x2:0,y2:1, stop:0 #FFFFFF,"
        " stop:1 #EDF1FF)")
    sel_text = "#72D2FF" if dark else "#006687"
    primary_grad = (f"qlineargradient(x1:0,y1:0,x2:0,y2:1,"
                    f" stop:0 {t['primary_hi']}, stop:0.55 {t['primary']},"
                    f" stop:1 {t['primary_lo']})")
    return f"""
* {{ font-family: {font}; color: {t['text']}; font-size: 13px; }}
QMainWindow, QDialog {{ background: {t['bg']}; }}
QWidget#sidebar {{ background: qlineargradient(x1:0,y1:0,x2:0,y2:1,
    stop:0 {t['side']}, stop:1 {t['bg2'] if not dark else t['bg']});
    border-left: 1px solid {t['border2']};
    border-right: 1px solid {t['border2']}; }}
QFrame#brandCard {{ background: qlineargradient(x1:0,y1:0,x2:0,y2:1,
    stop:0 #16264A, stop:1 #0B1730); border: 1px solid rgba(255,255,255,0.22);
    border-radius: 16px; }}
QLabel#brandName {{ font-family: Rubik, Vazirmatn, sans-serif;
    font-size: 17px; font-weight: 700; color: #FFFFFF; }}
QLabel#brandSub {{ font-family: Rubik, sans-serif; font-size: 11px;
    font-weight: 700; color: #9BE7FB; }}
QLabel#brandWin {{ font-family: Rubik, sans-serif; font-size: 11px;
    font-weight: 500; color: #BDC8D0; }}
QLabel#sectionLabel {{ font-size: 12px; font-weight: 700;
    color: {t['muted']}; }}
QLabel#selectedEngine {{ font-family: Rubik, sans-serif; font-size: 12px;
    font-weight: 600; color: {sel_text}; }}
QLabel#pageTitle {{ font-size: 26px; font-weight: 700; color: {t['text']}; }}
QLabel#pageHint {{ font-size: 12.5px; color: {t['muted']}; }}
QLabel#cardTitle {{ font-size: 15px; font-weight: 700; }}
QLabel#cardHint {{ font-size: 12px; color: {t['muted']}; }}
QLabel#cardValue {{ font-family: Rubik, Vazirmatn, sans-serif;
    font-size: 16px; font-weight: 700; }}
QLabel#bigValue {{ font-family: Rubik, Vazirmatn, sans-serif;
    font-size: 26px; font-weight: 700; }}
QLabel#statLabel {{ font-size: 12px; color: {t['muted']}; }}
QLabel#statValue {{ font-family: Rubik, Vazirmatn, sans-serif;
    font-size: 15px; font-weight: 700; }}
QLabel#statSub {{ font-size: 11.5px; color: {sel_text}; }}
QLabel#mono {{ font-family: Rubik, Vazirmatn, sans-serif; font-size: 12px;
    color: {t['muted']}; }}
QLabel#monoAccent {{ font-family: Rubik, Vazirmatn, sans-serif;
    font-size: 12px; font-weight: 600; color: {sel_text}; }}
QLabel#stateLabel {{ font-size: 15px; font-weight: 700; }}
QLabel#muted {{ color: {t['muted']}; font-size: 12px; }}
QLabel#statusPill {{ border-radius: 15px; padding: 6px 16px;
    font-size: 13px; font-weight: 700; }}
QLabel#chip {{ background: {t['surface2']}; color: {sel_text};
    border: 1px solid {t['border']}; border-radius: 13px;
    padding: 4px 12px; font-size: 11.5px; font-weight: 600; }}
QLabel#exitPill {{ background: {t['surface2']};
    border: 1px solid {t['border']}; border-radius: 16px;
    padding: 7px 16px; font-size: 12.5px; }}
QFrame#card, QFrame#heroCard, QFrame#premiumCard {{
    background: {t['surface']}; border: 1px solid {t['border']};
    border-radius: 20px; }}
QFrame#heroCard {{ border-radius: 28px; }}
QFrame#stepsCard {{ background: {t['surface']};
    border: 1px solid {t['border']}; border-radius: 16px; }}
QFrame#innerPanel, QFrame#fieldRow, QFrame#probeRow {{
    background: {t['surface2']}; border: 1px solid {t['border2']};
    border-radius: 14px; }}
QFrame#probeRowBest {{ background: rgba(16,185,129,0.10);
    border: 1px solid rgba(16,185,129,0.45); border-radius: 14px; }}
QFrame#iconWell, QFrame#iconWellBig {{
    background: rgba(53,182,233,0.14);
    border: 1px solid rgba(53,182,233,0.28); border-radius: 12px; }}
QFrame#iconWellWarm {{ background: rgba(255,138,30,0.16);
    border: 1px solid rgba(255,138,30,0.30); border-radius: 12px; }}
QFrame#iconWellGreen {{ background: rgba(16,185,129,0.14);
    border: 1px solid rgba(16,185,129,0.30); border-radius: 12px; }}
QFrame#iconWellRed {{ background: rgba(239,68,68,0.12);
    border: 1px solid rgba(239,68,68,0.28); border-radius: 12px; }}
QPushButton {{ background: {sel_bg}; border: 1px solid {t['border']};
    border-radius: 16px; padding: 8px 16px; font-weight: 600; }}
QPushButton:hover {{ border-color: rgba(0,102,135,0.45); }}
QPushButton:pressed {{ background: {t['track']}; }}
QPushButton:disabled {{ color: {t['faint']}; }}
QPushButton#primary, QPushButton#magicPrimary {{
    background: {primary_grad}; color: white;
    border: 1px solid rgba(255,255,255,0.35); border-radius: 18px;
    padding: 9px 20px; font-weight: 700; }}
QPushButton#primary:hover, QPushButton#magicPrimary:hover {{
    background: qlineargradient(x1:0,y1:0,x2:0,y2:1,
    stop:0 #1298C4, stop:1 {t['primary']}); }}
QPushButton#primary:disabled, QPushButton#magicPrimary:disabled {{
    background: {t['track']}; color: {t['faint']}; border: none; }}
QPushButton#nav {{ text-align: left; background: transparent; border: none;
    border-radius: 19px; padding: 9px 14px; font-size: 14px;
    font-weight: 600; color: {t['muted']}; }}
QPushButton#nav:hover {{ color: {t['text']}; }}
QPushButton#nav:checked {{ color: {sel_text}; font-weight: 700;
    background: {sel_bg}; border: 1px solid {t['border']}; }}
QPushButton#engine {{ background: {t['surface2'] if not dark else 'rgba(31,42,65,0.65)'};
    border: 1px solid {t['border2']}; border-radius: 14px;
    padding: 5px 10px; font-size: 12px; font-weight: 600;
    color: {t['muted']}; }}
QPushButton#engine:hover {{ color: {t['text']}; }}
QPushButton#engine:checked {{ color: {t['text']}; font-weight: 700;
    background: {sel_bg}; border: 1px solid rgba(0,102,135,0.55); }}
QFrame#segmentTrack {{ background: {t['track']};
    border: 1px solid {t['border2']}; border-radius: 19px; }}
QPushButton#segment {{ background: transparent; border: none;
    border-radius: 15px; padding: 7px 14px; font-size: 12.5px;
    font-weight: 600; color: {t['muted']}; }}
QPushButton#segment:checked {{ color: {sel_text}; font-weight: 700;
    background: {sel_bg}; border: 1px solid {t['border']}; }}
QPushButton#roundBtn {{ background: {sel_bg};
    border: 1px solid {t['border']}; border-radius: 17px;
    font-size: 11.5px; font-weight: 700; color: {sel_text}; padding: 0px; }}
QPushButton#roundBtn:hover {{ border-color: rgba(0,102,135,0.5); }}
QPushButton#dataFolder {{ background: {t['surface2']};
    border: 1px solid {t['border']}; border-radius: 14px;
    padding: 8px 12px; font-size: 12px; color: {t['muted']};
    text-align: left; }}
QPushButton#choiceCard {{ text-align: {"right" if lang == "fa" else "left"};
    background: {t['surface2']};
    border: 1px solid {t['border2']}; border-radius: 16px;
    padding: 9px 10px; font-size: 12.5px; font-weight: 600;
    color: {t['muted']}; }}
QPushButton#choiceCard:hover {{ color: {t['text']}; }}
QPushButton#choiceCard:checked {{ color: white; font-weight: 700;
    border: 1px solid rgba(255,255,255,0.35); background: {primary_grad}; }}
QPushButton#lockChip {{ background: {t['surface2']};
    border: 1px solid {t['border2']}; border-radius: 13px;
    padding: 4px 12px; font-size: 12px; font-weight: 600;
    color: {t['text']}; text-align: center; }}
QPushButton#lockChip:hover {{ border-color: rgba(0,102,135,0.5); }}
QPushButton#lockChip:checked {{ color: white; font-weight: 600;
    border: 1px solid rgba(255,255,255,0.35); background: {primary_grad}; }}
QPushButton#pillBtn {{ background: {sel_bg};
    border: 1px solid {t['border']}; border-radius: 15px;
    padding: 6px 16px; font-size: 12.5px; font-weight: 700;
    color: {t['text']}; }}
QPushButton#pillBtn:checked {{ color: {sel_text};
    border: 1px solid rgba(0,102,135,0.55); }}
QPushButton#wizardCheck {{ background: {t['surface2']};
    border: 1px solid {t['border2']}; border-radius: 14px;
    padding: 12px 16px; font-size: 13px; font-weight: 600;
    color: {t['text']}; text-align: left; }}
QPushButton#wizardCheck:checked {{ color: #047857; font-weight: 700;
    background: rgba(16,185,129,0.12);
    border: 1px solid rgba(16,185,129,0.50); }}
QComboBox, QSpinBox, QLineEdit, QComboBox#premiumInput,
QSpinBox#premiumInput, QLineEdit#premiumInput {{
    background: {t['input']}; border: 1px solid {t['border2']};
    border-radius: 14px; padding: 8px 14px; font-size: 12.5px; }}
QComboBox:focus, QSpinBox:focus, QLineEdit:focus {{
    border-color: {t['accent']}; }}
QComboBox::drop-down {{ border: none; width: 22px; }}
QComboBox QAbstractItemView {{ background: {t['surface_solid']};
    border: 1px solid {t['border']}; border-radius: 12px;
    selection-background-color: rgba(53,182,233,0.18);
    selection-color: {t['text']}; }}
QListWidget, QPlainTextEdit {{ background: {t['input']};
    border: 1px solid {t['border2']}; border-radius: 14px; padding: 6px;
    font-family: Rubik, Vazirmatn, sans-serif; font-size: 12px; }}
QListWidget::item {{ padding: 5px 8px; border-radius: 10px; }}
QListWidget::item:selected {{ background: rgba(53,182,233,0.18);
    color: {t['text']}; }}
QCheckBox {{ spacing: 8px; font-weight: 600; }}
QScrollArea {{ border: none; background: transparent; }}
QScrollArea > QWidget > QWidget {{ background: transparent; }}
QStackedWidget {{ background: transparent; }}
QScrollBar:vertical {{ width: 8px; background: transparent; margin: 2px; }}
QScrollBar::handle:vertical {{ background: {t['faint']};
    border-radius: 4px; min-height: 32px; }}
QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {{
    height: 0px; }}
QToolTip {{ background: {t['surface_solid']}; color: {t['text']};
    border: 1px solid {t['border']}; border-radius: 8px; padding: 4px 8px; }}
QMessageBox {{ background: {t['surface_solid']}; }}
QLabel#premiumTitle {{ font-size: 17px; font-weight: 700; }}
QLabel#premiumHint {{ font-size: 12px; color: {t['muted']}; }}
QLabel#fieldLabel {{ font-size: 12.5px; font-weight: 600; }}
QLabel#fieldHint {{ font-size: 11px; color: {t['muted']}; }}
QLabel#probeName {{ font-size: 13px; font-weight: 600; }}
QLabel#probeNameBest {{ font-size: 13px; font-weight: 700; color: #047857; }}
QLabel#probeMs {{ font-family: Rubik, sans-serif; font-size: 12px;
    font-weight: 700; color: {sel_text};
    background: rgba(53,182,233,0.14);
    border: 1px solid rgba(53,182,233,0.35); border-radius: 15px;
    padding: 5px 12px; }}
QLabel#probeFail {{ font-size: 12px; font-weight: 700; color: #BA1A1A;
    background: rgba(239,68,68,0.10);
    border: 1px solid rgba(239,68,68,0.30); border-radius: 15px;
    padding: 5px 12px; }}
QLabel#stepDot {{ background: {t['surface2']}; color: {t['muted']};
    border: 1px solid {t['border']}; border-radius: 14px;
    font-size: 12px; font-weight: 700; }}
QLabel#stepDotOn {{ color: white; border: 1px solid {t['primary']};
    border-radius: 14px; font-size: 12px; font-weight: 700;
    background: {primary_grad}; }}
QPushButton#wizardBack:disabled {{ background: {t['track']};
    color: {t['faint']}; border: 1px solid {t['border2']}; }}
"""
