"""Theme tokens and shared styles for the dashboard quick controls."""

from string import Template

from .fonts import DASHBOARD_HEADING_QSS, DASHBOARD_LABEL_QSS, dashboard_text_color
from .theme import XRAY_DASHBOARD


SWITCH_MS = 200
PALETTES = {
    "xray": {
        "surface": XRAY_DASHBOARD["surface"], "tile": XRAY_DASHBOARD["surface"], "border": XRAY_DASHBOARD["border"],
        "hover": XRAY_DASHBOARD["gradient"], "hover_border": XRAY_DASHBOARD["active_track"],
        "action": XRAY_DASHBOARD["gradient"], "icon": XRAY_DASHBOARD["accent"], "muted_icon": XRAY_DASHBOARD["accent"],
        "text": "#E3EDF7", "secondary": XRAY_DASHBOARD["secondary"],
        "track_off": XRAY_DASHBOARD["border"], "track_on": XRAY_DASHBOARD["active_track"],
        "thumb_off": XRAY_DASHBOARD["secondary"], "thumb_on": "#FFFFFF",
        "dropdown_surface": XRAY_DASHBOARD["surface"], "dropdown_border": XRAY_DASHBOARD["border"],
        "dropdown_focus": XRAY_DASHBOARD["accent"],
        "radius": 8,
    },
    "direct": {
        "surface": "#131E3C", "tile": "#1B2B52", "border": "#293452",
        "hover": "#1E2947", "hover_border": "#3D5A80", "action": "#16294D",
        "icon": "#00DAF3", "muted_icon": "#89919D", "text": "#DAE2FF", "secondary": "#BFC7D4",
        "track_off": "#293452", "track_on": "#2196F3", "thumb_off": "#BFC7D4", "thumb_on": "#FFFFFF",
        "radius": 9,
    },
    "pow": {
        "surface": "#0F1A37", "tile": "#131E3C", "border": "#293452",
        "hover": "#1E2947", "hover_border": "#404752", "action": "#10324A",
        "icon": "#00DAF3", "muted_icon": "#89919D", "text": "#DAE2FF", "secondary": "#BFC7D4",
        "track_off": "#293452", "track_on": "#00A0BB", "thumb_off": "#BFC7D4", "thumb_on": "#FFFFFF",
        "dropdown_surface": "#0F1A37", "dropdown_border": "#293452", "dropdown_focus": "#00A0BB",
        "dropdown_hover": "#1E2947", "dropdown_text": "#DAE2FF",
        "radius": 8,
    },
}

_TILE_SELECTORS = (
    "QFrame#toggleOption", "QFrame#proxyModeOption[active]", "QFrame#tunModeOption[active]",
    "QFrame#gatewayModeOption[state]", "QFrame#carrierControl",
)
_TILE_PREFIX = "QFrame#quickControls "

_STYLE = Template("""
QFrame#quickControls { background: $surface; border-color: $border; border-radius: 24px; }
QLabel#quickControlsTitle { color: $text; $heading_font }
QLabel#quickControlsStamp { color: $secondary; font-size: 10px; }
$tiles { background: $tile_fill; border: 1px solid $border; border-radius: ${radius}px; }
$hover_tiles { background: $hover; border-color: $hover_border; }
QFrame#quickControls QPushButton#advancedButton { padding: 0 11px; border-radius: ${radius}px; border-color: $border; background: qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 $tile,stop:1 $action); color: $text; $label_font }
QFrame#quickControls QPushButton#advancedButton:hover { background: qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 $hover,stop:1 $action); border-color: $hover_border; }
QFrame#quickControls QPushButton#advancedButton:focus { border-color: $icon; }
QFrame#quickControls QLabel#controlLabel { color: $text; $label_font }
""")

_DROPDOWN_STYLE = Template("""
QFrame#quickControls QComboBox#carrierModeCombo { color: $dropdown_text; background: $dropdown_surface; border: 1px solid $dropdown_border; border-radius: 6px; $label_font min-height: 0; padding: 0 0 0 8px; }
QFrame#quickControls QComboBox#carrierModeCombo:hover, QFrame#quickControls QComboBox#carrierModeCombo:focus { background: $dropdown_hover; border-color: $dropdown_focus; }
QFrame#quickControls QComboBox#carrierModeCombo::drop-down { width: 20px; }
QFrame#quickControls QComboBox#carrierModeCombo::down-arrow { width: 11px; height: 11px; }
""")

_XRAY_DETAILS_STYLE = Template("""
QFrame#quickControls QToolButton#gatewayDevicesBadge { min-width: 0; padding: 0 2px; color: $secondary; background: transparent; border: 1px solid transparent; border-radius: 6px; }
QFrame#quickControls QToolButton#gatewayDevicesBadge:hover, QFrame#quickControls QToolButton#gatewayDevicesBadge:focus { background: $gradient; border-color: $border; }
QFrame#quickControls QComboBox#carrierModeCombo::down-arrow { image: none; }
QFrame#quickControls QComboBox#carrierModeCombo QAbstractItemView { background: $surface; border-color: $border; selection-background-color: $border; selection-color: $accent; }
""")


def style(engine):
    palette = PALETTES[engine]
    secondary = dashboard_text_color(palette["secondary"]).name()
    tile_fill = palette["tile"]
    if engine == "xray":
        tile_fill = f"qlineargradient(x1:0,y1:0,x2:1,y2:1,stop:0 {palette['action']},stop:1 {tile_fill})"
    stylesheet = _STYLE.substitute(
        palette,
        text=dashboard_text_color(palette["text"]).name(),
        secondary=secondary,
        heading_font=DASHBOARD_HEADING_QSS,
        label_font=DASHBOARD_LABEL_QSS,
        tile_fill=tile_fill,
        tiles=", ".join(_TILE_PREFIX + tile for tile in _TILE_SELECTORS),
        hover_tiles=", ".join(_TILE_PREFIX + tile + ":hover" for tile in _TILE_SELECTORS),
    )
    if "dropdown_surface" in palette:
        stylesheet += _DROPDOWN_STYLE.substitute(
            palette,
            dropdown_hover=palette.get("dropdown_hover", palette["hover"]),
            dropdown_text=dashboard_text_color(palette.get("dropdown_text", palette["text"])).name(),
            label_font=DASHBOARD_LABEL_QSS,
        )
    if engine == "xray":
        stylesheet += _XRAY_DETAILS_STYLE.substitute(XRAY_DASHBOARD, secondary=secondary)
    return stylesheet
