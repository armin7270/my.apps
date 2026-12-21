"""Multi-color mature inline-SVG icons (never an icon font).

Each icon is a small hand-drawn SVG with its own gradient palette,
rendered through QtSvg to a QIcon. The official TipsTopNetwork peak
logo ships as assets/logo-peak.svg (brand skill, exact gradients).
"""

from __future__ import annotations

from pathlib import Path

from PySide6.QtCore import QByteArray, Qt
from PySide6.QtGui import QIcon, QPixmap
from PySide6.QtSvg import QSvgRenderer

from . import paths


def _svg(body: str) -> str:
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">'
            f"{body}</svg>")


_ICONS = {
    "shield": _svg(
        '<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">'
        '<stop offset="0" stop-color="#22D3EE"/><stop offset="1" stop-color="#2563EB"/>'
        '</linearGradient></defs>'
        '<path d="M12 2l8 3v6c0 5-3.4 9.4-8 11C7.4 20.4 4 16 4 11V5z" fill="url(#g)"/>'
        '<path d="M8.5 12l2.4 2.4L15.7 9.6" stroke="#fff" stroke-width="2.2" '
        'fill="none" stroke-linecap="round" stroke-linejoin="round"/>'),
    "route": _svg(
        '<circle cx="5" cy="19" r="3" fill="#A78BFA"/><circle cx="19" cy="5" r="3" fill="#F472B6"/>'
        '<path d="M5 16V9a3 3 0 013-3h8" stroke="#8B5CF6" stroke-width="2.4" fill="none" '
        'stroke-linecap="round" stroke-dasharray="1 4"/>'),
    "activity": _svg(
        '<path d="M2 12h5l2.5-7 4 14 2.5-7H22" stroke="#22C55E" stroke-width="2.6" '
        'fill="none" stroke-linecap="round" stroke-linejoin="round"/>'
        '<circle cx="12" cy="12" r="2" fill="#F59E0B"/>'),
    "settings": _svg(
        '<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">'
        '<stop offset="0" stop-color="#FBBF24"/><stop offset="1" stop-color="#F97316"/>'
        '</linearGradient></defs>'
        '<path d="M12 8.5A3.5 3.5 0 1012 15.5 3.5 3.5 0 0012 8.5z" fill="url(#g)"/>'
        '<path d="M19 12a7 7 0 00-.1-1.2l2-1.6-2-3.4-2.4 1a7 7 0 00-2-1.2L14 3h-4l-.5 2.6a7 7 0 00-2 1.2l-2.4-1-2 3.4 2 1.6A7 7 0 005 12c0 .4 0 .8.1 1.2l-2 1.6 2 3.4 2.4-1a7 7 0 002 1.2L10 21h4l.5-2.6a7 7 0 002-1.2l2.4 1 2-3.4-2-1.6c.1-.4.1-.8.1-1.2z" '
        'fill="url(#g)" opacity="0.85"/>'),
    "support": _svg(
        '<circle cx="12" cy="12" r="10" fill="#EC4899"/>'
        '<path d="M9.5 9.3A2.6 2.6 0 1112 12v1.6" stroke="#fff" stroke-width="2.2" '
        'fill="none" stroke-linecap="round"/><circle cx="12" cy="17.2" r="1.4" fill="#fff"/>'),
    "globe": _svg(
        '<circle cx="12" cy="12" r="9" fill="#0EA5E9"/>'
        '<path d="M3 12h18M12 3c2.8 2.6 4 5.6 4 9s-1.2 6.4-4 9c-2.8-2.6-4-5.6-4-9s1.2-6.4 4-9z" '
        'stroke="#E0F2FE" stroke-width="1.6" fill="none"/>'),
    "kill": _svg(
        '<path d="M12 2l8 3v6c0 5-3.4 9.4-8 11C7.4 20.4 4 16 4 11V5z" fill="#EF4444"/>'
        '<path d="M9 9l6 6M15 9l-6 6" stroke="#fff" stroke-width="2.2" stroke-linecap="round"/>'),
    "split": _svg(
        '<circle cx="6" cy="6" r="3" fill="#38BDF8"/>'
        '<circle cx="18" cy="6" r="3" fill="#34D399"/><circle cx="12" cy="19" r="3" fill="#FBBF24"/>'
        '<path d="M8 8l3 8M16 8l-3 8M9 6h6" stroke="#94A3B8" stroke-width="2"/>'),
    "iran": _svg(
        '<rect x="3" y="5" width="18" height="5" rx="2" fill="#22C55E"/>'
        '<rect x="3" y="10" width="18" height="4" fill="#F8FAFC"/>'
        '<rect x="3" y="14" width="18" height="5" rx="2" fill="#EF4444"/>'
        '<circle cx="12" cy="12" r="2" fill="#DC2626"/>'),
    "gateway": _svg(
        '<rect x="7" y="2.5" width="10" height="19" rx="2.5" fill="#334155"/>'
        '<rect x="9" y="5" width="6" height="12" rx="1" fill="#38BDF8"/>'
        '<circle cx="12" cy="19.2" r="1.1" fill="#E2E8F0"/>'),
    "update": _svg(
        '<path d="M12 3v11m0 0l-4.5-4.5M12 14l4.5-4.5" stroke="#22D3EE" stroke-width="2.6" '
        'fill="none" stroke-linecap="round" stroke-linejoin="round"/>'
        '<path d="M4 17v2a2 2 0 002 2h12a2 2 0 002-2v-2" stroke="#2563EB" stroke-width="2.6" '
        'fill="none" stroke-linecap="round"/>'),
    "folder": _svg(
        '<path d="M3 7a2 2 0 012-2h4l2 2h8a2 2 0 012 2v9a2 2 0 01-2 2H5a2 2 0 01-2-2z" fill="#F59E0B"/>'
        '<path d="M3 10h18l-1.6 8a2 2 0 01-2 1.6H6.6a2 2 0 01-2-1.6z" fill="#FBBF24"/>'),
    "moon": _svg(
        '<path d="M20 14.5A8.5 8.5 0 119.5 4a7 7 0 0010.5 10.5z" fill="#818CF8"/>'
        '<circle cx="17.5" cy="5.5" r="1.4" fill="#FDE68A"/>'),
    "ping": _svg(
        '<path d="M4 18a10 10 0 0116 0" stroke="#22C55E" stroke-width="2.4" fill="none" '
        'stroke-linecap="round"/><path d="M7.5 15a6 6 0 019 0" stroke="#F59E0B" '
        'stroke-width="2.4" fill="none" stroke-linecap="round"/>'
        '<circle cx="12" cy="18" r="2" fill="#38BDF8"/>'),
    "traffic": _svg(
        '<path d="M7 4v13m0 0L3.5 13.5M7 17l3.5-3.5" stroke="#22C55E" stroke-width="2.6" '
        'fill="none" stroke-linecap="round" stroke-linejoin="round"/>'
        '<path d="M17 20V7m0 0l3.5 3.5M17 7l-3.5 3.5" stroke="#38BDF8" stroke-width="2.6" '
        'fill="none" stroke-linecap="round" stroke-linejoin="round"/>'),
    "wizard": _svg(
        '<path d="M12 2l2.2 6.2L21 9l-5 4.4 1.6 6.6L12 16.5 6.4 20 8 13.4 3 9l6.8-.8z" '
        'fill="#FBBF24" stroke="#F97316" stroke-width="1.2" stroke-linejoin="round"/>'),
    "diag": _svg(
        '<path d="M14.5 6.5a4.5 4.5 0 01-6 4.2L3 16.2V21h4.8l5.5-5.5a4.5 4.5 0 004.2-6l-3 3-2.8-.7-.7-2.8z" '
        'fill="#94A3B8" stroke="#64748B" stroke-width="1"/>'),
    "backup": _svg(
        '<ellipse cx="12" cy="5.5" rx="8" ry="3" fill="#38BDF8"/>'
        '<path d="M4 5.5v13c0 1.7 3.6 3 8 3s8-1.3 8-3v-13c0 1.7-3.6 3-8 3s-8-1.3-8-3z" fill="#2563EB"/>'
        '<path d="M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3" stroke="#BAE6FD" stroke-width="1.6" fill="none"/>'),
}


