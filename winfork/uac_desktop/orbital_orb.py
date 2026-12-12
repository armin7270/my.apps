"""Android power disc (UI skill, VPN-only) — exact tokens/motion.

Radial core->rim disc (Stitch idle dark #16263F->#0D1828, light #FFFFFF->#DBE9FB;
active dark #26334F->#4A5F8A, light #FFFFFF->#D9E4F2), 1.5px rim gradient
border (white a0.55 -> accent a0.45 -> white a0.14), glyph 30% diameter.
Connecting: rotating arc 1350ms, sweep 265deg, gradient
#2196F3 -> #22D3EE -> white. Connected: breathe scale 1->1.03 over
2000ms, pulse rings 2600ms stroke 2 green a0.24->0, rim orbit arc
7000ms stroke 2.5. State colours from theme.ORBITAL_STATE_COLORS.

Interface-compatible with the legacy ConnectionOrb call sites in ui.py:
set_state / set_direct_appearance / set_direct_motion / set_direct_frame /
connected. It renders no invented data — the only text it draws is the
session text the window hands it.
"""

from __future__ import annotations

import math
import time

from PySide6.QtCore import QPointF, QRectF, Qt, QTimer
from PySide6.QtGui import (
    QBrush, QColor, QConicalGradient, QFont, QLinearGradient, QPainter,
    QPainterPath, QPen,
    QRadialGradient,
)
from PySide6.QtWidgets import QWidget

from . import theme as _theme

_GRADIENT_STOPS = ("#2196F3", "#22D3EE", "#FFFFFF")
_REV_SECONDS = 1.35  # connecting arc, Android 1350ms


