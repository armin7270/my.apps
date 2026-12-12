"""Fast, animated Xray <-> TIP PoW engine switch.

Why this exists: swapping the whole application stylesheet on every engine
switch made Qt re-parse ~390 rules and re-polish all ~1050 widgets (about
350-430 ms of frozen UI).  Instead we install ONE combined stylesheet in
which every rule is scoped to ``QMainWindow[engine="xray"|"pow"]``.  A
switch then only flips the window's ``engine`` property and re-polishes
the widgets that are on screen; hidden pages are re-polished lazily (just
before they are shown, or on idle ticks after the animation).

Scoping every rule with the same ancestor selector adds the same
specificity to all of them, so the cascade inside the window is exactly
the one of the original per-engine sheet.
"""

from __future__ import annotations

import re
from string import Template

from dataclasses import dataclass

from PySide6.QtCore import (
    Property, QEasingCurve, QPoint, QPointF, QPropertyAnimation, QRect, QRectF,
    QSize, Qt, Signal,
)
from PySide6.QtGui import (
    QColor, QFont, QFontMetrics, QLinearGradient, QPainter, QPainterPath, QPen,
    QRadialGradient, QRegion,
)
from PySide6.QtWidgets import (
    QFrame, QGridLayout, QHBoxLayout, QLabel, QPushButton, QVBoxLayout, QWidget,
)

from . import theme as _theme
from .desktop_layout import (
    ENGINE_OPTION_HEIGHT, ENGINE_SWITCH_HEIGHT, RAIL_CARD_MARGINS, RAIL_CARD_RADIUS,
    RAIL_HEADER_HEIGHT, RAIL_ICON_GLYPH, RAIL_ICON_TILE, RAIL_ITEM_GAP, RAIL_ITEM_HEIGHT,
    RAIL_ITEM_RADIUS, ROUND_BUTTON_SIZE, ROUND_POPUP_ROW_HEIGHT, ROUND_POPUP_WIDTH,
)
from .theme import ENGINE_BRAND_PALETTES

SWITCH_MS = 220          # pill slide (OutCubic)
FADE_MS = 200            # content cross-fade
ENGINE_PROPERTY = "engine"

_BRAND_RADIUS = 18
_BRAND_STYLE = Template("""
QFrame#logoCard {
    background: qlineargradient(x1:0,y1:1,x2:1,y2:0,stop:0 $surface,stop:0.38 $surface,stop:1 $tint);
    border: 1px solid $edge; border-radius: ${card_radius}px;
}
QLabel#logoMark {
    /* Official brand dark blue behind the ice-blue peak (model C). */
    background: qlineargradient(x1:0,y1:0,x2:1,y2:1,stop:0 #0B2A5B,stop:1 #071A3A);
    border: 1px solid rgba(56,189,248,0.45); border-radius: 14px;
}
QLabel#brand { color: #F4F7FA; font-size: 18px; font-weight: 600; }
QLabel#brandEdition, QLabel#engineBadge { color: #AFBED0; font-size: 11px; font-weight: 500; }
QFrame#engineSwitch { background: $tray; border: 1px solid $surface; border-radius: ${tray_radius}px; }
QPushButton#engineOption { background: transparent; border: 1px solid transparent;
    min-height: ${option_body}px; max-height: ${option_body}px;
    border-radius: ${option_radius}px; padding: 0 2px; color: #B8C7D8; font-size: 11px; font-weight: 500; }
QPushButton#engineOption:hover { color: #F4F7FA; background: rgba(255,255,255,0.055); }
QPushButton#engineOption:focus { border-color: $edge; }
QPushButton#engineOption:checked { color: #08141B; font-weight: 600; }
QPushButton#engineOption:checked:hover { background: rgba(255,255,255,0.10); }
""")


def brand_style(engine: str) -> str:
    return _BRAND_STYLE.substitute(
        ENGINE_BRAND_PALETTES[engine], card_radius=_BRAND_RADIUS,
        tray_radius=ENGINE_SWITCH_HEIGHT // 2, option_radius=ENGINE_OPTION_HEIGHT // 2,
        option_body=ENGINE_OPTION_HEIGHT - 2,
    )


class EngineBrandCard(QFrame):
    """Shared brand panel with a soft reflection behind the existing controls."""

    def __init__(self):
        super().__init__()
        self.setObjectName("logoCard")
        self._accent = QColor(ENGINE_BRAND_PALETTES["xray"]["accent"])

    def set_engine(self, engine: str):
        accent = QColor(ENGINE_BRAND_PALETTES[engine]["accent"])
        if self._accent != accent:
            self._accent = accent
            self.update()

    def paintEvent(self, event):
        super().paintEvent(event)
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing)
        clip = QPainterPath()
        clip.addRoundedRect(QRectF(self.rect()).adjusted(1, 1, -1, -1), _BRAND_RADIUS - 1, _BRAND_RADIUS - 1)
        painter.setClipPath(clip)
        painter.translate(self.width() * .97, self.height() * .07)
        painter.rotate(-38)
        painter.scale(self.width() * .56, 11)
        reflection = QRadialGradient(QPointF(), 1)
        for position, opacity in ((0, 61), (.45, 23), (1, 0)):
            color = QColor(self._accent)
            color.setAlpha(opacity)
            reflection.setColorAt(position, color)
        painter.fillRect(QRectF(-1, -1, 2, 2), reflection)


_RULE = re.compile(r"([^{}]+)\{([^{}]*)\}", re.S)
_SELF_TYPES = ("QMainWindow", "QWidget", "*", "")


def _split_selectors(selector: str) -> list[str]:
    out, depth, current = [], 0, ""
    for ch in selector:
        if ch in "([":
            depth += 1
        elif ch in ")]":
            depth -= 1
        if ch == "," and depth == 0:
            if current.strip():
                out.append(current.strip())
            current = ""
        else:
            current += ch
    if current.strip():
        out.append(current.strip())
    return out


def parse_rules(css: str) -> list[tuple[str, str]]:
    return [(m.group(1).strip(), m.group(2).strip()) for m in _RULE.finditer(css)]


def _scope_selector(selector: str, scope: str) -> str:
    parts = []
    for single in _split_selectors(selector):
        parts.append(f"{scope} {single}")
        simple = not re.search(r"[\s>]", single)
        type_name = re.match(r"[A-Za-z*]*", single).group(0)
        if simple and type_name in _SELF_TYPES:
            # Rules that can style the main window itself (e.g. its background).
            parts.append(scope + single[len(type_name):])
    return ", ".join(parts)


def engine_scope(engine: str) -> str:
    return f'QMainWindow[{ENGINE_PROPERTY}="{engine}"]'


