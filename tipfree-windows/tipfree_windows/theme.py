"""TipFree Windows aurora theme (Armin approved preview 2026-12-30):
dark "polar night" (#03060F -> #081A33, aurora ribbons
#2EE6A8 -> #22D3EE -> #8B7CF6 -> #F472B6, stars, glass cards) and
light "aurora dawn" (#A7F3D0 -> #BAE6FD -> #DDD6FE -> #FBCFE8,
frosted white cards), extracted from the TipFree Android /
TipPro Windows / TipPro Android aurora previews. Layout, behaviour
and engines unchanged. Persian RTL Vazirmatn, English LTR Rubik.
Qt has no backdrop-filter, so frosted glass is compensated with
translucent cards over aurora ribbons painted by
widgets.RootWidget (plus Mica on Windows 11)."""

from __future__ import annotations

TOKENS = {
    "light": dict(
        bg="#DFF6EE", bg2="#E9E4FF", surface="rgba(255,255,255,0.55)",
        surface_solid="#F4FBFF", surface2="rgba(255,255,255,0.45)",
        elevated="#DCEFFF", text="#0B1E3A", muted="#3F5878",
        faint="#6B7F9C", accent="#047857", cyan="#0EA5E9",
        connecting="#F59E0B", connected="#059669", error="#EF4444",
        border="rgba(76,60,180,0.22)", border2="rgba(76,60,180,0.16)",
        input="rgba(255,255,255,0.65)", track="#DDEBFF",
        side="rgba(255,255,255,0.45)", glow="rgba(16,185,129,0.20)",
        glow2="rgba(14,165,233,0.14)", word1="#0B1E3A",
        disc1="#FFFFFF", disc2="#EAF6FF", disc3="#CFFAFE", ring="#10B981",
        shadow="rgba(11,30,58,0.16)", primary="#059669",
        primary_hi="#10B981", primary_lo="#0284C7",
        brand_card="#06122A", pill="rgba(255,255,255,0.65)"),
    "dark": dict(
        bg="#03060F", bg2="#081A33", surface="rgba(16,30,56,0.72)",
        surface_solid="#0D1E38", surface2="rgba(18,38,74,0.72)",
        elevated="#1A3260", text="#EEF6FF", muted="#9DB4D0",
        faint="#7186A3", accent="#2EE6A8", cyan="#22D3EE",
        connecting="#F59E0B", connected="#2EE6A8", error="#FF7A90",
        border="rgba(140,200,255,0.17)", border2="rgba(140,200,255,0.12)",
        input="rgba(10,24,48,0.72)", track="#12264A",
        side="rgba(8,20,40,0.72)", glow="rgba(46,230,168,0.16)",
        glow2="rgba(34,211,238,0.10)", word1="#FFFFFF",
        disc1="#16325C", disc2="#0D2142", disc3="#06122A", ring="#2EE6A8",
        shadow="rgba(0,0,0,0.50)", primary="#0E9F7A",
        primary_hi="#2EE6A8", primary_lo="#0284C7",
        brand_card="#06122A", pill="rgba(18,38,74,0.72)"),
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
    sel_bg = ("qlineargradient(x1:0,y1:0,x2:0,y2:1, stop:0 #1A3260,"
              " stop:1 #12264A)") if dark else (
        "qlineargradient(x1:0,y1:0,x2:0,y2:1, stop:0 #FFFFFF,"
        " stop:1 #EAF6FF)")
    sel_text = "#2EE6A8" if dark else "#047857"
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
    stop:0 #0B2B4A, stop:1 #06122A); border: 1px solid rgba(255,255,255,0.22);
    border-radius: 16px; }}
QLabel#brandName {{ font-family: Rubik, Vazirmatn, sans-serif;
    font-size: 17px; font-weight: 700; color: #FFFFFF; }}
QLabel#brandSub {{ font-family: Rubik, sans-serif; font-size: 11px;
    font-weight: 700; color: #9BE7FB; }}
QLabel#brandWin {{ font-family: Rubik, sans-serif; font-size: 11px;
    font-weight: 500; color: #9DB4D0; }}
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
QFrame#iconWellWarm {{ background: rgba(244,114,182,0.16);
    border: 1px solid rgba(244,114,182,0.32); border-radius: 12px; }}
QFrame#iconWellGreen {{ background: rgba(16,185,129,0.14);
    border: 1px solid rgba(16,185,129,0.30); border-radius: 12px; }}
QFrame#iconWellRed {{ background: rgba(239,68,68,0.12);
    border: 1px solid rgba(239,68,68,0.28); border-radius: 12px; }}
QPushButton {{ background: {sel_bg}; border: 1px solid {t['border']};
    border-radius: 16px; padding: 8px 16px; font-weight: 600; }}
QPushButton:hover {{ border-color: rgba(5,150,105,0.45); }}
QPushButton:pressed {{ background: {t['track']}; }}
QPushButton:disabled {{ color: {t['faint']}; }}
QPushButton#primary, QPushButton#magicPrimary {{
    background: {primary_grad}; color: white;
    border: 1px solid rgba(255,255,255,0.35); border-radius: 18px;
    padding: 9px 20px; font-weight: 700; }}
QPushButton#primary:hover, QPushButton#magicPrimary:hover {{
    background: qlineargradient(x1:0,y1:0,x2:0,y2:1,
    stop:0 #34D399, stop:1 {t['primary']}); }}
QPushButton#primary:disabled, QPushButton#magicPrimary:disabled {{
    background: {t['track']}; color: {t['faint']}; border: none; }}
QPushButton#nav {{ text-align: left; background: transparent; border: none;
    border-radius: 19px; padding: 9px 14px; font-size: 14px;
    font-weight: 600; color: {t['muted']}; }}
QPushButton#nav:hover {{ color: {t['text']}; }}
QPushButton#nav:checked {{ color: {sel_text}; font-weight: 700;
    background: {sel_bg}; border: 1px solid {t['border']}; }}
QPushButton#engine {{ background: {t['surface2'] if not dark else 'rgba(18,38,74,0.65)'};
    border: 1px solid {t['border2']}; border-radius: 14px;
    padding: 5px 10px; font-size: 12px; font-weight: 600;
    color: {t['muted']}; }}
QPushButton#engine:hover {{ color: {t['text']}; }}
QPushButton#engine:checked {{ color: {t['text']}; font-weight: 700;
    background: {sel_bg}; border: 1px solid rgba(5,150,105,0.55); }}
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
QPushButton#roundBtn:hover {{ border-color: rgba(5,150,105,0.5); }}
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
QPushButton#lockChip:hover {{ border-color: rgba(5,150,105,0.5); }}
QPushButton#lockChip:checked {{ color: white; font-weight: 600;
    border: 1px solid rgba(255,255,255,0.35); background: {primary_grad}; }}
QPushButton#pillBtn {{ background: {sel_bg};
    border: 1px solid {t['border']}; border-radius: 15px;
    padding: 6px 16px; font-size: 12.5px; font-weight: 700;
    color: {t['text']}; }}
QPushButton#pillBtn:checked {{ color: {sel_text};
    border: 1px solid rgba(5,150,105,0.55); }}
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
