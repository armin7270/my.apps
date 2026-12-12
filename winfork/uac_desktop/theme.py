"""Engine themes for the desktop UI.

The Aurora design system (Google Stitch export) is the app-wide look: deep
navy glass surfaces, brand blue #2196F3 with violet/cyan accents, in a dark
and a light variant selected by the theme mode (dark / light / system).
AURORA_DARK / AURORA_LIGHT hold the tokens; per-engine identity survives as
accent tints on the shared glass base — Xray blue, TIP PoW cyan/violet via
the POW_PALETTE remap targets, TIP Direct via DIRECT_PALETTE(_LIGHT).

All PoW tunables live in POW_PALETTE.
"""

from __future__ import annotations

import colorsys
import re
from functools import lru_cache

XRAY_BLUE = "#7EE4FF"
XRAY_HUD_BLUE = "#2196F3"

#: TipsTopNetwork brand accent (Android parity; Panel/SSH accents below are
#: the Android engine-rail values, verbatim).
BRAND_ACCENT = "#2196F3"

#: Per-engine accent for the Android-style engine rail (engine_switch.py).
#: Keys are engine ids; "auto" is the Auto-mode toggle, not an engine.
#: Serverless is deliberately absent (removed by user order).
ENGINE_ACCENTS = {
    "auto": BRAND_ACCENT,
    "xray": "#7EE4FF",
    "geph": "#29B6F6",
    "direct": "#64B5F6",
    "panel": "#1E88E5",
    "ssh": "#1565C0",
    "pow": "#4FC3F7",
    "tor": "#90CAF9",
}


def engine_accent(engine: str) -> str:
    return ENGINE_ACCENTS.get(engine, BRAND_ACCENT)
ENGINE_BRAND_PALETTES = {
    "xray": {
        "accent": "#7EE4FF", "surface": "#131C2E", "tint": "#12315E",
        "edge": "#1E4E79", "tray": "#0B1220", "glass": "#155E8A",
        "pill_light": "#9ECAFF", "pill_dark": "#2196F3",
    },
    "pow": {
        "accent": "#4FC3F7", "surface": "#131C2E", "tint": "#10324A",
        "edge": "#1C5568", "tray": "#0B1220", "glass": "#0F5E6B",
        "pill_light": "#9CF0FF", "pill_dark": "#00A0BB",
    },
    "direct": {
        "accent": "#64B5F6", "surface": "#131C2E", "tint": "#1B2B52",
        "edge": "#37477A", "tray": "#0B1220", "glass": "#2A3F6E",
        "pill_light": "#90CAF9", "pill_dark": "#1565C0",
    },
    # Rail engines whose backends land separately (Panel/SSH) or live on
    # the More Engines page (Geph/Tor): brand-card palettes so brand_style()
    # and _sync_brand never KeyError when a parent sets engine_mode to them.
    "panel": {
        "accent": "#1E88E5", "surface": "#131C2E", "tint": "#12315E",
        "edge": "#1E4E79", "tray": "#0B1220", "glass": "#155E8A",
        "pill_light": "#90CAF9", "pill_dark": "#1565C0",
    },
    "ssh": {
        "accent": "#1565C0", "surface": "#131C2E", "tint": "#10294D",
        "edge": "#1B4066", "tray": "#0B1220", "glass": "#14456E",
        "pill_light": "#90CAF9", "pill_dark": "#0D47A1",
    },
    "geph": {
        "accent": "#29B6F6", "surface": "#131C2E", "tint": "#0F3049",
        "edge": "#1C5568", "tray": "#0B1220", "glass": "#0F5E6B",
        "pill_light": "#80DEEA", "pill_dark": "#00838F",
    },
    "tor": {
        "accent": "#90CAF9", "surface": "#131C2E", "tint": "#1B2B52",
        "edge": "#37477A", "tray": "#0B1220", "glass": "#2A3F6E",
        "pill_light": "#90CAF9", "pill_dark": "#1565C0",
    },
    "auto": {
        "accent": "#2196F3", "surface": "#131C2E", "tint": "#12315E",
        "edge": "#1E4E79", "tray": "#0B1220", "glass": "#155E8A",
        "pill_light": "#90CAF9", "pill_dark": "#1565C0",
    },
}