def combine_styles(styles: dict[str, str]) -> str:
    """One stylesheet holding every engine's rules, each scoped to its engine.

    ``styles`` maps engine key -> that engine's full stylesheet.  Tooltip rules
    of the first engine are also emitted unscoped (lowest specificity) so a
    tooltip that is not parented inside the window is still themed.
    """
    keys = list(styles)
    parsed = {key: parse_rules(styles[key]) for key in keys}
    out = []
    first = parsed[keys[0]]
    out += [f"{s} {{ {b} }}" for s, b in first if "QToolTip" in s]
    for key in keys:
        scope = engine_scope(key)
        out += [f"{_scope_selector(s, scope)} {{ {b} }}" for s, b in parsed[key]]
    return "\n".join(out)


def _mix(a: QColor, b: QColor, t: float) -> QColor:
    return QColor(
        round(a.red() + (b.red() - a.red()) * t),
        round(a.green() + (b.green() - a.green()) * t),
        round(a.blue() + (b.blue() - a.blue()) * t),
        round(a.alpha() + (b.alpha() - a.alpha()) * t),
    )


class EngineThumb(QWidget):
    """The sliding highlight of the Xray / TIP PoW segmented switch.

    Painted by hand so both its position and its accent colours can be
    animated smoothly (a stylesheet change would snap).
    """

    def __init__(self, parent: QWidget):
        super().__init__(parent)
        self.setObjectName("engineThumb")
        self.setAttribute(Qt.WA_TransparentForMouseEvents, True)
        self._palettes = {
            engine: tuple(QColor(tokens[key]) for key in ("pill_light", "accent", "pill_dark"))
            for engine, tokens in ENGINE_BRAND_PALETTES.items()
        }
        self._from = self._to = next(iter(self._palettes))
        self._mix = 1.0

    def set_engine(self, engine: str) -> None:
        self._from = self._to = engine
        self._mix = 1.0
        self.update()

    def blend_to(self, engine: str) -> None:
        self._from, self._to, self._mix = self._to, engine, 0.0
        self.update()

    def _get_mix(self) -> float:
        return self._mix

    def _set_mix(self, value: float) -> None:
        self._mix = max(0.0, min(1.0, float(value)))
        self.update()

    mix = Property(float, _get_mix, _set_mix)

    def colors(self) -> tuple[QColor, QColor, QColor]:
        a, b = self._palettes[self._from], self._palettes[self._to]
        return tuple(_mix(x, y, self._mix) for x, y in zip(a, b))

    def paintEvent(self, _event):
        start, accent, end = self.colors()
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing, True)
        rect = QRectF(self.rect()).adjusted(0.5, 0.5, -0.5, -0.5)
        gradient = QLinearGradient(rect.topLeft(), rect.bottomRight())
        gradient.setColorAt(0.0, start)
        gradient.setColorAt(.52, accent)
        gradient.setColorAt(1.0, end)
        painter.setBrush(gradient)
        painter.setPen(QPen(QColor(255, 255, 255, 65), 1.0))
        radius = rect.height() / 2
        painter.drawRoundedRect(rect, radius, radius)


class SwitchOverlay(QWidget):
    """Snapshot of the window before the switch, faded out over the new look.

    The content area also shrinks/slides a touch while it fades.  A hole is
    left over the engine switch so its live pill animation stays visible.
    """

    def __init__(self, parent: QWidget, snapshot, content: QRect, hole: QRect):
        super().__init__(parent)
        self.setAttribute(Qt.WA_TransparentForMouseEvents, False)  # swallow clicks mid-switch
        self.setAttribute(Qt.WA_OpaquePaintEvent, False)
        self._snapshot = snapshot
        self._content = QRect(content)
        self._hole = QRect(hole)
        self._progress = 0.0
        self.setGeometry(parent.rect())

    def _get_progress(self) -> float:
        return self._progress

    def _set_progress(self, value: float) -> None:
        self._progress = max(0.0, min(1.0, float(value)))
        self.update()

    progress = Property(float, _get_progress, _set_progress)

    def paintEvent(self, _event):
        p = self._progress
        if p >= 1.0:
            return
        painter = QPainter(self)
        painter.setRenderHint(QPainter.SmoothPixmapTransform, True)
        dpr = self._snapshot.devicePixelRatio() or 1.0
        full = QRegion(self.rect()).subtracted(QRegion(self._hole))
        painter.setOpacity(1.0 - p)
        # Chrome (sidebar etc.) fades in place.
        painter.setClipRegion(full.subtracted(QRegion(self._content)))
        painter.drawPixmap(0, 0, self._snapshot)
        # Content fades while easing back/down slightly.
        painter.setClipRegion(full.intersected(QRegion(self._content)))
        scale = 1.0 - 0.02 * p
        center = QPointF(self._content.center())
        painter.translate(center.x(), center.y() + 8.0 * p)
        painter.scale(scale, scale)
        painter.translate(-center.x(), -center.y())
        source = QRect(
            round(self._content.x() * dpr), round(self._content.y() * dpr),
            round(self._content.width() * dpr), round(self._content.height() * dpr),
        )
        painter.drawPixmap(QRectF(self._content), self._snapshot, QRectF(source))


def make_animation(target, prop: bytes, start, end, duration: int = SWITCH_MS, curve=QEasingCurve.OutCubic, parent=None):
    animation = QPropertyAnimation(target, prop, parent)
    animation.setDuration(duration)
    animation.setStartValue(start)
    animation.setEndValue(end)
    animation.setEasingCurve(curve)
    return animation


# ---------------------------------------------------------------------------
# Android-parity engine rail + round FA/EN & theme popup controls.
#
# INTEGRATION HOOKS (parent): the rail is data-driven — add/remove/reorder
# engines by editing ENGINE_RAIL_DESCRIPTORS only. Roles:
#   "auto"     -> EngineRail.auto_toggled(bool)      (Auto-mode toggle)
#   "engine"   -> EngineRail.engine_selected(key)    (real, switchable now)
#   "shortcut" -> EngineRail.shortcut_selected(key)  (opens another page;
#                                                     never shown selected)
#   "pending"  -> EngineRail.pending_selected(key)   (backend not landed;
#                                                     never shown selected
#                                                     until the parent calls
#                                                     rail.set_selected(key))
# Panel/SSH ship as "pending" until panel_engine/ssh_engine land; flipping
# their role to "engine" here is the whole rail-side integration. Selection
# paint follows rail.set_selected()/set_auto() only — clicks never paint a
# fake active engine (real-connection rule).
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class EngineDescriptor:
    key: str
    title_fa: str
    title_en: str
    sub_fa: str
    sub_en: str
    icon: str
    role: str = "engine"
    accent: str = ""          # empty -> theme.ENGINE_ACCENTS[key]

    @property
    def accent_color(self) -> str:
        return self.accent or _theme.engine_accent(self.key)


