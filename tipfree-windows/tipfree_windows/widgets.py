"""Custom-painted widgets in Armin's approved aurora theme:
glass connect disc with aurora ring and three-state halo
(calm red disconnected / rotating amber connecting / luminous green
connected), navy-teal pill toggle, real ping sparkline and the
activity traffic chart. All values painted are real app data;
empty histories show only a faint baseline, never invented points.
"""

from __future__ import annotations

import math

from PySide6.QtCore import (Property, QEasingCurve, QPointF, QPropertyAnimation,
                            QRectF, Qt, QTimer)
from PySide6.QtGui import (QColor, QConicalGradient, QFont, QLinearGradient,
                           QPainter, QPainterPath, QPen, QRadialGradient)
from PySide6.QtWidgets import QGraphicsDropShadowEffect, QPushButton, QWidget

from . import theme as theme_mod


def card_shadow(theme: str) -> QGraphicsDropShadowEffect:
    """Layered soft shadow under the raised glass cards."""
    effect = QGraphicsDropShadowEffect()
    if theme == "dark":
        effect.setColor(QColor(0, 0, 0, 120))
        effect.setBlurRadius(34)
        effect.setOffset(0, 12)
    else:
        effect.setColor(QColor(16, 27, 49, 36))
        effect.setBlurRadius(30)
        effect.setOffset(0, 10)
    return effect


def _rgba(value: str) -> QColor:
    if value.startswith("rgba"):
        parts = value[5:-1].split(",")
        return QColor(int(parts[0]), int(parts[1]), int(parts[2]),
                      int(float(parts[3]) * 255))
    return QColor(value)


class RootWidget(QWidget):
    """Aurora background: polar-night / aurora-dawn gradient with
    soft aurora ribbons (green -> cyan -> violet -> pink) and, in
    dark, stars. Matches Armin's approved preview 2026-12-30."""

    def __init__(self, theme: str):
        super().__init__(objectName="root")
        self._theme = theme

    def paintEvent(self, _event):
        dark = self._theme == "dark"
        t = theme_mod.tokens(self._theme)
        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        w, h = self.width(), self.height()
        grad = QLinearGradient(0, 0, w, h)
        if dark:
            grad.setColorAt(0, QColor("#03060F"))
            grad.setColorAt(0.55, QColor("#06122A"))
            grad.setColorAt(1, QColor("#081A33"))
        else:
            grad.setColorAt(0, QColor("#A7F3D0"))
            grad.setColorAt(0.38, QColor("#BAE6FD"))
            grad.setColorAt(0.72, QColor("#DDD6FE"))
            grad.setColorAt(1, QColor("#FBCFE8"))
        painter.fillRect(self.rect(), grad)
        # aurora ribbons: three soft bezier bands across the top
        ribbons = [("#2EE6A8", 0.10, 0.30), ("#22D3EE", 0.22, 0.24),
                   ("#8B7CF6", 0.36, 0.18), ("#F472B6", 0.50, 0.13)]
        if not dark:
            ribbons = [("#10B981", 0.08, 0.20), ("#0EA5E9", 0.20, 0.16),
                       ("#8B5CF6", 0.34, 0.13), ("#EC4899", 0.48, 0.10)]
        painter.setPen(Qt.PenStyle.NoPen)
        for i, (hex_color, y0, alpha) in enumerate(ribbons):
            color = QColor(hex_color)
            color.setAlphaF(alpha if dark else alpha)
            path = QPainterPath()
            top = h * y0
            path.moveTo(-w * 0.1, top + h * 0.16)
            path.cubicTo(w * 0.25, top - h * 0.10, w * 0.55,
                         top + h * 0.22, w * 1.1, top - h * 0.04)
            path.lineTo(w * 1.1, top + h * (0.16 + i * 0.02))
            path.cubicTo(w * 0.55, top + h * 0.34, w * 0.25,
                          top + h * 0.04, -w * 0.1, top + h * 0.30)
            path.closeSubpath()
            painter.setBrush(color)
            painter.drawPath(path)
        if dark:
            # deterministic stars
            painter.setBrush(QColor(255, 255, 255, 170))
            seed = 1234567
            for _ in range(90):
                seed = (seed * 1103515245 + 12345) % (2 ** 31)
                x = seed % max(w, 1)
                seed = (seed * 1103515245 + 12345) % (2 ** 31)
                y = seed % max(int(h * 0.7), 1)
                r = 1.0 + (seed % 3) * 0.5
                painter.drawEllipse(QPointF(x, y), r, r)
        # ambient halo behind the hero
        rtl = self.layoutDirection() == Qt.LayoutDirection.RightToLeft
        cx = w * (0.40 if rtl else 0.60)
        cy = h * 0.42
        glow = QRadialGradient(cx, cy, 430)
        color = _rgba(t["glow"])
        glow.setColorAt(0, color)
        transparent = QColor(color)
        transparent.setAlpha(0)
        glow.setColorAt(0.72, transparent)
        painter.fillRect(self.rect(), glow)
        painter.end()