def icon(name: str, size: int = 22) -> QIcon:
    renderer = QSvgRenderer(QByteArray(_ICONS[name].encode()))
    pix = QPixmap(size * 2, size * 2)
    pix.fill(Qt.GlobalColor.transparent)
    from PySide6.QtGui import QPainter
    painter = QPainter(pix)
    renderer.render(painter)
    painter.end()
    return QIcon(pix)


def logo_pixmap(size: int = 40) -> QPixmap:
    svg_path = paths.bundle_root() / "assets" / "logo-peak.svg"
    if svg_path.exists():
        renderer = QSvgRenderer(str(svg_path))
        pix = QPixmap(size * 2, size * 2)
        pix.fill(Qt.GlobalColor.transparent)
        from PySide6.QtGui import QPainter
        painter = QPainter(pix)
        renderer.render(painter)
        painter.end()
        return pix
    png = paths.bundle_root() / "assets" / "icon.png"
    if png.exists():
        return QPixmap(str(png)).scaled(
            size * 2, size * 2, Qt.AspectRatioMode.KeepAspectRatio,
            Qt.TransformationMode.SmoothTransformation)
    return QPixmap()


# --- Premium preview line icons (stroke style, tintable, SVG only) ---
_LINE = {
    "power": '<path d="M12 3v8"/><path d="M6.3 6.5a8 8 0 1 0 11.4 0"/>',
    "route": '<circle cx="6" cy="19" r="3"/><circle cx="18" cy="5" r="3"/>'
             '<path d="M9 19h6a3 3 0 0 0 0-6H9a3 3 0 0 1 0-6h1"/>',
    "activity": '<path d="M3 12h4l3 8 4-16 3 8h4"/>',
    "settings": '<circle cx="12" cy="12" r="3.2"/>'
                '<path d="M19 12a7 7 0 0 0-.1-1.2l2-1.6-2-3.4-2.4 1a7 7 0 0 0-2-1.2L14 3h-4l-.5 2.6a7 7 0 0 0-2 1.2l-2.4-1-2 3.4 2 1.6A7 7 0 0 0 5 12c0 .4 0 .8.1 1.2l-2 1.6 2 3.4 2.4-1a7 7 0 0 0 2 1.2L10 21h4l.5-2.6a7 7 0 0 0 2-1.2l2.4 1 2-3.4-2-1.6c.1-.4.1-.8.1-1.2z"/>',
    "support": '<circle cx="12" cy="12" r="9"/>'
               '<path d="M9.5 9.3A2.6 2.6 0 1 1 12 12.6V14"/>'
               '<circle cx="12" cy="17.4" r="0.6" fill="{c}"/>',
    "globe": '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a15 15 0 0 1 0 18M12 3a15 15 0 0 0 0 18"/>',
    "kill": '<path d="M12 3l7 3v5c0 5-3.2 8.4-7 10-3.8-1.6-7-5-7-10V6z"/>'
            '<path d="M9 12l2 2 4-4"/>',
    "shield": '<path d="M12 3l7 3v5c0 5-3.2 8.4-7 10-3.8-1.6-7-5-7-10V6z"/>'
              '<path d="M9 12l2 2 4-4"/>',
    "ping": '<path d="M13 2L4 14h6l-1 8 9-12h-6z"/>',
    "traffic": '<path d="M7 4L3 8l4 4"/><path d="M3 8h14"/>'
               '<path d="M17 20l4-4-4-4"/><path d="M21 16H7"/>',
    "split": '<circle cx="6" cy="19" r="3"/><circle cx="18" cy="5" r="3"/>'
             '<path d="M9 19h6a3 3 0 0 0 0-6H9a3 3 0 0 1 0-6h1"/>',
    "iran": '<path d="M5 21V4"/><path d="M5 4h13l-2.5 4L18 12H5"/>',
    "gateway": '<rect x="7" y="2.5" width="10" height="19" rx="2.5"/>'
               '<path d="M11 18.5h2"/>',
    "update": '<path d="M12 3v12M6.5 10L12 15.5 17.5 10"/><path d="M4 20h16"/>',
    "mode": '<rect x="3" y="4" width="18" height="13" rx="2.5"/>'
            '<path d="M8 21h8M12 17v4"/>',
    "moon": '<path d="M20 14.5A8.5 8.5 0 1 1 9.5 4a7 7 0 0 0 10.5 10.5z"/>',
    "sun": '<circle cx="12" cy="12" r="4"/>'
           '<path d="M12 2v2.5M12 19.5V22M2 12h2.5M19.5 12H22M4.6 4.6l1.8 1.8M17.6 17.6l1.8 1.8M19.4 4.6l-1.8 1.8M6.4 17.6l-1.8 1.8"/>',
    "folder": '<path d="M3 7a2 2 0 0 1 2-2h4l2 2.5h8a2 2 0 0 1 2 2V17a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/>',
    "wizard": '<path d="M12 2l2.2 6.2L21 9l-5 4.4 1.6 6.6L12 16.5 6.4 20 8 13.4 3 9l6.8-.8z"/>',
    "diag": '<path d="M14.5 6.5a4.5 4.5 0 0 1-6 4.2L3 16.2V21h4.8l5.5-5.5a4.5 4.5 0 0 0 4.2-6l-3 3-2.8-.7-.7-2.8z"/>',
    "backup": '<ellipse cx="12" cy="5.5" rx="8" ry="3"/>'
              '<path d="M4 5.5v13c0 1.7 3.6 3 8 3s8-1.3 8-3v-13"/>'
              '<path d="M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3"/>',
    "home": '<path d="M4 11l8-7 8 7"/><path d="M6 9.5V20h12V9.5"/><path d="M10 20v-5h4v5"/>',
    "flask": '<path d="M10 3h4"/><path d="M11 3v5.5L5.8 18a2 2 0 0 0 1.8 3h8.8a2 2 0 0 0 1.8-3L13 8.5V3"/><path d="M8 15h8"/>',
    "bookmark": '<path d="M6 3h12v18l-6-4.5L6 21z"/>',
    "clock": '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3.5 2"/>',
    "copy": '<rect x="9" y="9" width="12" height="12" rx="2.5"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>',
    "download": '<path d="M12 3v11m0 0l-4.5-4.5M12 14l4.5-4.5"/><path d="M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2"/>',
    "refresh": '<path d="M20 12a8 8 0 1 1-2.3-5.6"/><path d="M20 3v4h-4"/>',
    "plus": '<path d="M12 5v14M5 12h14"/>',
    "link": '<path d="M10 14a5 5 0 0 0 7 0l3-3a5 5 0 0 0-7-7l-1.5 1.5"/><path d="M14 10a5 5 0 0 0-7 0l-3 3a5 5 0 0 0 7 7L12.5 18.5"/>',
    "file": '<path d="M6 2h8l5 5v15H6z"/><path d="M14 2v5h5"/><path d="M9 13h7M9 17h7"/>',
    "cloud": '<path d="M7 18a4.5 4.5 0 0 1-.4-9A6 6 0 0 1 18.3 11 3.8 3.8 0 0 1 17.5 18z"/>',
    "cpu": '<rect x="6" y="6" width="12" height="12" rx="2"/><rect x="10" y="10" width="4" height="4"/><path d="M9 2v4M15 2v4M9 18v4M15 18v4M2 9h4M2 15h4M18 9h4M18 15h4"/>',
    "gamepad": '<path d="M6 8h12a5 5 0 0 1 5 5c0 2.8-2.2 5-5 5-1.5 0-2.8-.7-3.7-1.8H9.7C8.8 17.3 7.5 18 6 18a5 5 0 0 1-5-5 5 5 0 0 1 5-5z"/><path d="M7 11v4M5 13h4"/><circle cx="16" cy="11.5" r="0.6" fill="{c}"/><circle cx="18.5" cy="14" r="0.6" fill="{c}"/>',
    "send": '<path d="M21 3L10 14"/><path d="M21 3l-7 18-4-7-7-4z"/>',
    "music": '<path d="M9 18V5l11-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="17" cy="16" r="3"/>',
    "code": '<rect x="3" y="4" width="18" height="16" rx="2.5"/><path d="M8 9l-3 3 3 3M16 9l3 3-3 3"/>',
    "layers": '<path d="M12 3l9 5-9 5-9-5z"/><path d="M3 13l9 5 9-5"/>',
    "play": '<circle cx="12" cy="12" r="9"/><path d="M10 8.5l6 3.5-6 3.5z"/>',
    "search": '<circle cx="11" cy="11" r="7"/><path d="M20 20l-3.8-3.8"/>',
    "list": '<rect x="4" y="3" width="16" height="18" rx="2.5"/><path d="M8 8h8M8 12h8M8 16h5"/>',
    "spark": '<path d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1"/>',
    "check": '<path d="M4 12.5l5 5L20 6.5"/>',
}