XRAY_DASHBOARD = {
    "surface": "#131C2E",
    "gradient": "#0B1220",
    "border": "rgba(255,255,255,0.10)",
    "accent": "#2196F3",
    "secondary": "#8CA3BF",
    "icon_tile": "#131C2E",
    "active_track": "#2196F3",
}

# Single source of truth for the TIP PoW look. Change values here, or call
# set_palette(...), to retune the whole PoW UI. Aurora retarget: the navy
# surface family stays; accents move from mint to the Aurora cyan/violet
# pair (brand blue) so PoW reads as the cyan-violet engine tint.
POW_PALETTE: dict = {
    # Accents (Aurora: Connect gradient #2196F3, eyebrows cyan,
    # status dot cyan, brand "PoW" violet).
    "accent": "#4fc3f7",
    "accent2": "#2196f3",
    "brand_accent": "#2196f3",
    "accent_hue": 192.0,        # cyan-side accents -> Aurora cyan-blue
    "accent_hue_alt": 258.0,    # blue-side accents -> violet (2nd gradient stop)
    "accent_sat": 0.95,         # saturation multiplier for accents
    # Surfaces (mockup: window #050d14, sidebar #0c1823, cards #0d1a28..#101e2a,
    # inputs #0a151f) - navy, but calmer than the cyber theme.
    "surface_hue": 208.0,
    "surface_sat_max": 0.55,
    "surface_light": 0.82,      # lightness multiplier for card fills
    # Teal-tinted dark fills (mockup icon tiles #0d2e2f, nav highlight
    # #0d3635): keep their own teal hue, just calmer.
    "tint_sat": 0.70,
    # Hairline borders / low-alpha accent strokes (mockup card edge #1d2e3c):
    # neutral blue-grey instead of tinted green.
    "hairline": "#8ca3bf",
    "hairline_alpha_max": 0.60,  # translucent accents -> neutral, never green
    # Brand cube faces.
    "cube_top": "#ffffff",
    "cube_left": "#35b6e9",
    "cube_right": "#c9efff",
    "cube_hole": "#071a3a",
}

# Aurora token sets (Stitch DESIGN.md). Keys match what the stylesheet
# templates consume: ui.COLOR_TOKENS names plus the direct_theme palette
# roles; extra roles (card/chip/selected/on_accent/aurora_image) feed the
# shell and later phases.
AURORA_DARK = {
    "background": "#06122F", "bgsoft": "#0A1836",
    "surface": "#0F1A37", "surface2": "#131E3C",
    "border": "rgba(255,255,255,0.16)", "borderstrong": "rgba(158,202,255,0.55)",
    "accent": "#2196F3", "accent2": "#00A0BB",
    "accent_violet": "#2196F3", "accent_cyan": "#22D3EE", "purple": "#2196F3",
    "success": "#3CF0AF", "warning": "#FFD166", "danger": "#FFB4AB",
    "muted": "#89919D", "text": "#DAE2FF", "secondary": "#BFC7D4",
    "sidebar": "rgba(15,26,55,0.72)", "card": "rgba(19,30,60,0.62)",
    "card_raised": "rgba(30,41,71,0.70)", "well": "rgba(41,52,82,0.75)",
    "chip": "rgba(255,255,255,0.08)", "selected": "rgba(33,150,243,0.18)",
    "on_accent": "#FFFFFF", "hairline": "#404752",
    "aurora_image": "aurora-dark.png",
}

AURORA_LIGHT = {
    "background": "#F7FAFE", "bgsoft": "#FFFFFF",
    "surface": "#FFFFFF", "surface2": "#F1F4F8",
    "border": "rgba(15,23,42,0.10)", "borderstrong": "rgba(0,97,164,0.55)",
    "accent": "#0061A4", "accent2": "#00A48D",
    "accent_violet": "#2196F3", "accent_cyan": "#22D3EE", "purple": "#2196F3",
    "success": "#0E9F6E", "warning": "#B45309", "danger": "#BA1A1A",
    "muted": "#707883", "text": "#0F172A", "secondary": "#475569",
    "sidebar": "rgba(255,255,255,0.65)", "card": "rgba(255,255,255,0.62)",
    "card_raised": "rgba(255,255,255,0.78)", "well": "rgba(255,255,255,0.45)",
    "chip": "rgba(15,23,42,0.05)", "selected": "rgba(33,150,243,0.14)",
    "on_accent": "#FFFFFF", "hairline": "#BFC7D4",
    "aurora_image": "aurora-light.png",
}