class PremiumToggle(QPushButton):
    """Pill switch as in the frames: deep teal (#006687) when on,
    pale #D9E2FF track when off, white sliding knob. Keeps the
    QPushButton checkable API (click/setChecked/toggled)."""

    def __init__(self, checked: bool = False):
        super().__init__()
        self.setCheckable(True)
        self.setFixedSize(48, 27)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self._pos = 1.0 if checked else 0.0
        self.setChecked(checked)
        self._anim = QPropertyAnimation(self, b"knobPos", self)
        self._anim.setDuration(160)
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
        self._pos = 1.0 if self.isChecked() else 0.0
        self.update()

    def paintEvent(self, _event):
        dark = theme_mod.CURRENT == "dark"
        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        rect = QRectF(0.5, 0.5, self.width() - 1, self.height() - 1)
        if self.isChecked() or self._pos > 0.5:
            grad = QLinearGradient(0, 0, 0, self.height())
            grad.setColorAt(0, QColor("#2EE6A8"))
            grad.setColorAt(0.55, QColor("#0EA5E9"))
            grad.setColorAt(1, QColor("#8B5CF6"))
            painter.setBrush(grad)
            painter.setPen(QPen(QColor(255, 255, 255, 70), 1))
        else:
            painter.setBrush(QColor("#12264A") if dark
                             else QColor("#DDEBFF"))
            painter.setPen(QPen(QColor(110, 121, 128, 90), 1))
        painter.drawRoundedRect(rect, 13.5, 13.5)
        # Knob travels toward the inline-end when on (RTL mirrors):
        # frames show the on-knob at the left in Persian.
        rtl = self.layoutDirection() == Qt.LayoutDirection.RightToLeft
        travel = self.width() - 27
        x = 3 + (travel * (1 - self._pos) if rtl else travel * self._pos)
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(QColor(16, 27, 49, 55))
        painter.drawEllipse(QRectF(x, 4, 21, 21))
        painter.setBrush(QColor("#FFFFFF"))
        painter.drawEllipse(QRectF(x, 3, 21, 21))
        painter.end()


