"""Premium custom-painted widgets (approved preview 2026-12-19).

QPainter equivalents of the preview's CSS effects: frosted-glass
compensation background (fixed gradient + soft blue glows, since Qt
has no backdrop-filter), the signature connect disc with ring / arc /
pulse / orbit / dotted wave, a real ping sparkline, and the premium
pill toggle with a sliding knob. All motion is transform/opacity
equivalents (paint offsets), 150-250 ms micro-interactions.
"""

from __future__ import annotations

import math

from PySide6.QtCore import (Property, QEasingCurve, QPointF, QPropertyAnimation,
                            QRectF, Qt, QTimer)
from PySide6.QtGui import (QColor, QFont, QLinearGradient, QPainter, QPainterPath,
                           QPen, QRadialGradient)
from PySide6.QtWidgets import QGraphicsDropShadowEffect, QPushButton, QWidget

from . import theme as theme_mod


def card_shadow(theme: str) -> QGraphicsDropShadowEffect:
    """Layered soft shadow (single Qt effect approximating the
    preview's two-layer shadow + specular edge)."""
    effect = QGraphicsDropShadowEffect()
    if theme == "dark":
        effect.setColor(QColor(0, 0, 0, 110))
        effect.setBlurRadius(36)
        effect.setOffset(0, 14)
    else:
        effect.setColor(QColor(14, 42, 90, 38))
        effect.setBlurRadius(32)
        effect.setOffset(0, 12)
    return effect


class RootWidget(QWidget):
    """Window background: gradient + radial accent glows (the fixed
    backdrop the frosted cards sit on)."""

    def __init__(self, theme: str):
        super().__init__(objectName="root")
        self._theme = theme

    def paintEvent(self, _event):
        t = theme_mod.tokens(self._theme)
        painter = QPainter(self)
        grad = QLinearGradient(0, 0, self.width(), self.height())
        grad.setColorAt(0, QColor(t["bg"]))
        grad.setColorAt(1, QColor(t["bg2"]))
        painter.fillRect(self.rect(), grad)
        for cx, cy, radius, key in ((0.32, 0.18, 460, "glow"),
                                    (0.88, 0.92, 420, "glow2")):
            glow = QRadialGradient(self.width() * cx, self.height() * cy,
                                   radius)
            color = QColor(t[key].replace("rgba", "rgba"))
            # tokens store rgba() strings; parse alpha manually
            parts = t[key][5:-1].split(",")
            color = QColor(int(parts[0]), int(parts[1]), int(parts[2]),
                           int(float(parts[3]) * 255))
            glow.setColorAt(0, color)
            transparent = QColor(color)
            transparent.setAlpha(0)
            glow.setColorAt(0.68, transparent)
            painter.fillRect(self.rect(), glow)
        painter.end()


class PremiumToggle(QPushButton):
    """50x29 pill switch, green gradient when on, sliding white knob.
    Keeps the QPushButton checkable API (click/setChecked/toggled)."""

    def __init__(self, checked: bool = False):
        super().__init__()
        self.setCheckable(True)
        self.setFixedSize(50, 29)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self._pos = 1.0 if checked else 0.0
        self.setChecked(checked)
        self._anim = QPropertyAnimation(self, b"knobPos", self)
        self._anim.setDuration(220)
        self._anim.setEasingCurve(QEasingCurve.Type.OutCubic)
        self.toggled.connect(self._animate)

    def _get_pos(self) -> float:
        return self._pos

    def _set_pos(self, value: float):
        self._pos = value
        self.update()

    knobPos = Property(float, _get_pos, _set_pos)

    def _animate(self, checked: bool):
        self._anim.stop()
        self._anim.setStartValue(self._pos)
        self._anim.setEndValue(1.0 if checked else 0.0)
        self._anim.start()

    def _refresh(self):
        # Compatibility with the old Toggle API (start-toggle rollback).
        self._pos = 1.0 if self.isChecked() else 0.0
        self.update()

    def paintEvent(self, _event):
        t = theme_mod.tokens(theme_mod.CURRENT)
        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        rect = QRectF(0.5, 0.5, self.width() - 1, self.height() - 1)
        if self.isChecked() or self._pos > 0.5:
            grad = QLinearGradient(0, 0, self.width(), 0)
            grad.setColorAt(0, QColor("#22C55E"))
            grad.setColorAt(1, QColor("#16A34A"))
            painter.setBrush(grad)
            painter.setPen(Qt.PenStyle.NoPen)
        else:
            painter.setBrush(QColor(t["track"].replace("rgba", "rgba"))
                             if False else self._rgba(t["track"]))
            painter.setPen(QPen(self._rgba(t["border"]), 1))
        painter.drawRoundedRect(rect, 14.5, 14.5)
        # Knob travels toward the inline-end when on (RTL mirrors).
        rtl = self.layoutDirection() == Qt.LayoutDirection.RightToLeft
        travel = self.width() - 29
        x = 3.5 + (travel * (1 - self._pos) if rtl else travel * self._pos)
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(QColor(10, 30, 70, 60))
        painter.drawEllipse(QRectF(x, 4.5, 22, 22))
        painter.setBrush(QColor("#FFFFFF"))
        painter.drawEllipse(QRectF(x, 3.5, 22, 22))
        painter.end()

    @staticmethod
    def _rgba(value: str) -> QColor:
        parts = value[5:-1].split(",")
        return QColor(int(parts[0]), int(parts[1]), int(parts[2]),
                      int(float(parts[3]) * 255))