# Card icon-well tint per icon (preview --c values).
ICON_TINTS = {
    "globe": "#006687", "mode": "#006687", "ping": "#F59E0B",
    "traffic": "#10B981", "kill": "#EF4444", "split": "#006687",
    "iran": "#10B981", "gateway": "#944B00", "update": "#006687",
    "settings": "#006687", "route": "#006687", "activity": "#10B981",
    "support": "#006687", "wizard": "#FF8A1E", "diag": "#006687",
    "backup": "#006687", "shield": "#10B981", "power": "#EF4444",
    "home": "#006687", "flask": "#006687", "list": "#006687",
    "clock": "#006687", "cpu": "#944B00", "cloud": "#006687",
}


def line_icon(name: str, color: str = "#5B718C", size: int = 19) -> QIcon:
    body = _LINE.get(name, _LINE["shield"]).replace("{c}", color)
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" '
           f'fill="none" stroke="{color}" stroke-width="2" '
           f'stroke-linecap="round" stroke-linejoin="round">{body}</svg>')
    renderer = QSvgRenderer(QByteArray(svg.encode()))
    pix = QPixmap(size * 2, size * 2)
    pix.fill(Qt.GlobalColor.transparent)
    from PySide6.QtGui import QPainter
    painter = QPainter(pix)
    renderer.render(painter)
    painter.end()
    return QIcon(pix)


def dot_icon(color: str, size: int = 8) -> QIcon:
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">'
           f'<circle cx="12" cy="12" r="7" fill="{color}"/>'
           f'<circle cx="12" cy="12" r="11" fill="{color}" '
           f'fill-opacity="0.18"/></svg>')
    renderer = QSvgRenderer(QByteArray(svg.encode()))
    pix = QPixmap(size * 2, size * 2)
    pix.fill(Qt.GlobalColor.transparent)
    from PySide6.QtGui import QPainter
    painter = QPainter(pix)
    renderer.render(painter)
    painter.end()
    return QIcon(pix)