ENGINE_RAIL_DESCRIPTORS: tuple[EngineDescriptor, ...] = (
    EngineDescriptor("auto", "Auto", "Auto",
                     "خودکار · بهترین موتور",
                     "Picks the fastest engine for you", "orbit", "auto"),
    EngineDescriptor("xray", "Xray", "Xray",
                     "کانفیگ‌های VLESS/Trojan",
                     "VLESS/Trojan configs with SNI spoofing", "shield"),
    EngineDescriptor("geph", "Geph", "Geph",
                     "شبکهٔ Geph",
                     "Censorship-resistant Geph network", "globe", "shortcut"),
    EngineDescriptor("direct", "TIP Direct", "TIP Direct",
                     "وایرگارد مستقیم",
                     "WireGuard over HTTP/2 or direct TLS", "route"),
    EngineDescriptor("panel", "TIP Panel", "TIP Panel",
                     "اشتراک پنل کلودفلر خودت",
                     "Your Cloudflare panel subscription", "grid", "shortcut"),
    EngineDescriptor("ssh", "TIP SSH", "TIP SSH",
                     "تونل SSH از سرور خودت",
                     "SSH tunnel via your own server", "terminal", "shortcut"),
    EngineDescriptor("pow", "TIP PoW", "TIP PoW",
                     "سایفون روی WARP",
                     "Psiphon over WARP", "zap"),
    EngineDescriptor("tor", "Tor", "Tor",
                     "Tor + WebTunnel",
                     "Tor network via WebTunnel bridges", "onion", "shortcut"),
)


def _ui_font(size: float, weight: int, language: str) -> QFont:
    """Rubik first (Android parity), Persian/Latin fallbacks after it.

    Rubik carries no Persian glyphs, so Qt falls back per-glyph to
    Vazirmatn UI FD for FA text; if Rubik is not bundled the stack simply
    resolves to the existing families.
    """
    font = QFont()
    if language == "en":
        font.setFamilies(["Rubik", "Plus Jakarta Sans", "Vazirmatn UI FD", "Segoe UI"])
    else:
        font.setFamilies(["Rubik", "Vazirmatn UI FD", "Plus Jakarta Sans", "Segoe UI"])
    font.setPointSizeF(size)
    font.setWeight(QFont.Weight(weight))
    return font


def draw_glyph(painter: QPainter, kind: str, rect: QRectF, color: QColor,
               stroke: float = 1.8) -> None:
    """Stroke glyphs drawn with QPainter paths (no icon fonts, ever).

    ``rect`` is the square glyph box; paths are authored on a 24-unit grid.
    """
    painter.save()
    painter.translate(rect.x(), rect.y())
    painter.scale(rect.width() / 24.0, rect.height() / 24.0)
    pen = QPen(color, stroke * 24.0 / max(rect.width(), 1.0))
    pen.setCapStyle(Qt.RoundCap)
    pen.setJoinStyle(Qt.RoundJoin)
    painter.setPen(pen)
    painter.setBrush(Qt.NoBrush)

    def line(points):
        path = QPainterPath(QPointF(*points[0]))
        for point in points[1:]:
            path.lineTo(QPointF(*point))
        painter.drawPath(path)

    if kind == "orbit":                       # Auto
        painter.drawEllipse(QPointF(12, 12), 7.5, 7.5)
        painter.setBrush(color)
        painter.drawEllipse(QPointF(18.4, 6.2), 2.3, 2.3)
        painter.drawEllipse(QPointF(12, 12), 1.6, 1.6)
    elif kind == "shield":                    # Xray
        path = QPainterPath(QPointF(12, 3))
        path.lineTo(QPointF(19, 5.6)); path.lineTo(QPointF(19, 11))
        path.cubicTo(QPointF(19, 16), QPointF(16, 19.4), QPointF(12, 21))
        path.cubicTo(QPointF(8, 19.4), QPointF(5, 16), QPointF(5, 11))
        path.lineTo(QPointF(5, 5.6)); path.closeSubpath()
        painter.drawPath(path)
        line([(9, 12), (11.2, 14.2), (15.2, 9.6)])
    elif kind == "globe":                     # Geph
        painter.drawEllipse(QPointF(12, 12), 8.5, 8.5)
        painter.drawEllipse(QPointF(12, 12), 3.8, 8.5)
        line([(3.5, 12), (20.5, 12)])
    elif kind == "route":                     # TIP Direct
        line([(5.5, 18.5), (5.5, 10), (13, 10), (18.5, 5.5)])
        painter.setBrush(color)
        painter.drawEllipse(QPointF(5.5, 18.5), 2.2, 2.2)
        painter.setBrush(Qt.NoBrush)
        line([(14.8, 5.2), (18.7, 5.2), (18.7, 9.1)])
    elif kind == "grid":                      # TIP Panel
        for x, y in ((4, 4), (13.4, 4), (4, 13.4), (13.4, 13.4)):
            painter.drawRoundedRect(QRectF(x, y, 6.6, 6.6), 1.8, 1.8)
    elif kind == "terminal":                  # TIP SSH
        painter.drawRoundedRect(QRectF(3.5, 5, 17, 14), 2.5, 2.5)
        line([(7, 9.5), (10.5, 12), (7, 14.5)])
        line([(12.5, 15), (17, 15)])
    elif kind == "zap":                       # TIP PoW
        path = QPainterPath(QPointF(13, 2.5))
        for point in ((5, 13.5), (10.5, 13.5), (9, 21.5), (19, 10), (13.5, 10)):
            path.lineTo(QPointF(*point))
        path.closeSubpath()
        painter.drawPath(path)
    elif kind == "onion":                     # Tor
        for radius in (8.5, 5.4, 2.4):
            painter.drawEllipse(QPointF(12, 13), radius, radius)
        line([(12, 4.5), (12, 2.2), (15, 1.4)])
    elif kind == "moon":
        disc = QPainterPath(); disc.addEllipse(QPointF(12, 12), 8, 8)
        bite = QPainterPath(); bite.addEllipse(QPointF(16.5, 8.5), 6.8, 6.8)
        painter.setBrush(color); painter.setPen(Qt.NoPen)
        painter.drawPath(disc.subtracted(bite))
    elif kind == "sun":
        painter.drawEllipse(QPointF(12, 12), 4.2, 4.2)
        for x1, y1, x2, y2 in ((12, 2.5, 12, 5), (12, 19, 12, 21.5), (2.5, 12, 5, 12),
                               (19, 12, 21.5, 12), (5.3, 5.3, 7, 7), (17, 17, 18.7, 18.7),
                               (18.7, 5.3, 17, 7), (7, 17, 5.3, 18.7)):
            line([(x1, y1), (x2, y2)])
    elif kind == "check":
        line([(5, 12.5), (10, 17.5), (19, 6.5)])
    elif kind in ("chevron-ltr", "chevron-rtl"):
        points = [(9.5, 5), (16, 12), (9.5, 19)]
        if kind == "chevron-rtl":
            points = [(24 - x, y) for x, y in points]
        line(points)
    elif kind == "system":
        painter.drawEllipse(QPointF(12, 12), 8.5, 8.5)
        half = QPainterPath(QPointF(12, 3.5))
        half.arcTo(QRectF(3.5, 3.5, 17, 17), 90, 180)
        half.closeSubpath()
        painter.setBrush(color); painter.setPen(Qt.NoPen)
        painter.drawPath(half)
    painter.restore()