# Orbital Glass token sets (Stitch Concept A, chosen 2026-12-09 — the same
# design Android ships as AppTheme.ORBITAL). Same keys as AURORA_*; these are
# now the default skin for both theme modes (see aurora_palette()).
ORBITAL_DARK = {
    "background": "#0B1220", "bgsoft": "#0E1B33",
    "surface": "rgba(24,38,64,0.86)", "surface2": "rgba(30,47,78,0.88)",
    "border": "rgba(99,176,255,0.24)", "borderstrong": "rgba(33,150,243,0.55)",
    "accent": "#2196F3", "accent2": "#22D3EE",
    "accent_violet": "#2196F3", "accent_cyan": "#22D3EE", "purple": "#2196F3",
    "success": "#22C55E", "warning": "#F59E0B", "danger": "#FF3344",
    "muted": "#8CA3BF", "text": "#E8EEF7", "secondary": "#8CA3BF",
    "sidebar": "rgba(19,30,52,0.88)", "card": "rgba(24,38,64,0.82)",
    "card_raised": "rgba(32,50,84,0.90)", "well": "rgba(8,16,32,0.72)",
    "chip": "rgba(255,255,255,0.10)", "selected": "rgba(33,150,243,0.18)",
    "on_accent": "#FFFFFF", "hairline": "rgba(255,255,255,0.08)",
    "aurora_image": "aurora-dark.png",
}

ORBITAL_LIGHT = {
    "background": "#E9F1FB", "bgsoft": "#DCE9F8",
    "surface": "rgba(255,255,255,0.78)", "surface2": "rgba(244,249,255,0.88)",
    "border": "rgba(33,150,243,0.22)", "borderstrong": "rgba(33,150,243,0.55)",
    "accent": "#2196F3", "accent2": "#22D3EE",
    "accent_violet": "#2196F3", "accent_cyan": "#22D3EE", "purple": "#2196F3",
    "success": "#16A34A", "warning": "#F59E0B", "danger": "#FF3344",
    "muted": "#575F6A", "text": "#0E1A2B", "secondary": "#575F6A",
    "sidebar": "rgba(255,255,255,0.72)", "card": "rgba(255,255,255,0.74)",
    "card_raised": "rgba(255,255,255,0.90)", "well": "rgba(219,233,248,0.72)",
    "chip": "rgba(255,255,255,0.60)", "selected": "rgba(33,150,243,0.14)",
    "on_accent": "#FFFFFF", "hairline": "rgba(14,26,43,0.06)",
    "aurora_image": "aurora-light.png",
}

#: Connection-state colours (Android UacTheme.colorsFor, verbatim).
ORBITAL_STATE_COLORS = {
    "dark": {"connected": "#22C55E", "connecting": "#F59E0B",
             "disconnecting": "#FBBF24", "disconnected": "#2196F3",
             "error": "#FF3344"},
    "light": {"connected": "#16A34A", "connecting": "#F59E0B",
              "disconnecting": "#D97706", "disconnected": "#2196F3",
              "error": "#FF3344"},
}


def orbital_state_color(state: str, mode: str | None = None) -> str:
    colors = ORBITAL_STATE_COLORS["light" if (mode or effective_mode()) == "light" else "dark"]
    return colors.get(state, colors["disconnected"])


DIRECT_PALETTE = {
    "background": "#0B1220",
    "surface": "#131C2E",
    "border": "rgba(255,255,255,0.10)",
    "primary": "#2196F3",
    "accent": "#64B5F6",
    "text": "#E8EEF7",
    "secondary": "#8CA3BF",
    "sidebar": "#131C2E",
    "raised": "#131C2E",
    "selected": "rgba(33,150,243,0.18)",
    "ember_border": "rgba(33,150,243,0.55)",
    "steel": "#8CA3BF",
    "orb_shell": "rgba(19,28,46,0.35)",
}

