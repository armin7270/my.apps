"""Home Location + Latency panels (presentation only).

LocationPanel shows the live exit location (place, coords, engine, IP and an
OpenStreetMap tile) supplied by a provider callback; LatencyPanel shows the
latest ping value, MIN/AVG/JITTER stats, a sparkline and a quality pill.
Neither panel performs engine/network logic of its own beyond fetching the
map tile for coordinates the provider already resolved.
"""
from __future__ import annotations

import collections
import math
import threading

from PySide6.QtCore import QObject, QPointF, QSize, Qt, QTimer, Signal
from PySide6.QtGui import QColor, QGuiApplication, QImage, QPainter, QPen, QPixmap
from PySide6.QtWidgets import QFrame, QHBoxLayout, QLabel, QPushButton, QVBoxLayout, QWidget

from . import ip_info
from . import theme as _theme
from .desktop_layout import LOCATION_TILE_HEIGHT
from .icons import icon, pixmap  # noqa: F401  (pixmap kept for parity with ip_info patterns)
from .route_card import latency_quality


def tile_xy(lat, lon, zoom):
    """Standard slippy-map tile coordinates for *lat*/*lon* at *zoom*."""
    lat_rad = math.radians(lat)
    n = 2.0 ** zoom
    x = int((lon + 180.0) / 360.0 * n)
    y = int((1.0 - math.log(math.tan(lat_rad) + 1.0 / math.cos(lat_rad)) / math.pi) / 2.0 * n)
    return x, y


def fetch_tile_bytes(lat, lon, zoom=10) -> bytes:
    """Fetch the OpenStreetMap tile PNG for *lat*/*lon* at *zoom*."""
    import requests

    x, y = tile_xy(lat, lon, zoom)
    response = requests.get(
        f"https://tile.openstreetmap.org/{zoom}/{x}/{y}.png",
        headers={"User-Agent": "TipsTopNetwork/2.0 (Windows desktop app)"},
        timeout=6,
    )
    if response.status_code != 200:
        raise RuntimeError(f"tile.openstreetmap.org: HTTP {response.status_code}")
    return response.content


class _Relay(QObject):
    result = Signal(int, object)
    tile = Signal(int, object)


class LatencySpark(QWidget):
    """Tiny sparkline of latency samples (cyan polyline on a soft baseline)."""

    def __init__(self, parent=None):
        super().__init__(parent)
        self._samples: list[float] = []
        self._color = _theme.BRAND_ACCENT
        self.setMinimumHeight(36)

    def set_quality(self, quality: str):
        """Tint the line by latency quality (Orbital state colours)."""
        state = {"excellent": "connected", "good": "connecting",
                 "poor": "error"}.get(quality)
        self._color = (_theme.orbital_state_color(state) if state
                       else _theme.BRAND_ACCENT)
        self.update()

    def set_samples(self, samples):
        self._samples = [float(v) for v in samples]
        self.update()

    def clear(self):
        self._samples = []
        self.update()

    def paintEvent(self, event):
        super().paintEvent(event)
        painter = QPainter(self)
        painter.setRenderHint(QPainter.Antialiasing, True)
        width = float(self.width())
        height = float(self.height())
        # Soft baseline.
        baseline_y = height - 4.0
        baseline = QColor(_theme.aurora_palette()["muted"]); baseline.setAlpha(70)
        painter.setPen(QPen(baseline, 1))
        painter.drawLine(QPointF(0.0, baseline_y), QPointF(width, baseline_y))
        if len(self._samples) < 2:
            if self._samples:
                painter.setPen(QPen(QColor(self._color), 2))
                painter.drawPoint(QPointF(width / 2.0, height / 2.0))
            painter.end()
            return
        mn = min(self._samples)
        mx = max(self._samples)
        span = mx - mn
        pad = span * 0.15 if span > 0 else 1.0
        lo = mn - pad
        hi = mx + pad
        span = hi - lo or 1.0
        top = 4.0
        bottom = height - 8.0
        usable = max(1.0, bottom - top)
        points = []
        count = len(self._samples)
        for index, value in enumerate(self._samples):
            x = (index / (count - 1)) * max(1.0, width - 1.0) if count > 1 else 0.0
            y = bottom - ((value - lo) / span) * usable
            points.append(QPointF(x, y))
        pen = QPen(QColor(self._color), 2)
        pen.setCapStyle(Qt.RoundCap)
        pen.setJoinStyle(Qt.RoundJoin)
        painter.setPen(pen)
        painter.setBrush(Qt.NoBrush)
        for first, second in zip(points, points[1:]):
            painter.drawLine(first, second)
        painter.end()