def _alpha(color: QColor, alpha: int) -> QColor:
    out = QColor(color)
    out.setAlpha(alpha)
    return out


class EngineRailButton(QPushButton):
    """One rail row: accent icon tile + title/subtitle + trailing state.

    Fully painted (no QSS text) so RTL mirroring is exact and the app-wide
    i18n rebind (which setText()s every QPushButton) cannot clobber it.
    """

    def __init__(self, descriptor: EngineDescriptor, language: str = "fa", parent=None):
        super().__init__(parent)
        self.descriptor = descriptor
        self._language = language
        self._selected = False
        self._auto_on = False
        self._stitch = False
        self._sub_override: tuple[str, str] | None = None
        self._hover = False
        self.setObjectName("engineRailItem")
        self.setProperty("engine", descriptor.key)
        self.setProperty("railRole", descriptor.role)
        self.setFixedHeight(RAIL_ITEM_HEIGHT)
        self.setCursor(Qt.PointingHandCursor)
        self.setFocusPolicy(Qt.StrongFocus)
        self._refresh_accessible()

    # -- state (rail-owned; isChecked kept for engine_chips alias compat) --
    def isChecked(self):  # noqa: N802 - Qt naming
        return self._auto_on if self.descriptor.role == "auto" else self._selected

    def setChecked(self, checked):  # noqa: N802 - Qt naming
        if self.descriptor.role == "auto":
            self._auto_on = bool(checked)
        else:
            self._selected = bool(checked)
        self.update()

    def set_language(self, language: str) -> None:
        self._language = language
        self._refresh_accessible()
        self.update()

    def set_stitch(self, on: bool) -> None:
        """Stitch rail row: flat, icon disc + name only (see paint)."""
        self._stitch = bool(on)
        self.update()

    def set_sub_override(self, fa: str, en: str) -> None:
        # Auto country lock label («خودکار · آلمان»); empty clears.
        self._sub_override = (fa, en) if (fa or en) else None
        self._refresh_accessible()
        self.update()

    def _refresh_accessible(self) -> None:
        title = self.descriptor.title_fa if self._language != "en" else self.descriptor.title_en
        if self._sub_override:
            sub = self._sub_override[0] if self._language != "en" else self._sub_override[1]
        else:
            sub = self.descriptor.sub_fa if self._language != "en" else self.descriptor.sub_en
        self.setAccessibleName(title)
        self.setToolTip(sub)

    def enterEvent(self, event):
        self._hover = True
        self.update()
        super().enterEvent(event)

    def leaveEvent(self, event):
        self._hover = False
        self.update()
        super().leaveEvent(event)

    def paintEvent(self, _event):
        desc = self.descriptor
        palette = _theme.aurora_palette()
        accent = QColor(desc.accent_color)
        active = self.isChecked()
        rtl = self._language != "en"
        if self._stitch:
            self._paint_stitch(desc, palette, active, rtl)
            return
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing, True)
        rect = QRectF(self.rect()).adjusted(0.5, 0.5, -0.5, -0.5)
        light = _theme.is_light()
        # Glass body: diagonal gradient, never a flat fill.
        body = QLinearGradient(rect.topLeft(), rect.bottomRight())
        if active:
            # Android rail indicator: accent alpha 0.22 -> 0.10.
            body.setColorAt(0.0, _alpha(accent, 56))
            body.setColorAt(1.0, _alpha(accent, 26))
            edge = _alpha(accent, 215)
        elif self._hover or self.hasFocus():
            body.setColorAt(0.0, QColor(255, 255, 255, 26 if not light else 150))
            body.setColorAt(1.0, _alpha(accent, 22 if not light else 18))
            edge = QColor(palette["borderstrong"]) if self.hasFocus() else _alpha(accent, 130)
        else:
            body.setColorAt(0.0, QColor(255, 255, 255, 14 if not light else 120))
            body.setColorAt(1.0, QColor(255, 255, 255, 4 if not light else 60))
            edge = QColor(palette["border"])
        if active:  # outer glow passes
            for grow, alpha in ((3.0, 26), (1.6, 44)):
                glow_rect = rect.adjusted(-grow, -grow, grow, grow)
                painter.setBrush(Qt.NoBrush)
                painter.setPen(QPen(_alpha(accent, alpha), 1.6))
                painter.drawRoundedRect(glow_rect, RAIL_ITEM_RADIUS + grow,
                                        RAIL_ITEM_RADIUS + grow)
        painter.setBrush(body)
        painter.setPen(QPen(edge, 1.1 if active else 1.0))
        painter.drawRoundedRect(rect, RAIL_ITEM_RADIUS, RAIL_ITEM_RADIUS)
        # Top sheen + accent bar on the leading edge when active.
        sheen = QLinearGradient(rect.topLeft(), QPointF(rect.x(), rect.center().y()))
        sheen.setColorAt(0.0, QColor(255, 255, 255, 30 if not light else 90))
        sheen.setColorAt(1.0, QColor(255, 255, 255, 0))
        painter.setPen(Qt.NoPen); painter.setBrush(sheen)
        painter.drawRoundedRect(rect.adjusted(1, 1, -1, -rect.height() / 2),
                                RAIL_ITEM_RADIUS, RAIL_ITEM_RADIUS)
        if active:
            bar_x = rect.right() - 3.4 if rtl else rect.left() + 1.2
            bar = QLinearGradient(0, rect.top(), 0, rect.bottom())
            bar.setColorAt(0.0, accent.lighter(130)); bar.setColorAt(1.0, accent.darker(108))
            painter.setBrush(bar)
            painter.drawRoundedRect(
                QRectF(bar_x, rect.top() + 9, 3.0, rect.height() - 18), 1.5, 1.5)  # 3dp leading bar

        pad = 8.0
        tile = float(RAIL_ICON_TILE)
        tile_y = (self.height() - tile) / 2.0
        tile_x = self.width() - pad - tile if rtl else pad
        tile_rect = QRectF(tile_x, tile_y, tile, tile)
        if active:
            gradient = QLinearGradient(tile_rect.topLeft(), tile_rect.bottomRight())
            gradient.setColorAt(0.0, accent.lighter(118))
            gradient.setColorAt(1.0, accent.darker(112))
            painter.setBrush(gradient)
            painter.setPen(QPen(_alpha(QColor("#FFFFFF"), 70), 1.0))
            glyph_color = QColor("#FFFFFF")
        else:
            tile_grad = QLinearGradient(tile_rect.topLeft(), tile_rect.bottomRight())
            tile_grad.setColorAt(0.0, _alpha(accent, 44 if not light else 34))
            tile_grad.setColorAt(1.0, _alpha(accent, 14 if not light else 12))
            painter.setBrush(tile_grad)
            painter.setPen(QPen(_alpha(accent, 88), 1.0))
            glyph_color = accent
        painter.drawRoundedRect(tile_rect, 14, 14)  # icon tile radius 14
        glyph = float(RAIL_ICON_GLYPH)
        draw_glyph(painter, desc.icon,
                   QRectF(tile_rect.center().x() - glyph / 2,
                          tile_rect.center().y() - glyph / 2, glyph, glyph),
                   glyph_color)

        # Trailing state: Auto switch / selected check / shortcut chevron.
        trail_w = 40.0
        trail_x = pad if rtl else self.width() - pad - trail_w
        cy = self.height() / 2.0
        if desc.role == "auto":
            track = QRectF(trail_x + 2, cy - 10, 36, 20)
            painter.setBrush(accent if self._auto_on else QColor(palette["surface2"]))
            painter.setPen(QPen(_alpha(accent, 190) if self._auto_on
                                else QColor(palette["border"]), 1.0))
            painter.drawRoundedRect(track, 10, 10)
            knob_x = track.x() + (track.width() - 16 if self._auto_on else 2)
            if rtl:  # switch thumb mirrors with the layout
                knob_x = track.x() + (2 if self._auto_on else track.width() - 16)
            painter.setBrush(QColor("#FFFFFF"))
            painter.setPen(Qt.NoPen)
            painter.drawEllipse(QRectF(knob_x, cy - 7, 14, 14))
        elif active:
            disc = QRectF(trail_x + trail_w - 22, cy - 11, 22, 22)
            if rtl:
                disc.moveLeft(trail_x)
            gradient = QLinearGradient(disc.topLeft(), disc.bottomRight())
            gradient.setColorAt(0.0, accent.lighter(118))
            gradient.setColorAt(1.0, accent.darker(112))
            painter.setBrush(gradient)
            painter.setPen(Qt.NoPen)
            painter.drawEllipse(disc)
            draw_glyph(painter, "check", disc.adjusted(4.5, 4.5, -4.5, -4.5),
                       QColor("#FFFFFF"), stroke=2.4)
        elif desc.role in ("shortcut", "pending"):
            box = QRectF(trail_x + trail_w - 20, cy - 10, 20, 20)
            if rtl:
                box.moveLeft(trail_x)
            draw_glyph(painter, "chevron-rtl" if rtl else "chevron-ltr", box,
                       QColor(palette["muted"]), stroke=2.0)

        text_left = pad + trail_w + 4 if rtl else pad + tile + 10  # RTL trailing switch/check sits at left; text must clear it
        text_right = self.width() - pad - tile - 10 if rtl else self.width() - pad - trail_w - 4
        text_rect = QRectF(text_left, 0, max(10.0, text_right - text_left), self.height())
        align = (Qt.AlignRight if rtl else Qt.AlignLeft) | Qt.AlignVCenter
        title = desc.title_fa if rtl else desc.title_en
        if self._sub_override:
            sub = self._sub_override[0] if rtl else self._sub_override[1]
        else:
            sub = desc.sub_fa if rtl else desc.sub_en
        # Stitch rail rows carry icon + name only; the subtitle lives in
        # the tooltip. Wide layouts keep the two-line anatomy.
        if self.width() < 280:
            title_font = _ui_font(13.5, 600, self._language)
            painter.setFont(title_font)
            painter.setPen(QColor(palette["text"]))
            elided = QFontMetrics(title_font).elidedText(
                title, Qt.ElideRight, int(text_rect.width()))
            painter.drawText(QRectF(text_rect.x(), cy - 11, text_rect.width(), 22),
                             align, elided)
            painter.end()
            return
        title_font = _ui_font(12.5, 500, self._language)
        sub_font = _ui_font(11, 400, self._language)
        painter.setFont(title_font)
        painter.setPen(QColor(palette["text"]))
        elided = QFontMetrics(title_font).elidedText(title, Qt.ElideRight, int(text_rect.width()))
        painter.drawText(QRectF(text_rect.x(), cy - 19, text_rect.width(), 19),
                         align, elided)
        painter.setFont(sub_font)
        painter.setPen(QColor(palette["muted"]))
        elided = QFontMetrics(sub_font).elidedText(sub, Qt.ElideRight, int(text_rect.width()))
        painter.drawText(QRectF(text_rect.x(), cy + 1, text_rect.width(), 16),
                         align, elided)
        painter.end()

    def _paint_stitch(self, desc, palette, active, rtl):
        """Approved Stitch preview row (208px rail): 44px flat row, 32px
        icon disc at the start edge, 15px name, selected = blue gradient
        wash + 5x26 bar on the far edge + deep-blue disc. No card body,
        no trailing switch/check/chevron (subtitle stays in tooltip)."""
        light = _theme.is_light()
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing, True)
        rect = QRectF(self.rect()).adjusted(0.5, 0.5, -0.5, -0.5)
        if active:
            body = QLinearGradient(rect.left(), 0, rect.right(), 0)
            if light:
                body.setColorAt(0.0, QColor("#EAF1FF"))
                body.setColorAt(1.0, QColor("#EAF1FF"))
            elif rtl:
                body.setColorAt(0.0, QColor(33, 150, 243, 64))
                body.setColorAt(1.0, QColor(0, 97, 164, 140))
            else:
                body.setColorAt(0.0, QColor(0, 97, 164, 140))
                body.setColorAt(1.0, QColor(33, 150, 243, 64))
            painter.setBrush(body)
            painter.setPen(Qt.NoPen)
            painter.drawRoundedRect(rect, 12, 12)
            bar_x = rect.left() + 6 if rtl else rect.right() - 11
            painter.setBrush(QColor("#2196F3"))
            painter.drawRoundedRect(
                QRectF(bar_x, rect.center().y() - 13, 5, 26), 2.5, 2.5)
        elif self._hover or self.hasFocus():
            painter.setBrush(QColor(33, 150, 243, 22 if not light else 18))
            painter.setPen(Qt.NoPen)
            painter.drawRoundedRect(rect, 12, 12)
        cy = self.height() / 2.0
        disc = 32.0
        disc_x = self.width() - 8 - disc if rtl else 8
        disc_rect = QRectF(disc_x, cy - disc / 2, disc, disc)
        if active:
            painter.setBrush(QColor("#0061A4"))
            glyph_color = QColor("#FFFFFF")
        else:
            painter.setBrush(QColor("#EDF0FF" if light else "#1A253B"))
            glyph_color = QColor("#0061A4" if light else "#63B0FF")
            if desc.key == "pow":
                glyph_color = QColor("#F59E0B")
        painter.setPen(Qt.NoPen)
        painter.drawEllipse(disc_rect)
        draw_glyph(painter, desc.icon, disc_rect.adjusted(7, 7, -7, -7),
                   glyph_color, stroke=1.9)
        title = desc.title_fa if rtl else desc.title_en
        font = _ui_font(11.5, 600, self._language)
        painter.setFont(font)
        if active:
            painter.setPen(QColor("#0061A4" if light else "#9ECAFF"))
        else:
            painter.setPen(QColor(palette["muted"]))
        if rtl:
            text_rect = QRectF(16, 0, max(10.0, disc_x - 26), self.height())
            align = Qt.AlignRight | Qt.AlignVCenter
        else:
            text_rect = QRectF(disc_x + disc + 10, 0,
                               max(10.0, self.width() - disc_x - disc - 26),
                               self.height())
            align = Qt.AlignLeft | Qt.AlignVCenter
        elided = QFontMetrics(font).elidedText(
            title, Qt.ElideRight, int(text_rect.width()))
        painter.drawText(text_rect, align, elided)
        painter.end()