DIRECT_PALETTE_LIGHT = {
    "background": "#F6F8FB",
    "surface": "#FFFFFF",
    "border": "rgba(14,26,43,0.08)",
    "primary": "#2196F3",
    "accent": "#64B5F6",
    "text": "#0E1A2B",
    "secondary": "#5B718C",
    "sidebar": "#FFFFFF",
    "raised": "#FFFFFF",
    "selected": "rgba(33,150,243,0.14)",
    "ember_border": "rgba(33,150,243,0.55)",
    "steel": "#5B718C",
    "orb_shell": "rgba(255,255,255,0.45)",
}

IP_DETAILS_PALETTES = {
    "xray": dict(background="#0C1826", panel="#0D1F2E", wash="#133342", edge="#214657",
                 accent=XRAY_DASHBOARD["accent"], muted=XRAY_DASHBOARD["secondary"],
                 text="#EBF5FC", button_text="#071722", error="#FF9BA9"),
    "pow": dict(background="#0D1C1A", panel="#10261F", wash="#173C31", edge="#25493E",
                accent=ENGINE_BRAND_PALETTES["pow"]["accent"], muted="#A1BBB3",
                text="#EBF5FC", button_text="#092219", error="#FF9BA9"),
    "direct": dict(background="#141618", panel="#1B1D1F", wash="#322820", edge="#493B30",
                   accent=ENGINE_BRAND_PALETTES["direct"]["accent"], muted="#ABB0B8",
                   text=DIRECT_PALETTE["text"], button_text="#22160D", error="#F18A98"),
}

NETWORK_METRICS = {
    # Panel, surface gradient, matte edge, icon tile, accent, text, dim text.
    "xray": (XRAY_DASHBOARD["surface"], XRAY_DASHBOARD["gradient"], XRAY_DASHBOARD["surface"],
             XRAY_DASHBOARD["border"], XRAY_DASHBOARD["icon_tile"], XRAY_DASHBOARD["accent"], "#F1F4F9",
             XRAY_DASHBOARD["secondary"]),
    "pow": ("#0C1921", "#172832", "#11212B", "#29404C", "#173039", "#43DCBB", "#F0F6F8", "#A7B9C2"),
    "direct": ("#111214", "#202224", "#191C1E", "#303236", "#302720", DIRECT_PALETTE["primary"],
               DIRECT_PALETTE["text"], "#ABB0B8"),
}

# Rail engines without a dedicated metrics skin yet reuse the Xray tuple
# with their own accent ink, so set_engine("panel"|"ssh"|...) never KeyErrors
# before the parent integration gives them bespoke palettes.
for _rail_engine in ("panel", "ssh", "geph", "tor", "auto"):
    _base = NETWORK_METRICS["xray"]
    NETWORK_METRICS[_rail_engine] = _base[:5] + (ENGINE_ACCENTS[_rail_engine],) + _base[6:]
    IP_DETAILS_PALETTES[_rail_engine] = dict(IP_DETAILS_PALETTES["xray"],
                                             accent=ENGINE_ACCENTS[_rail_engine])
del _rail_engine, _base

#: Light-mode metrics skin (Stitch light tokens, every engine).
NETWORK_METRICS_LIGHT = (
    "#FFFFFF", "#FFFFFF", "#F6F8FB", "rgba(14,26,43,0.08)",
    "rgba(33,150,243,0.11)", "#2196F3", "#0E1A2B", "#575F6A",
)

APP_ROUTING_PALETTES = {
    "xray": {
        "background": "#07111E", "surface": "#0B1B2D", "tile": "#102437", "border": "#1E4057",
        "hover": "#152E43", "selected": "#102D39", "selected_border": "#287281",
        "accent": XRAY_DASHBOARD["accent"], "text": "#E3EDF7", "muted": "#A6BCCF",
        "vpn": "#92CAC3", "track_off": "#31465A", "thumb_on": "#E4FCFF",
    },
    "pow": {
        "background": "#0B151D", "surface": "#0E1D29", "tile": "#122431", "border": "#293D4C",
        "hover": "#192D38", "selected": "#153039", "selected_border": "#2E6959",
        "accent": ENGINE_BRAND_PALETTES["pow"]["accent"], "text": "#E5EEF5", "muted": "#A2B5C2",
        "vpn": "#9BD2C0", "track_off": "#304655", "thumb_on": "#D8FBF3",
    },
    "direct": {
        "background": DIRECT_PALETTE["background"], "surface": DIRECT_PALETTE["surface"],
        "tile": DIRECT_PALETTE["raised"], "border": "#34373A",
        "hover": "#252729", "selected": "#26211D", "selected_border": "#835334",
        "accent": ENGINE_BRAND_PALETTES["direct"]["accent"], "text": DIRECT_PALETTE["text"], "muted": "#A6ABB2",
        "vpn": "#9CC6B6", "track_off": "#383B40", "thumb_on": "#FFF2E9",
    },
}