class DiscButton(QPushButton):
    """Signature connect disc (168px) inside a 196px wrap: glass
    gradient, power glyph, label and a state halo (Armin 2026-12-20):
    disconnected = clean calm red halo, connecting = amber halo with
    rotating arc, connected = luminous green halo with a gentle pulse
    (breathing disc + pulse rings + orbit arc). Clear in light and
    dark. Dotted wave under the disc. State via the Qt ``state``
    property (off/connecting/connected/error)."""

    def __init__(self, text: str = ""):
        super().__init__(text)
        self.setObjectName("disc")
        self.setFixedSize(214, 214)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setProperty("state", "off")
        self._angle = 0.0
        self._pulse = 0.0
        self._hover = 0.0
        self._timer = QTimer(self)
        self._timer.setInterval(40)
        self._timer.timeout.connect(self._tick)

    def set_state(self, state: str):
        self.setProperty("state", state)
        if state in ("connecting", "connected"):
            self._timer.start()
        else:
            self._timer.stop()
        self.update()

    def _tick(self):
        self._angle = (self._angle + 10) % 360
        self._pulse = (self._pulse + 0.016) % 1.0
        self.update()

    def enterEvent(self, event):
        self._hover = 1.0
        self.update()
        super().enterEvent(event)

    def leaveEvent(self, event):
        self._hover = 0.0
        self.update()
        super().leaveEvent(event)

    def paintEvent(self, _event):
        state = self.property("state") or "off"
        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        cx, cy = self.width() / 2, 98.0
        disc_r = 84.0
        if state == "connected":
            disc_r *= 1.0 + 0.012 * math.sin(self._pulse * math.pi * 2)
        if self._hover:
            cy -= 2
        if self.isDown():
            disc_r *= 0.965
        # dotted wave under the disc
        for i in range(41):
            x = 12 + i * (self.width() - 24) / 40
            phase = (x - 12) / 46.0
            y = 202 + math.sin(phase) * 7
            alpha = int(70 + abs(math.sin(phase)) * 110)
            painter.setPen(Qt.PenStyle.NoPen)
            painter.setBrush(QColor(33, 150, 243, alpha))
            painter.drawEllipse(QPointF(x, y), 2.1, 2.1)
        # state halo: soft radial glow behind the disc, both themes
        halo_rgb = {"off": (255, 51, 68), "error": (255, 51, 68),
                    "connecting": (245, 158, 11),
                    "connected": (34, 197, 94)}.get(
                        state, (255, 51, 68))
        if state == "connected":
            breathe = 0.5 + 0.5 * math.sin(self._pulse * math.pi * 2)
            halo_r = disc_r + 26 + breathe * 8
            halo_alpha = int(140 + breathe * 60)
        elif state == "connecting":
            halo_r, halo_alpha = disc_r + 24, 150
        else:  # off/error: clean, calm, static red
            halo_r, halo_alpha = disc_r + 24, 145
        halo = QRadialGradient(QPointF(cx, cy), halo_r)
        inner = QColor(*halo_rgb, halo_alpha)
        mid = QColor(*halo_rgb, int(halo_alpha * 0.55))
        edge = QColor(*halo_rgb, 0)
        halo.setColorAt(0.55, inner)
        halo.setColorAt(0.80, mid)
        halo.setColorAt(1.0, edge)
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(halo)
        painter.drawEllipse(QPointF(cx, cy), halo_r, halo_r)
        # outer ring
        painter.setBrush(Qt.BrushStyle.NoBrush)
        painter.setPen(QPen(QColor(33, 150, 243, 56), 2))
        painter.drawEllipse(QPointF(cx, cy), 96, 96)
        if state == "connecting":
            arc_rect = QRectF(cx - 96, cy - 96, 192, 192)
            painter.setPen(QPen(QColor("#F59E0B"), 3,
                                Qt.PenStyle.SolidLine,
                                Qt.PenCapStyle.RoundCap))
            painter.drawArc(arc_rect, int(-self._angle * 16),
                            int(265 * 16))
        if state == "connected":
            for offset in (0.0, 0.5):
                p = (self._pulse + offset) % 1.0
                r = disc_r + 6 + p * 22
                painter.setPen(QPen(QColor(34, 197, 94,
                                           int(110 * (1 - p))), 2))
                painter.drawEllipse(QPointF(cx, cy), r, r)
            orbit = QRectF(cx - 105, cy - 105, 210, 210)
            painter.setPen(QPen(QColor(34, 197, 94, 170), 2.5,
                                Qt.PenStyle.SolidLine,
                                Qt.PenCapStyle.RoundCap))
            painter.drawArc(orbit, int(-self._angle * 16 / 5),
                            int(110 * 16))
        # disc body
        stops = {
            "off": ("#A9D8FF", "#7FC4FF", "#2F7FE0", "#174A9E"),
            "error": ("#FFC4C4", "#FF8A8A", "#E5484D", "#9E1B1B"),
            "connecting": ("#FFE1A8", "#F5B544", "#E8930C", "#B45309"),
            "connected": ("#8FF0B3", "#2FCB6B", "#17A34A", "#0B6E35"),
        }.get(state, ("#A9D8FF", "#7FC4FF", "#2F7FE0", "#174A9E"))
        grad = QRadialGradient(cx - disc_r * 0.35, cy - disc_r * 0.45,
                               disc_r * 1.55)
        grad.setColorAt(0, QColor(stops[0]))
        grad.setColorAt(0.35, QColor(stops[1]))
        grad.setColorAt(0.68, QColor(stops[2]))
        grad.setColorAt(1, QColor(stops[3]))
        # soft coloured shadow
        painter.setPen(Qt.PenStyle.NoPen)
        shadow_color = QColor(stops[2])
        shadow_color.setAlpha(90)
        painter.setBrush(shadow_color)
        painter.drawEllipse(QPointF(cx, cy + 12), disc_r, disc_r)
        painter.setBrush(grad)
        ring = QColor("#FF3344") if state in ("off", "error") \
            else QColor(255, 255, 255, 165)
        painter.setPen(QPen(ring, 3))
        painter.drawEllipse(QPointF(cx, cy), disc_r, disc_r)
        # glass specular sweep
        if self._hover:
            painter.save()
            clip = QPainterPath()
            clip.addEllipse(QPointF(cx, cy), disc_r, disc_r)
            painter.setClipPath(clip)
            sweep = QLinearGradient(cx - disc_r, cy - disc_r,
                                    cx + disc_r, cy + disc_r)
            sweep.setColorAt(0.32, QColor(255, 255, 255, 0))
            sweep.setColorAt(0.48, QColor(255, 255, 255, 70))
            sweep.setColorAt(0.62, QColor(255, 255, 255, 0))
            painter.fillRect(QRectF(cx - disc_r, cy - disc_r,
                                    disc_r * 2, disc_r * 2), sweep)
            painter.restore()
        # power glyph
        painter.setPen(QPen(QColor("#FFFFFF"), 4.5,
                            Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap))
        painter.setBrush(Qt.BrushStyle.NoBrush)
        glyph_r = 21
        painter.drawArc(QRectF(cx - glyph_r, cy - 34, glyph_r * 2,
                               glyph_r * 2), int(125 * 16), int(290 * 16))
        painter.drawLine(QPointF(cx, cy - 42), QPointF(cx, cy - 20))
        # label
        font = QFont(self.font())
        font.setPixelSize(19)
        font.setBold(True)
        painter.setFont(font)
        painter.setPen(QColor(10, 45, 110, 110))
        painter.drawText(QRectF(cx - disc_r, cy + 17, disc_r * 2, 30),
                         Qt.AlignmentFlag.AlignCenter, self.text())
        painter.setPen(QColor("#FFFFFF"))
        painter.drawText(QRectF(cx - disc_r, cy + 16, disc_r * 2, 30),
                         Qt.AlignmentFlag.AlignCenter, self.text())
        painter.end()


