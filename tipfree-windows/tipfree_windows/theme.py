"""TipsTopNetwork design tokens (brand + UI skills) as Qt stylesheet.

Dark bg #0A1F44 / surface #163468 / text #E8EEF7 / muted #8CA3BF /
accent #2196F3 / connecting #F59E0B / connected #22C55E / error #FF3344.
Light bg #F6F8FB / surface #FFFFFF / text #0E1A2B / muted #5B718C /
connected #16A34A. Card radius 20, inner 14-16, pill chips, hairline
borders, Liquid-Glass finish approximated with layered gradients.
"""

from __future__ import annotations

TOKENS = {
    "dark": dict(bg="#0A1F44", bg2="#071A3A", surface="#163468",
                 surface2="#1B3D78", elevated="#26508F", text="#E8EEF7",
                 muted="#8CA3BF", accent="#2196F3", cyan="#22D3EE",
                 connecting="#F59E0B", connected="#22C55E", error="#FF3344",
                 border="rgba(255,255,255,0.12)", input="#0B2A5B",
                 disc1="#7FC4FF", disc2="#2F7FE0", disc3="#174A9E",
                 ring="#FF8A1E"),
    "light": dict(bg="#F6F8FB", bg2="#EAF1FA", surface="#FFFFFF",
                  surface2="#F0F5FC", elevated="#DCE9F8", text="#0E1A2B",
                  muted="#5B718C", accent="#2196F3", cyan="#0891B2",
                  connecting="#F59E0B", connected="#16A34A", error="#FF3344",
                  border="rgba(14,26,43,0.14)", input="#FFFFFF",
                  disc1="#7FC4FF", disc2="#2F7FE0", disc3="#174A9E",
                  ring="#FF8A1E"),
}


def stylesheet(theme: str, lang: str) -> str:
    t = TOKENS.get(theme, TOKENS["dark"])
    font = "Vazirmatn, Rubik, Segoe UI, sans-serif" if lang == "fa" \
        else "Rubik, Segoe UI, sans-serif"
    return f"""
* {{ font-family: {font}; color: {t['text']}; }}
QMainWindow, QWidget#root, QDialog {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:1,
    stop:0 {t['bg']}, stop:1 {t['bg2']}); }}
QWidget#sidebar {{ background: qlineargradient(x1:0,y1:0,x2:0,y2:1,
    stop:0 {t['surface']}, stop:1 {t['bg2']});
    border-left: 1px solid {t['border']}; border-right: 1px solid {t['border']}; }}
QLabel#brandName {{ font-size: 19px; font-weight: 800; }}
QLabel#brandSub {{ font-size: 10px; color: {t['muted']}; letter-spacing: 2px; }}
QLabel#pageTitle {{ font-size: 26px; font-weight: 800; }}
QLabel#pageHint {{ font-size: 12px; color: {t['muted']}; }}
QLabel#cardTitle {{ font-size: 14px; font-weight: 700; }}
QLabel#cardHint {{ font-size: 11px; color: {t['muted']}; }}
QLabel#cardValue {{ font-size: 20px; font-weight: 800; }}
QLabel#stateLabel {{ font-size: 26px; font-weight: 800; }}
QLabel#muted {{ color: {t['muted']}; font-size: 11px; }}
QFrame#card {{ background: qlineargradient(x1:0,y1:0,x2:0,y2:1,
    stop:0 {t['surface2']}, stop:1 {t['surface']});
    border: 1px solid {t['border']}; border-radius: 20px; }}
QFrame#stepsCard {{ background: {t['surface']}; border: 1px solid {t['border']};
    border-radius: 16px; }}
QPushButton {{ background: {t['surface2']}; border: 1px solid {t['border']};
    border-radius: 14px; padding: 8px 14px; font-weight: 600; }}
QPushButton:hover {{ border-color: {t['accent']}; }}
QPushButton#primary {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 {t['accent']}, stop:1 {t['cyan']}); color: white; border: none;
    border-radius: 16px; padding: 10px 18px; }}
QPushButton#nav {{ text-align: left; background: transparent; border: none;
    border-radius: 14px; padding: 11px 14px; font-size: 13px; font-weight: 600; }}
QPushButton#nav:checked {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 rgba(33,150,243,0.35), stop:1 rgba(34,211,238,0.12));
    border: 1px solid rgba(33,150,243,0.55); }}
QPushButton#engine {{ background: transparent; border: none; border-radius: 12px;
    padding: 8px 6px; font-size: 12px; font-weight: 700; color: {t['muted']}; }}
QPushButton#engine:checked {{ background: qlineargradient(x1:0,y1:0,x2:1,y2:0,
    stop:0 {t['accent']}, stop:1 {t['cyan']}); color: white; }}
QPushButton#segment {{ background: transparent; border: none; border-radius: 12px;
    padding: 8px 10px; font-weight: 700; color: {t['muted']}; }}
QPushButton#segment:checked {{ background: {t['accent']}; color: white; }}
QPushButton#disc {{ border-radius: 84px; color: white; font-size: 19px;
    font-weight: 800; border: 3px solid {t['ring']};
    background: qradialgradient(cx:0.38, cy:0.32, radius:0.95,
    stop:0 {t['disc1']}, stop:0.55 {t['disc2']}, stop:1 {t['disc3']}); }}
QPushButton#disc[state="connecting"] {{ border-color: {t['connecting']}; }}
QPushButton#disc[state="connected"] {{ border-color: {t['connected']}; }}
QPushButton#disc[state="error"] {{ border-color: {t['error']}; }}
QComboBox, QSpinBox, QLineEdit {{ background: {t['input']};
    border: 1px solid {t['border']}; border-radius: 12px; padding: 7px 10px; }}
QComboBox QAbstractItemView {{ background: {t['surface']};
    selection-background-color: {t['accent']}; }}
QListWidget, QPlainTextEdit {{ background: {t['input']};
    border: 1px solid {t['border']}; border-radius: 14px; padding: 6px; }}
QCheckBox {{ spacing: 8px; font-weight: 600; }}
QScrollArea {{ border: none; background: transparent; }}
QScrollArea > QWidget > QWidget {{ background: transparent; }}
QStackedWidget {{ background: transparent; }}
QScrollBar:vertical {{ width: 8px; background: transparent; }}
QScrollBar::handle:vertical {{ background: {t['elevated']}; border-radius: 4px; }}
QToolTip {{ background: {t['surface']}; border: 1px solid {t['border']}; }}
"""