for _rail_engine in ("panel", "ssh", "geph", "tor", "auto"):
    APP_ROUTING_PALETTES[_rail_engine] = dict(APP_ROUTING_PALETTES["xray"],
                                              accent=ENGINE_ACCENTS[_rail_engine])
del _rail_engine

def connection_wave_colors(engine):
    if engine == "pow":
        return POW_PALETTE["accent2"], POW_PALETTE["accent"]
    if engine == "xray":
        return XRAY_BLUE, XRAY_HUD_BLUE
    return ()


_STATE = {"engine": "xray", "version": 0, "theme_preference": "dark", "mode": "dark"}

THEME_MODES = ("dark", "light", "system")


def set_engine(engine: str) -> None:
    _STATE["engine"] = engine


def set_pow(enabled: bool) -> None:
    set_engine("pow" if enabled else "xray")


def is_pow() -> bool:
    return _STATE["engine"] == "pow"


def is_direct() -> bool:
    return _STATE["engine"] == "direct"


def palette_version() -> int:
    return _STATE["version"]


def accent() -> str:
    return str(POW_PALETTE["accent"])


def brand_accent() -> str:
    return str(POW_PALETTE["brand_accent"])


def set_palette(**changes) -> None:
    """Retune the PoW palette at runtime (clears derived caches)."""
    unknown = set(changes) - set(POW_PALETTE)
    if unknown:
        raise KeyError(f"unknown palette keys: {sorted(unknown)}")
    POW_PALETTE.update(changes)
    map_rgba.cache_clear()
    _STATE["version"] += 1