class Sparkline(QWidget):
    """Real ping history line (green). Empty history shows the flat
    preview baseline only as a track, never fake data points with a
    value: values are appended from proven in-tunnel ping only."""

    def __init__(self):
        super().__init__()
        self.setFixedHeight(34)
        self.setMinimumWidth(120)
        self._values: list[float] = []

    def push(self, value: float):
        if value and value > 0:
            self._values.append(float(value))
            self._values = self._values[-28:]
            self.update()

    def clear(self):
        self._values = []
        self.update()

    def paintEvent(self, _event):
        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        w, h = self.width(), self.height()
        if len(self._values) < 2:
            # faint baseline track (no invented measurements)
            painter.setPen(QPen(QColor(22, 163, 74, 70), 2,
                                Qt.PenStyle.DashLine))
            painter.drawLine(QPointF(2, h - 6), QPointF(w - 2, h - 6))
            painter.end()
            return
        lo, hi = min(self._values), max(self._values)
        span = max(hi - lo, 1.0)
        path = QPainterPath()
        for i, value in enumerate(self._values):
            x = 2 + i * (w - 4) / max(len(self._values) - 1, 1)
            y = 4 + (1 - (value - lo) / span) * (h - 10)
            if i == 0:
                path.moveTo(x, y)
            else:
                path.lineTo(x, y)
        painter.setPen(QPen(QColor("#16A34A"), 2.2,
                            Qt.PenStyle.SolidLine, Qt.PenCapStyle.RoundCap,
                            Qt.PenJoinStyle.RoundJoin))
        painter.drawPath(path)
        painter.end()