class DiscButton(QPushButton):
    """Stitch connect disc: white glass disc, orange ring, state
    glyph (red power / amber spinner / green shield), label and
    engine sub-label, thin state halo ring with soft glow around
    it. State via the Qt ``state`` property
    (off/connecting/connected/error)."""

    def __init__(self, text: str = ""):
        super().__init__(text)
        self.setObjectName("disc")
        self.setFixedSize(272, 272)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self.setProperty("state", "off")
        self._sub = ""
        self._angle = 0.0
        self._pulse = 0.0
        self._timer = QTimer(self)
        self._timer.setInterval(40)
        self._timer.timeout.connect(self._tick)

    def set_sub(self, text: str):
        self._sub = text
        self.update()

    def set_state(self, state: str):
        self.setProperty("state", state)
        if state in ("connecting", "connected"):
            self._timer.start()
        else:
            self._timer.stop()
        self.update()

    def _tick(self):
        self._angle = (self._angle + 6) % 360
        self._pulse = (self._pulse + 0.014) % 1.0
        self.update()

    def paintEvent(self, _event):
        state = self.property("state") or "off"
        dark = theme_mod.CURRENT == "dark"
        t = theme_mod.tokens(theme_mod.CURRENT)
        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        cx, cy = self.width() / 2, self.height() / 2
        disc_r = min(self.width(), self.height()) * 0.375
        if self.isDown():
            disc_r *= 0.98
        halo_rgb = {"off": (239, 68, 68), "error": (239, 68, 68),
                    "connecting": (245, 158, 11),
                    "connected": (16, 185, 129)}.get(state, (239, 68, 68))
        # soft state glow behind the disc
        breathe = 0.5 + 0.5 * math.sin(self._pulse * math.pi * 2)
        glow_r = disc_r + 44 + (breathe * 8 if state == "connected" else 0)
        glow = QRadialGradient(QPointF(cx, cy), glow_r)
        base_alpha = 135 if state == "connected" else 118
        glow.setColorAt(0.62, QColor(*halo_rgb, base_alpha))
        glow.setColorAt(0.85, QColor(*halo_rgb, int(base_alpha * 0.4)))
        glow.setColorAt(1.0, QColor(*halo_rgb, 0))
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(glow)
        painter.drawEllipse(QPointF(cx, cy), glow_r, glow_r)
        # thin halo ring (rotating amber arc while connecting)
        ring_r = disc_r + 26
        painter.setBrush(Qt.BrushStyle.NoBrush)
        painter.setPen(QPen(QColor(*halo_rgb, 150), 2))
        painter.drawEllipse(QPointF(cx, cy), ring_r, ring_r)
        if state == "connecting":
            arc = QRectF(cx - ring_r, cy - ring_r, ring_r * 2, ring_r * 2)
            painter.setPen(QPen(QColor("#F59E0B"), 5,
                                Qt.PenStyle.SolidLine,
                                Qt.PenCapStyle.RoundCap))
            painter.drawArc(arc, int(-self._angle * 16), int(120 * 16))
            painter.setPen(QPen(QColor(245, 158, 11, 110), 5,
                                Qt.PenStyle.SolidLine,
                                Qt.PenCapStyle.RoundCap))
            painter.drawArc(arc, int((-self._angle + 190) * 16),
                            int(55 * 16))
        # disc body: white glass (light) / lifted navy (dark)
        grad = QRadialGradient(cx - disc_r * 0.35, cy - disc_r * 0.5,
                               disc_r * 1.7)
        grad.setColorAt(0, QColor(t["disc1"]))
        grad.setColorAt(0.55, QColor(t["disc2"]))
        grad.setColorAt(1, QColor(t["disc3"]))
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(QColor(16, 27, 49, 42 if not dark else 90))
        painter.drawEllipse(QPointF(cx, cy + 10), disc_r, disc_r)
        painter.setBrush(grad)
        ring_grad = QConicalGradient(QPointF(cx, cy), 0)
        ring_grad.setColorAt(0, QColor("#2EE6A8"))
        ring_grad.setColorAt(0.35, QColor("#22D3EE"))
        ring_grad.setColorAt(0.65, QColor("#8B7CF6"))
        ring_grad.setColorAt(0.85, QColor("#F472B6"))
        ring_grad.setColorAt(1, QColor("#2EE6A8"))
        painter.setPen(QPen(ring_grad, 6))
        painter.drawEllipse(QPointF(cx, cy), disc_r, disc_r)
        # inner hairline ring, as in the frames
        painter.setBrush(Qt.BrushStyle.NoBrush)
        painter.setPen(QPen(QColor(110, 121, 128, 46), 1))
        painter.drawEllipse(QPointF(cx, cy), disc_r - 9, disc_r - 9)
        # state glyph
        glyph_y = cy - disc_r * 0.30
        if state == "connected":
            self._shield(painter, cx, glyph_y, QColor("#10B981"))
        elif state == "connecting":
            self._spinner(painter, cx, glyph_y, QColor("#F59E0B"))
        else:
            self._power(painter, cx, glyph_y, QColor("#EF4444"))
        # label + sub-label
        font = QFont(self.font())
        font.setPixelSize(17)
        font.setBold(True)
        painter.setFont(font)
        painter.setPen(QColor(t["text"]))
        painter.drawText(QRectF(cx - disc_r, cy + disc_r * 0.06,
                                disc_r * 2, 28),
                         Qt.AlignmentFlag.AlignCenter, self.text())
        if self._sub:
            sub_font = QFont(self.font())
            sub_font.setPixelSize(12.5)
            sub_font.setBold(state == "connecting")
            painter.setFont(sub_font)
            painter.setPen(QColor("#B45309") if state == "connecting"
                           else QColor(t["accent"]))
            painter.drawText(QRectF(cx - disc_r, cy + disc_r * 0.34,
                                    disc_r * 2, 22),
                             Qt.AlignmentFlag.AlignCenter, self._sub)
        painter.end()

    @staticmethod
    def _power(painter, cx, cy, color):
        painter.setBrush(Qt.BrushStyle.NoBrush)
        painter.setPen(QPen(color, 4.5, Qt.PenStyle.SolidLine,
                            Qt.PenCapStyle.RoundCap))
        r = 20
        painter.drawArc(QRectF(cx - r, cy - r + 4, r * 2, r * 2),
                        int(125 * 16), int(290 * 16))
        painter.drawLine(QPointF(cx, cy - r - 4), QPointF(cx, cy + 2))

    @staticmethod
    def _shield(painter, cx, cy, color):
        path = QPainterPath()
        path.moveTo(cx, cy - 24)
        path.lineTo(cx + 19, cy - 17)
        path.lineTo(cx + 19, cy + 2)
        path.cubicTo(cx + 19, cy + 15, cx + 10, cy + 21, cx, cy + 25)
        path.cubicTo(cx - 10, cy + 21, cx - 19, cy + 15, cx - 19, cy + 2)
        path.lineTo(cx - 19, cy - 17)
        path.closeSubpath()
        painter.setBrush(Qt.BrushStyle.NoBrush)
        painter.setPen(QPen(color, 4, Qt.PenStyle.SolidLine,
                            Qt.PenCapStyle.RoundCap,
                            Qt.PenJoinStyle.RoundJoin))
        painter.drawPath(path)
        painter.drawLine(QPointF(cx - 8, cy + 1), QPointF(cx - 2.5, cy + 7))
        painter.drawLine(QPointF(cx - 2.5, cy + 7), QPointF(cx + 9, cy - 6))

    def _spinner(self, painter, cx, cy, color):
        painter.setBrush(Qt.BrushStyle.NoBrush)
        for i in range(8):
            ang = math.radians(self._angle * 2 + i * 45)
            alpha = 70 + int(185 * (i / 7))
            c = QColor(color)
            c.setAlpha(alpha)
            painter.setPen(QPen(c, 4.5, Qt.PenStyle.SolidLine,
                                Qt.PenCapStyle.RoundCap))
            painter.drawLine(
                QPointF(cx + math.cos(ang) * 11, cy + math.sin(ang) * 11),
                QPointF(cx + math.cos(ang) * 20, cy + math.sin(ang) * 20))


