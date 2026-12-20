"""Premium light/minimal TipsTopNetwork design (Armin-approved preview
2026-12-19) as Qt stylesheet + tokens.

Light is the hero: #F4F7FB->#EAF1F9 gradient with a soft blue glow,
frosted white cards (rgba .82, hairline border, layered shadow,
specular top edge), deep-navy dark twin at the same quality.
Qt widgets have no backdrop-filter, so frosted glass is compensated
with semi-transparent cards over the fixed gradient/glow background
painted by widgets.RootWidget (plus Mica on Windows 11 when the OS
offers it — see ui._apply_mica). Tokens mirror the approved preview
HTML exactly; brand law (logo, Vazirmatn/Rubik, no icon fonts) holds.
"""

from __future__ import annotations

TOKENS = {
    "light": dict(
        bg="#F4F7FB", bg2="#EAF1F9", surface="rgba(255,255,255,0.82)",
        surface_solid="#FFFFFF", surface2="rgba(255,255,255,0.60)",
        elevated="#DCE9F8", text="#0E1A2B", muted="#5B718C",
        faint="#8CA3BF", accent="#2196F3", cyan="#22D3EE",
        connecting="#F59E0B", connected="#16A34A", error="#FF3344",
        border="rgba(14,26,43,0.08)", border2="rgba(14,26,43,0.05)",
        input="#FFFFFF", track="rgba(14,26,43,0.07)",
        side="rgba(255,255,255,0.66)", glow="rgba(33,150,243,0.16)",
        glow2="rgba(34,211,238,0.10)", word1="#0E1A2B",
        disc1="#A9D8FF", disc2="#2F7FE0", disc3="#174A9E", ring="#FF8A1E",
        shadow="rgba(14,42,90,0.16)"),
    "dark": dict(
        bg="#0A1F44", bg2="#071733", surface="rgba(22,52,104,0.62)",
        surface_solid="#163468", surface2="rgba(22,52,104,0.42)",
        elevated="#26508F", text="#E8EEF7", muted="#8CA3BF",
        faint="#5F7CA3", accent="#2196F3", cyan="#22D3EE",
        connecting="#F59E0B", connected="#22C55E", error="#FF3344",
        border="rgba(255,255,255,0.10)", border2="rgba(255,255,255,0.06)",
        input="rgba(5,16,28,0.45)", track="rgba(255,255,255,0.08)",
        side="rgba(10,28,64,0.55)", glow="rgba(33,150,243,0.22)",
        glow2="rgba(34,211,238,0.12)", word1="#FFFFFF",
        disc1="#A9D8FF", disc2="#2F7FE0", disc3="#174A9E", ring="#FF8A1E",
        shadow="rgba(0,0,0,0.45)"),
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
    font = "Vazirmatn, Rubik, Segoe UI, sans-serif" if lang == "fa" \
        else "Rubik, Vazirmatn, Segoe UI, sans-serif"
    return f"""
* {{ font-family: {font}; color: {t['text']}; font-size: 13px; }}
QMainWindow, QDialog {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:1,
    stop:0 {t['bg']}, stop:1 {t['bg2']}); }}
QWidget#sidebar {{ background: {t['side']};
    border-left: 1px solid {t['border2']};
    border-right: 1px solid {t['border2']}; }}
QLabel#brandName {{ font-family: Rubik, Vazirmatn, sans-serif;
    font-size: 19px; font-weight: 700; color: {t['word1']}; }}
QLabel#brandSub {{ font-family: Rubik, sans-serif; font-size: 9px;
    font-weight: 600; color: {t['faint']}; letter-spacing: 3px; }}
QLabel#sectionLabel {{ font-size: 11px; font-weight: 700;
    color: {t['faint']}; }}
QLabel#pageTitle {{ font-size: 27px; font-weight: 700; }}
QLabel#pageHint {{ font-size: 13px; color: {t['muted']}; }}
QLabel#cardTitle {{ font-size: 14px; font-weight: 700; }}
QLabel#cardHint {{ font-size: 12px; color: {t['muted']}; }}
QLabel#cardValue {{ font-family: Rubik, Vazirmatn, sans-serif;
    font-size: 21px; font-weight: 700; }}
QLabel#bigValue {{ font-family: Rubik, Vazirmatn, sans-serif;
    font-size: 30px; font-weight: 700; }}
QLabel#stateLabel {{ font-size: 31px; font-weight: 700;
    color: {t['accent']}; }}
QLabel#muted {{ color: {t['muted']}; font-size: 12px; }}
QLabel#statusPill {{ background: {t['surface']};
    border: 1px solid {t['border']}; border-radius: 15px;
    padding: 6px 14px; font-size: 12px; font-weight: 600; }}
QLabel#chip {{ background: rgba(33,150,243,0.12); color: {t['accent']};
    border: 1px solid rgba(33,150,243,0.26); border-radius: 12px;
    padding: 4px 11px; font-size: 11px; font-weight: 600; }}
QLabel#exitPill {{ background: {t['surface2']};
    border: 1px solid {t['border']}; border-radius: 15px;
    padding: 7px 14px; font-size: 13px; font-weight: 600; }}
QFrame#card, QFrame#heroCard {{ background: {t['surface']};
    border: 1px solid {t['border']}; border-radius: 20px; }}
QFrame#stepsCard {{ background: {t['surface']};
    border: 1px solid {t['border']}; border-radius: 16px; }}
QFrame#iconWell {{ background: rgba(33,150,243,0.12);
    border: 1px solid rgba(33,150,243,0.24); border-radius: 10px; }}
QPushButton {{ background: {t['surface2']};
    border: 1px solid {t['border']}; border-radius: 13px;
    padding: 9px 16px; font-weight: 600; }}
QPushButton:hover {{ border-color: rgba(33,150,243,0.45); }}
QPushButton:pressed {{ background: {t['track']}; }}
QPushButton#primary {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 #2196F3, stop:1 #1B7FD4); color: white; border: none;
    border-radius: 13px; padding: 10px 18px; font-weight: 600; }}
QPushButton#primary:hover {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 #2FA5F8, stop:1 #2196F3); }}
QPushButton#nav {{ text-align: left; background: transparent; border: none;
    border-radius: 12px; padding: 10px 12px; font-size: 14px;
    font-weight: 500; color: {t['muted']}; }}
QPushButton#nav:hover {{ color: {t['text']}; background: {t['track']}; }}
QPushButton#nav:checked {{ color: white; font-weight: 600;
    background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 #2196F3, stop:1 #1B7FD4); border: none; }}
QPushButton#engine {{ text-align: left; background: transparent;
    border: 1px solid transparent; border-radius: 12px;
    padding: 9px 12px; font-size: 13px; font-weight: 500;
    color: {t['muted']}; }}
QPushButton#engine:hover {{ color: {t['text']}; }}
QPushButton#engine:checked {{ color: {t['text']}; font-weight: 600;
    background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 rgba(33,150,243,0.16), stop:1 rgba(34,211,238,0.10));
    border: 1px solid rgba(33,150,243,0.28); }}
QFrame#segmentTrack {{ background: {t['track']}; border: none;
    border-radius: 13px; }}
QPushButton#segment {{ background: transparent; border: none;
    border-radius: 10px; padding: 8px 6px; font-size: 13px;
    font-weight: 500; color: {t['muted']}; }}
QPushButton#segment:checked {{ color: white; font-weight: 600;
    background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 #2196F3, stop:1 #1B7FD4); }}
QPushButton#roundBtn {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:1,
    stop:0 #2FA5F8, stop:1 #1773C9); color: white;
    border: 1px solid rgba(245,158,11,0.55); border-radius: 23px;
    font-size: 14px; font-weight: 700; padding: 0px; }}
QPushButton#roundBtn:hover {{ border-color: rgba(245,158,11,0.9); }}
QPushButton#dataFolder {{ background: {t['surface2']};
    border: 1px solid {t['border']}; border-radius: 12px;
    padding: 9px 12px; font-size: 12px; color: {t['muted']};
    text-align: left; }}
QPushButton#dataFolder:hover {{ color: {t['text']};
    border-color: rgba(33,150,243,0.40); }}
QComboBox, QSpinBox, QLineEdit {{ background: {t['input']};
    border: 1px solid {t['border']}; border-radius: 12px;
    padding: 8px 12px; font-size: 13px; }}
QComboBox:focus, QSpinBox:focus, QLineEdit:focus {{
    border-color: {t['accent']}; }}
QComboBox::drop-down {{ border: none; width: 22px; }}
QComboBox QAbstractItemView {{ background: {t['surface_solid']};
    border: 1px solid {t['border']}; border-radius: 12px;
    selection-background-color: rgba(33,150,243,0.18);
    selection-color: {t['text']}; }}
QListWidget, QPlainTextEdit {{ background: {t['input']};
    border: 1px solid {t['border']}; border-radius: 14px; padding: 6px; }}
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

/* --- Magic wizard + per-engine settings + SNI scanner, rebuilt
   2026-12-20 after Armin rejected the first pass ("not pretty, not
   like our main panel design"). These two pages now reuse the exact
   approved home language and nothing else: card = QFrame#card
   (frosted surface, hairline border, radius 20), icon well =
   QFrame#iconWell, primary = QPushButton#primary (solid brand-blue
   gradient, raised with a drop shadow in ui.py), engine choice =
   home segment/sidebar pill (track fill idle, brand blue checked),
   probe/field rows = home inner surface, winner/on = the soft
   connected green of the connected home. No orange-blue gradient,
   no flat bespoke card. Scoped via dedicated object names. --- */
QFrame#premiumCard {{ background: {t['surface']};
    border: 1px solid {t['border']}; border-radius: 20px; }}
QFrame#innerPanel {{ background: {t['surface2']};
    border: 1px solid {t['border']}; border-radius: 16px; }}
QFrame#fieldRow {{ background: {t['surface2']};
    border: 1px solid {t['border']}; border-radius: 14px; }}
QFrame#probeRow {{ background: {t['surface2']};
    border: 1px solid {t['border']}; border-radius: 14px; }}
QFrame#probeRowBest {{ background: rgba(34,197,94,0.12);
    border: 1px solid rgba(34,197,94,0.45); border-radius: 14px; }}
QFrame#iconWellBig {{ background: rgba(33,150,243,0.12);
    border: 1px solid rgba(33,150,243,0.24); border-radius: 10px; }}
QLabel#premiumTitle {{ font-size: 18px; font-weight: 700; }}
QLabel#premiumHint {{ font-size: 12px; color: {t['muted']}; }}
QLabel#fieldLabel {{ font-size: 13px; font-weight: 600; }}
QLabel#fieldHint {{ font-size: 11px; color: {t['muted']}; }}
QLabel#probeName {{ font-size: 13px; font-weight: 600; }}
QLabel#probeNameBest {{ font-size: 13px; font-weight: 700;
    color: {t['connected']}; }}
QLabel#probeMs {{ font-family: Rubik, sans-serif; font-size: 12px;
    font-weight: 700; color: {t['connected']};
    background: rgba(34,197,94,0.14);
    border: 1px solid rgba(34,197,94,0.35); border-radius: 15px;
    padding: 5px 12px; }}
QLabel#probeFail {{ font-size: 12px; font-weight: 700; color: {t['error']};
    background: rgba(255,51,68,0.10);
    border: 1px solid rgba(255,51,68,0.30); border-radius: 15px;
    padding: 5px 12px; }}
QLabel#stepDot {{ background: {t['surface']}; color: {t['muted']};
    border: 1px solid {t['border']}; border-radius: 14px;
    font-size: 12px; font-weight: 700; }}
QLabel#stepDotOn {{ color: white; border: 1px solid #1B7FD4;
    border-radius: 14px; font-size: 12px; font-weight: 700;
    background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 #2196F3, stop:1 #1B7FD4); }}
QPushButton#choiceCard {{ background: {t['track']};
    border: 1px solid {t['border']}; border-radius: 12px;
    padding: 10px 10px; font-size: 13px; font-weight: 600;
    color: {t['muted']}; }}
QPushButton#choiceCard:hover {{ color: {t['text']};
    border-color: rgba(33,150,243,0.45); }}
QPushButton#choiceCard:checked {{ color: white; font-weight: 600;
    border: 1px solid #1B7FD4;
    background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 #2196F3, stop:1 #1B7FD4); }}
QPushButton#wizardCheck {{ background: {t['surface2']};
    border: 1px solid {t['border']}; border-radius: 14px;
    padding: 13px 16px; font-size: 13px; font-weight: 600;
    color: {t['text']}; text-align: left; }}
QPushButton#wizardCheck:hover {{ border-color: rgba(33,150,243,0.45); }}
QPushButton#wizardCheck:checked {{ color: {t['connected']};
    font-weight: 700; background: rgba(34,197,94,0.14);
    border: 1px solid rgba(34,197,94,0.50); }}
QPushButton#magicPrimary {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 #2196F3, stop:1 #1B7FD4); color: white; border: none;
    border-radius: 13px; padding: 10px 18px; font-size: 14px;
    font-weight: 600; }}
QPushButton#magicPrimary:hover {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 #2FA5F8, stop:1 #2196F3); }}
QPushButton#magicPrimary:disabled {{ background: {t['track']};
    color: {t['faint']}; }}
QPushButton#wizardBack:disabled {{ background: {t['track']};
    color: {t['faint']}; border: 1px solid {t['border2']}; }}
QComboBox#premiumInput, QSpinBox#premiumInput, QLineEdit#premiumInput {{
    background: {t['input']}; border: 1px solid {t['border']};
    border-radius: 12px; padding: 8px 12px; font-size: 13px;
    font-weight: 500; }}
QComboBox#premiumInput:focus, QSpinBox#premiumInput:focus,
QLineEdit#premiumInput:focus {{ border-color: {t['accent']}; }}
"""