class EngineRail(QFrame):
    """Vertical Android-style engine rail (data-driven, see hooks above)."""

    engine_selected = Signal(str)
    auto_toggled = Signal(bool)
    shortcut_selected = Signal(str)
    pending_selected = Signal(str)

    def __init__(self, language: str = "fa",
                 descriptors: tuple[EngineDescriptor, ...] = ENGINE_RAIL_DESCRIPTORS,
                 parent=None):
        super().__init__(parent)
        self.setObjectName("engineRailCard")
        self._language = language
        self._selected_key = ""
        self._auto_on = False
        self.buttons: dict[str, EngineRailButton] = {}
        self._stitch = False

        layout = QVBoxLayout(self)
        layout.setContentsMargins(*RAIL_CARD_MARGINS)
        layout.setSpacing(RAIL_ITEM_GAP + 4)
        header = QHBoxLayout()
        header.setContentsMargins(4, 0, 4, 0)
        header.setSpacing(8)
        self._title = QLabel()
        self._title.setObjectName("engineRailTitle")
        self._subtitle = QLabel()
        self._subtitle.setObjectName("engineRailSubtitle")
        self._cap_dot = QLabel()
        self._cap_dot.setObjectName("engineRailCapDot")
        self._cap_dot.setFixedSize(8, 8)
        self._cap_dot.hide()
        header.addWidget(self._title)
        header.addWidget(self._subtitle, 1)
        header.addWidget(self._cap_dot, 0, Qt.AlignVCenter)
        header_widget = QWidget()
        header_widget.setFixedHeight(RAIL_HEADER_HEIGHT)
        header_widget.setLayout(header)
        layout.addWidget(header_widget)
        # Android rail anatomy on desktop: glass pill cards in two columns
        # (Auto spans the full width), never full-width empty rows.
        grid = QGridLayout()
        grid.setContentsMargins(0, 0, 0, 0)
        grid.setHorizontalSpacing(RAIL_ITEM_GAP + 4)
        grid.setVerticalSpacing(RAIL_ITEM_GAP + 4)
        grid.setColumnStretch(0, 1); grid.setColumnStretch(1, 1)
        row = 0
        engine_index = 0
        for descriptor in descriptors:
            button = EngineRailButton(descriptor, language)
            button.clicked.connect(lambda _c=False, d=descriptor: self._clicked(d))
            self.buttons[descriptor.key] = button
            if descriptor.role == "auto":
                grid.addWidget(button, row, 0, 1, 2); row += 1
                divider = QFrame()
                divider.setObjectName("engineRailDivider")
                divider.setFixedHeight(1)
                self._divider = divider
                grid.addWidget(divider, row, 0, 1, 2); row += 1
            else:
                grid.addWidget(button, row, engine_index % 2)
                engine_index += 1
                if engine_index % 2 == 0:
                    row += 1
        layout.addLayout(grid)
        self.set_language(language)
        self.refresh_theme()

    # -- public state ------------------------------------------------------
    def selected_key(self) -> str:
        return self._selected_key

    def auto_on(self) -> bool:
        return self._auto_on

    def set_selected(self, key: str) -> None:
        self._selected_key = key or ""
        for button_key, button in self.buttons.items():
            if button.descriptor.role != "auto":
                button.setChecked(button_key == self._selected_key)

    def set_auto(self, on: bool) -> None:
        self._auto_on = bool(on)
        for button in self.buttons.values():
            if button.descriptor.role == "auto":
                button.setChecked(self._auto_on)

    def set_auto_lock(self, code: str) -> None:
        # Show the locked country on the Auto row (Android home-row parity).
        code = str(code or "").strip().upper()
        for button in self.buttons.values():
            if button.descriptor.role != "auto":
                continue
            if len(code) == 2 and code.isalpha():
                try:
                    from .auto_mode import country_flag, country_name
                    button.set_sub_override(
                        f"خودکار · {country_flag(code)} {country_name(code, 'fa')}",
                        f"Auto · {country_flag(code)} {country_name(code, 'en')}")
                except Exception:
                    button.set_sub_override(f"خودکار · {code}", f"Auto · {code}")
            else:
                button.set_sub_override("", "")

    def set_language(self, language: str) -> None:
        self._language = language
        rtl = language != "en"
        self.setLayoutDirection(Qt.RightToLeft if rtl else Qt.LeftToRight)
        self.setProperty("rtl", rtl)
        self._title.setText("موتور اتصال" if rtl else "Connection engine")
        self._subtitle.setText(
            "خودکار، سریع‌ترین موتور را پیدا می‌کند" if rtl
            else "Auto finds the fastest engine")
        align = (Qt.AlignRight if rtl else Qt.AlignLeft) | Qt.AlignVCenter
        self._title.setAlignment(align)
        self._subtitle.setAlignment(
            (Qt.AlignLeft if rtl else Qt.AlignRight) | Qt.AlignVCenter)
        for button in self.buttons.values():
            button.set_language(language)
        self.refresh_theme()

    def set_stitch(self, on: bool) -> None:
        self._stitch = bool(on)
        for button in self.buttons.values():
            button.set_stitch(on)
        self._cap_dot.setVisible(bool(on))
        self.refresh_theme()

    def refresh_theme(self) -> None:
        palette = _theme.aurora_palette()
        self._title.setStyleSheet(
            f"color: {palette['muted']}; font-size: 12.5px; font-weight: 500; background: transparent;")
        self._cap_dot.setStyleSheet(
            "background: #2196F3; border: 0; border-radius: 4px;")
        self._subtitle.setStyleSheet(
            f"color: {palette['muted']}; font-size: 11px; background: transparent;")
        divider = getattr(self, "_divider", None)
        if divider is not None:
            divider.setStyleSheet(f"background: {palette['border']}; border: 0;")
        for button in self.buttons.values():
            button.update()
        self.update()

    def _clicked(self, descriptor: EngineDescriptor) -> None:
        if descriptor.role == "auto":
            self.set_auto(not self._auto_on)
            self.auto_toggled.emit(self._auto_on)
        elif descriptor.role == "shortcut":
            self.shortcut_selected.emit(descriptor.key)
        elif descriptor.role == "pending":
            self.pending_selected.emit(descriptor.key)
        else:
            self.engine_selected.emit(descriptor.key)

    def paintEvent(self, _event):
        if getattr(self, "_stitch", False):
            return  # sidebar frame is the rail card; no double border
        palette = _theme.aurora_palette()
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing, True)
        rect = QRectF(self.rect()).adjusted(0.5, 0.5, -0.5, -0.5)
        light = _theme.is_light()
        gradient = QLinearGradient(rect.topLeft(), rect.bottomRight())
        gradient.setColorAt(0.0, QColor(palette["card_raised"]))
        gradient.setColorAt(0.55, QColor(palette["card"]))
        gradient.setColorAt(1.0, QColor(33, 150, 243, 26 if not light else 16))
        painter.setBrush(gradient)
        painter.setPen(QPen(QColor(palette["border"]), 1.0))
        painter.drawRoundedRect(rect, RAIL_CARD_RADIUS, RAIL_CARD_RADIUS)
        glow = QRadialGradient(QPointF(rect.width() * 0.86, 0), rect.width() * 0.55)
        glow.setColorAt(0.0, QColor(33, 150, 243, 34 if not light else 20))
        glow.setColorAt(1.0, QColor(33, 150, 243, 0))
        painter.setPen(Qt.NoPen); painter.setBrush(glow)
        painter.drawRoundedRect(rect, RAIL_CARD_RADIUS, RAIL_CARD_RADIUS)
        sheen = QLinearGradient(rect.topLeft(), QPointF(rect.x(), rect.y() + 64))
        sheen.setColorAt(0.0, QColor(255, 255, 255, 22 if not light else 80))
        sheen.setColorAt(1.0, QColor(255, 255, 255, 0))
        painter.setBrush(sheen)
        painter.drawRoundedRect(rect.adjusted(1, 1, -1, -rect.height() + 64),
                                RAIL_CARD_RADIUS, RAIL_CARD_RADIUS)
        painter.end()