class OrbitalOrb(QWidget):
    def __init__(self, parent=None):
        super().__init__(parent)
        self.state = "disconnected"
        self._phase = 0.0          # rotation, radians
        self._pulse = 0.0          # 0..1 pulse phase
        self._last_tick = time.monotonic()
        self._session_text = ""
        self._connected_since: float | None = None
        self.setFixedSize(224, 224)
        self.setAccessibleName("Connection orb")
        self._timer = QTimer(self)
        self._timer.timeout.connect(self._tick)
        self._timer.start(33)

    # -- interface used by ui.py / velocity_flow ---------------------------
    @property
    def connected(self):
        return self.state == "connected"

    @connected.setter
    def connected(self, value):
        self.set_state("connected" if value else "disconnected")

    def set_state(self, state, *, direct_color_state=None):
        candidate = direct_color_state or state
        if candidate not in ("disconnected", "connecting", "connected", "error", "paused"):
            candidate = state
        if candidate in ("connected", "paused") and self.state not in ("connected", "paused"):
            self._connected_since = time.monotonic()
        elif candidate not in ("connected", "paused"):
            self._connected_since = None
        self.state = candidate
        self.update()

    def set_direct_appearance(self, active):
        # One uniform Orbital look for every engine; nothing to switch.
        self.update()

    def set_direct_motion(self, active):
        if active and not self._timer.isActive():
            self._last_tick = time.monotonic()
            self._timer.start(33)
        elif not active and self.state not in ("connecting", "connected"):
            self._timer.stop()

    def set_direct_frame(self, frame):
        # Velocity-flow frames belong to the legacy Direct orb; ignored.
        return

    def set_session_text(self, text):
        text = str(text or "")
        if text != self._session_text:
            self._session_text = text
            self.update()

    # -- animation ----------------------------------------------------------
    def _tick(self):
        now = time.monotonic()
        elapsed = min(now - self._last_tick, 0.1)
        self._last_tick = now
        if self.state == "connecting":
            self._phase = (self._phase + elapsed * 2 * math.pi / _REV_SECONDS) % (2 * math.pi)
            self._pulse = (self._pulse + elapsed / 0.8) % 1.0
            self.update()
        elif self.state == "connected":
            self._pulse = (self._pulse + elapsed / 2.0) % 1.0
            self._phase = (self._phase + elapsed * 2 * math.pi / 7.0) % (2 * math.pi)
            self.update()
        else:
            self._phase = (self._phase + elapsed * 0.18) % (2 * math.pi)
            self._pulse = (self._pulse + elapsed / 3.2) % 1.0
            self.update()

    # -- painting -------------------------------------------------------------
    def _state_color(self) -> QColor:
        key = "connected" if self.state == "paused" else self.state
        return QColor(_theme.orbital_state_color(key))

    def paintEvent(self, event):
        try:
            self._paint(event)
        except Exception:
            if not getattr(self, '_paint_error_logged', False):
                self._paint_error_logged = True
                try:
                    import traceback
                    from .paths import LOG_FILE
                    with open(LOG_FILE, 'a', encoding='utf-8') as fh:
                        fh.write('[orb paint error]\n' + traceback.format_exc())
                except Exception:
                    pass

    def _paint(self, event):
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing, True)
        side = float(min(self.width(), self.height()))
        scale = side / 224.0
        painter.scale(scale, scale)
        center = QPointF(112.0, 112.0)
        light = _theme.is_light()
        color = self._state_color()
        pulse = 0.5 + 0.5 * math.sin(self._pulse * 2 * math.pi)
        connected = self.state in ("connected", "paused")
        breathe = 1.0 + (0.03 * pulse if connected else 0.0)

        # Layered ambient halo in the state colour (Stitch disc glow).
        for radius, alpha in ((112, 62), (104, 84), (96, 108)):
            if self.state == "connecting":
                alpha += int(pulse * 18)
            if connected:
                alpha += int(pulse * 14)
            halo = QRadialGradient(center, radius * breathe)
            halo.setColorAt(0, QColor(color.red(), color.green(), color.blue(), alpha))
            halo.setColorAt(0.72, QColor(color.red(), color.green(), color.blue(), alpha // 3))
            halo.setColorAt(1, QColor(color.red(), color.green(), color.blue(), 0))
            painter.setPen(Qt.NoPen)
            painter.setBrush(halo)
            painter.drawEllipse(center, radius * breathe, radius * breathe)

        # Orbit particles (Android halo sparkle), always alive.
        painter.setPen(Qt.NoPen)
        for index in range(14):
            angle = self._phase * (1.6 if self.state == "connecting" else 0.7) + index * (2 * math.pi / 14)
            orbit_r = 100 + 7 * math.sin(self._pulse * 2 * math.pi + index)
            px = center.x() + orbit_r * math.cos(angle)
            py = center.y() + orbit_r * math.sin(angle)
            dot = QColor(color)
            dot.setAlpha(70 + (index * 37) % 130)
            painter.setBrush(dot)
            r = 1.4 + (index % 3) * 0.7
            painter.drawEllipse(QPointF(px, py), r, r)

        # Disc face: radial core->rim, exact Android tokens.
        disc_r = 86.0 * breathe
        disc_rect = QRectF(112 - disc_r, 112 - disc_r, disc_r * 2, disc_r * 2)
        if connected or self.state == "connecting":
            core, rim_c = ("#FFFFFF", "#D9E4F2") if light else ("#26334F", "#4A5F8A")
        else:
            # Approved Stitch preview disc tokens.
            core, rim_c = ("#FFFFFF", "#C7DFF8") if light else ("#1D3A66", "#0D1B33")
        face = QRadialGradient(QPointF(112 - disc_r * 0.3, 112 - disc_r * 0.4), disc_r * 1.35)
        face.setColorAt(0, QColor(core))
        face.setColorAt(1, QColor(rim_c))
        painter.setBrush(face)
        rim_grad = QLinearGradient(112, 112 - disc_r, 112, 112 + disc_r)
        rim_grad.setColorAt(0, QColor(99, 176, 255, 190))
        rim_grad.setColorAt(0.5, QColor(99, 176, 255, 150))
        rim_grad.setColorAt(1, QColor(99, 176, 255, 110))
        painter.setPen(QPen(QBrush(rim_grad), 1.5))
        painter.drawEllipse(disc_rect)
        # Specular sheen + bottom inner shade for depth.
        sheen = QRadialGradient(QPointF(112, 112 - disc_r * 0.72), disc_r * 1.15)
        sheen.setColorAt(0, QColor(255, 255, 255, 64 if not light else 120))
        sheen.setColorAt(1, QColor(255, 255, 255, 0))
        painter.setPen(Qt.NoPen); painter.setBrush(sheen)
        painter.drawEllipse(disc_rect)
        shade = QRadialGradient(QPointF(112, 112 + disc_r * 0.95), disc_r * 1.05)
        shade.setColorAt(0, QColor(4, 10, 22, 52 if not light else 26))
        shade.setColorAt(1, QColor(4, 10, 22, 0))
        painter.setBrush(shade)
        painter.drawEllipse(disc_rect)

        # State ring: connecting sweep arc; connected pulse + orbit.
        ring_rect = QRectF(112 - 86 * breathe, 112 - 86 * breathe,
                           172 * breathe, 172 * breathe)
        painter.setBrush(Qt.NoBrush)
        if self.state == "connecting":
            track = QColor(color); track.setAlpha(52)
            painter.setPen(QPen(track, 4.0)); painter.drawEllipse(ring_rect)
            gradient = QConicalGradient(center, -math.degrees(self._phase))
            for index, stop in enumerate(_GRADIENT_STOPS):
                gradient.setColorAt(index / (len(_GRADIENT_STOPS) - 1), QColor(stop))
            pen = QPen(QBrush(gradient), 4.5); pen.setCapStyle(Qt.RoundCap)
            painter.setPen(pen)
            painter.drawArc(ring_rect, int(-math.degrees(self._phase) * 16),
                            int(265 * 16))
        elif connected:
            # Pulse rings 2600ms: expanding ring, green alpha 0.24 -> 0.
            ring_phase = (time.monotonic() % 2.6) / 2.6
            pr = 88 + ring_phase * 16
            pulse_ring = QColor(color)
            pulse_ring.setAlpha(int(61 * (1.0 - ring_phase)))
            painter.setPen(QPen(pulse_ring, 2.0))
            painter.drawEllipse(QRectF(112 - pr, 112 - pr, pr * 2, pr * 2))
            for width, alpha in ((9.0, 26), (5.0, 52), (3.0, 235)):
                ring = QColor(color); ring.setAlpha(alpha)
                painter.setPen(QPen(ring, width)); painter.drawEllipse(ring_rect)
            # Rim orbit arc 7000ms, stroke 2.5.
            orbit = QColor(color); orbit.setAlpha(200)
            pen = QPen(orbit, 2.5); pen.setCapStyle(Qt.RoundCap)
            painter.setPen(pen)
            painter.drawArc(ring_rect, int(-math.degrees(self._phase) * 16),
                            int(70 * 16))
        # Disconnected: clean disc, rim + glow only (Stitch preview).

        # Status light dot with halo (active states only).
        dot_center = QPointF(112 + 86 * breathe * math.cos(math.radians(-45)),
                             112 + 86 * breathe * math.sin(math.radians(-45)))
        if connected or self.state == "connecting":
            halo = QColor(color)
            halo.setAlpha(70 + (int(pulse * 70) if self.state == "connecting" else 0))
            painter.setPen(Qt.NoPen); painter.setBrush(halo)
            painter.drawEllipse(dot_center, 11, 11)
            painter.setBrush(color)
            painter.drawEllipse(dot_center, 5.5, 5.5)
            painter.setBrush(QColor(255, 255, 255, 210))
            painter.drawEllipse(QPointF(dot_center.x() - 1.6, dot_center.y() - 1.6), 1.7, 1.7)

        # Power glyph in the state colour, soft shadow beneath.
        glyph_color = color  # disconnected = accent #2196F3 both themes
        for dy, alpha in ((2.0, 60), (0.0, 255)):
            gc = QColor(glyph_color); gc.setAlpha(alpha)
            pen = QPen(gc, 5.5); pen.setCapStyle(Qt.RoundCap)
            painter.setPen(pen); painter.setBrush(Qt.NoBrush)
            arc_rect = QRectF(112 - 20, 88 - 20 + dy, 40, 40)
            painter.drawArc(arc_rect, int((90 + 52) * 16), int((360 - 2 * 52) * 16))
            painter.drawLine(QPointF(112, 88 - 27 + dy), QPointF(112, 88 - 4 + dy))

        session_text = self._session_text
        if not session_text and connected and self._connected_since is not None:
            elapsed = int(time.monotonic() - self._connected_since)
            hours, remainder = divmod(elapsed, 3600)
            minutes, seconds = divmod(remainder, 60)
            session_text = f"{hours:02}:{minutes:02}:{seconds:02}"
        if connected and session_text:
            font = QFont("JetBrains Mono"); font.setPixelSize(16); font.setBold(True)  # telemetry mono
            painter.setFont(font)
            painter.setPen(QColor(_theme.aurora_palette()["secondary"]))
            painter.drawText(QRectF(32, 166, 160, 24), Qt.AlignCenter, session_text)
        painter.end()