class LocationPanel(QFrame):
    def __init__(self, window):
        super().__init__()
        self.window = window
        self.setObjectName("locationPanel")
        self.setAttribute(Qt.WA_StyledBackground, True)
        self._provider = None
        self._generation = 0
        self._busy = False
        self._tile_key = None
        self._info = {}
        self._connected = False
        self._engine_name = ""
        self._latency_ms = None

        self._relay = _Relay()
        self._relay.result.connect(self._apply)
        self._relay.tile.connect(self._apply_tile)

        self._copy_timer = QTimer(self, singleShot=True, interval=1500)
        self._copy_timer.timeout.connect(self._reset_copy_text)

        layout = QVBoxLayout(self)
        layout.setContentsMargins(16, 14, 16, 14)
        layout.setSpacing(8)

        header = QHBoxLayout()
        self.title_label = self.window._bind_text(QLabel(), "لوکیشن من", "My Location")
        self.title_label.setObjectName("locationTitle")
        header.addWidget(self.title_label)
        header.addStretch(1)
        self.protected_pill = QLabel()
        self.protected_pill.setObjectName("locationProtectedPill")
        self.window._bind_text(self.protected_pill, "محافظت‌شده", "Protected")
        self.protected_pill.hide()
        header.addWidget(self.protected_pill)
        # Verified-route latency (fed by the LatencyPanel probe, which only
        # runs against a verified-connected route). Hidden until both a
        # verified exit and a real sample exist — never a fake reading.
        self.latency_pill = QLabel()
        self.latency_pill.setObjectName("locationLatencyPill")
        self.latency_pill.setLayoutDirection(Qt.LeftToRight)
        self.latency_pill.hide()
        header.addWidget(self.latency_pill)
        self.refresh_button = QPushButton()
        self.refresh_button.setObjectName("locationRefreshButton")
        self.refresh_button.setIcon(icon("refresh", "#9fb4d8", 15))
        self.refresh_button.setFixedSize(28, 28)
        self.refresh_button.setCursor(Qt.PointingHandCursor)
        self.refresh_button.clicked.connect(lambda: self.refresh(force=True))
        header.addWidget(self.refresh_button)
        layout.addLayout(header)

        self.tile_label = QLabel()
        self.tile_label.setObjectName("locationTile")
        self.tile_label.setFixedHeight(LOCATION_TILE_HEIGHT)
        self.tile_label.setAlignment(Qt.AlignCenter)
        layout.addWidget(self.tile_label)

        place_row = QHBoxLayout()
        self.flag_label = QLabel()
        self.flag_label.setObjectName("locationFlag")
        self.flag_label.setFixedSize(30, 22)
        self.flag_label.hide()
        place_row.addWidget(self.flag_label)
        self.place_label = QLabel()
        self.place_label.setObjectName("locationPlace")
        place_row.addWidget(self.place_label)
        place_row.addStretch(1)
        self.coords_label = QLabel()
        self.coords_label.setObjectName("locationCoords")
        self.coords_label.setLayoutDirection(Qt.LeftToRight)
        place_row.addWidget(self.coords_label)
        layout.addLayout(place_row)

        bottom = QHBoxLayout()
        self.engine_label = QLabel()
        self.engine_label.setObjectName("locationEngine")
        bottom.addWidget(self.engine_label)
        bottom.addStretch(1)
        self.ip_label = QLabel()
        self.ip_label.setObjectName("locationIp")
        self.ip_label.setLayoutDirection(Qt.LeftToRight)
        self.ip_label.setTextInteractionFlags(Qt.TextSelectableByMouse)
        bottom.addWidget(self.ip_label)
        self.copy_button = QPushButton()
        self.copy_button.setObjectName("locationCopyButton")
        self.window._bind_text(self.copy_button, "کپی", "Copy")
        self.copy_button.setCursor(Qt.PointingHandCursor)
        self.copy_button.clicked.connect(self.copy_ip)
        bottom.addWidget(self.copy_button)
        layout.addLayout(bottom)

        self._auto_timer = QTimer(self)
        self._auto_timer.setInterval(20000)
        self._auto_timer.timeout.connect(lambda: self.refresh())
        self._auto_timer.start()

        self._show_disconnected()

    # -- provider / refresh -------------------------------------------------
    def set_provider(self, fn):
        self._provider = fn

    def refresh(self, force=False):
        if self._provider is None:
            return
        if self._busy and not force:
            return
        if not self._connected:
            # Honest loading state until the verified exit resolves.
            self.tile_label.setPixmap(QPixmap())
            self.tile_label.setText(self.window.tr(
                "در حال بررسی لوکیشن…", "Checking location…"))
        self._busy = True
        self._generation += 1
        gen = self._generation
        provider = self._provider
        relay = self._relay

        def work():
            try:
                result = provider()
            except Exception:
                result = None
            relay.result.emit(gen, result)

        threading.Thread(target=work, daemon=True).start()

    def _apply(self, gen, result):
        if gen != self._generation:
            return
        self._busy = False
        if result is None:
            return
        if not result.get("connected"):
            self._show_disconnected()
            return
        info = result.get("info") or {}
        self._info = info
        self._connected = True
        self._engine_name = result.get("engine", "")
        fa = self.window.language != "en"

        self.protected_pill.show()

        code = str(info.get("country") or "").upper()
        if len(code) == 2:
            from .ui import country_flag_icon

            self.flag_label.setPixmap(country_flag_icon(code, 30, 22).pixmap(30, 22))
            self.flag_label.show()
        else:
            self.flag_label.hide()

        self.place_label.setText(ip_info.location_text(info, fa))

        lat = info.get("lat")
        lon = info.get("lon")
        if isinstance(lat, (int, float)) and isinstance(lon, (int, float)):
            self.coords_label.setText(f"{lat:.4f}°, {lon:.4f}°")
        else:
            self.coords_label.setText("")

        name = self._engine_name
        if name:
            if fa:
                self.engine_label.setText(
                    f"خروج تأییدشده · فعال از طریق {ip_info.iso(name)}")
            else:
                self.engine_label.setText(f"Verified exit · Active via {name}")
        else:
            self.engine_label.setText(
                "خروج تأییدشده" if fa else "Verified exit")
        self.setProperty("state", "verified")
        self._refresh_latency_pill()

        self.ip_label.setText(info.get("ip") or "")

        self.tile_label.setText("")
        if isinstance(lat, (int, float)) and isinstance(lon, (int, float)):
            key = (round(float(lat), 2), round(float(lon), 2))
            if key != self._tile_key:
                self._tile_key = key
                relay = self._relay

                def tile_work(gen=gen, lat=float(lat), lon=float(lon)):
                    try:
                        data = fetch_tile_bytes(lat, lon, zoom=10)
                    except Exception:
                        data = None
                    relay.tile.emit(gen, data)

                threading.Thread(target=tile_work, daemon=True).start()

    def _apply_tile(self, gen, data):
        if gen != self._generation or not data:
            return
        img = QImage.fromData(data)
        if img.isNull():
            return
        pix = QPixmap.fromImage(img)
        target = self.tile_label.size()
        if target.width() < 10:
            target = QSize(640, LOCATION_TILE_HEIGHT)
        self.tile_label.setPixmap(pix.scaled(target, Qt.KeepAspectRatioByExpanding, Qt.SmoothTransformation))

    def set_latency(self, ms):
        """Latest verified-route latency sample (None clears it)."""
        self._latency_ms = None if ms is None else float(ms)
        self._refresh_latency_pill()

    def _refresh_latency_pill(self):
        if self._connected and self._latency_ms is not None:
            self.latency_pill.setText(f"{self._latency_ms:.0f} ms")
            self.latency_pill.setProperty(
                "quality", latency_quality(self._latency_ms))
            self.latency_pill.style().unpolish(self.latency_pill)
            self.latency_pill.style().polish(self.latency_pill)
            self.latency_pill.show()
        else:
            self.latency_pill.hide()

    def _show_disconnected(self):
        self._connected = False
        self._info = {}
        self._latency_ms = None
        self.setProperty("state", "idle")
        self.latency_pill.hide()
        self.protected_pill.hide()
        self.flag_label.hide()
        self.place_label.setText(self.window.tr("وصل نیست", "Not connected"))
        self.coords_label.setText("")
        self.engine_label.setText("")
        self.ip_label.setText("")
        self.tile_label.setPixmap(QPixmap())
        self.tile_label.setText(self.window.tr("برای دیدن لوکیشن زنده، وصل شو", "Connect to see your live location"))

    def reset(self):
        self._tile_key = None
        try:
            ip_info.clear_verified_exit()
        except Exception:
            pass
        self._show_disconnected()

    # -- copy ---------------------------------------------------------------
    def _reset_copy_text(self):
        self.copy_button.setText(self.window.tr("کپی", "Copy"))

    def copy_ip(self):
        ip = self._info.get("ip")
        if ip:
            QGuiApplication.clipboard().setText(ip)
            self.copy_button.setText(self.window.tr("کپی شد ✓", "Copied ✓"))
            self._copy_timer.start()