class _ChoiceRow(QPushButton):
    """One painted row of a round-button popup (label + active check)."""

    def __init__(self, value, label, glyph, current, language, parent=None):
        super().__init__(parent)
        self._value = value
        self._label = label
        self._glyph = glyph
        self._current = current
        self._language = language
        self._hover = False
        self.setObjectName("roundChoiceRow")
        self.setFixedHeight(ROUND_POPUP_ROW_HEIGHT)
        self.setCursor(Qt.PointingHandCursor)
        self.setAccessibleName(label)

    def enterEvent(self, event):
        self._hover = True
        self.update()
        super().enterEvent(event)

    def leaveEvent(self, event):
        self._hover = False
        self.update()
        super().leaveEvent(event)

    def paintEvent(self, _event):
        palette = _theme.aurora_palette()
        accent = QColor(_theme.BRAND_ACCENT)
        rtl = self._language != "en"
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing, True)
        rect = QRectF(self.rect()).adjusted(0.5, 0.5, -0.5, -0.5)
        if self._current:
            painter.setBrush(_alpha(accent, 31))
            painter.setPen(QPen(_alpha(accent, 140), 1.0))
            painter.drawRoundedRect(rect, 12, 12)
        elif self._hover:
            painter.setBrush(QColor(palette["chip"]))
            painter.setPen(Qt.NoPen)
            painter.drawRoundedRect(rect, 12, 12)
        cy = self.height() / 2.0
        badge_x = self.width() - 12 - 30 if rtl else 12
        badge = QRectF(badge_x, cy - 15, 30, 30)
        gradient = QLinearGradient(badge.topLeft(), badge.bottomRight())
        gradient.setColorAt(0.0, accent.lighter(120))
        gradient.setColorAt(1.0, accent.darker(115))
        painter.setBrush(gradient if self._current else QColor(palette["surface2"]))
        painter.setPen(QPen(QColor(palette["border"]), 1.0))
        painter.drawEllipse(badge)
        glyph_color = QColor("#FFFFFF") if self._current else accent
        if self._glyph in ("fa", "en"):
            painter.setFont(_ui_font(9.5, 700, self._language))
            painter.setPen(glyph_color)
            painter.drawText(badge, Qt.AlignCenter, "فا" if self._glyph == "fa" else "EN")
        elif self._glyph:
            draw_glyph(painter, self._glyph, badge.adjusted(6, 6, -6, -6), glyph_color)
        if self._current:
            disc_x = 12 if rtl else self.width() - 12 - 20
            disc = QRectF(disc_x, cy - 10, 20, 20)
            painter.setBrush(accent)
            painter.setPen(Qt.NoPen)
            painter.drawEllipse(disc)
            draw_glyph(painter, "check", disc.adjusted(4, 4, -4, -4),
                       QColor("#FFFFFF"), stroke=2.4)
        text_left = 44 if rtl else 52
        text_right = self.width() - 52 if rtl else self.width() - 44
        painter.setFont(_ui_font(10.5, 600 if self._current else 500, self._language))
        painter.setPen(QColor(palette["text"]))
        painter.drawText(
            QRectF(text_left, 0, max(10.0, text_right - text_left), self.height()),
            (Qt.AlignRight if rtl else Qt.AlignLeft) | Qt.AlignVCenter, self._label)
        painter.end()