class Sparkline(QWidget):
    """Real ping history line. Empty history shows the flat dashed
    baseline of the disconnected frame only — never fake points."""

    def __init__(self):
        super().__init__()
        self.setFixedHeight(34)
        self.setMinimumWidth(120)
        self._values: list[float] = []
        self._color = QColor("#10B981")

    def set_color(self, color: str):
        self._color = QColor(color)
        self.update()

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
            painter.setPen(QPen(QColor(110, 121, 128, 110), 2,
                                Qt.PenStyle.DashLine))
            painter.drawLine(QPointF(2, h - 8), QPointF(w - 2, h - 8))
            painter.end()
            return
        lo, hi = min(self._values), max(self._values)
        span = max(hi - lo, 1.0)
        path = QPainterPath()
        for i, value in enumerate(self._values):
            x = 2 + i * (w - 4) / max(len(self._values) - 1, 1)
            y = 4 + (1 - (value - lo) / span) * (h - 12)
            if i == 0:
                path.moveTo(x, y)
            else:
                path.lineTo(x, y)
        painter.setPen(QPen(self._color, 2.2, Qt.PenStyle.SolidLine,
                            Qt.PenCapStyle.RoundCap,
                            Qt.PenJoinStyle.RoundJoin))
        painter.drawPath(path)
        painter.end()


class TrafficChart(QWidget):
    """Activity-page live traffic chart (download cyan filled,
    upload orange) fed only by real counter deltas."""

    def __init__(self):
        super().__init__()
        self.setMinimumHeight(150)
        self._dl: list[float] = []
        self._ul: list[float] = []

    def push(self, dl_mbps: float, ul_mbps: float):
        self._dl.append(max(0.0, float(dl_mbps)))
        self._ul.append(max(0.0, float(ul_mbps)))
        self._dl = self._dl[-40:]
        self._ul = self._ul[-40:]
        self.update()

    def clear(self):
        self._dl, self._ul = [], []
        self.update()

    def paintEvent(self, _event):
        t = theme_mod.tokens(theme_mod.CURRENT)
        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        w, h = self.width(), self.height()
        # inner panel background + dashed grid, as in the frame
        painter.setPen(QPen(_rgba(t["border2"]), 1))
        painter.setBrush(QColor(t["surface2"]))
        painter.drawRoundedRect(QRectF(0.5, 0.5, w - 1, h - 1), 14, 14)
        painter.setPen(QPen(QColor(110, 121, 128, 60), 1,
                            Qt.PenStyle.DashLine))
        for i in range(1, 4):
            y = h * i / 4
            painter.drawLine(QPointF(14, y), QPointF(w - 14, y))
        series = [(self._dl, QColor("#35B6E9"), True),
                  (self._ul, QColor("#FF8A1E"), False)]
        peak = max([1.0] + self._dl + self._ul)
        for values, color, filled in series:
            if len(values) < 2:
                painter.setPen(QPen(color, 2, Qt.PenStyle.DashLine))
                y = h - 30 if filled else h - 16
                painter.drawLine(QPointF(14, y), QPointF(w - 14, y))
                continue
            path = QPainterPath()
            for i, value in enumerate(values):
                x = 14 + i * (w - 28) / max(len(values) - 1, 1)
                y = h - 14 - (value / peak) * (h - 34)
                if i == 0:
                    path.moveTo(x, y)
                else:
                    path.lineTo(x, y)
            if filled:
                fill = QPainterPath(path)
                fill.lineTo(w - 14, h - 10)
                fill.lineTo(14, h - 10)
                fill.closeSubpath()
                c = QColor(color)
                c.setAlpha(46)
                painter.setPen(Qt.PenStyle.NoPen)
                painter.setBrush(c)
                painter.drawPath(fill)
            painter.setBrush(Qt.BrushStyle.NoBrush)
            painter.setPen(QPen(color, 2.4, Qt.PenStyle.SolidLine,
                                Qt.PenCapStyle.RoundCap,
                                Qt.PenJoinStyle.RoundJoin))
            painter.drawPath(path)
        painter.end()


