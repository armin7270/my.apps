"""Orbital Glass connect orb — the Home connect button from Stitch Concept A.

A QPainter widget: frosted-glass disc, power glyph, a status light dot and a
state-coloured glowing ring. While CONNECTING a gradient arc
(#2196F3 -> #5203D5 -> #00DAF3) rotates around the disc (~1.6 s/rev) and the
amber status light pulses; while CONNECTED the ring is a steady #00E0B4 and
the session timer (fed by the window) is drawn under the glyph.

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

_GRADIENT_STOPS = ("#2196F3", "#5203D5", "#00DAF3", "#2196F3")
_REV_SECONDS = 1.6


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
            self._pulse = (self._pulse + elapsed / 2.4) % 1.0
            self._phase = (self._phase + elapsed * 0.35) % (2 * math.pi)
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
        breathe = 1.0 + (0.018 * pulse if connected else 0.0)

        # Layered ambient halo in the state colour (Android hero glow).
        for radius, alpha in ((110, 16), (96, 26), (84, 40)):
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

        # Particle halo: deterministic dots on two slow orbits.
        painter.setPen(Qt.NoPen)
        for index in range(26):
            orbit = 100.0 if index % 2 else 90.0
            angle = index * 2.399963 + self._phase * (0.22 if index % 2 else -0.16)
            wobble = 2.2 * math.sin(index * 1.7 + self._pulse * 2 * math.pi)
            point = QPointF(center.x() + math.cos(angle) * (orbit + wobble),
                            center.y() + math.sin(angle) * (orbit + wobble))
            dot = QColor(color)
            dot.setAlpha(46 + (index * 37) % 90 if connected or self.state == "connecting" else 30)
            painter.setBrush(dot)
            r = 1.1 + (index % 3) * 0.55
            painter.drawEllipse(point, r, r)

        # Pearl disc (Android hero): bright glass face, soft inner shadow.
        disc_r = 80.0 * breathe
        disc_rect = QRectF(112 - disc_r, 112 - disc_r, disc_r * 2, disc_r * 2)
        face = QLinearGradient(112, 112 - disc_r, 112, 112 + disc_r)
        if light:
            face.setColorAt(0, QColor(255, 255, 255, 255))
            face.setColorAt(0.55, QColor(240, 246, 252, 255))
            face.setColorAt(1, QColor(219, 232, 246, 255))
        else:
            face.setColorAt(0, QColor(38, 58, 92, 235))
            face.setColorAt(0.55, QColor(24, 40, 68, 238))
            face.setColorAt(1, QColor(15, 27, 48, 242))
        painter.setBrush(face)
        rim = QColor(color); rim.setAlpha(120 if connected else 74)
        painter.setPen(QPen(rim, 1.4))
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

        # State ring: rotating gradient arc while connecting, steady glow else.
        ring_rect = QRectF(112 - 92 * breathe, 112 - 92 * breathe,
                           184 * breathe, 184 * breathe)
        painter.setBrush(Qt.NoBrush)
        if self.state == "connecting":
            track = QColor(color); track.setAlpha(52)
            painter.setPen(QPen(track, 4.0)); painter.drawEllipse(ring_rect)
            gradient = QConicalGradient(center, -math.degrees(self._phase))
            for index, stop in enumerate(_GRADIENT_STOPS):
                gradient.setColorAt(index / (len(_GRADIENT_STOPS) - 1), QColor(stop))
            pen = QPen(QBrush(gradient), 4.5); pen.setCapStyle(Qt.RoundCap)
            painter.setPen(pen); painter.drawEllipse(ring_rect)
        else:
            for width, alpha in ((9.0, 26), (5.0, 52), (3.0, 235 if connected else 150)):
                ring = QColor(color); ring.setAlpha(alpha)
                painter.setPen(QPen(ring, width)); painter.drawEllipse(ring_rect)

        # Status light dot with halo.
        dot_center = QPointF(112 + 92 * breathe * math.cos(math.radians(-45)),
                             112 + 92 * breathe * math.sin(math.radians(-45)))
        halo = QColor(color)
        halo.setAlpha(70 + (int(pulse * 70) if self.state == "connecting" else 0))
        painter.setPen(Qt.NoPen); painter.setBrush(halo)
        painter.drawEllipse(dot_center, 11, 11)
        painter.setBrush(color)
        painter.drawEllipse(dot_center, 5.5, 5.5)
        painter.setBrush(QColor(255, 255, 255, 210))
        painter.drawEllipse(QPointF(dot_center.x() - 1.6, dot_center.y() - 1.6), 1.7, 1.7)

        # Power glyph in the state colour, soft shadow beneath.
        glyph_color = color if self.state != "disconnected" else QColor(
            _theme.BRAND_ACCENT if not light else "#1565C0")
        for dy, alpha in ((2.0, 60), (0.0, 255)):
            gc = QColor(glyph_color); gc.setAlpha(alpha)
            pen = QPen(gc, 8.0); pen.setCapStyle(Qt.RoundCap)
            painter.setPen(pen); painter.setBrush(Qt.NoBrush)
            arc_rect = QRectF(112 - 31, 112 - 36 + dy, 62, 62)
            painter.drawArc(arc_rect, int((90 + 56) * 16), int((360 - 2 * 56) * 16))
            painter.drawLine(QPointF(112, 112 - 46 + dy), QPointF(112, 112 - 10 + dy))

        session_text = self._session_text
        if not session_text and connected and self._connected_since is not None:
            elapsed = int(time.monotonic() - self._connected_since)
            hours, remainder = divmod(elapsed, 3600)
            minutes, seconds = divmod(remainder, 60)
            session_text = f"{hours:02}:{minutes:02}:{seconds:02}"
        if connected and session_text:
            font = QFont("Rubik"); font.setPixelSize(16); font.setBold(True)
            painter.setFont(font)
            painter.setPen(QColor(_theme.aurora_palette()["secondary"]))
            painter.drawText(QRectF(32, 148, 160, 24), Qt.AlignCenter, session_text)
        painter.end()