def system_prefers_light() -> bool:
    """Windows "apps theme" (AppsUseLightTheme); dark on any failure."""
    try:
        import winreg
        key = winreg.OpenKey(
            winreg.HKEY_CURRENT_USER,
            r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize")
        try:
            value, _ = winreg.QueryValueEx(key, "AppsUseLightTheme")
        finally:
            winreg.CloseKey(key)
        return bool(value)
    except Exception:
        return False


def theme_mode() -> str:
    """The stored preference: "dark", "light" or "system"."""
    return str(_STATE["theme_preference"])


def effective_mode() -> str:
    """The resolved mode actually painted: "dark" or "light"."""
    return str(_STATE["mode"])


def is_light() -> bool:
    return _STATE["mode"] == "light"


def set_theme_mode(preference: str) -> str:
    """Set the Dark/Light/System preference; returns the effective mode.

    Rides the set_palette() invalidation path: when the effective mode
    flips, palette_version() bumps so every style/icon cache rebuilds.
    """
    if preference not in THEME_MODES:
        raise ValueError(f"unknown theme mode: {preference!r}")
    if preference == "system":
        # Android parity (AppThemeStore): SYSTEM is coerced to DARK, never
        # resolved from the OS. Resolving it from Windows light theme made
        # the app open with light panels/disc over the dark premium
        # background (hybrid) instead of the approved dark design.
        resolved = "dark"
        preference = "dark"
    else:
        resolved = preference
    _STATE["theme_preference"] = preference
    if resolved != _STATE["mode"]:
        _STATE["mode"] = resolved
        direct_rgba.cache_clear()
        _STATE["version"] += 1
    return resolved


def aurora_palette(mode: str | None = None) -> dict:
    # Orbital Glass is the default skin (Stitch Concept A, Android parity);
    # the AURORA_* sets remain for reference/rollback.
    return ORBITAL_LIGHT if (mode or effective_mode()) == "light" else ORBITAL_DARK


def direct_palette_for(mode: str) -> dict:
    return DIRECT_PALETTE_LIGHT if mode == "light" else DIRECT_PALETTE


def direct_palette() -> dict:
    return direct_palette_for(effective_mode())


def _hex_rgb(value: str) -> tuple[int, int, int]:
    value = value.lstrip("#")
    return (int(value[0:2], 16), int(value[2:4], 16), int(value[4:6], 16))


@lru_cache(maxsize=8192)
def map_rgba(r: int, g: int, b: int, a: int = 255) -> tuple[int, int, int]:
    """Cyber colour -> PoW colour (alpha is kept by the caller)."""
    pal = POW_PALETTE
    h, l, s = colorsys.rgb_to_hls(r / 255.0, g / 255.0, b / 255.0)
    hue = h * 360.0
    if s < 0.10 or l > 0.94 or not (165.0 <= hue <= 295.0):
        return (r, g, b)
    if l < 0.24:
        if hue < 200.0:
            nh, nl, ns = hue, l, s * pal["tint_sat"]
        else:
            nh = pal["surface_hue"]
            nl = l if l < 0.07 else l * pal["surface_light"]
            ns = min(s, pal["surface_sat_max"])
    elif s >= 0.45 and l >= 0.40:
        if a < round(255 * pal["hairline_alpha_max"]):
            return _hex_rgb(pal["hairline"])
        if l > 0.78:
            return (r, g, b)   # pale tinted text stays as designed
        nh = pal["accent_hue"] if hue < 205.0 else pal["accent_hue_alt"]
        nl, ns = l, min(1.0, s * pal["accent_sat"])
    else:
        return (r, g, b)       # muted blue-grey text is already on-mockup
    rr, gg, bb = colorsys.hls_to_rgb((nh % 360.0) / 360.0, nl, ns)
    return (round(rr * 255), round(gg * 255), round(bb * 255))


def map_rgb(r: int, g: int, b: int) -> tuple[int, int, int]:
    return map_rgba(r, g, b, 255)


@lru_cache(maxsize=8192)
def direct_rgba(r: int, g: int, b: int, alpha: int = 255) -> tuple[int, int, int]:
    """Translate the shared chrome's color roles to the Direct palette."""
    palette = direct_palette()
    h, light, saturation = colorsys.rgb_to_hls(r / 255, g / 255, b / 255)
    if saturation < .10 or h * 360 < 74 or h * 360 > 326:
        return r, g, b
    if light < .27:
        if is_light():
            return _hex_rgb(palette["surface"] if palette["surface"].startswith("#")
                            else "#FFFFFF")
        shade = min(42, round(11 + 109 * light))
        return shade, shade + 1, shade + 3
    if light > .86:
        return _hex_rgb(palette["text"])
    if saturation >= .52 and .39 <= light <= .83:
        if alpha < 115:
            return _hex_rgb(palette["steel"])
        role = "primary" if light < .65 else "accent"
        return _hex_rgb(palette[role])
    return _hex_rgb(palette["secondary"])


def _hex(rgb: tuple[int, int, int]) -> str:
    return "#{:02x}{:02x}{:02x}".format(*rgb)


def map_hex(value: str, direct: bool = False) -> str:
    text = value.strip()
    if not text.startswith("#"):
        return value
    digits = text[1:]
    if len(digits) == 3:
        digits = "".join(ch * 2 for ch in digits)
    if len(digits) != 6:
        return value
    try:
        rgb = _hex_rgb(digits)
    except ValueError:
        return value
    mapper = direct_rgba if direct else map_rgba
    return _hex(mapper(*rgb))


def themed(value):
    """Colour string for the active theme (non-strings pass through)."""
    if isinstance(value, str) and (is_pow() or is_direct()):
        return map_hex(value, direct=is_direct())
    return value


_HEX_RE = re.compile(r"(?<=[\s:,(])#([0-9a-fA-F]{6}|[0-9a-fA-F]{3})\b")
_RGB_RE = re.compile(r"rgba?\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})\s*(?:,\s*([\d.]+)\s*)?\)")


def map_css(text: str, direct: bool = False) -> str:
    """Remap literal colors in the shared Qt stylesheet to an engine palette."""
    mapper = direct_rgba if direct else map_rgba

    def _hex_sub(match: re.Match) -> str:
        return map_hex("#" + match.group(1), direct=direct)

    def _rgb_sub(match: re.Match) -> str:
        r, g, b = (min(255, int(match.group(i))) for i in (1, 2, 3))
        alpha_text = match.group(4)
        if alpha_text is None:
            return "rgb({},{},{})".format(*mapper(r, g, b))
        alpha = float(alpha_text)
        alpha_255 = round(alpha * 255) if alpha <= 1.0 else round(alpha)
        nr, ng, nb = mapper(r, g, b, max(0, min(255, alpha_255)))
        return f"rgba({nr},{ng},{nb},{alpha_text})"

    return _RGB_RE.sub(_rgb_sub, _HEX_RE.sub(_hex_sub, text))


@lru_cache(maxsize=8192)
def aurora_rgba(r: int, g: int, b: int, a: int = 255, mode: str = "dark") -> tuple[int, int, int]:
    """Literal colour -> Aurora colour for the given mode (alpha kept by caller).

    Dark is the identity: the dark sheet carries Aurora through its tokens
    and hand-tuned rules. Light re-derives the dark literal palette into
    white-glass surfaces, slate text and deepened accents, the same way
    map_rgba derives the PoW look. Mode-correct tokens are substituted
    AFTER this remap (see ui._build_base_style), so they are never remapped.
    """
    if mode != "light":
        return (r, g, b)
    if (r, g, b) == (255, 255, 255):
        return (r, g, b)  # pure white: text on accent fills, toggle thumbs
    h, l, s = colorsys.rgb_to_hls(r / 255.0, g / 255.0, b / 255.0)
    hue = h * 360.0
    if max(r, g, b) - min(r, g, b) <= 26:  # near-neutral: greys, tinted whites/blacks
        if l >= 0.85:
            return _hex_rgb("#0E1A2B")
        if l <= 0.30:
            return _hex_rgb("#F6F8FB")
        return _hex_rgb("#5B718C")
    if l >= 0.88:  # saturated pale tints (accent text) -> deepen, keep hue
        nh, nl, ns = hue, 0.36, min(1.0, s)
    elif l <= 0.30:  # dark fills
        if s >= 0.55 and hue < 200.0:
            nh, nl, ns = hue, max(l, 0.30), min(s, 0.85)  # rich accent fill stays rich
        else:
            nh, nl, ns = hue, 0.965 - l * 0.10, min(s * 0.5, 0.30)  # navy -> white glass
    elif s >= 0.45:  # mid accents
        nh = 172.0 if 150.0 <= hue < 185.0 else hue
        nl, ns = (0.34 if hue < 215.0 else 0.48), min(s, 0.92)
    else:  # muted mid tones: secondary text and borders
        nh, nl, ns = hue, 0.42, min(s, 0.28)
    rr, gg, bb = colorsys.hls_to_rgb((nh % 360.0) / 360.0, nl, ns)
    return (round(rr * 255), round(gg * 255), round(bb * 255))


def aurora_map_css(text: str, mode: str | None = None) -> str:
    """Remap literal colors in a stylesheet to the Aurora palette of `mode`."""
    mode = mode or effective_mode()
    if mode != "light":
        return text

    def _hex_sub(match: re.Match) -> str:
        digits = match.group(1)
        if len(digits) == 3:
            digits = "".join(ch * 2 for ch in digits)
        try:
            rgb = _hex_rgb(digits)
        except ValueError:
            return match.group(0)
        return _hex(aurora_rgba(*rgb, mode=mode))

    def _rgb_sub(match: re.Match) -> str:
        r, g, b = (min(255, int(match.group(i))) for i in (1, 2, 3))
        alpha_text = match.group(4)
        if alpha_text is None:
            return "rgb({},{},{})".format(*aurora_rgba(r, g, b, mode=mode))
        alpha = float(alpha_text)
        alpha_255 = round(alpha * 255) if alpha <= 1.0 else round(alpha)
        nr, ng, nb = aurora_rgba(r, g, b, max(0, min(255, alpha_255)), mode=mode)
        return f"rgba({nr},{ng},{nb},{alpha_text})"

    return _RGB_RE.sub(_rgb_sub, _HEX_RE.sub(_hex_sub, text))
