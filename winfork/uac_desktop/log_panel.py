"""Live Logs page: readable, grouped log view with a summary header.

Mixed into ``MainWindow``. Formatting/collapsing lives in :mod:`logfmt`
(pure, tested); this file only builds the widgets and renders.

Android-parity behaviour owned here (no ``ui.py`` changes needed):

* streaming append that is safe to call from any thread -- lines are
  marshalled to the GUI thread through a Qt signal bridge
  (:meth:`LogsPageMixin.append_log_threadsafe`, and plain
  :meth:`LogsPageMixin._append_log` re-routes itself when called
  off-thread);
* copy-all (readable view + raw lines, ignoring the current filter),
  save-to-file dialog, share/export (write a file, put it on the
  clipboard as a file URL, open its folder with the file selected),
  and clear;
* level filter chips (All / Core / Problems / Errors / Warnings /
  Info) plus the free-text search box;
* pause (with a pending-line pill) and auto-scroll toggles, jump to
  latest when scrolled away;
* FA/EN labels via the host window's ``tr``/``_bind_text``;
* exact UI tokens for dark and light, re-applied automatically when
  the app theme flips (checked on render and on the 1 s summary tick),
  so the host does not need a theme hook for this page.
"""

from __future__ import annotations

import datetime
import sys
import threading
import time
from pathlib import Path

from PySide6.QtCore import QEvent, QMimeData, QObject, QProcess, QSize, Qt, QThread, QTimer, QUrl, Signal
from PySide6.QtGui import QDesktopServices, QPixmap
from PySide6.QtWidgets import (
    QApplication, QButtonGroup, QFileDialog, QFrame, QGridLayout, QHBoxLayout, QLabel, QLineEdit,
    QPushButton, QTextEdit, QToolButton, QVBoxLayout, QWidget,
)

from . import logfmt
from . import theme as _theme
from .paths import ASSETS

#: Exact TipsTopNetwork UI tokens (Android parity). ``bg`` is the page /
#: terminal well, ``surface`` the card/toolbar, ``text``/``muted`` the
#: foregrounds and ``accent`` the brand blue in both modes.
LOG_TOKENS = {
    "dark": {
        "bg": "#0B1220", "surface": "#131C2E", "text": "#E8EEF7",
        "muted": "#8CA3BF", "accent": "#2196F3",
        "success": "#22C55E", "warning": "#F59E0B", "danger": "#FF3344",
        "muted_rgb": "140,163,191",
    },
    "light": {
        "bg": "#F6F8FB", "surface": "#FFFFFF", "text": "#0E1A2B",
        "muted": "#575F6A", "accent": "#2196F3",
        "success": "#16A34A", "warning": "#F59E0B", "danger": "#FF3344",
        "muted_rgb": "87,95,106",
    },
}

_STATE_TEXT = {
    "idle": ("آماده", "Idle"),
    "connecting": ("در حال اتصال…", "Connecting…"),
    "connected": ("وصل", "Connected"),
    "dropped": ("قطع شد", "Dropped"),
}
_STATE_TOKEN = {
    "idle": "muted", "connecting": "warning",
    "connected": "success", "dropped": "danger",
}

#: logfmt renders with its own (dark-first) palette; remap those exact
#: hexes onto the tokens above so the HTML matches dark *and* light
#: without touching logfmt. Keys are the literals logfmt emits.
_HTML_RECOLOR = {
    "dark": {
        "#a9b6c4": "#E8EEF7",   # info text
        "#738396": "#8CA3BF",   # muted / pulse
        "#3cf0af": "#22C55E",   # success
        "#f2b84b": "#F59E0B",   # warning
        "#ff6b7d": "#FF3344",   # error
        "#8394a6": "#8CA3BF",   # APP tag
        "#5b6b7d": "#8CA3BF", "#8a9aac": "#8CA3BF",
        "#5f6f80": "#8CA3BF", "#7d8c9c": "#8CA3BF",
    },
    "light": {
        "#a9b6c4": "#0E1A2B",
        "#738396": "#575F6A",
        "#3cf0af": "#16A34A",
        "#f2b84b": "#B45309",   # warning text: #F59E0B is unreadable on white
        "#ff6b7d": "#D92D20",
        "#8394a6": "#575F6A",
        "#5b6b7d": "#575F6A", "#8a9aac": "#575F6A",
        "#5f6f80": "#575F6A", "#7d8c9c": "#575F6A",
        # dark event-row tints -> light tints
        "#0f2a24": "#E7F6EE", "#2e1419": "#FDECEA",
        "#2b2412": "#FEF3E2", "#17212d": "#EAF2FB",
    },
}

#: Guards the pre-page-build pending queue (lines logged from a worker
#: thread before ``_logs_page`` created the signal bridge).
_PENDING_LOCK = threading.Lock()


class _LogStreamBridge(QObject):
    """Queued-signal bridge: emitting from any thread delivers on the
    GUI thread (the bridge is created there and parented to the window).
    """

    line = Signal(str, str)        # message, engine
    preformatted = Signal(str)     # already '[HH:MM:SS] msg'


class LogToolButton(QToolButton):
    """Ghost icon button for the Live Logs toolbar: muted icon, bright on hover."""

    def __init__(self, icon_name: str, danger: bool = False, parent=None):
        super().__init__(parent)
        self._icon_name = icon_name
        self._danger = danger
        self.setObjectName("logToolButtonDanger" if danger else "logToolButton")
        self.setCursor(Qt.PointingHandCursor)
        self.setAutoRaise(True)
        self.setFocusPolicy(Qt.TabFocus)
        self.setFixedSize(34, 26)
        self.setIconSize(QSize(16, 16))
        self.setAttribute(Qt.WA_Hover, True)
        self.refresh_theme()

    def refresh_theme(self, light: bool | None = None):
        from .ui import cyber_icon  # late: ui imports this module

        tokens = LOG_TOKENS["light" if (light if light is not None else _theme.is_light()) else "dark"]
        self._icons = (
            cyber_icon(self._icon_name, tokens["muted"], 16),
            cyber_icon(self._icon_name, tokens["danger"] if self._danger else tokens["text"], 16),
        )
        self.setIcon(self._icons[1] if self.underMouse() else self._icons[0])

    def event(self, event):
        kind = event.type()
        if kind == QEvent.HoverEnter:
            self.setIcon(self._icons[1])
        elif kind == QEvent.HoverLeave:
            self.setIcon(self._icons[0])
        return super().event(event)