class LatencyPanel(QFrame):
    def __init__(self, window):
        super().__init__()
        self.window = window
        self.setObjectName("latencyPanel")
        self.setAttribute(Qt.WA_StyledBackground, True)
        self.samples = collections.deque(maxlen=48)
        self._ping_callback = None

        layout = QVBoxLayout(self)
        layout.setContentsMargins(16, 14, 16, 14)
        layout.setSpacing(8)

        header = QHBoxLayout()
        self.title_label = self.window._bind_text(QLabel(), "تأخیر", "Latency")
        self.title_label.setObjectName("latencyTitle")
        header.addWidget(self.title_label)
        header.addStretch(1)
        self.quality_pill = QLabel()
        self.quality_pill.setObjectName("latencyQualityPill")
        self.quality_pill.hide()
        header.addWidget(self.quality_pill)
        layout.addLayout(header)

        self.value_label = QLabel("—")
        self.value_label.setObjectName("latencyValue")
        layout.addWidget(self.value_label)

        stats = QHBoxLayout()
        stats_widget_direction = Qt.LeftToRight
        self.stat_min = QLabel("MIN —")
        self.stat_min.setObjectName("latencyStat")
        self.stat_min.setLayoutDirection(stats_widget_direction)
        self.stat_avg = QLabel("AVG —")
        self.stat_avg.setObjectName("latencyStat")
        self.stat_avg.setLayoutDirection(stats_widget_direction)
        self.stat_jitter = QLabel("JITTER —")
        self.stat_jitter.setObjectName("latencyStat")
        self.stat_jitter.setLayoutDirection(stats_widget_direction)
        stats.addWidget(self.stat_min)
        stats.addStretch(1)
        stats.addWidget(self.stat_avg)
        stats.addStretch(1)
        stats.addWidget(self.stat_jitter)
        layout.addLayout(stats)

        self.spark = LatencySpark()
        layout.addWidget(self.spark)

        bottom = QHBoxLayout()
        bottom.addStretch(1)
        self.ping_button = QPushButton()
        self.ping_button.setObjectName("latencyPingButton")
        self.window._bind_text(self.ping_button, "پینگ", "Ping")
        self.ping_button.setCursor(Qt.PointingHandCursor)
        self.ping_button.clicked.connect(self._on_ping_clicked)
        bottom.addWidget(self.ping_button)
        layout.addLayout(bottom)

    def _on_ping_clicked(self):
        if self._ping_callback:
            self._ping_callback()

    def set_ping_callback(self, fn):
        self._ping_callback = fn

    def note_sample(self, ms):
        if ms is None:
            self.value_label.setText("—")
            self.value_label.setProperty("quality", "")
            self.quality_pill.hide()
            self.spark.set_quality("")
            return
        value = float(ms)
        self.samples.append(value)
        self.value_label.setText(f"{ms:.0f} ms")
        samples = list(self.samples)
        mn = min(samples)
        avg = sum(samples) / len(samples)
        if len(samples) >= 2:
            diffs = [abs(b - a) for a, b in zip(samples, samples[1:])]
            jitter = sum(diffs) / len(diffs)
        else:
            jitter = 0.0
        self.stat_min.setText(f"MIN {mn:.0f} ms")
        self.stat_avg.setText(f"AVG {avg:.0f} ms")
        self.stat_jitter.setText(f"JITTER {jitter:.0f} ms")
        self.spark.set_samples(samples)
        if ms < 120:
            fa_text, en_text, key = "عالی", "Excellent", "excellent"
        elif ms < 300:
            fa_text, en_text, key = "خوب", "Good", "good"
        else:
            fa_text, en_text, key = "ضعیف", "Poor", "poor"
        self.quality_pill.setText(self.window.tr(fa_text, en_text))
        self.quality_pill.setProperty("quality", key)
        self.quality_pill.style().unpolish(self.quality_pill)
        self.quality_pill.style().polish(self.quality_pill)
        self.quality_pill.show()
        self.value_label.setProperty("quality", key)
        self.value_label.style().unpolish(self.value_label)
        self.value_label.style().polish(self.value_label)
        self.spark.set_quality(key)

    def reset(self):
        self.samples.clear()
        self.value_label.setText("—")
        self.stat_min.setText("MIN —")
        self.stat_avg.setText("AVG —")
        self.stat_jitter.setText("JITTER —")
        self.spark.clear()
        self.spark.set_quality("")
        self.value_label.setProperty("quality", "")
        self.quality_pill.hide()
