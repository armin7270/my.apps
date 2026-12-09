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
    QBrush, QColor, QConicalGradient, QFont, QPainter, QPainterPath, QPen,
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
            self.update()

    # -- painting -------------------------------------------------------------
    def _state_color(self) -> QColor:
        key = "connected" if self.state == "paused" else self.state
        return QColor(_theme.orbital_state_color(key))

    def paintEvent(self, event):
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing, True)
        side = float(min(self.width(), self.height()))
        scale = side / 224.0
        painter.scale(scale, scale)
        center = QPointF(112.0, 112.0)
        light = _theme.is_light()
        color = self._state_color()
        pulse = 0.5 + 0.5 * math.sin(self._pulse * 2 * math.pi)

        # Ambient glow in the state colour.
        glow_alpha = 46 if self.state == "connecting" else 30
        if self.state == "connecting":
            glow_alpha += int(pulse * 22)
        glow = QRadialGradient(center, 110)
        glow.setColorAt(0, QColor(color.red(), color.green(), color.blue(), glow_alpha))
        glow.setColorAt(0.55, QColor(color.red(), color.green(), color.blue(), 10))
        glow.setColorAt(1, QColor(color.red(), color.green(), color.blue(), 0))
        painter.setPen(Qt.NoPen)
        painter.setBrush(glow)
        painter.drawEllipse(center, 110, 110)

        # Frosted glass disc.
        disc_rect = QRectF(22, 22, 180, 180)
        fill = QColor(255, 255, 255, 20) if not light else QColor(255, 255, 255, 173)
        rim = QColor(255, 255, 255, 71) if not light else QColor(15, 26, 55, 46)
        painter.setBrush(fill)
        painter.setPen(QPen(rim, 1.2))
        painter.drawEllipse(disc_rect)
        # Specular top sheen.
        sheen = QRadialGradient(QPointF(112, 48), 120)
        sheen.setColorAt(0, QColor(255, 255, 255, 46 if not light else 90))
        sheen.setColorAt(1, QColor(255, 255, 255, 0))
        painter.setPen(Qt.NoPen)
        painter.setBrush(sheen)
        painter.drawEllipse(disc_rect)

        ring_rect = QRectF(14, 14, 196, 196)
        if self.state == "connecting":
            gradient = QConicalGradient(center, -math.degrees(self._phase))
            for index, stop in enumerate(_GRADIENT_STOPS):
                gradient.setColorAt(index / (len(_GRADIENT_STOPS) - 1), QColor(stop))
            pen = QPen(QBrush(gradient), 4.0)
            pen.setCapStyle(Qt.RoundCap)
            painter.setPen(pen)
            painter.setBrush(Qt.NoBrush)
            painter.drawEllipse(ring_rect)
        else:
            ring = QColor(color)
            ring.setAlpha(225 if self.state in ("connected", "paused") else 150)
            painter.setPen(QPen(ring, 3.0))
            painter.setBrush(Qt.NoBrush)
            painter.drawEllipse(ring_rect)

        # Status light dot (upper right of the ring), with halo.
        dot_center = QPointF(112 + 98 * math.cos(math.radians(-45)),
                             112 + 98 * math.sin(math.radians(-45)))
        halo_alpha = 60 + (int(pulse * 60) if self.state == "connecting" else 0)
        halo = QColor(color)
        halo.setAlpha(halo_alpha)
        painter.setPen(Qt.NoPen)
        painter.setBrush(halo)
        painter.drawEllipse(dot_center, 11, 11)
        painter.setBrush(color)
        painter.drawEllipse(dot_center, 5.5, 5.5)

        # Power glyph.
        glyph = QColor(_theme.aurora_palette()["text"])
        pen = QPen(color if self.state != "disconnected" else glyph, 7.0)
        pen.setCapStyle(Qt.RoundCap)
        painter.setPen(pen)
        painter.setBrush(Qt.NoBrush)
        arc_rect = QRectF(112 - 30, 112 - 34, 60, 60)
        painter.drawArc(arc_rect, int((90 + 58) * 16), int((360 - 2 * 58) * 16))
        painter.drawLine(QPointF(112, 112 - 44), QPointF(112, 112 - 8))

        # Session timer while connected: elapsed since the window declared
        # the connected state (same monotonic start the status pill uses).
        session_text = self._session_text
        if not session_text and self.state in ("connected", "paused") and self._connected_since is not None:
            elapsed = int(time.monotonic() - self._connected_since)
            hours, remainder = divmod(elapsed, 3600)
            minutes, seconds = divmod(remainder, 60)
            session_text = f"{hours:02}:{minutes:02}:{seconds:02}"
        if self.state in ("connected", "paused") and session_text:
            font = QFont("JetBrains Mono")
            font.setPixelSize(15)
            font.setBold(True)
            painter.setFont(font)
            painter.setPen(QColor(_theme.aurora_palette()["secondary"]))
            painter.drawText(QRectF(32, 150, 160, 24), Qt.AlignCenter, session_text)
        painter.end()