def flag_path(code: str) -> str:
    code = str(code or "").strip().lower()
    if len(code) != 2 or not code.isalpha():
        return ""
    path = ASSETS / "flags" / "4x3" / f"{code}.png"
    return path.as_posix() if path.exists() else ""


class LogsPageMixin:
    """Live Logs page for MainWindow (both engines; PoW gets the summary).

    Host contract (already satisfied by ``MainWindow`` in ui.py):
    ``tr(fa, en)``, ``_bind_text(widget, fa, en)``,
    ``_page_header(fa, en, fa_sub, en_sub, trailing)``,
    ``_set_activity(fa, en, state, busy)``, ``_set_log_count(n)``,
    ``language`` ("fa"/"en"), ``engine_mode``, and the file-log buffers
    ``_all_log_lines`` / ``_pending_file_log_lines`` / ``_log_flush_timer``
    / ``_log_paused_lines``. Log producers emit ``bridge.engine_log`` /
    ``bridge.log`` (connected to :meth:`_append_log`) or call
    :meth:`append_log_threadsafe` directly from any thread.
    """

    # -- thread-safe streaming in ------------------------------------------------

    def _init_log_stream(self):
        """Create the signal bridge (GUI thread) and drain queued lines.

        Idempotent; called by :meth:`_logs_page`. The host may also call
        it early in ``__init__`` so worker threads can stream before the
        page is built -- lines logged before that are queued, not lost.
        """
        if getattr(self, "_log_bridge", None) is not None:
            return self._log_bridge
        bridge = _LogStreamBridge(self if isinstance(self, QObject) else None)
        bridge.line.connect(self._append_log_gui)
        bridge.preformatted.connect(self._append_log_line_gui)
        self._log_bridge = bridge
        with _PENDING_LOCK:
            pending = getattr(self, "_log_pending_thread_lines", [])
            self._log_pending_thread_lines = []
        for message, engine in pending:
            self._append_log_gui(message, engine)
        return bridge

    @staticmethod
    def _on_gui_thread() -> bool:
        app = QApplication.instance()
        return app is None or QThread.currentThread() is app.thread()

    def append_log_threadsafe(self, message, engine=""):
        """Stream one log line from any thread (queued to the GUI)."""
        bridge = getattr(self, "_log_bridge", None)
        if bridge is not None:
            bridge.line.emit(str(message), str(engine or ""))
        elif self._on_gui_thread():
            self._append_log_gui(str(message), str(engine or ""))
        else:  # page not built yet: queue, drained by _init_log_stream
            with _PENDING_LOCK:
                queue = getattr(self, "_log_pending_thread_lines", None)
                if queue is None:
                    queue = self._log_pending_thread_lines = []
                queue.append((str(message), str(engine or "")))

    # -- build -------------------------------------------------------------------

    def _logs_page(self):
        self._init_log_stream()
        self.log_model = logfmt.LogModel()
        self._log_follow = True
        self._log_rendering = False
        self._log_dirty = False
        self._log_paused_count = 0
        self._log_theme_light = None
        self._last_log_export = None
        page = QWidget(); root = QVBoxLayout(page); root.setContentsMargins(92, 2, 92, 0); root.setSpacing(12)
        self._logs_root = root
        self.log_count_label = QLabel(self.tr("۰ خط", "0 lines")); self.log_count_label.setObjectName("summaryPill")
        self.log_copied_label = QLabel(); self.log_copied_label.setObjectName("summaryPill"); self.log_copied_label.hide()
        self.log_paused_pill = QLabel(); self.log_paused_pill.setObjectName("summaryPill")
        self.log_paused_pill.setProperty("level", "warning"); self.log_paused_pill.hide()
        self.log_error_pill = QLabel(); self.log_error_pill.setObjectName("summaryPill"); self.log_error_pill.setProperty("level", "error")
        self.log_warning_pill = QLabel(); self.log_warning_pill.setObjectName("summaryPill"); self.log_warning_pill.setProperty("level", "warning")
        header_trailing = QWidget(); header_trailing_layout = QHBoxLayout(header_trailing); header_trailing_layout.setContentsMargins(0, 0, 0, 0); header_trailing_layout.setSpacing(6)
        header_trailing_layout.addWidget(self.log_copied_label); header_trailing_layout.addWidget(self.log_paused_pill)
        header_trailing_layout.addWidget(self.log_error_pill); header_trailing_layout.addWidget(self.log_warning_pill); header_trailing_layout.addWidget(self.log_count_label)
        self._log_header_trailing = header_trailing
        header_trailing.hide()
        # Stitch logs header card (142px): title + live chip + labelled
        # actions on top, hint, divider, filter chips + core label.
        header_card = QFrame(); header_card.setObjectName("logsHeaderCard")
        header_card.setFixedHeight(142)
        self._logs_header_card = header_card
        head = QVBoxLayout(header_card)
        head.setContentsMargins(24, 14, 24, 12); head.setSpacing(0)
        top_row = QHBoxLayout(); top_row.setSpacing(12)
        title = self._bind_text(QLabel(), "گزارش زنده سیستم", "Live System Logs")
        title.setObjectName("logsTitle")
        self.log_live_chip = QLabel(); self.log_live_chip.setObjectName("logLiveChip")
        self.log_live_chip.setAlignment(Qt.AlignCenter)
        self.log_live_chip.setFixedHeight(28)
        top_row.addWidget(title, 0, Qt.AlignVCenter)
        top_row.addWidget(self.log_live_chip, 0, Qt.AlignVCenter)
        top_row.addStretch(1)
        self._log_actions_row = QHBoxLayout(); self._log_actions_row.setSpacing(10)
        top_row.addLayout(self._log_actions_row)
        head.addLayout(top_row)
        hint = self._bind_text(
            QLabel(), "رصد لحظه‌ای رویدادهای هسته تونل، مسیریابی و بررسی خطاها",
            "Real-time tunnel core, routing and error events")
        hint.setObjectName("logsHint")
        head.addSpacing(6); head.addWidget(hint)
        head.addStretch(1)
        divider = QFrame(); divider.setObjectName("logsDivider")
        divider.setFixedHeight(1)
        head.addWidget(divider)
        head.addSpacing(10)
        root.addWidget(header_card)
        self._log_copied_timer = QTimer(self); self._log_copied_timer.setSingleShot(True)
        self._log_copied_timer.timeout.connect(self.log_copied_label.hide)
        summary = self._build_log_summary()
        summary.hide()
        root.addWidget(summary)
        self._log_filter_mode = "all"
        self._log_filter_chips = []
        chips_row = QWidget(); chips_layout = QHBoxLayout(chips_row); chips_layout.setContentsMargins(0, 0, 0, 0); chips_layout.setSpacing(6)
        self._log_chips_row = chips_row
        self._log_filter_group = QButtonGroup(self); self._log_filter_group.setExclusive(True)
        for mode, fa, en in (
            ("all", "همه", "All"), ("core", "هسته", "Core"),
            ("problems", "مشکلات", "Problems"), ("error", "خطاها", "Errors"),
            ("warning", "هشدارها", "Warnings"), ("info", "اطلاعات", "Info"),
        ):
            chip_button = QPushButton(self.tr(fa, en)); chip_button.setObjectName("logFilterChip"); chip_button.setCheckable(True)
            chip_button.setCursor(Qt.PointingHandCursor)
            chip_button.setFixedHeight(28)
            if mode == "all":
                chip_button.setChecked(True)
            chip_button.toggled.connect(lambda checked, m=mode: self._set_log_filter_mode(m) if checked else None)
            self._log_filter_group.addButton(chip_button)
            self._log_filter_chips.append((mode, chip_button, fa, en))
            chips_layout.addWidget(chip_button)
        chips_layout.addStretch(1)
        core_label = QLabel("Core · WinTUN Adapter")
        core_label.setObjectName("logsCoreLabel")
        core_label.setLayoutDirection(Qt.LeftToRight)
        self._log_core_label = core_label
        chips_layout.addWidget(core_label)
        head.addWidget(chips_row)
        terminal = QFrame(); terminal.setObjectName("terminalCard"); terminal_layout = QVBoxLayout(terminal); terminal_layout.setContentsMargins(0, 0, 0, 0); terminal_layout.setSpacing(0)
        self.log_terminal = terminal
        toolbar = QFrame(); toolbar.setObjectName("terminalToolbar"); bar = QHBoxLayout(toolbar); bar.setContentsMargins(12, 8, 12, 8); bar.setSpacing(8)
        from .ui import PulseDot, ToggleSwitch  # late: ui imports this module
        live_dot = PulseDot(); live_dot.set_state("connected"); live_label = self._bind_text(QLabel(), "LIVE", "LIVE"); live_label.setObjectName("terminalLive")
        self.log_filter = QLineEdit(); self.log_filter.setObjectName("logFilter"); self.log_filter.setPlaceholderText(self.tr("جست‌وجو در لاگ‌ها…", "Search logs…")); self.log_filter.setClearButtonEnabled(True); self.log_filter.setMinimumWidth(120); self.log_filter.setMaximumWidth(240); self.log_filter.setFixedHeight(30)
        self.log_details = ToggleSwitch(); self.log_details.setAccessibleName("Show raw engine lines"); details_label = self._bind_text(QLabel(), "جزئیات", "Details")
        details_label.setToolTip(self.tr("نمایش خطوط خام موتور (اسکن هر آی‌پی، پیام‌های هسته)", "Show raw engine lines (per-IP scan, core messages)"))
        self.log_pause = ToggleSwitch(); self.log_pause.setAccessibleName("Pause live logs"); pause_label = self._bind_text(QLabel(), "توقف", "Pause")
        self.log_autoscroll = ToggleSwitch(); self.log_autoscroll.setChecked(True); self.log_autoscroll.setAccessibleName("Auto-scroll live logs"); auto_label = self._bind_text(QLabel(), "اسکرول خودکار", "Auto-scroll")
        self._log_tip_buttons = []
        self.log_tools = QFrame(); self.log_tools.setObjectName("logToolGroup"); self.log_tools.setFixedHeight(38)
        tools = QHBoxLayout(self.log_tools); tools.setContentsMargins(2, 0, 2, 0); tools.setSpacing(8)
        self.log_jump = self._log_tool("رفتن به جدیدترین", "Jump to latest", "arrow-down")
        self._log_jump_divider = self._log_tool_divider()
        copy = self._log_tool("کپی همه", "Copy all", "copy", action="copy")
        export = self._log_tool("ذخیره فایل", "Save file", "download", action="save")
        share = self._log_tool("اشتراک‌گذاری", "Share", "upload", action="share")
        clear = self._log_tool("پاک کردن", "Clear", "trash", danger=True, action="clear")
        self._log_tool_buttons = [self.log_jump, copy, export, share, clear]
        for widget in (copy, export, share, clear):
            widget.setFixedHeight(40)
            self._log_actions_row.addWidget(widget, 0, Qt.AlignVCenter)
        for widget in (self.log_jump, self._log_jump_divider):
            tools.addWidget(widget, 0, Qt.AlignVCenter)
        self.log_jump.setVisible(False); self._log_jump_divider.setVisible(False)
        copy.clicked.connect(self._copy_logs); export.clicked.connect(self._export_logs)
        share.clicked.connect(lambda: self._share_logs()); clear.clicked.connect(self.logs_clear)
        self.log_jump.clicked.connect(self._jump_to_latest)
        for widget in (live_dot, live_label):
            bar.addWidget(widget, 0, Qt.AlignVCenter)
        bar.addSpacing(6); bar.addWidget(self.log_filter, 1, Qt.AlignVCenter)
        bar.addSpacing(4)
        for widget in (self.log_details, details_label, self.log_pause, pause_label, self.log_autoscroll, auto_label):
            bar.addWidget(widget, 0, Qt.AlignVCenter)
        bar.addStretch(); bar.addWidget(self.log_tools, 0, Qt.AlignVCenter)
        terminal_layout.addWidget(toolbar)
        self.logs = QTextEdit(); self.logs.setReadOnly(True); self.logs.setObjectName("logs"); self.logs.setAcceptRichText(True)
        self.logs.verticalScrollBar().valueChanged.connect(self._log_scrolled)
        terminal_layout.addWidget(self.logs, 1)
        root.addWidget(terminal, 1)
        self._log_render_timer = QTimer(self); self._log_render_timer.setSingleShot(True); self._log_render_timer.setInterval(120)
        self._log_render_timer.timeout.connect(self._render_logs_scheduled)
        self._log_summary_timer = QTimer(self); self._log_summary_timer.setInterval(1000)
        self._log_summary_timer.timeout.connect(self._log_summary_tick)
        self._log_summary_timer.start()
        self.log_filter.textChanged.connect(self._render_logs); self.log_pause.toggled.connect(self._toggle_log_pause)
        self.log_details.toggled.connect(self._render_logs)
        self.log_autoscroll.toggled.connect(lambda on: on and self._jump_to_latest())
        self._refresh_log_theme(force=True)
        self._update_log_counters()
        return page

    def _log_tool(self, persian, english, icon_name, danger=False, action=""):
        button = LogToolButton(icon_name, danger)
        button.setToolTip(self.tr(persian, english)); button.setAccessibleName(english)
        if action:
            # Stitch: labelled pill actions, never icon-only.
            button.setProperty("logAction", action)
            button.setToolButtonStyle(Qt.ToolButtonTextBesideIcon)
            button.setFixedHeight(40)
            button.setMinimumWidth(0)
            button.setMaximumWidth(16777215)
            self._bind_text(button, persian, english)
        self._log_tip_buttons.append((button, persian, english))
        return button

    def _log_tool_divider(self):
        line = QFrame(); line.setObjectName("logToolDivider"); line.setFixedSize(1, 14)
        return line

    def _build_log_summary(self):
        frame = QFrame(); frame.setObjectName("logSummary")
        grid = QGridLayout(frame); grid.setContentsMargins(16, 10, 16, 10); grid.setHorizontalSpacing(16); grid.setVerticalSpacing(3)
        self._log_summary_values = {}
        specs = [
            ("state", "وضعیت", "State"), ("route", "مسیر", "Route"), ("exit", "خروجی", "Exit"),
            ("parallel", "موازی", "Parallel"), ("uptime", "مدت اتصال", "Uptime"), ("drop", "آخرین قطعی", "Last drop"),
        ]
        self._log_summary_cells = {}
        for column, (key, fa, en) in enumerate(specs):
            # Header and value share one grid column and are both centred, so a
            # value always sits directly under its own header in RTL and LTR.
            caption = self._bind_text(QLabel(), fa, en); caption.setObjectName("logSumCaption")
            caption.setAlignment(Qt.AlignCenter)
            row = QWidget(); row_layout = QHBoxLayout(row); row_layout.setContentsMargins(0, 0, 0, 0); row_layout.setSpacing(6)
            icon = QLabel(); icon.setFixedSize(18, 13); icon.setVisible(False)
            value = QLabel("—"); value.setTextFormat(Qt.PlainText)
            value.setObjectName("logSumValueMono" if key in ("exit", "uptime") else "logSumValue")
            value.setAlignment(Qt.AlignCenter)
            row_layout.addStretch(1); row_layout.addWidget(icon, 0, Qt.AlignVCenter); row_layout.addWidget(value, 0, Qt.AlignVCenter); row_layout.addStretch(1)
            if key == "exit":
                # Flag stays on the left of the IP; centring keeps the column aligned.
                row.setLayoutDirection(Qt.LeftToRight)
            grid.addWidget(caption, 0, column); grid.addWidget(row, 1, column)
            grid.setColumnStretch(column, 1)
            self._log_summary_values[key] = (value, icon)
            self._log_summary_cells[key] = row
        self.log_summary = frame
        return frame

    # -- theme (exact tokens, auto-refresh on flip) --------------------------------

    def _log_tokens(self):
        return LOG_TOKENS["light" if _theme.is_light() else "dark"]

    def _refresh_log_theme(self, force=False):
        """Apply the token stylesheet; cheap no-op unless the mode flipped.

        Called on render and on the 1 s tick, so a Dark/Light/System
        switch restyles this page without any host (ui.py) hook. The host
        may also call it directly after ``apply_theme_mode``.
        """
        light = _theme.is_light()
        if not force and getattr(self, "_log_theme_light", None) == light:
            return
        if not hasattr(self, "log_terminal"):
            return
        self._log_theme_light = light
        t = LOG_TOKENS["light" if light else "dark"]
        muted_a = lambda a: f"rgba({t['muted_rgb']},{a})"  # noqa: E731
        self.log_terminal.setStyleSheet(f"""
            QFrame#terminalCard {{ background: {t['bg']}; border: 1px solid {muted_a(0.28)}; border-radius: 20px; }}
            QFrame#terminalToolbar {{ background: transparent; border-bottom: 1px solid {muted_a(0.22)};
                border-top-left-radius: 20px; border-top-right-radius: 20px; }}
            QLabel#terminalLive {{ color: {t['accent']}; font-weight: 700; letter-spacing: 1px; }}
            QLineEdit#logFilter {{ background: {t['bg']}; color: {t['text']}; border: 1px solid {muted_a(0.35)};
                border-radius: 15px; padding: 0 12px; selection-background-color: {t['accent']}; }}
            QLineEdit#logFilter:focus {{ border-color: {t['accent']}; }}
            QFrame#logToolGroup {{ background: transparent; border: 0; }}
            QFrame#logToolDivider {{ background: transparent; border: none; }}
            QToolButton#logToolButton, QToolButton#logToolButtonDanger {{
                background: {t['surface']}; border: 1px solid {muted_a(0.35)};
                border-radius: 19px; padding: 7px 16px; margin: 0;
                color: {t['text']}; font-weight: 600; }}
            QToolButton#logToolButton:hover {{ border-color: {t['accent']}; }}
            QToolButton#logToolButton[logAction="copy"] {{
                background: {t['accent']}; border-color: {t['accent']}; color: #FFFFFF; }}
            QToolButton#logToolButtonDanger {{
                background: rgba(255,51,68,0.14); border-color: rgba(255,51,68,0.45);
                color: {t['danger']}; }}
            QToolButton#logToolButtonDanger:hover {{ background: rgba(255,51,68,0.22); }}
            QTextEdit#logs {{ background: {t['bg']}; color: {t['text']}; border: 0; border-radius: 0;
                padding: 22px 26px; selection-background-color: {t['accent']}; selection-color: #FFFFFF;
                font-family: "JetBrains Mono", "Vazirmatn UI FD", "Consolas"; font-size: 14.5px; }}
        """)
        if hasattr(self, "_logs_header_card"):
            self._logs_header_card.setStyleSheet(f"""
                QFrame#logsHeaderCard {{ background: {t['surface']};
                    border: 1px solid {muted_a(0.28)}; border-radius: 20px; }}
                QLabel#logsTitle {{ color: {t['text']}; font-size: 25px; font-weight: 700; }}
                QLabel#logsHint {{ color: {t['muted']}; font-size: 13.5px; }}
                QFrame#logsDivider {{ background: {muted_a(0.28)}; border: 0; }}
                QLabel#logsCoreLabel {{ color: {t['muted']}; font-size: 13px; font-weight: 500; }}
                QLabel#logLiveChip {{ color: {t['muted']}; background: {muted_a(0.12)};
                    border-radius: 14px; padding: 4px 13px; font-size: 12.5px; font-weight: 700; }}
                QLabel#logLiveChip[state="connected"] {{ color: {t['success']};
                    background: rgba(34,197,94,0.16); }}
                QLabel#logLiveChip[state="connecting"] {{ color: {t['warning']};
                    background: rgba(245,158,11,0.16); }}
                QToolButton#logToolButton, QToolButton#logToolButtonDanger {{
                    background: {t['surface']}; border: 1px solid {muted_a(0.35)};
                    border-radius: 19px; padding: 9px 20px; margin: 0;
                    color: {t['text']}; font-size: 14px; font-weight: 600; }}
                QToolButton#logToolButton:hover {{ border-color: {t['accent']}; }}
                QToolButton#logToolButton[logAction="copy"] {{
                    background: qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 #0061A4,stop:1 #2196F3);
                    border: 1px solid transparent; color: #FFFFFF; }}
                QToolButton#logToolButtonDanger {{
                    background: rgba(255,51,68,0.16); border: 1px solid rgba(255,51,68,0.35);
                    color: #FF6B78; }}
            """)
        if hasattr(self, "log_summary"):
            self.log_summary.setStyleSheet(f"""
                QFrame#logSummary {{ background: {t['surface']}; border: 1px solid {muted_a(0.28)}; border-radius: 14px; }}
                QLabel#logSumCaption {{ color: {t['muted']}; font-size: 11px; font-weight: 600; }}
                QLabel#logSumValue, QLabel#logSumValueMono {{ color: {t['text']}; font-weight: 600; }}
            """)
        if hasattr(self, "_log_chips_row"):
            self._log_chips_row.setStyleSheet(f"""
                QPushButton#logFilterChip {{ background: {t['bg']}; border: 1px solid {muted_a(0.35)};
                    border-radius: 13px; padding: 6px 16px; color: {t['muted']}; font-size: 13.5px; font-weight: 600; }}
                QPushButton#logFilterChip:hover {{ border-color: {t['accent']}; color: {t['text']}; }}
                QPushButton#logFilterChip:checked {{
                    background: qlineargradient(x1:0,y1:0,x2:1,y2:0,stop:0 #0061A4,stop:1 #2196F3);
                    border-color: transparent; color: #FFFFFF; }}
                QPushButton#logFilterChip:focus {{ border-color: {t['accent']}; }}
            """)
        if hasattr(self, "_log_header_trailing"):
            self._log_header_trailing.setStyleSheet(f"""
                QLabel#summaryPill {{ min-height: 24px; min-width: 92px; padding: 6px 12px; color: {t['text']};
                    background: rgba(33,150,243,0.16); border: 1px solid rgba(33,150,243,0.45);
                    border-radius: 17px; font-size: 11px; font-weight: 600; }}
                QLabel#summaryPill[level="error"] {{ color: {t['danger']}; border-color: {t['danger']}; }}
                QLabel#summaryPill[level="warning"] {{ color: {t['warning']}; border-color: {t['warning']}; }}
            """)
        for button in getattr(self, "_log_tool_buttons", []):
            button.refresh_theme(light)
        if getattr(self, "logs", None) is not None and getattr(self, "log_model", None) is not None:
            self._log_dirty = True
            self._schedule_log_render()

    # -- data in -----------------------------------------------------------------------

    def _append_log(self, message, engine=""):
        """Append one line; safe from any thread (marshals off-thread)."""
        if not self._on_gui_thread():
            self.append_log_threadsafe(message, engine)
            return
        self._append_log_gui(message, engine)

    def _append_log_gui(self, message, engine=""):
        message = logfmt.redact_credentials(message)
        stamp = datetime.datetime.now().strftime("%H:%M:%S"); line = f"[{stamp}] {message}"
        self._all_log_lines.append(line); self._all_log_lines = self._all_log_lines[-5000:]
        model = getattr(self, "log_model", None)
        if model is not None:
            model.add(message, stamp, engine=engine)
            if self.log_pause.isChecked():
                self._log_paused_count = getattr(self, "_log_paused_count", 0) + 1
                self._update_log_paused_pill()
            else:
                self._schedule_log_render()
        self._set_log_count(len(self._all_log_lines))
        self._pending_file_log_lines.append(line)
        if not self._log_flush_timer.isActive(): self._log_flush_timer.start()

    def _schedule_log_render(self):
        timer = getattr(self, "_log_render_timer", None)
        if timer is not None and not timer.isActive():
            timer.start()

    def _append_log_line(self, line):
        """Compatibility: route a preformatted '[HH:MM:SS] msg' line through the model."""
        if not self._on_gui_thread():
            bridge = getattr(self, "_log_bridge", None)
            if bridge is not None:
                bridge.preformatted.emit(str(line))
                return
            self.append_log_threadsafe(line)
            return
        self._append_log_line_gui(line)

    def _append_log_line_gui(self, line):
        self.log_model.add(logfmt.redact_credentials(line))
        self._schedule_log_render()

    def _update_log_paused_pill(self):
        pill = getattr(self, "log_paused_pill", None)
        if pill is None:
            return
        count = getattr(self, "_log_paused_count", 0)
        paused = hasattr(self, "log_pause") and self.log_pause.isChecked()
        pill.setText(self.tr(f"متوقف · {count} خط جدید", f"Paused · {count} new"))
        pill.setVisible(bool(paused and count))

    # -- render ------------------------------------------------------------------------

    def _log_language(self):
        return "fa" if getattr(self, "language", "en") == "fa" else "en"

    def _set_log_filter_mode(self, mode):
        self._log_filter_mode = mode
        self._render_logs()

    def _update_log_counters(self):
        error_pill = getattr(self, "log_error_pill", None)
        warning_pill = getattr(self, "log_warning_pill", None)
        if error_pill is None and warning_pill is None:
            return
        model = getattr(self, "log_model", None)
        entries = model.entries if model is not None else []
        errors = sum(1 for entry in entries if entry.level == "error")
        warnings = sum(1 for entry in entries if entry.level == "warning")
        if error_pill is not None:
            error_pill.setText(self.tr(f"{errors} خطا", f"{errors} errors"))
        if warning_pill is not None:
            warning_pill.setText(self.tr(f"{warnings} هشدار", f"{warnings} warnings"))
        chips = getattr(self, "_log_filter_chips", None)
        if chips:
            infos = sum(1 for entry in entries
                        if entry.level in ("info", "success", "muted"))
            counts = {"all": len(entries), "error": errors,
                      "warning": warnings, "info": infos,
                      "problems": errors + warnings, "core": len(entries)}
            for mode, chip_button, fa, en in chips:
                count = counts.get(mode, 0)
                fa_count = str(count).translate(
                    str.maketrans("0123456789", "۰۱۲۳۴۵۶۷۸۹"))
                chip_button.setText(self.tr(f"{fa} ({fa_count})", f"{en} ({count})"))

    def _filter_rows(self, rows):
        mode = getattr(self, "_log_filter_mode", "all")
        if mode == "all":
            return rows
        def keep(row):
            entry = row.entry
            if entry is None:
                return False
            if mode == "problems":
                return row.kind == "entry" and entry.level in ("error", "warning")
            if mode == "error":
                return row.kind == "entry" and entry.level == "error"
            if mode == "warning":
                return row.kind == "entry" and entry.level == "warning"
            if mode == "info":
                return entry.level in ("info", "success", "muted")
            return entry.cat != "APP"  # core: engine/core lines, not app GUI lines
        out, pending = [], None
        for row in rows:
            if row.kind == "section":
                pending = row
                continue
            if keep(row):
                if pending is not None:
                    out.append(pending); pending = None
                out.append(row)
        return out

    def _refresh_log_labels(self):
        """FA/EN refresh for widgets not covered by ``_bind_text``."""
        for button, persian, english in getattr(self, "_log_tip_buttons", []):
            button.setToolTip(self.tr(persian, english))
        for _mode, btn, fa, en in getattr(self, "_log_filter_chips", []):
            btn.setText(self.tr(fa, en))
        if hasattr(self, "log_filter"):
            self.log_filter.setPlaceholderText(self.tr("جست‌وجو در لاگ‌ها…", "Search logs…"))
        self._update_log_paused_pill()
        self._update_log_counters()

    def _render_logs_scheduled(self):
        """Timer render: skip the HTML rebuild while the page is hidden
        (streaming stays cheap in the background); the host re-renders
        on page show, and an explicit ``_render_logs`` always renders."""
        logs = getattr(self, "logs", None)
        if logs is not None and not logs.isVisible():
            self._log_dirty = True
            return
        self._render_logs()

    def _log_summary_tick(self):
        self._refresh_log_theme()
        self._refresh_log_labels()
        logs = getattr(self, "logs", None)
        if logs is not None and logs.isVisible():
            if getattr(self, "_log_dirty", False) and not self.log_pause.isChecked():
                self._render_logs()
            self._update_log_summary()

    def _render_logs(self, *_):
        if not hasattr(self, "logs") or not hasattr(self, "log_model") or self.log_pause.isChecked():
            return
        self._refresh_log_theme()
        details = self.log_details.isChecked()
        rows = self.log_model.rows(details=details, query=self.log_filter.text(), max_rows=900,
                                   engine=getattr(self, "engine_mode", ""))
        fa = self._log_language() == "fa"
        self.logs.setLayoutDirection(Qt.RightToLeft if fa else Qt.LeftToRight)
        html = logfmt.render_html(self._filter_rows(rows), "fa" if fa else "en", details, flag_path=flag_path)
        for old, new in _HTML_RECOLOR["light" if _theme.is_light() else "dark"].items():
            html = html.replace(old, new)
        bar = self.logs.verticalScrollBar()
        follow = self._log_follow and self.log_autoscroll.isChecked()
        old = bar.value()
        self._log_rendering = True
        try:
            self.logs.setHtml(html)
            if follow:
                bar.setValue(bar.maximum())
            else:
                bar.setValue(min(old, bar.maximum()))
        finally:
            self._log_rendering = False
        self._log_dirty = False
        self._set_log_jump_visible(not follow and bar.maximum() > 0)
        self._refresh_log_labels()
        self._update_log_summary()

    def _log_scrolled(self, value):
        if self._log_rendering:
            return
        bar = self.logs.verticalScrollBar()
        self._log_follow = value >= bar.maximum() - 4
        if self._log_follow:
            self._set_log_jump_visible(False)

    def _jump_to_latest(self):
        self._log_follow = True
        bar = self.logs.verticalScrollBar(); bar.setValue(bar.maximum())
        self._set_log_jump_visible(False)

    def _set_log_jump_visible(self, visible):
        self.log_jump.setVisible(bool(visible))
        self._log_jump_divider.setVisible(bool(visible))

    def _log_cell_width(self, key):
        cell = getattr(self, "_log_summary_cells", {}).get(key)
        if cell is None or not cell.isVisible():
            return 10 ** 6  # not laid out yet: no elision
        return max(60, cell.width() - 8)

    def _refresh_live_chip(self):
        chip = getattr(self, "log_live_chip", None)
        model = getattr(self, "log_model", None)
        if chip is None or model is None:
            return
        engine = getattr(self, "engine_mode", "") or "xray"
        try:
            status = model.state_for(engine).status
        except Exception:
            status = "idle"
        auto = bool(getattr(self, "auto_mode", None) is not None
                    and self.auto_mode.isChecked())
        names = {"pow": "TIP PoW", "direct": "TIP Direct", "xray": "Xray"}
        who = "Auto" if auto else names.get(engine, engine)
        fa = self._log_language() == "fa"
        if status == "connected":
            text = f"● متصل · {who}" if fa else f"● Connected · {who}"
            state = "connected"
        elif status == "connecting":
            text = f"● در حال اتصال · {who}" if fa else f"● Connecting · {who}"
            state = "connecting"
        else:
            text = f"● وصل نیست · {who}" if fa else f"● Not connected · {who}"
            state = "idle"
        if chip.text() != text:
            chip.setText(text)
        if chip.property("state") != state:
            chip.setProperty("state", state)
            chip.style().unpolish(chip); chip.style().polish(chip)

    def _update_log_summary(self):
        values = getattr(self, "_log_summary_values", None)
        model = getattr(self, "log_model", None)
        if not values or model is None:
            return
        pow_on = getattr(self, "engine_mode", "") == "pow"
        self.log_summary.hide()  # Stitch: live chip replaces the strip
        self._refresh_live_chip()
        if not pow_on:
            return
        state = model.state_for("pow")
        fa = self._log_language() == "fa"
        fa_text, en_text = _STATE_TEXT.get(state.status, _STATE_TEXT["idle"])
        color = self._log_tokens()[_STATE_TOKEN.get(state.status, "muted")]
        label, _icon = values["state"]
        label.setText(fa_text if fa else en_text); label.setStyleSheet(f"color: {color};")
        exit_ip, country = state.exit_ip, state.exit_country
        controller = getattr(self, "pow_controller", None)
        coordinator = getattr(controller, "coordinator", None)
        parallel = state.parallel
        try:
            sessions = coordinator.parallel_sessions() if coordinator is not None else []
            if state.status == "connected" and len(sessions) >= 2:
                parallel = len(sessions)
        except Exception:
            pass
        connected = state.status == "connected"
        route = values["route"][0]
        route_text = state.route if connected and state.route else "—"
        route.setToolTip(route_text if route_text != "—" else "")
        route.setText(route.fontMetrics().elidedText(route_text, Qt.ElideRight, self._log_cell_width("route")))
        exit_label, flag = values["exit"]
        exit_label.setText(exit_ip if connected and exit_ip else "—")
        path = flag_path(country) if connected else ""
        if path:
            flag.setPixmap(QPixmap(path).scaled(18, 13, Qt.IgnoreAspectRatio, Qt.SmoothTransformation)); flag.setVisible(True)
        else:
            flag.setVisible(False)
        if connected and parallel >= 2:
            values["parallel"][0].setText(self.tr(f"{parallel} نشست", f"{parallel} sessions"))
        else:
            values["parallel"][0].setText(self.tr("خاموش / ۱", "off / 1") if connected else "—")
        values["uptime"][0].setText(state.uptime() or "—")
        drop = values["drop"][0]
        if state.last_drop:
            text = f"{state.last_drop_stamp} · {state.last_drop}"
            drop.setToolTip(text)
            drop.setText(drop.fontMetrics().elidedText(text, Qt.ElideRight, self._log_cell_width("drop")))
        else:
            drop.setText(self.tr("بدون قطعی", "none")); drop.setToolTip("")

    # -- actions -----------------------------------------------------------------------

    def _visible_log_text(self):
        details = self.log_details.isChecked()
        rows = self.log_model.rows(details=details, query=self.log_filter.text(), max_rows=100000,
                                   engine=getattr(self, "engine_mode", ""))
        return logfmt.render_text(self._filter_rows(rows), self._log_language(), details)

    def _all_log_text(self):
        """Everything, ignoring filter/search/engine: readable + raw."""
        readable = logfmt.render_text(
            self.log_model.rows(details=False, max_rows=100000, engine=None),
            self._log_language(), False,
        )
        raw = self.log_model.plain_text()
        return readable + "\n\n---- raw lines ----\n" + raw + ("\n" if raw else "")

    def _copy_logs(self):
        """Copy ALL logs (Android parity), whatever the filter shows."""
        if not getattr(self.log_model, "entries", []):
            self._set_activity("لاگی برای کپی نیست.", "No logs to copy yet.", "warning", False)
            return False
        QApplication.clipboard().setText(self._all_log_text())
        copied_label = getattr(self, "log_copied_label", None)
        if copied_label is not None:
            copied_label.setText(self.tr("کپی شد ✓", "Copied ✓"))
            copied_label.show()
        copied_timer = getattr(self, "_log_copied_timer", None)
        if copied_timer is not None:
            copied_timer.start(1600)
        self._set_activity("همه لاگ‌ها کپی شد.", "All logs copied.", "success", False)
        return True

    # Explicit alias for hosts/tests that want the Android name.
    _copy_all_logs = _copy_logs

    def _copy_visible_logs(self):
        QApplication.clipboard().setText(self._visible_log_text())
        self._set_activity("لاگ‌های نمایان کپی شد.", "Visible logs copied.", "success", False)
        return True

    def _default_log_export_path(self, directory=None):
        folder = Path(directory) if directory else Path.home() / "Documents"
        return folder / f"tipstopnetwork-live-log-{time.strftime('%Y%m%d-%H%M%S')}.txt"

    def _export_logs(self):
        """Save-to-file dialog (all engines, readable + raw)."""
        path, _ = QFileDialog.getSaveFileName(
            self, self.tr("ذخیره لاگ", "Export logs"),
            str(self._default_log_export_path()), "Text (*.txt)",
        )
        if not path:
            return None
        target = Path(path)
        if target.suffix.lower() != ".txt":
            target = target.with_suffix(".txt")
        return self._write_log_export(target)

    def _write_log_export(self, path: Path):
        """Write the export file; returns the Path, or None on failure."""
        path = Path(path)
        entries = self.log_model.entries
        errors = sum(1 for e in entries if e.level == "error")
        warnings = sum(1 for e in entries if e.level == "warning")
        header = (
            "TipsTopNetwork Live Logs\n"
            f"Exported: {datetime.datetime.now().isoformat(timespec='seconds')}\n"
            f"Engine: {getattr(self, 'engine_mode', '') or '-'}\n"
            f"Lines: {len(entries)} (errors: {errors}, warnings: {warnings})\n"
            "Credentials are redacted before logging.\n\n"
            "---- readable view ----\n"
        )
        readable = logfmt.render_text(
            self.log_model.rows(details=False, max_rows=100000, engine=None), "en", False
        )
        raw = self.log_model.plain_text()
        try:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(header + readable + "\n\n---- raw lines ----\n" + raw + "\n",
                            encoding="utf-8")
        except OSError as exc:
            self._set_activity(f"ذخیره لاگ نشد: {exc}", f"Could not export logs: {exc}", "error", False)
            return None
        self._last_log_export = path
        self._set_activity("لاگ‌ها ذخیره شد.", f"Logs exported to {path}", "success", False)
        return path

    def _share_logs(self, open_folder=True, directory=None):
        """Share/export: save under Documents/TipsTopNetwork, put the
        file itself on the clipboard (paste attaches it in Telegram /
        Explorer), and open the folder with the file selected."""
        folder = Path(directory) if directory else Path.home() / "Documents" / "TipsTopNetwork"
        path = self._write_log_export(self._default_log_export_path(folder))
        if path is None:
            return None
        mime = QMimeData()
        mime.setUrls([QUrl.fromLocalFile(str(path))])
        mime.setText(str(path))
        QApplication.clipboard().setMimeData(mime)
        if open_folder:
            self._open_log_folder(path)
        self._set_activity(
            "لاگ برای اشتراک‌گذاری آماده شد؛ فایل در کلیپ‌بورد است.",
            "Log ready to share; the file is on the clipboard.", "success", False,
        )
        return path

    def _open_log_folder(self, path: Path):
        path = Path(path)
        if sys.platform == "win32":
            # /select, highlights the exported file in Explorer.
            if QProcess.startDetached("explorer.exe", ["/select,", str(path)]):
                return True
        return QDesktopServices.openUrl(QUrl.fromLocalFile(str(path.parent)))

    def _toggle_log_pause(self, paused):
        if paused:
            self._log_paused_count = 0
            self._update_log_paused_pill()
            self._set_activity("نمایش Live Logs متوقف شد؛ ثبت فایل ادامه دارد.", "Live Logs display paused; file logging continues.", "warning", False)
        else:
            self._log_paused_lines.clear(); self._log_paused_count = 0
            self._update_log_paused_pill(); self._render_logs()
            self._set_activity("نمایش Live Logs از سر گرفته شد.", "Live Logs display resumed.", "success", False)

    def logs_clear(self):
        self.logs.clear(); self._all_log_lines.clear(); self._log_paused_lines.clear(); self.log_model.clear()
        self._log_paused_count = 0; self._log_follow = True; self._log_dirty = False
        self._update_log_paused_pill()
        self._set_log_count(0); self._render_logs(); self._update_log_counters()
        self._set_activity("نمایش لاگ پاک شد.", "Log view cleared.", "success", False)

    # -- setting changes ------------------------------------------------------------------

    def _log_pow_setting_changes(self, old, new):
        controller = getattr(self, "pow_controller", None)
        connected = bool(controller is not None and controller.busy)
        for line in logfmt.setting_changes(old, new, connected):
            self.bridge.engine_log.emit(line, "pow")