class ChoicePopup(QFrame):
    """Glass popup for the round FA/EN and theme buttons (Android 2.0.109)."""

    def __init__(self, title_fa, title_en, options, current, language, on_choose,
                 parent=None):
        """options: [(value, label_fa, label_en, glyph_kind)]"""
        super().__init__(parent, Qt.Popup | Qt.FramelessWindowHint)
        self.setObjectName("roundChoicePopup")
        self.setAttribute(Qt.WA_TranslucentBackground, True)
        self.setLayoutDirection(Qt.RightToLeft if language != "en" else Qt.LeftToRight)
        layout = QVBoxLayout(self)
        layout.setContentsMargins(10, 8, 10, 10)
        layout.setSpacing(4)
        title = QLabel(title_fa if language != "en" else title_en)
        title.setObjectName("roundChoiceTitle")
        title.setFixedHeight(26)
        palette = _theme.aurora_palette()
        title.setStyleSheet(
            f"color: {palette['muted']}; font-size: 11px; font-weight: 700; background: transparent;")
        layout.addWidget(title)
        for value, label_fa, label_en, glyph in options:
            row = _ChoiceRow(value, label_fa if language != "en" else label_en,
                             glyph, value == current, language)
            row.clicked.connect(lambda _c=False, v=value: self._choose(v, on_choose))
            layout.addWidget(row)
        self.setFixedWidth(ROUND_POPUP_WIDTH)
        self.setFixedHeight(8 + 26 + 4 + len(options) * ROUND_POPUP_ROW_HEIGHT
                            + max(0, len(options) - 1) * 4 + 10)

    def _choose(self, value, on_choose):
        self.close()
        on_choose(value)

    def popup_at(self, anchor: QWidget) -> None:
        """Open beside ``anchor``: below it, or above when space runs out
        (the sidebar footer sits at the window's bottom edge)."""
        origin = anchor.mapToGlobal(QPoint(0, 0))
        screen = anchor.screen()
        area = screen.availableGeometry() if screen is not None else QRect(origin, QSize(1920, 1080))
        rtl = self.layoutDirection() == Qt.RightToLeft
        x = origin.x() + anchor.width() - self.width() if rtl else origin.x()
        x = max(area.x() + 8, min(x, area.x() + area.width() - self.width() - 8))
        y = origin.y() + anchor.height() + 8
        if y + self.height() > area.y() + area.height() - 8:
            y = origin.y() - self.height() - 8
        y = max(area.y() + 8, y)
        self.move(x, y)
        self.show()
        self.raise_()

    def paintEvent(self, _event):
        palette = _theme.aurora_palette()
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing, True)
        rect = QRectF(self.rect()).adjusted(0.5, 0.5, -0.5, -0.5)
        # Opaque-enough glass: a popup over other windows cannot rely on
        # the app sheet, so paint the Orbital surface directly.
        surface = QColor("#101C29")  # Android sheet container, both themes
        surface.setAlpha(248)
        gradient = QLinearGradient(rect.topLeft(), rect.bottomRight())
        gradient.setColorAt(0.0, surface.lighter(112))
        gradient.setColorAt(1.0, surface)
        painter.setBrush(gradient)
        painter.setPen(QPen(QColor(palette["borderstrong"]), 1.0))
        painter.drawRoundedRect(rect, 18, 18)
        painter.end()