class EnginePill(QPushButton):
    """Sidebar engine pill exactly as the frames: coloured dot at
    the start edge, engine name, selection tick at the end edge on
    the raised white pill."""

    def __init__(self, label: str, color: str):
        super().__init__(label)
        self.setObjectName("engine")
        self.setCheckable(True)
        self.setFixedHeight(29)
        self.setCursor(Qt.CursorShape.PointingHandCursor)
        self._label = label
        self._color = QColor(color)

    def set_label(self, label: str):
        self._label = label
        self.setText(label)
        self.update()

    def paintEvent(self, _event):
        dark = theme_mod.CURRENT == "dark"
        t = theme_mod.tokens(theme_mod.CURRENT)
        painter = QPainter(self)
        painter.setRenderHint(QPainter.RenderHint.Antialiasing)
        rect = QRectF(0.5, 0.5, self.width() - 1, self.height() - 1)
        if self.isChecked():
            grad = QLinearGradient(0, 0, 0, self.height())
            if dark:
                grad.setColorAt(0, QColor("#2A344C"))
                grad.setColorAt(1, QColor("#1F2A41"))
            else:
                grad.setColorAt(0, QColor("#FFFFFF"))
                grad.setColorAt(1, QColor("#EDF1FF"))
            painter.setBrush(grad)
            painter.setPen(QPen(QColor(0, 102, 135, 140), 1))
        else:
            painter.setBrush(QColor(31, 42, 65, 165) if dark
                             else QColor("#E9EDFF"))
            painter.setPen(QPen(_rgba(t["border2"]), 1))
        painter.drawRoundedRect(rect, 14.5, 14.5)
        rtl = self.layoutDirection() == Qt.LayoutDirection.RightToLeft
        cy = self.height() / 2
        dot_x = self.width() - 15 if rtl else 15
        painter.setPen(Qt.PenStyle.NoPen)
        painter.setBrush(self._color)
        painter.drawEllipse(QPointF(dot_x, cy), 4, 4)
        font = QFont(self.font())
        # Tor+WebTunnel must fit in full (the Stitch frame truncated
        # it; Armin's rule fixes that defect, layout stays).
        font.setPixelSize(11 if len(self._label) > 10 else 12)
        font.setBold(self.isChecked())
        painter.setFont(font)
        painter.setPen(QColor(t["text"] if self.isChecked()
                              else t["muted"]))
        text_rect = QRectF(17, 0, self.width() - 34, self.height())
        painter.drawText(text_rect, Qt.AlignmentFlag.AlignCenter,
                         self._label)
        if self.isChecked():
            tick_x = 15 if rtl else self.width() - 15
            painter.setPen(QPen(QColor("#006687" if not dark
                                       else "#72D2FF"), 2,
                                Qt.PenStyle.SolidLine,
                                Qt.PenCapStyle.RoundCap,
                                Qt.PenJoinStyle.RoundJoin))
            painter.drawLine(QPointF(tick_x - 4, cy),
                             QPointF(tick_x - 1, cy + 3.5))
            painter.drawLine(QPointF(tick_x - 1, cy + 3.5),
                             QPointF(tick_x + 4.5, cy - 4))
        painter.end()