class RoundChoiceButton(QPushButton):
    """Circular gradient button (فا/EN or moon/sun) opening a ChoicePopup.

    ``kind`` is "language" (state = "fa"/"en", shows the active language)
    or "theme" (state = "dark"/"light"/"system", glyph follows the
    effective mode). The owner wires ``clicked`` to build the popup.
    """

    def __init__(self, kind: str, state: str, language: str = "fa", parent=None):
        super().__init__(parent)
        self._kind = kind
        self._state = state
        self._language = language
        self._hover = False
        self._stitch = False
        self.setObjectName("roundChoiceButton")
        self.setProperty("roundKind", kind)
        self.setFixedSize(ROUND_BUTTON_SIZE, ROUND_BUTTON_SIZE)
        self.setCursor(Qt.PointingHandCursor)
        self.setFocusPolicy(Qt.StrongFocus)

    def state(self) -> str:
        return self._state

    def set_state(self, state: str) -> None:
        self._state = state
        self.update()

    def set_language(self, language: str) -> None:
        self._language = language
        self.update()

    def refresh_theme(self) -> None:
        self.update()

    def set_stitch(self, on: bool) -> None:
        self._stitch = bool(on)
        self.update()

    def enterEvent(self, event):
        self._hover = True
        self.update()
        super().enterEvent(event)

    def leaveEvent(self, event):
        self._hover = False
        self.update()
        super().leaveEvent(event)

    def paintEvent(self, _event):
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing, True)
        if self._stitch:
            # Approved preview: card circle, hairline border, cyan glyph;
            # language shows the target (EN in FA UI), theme shows the
            # target mode (sun while dark).
            light = _theme.is_light()
            rect = QRectF(self.rect()).adjusted(0.5, 0.5, -0.5, -0.5)
            painter.setBrush(QColor("#FFFFFF" if light else "#131C2E"))
            painter.setPen(QPen(
                QColor("#DBE3F0" if light else "#26334F"), 1.0))
            painter.drawEllipse(rect)
            color = QColor("#0061A4" if light else "#63B0FF")
            if self._kind == "language":
                painter.setFont(_ui_font(10.5, 700, self._language))
                painter.setPen(color)
                painter.drawText(rect, Qt.AlignCenter,
                                 "EN" if self._state != "en" else "فا")
            else:
                glyph = "moon" if _theme.effective_mode() == "light" else "sun"
                draw_glyph(painter, glyph, rect.adjusted(11, 11, -11, -11),
                           color, stroke=1.9)
            painter.end()
            return
        rect = QRectF(self.rect()).adjusted(1.5, 1.5, -1.5, -1.5)
        # Android round popup button: gradient blue -> blue alpha 0.70,
        # 1px amber border alpha 0.55, white icon / fa-EN bold.
        gradient = QLinearGradient(rect.topLeft(), rect.bottomRight())
        gradient.setColorAt(0.0, QColor(33, 150, 243, 255))
        gradient.setColorAt(1.0, QColor(33, 150, 243, 179))
        painter.setBrush(gradient)
        painter.setPen(QPen(QColor(245, 158, 11, 170 if self._hover else 140), 1.0))
        painter.drawEllipse(rect)
        if self.hasFocus():
            painter.setBrush(Qt.NoBrush)
            painter.setPen(QPen(QColor(_theme.BRAND_ACCENT), 2.0))
            painter.drawEllipse(QRectF(self.rect()).adjusted(0.5, 0.5, -0.5, -0.5))
        if self._kind == "language":
            painter.setFont(_ui_font(14, 700, self._language))
            painter.setPen(QColor("#FFFFFF"))
            painter.drawText(rect, Qt.AlignCenter, "فا" if self._state != "en" else "EN")
        else:
            glyph = "sun" if _theme.effective_mode() == "light" else "moon"
            box = rect.adjusted(13, 13, -13, -13)
            draw_glyph(painter, glyph, box, QColor("#FFFFFF"), stroke=2.0)
            if self._state == "system":
                painter.setBrush(QColor("#FFFFFF"))
                painter.setPen(Qt.NoPen)
                painter.drawEllipse(QRectF(rect.center().x() - 2.5,
                                           rect.bottom() - 7, 5, 5))
        painter.end()
