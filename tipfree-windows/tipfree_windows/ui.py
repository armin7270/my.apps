"""Native desktop window (branches 2-3) — approved preview, real Qt window.

Sidebar (brand, engine switch, 5 pages, theme/language/data folder) +
connect / routing / activity / settings / support pages with every tile
from the approved preview. Settings, routing rules, theme/language,
backup, update check, diagnostics, native tray/close lifecycle and
ordered shutdown are wired to real logic (branch 3). Engine connection
itself is real: the disc walks the
live steps and fails honestly through the adapter contract — it never
shows a fake "connected".
"""

from __future__ import annotations

import sys
import threading
from pathlib import Path

from PySide6.QtCore import Qt, QTimer, Signal
from PySide6.QtGui import QAction, QDesktopServices
from PySide6.QtCore import QUrl
from PySide6.QtWidgets import (
    QButtonGroup, QComboBox, QDialog, QFileDialog, QFrame, QGridLayout,
    QHBoxLayout, QLabel, QListWidget, QListWidgetItem, QMainWindow, QMenu, QMessageBox,
    QPlainTextEdit, QPushButton, QScrollArea, QSpinBox, QStackedWidget,
    QSystemTrayIcon, QVBoxLayout, QWidget, QLineEdit, QApplication,
)

from . import elevation, gateway as gateway_mod, icons, install, lifecycle, output as output_mod, paths, routing, scan, system, theme as theme_mod, updater, wizard_probe
from .adapter import ConnectRequest, EngineAdapter, EngineNotWired
from .engines import ENGINES, get_engine
from .i18n import tr
from .settings import COUNTRIES, SettingsStore
from .state import (ConnectionState, LogBuffer, Phase, STEPS,
                    load_last_session, save_last_session)
from .stores import EngineStore
from .widgets import DiscButton, PremiumToggle, RootWidget, Sparkline, card_shadow
from .version import VERSION, VERSION_CODE

PAGES = ("connect", "routing", "activity", "settings", "tools", "support")
PAGE_ICONS = {"connect": "power", "routing": "route", "activity": "activity",
              "settings": "settings", "tools": "globe",
              "support": "support"}


def _card(title: str = "", hint: str = "", icon_name: str = "",
          hero: bool = False) -> tuple[QFrame, QVBoxLayout]:
    frame = QFrame(objectName="heroCard" if hero else "card")
    frame.setGraphicsEffect(card_shadow(theme_mod.CURRENT))
    lay = QVBoxLayout(frame)
    lay.setContentsMargins(20, 18, 20, 18)
    lay.setSpacing(8)
    if title:
        row = QHBoxLayout()
        row.setSpacing(9)
        if icon_name:
            well = QFrame(objectName="iconWell")
            well.setFixedSize(32, 32)
            well_lay = QHBoxLayout(well)
            well_lay.setContentsMargins(0, 0, 0, 0)
            lab = QLabel()
            lab.setAlignment(Qt.AlignmentFlag.AlignCenter)
            tint = icons.ICON_TINTS.get(icon_name, "#2196F3")
            lab.setPixmap(icons.line_icon(icon_name, tint, 17).pixmap(17, 17))
            well_lay.addWidget(lab)
            row.addWidget(well)
        t = QLabel(title, objectName="cardTitle")
        row.addWidget(t)
        row.addStretch(1)
        lay.addLayout(row)
    if hint:
        h = QLabel(hint, objectName="cardHint")
        h.setWordWrap(True)
        lay.addWidget(h)
    return frame, lay


def _premium_card(title: str = "", hint: str = "",
                  icon_name: str = "") -> tuple[QFrame, QVBoxLayout]:
    """Card for the magic wizard / engine settings / SNI pages.

    Armin rejected the first bespoke pass (2026-12-20: not pretty,
    not like our main panel), so this is now literally the approved
    home card (_card: frosted surface, hairline border, radius 20,
    layered shadow, 32px tinted icon well, bold cardTitle, muted
    cardHint) with only roomier inner spacing for these denser
    pages. No separate visual language."""
    frame, lay = _card(title, hint, icon_name)
    lay.setSpacing(12)
    return frame, lay


def _raised(btn: QPushButton) -> QPushButton:
    """Brand-blue drop shadow under a primary button, so it sits
    raised off the card like the home TUN segment / sidebar connect
    button instead of lying flat."""
    from PySide6.QtGui import QColor
    from PySide6.QtWidgets import QGraphicsDropShadowEffect
    effect = QGraphicsDropShadowEffect(btn)
    effect.setColor(QColor(33, 150, 243, 95))
    effect.setBlurRadius(20)
    effect.setOffset(0, 7)
    btn.setGraphicsEffect(effect)
    return btn


def _choice_grid(combo: QComboBox, columns: int = 4) -> QGridLayout:
    """Raised pill choice cards bound two-way to a (hidden) combo, so
    all existing wizard/settings logic keeps reading the combo."""
    grid = QGridLayout()
    grid.setSpacing(10)
    group = QButtonGroup(grid)
    group.setExclusive(True)
    buttons = []
    for i in range(combo.count()):
        btn = QPushButton(combo.itemText(i), objectName="choiceCard")
        btn.setCheckable(True)
        btn.setCursor(Qt.CursorShape.PointingHandCursor)
        btn.setMinimumHeight(44)
        btn.clicked.connect(
            lambda _v=False, idx=i: combo.setCurrentIndex(idx))
        group.addButton(btn, i)
        buttons.append(btn)
        grid.addWidget(btn, i // columns, i % columns)

    def sync(index):
        for i, btn in enumerate(buttons):
            btn.setChecked(i == index)

    combo.currentIndexChanged.connect(sync)
    sync(combo.currentIndex())
    combo.hide()
    return grid


class Toggle(PremiumToggle):
    """Premium pill switch bound to a settings attribute."""

    def __init__(self, window: "MainWindow", attr: str):
        self.window = window
        self.attr = attr
        super().__init__(bool(getattr(window.store.settings, attr)))
        self.setToolTip(tr(window.lang, "on" if self.isChecked() else "off"))
        self.toggled.connect(self._on_toggle)

    def _on_toggle(self, value: bool):
        setattr(self.window.store.settings, self.attr, value)
        self.window.save_settings(f"{self.attr}={'on' if value else 'off'}")
        self.setToolTip(tr(self.window.lang, "on" if value else "off"))
        self.window.refresh_connect_tiles()


class Segment(QFrame):
    """Segmented control (connection mode / routing mode)."""

    def __init__(self, window: "MainWindow", attr: str,
                 options: list[tuple[str, str]]):
        super().__init__(objectName="segmentTrack")
        self.window = window
        self.attr = attr
        lay = QHBoxLayout(self)
        lay.setContentsMargins(4, 4, 4, 4)
        lay.setSpacing(2)
        self.group = QButtonGroup(self)
        self.buttons: dict[str, QPushButton] = {}
        current = getattr(window.store.settings, attr)
        for value, label in options:
            btn = QPushButton(label, objectName="segment")
            btn.setCheckable(True)
            btn.setChecked(value == current)
            btn.clicked.connect(lambda _=False, v=value: self._pick(v))
            self.group.addButton(btn)
            self.buttons[value] = btn
            lay.addWidget(btn)

    def _pick(self, value: str):
        setattr(self.window.store.settings, self.attr, value)
        self.window.save_settings(f"{self.attr}={value}")
        self.window.refresh_connect_tiles()


class MainWindow(QMainWindow):
    update_result = Signal(object, str)   # WindowsUpdate|None, error
    update_downloaded = Signal(object, str)  # PendingUpdate|None, error
    connect_step = Signal(str)
    connect_detail = Signal(str, str)     # engine key, live detail
    connect_done = Signal(object, str)    # ConnectResult|None, error
    engine_died = Signal(str)
    engine_healing = Signal(object)  # self-heal event dict

    def __init__(self, store: SettingsStore | None = None,
                 adapter: EngineAdapter | None = None,
                 log_buffer: LogBuffer | None = None,
                 output_manager=None,
                 admin_check=None,
                 elevation_launcher=None,
                 connect_after_start: bool = False,
                 platform: str | None = None):
        super().__init__()
        self.store = store or SettingsStore()
        self.adapter = adapter or EngineAdapter()
        self.output = output_manager  # branch 4 unified output layer
        self.state = ConnectionState(engine=self.store.settings.engine)
        self.log = log_buffer or LogBuffer()
        self.page = "connect"
        self._quitting = False
        self._shutdown_coordinator = None
        self._pending_update: updater.WindowsUpdate | None = None
        self.setWindowTitle(tr(self.lang, "window_title"))
        self.resize(1400, 900)
        self.setMinimumSize(1080, 700)
        self.update_result.connect(self._on_update_result)
        self.update_downloaded.connect(self._on_update_downloaded)
        self._pending_ready = updater.reconcile_pending()
        self._update_auto_prompted = False
        self.connect_step.connect(self._on_connect_step)
        self.connect_detail.connect(self._on_connect_detail)
        self.connect_done.connect(self._on_connect_done)
        self.engine_died.connect(self._on_engine_died)
        self.engine_healing.connect(self._on_engine_healing)
        self._connect_detail_text = ""
        # Elevation gate (3.1.1): injectable for tests; production
        # checks real admin rights and relaunches via UAC "runas".
        self._admin_check = admin_check or output_mod.is_admin
        self._elevation_launcher = (elevation_launcher
                                    or elevation.relaunch_as_admin)
        self._connect_after_start = connect_after_start
        self._platform = platform or sys.platform
        self._build_ui()
        self._apply_mica()
        self._setup_tray()
        self.log.add(f"TipFree Windows {VERSION} code {VERSION_CODE} started; "
                     f"data={paths.data_dir().name} engine={self.store.settings.engine}")
        self.refresh_all()
        if self._pending_ready is not None:
            self._set_update_ui(
                f"{self.t('update_ready')}: v{self._pending_ready.version}"
                f" · code {self._pending_ready.code}",
                btn_text=self.t("update_install_now"))
            self.log.add(f"pending windows update ready "
                         f"v{self._pending_ready.version}")
        if self.store.settings.check_updates_on_start and \
                install.detect_install_type() != "dev":
            QTimer.singleShot(2500, lambda: self.check_update(auto=True))
            self._update_timer = QTimer(self)
            self._update_timer.timeout.connect(
                lambda: self.check_update(auto=True))
            self._update_timer.start(12 * 60 * 60 * 1000)
        if self.store.settings.start_with_windows:
            # Re-apply after upgrade/move so the Run value points at
            # the current exe (cleanup during install removes it).
            ok, detail = system.set_start_with_windows(True)
            self.log.add(f"start_with_windows reconcile: {detail}",
                         "INFO" if ok else "WARN")
        self._traffic_timer = QTimer(self)
        self._traffic_timer.timeout.connect(self._poll_traffic)
        self._traffic_timer.start(2000)
        if (self.store.settings.auto_connect
                or self._connect_after_start) and \
                self.store.settings.first_run_done:
            # connect_after_start: elevated relaunch continues the
            # connect the user already asked for (settings preserved).
            QTimer.singleShot(600, self.attempt_connect)
        if not self.store.settings.first_run_done:
            QTimer.singleShot(400, self.open_wizard)
        # Reconnect when internet returns (respecting manual stop):
        # watch reachability only while disconnected + opted in.
        self._was_online = True
        self._manual_stop = False
        self._net_timer = QTimer(self)
        self._net_timer.timeout.connect(self._poll_internet_return)
        self._net_timer.start(15000)

    def _apply_mica(self):
        """Windows 11 Mica backdrop for the window itself (best
        effort). Qt has no backdrop-filter inside the content, so
        frosted cards sit on the fixed gradient/glow; Mica only
        enriches the frame where the OS offers it."""
        if sys.platform != "win32":
            return
        try:
            import ctypes
            hwnd = int(self.winId())
            dwm = ctypes.windll.dwmapi
            backdrop = ctypes.c_int(2)  # DWMSBT_MAINWINDOW (Mica)
            dwm.DwmSetWindowAttribute(hwnd, 38, ctypes.byref(backdrop),
                                      ctypes.sizeof(backdrop))
            dark = ctypes.c_int(
                1 if self.store.settings.theme == "dark" else 0)
            dwm.DwmSetWindowAttribute(hwnd, 20, ctypes.byref(dark),
                                      ctypes.sizeof(dark))
        except Exception:
            pass

    @property
    def lang(self) -> str:
        return self.store.settings.language

    def t(self, key: str) -> str:
        return tr(self.lang, key)

    # ---------- construction ----------
    def _build_ui(self):
        s = self.store.settings
        app = QApplication.instance()
        if app is not None:
            app.setLayoutDirection(
                Qt.LayoutDirection.RightToLeft if self.lang == "fa"
                else Qt.LayoutDirection.LeftToRight)
            app.setStyleSheet(theme_mod.stylesheet(s.theme, self.lang))
        theme_mod.load_fonts()
        self._update_widgets = []
        root = RootWidget(s.theme)
        outer = QHBoxLayout(root)
        outer.setContentsMargins(0, 0, 0, 0)
        outer.setSpacing(0)
        outer.addWidget(self._sidebar())
        self.stack = QStackedWidget()
        self.page_widgets = {}
        for page in PAGES:
            widget = getattr(self, f"_page_{page}")()
            self.page_widgets[page] = widget
            self.stack.addWidget(widget)
        outer.addWidget(self.stack, 1)
        self.setCentralWidget(root)
        self.show_page(self.page)

    def _sidebar(self) -> QWidget:
        s = self.store.settings
        side = QWidget(objectName="sidebar")
        side.setFixedWidth(266)
        lay = QVBoxLayout(side)
        lay.setContentsMargins(18, 22, 18, 16)
        lay.setSpacing(6)
        brand_row = QHBoxLayout()
        brand_row.setSpacing(11)
        logo = QLabel()
        logo.setPixmap(icons.logo_pixmap(40))
        logo.setFixedSize(40, 40)
        logo.setScaledContents(True)
        brand_col = QVBoxLayout()
        brand_col.setSpacing(2)
        name = QLabel(objectName="brandName")
        name.setText('TipsTop<font color="#2196F3">Network</font>')
        name.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        brand_col.addWidget(name)
        sub = QLabel(self.t("subtitle"), objectName="brandSub")
        sub.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        brand_col.addWidget(sub)
        brand_row.addWidget(logo)
        brand_row.addLayout(brand_col)
        brand_row.addStretch(1)
        lay.addLayout(brand_row)
        lay.addSpacing(14)

        lay.addWidget(QLabel(self.t("engines_label"),
                             objectName="sectionLabel"))
        self.engine_group = QButtonGroup(self)
        self.engine_buttons: dict[str, QPushButton] = {}
        for engine in ENGINES:
            btn = QPushButton(objectName="engine")
            btn.setCheckable(True)
            btn.setChecked(engine.key == s.engine)
            btn.setIcon(icons.dot_icon(engine.color, 10))
            btn.setIconSize(btn.iconSize())
            btn.clicked.connect(
                lambda _=False, k=engine.key: self.pick_engine(k))
            self.engine_group.addButton(btn)
            self.engine_buttons[engine.key] = btn
            lay.addWidget(btn)
        self._refresh_engine_labels()
        lay.addSpacing(12)

        lay.addWidget(QLabel(self.t("menu_label"),
                             objectName="sectionLabel"))
        self.nav_buttons: dict[str, QPushButton] = {}
        nav_group = QButtonGroup(self)
        for page in PAGES:
            btn = QPushButton(self.t(f"page_{page}"), objectName="nav")
            btn.setCheckable(True)
            btn.clicked.connect(lambda _=False, p=page: self.show_page(p))
            nav_group.addButton(btn)
            self.nav_buttons[page] = btn
            lay.addWidget(btn)
        lay.addStretch(1)

        rounds = QHBoxLayout()
        rounds.setSpacing(14)
        theme_col = QVBoxLayout()
        theme_col.setSpacing(5)
        theme_btn = QPushButton(objectName="roundBtn")
        theme_btn.setFixedSize(46, 46)
        theme_btn.setIcon(icons.line_icon(
            "moon" if s.theme == "light" else "sun", "#FFFFFF", 20))
        theme_btn.setToolTip(self.t("theme_toggle"))
        theme_btn.clicked.connect(self.toggle_theme)
        theme_col.addWidget(theme_btn, alignment=Qt.AlignmentFlag.AlignCenter)
        theme_lab = QLabel(self.t("theme_toggle"), objectName="muted")
        theme_lab.setAlignment(Qt.AlignmentFlag.AlignCenter)
        theme_col.addWidget(theme_lab)
        lang_col = QVBoxLayout()
        lang_col.setSpacing(5)
        lang_btn = QPushButton("EN" if self.lang == "fa" else "فا",
                               objectName="roundBtn")
        lang_btn.setFixedSize(46, 46)
        lang_btn.setToolTip(self.t("lang_toggle"))
        lang_btn.clicked.connect(self.toggle_language)
        lang_col.addWidget(lang_btn, alignment=Qt.AlignmentFlag.AlignCenter)
        lang_lab = QLabel(self.t("lang_toggle"), objectName="muted")
        lang_lab.setAlignment(Qt.AlignmentFlag.AlignCenter)
        lang_col.addWidget(lang_lab)
        rounds.addStretch(1)
        rounds.addLayout(theme_col)
        rounds.addLayout(lang_col)
        rounds.addStretch(1)
        lay.addLayout(rounds)
        lay.addSpacing(6)
        data_btn = QPushButton(self.t("data_folder"), objectName="dataFolder")
        data_btn.setIcon(icons.line_icon(
            "folder", theme_mod.tokens(s.theme)["muted"], 16))
        data_btn.clicked.connect(self.open_data_folder)
        lay.addWidget(data_btn)
        version_lab = QLabel(f"TipFree {VERSION} · code {VERSION_CODE}",
                             objectName="muted")
        version_lab.setAlignment(Qt.AlignmentFlag.AlignCenter)
        version_lab.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        lay.addWidget(version_lab)
        return side

    def _refresh_engine_labels(self):
        current = self.store.settings.engine
        for engine in ENGINES:
            btn = self.engine_buttons.get(engine.key)
            if btn is None:
                continue
            label = engine.label_fa if self.lang == "fa" else engine.label_en
            btn.setText(label + ("   ✓" if engine.key == current else ""))
            btn.setChecked(engine.key == current)

    def _scroll_page(self, title_key: str, hint_key: str = "") -> tuple[QWidget, QVBoxLayout]:
        inner = QWidget()
        lay = QVBoxLayout(inner)
        lay.setContentsMargins(30, 26, 30, 30)
        lay.setSpacing(16)
        head = QHBoxLayout()
        head.setSpacing(16)
        head_col = QVBoxLayout()
        head_col.setSpacing(4)
        head_col.addWidget(QLabel(self.t(title_key), objectName="pageTitle"))
        if hint_key:
            hint = QLabel(self.t(hint_key), objectName="pageHint")
            hint.setWordWrap(True)
            head_col.addWidget(hint)
        head.addLayout(head_col, 1)
        self._last_head_row = head
        lay.addLayout(head)
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setWidget(inner)
        scroll.setHorizontalScrollBarPolicy(
            Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        return scroll, lay

    # ---------- connect page ----------
    def _page_connect(self) -> QWidget:
        s = self.store.settings
        page, lay = self._scroll_page("connect_title", "connect_hint")
        # status pill in the page head (preview)
        self.status_pill = QLabel(self.t("state_off"),
                                  objectName="statusPill")
        self._last_head_row.addWidget(
            self.status_pill, alignment=Qt.AlignmentFlag.AlignBottom)
        # live steps strip: numbered/done chips + detail label
        steps = QFrame(objectName="stepsCard")
        steps.setGraphicsEffect(card_shadow(s.theme))
        steps_lay = QHBoxLayout(steps)
        steps_lay.setContentsMargins(16, 10, 16, 10)
        steps_lay.setSpacing(8)
        self.step_chips: dict[str, QLabel] = {}
        for i, step in enumerate(STEPS):
            if i:
                sep = QFrame()
                sep.setFrameShape(QFrame.Shape.HLine)
                sep.setStyleSheet(
                    f"color: {theme_mod.tokens(s.theme)['border']};")
                steps_lay.addWidget(sep, 1)
            chip = QLabel(objectName="muted")
            self.step_chips[step] = chip
            steps_lay.addWidget(chip)
        lay.addWidget(steps)
        self.steps_label = QLabel(self.t("steps_ready"), objectName="muted")
        self.steps_label.setWordWrap(True)
        lay.addWidget(self.steps_label)

        grid = QGridLayout()
        grid.setSpacing(16)
        # hero: signature disc + state (full width, preview)
        hero, hero_lay = _card(hero=True)
        hero_lay.setContentsMargins(36, 22, 36, 22)
        hero_row = QHBoxLayout()
        hero_row.setSpacing(34)
        self.disc = DiscButton(self.t("disc_connect"))
        self.disc.clicked.connect(self.on_disc)
        hero_row.addWidget(self.disc)
        hero_col = QVBoxLayout()
        hero_col.setSpacing(8)
        hero_col.addStretch(1)
        self.state_label = QLabel(self.t("state_off"),
                                  objectName="stateLabel")
        hero_col.addWidget(self.state_label)
        self.state_hint = QLabel(self.t("state_off_hint"),
                                 objectName="cardHint")
        self.state_hint.setWordWrap(True)
        hero_col.addWidget(self.state_hint)
        exit_row = QHBoxLayout()
        exit_row.setSpacing(10)
        self.exit_label = QLabel("— · —", objectName="exitPill")
        self.exit_label.setLayoutDirection(
            Qt.LayoutDirection.LeftToRight)
        exit_row.addWidget(self.exit_label)
        self.mode_chip = QLabel(objectName="chip")
        self.mode_chip.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        exit_row.addWidget(self.mode_chip)
        exit_row.addStretch(1)
        hero_col.addLayout(exit_row)
        hero_col.addStretch(1)
        hero_row.addLayout(hero_col, 1)
        hero_lay.addLayout(hero_row)
        grid.addWidget(hero, 0, 0, 1, 3)
        # row 1: country+lock / mode / ping (preview order)
        country, country_lay = _card(self.t("country_title"),
                                     self.t("country_hint"), "globe")
        lock_row = QHBoxLayout()
        lock_row.setSpacing(10)
        self.country_combo = QComboBox()
        for code, fa, en in COUNTRIES:
            self.country_combo.addItem(fa if self.lang == "fa" else en, code)
        idx = self.country_combo.findData(s.country)
        self.country_combo.setCurrentIndex(max(idx, 0))
        self.country_combo.currentIndexChanged.connect(self._pick_country)
        lock_row.addWidget(self.country_combo, 1)
        lock_row.addWidget(QLabel(self.t("country_lock"),
                                  objectName="cardTitle"))
        self.country_lock_toggle = Toggle(self, "country_lock")
        lock_row.addWidget(self.country_lock_toggle)
        country_lay.addStretch(1)
        country_lay.addLayout(lock_row)
        grid.addWidget(country, 1, 0)
        mode, mode_lay = _card(self.t("mode_title"), self.t("mode_hint"),
                               "mode")
        self.mode_segment = Segment(self, "connection_mode", [
            ("tun", self.t("mode_tun")), ("proxy", self.t("mode_proxy")),
            ("local", self.t("mode_local"))])
        mode_lay.addStretch(1)
        mode_lay.addWidget(self.mode_segment)
        grid.addWidget(mode, 1, 1)
        ping, ping_lay = _card(self.t("ping_title"), self.t("ping_hint"),
                               "ping")
        self.ping_label = QLabel("— ms", objectName="bigValue")
        self.ping_label.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        ping_lay.addWidget(self.ping_label)
        self.ping_spark = Sparkline()
        ping_lay.addWidget(self.ping_spark)
        grid.addWidget(ping, 1, 2)
        # row 2: traffic / kill switch / split (preview order)
        traffic, traffic_lay = _card(self.t("traffic_title"),
                                     self.t("traffic_hint"), "traffic")
        traf_row = QHBoxLayout()
        traf_row.setSpacing(22)
        down_col = QVBoxLayout()
        self.traffic_down_label = QLabel("0.0 MB", objectName="cardValue")
        self.traffic_down_label.setLayoutDirection(
            Qt.LayoutDirection.LeftToRight)
        down_col.addWidget(self.traffic_down_label)
        down_col.addWidget(QLabel("↓ " + self.t("traffic_down"),
                                  objectName="muted"))
        up_col = QVBoxLayout()
        self.traffic_up_label = QLabel("0.0 MB", objectName="cardValue")
        self.traffic_up_label.setLayoutDirection(
            Qt.LayoutDirection.LeftToRight)
        up_col.addWidget(self.traffic_up_label)
        up_col.addWidget(QLabel("↑ " + self.t("traffic_up"),
                                objectName="muted"))
        traf_row.addLayout(down_col)
        traf_row.addLayout(up_col)
        traf_row.addStretch(1)
        traffic_lay.addStretch(1)
        traffic_lay.addLayout(traf_row)
        self.traffic_label = QLabel("0 / 0 MB", objectName="muted")
        self.traffic_label.hide()
        traffic_lay.addWidget(self.traffic_label)
        grid.addWidget(traffic, 2, 0)
        kill, kill_lay = _card(self.t("kill_title"), self.t("kill_hint"),
                               "kill")
        kill_row = QHBoxLayout()
        self.kill_status_label = QLabel(objectName="cardHint")
        self.kill_status_label.setWordWrap(True)
        kill_row.addWidget(self.kill_status_label, 1)
        self.kill_toggle = Toggle(self, "kill_switch")
        kill_row.addWidget(self.kill_toggle)
        kill_lay.addStretch(1)
        kill_lay.addLayout(kill_row)
        grid.addWidget(kill, 2, 1)
        split, split_lay = _card(self.t("split_title"),
                                 self.t("split_hint"), "split")
        split_row = QHBoxLayout()
        self.split_label = QLabel(objectName="cardValue")
        split_row.addWidget(self.split_label)
        split_row.addStretch(1)
        split_btn = QPushButton(self.t("page_routing"))
        split_btn.clicked.connect(lambda: self.show_page("routing"))
        split_row.addWidget(split_btn)
        split_lay.addStretch(1)
        split_lay.addLayout(split_row)
        grid.addWidget(split, 2, 2)
        # row 3: iran direct / gateway / update (all tiles kept)
        iran, iran_lay = _card(self.t("iran_title"), self.t("iran_hint"),
                               "iran")
        iran_row = QHBoxLayout()
        iran_row.addStretch(1)
        self.iran_toggle = Toggle(self, "iran_direct")
        iran_row.addWidget(self.iran_toggle)
        iran_lay.addStretch(1)
        iran_lay.addLayout(iran_row)
        grid.addWidget(iran, 3, 0)
        gateway, gateway_lay = _card(self.t("gateway_title"),
                                     self.t("gateway_hint"), "gateway")
        gw_row = QHBoxLayout()
        self.gateway_label = QLabel(objectName="cardHint")
        self.gateway_label.setWordWrap(True)
        gw_row.addWidget(self.gateway_label, 1)
        self.gateway_toggle = Toggle(self, "gateway_lan")
        gw_row.addWidget(self.gateway_toggle)
        gateway_lay.addStretch(1)
        gateway_lay.addLayout(gw_row)
        grid.addWidget(gateway, 3, 1)
        update_card, update_lay = self._update_card()
        grid.addWidget(update_card, 3, 2)
        for col in range(3):
            grid.setColumnStretch(col, 1)
        lay.addLayout(grid)
        lay.addStretch(1)
        return page

    def _update_card(self) -> tuple[QFrame, QVBoxLayout]:
        card, lay = _card(self.t("update_title"), self.t("update_hint"), "update")
        row = QHBoxLayout()
        status = QLabel(f"v{VERSION} · code {VERSION_CODE}", objectName="muted")
        row.addWidget(status)
        row.addStretch(1)
        btn = QPushButton(self.t("update_check"), objectName="primary")
        btn.clicked.connect(self.check_update)
        row.addWidget(btn)
        if not hasattr(self, "_update_widgets"):
            self._update_widgets = []
        self._update_widgets.append((status, btn))
        self.update_status, self.update_btn = status, btn
        lay.addLayout(row)
        return card, lay

    # ---------- routing page ----------
    def _rule_list(self, title_key: str, attr: str, placeholder: str,
                   normalizer) -> QFrame:
        card, lay = _card(self.t(title_key))
        lst = QListWidget()
        if attr == "bypass_apps":
            self.apps_list = lst
        lst.addItems(getattr(self.store.settings, attr))
        lst.setMaximumHeight(150)
        lay.addWidget(lst)
        row = QHBoxLayout()
        entry = QLineEdit()
        entry.setPlaceholderText(placeholder)
        entry.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        add_btn = QPushButton(self.t("add"), objectName="primary")
        remove_btn = QPushButton(self.t("remove"))
        row.addWidget(entry, 1)
        row.addWidget(add_btn)
        row.addWidget(remove_btn)
        lay.addLayout(row)

        def add():
            try:
                value = normalizer(entry.text())
            except ValueError:
                QMessageBox.warning(self, self.t("invalid_entry"), entry.text())
                return
            items = getattr(self.store.settings, attr)
            routing.add_unique(items, value)
            if attr == "bypass_apps":
                self._ensure_bypass_routing()
            lst.clear()
            lst.addItems(items)
            entry.clear()
            self.save_settings_verified(f"{attr} += {value}")
            self._sync_running_checks()
            self.refresh_connect_tiles()

        def remove():
            item = lst.currentItem()
            if item is None:
                return
            items = getattr(self.store.settings, attr)
            if item.text() in items:
                items.remove(item.text())
            lst.clear()
            lst.addItems(items)
            self.save_settings_verified(f"{attr} -= {item.text()}")
            self._sync_running_checks()
            self.refresh_connect_tiles()

        add_btn.clicked.connect(add)
        entry.returnPressed.connect(add)
        remove_btn.clicked.connect(remove)
        return card

    def _page_routing(self) -> QWidget:
        page, lay = self._scroll_page("routing_title", "routing_hint")
        mode_card, mode_lay = _card(self.t("routing_title"), self.t("routing_hint"),
                                    "route")
        self.routing_segment = Segment(self, "routing_mode", [
            ("all", self.t("routing_all")), ("bypass", self.t("routing_bypass")),
            ("only", self.t("routing_only"))])
        mode_lay.addWidget(self.routing_segment)
        lay.addWidget(mode_card)
        lay.addWidget(self._rule_list("apps_title", "bypass_apps",
                                      self.t("app_placeholder"),
                                      routing.normalize_process))
        lay.addWidget(self._rule_list("domains_title", "direct_domains",
                                      self.t("domain_placeholder"),
                                      routing.normalize_domain))
        lay.addWidget(self._rule_list("ips_title", "direct_ips",
                                      self.t("ip_placeholder"),
                                      routing.normalize_ip_or_cidr))
        running, running_lay = _card(self.t("running_apps_title"),
                                     self.t("running_apps_hint2"), "split")
        self.running_list = QListWidget()
        self.running_list.setMaximumHeight(150)
        self.running_list.setLayoutDirection(
            Qt.LayoutDirection.LeftToRight)
        self._running_refreshing = False
        self.running_list.itemChanged.connect(
            self._on_running_item_changed)
        running_lay.addWidget(self.running_list)
        self.split_saved_label = QLabel(objectName="cardHint")
        self.split_saved_label.setWordWrap(True)
        running_lay.addWidget(self.split_saved_label)
        self._update_split_saved_label()
        row = QHBoxLayout()
        refresh_btn = QPushButton(self.t("running_refresh"))
        refresh_btn.clicked.connect(self.refresh_running_apps)
        add_running_btn = QPushButton(self.t("running_add"),
                                      objectName="primary")
        add_running_btn.clicked.connect(self.add_running_app)
        row.addWidget(refresh_btn)
        row.addWidget(add_running_btn)
        row.addStretch(1)
        running_lay.addLayout(row)
        lay.addWidget(running)
        helpers_card, _hl = _card(self.t("helpers_direct_title"),
                                  self.t("helpers_direct_hint"), "kill")
        lay.addWidget(helpers_card)
        summary, summary_lay = _card(self.t("routing_summary"),
                                     self.t("output_summary"), "route")
        self.routing_summary_label = QLabel(objectName="cardValue")
        self.routing_summary_label.setWordWrap(True)
        self.routing_summary_label.setLayoutDirection(
            Qt.LayoutDirection.LeftToRight)
        summary_lay.addWidget(self.routing_summary_label)
        lay.addWidget(summary)
        lay.addStretch(1)
        return page

    def _ensure_bypass_routing(self):
        """Selecting a direct-bypass app while routing is "all"
        silently did nothing at connect time (3.2.7): switch to
        bypass mode so the selection is actually applied."""
        s = self.store.settings
        if s.routing_mode == "all":
            s.routing_mode = "bypass"
            segment = getattr(self, "routing_segment", None)
            if segment is not None:
                for value, btn in segment.buttons.items():
                    btn.setChecked(value == "bypass")
            self.log.add("routing_mode=all -> bypass "
                         "(direct-bypass app selected)")

    def _update_split_saved_label(self):
        label = getattr(self, "split_saved_label", None)
        if label is not None:
            label.setText(self.t("split_saved").format(
                count=len(self.store.settings.bypass_apps)))

    def _sync_running_checks(self):
        lst = getattr(self, "running_list", None)
        if lst is None:
            return
        selected = {a.lower()
                    for a in self.store.settings.bypass_apps}
        self._running_refreshing = True
        try:
            for i in range(lst.count()):
                item = lst.item(i)
                item.setCheckState(
                    Qt.CheckState.Checked
                    if item.text().lower() in selected
                    else Qt.CheckState.Unchecked)
        finally:
            self._running_refreshing = False
        self._update_split_saved_label()

    def _refresh_apps_list(self):
        lst = getattr(self, "apps_list", None)
        if lst is not None:
            lst.clear()
            lst.addItems(self.store.settings.bypass_apps)

    def refresh_running_apps(self):
        helpers = {h.lower() for h in output_mod.HELPER_PROCESSES}
        names = [n for n in system.running_process_names()
                 if n.lower() not in helpers]
        selected = {a.lower()
                    for a in self.store.settings.bypass_apps}
        # Saved selections stay visible/checkable even when the app
        # is not running right now, so persistence is obvious.
        for name in self.store.settings.bypass_apps:
            if name.lower() not in {n.lower() for n in names}:
                names.append(name)
        names.sort(key=str.lower)
        self._running_refreshing = True
        try:
            self.running_list.clear()
            for name in names:
                item = QListWidgetItem(name)
                item.setFlags(item.flags()
                              | Qt.ItemFlag.ItemIsUserCheckable)
                item.setCheckState(
                    Qt.CheckState.Checked
                    if name.lower() in selected
                    else Qt.CheckState.Unchecked)
                self.running_list.addItem(item)
        finally:
            self._running_refreshing = False
        self._update_split_saved_label()
        self.log.add(f"running apps listed: {len(names)}")
        return names

    def _on_running_item_changed(self, item):
        """Checking an app saves it immediately (3.2.7): selection
        alone used to save nothing until a separate add button, and
        the rebuild after adding hid whether it had saved."""
        if getattr(self, "_running_refreshing", False):
            return
        try:
            value = routing.normalize_process(item.text())
        except ValueError:
            return
        apps = self.store.settings.bypass_apps
        if item.checkState() == Qt.CheckState.Checked:
            routing.add_unique(apps, value)
            self._ensure_bypass_routing()
            note = f"bypass_apps += {value} (checked)"
        else:
            for existing in list(apps):
                if existing.lower() == value.lower():
                    apps.remove(existing)
            note = f"bypass_apps -= {value} (unchecked)"
        self.save_settings_verified(note)
        self._refresh_apps_list()
        self._update_split_saved_label()
        self.refresh_connect_tiles()

    def add_running_app(self):
        item = self.running_list.currentItem()
        if item is None:
            return
        if item.checkState() != Qt.CheckState.Checked:
            item.setCheckState(Qt.CheckState.Checked)  # saves via handler
        else:
            self._on_running_item_changed(item)

    # ---------- activity page ----------
    def _page_activity(self) -> QWidget:
        page, lay = self._scroll_page("activity_title")
        summary, summary_lay = _card(self.t("summary_title"), "", "activity")
        self.summary_labels: dict[str, QLabel] = {}
        grid = QGridLayout()
        for i, key in enumerate(("sum_engine", "sum_exit", "sum_ping",
                                 "sum_traffic", "sum_time", "sum_duration",
                                 "sum_attempts", "sum_error")):
            grid.addWidget(QLabel(self.t(key), objectName="muted"), i, 0)
            value = QLabel("—", objectName="cardTitle")
            value.setWordWrap(True)
            self.summary_labels[key] = value
            grid.addWidget(value, i, 1)
        summary_lay.addLayout(grid)
        self.last_session_label = QLabel(objectName="cardHint")
        self.last_session_label.setWordWrap(True)
        summary_lay.addWidget(self.last_session_label)
        lay.addWidget(summary)
        log_card, log_lay = _card(self.t("log_title"))
        self.log_view = QPlainTextEdit()
        self.log_view.setReadOnly(True)
        self.log_view.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        self.log_view.setMinimumHeight(260)
        log_lay.addWidget(self.log_view)
        row = QHBoxLayout()
        clear_btn = QPushButton(self.t("log_clear"))
        clear_btn.clicked.connect(lambda: self.log_view.clear())
        copy_btn = QPushButton(self.t("log_copy"))
        copy_btn.clicked.connect(
            lambda: QApplication.clipboard().setText(
                system.redact(self.log.text())))
        file_btn = QPushButton(self.t("log_open_file"))
        file_btn.clicked.connect(
            lambda: QDesktopServices.openUrl(QUrl.fromLocalFile(str(paths.log_file()))))
        row.addWidget(clear_btn)
        row.addWidget(copy_btn)
        row.addWidget(file_btn)
        row.addStretch(1)
        log_lay.addLayout(row)
        lay.addWidget(log_card)
        lay.addStretch(1)
        return page

    # ---------- settings page ----------
    def _setting_row(self, lay: QVBoxLayout, label_key: str, widget: QWidget):
        row = QHBoxLayout()
        row.addWidget(QLabel(self.t(label_key), objectName="cardTitle"))
        row.addStretch(1)
        if isinstance(widget, (QComboBox, QSpinBox)):
            widget.setMinimumWidth(170)
            widget.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        row.addWidget(widget)
        lay.addLayout(row)

    def _page_settings(self) -> QWidget:
        s = self.store.settings
        page, lay = self._scroll_page("settings_title")
        general, general_lay = _card(self.t("general_title"), "", "settings")
        self.auto_toggle = Toggle(self, "auto_connect")
        self._setting_row(general_lay, "auto_connect", self.auto_toggle)
        self.start_toggle = Toggle(self, "start_with_windows")
        self.start_toggle.toggled.connect(self._on_start_toggle)
        self._setting_row(general_lay, "start_windows", self.start_toggle)
        self.check_updates_toggle = Toggle(self, "check_updates_on_start")
        self._setting_row(general_lay, "check_updates",
                          self.check_updates_toggle)
        self.close_combo = QComboBox()
        for value, key in (("tray", "close_tray"), ("quit", "close_quit"),
                           ("ask", "close_ask")):
            self.close_combo.addItem(self.t(key), value)
        self.close_combo.setCurrentIndex(
            max(self.close_combo.findData(s.close_behavior), 0))
        self.close_combo.currentIndexChanged.connect(
            lambda: self._set_setting("close_behavior",
                                      self.close_combo.currentData()))
        self._setting_row(general_lay, "close_behavior", self.close_combo)
        self.carrier_combo = QComboBox()
        for value, label in (("auto", "خودکار / Auto"),
                             ("mci", "همراه اول / MCI"),
                             ("irancell", "ایرانسل / Irancell")):
            self.carrier_combo.addItem(label, value)
        self.carrier_combo.setCurrentIndex(max(
            self.carrier_combo.findData(
                getattr(s, "carrier_profile", "auto")), 0))
        self.carrier_combo.currentIndexChanged.connect(
            lambda: self._set_setting(
                "carrier_profile", self.carrier_combo.currentData()))
        self._setting_row(general_lay, "page_tools", self.carrier_combo)
        self.reconnect_toggle = Toggle(self, "reconnect_on_internet")
        self._setting_row(general_lay, "auto_connect",
                          self.reconnect_toggle)
        self.guide_toggle = Toggle(self, "guide_enabled")
        self._setting_row(general_lay, "guide_title", self.guide_toggle)
        lay.addWidget(general)

        net, net_lay = _card(self.t("dns_title"), "", "globe")
        self.dns_combo = QComboBox()
        for value, key in (("tunnel", "dns_tunnel"),
                           ("cloudflare", "dns_cloudflare"),
                           ("google", "dns_google"), ("system", "dns_system")):
            self.dns_combo.addItem(self.t(key), value)
        self.dns_combo.setCurrentIndex(max(self.dns_combo.findData(s.dns), 0))
        self.dns_combo.currentIndexChanged.connect(
            lambda: self._set_setting("dns", self.dns_combo.currentData()))
        self._setting_row(net_lay, "dns_title", self.dns_combo)
        self.port_spin = QSpinBox()
        self.port_spin.setRange(1024, 65535)
        self.port_spin.setValue(s.proxy_port)
        self.port_spin.valueChanged.connect(
            lambda v: self._set_setting("proxy_port", int(v)))
        self._setting_row(net_lay, "proxy_port", self.port_spin)
        lay.addWidget(net)

        filters, filters_lay = _card(self.t("tun_filters"), "", "kill")
        self.ipv6_toggle = Toggle(self, "tun_filter_ipv6")
        self._setting_row(filters_lay, "filter_ipv6", self.ipv6_toggle)
        self.webrtc_toggle = Toggle(self, "tun_filter_webrtc")
        self._setting_row(filters_lay, "filter_webrtc", self.webrtc_toggle)
        self.quic_toggle = Toggle(self, "tun_filter_quic")
        self._setting_row(filters_lay, "filter_quic", self.quic_toggle)
        self.mtu_spin = QSpinBox()
        self.mtu_spin.setRange(1200, 1500)
        self.mtu_spin.setSingleStep(20)
        self.mtu_spin.setValue(s.tun_mtu)
        self.mtu_spin.valueChanged.connect(
            lambda v: self._set_setting("tun_mtu", int(v)))
        self._setting_row(filters_lay, "tun_mtu", self.mtu_spin)
        self.stack_combo = QComboBox()
        for value in ("mixed", "gvisor", "system"):
            self.stack_combo.addItem(value, value)
        self.stack_combo.setCurrentIndex(
            max(self.stack_combo.findData(s.tun_stack), 0))
        self.stack_combo.currentIndexChanged.connect(
            lambda: self._set_setting("tun_stack",
                                      self.stack_combo.currentData()))
        self._setting_row(filters_lay, "tun_stack", self.stack_combo)
        lay.addWidget(filters)

        engine_card, engine_lay = _premium_card(
            self.t("engine_settings_title"),
            self.t("engine_settings_hint"), "settings")
        self.engine_settings_combo = QComboBox()
        for engine in ENGINES:
            self.engine_settings_combo.addItem(
                engine.label_fa if self.lang == "fa" else engine.label_en,
                engine.key)
        self.engine_settings_combo.setCurrentIndex(max(
            self.engine_settings_combo.findData(s.engine), 0))
        self.engine_settings_combo.currentIndexChanged.connect(
            self._refresh_engine_settings)
        engine_lay.addLayout(_choice_grid(self.engine_settings_combo, 4))
        engine_lay.addWidget(self.engine_settings_combo)
        status_panel = QFrame(objectName="innerPanel")
        status_lay = QHBoxLayout(status_panel)
        status_lay.setContentsMargins(16, 12, 16, 12)
        status_lay.setSpacing(9)
        dot = QLabel("●", objectName="chip")
        status_lay.addWidget(dot)
        self.engine_status_label = QLabel(objectName="premiumHint")
        self.engine_status_label.setWordWrap(True)
        status_lay.addWidget(self.engine_status_label, 1)
        engine_lay.addWidget(status_panel)
        self.engine_fields_lay = QVBoxLayout()
        self.engine_fields_lay.setSpacing(10)
        engine_lay.addLayout(self.engine_fields_lay)
        lay.addWidget(engine_card)
        self._refresh_engine_settings()

        sni_card, sni_lay = _premium_card(
            self.t("sni_scanner_title"), self.t("sni_scanner_hint"),
            "search")
        self.sni_scan_btn = _raised(QPushButton(
            self.t("sni_scanner_run"), objectName="magicPrimary"))
        self.sni_scan_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self.sni_scan_btn.setMinimumHeight(48)
        self.sni_scan_btn.clicked.connect(self.run_sni_scan)
        sni_lay.addWidget(self.sni_scan_btn)
        results_panel = QFrame(objectName="innerPanel")
        results_lay = QVBoxLayout(results_panel)
        results_lay.setContentsMargins(16, 12, 16, 12)
        self.sni_results = QLabel(
            "بهترین SNIها بعد اسکن اینجا میان و خودکار اولویت "
            "Direct / PoW / Clean IP می‌شن."
            if self.lang == "fa" else
            "Best SNIs appear here after a scan and automatically "
            "become Direct / PoW / Clean IP priority.",
            objectName="premiumHint")
        self.sni_results.setWordWrap(True)
        self.sni_results.setLayoutDirection(
            Qt.LayoutDirection.LeftToRight)
        results_lay.addWidget(self.sni_results)
        sni_lay.addWidget(results_panel)
        lay.addWidget(sni_card)

        backup, backup_lay = _card(self.t("backup_title"), "", "backup")
        row = QHBoxLayout()
        export_btn = QPushButton(self.t("backup_export"), objectName="primary")
        export_btn.clicked.connect(self.export_backup)
        import_btn = QPushButton(self.t("backup_import"))
        import_btn.clicked.connect(self.import_backup)
        row.addWidget(export_btn)
        row.addWidget(import_btn)
        row.addStretch(1)
        backup_lay.addLayout(row)
        lay.addWidget(backup)

        appearance, appearance_lay = _card(self.t("appearance"), "", "moon")
        theme_btn = QPushButton(self.t("theme_toggle"))
        theme_btn.clicked.connect(self.toggle_theme)
        lang_btn = QPushButton(self.t("lang_toggle"))
        lang_btn.clicked.connect(self.toggle_language)
        data_btn = QPushButton(self.t("data_folder"))
        data_btn.setIcon(icons.icon("folder", 18))
        data_btn.clicked.connect(self.open_data_folder)
        row2 = QHBoxLayout()
        row2.addWidget(theme_btn)
        row2.addWidget(lang_btn)
        row2.addWidget(data_btn)
        row2.addStretch(1)
        appearance_lay.addLayout(row2)
        lay.addWidget(appearance)
        lay.addStretch(1)
        return page

    def _refresh_engine_settings(self):
        """Editable per-engine fields backed by the engine's own store.

        Only fields the coordinators actually read are editable:
        auto fast-ping/race window, tor batching,
        geph exit. The rest show their stored status honestly.
        """
        if not hasattr(self, "engine_fields_lay"):
            return
        while self.engine_fields_lay.count():
            item = self.engine_fields_lay.takeAt(0)
            if item.widget() is not None:
                item.widget().hide()  # no ghost frame over new fields
                item.widget().deleteLater()
            elif item.layout() is not None:
                while item.layout().count():
                    sub = item.layout().takeAt(0)
                    if sub.widget() is not None:
                        sub.widget().hide()
                        sub.widget().deleteLater()
        key = self.engine_settings_combo.currentData()
        store = EngineStore(key)
        status = store.status
        self.engine_status_label.setText(
            f"{self.t('engine_status_label')}: {status.phase}"
            + (f" · {status.detail}" if status.detail else "")
            + (f" · {status.exit_country} {status.exit_ip}"
               if status.exit_ip else "")
            + (f" · {status.last_error}" if status.last_error else ""))

        fa_labels = {
            "fast_ping_ms": ("مهلت پینگ سریع", "میلی‌ثانیه"),
            "race_window_s": ("پنجره مسابقه موتورها", "ثانیه"),
            "batch_size": ("اندازه هر دسته پل", ""),
            "max_batches": ("حداکثر دسته پل", ""),
            "probe_limit": ("سقف تست کانفیگ‌ها", ""),
            "fallback_attempts": ("تلاش جایگزین", ""),
            "config_link": ("لینک کانفیگ خودت", "VLESS / VMess / Trojan"),
            "subscription_url": ("لینک اشتراک", ""),
            "operator": ("اپراتور", ""),
            "scan_mode": ("حالت اسکن", ""),
            "sni_priority": ("اولویت SNI", "با کاما جدا کن"),
            "servers": ("سرورهای DNS", "با کاما جدا کن"),
            "domains": ("دامنه‌های بازی", "با کاما جدا کن"),
            "exit": ("کشور خروجی", ""),
        }
        en_labels = {
            "fast_ping_ms": ("Fast-ping deadline", "ms"),
            "race_window_s": ("Engine race window", "seconds"),
            "batch_size": ("Bridge batch size", ""),
            "max_batches": ("Max bridge batches", ""),
            "probe_limit": ("Config probe limit", ""),
            "fallback_attempts": ("Fallback attempts", ""),
            "config_link": ("Your config link", "VLESS / VMess / Trojan"),
            "subscription_url": ("Subscription URL", ""),
            "operator": ("Operator", ""),
            "scan_mode": ("Scan mode", ""),
            "sni_priority": ("SNI priority", "comma separated"),
            "servers": ("DNS servers", "comma separated"),
            "domains": ("Game domains", "comma separated"),
            "exit": ("Exit country", ""),
        }

        def field_frame(label, hint=""):
            frame = QFrame(objectName="fieldRow")
            lay = QHBoxLayout(frame)
            lay.setContentsMargins(16, 12, 16, 12)
            lay.setSpacing(12)
            col = QVBoxLayout()
            col.setSpacing(1)
            col.addWidget(QLabel(label, objectName="fieldLabel"))
            if hint:
                col.addWidget(QLabel(hint, objectName="fieldHint"))
            lay.addLayout(col, 1)
            self.engine_fields_lay.addWidget(frame)
            return lay

        def names(label):
            table = fa_labels if self.lang == "fa" else en_labels
            return table.get(label, (label, ""))

        def spin_row(label, value, lo, hi, field):
            title, hint = names(label)
            lay = field_frame(title, hint)
            spin = QSpinBox(objectName="premiumInput")
            spin.setRange(lo, hi)
            spin.setValue(int(value))
            spin.setFixedWidth(130)
            spin.setAlignment(Qt.AlignmentFlag.AlignCenter)
            spin.setButtonSymbols(QSpinBox.ButtonSymbols.NoButtons)
            spin.valueChanged.connect(
                lambda v, f=field: self._save_engine_setting(key, f, int(v)))
            lay.addWidget(spin)
            return spin

        def combo_row(label, options, value, field):
            title, hint = names(label)
            lay = field_frame(title, hint)
            combo = QComboBox(objectName="premiumInput")
            for opt_value, opt_label in options:
                combo.addItem(opt_label, opt_value)
            combo.setCurrentIndex(max(combo.findData(value), 0))
            combo.setMinimumWidth(170)
            combo.currentIndexChanged.connect(
                lambda _i, c=combo, f=field:
                self._save_engine_setting(key, f, c.currentData()))
            lay.addWidget(combo)
            return combo

        def text_row(label, value, field, secret=False):
            title, hint = names(label)
            lay = field_frame(title, hint)
            edit = QLineEdit(str(value or ""), objectName="premiumInput")
            edit.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
            edit.setMinimumWidth(300)
            if secret:
                edit.setEchoMode(QLineEdit.EchoMode.Password)
            edit.editingFinished.connect(
                lambda e=edit, f=field:
                self._save_engine_setting(key, f, e.text().strip()))
            lay.addWidget(edit, 1)
            return edit

        def check_row(label, value, field):
            btn = QPushButton(label, objectName="wizardCheck")
            btn.setCheckable(True)
            btn.setChecked(bool(value))
            btn.setMinimumHeight(50)
            btn.setCursor(Qt.CursorShape.PointingHandCursor)
            btn.setText(("✓ " if value else "○ ") + label)
            btn.toggled.connect(
                lambda on, b=btn, f=field, lab=label: (
                    b.setText(("✓ " if on else "○ ") + lab),
                    self._save_engine_setting(key, f, bool(on))))
            self.engine_fields_lay.addWidget(btn)
            return btn

        cfg = store.settings
        fa = self.lang == "fa"
        if key == "xray":
            hint = QLabel(
                "خالی بذاری خودکار از لیست کانفیگ زنده پیدا می‌کنه؛ "
                "یا لینک VLESS/VMess/Trojan خودت / لینک اشتراک رو بده."
                if fa else
                "Empty = auto alive-config list; or paste your own "
                "VLESS/VMess/Trojan link / subscription URL.",
                objectName="cardHint")
            hint.setWordWrap(True)
            self.engine_fields_lay.addWidget(hint)
            text_row("config_link", cfg.get("config_link", ""),
                     "config_link", secret=True)
            text_row("subscription_url", cfg.get("subscription_url", ""),
                     "subscription_url", secret=True)
            combo_row("operator",
                      [("auto", "خودکار" if fa else "Auto"),
                       ("mci", "همراه اول" if fa else "MCI"),
                       ("irancell", "ایرانسل" if fa else "Irancell")],
                      cfg.get("operator") or "auto", "operator")
            spin_row("probe_limit", cfg.get("probe_limit", 60), 5, 200,
                     "probe_limit")
            spin_row("fallback_attempts",
                     cfg.get("fallback_attempts", 6), 1, 20,
                     "fallback_attempts")
            check_row("Mux", cfg.get("mux", False), "mux")
        elif key in ("direct", "clean_ip", "pow"):
            combo_row("scan_mode",
                      [("fast", "سریع" if fa else "Fast"),
                       ("balanced", "متعادل" if fa else "Balanced"),
                       ("deep", "عمیق" if fa else "Deep")],
                      cfg.get("scan_mode") or "balanced", "scan_mode")
            sni = cfg.get("sni_priority") or []
            text_row("sni_priority",
                     ", ".join(sni) if isinstance(sni, list) else sni,
                     "sni_priority_text")
        elif key == "gamedns":
            servers = cfg.get("servers") or []
            text_row("servers",
                     ", ".join(servers) if isinstance(servers, list)
                     else servers, "servers_text")
            domains = cfg.get("domains") or []
            text_row("domains",
                     ", ".join(domains) if isinstance(domains, list)
                     else domains, "domains_text")
        elif key == "auto":
            spin_row("fast_ping_ms", cfg.get("fast_ping_ms", 1800),
                     200, 10000, "fast_ping_ms")
            spin_row("race_window_s", cfg.get("race_window_s", 25),
                     5, 120, "race_window_s")
        elif key == "tor":
            spin_row("batch_size", cfg.get("batch_size", 8), 1, 32,
                     "batch_size")
            spin_row("max_batches", cfg.get("max_batches", 3), 1, 10,
                     "max_batches")
        elif key == "geph":
            combo_row("exit",
                      [(code, fa if self.lang == "fa" else en)
                       for code, fa, en in COUNTRIES],
                      cfg.get("exit") or "auto", "exit")
        # Deep per-engine fields (UAC parity): every remaining stored
        # setting is editable with the same premium rows; coordinators
        # read these exact keys.
        shown = {"config_link", "subscription_url", "operator",
                 "probe_limit", "fallback_attempts", "mux", "scan_mode",
                 "sni_priority", "servers", "domains", "fast_ping_ms",
                 "race_window_s", "batch_size", "max_batches", "exit",
                 "profiles", "bookmarks", "verified_configs",
                 "gene_strategies", "countries", "strategies"}
        for field, value in cfg.items():
            if field in shown:
                continue
            if isinstance(value, bool):
                check_row(field, value, field)
            elif isinstance(value, int):
                spin_row(field, value, 0, 65535, field)
            elif isinstance(value, list):
                text_row(field, ", ".join(str(x) for x in value),
                         field + "_text")
            elif isinstance(value, dict):
                continue
            else:
                text_row(field, str(value or ""), field)

    def run_sni_scan(self):
        """Real TLS SNI scan; best SNIs saved as Direct/PoW priority."""
        if getattr(self, "_sni_scanning", False):
            return
        self._sni_scanning = True
        self.sni_scan_btn.setEnabled(False)
        self.sni_results.setText(self.t("sni_scanner_running"))

        def worker():
            try:
                results = scan.scan_snis(
                    progress=lambda m: self.log.add(m))
                lines = [f"{r.sni}: "
                         + (f"{r.ms:.0f}ms via {r.peer}"
                            if r.ms is not None else "no handshake")
                         for r in results]
                best = [r.sni for r in results
                        if r.ms is not None][:4]
                if best:
                    for engine_key in ("direct", "pow", "clean_ip"):
                        store = EngineStore(engine_key)
                        store.settings["sni_priority"] = best
                        store.save()
                text = "\n".join(lines)
            except Exception as exc:
                text = f"SNI scan failed: {exc}"
            QTimer.singleShot(0, lambda: self._sni_scan_done(text))

        threading.Thread(target=worker, daemon=True,
                         name="tipfree-sni-scan").start()

    def _sni_scan_done(self, text: str):
        self._sni_scanning = False
        if hasattr(self, "sni_scan_btn"):
            self.sni_scan_btn.setEnabled(True)
        if hasattr(self, "sni_results"):
            self.sni_results.setText(text)
        self.refresh_activity()

    def _save_engine_setting(self, key: str, field: str, value):
        store = EngineStore(key)
        if field == "exit" and value == "auto":
            value = ""
        if field.endswith("_text"):
            value = [part.strip() for part in str(value).split(",")
                     if part.strip()]
            field = field[:-5]
        store.settings[field] = value
        store.save()
        shown = "***" if field in ("config_link",
                                   "subscription_url") else value
        self.log.add(f"engine setting {key}.{field}={shown}")
        self.refresh_activity()

    # ---------- advanced tools page ----------
    def _tools_result(self, label, text):
        QTimer.singleShot(0, lambda: label.setText(text))

    def _page_tools(self) -> QWidget:
        page, lay = self._scroll_page("tools_title", "tools_hint")
        fa = self.lang == "fa"

        def result_label(text):
            lab = QLabel(text, objectName="premiumHint")
            lab.setWordWrap(True)
            lab.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
            panel = QFrame(objectName="innerPanel")
            pl = QVBoxLayout(panel)
            pl.setContentsMargins(16, 12, 16, 12)
            pl.addWidget(lab)
            return panel, lab

        def primary(text):
            btn = _raised(QPushButton(text, objectName="magicPrimary"))
            btn.setCursor(Qt.CursorShape.PointingHandCursor)
            btn.setMinimumHeight(46)
            return btn

        # Public IP / operator / ASN card
        card, cl = _premium_card(self.t("public_ip_title"),
                                 "IP · ASN · operator · city · timezone",
                                 "globe")
        panel, self.public_ip_label = result_label(
            "—" )
        btn = primary("بررسی آی‌پی عمومی" if fa else "Check public IP")
        btn.clicked.connect(self._run_public_ip)
        cl.addWidget(btn); cl.addWidget(panel); lay.addWidget(card)

        # SNI Maker / Finder / Lab + ECH
        card, cl = _premium_card(self.t("sni_lab_title"),
                                 "Maker · Finder · Lab · ECH keys", "globe")
        self.sni_source_edit = QLineEdit(objectName="premiumInput")
        self.sni_source_edit.setPlaceholderText(
            "SNI list / domains, comma separated")
        self.sni_source_edit.setLayoutDirection(
            Qt.LayoutDirection.LeftToRight)
        cl.addWidget(self.sni_source_edit)
        row = QHBoxLayout()
        for text, fn in (("SNI Maker", self._run_sni_maker),
                         ("SNI Finder", self._run_sni_finder),
                         ("SNI Lab + ECH", self._run_sni_lab)):
            b = primary(text); b.clicked.connect(fn); row.addWidget(b)
        cl.addLayout(row)
        panel, self.sni_lab_label = result_label("—")
        cl.addWidget(panel); lay.addWidget(card)

        # Gene Lab
        card, cl = _premium_card(self.t("gene_title"),
                                 "strategies.json · safe ClientHello ops",
                                 "settings")
        self.gene_edit = QPlainTextEdit()
        self.gene_edit.setPlaceholderText('{"strategies": [...]}')
        self.gene_edit.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        self.gene_edit.setMinimumHeight(80)
        cl.addWidget(self.gene_edit)
        btn = primary("وارد کردن و اعتبارسنجی" if fa
                      else "Import & validate")
        btn.clicked.connect(self._run_gene_import)
        cl.addWidget(btn)
        panel, self.gene_label = result_label("—")
        cl.addWidget(panel); lay.addWidget(card)

        # Xray profiles / bookmarks / verified
        card, cl = _premium_card(self.t("xray_profiles_title"),
                                 "profiles · bookmarks · verified country · "
                                 "SNI spoof / ECH / Reality", "globe")
        self.xray_profile_edit = QLineEdit(objectName="premiumInput")
        self.xray_profile_edit.setEchoMode(QLineEdit.EchoMode.Password)
        self.xray_profile_edit.setPlaceholderText(
            "vless://… / vmess://… / trojan://…")
        self.xray_profile_edit.setLayoutDirection(
            Qt.LayoutDirection.LeftToRight)
        cl.addWidget(self.xray_profile_edit)
        row = QHBoxLayout()
        for text, fn in (
                ("افزودن پروفایل" if fa else "Add profile",
                 self._xray_profile_add),
                ("بوک‌مارک" if fa else "Bookmark",
                 lambda: self._xray_profile_mark("bookmarks")),
                ("تأییدشده کشوری" if fa else "Verified country",
                 lambda: self._xray_profile_mark("verified_configs"))):
            b = primary(text); b.clicked.connect(fn); row.addWidget(b)
        cl.addLayout(row)
        panel, self.xray_profiles_label = result_label(
            self._xray_profiles_summary())
        cl.addWidget(panel); lay.addWidget(card)

        # Gateway / PS5 / devices
        card, cl = _premium_card(self.t("gateway_tools_title"),
                                 "ARP gateway · PS5 HTTP · SOCKS5 LAN · "
                                 "live devices", "gateway")
        self.gateway_mode_combo = QComboBox(objectName="premiumInput")
        for value, label in (("explicit", "Explicit proxy"),
                             ("arp", "ARP auto gateway"),
                             ("ps5", "PS5 (HTTP)"),
                             ("socks5", "SOCKS5 LAN")):
            self.gateway_mode_combo.addItem(label, value)
        mode = getattr(self.store.settings, "gateway_mode", "explicit")
        self.gateway_mode_combo.setCurrentIndex(
            max(self.gateway_mode_combo.findData(mode), 0))
        self.gateway_mode_combo.currentIndexChanged.connect(
            lambda: self._set_setting(
                "gateway_mode", self.gateway_mode_combo.currentData()))
        cl.addLayout(_choice_grid(self.gateway_mode_combo, 4))
        cl.addWidget(self.gateway_mode_combo)
        btn = primary("بررسی دستگاه‌های شبکه" if fa
                      else "Scan LAN devices")
        btn.clicked.connect(self._run_gateway_devices)
        cl.addWidget(btn)
        panel, self.gateway_tools_label = result_label("—")
        cl.addWidget(panel); lay.addWidget(card)

        # Step-by-step guide / coach
        card, cl = _premium_card(self.t("guide_title"), "", "support")
        try:
            from . import advanced
            steps = advanced.GUIDE_STEPS.get(
                self.lang, advanced.GUIDE_STEPS.get("fa", []))
        except Exception:
            steps = []
        for i, step in enumerate(steps, 1):
            title = step.get("title", "") if isinstance(step, dict) else str(step)
            body = step.get("body", "") if isinstance(step, dict) else ""
            lab = QLabel(f"{i}. {title}" + (f" — {body}" if body else ""),
                         objectName="premiumHint")
            lab.setWordWrap(True)
            cl.addWidget(lab)
        btn = primary("بازنشانی راهنما" if fa else "Reset guide")
        btn.clicked.connect(self._reset_guide)
        cl.addWidget(btn); lay.addWidget(card)
        lay.addStretch(1)
        return page

    def _run_public_ip(self):
        def work():
            try:
                from . import advanced
                info = advanced.fetch_public_ip()
                carrier = advanced.operator_from_asn(
                    info.get("org", ""), info.get("asn", ""))
                text = (f"{info.get('ip','')} · {info.get('country','')} "
                        f"{info.get('city','')} · ASN {info.get('asn','')} "
                        f"{info.get('org','')} · {carrier} · "
                        f"{info.get('timezone','')}")
                if carrier in ("mci", "irancell"):
                    self.store.settings.carrier_profile = carrier
                    QTimer.singleShot(0, lambda: self.save_settings(
                        "carrier detected"))
            except Exception as exc:
                text = f"public IP failed: {exc}"
            self._tools_result(self.public_ip_label, text)
        threading.Thread(target=work, daemon=True,
                         name="tipfree-public-ip").start()

    def _sni_candidates(self):
        raw = self.sni_source_edit.text().strip()
        if raw:
            try:
                from . import advanced
                return advanced.decode_sni_source(raw)
            except Exception:
                return [p.strip() for p in raw.replace("\n", ",").split(",")
                        if p.strip()]
        store = EngineStore("pow")
        return list(store.settings.get("sni_priority")
                    or ["chatgpt.com", "chess.com"])

    def _sni_tester(self, sni):
        return scan.tls_probe(sni, sni, 2.5)

    def _run_sni_maker(self):
        def work():
            try:
                from . import advanced
                healthy = advanced.sni_maker(
                    self._sni_candidates(), self._sni_tester)
                names = [h.get("sni", h) if isinstance(h, dict) else h
                         for h in healthy]
                for key in ("direct", "pow", "clean_ip"):
                    st = EngineStore(key)
                    if names:
                        st.settings["sni_priority"] = names[:4]
                    st.save()
                text = "\n".join(str(h) for h in healthy) or "none healthy"
            except Exception as exc:
                text = f"SNI Maker failed: {exc}"
            self._tools_result(self.sni_lab_label, text)
        threading.Thread(target=work, daemon=True,
                         name="tipfree-sni-maker").start()

    def _run_sni_finder(self):
        def work():
            try:
                from . import advanced
                finder = advanced.SniFinder(
                    carrier=getattr(self.store.settings,
                                    "carrier_profile", "auto"))
                for sni in self._sni_candidates():
                    ms = self._sni_tester(sni)
                    finder.record(sni, ms)
                text = "\n".join(str(r) for r in finder.rank()) \
                    or "none ranked"
            except Exception as exc:
                text = f"SNI Finder failed: {exc}"
            self._tools_result(self.sni_lab_label, text)
        threading.Thread(target=work, daemon=True,
                         name="tipfree-sni-finder").start()

    def _run_sni_lab(self):
        def work():
            lines = []
            try:
                from . import advanced
                for sni in self._sni_candidates()[:8]:
                    lines.append(str(advanced.sni_lab_probe(
                        sni, self._sni_tester)))
                    try:
                        ech = advanced.fetch_ech_config(sni)
                        lines.append(f"ECH {sni}: "
                                     f"{'ok' if ech else 'none'}")
                    except Exception as exc:
                        lines.append(f"ECH {sni}: {exc}")
            except Exception as exc:
                lines.append(f"SNI Lab failed: {exc}")
            self._tools_result(self.sni_lab_label, "\n".join(lines))
        threading.Thread(target=work, daemon=True,
                         name="tipfree-sni-lab").start()

    def _run_gene_import(self):
        try:
            import json as _json
            from . import advanced
            data = _json.loads(self.gene_edit.toPlainText() or "{}")
            pool = advanced.GenePool()
            count = pool.import_strategies(data)
            store = EngineStore("xray")
            store.settings["gene_strategies"] = data
            store.save()
            self.gene_label.setText(f"Gene Lab: {count} strategies imported")
        except Exception as exc:
            self.gene_label.setText(f"Gene Lab failed: {exc}")

    def _xray_profiles_summary(self):
        store = EngineStore("xray")
        profiles = store.settings.get("profiles") or []
        bookmarks = store.settings.get("bookmarks") or []
        verified = store.settings.get("verified_configs") or []
        names = []
        for item in profiles:
            if isinstance(item, dict):
                names.append(str(item.get("name") or item.get("label")
                                 or "profile"))
        return (f"profiles={len(profiles)} bookmarks={len(bookmarks)} "
                f"verified={len(verified)}"
                + ("\n" + "\n".join(names) if names else ""))

    def _xray_profile_add(self):
        uri = self.xray_profile_edit.text().strip()
        if not uri:
            return
        store = EngineStore("xray")
        profiles = list(store.settings.get("profiles") or [])
        try:
            from . import advanced
            profile = advanced.XrayProfileStore(profiles).add(uri)
            profiles = profile if isinstance(profile, list) else profiles
        except Exception:
            from . import xray_links
            link = xray_links.parse_link(uri)
            if link is None:
                self.xray_profiles_label.setText("invalid Xray link")
                return
            profiles.append({"name": link.label, "uri": uri,
                             "protocol": link.protocol})
        store.settings["profiles"] = profiles
        store.save()
        self.xray_profile_edit.clear()
        self.xray_profiles_label.setText(self._xray_profiles_summary())

    def _xray_profile_mark(self, field):
        uri = self.xray_profile_edit.text().strip()
        store = EngineStore("xray")
        items = list(store.settings.get(field) or [])
        if uri and uri not in items:
            items.append(uri)
        store.settings[field] = items
        store.save()
        self.xray_profile_edit.clear()
        self.xray_profiles_label.setText(self._xray_profiles_summary())

    def _run_gateway_devices(self):
        def work():
            try:
                import subprocess
                out = subprocess.run(["arp", "-a"], capture_output=True,
                                     text=True, timeout=8).stdout
                from . import advanced
                lan = gateway_mod.detect_lan()
                devices = advanced.parse_arp_table(out, lan.network)
                plan = gateway_mod.gateway_plan(
                    True, lan,
                    port=int(getattr(self.store.settings,
                                     "gateway_port", 10810)))
                text = (f"mode={getattr(self.store.settings,'gateway_mode','explicit')} "
                        f"listen={plan.get('listen')} port={plan.get('port')} "
                        f"ready={plan.get('ready')}\n"
                        + "\n".join(str(d) for d in devices))
            except Exception as exc:
                text = f"gateway scan failed: {exc}"
            self._tools_result(self.gateway_tools_label, text)
        threading.Thread(target=work, daemon=True,
                         name="tipfree-gateway-devices").start()

    def _reset_guide(self):
        self.store.settings.coach_seen = []
        self.store.settings.guide_enabled = True
        self.save_settings("guide reset")


    # ---------- support page ----------
    def _page_support(self) -> QWidget:
        page, lay = self._scroll_page("support_title")
        update_card, _ = self._update_card()
        # second update card shares status/button refs with connect page;
        # keep the connect-page refs authoritative after rebuild
        lay.addWidget(update_card)
        wizard, wizard_lay = _card(self.t("wizard_title"),
                                   self.t("wizard_hint"), "wizard")
        wizard_btn = QPushButton(self.t("wizard_start"), objectName="primary")
        wizard_btn.clicked.connect(self.open_wizard)
        wizard_lay.addWidget(wizard_btn)
        lay.addWidget(wizard)
        diag, diag_lay = _card(self.t("diag_title"), self.t("diag_hint"), "diag")
        self.diag_view = QPlainTextEdit()
        self.diag_view.setReadOnly(True)
        self.diag_view.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        self.diag_view.setMinimumHeight(170)
        diag_lay.addWidget(self.diag_view)
        ana_btn = QPushButton(self.t("diag_ana"), objectName="primary")
        ana_btn.setAccessibleName("anaReportButton")
        ana_btn.clicked.connect(self.make_ana_report)
        diag_lay.addWidget(ana_btn)
        ana_hint = QLabel(self.t("diag_ana_hint"), objectName="cardHint")
        ana_hint.setWordWrap(True)
        diag_lay.addWidget(ana_hint)
        row = QHBoxLayout()
        run_btn = QPushButton(self.t("diag_run"))
        run_btn.clicked.connect(self.run_diagnostics)
        copy_btn = QPushButton(self.t("diag_copy"))
        copy_btn.clicked.connect(
            lambda: QApplication.clipboard().setText(system.safe_report(
                log_tail=self.log.tail(40),
                session=load_last_session())))
        row.addWidget(run_btn)
        row.addWidget(copy_btn)
        row.addStretch(1)
        diag_lay.addLayout(row)
        lay.addWidget(diag)
        about, about_lay = _card(self.t("about_title"), "", "support")
        body = QLabel(self.t("about_body"), objectName="cardHint")
        body.setWordWrap(True)
        about_lay.addWidget(body)
        about_lay.addWidget(QLabel(
            f"{self.t('version_label')}: {VERSION} · code {VERSION_CODE}",
            objectName="cardTitle"))
        self.install_type_label = QLabel(
            f"{self.t('update_install_type')}: "
            f"{self.t('install_' + install.detect_install_type())}",
            objectName="cardTitle")
        about_lay.addWidget(self.install_type_label)
        lay.addWidget(about)
        lay.addStretch(1)
        return page

    # ---------- behavior ----------
    def show_page(self, page: str):
        self.page = page
        self.stack.setCurrentWidget(self.page_widgets[page])
        muted = theme_mod.tokens(self.store.settings.theme)["muted"]
        for key, btn in self.nav_buttons.items():
            btn.setChecked(key == page)
            btn.setIcon(icons.line_icon(
                PAGE_ICONS[key],
                "#FFFFFF" if key == page else muted, 19))
        if page == "activity":
            self.refresh_activity()

    def save_settings(self, note: str = ""):
        self.store.save()
        if note:
            self.log.add(f"settings saved: {note}")
            self.refresh_activity()

    def save_settings_verified(self, note: str = "") -> bool:
        """Save + read back from disk; report failure honestly.

        Split-tunnel selections go through here so "saved" in the UI
        means the file on disk really carries them after a close /
        reopen (3.2.7), not just the in-memory list.
        """
        try:
            self.store.save()
            reloaded = self.store.reload()
        except Exception as exc:
            self.log.add(f"settings save FAILED ({note}): {exc}",
                         "ERROR")
            QMessageBox.warning(self, self.t("split_save_failed"),
                                str(exc))
            return False
        mine = self.store.settings
        if (list(reloaded.bypass_apps) != list(mine.bypass_apps)
                or reloaded.routing_mode != mine.routing_mode):
            self.log.add(
                f"settings save verify MISMATCH ({note}): "
                f"disk bypass={reloaded.bypass_apps} "
                f"routing={reloaded.routing_mode}", "ERROR")
            QMessageBox.warning(self, self.t("split_save_failed"),
                                note)
            return False
        if note:
            self.log.add(f"settings saved+verified: {note}")
            self.refresh_activity()
        return True

    def _set_setting(self, attr: str, value):
        setattr(self.store.settings, attr, value)
        self.save_settings(f"{attr}={value}")
        self.refresh_connect_tiles()

    def pick_engine(self, key: str):
        get_engine(key)  # raises for forbidden/unknown engines
        if key != self.store.settings.engine and self.state.phase in (
                Phase.CONNECTED, Phase.CONNECTING):
            # Switching engines collects the previous one completely.
            self.disconnect_now("engine switch")
        self.store.settings.engine = key
        self.state.engine = key
        self._refresh_engine_labels()
        self.save_settings(f"engine={key}")
        self.refresh_connect_tiles()

    def _pick_country(self):
        self._set_setting("country", self.country_combo.currentData())

    def _on_start_toggle(self, value: bool):
        ok, detail = system.set_start_with_windows(value)
        self.log.add(f"start_with_windows={value} result={detail}",
                     "INFO" if ok else "WARN")
        if not ok and detail != "not-windows":
            # Registry write failed: the setting must not claim on.
            self.store.settings.start_with_windows = not value
            self.store.save()
            if hasattr(self, "start_toggle"):
                self.start_toggle.blockSignals(True)
                self.start_toggle.setChecked(not value)
                self.start_toggle._refresh()
                self.start_toggle.blockSignals(False)
        self.refresh_activity()

    def toggle_theme(self):
        s = self.store.settings
        s.theme = "light" if s.theme == "dark" else "dark"
        self.save_settings(f"theme={s.theme}")
        self._build_ui()
        self.refresh_all()

    def toggle_language(self):
        s = self.store.settings
        s.language = "en" if s.language == "fa" else "fa"
        self.save_settings(f"language={s.language}")
        self.setWindowTitle(self.t("window_title"))
        self._build_ui()
        self.refresh_all()

    def open_data_folder(self):
        paths.ensure_data_dir()
        QDesktopServices.openUrl(QUrl.fromLocalFile(str(paths.data_dir())))

    def export_backup(self):
        dest, _ = QFileDialog.getSaveFileName(
            self, self.t("backup_export"), "tipfree-windows-backup.json",
            "JSON (*.json)")
        if not dest:
            return
        try:
            self.store.export_backup(Path(dest))
            self.log.add("settings backup exported")
            QMessageBox.information(self, self.t("backup_title"),
                                    self.t("backup_done"))
        except OSError as exc:
            QMessageBox.warning(self, self.t("backup_failed"), str(exc))
        self.refresh_activity()

    def import_backup(self):
        src, _ = QFileDialog.getOpenFileName(
            self, self.t("backup_import"), "", "JSON (*.json)")
        if not src:
            return
        try:
            self.store.import_backup(Path(src))
            self.log.add("settings backup restored")
            self._build_ui()
            self.refresh_all()
            QMessageBox.information(self, self.t("backup_title"),
                                    self.t("backup_done"))
        except (OSError, ValueError) as exc:
            QMessageBox.warning(self, self.t("backup_failed"), str(exc))

    def make_ana_report(self):
        """One tap: build the diagnostic report for Ana, copy it to
        the clipboard AND save it as a .txt file, then show it.
        Secrets/links/keys are masked inside system.ana_report."""
        from dataclasses import asdict
        from .engines import ENGINE_KEYS
        try:
            engine_settings = {}
            for key in ENGINE_KEYS:
                try:
                    engine_settings[key] = EngineStore(key).settings
                except Exception:
                    engine_settings[key] = {}
            report = system.ana_report(
                settings=asdict(self.store.settings),
                engine_settings=engine_settings,
                state={"phase": self.state.phase.value,
                       "engine": self.state.engine,
                       "step": self.state.step,
                       "done_steps": list(self.state.done_steps),
                       "summary": asdict(self.state.summary)},
                session=load_last_session(),
                log_lines=list(self.log.lines))
            QApplication.clipboard().setText(report)
            saved = system.save_ana_report(report)
            self.diag_view.setPlainText(report)
            self.log.add(f"diagnostic report for Ana copied and saved: "
                         f"{saved.name}")
            self.refresh_activity()
            QMessageBox.information(
                self, self.t("diag_ana"),
                f"{self.t('diag_ana_done')}\n{saved}")
            return report
        except Exception as exc:
            self.log.add(f"diagnostic report failed: {exc}", "ERROR")
            QMessageBox.warning(self, self.t("diag_ana_failed"), str(exc))
            return ""

    def run_diagnostics(self):
        report = system.safe_report(log_tail=self.log.tail(20),
                                    session=load_last_session())
        self.diag_view.setPlainText(report)
        self.log.add("diagnostics run")
        self.refresh_activity()
        return report

    def _poll_traffic(self):
        """Live byte totals from sing-box while connected (branch 8)."""
        if self.state.phase is not Phase.CONNECTED:
            return
        getter = getattr(self.adapter, "traffic_totals", None)
        totals = getter() if callable(getter) else None
        if totals is not None:
            self.state.summary.download_bytes = int(totals[0])
            self.state.summary.upload_bytes = int(totals[1])
        self.refresh_all()

    def _persist_session(self):
        if self.state.summary.started_at:
            save_last_session(self.state.summary)

    # connection attempt: real coordinators, honest proof before connected
    def _poll_internet_return(self):
        if not getattr(self.store.settings,
                       "reconnect_on_internet", False):
            return
        if getattr(self, "_manual_stop", False):
            return
        from .state import Phase as _Phase
        # Self-healing reconnect runs as Phase.CONNECTING (begin_connect),
        # so CONNECTING already covers the reconnecting state.
        if self.state.phase in (_Phase.CONNECTED, _Phase.CONNECTING):
            self._was_online = True
            return
        def work():
            import socket
            online = False
            try:
                with socket.create_connection(("1.1.1.1", 443),
                                              timeout=3):
                    online = True
            except OSError:
                online = False
            def apply():
                if online and not self._was_online:
                    self.log.add("internet returned; auto reconnect")
                    self.attempt_connect()
                self._was_online = online
            QTimer.singleShot(0, apply)
        threading.Thread(target=work, daemon=True,
                         name="tipfree-net-watch").start()

    def disconnect_now(self, reason: str = "user"):
        if reason == "user":
            self._manual_stop = True
        """Disconnect engine + restore output (tray, disc, close, quit)."""
        self.adapter.disconnect()
        if getattr(self.adapter, "coordinator", None) is None:
            if self.output is not None:
                self.output.stop()
            else:
                lifecycle.restore_own_output(
                    log=lambda m: self.log.add(m))
        self.state.disconnect()
        self._persist_session()
        self.log.add(f"disconnected ({reason}); output restored")
        self.refresh_all()

    def on_disc(self):
        if self.state.phase in (Phase.CONNECTED, Phase.CONNECTING):
            self.disconnect_now("disc")
        else:
            self.attempt_connect()

    def _elevation_dialog(self, need, note: str = "") -> str:
        """Choice dialog when TUN/Kill Switch need admin (3.1.1).

        Never a raw error, never a silent bypass: restart as
        administrator (real UAC), connect without Kill Switch/TUN
        for this session only with a leak warning, or cancel.
        """
        s = self.store.settings
        dlg = QDialog(self)
        dlg.setWindowTitle(self.t("elev_title"))
        dlg.setMinimumWidth(520)
        lay = QVBoxLayout(dlg)
        lay.setContentsMargins(20, 18, 20, 18)
        lay.setSpacing(12)
        title = QLabel(self.t("elev_title"), objectName="cardTitle")
        lay.addWidget(title)
        body = QLabel(self.t("elev_body_both" if need.kill_switch
                             else "elev_body_tun"),
                      objectName="cardHint")
        body.setWordWrap(True)
        lay.addWidget(body)
        if note:
            note_lab = QLabel(note, objectName="cardHint")
            note_lab.setWordWrap(True)
            lay.addWidget(note_lab)
        warn = QLabel(self.t("elev_leak_warn"), objectName="cardHint")
        warn.setWordWrap(True)
        lay.addWidget(warn)
        choice = {"value": elevation.CHOICE_CANCEL}

        def pick(value):
            choice["value"] = value
            dlg.accept()

        admin_btn = QPushButton(self.t("elev_admin"),
                                objectName="primary")
        admin_btn.clicked.connect(
            lambda: pick(elevation.CHOICE_ADMIN))
        lay.addWidget(admin_btn)
        without_btn = QPushButton(
            self.t("elev_without_ks" if need.kill_switch
                   else "elev_without_tun"))
        without_btn.clicked.connect(
            lambda: pick(elevation.CHOICE_WITHOUT))
        lay.addWidget(without_btn)
        cancel_btn = QPushButton(self.t("elev_cancel"))
        cancel_btn.clicked.connect(
            lambda: pick(elevation.CHOICE_CANCEL))
        lay.addWidget(cancel_btn)
        self._elevation_dlg = dlg  # render QA grabs the real dialog
        dlg.exec()
        return choice["value"]

    def attempt_connect(self, instant: bool = False,
                        _session_mode: str | None = None,
                        _session_kill: bool | None = None):
        self._manual_stop = False
        s = self.store.settings
        mode = _session_mode or s.connection_mode
        kill = s.kill_switch if _session_kill is None else _session_kill
        if _session_mode is None:
            # Elevation gate BEFORE any engine/output starts: TUN and
            # the WFP Kill Switch need admin; proxy/local do not.
            need = elevation.needs_elevation(
                mode, kill, is_admin=bool(self._admin_check()),
                platform=self._platform)
            if need.required:
                note = ""
                while True:
                    choice = self._elevation_dialog(need, note)
                    if choice == elevation.CHOICE_CANCEL:
                        self.log.add("connect cancelled at elevation "
                                     "dialog; nothing started")
                        self.refresh_all()
                        return
                    if choice == elevation.CHOICE_WITHOUT:
                        fb_mode, fb_kill = elevation.session_fallback(
                            mode, kill)
                        self.log.add(
                            "connecting without Kill Switch/TUN for "
                            f"this session only (mode={fb_mode}); "
                            "saved settings unchanged, leak possible "
                            "if the tunnel drops", "WARN")
                        return self.attempt_connect(
                            instant=instant, _session_mode=fb_mode,
                            _session_kill=fb_kill)
                    # CHOICE_ADMIN: save settings, real UAC relaunch,
                    # elevated copy auto-continues this connect.
                    self.store.save()
                    result = self._elevation_launcher()
                    if result.status == "started":
                        self.log.add("restarting as administrator "
                                     "(UAC accepted); elevated copy "
                                     "continues the connect")
                        self._quitting = True
                        self.shutdown_once()
                        QApplication.quit()
                        return
                    if result.status == "cancelled":
                        self.log.add("UAC prompt declined; back to "
                                     "elevation choices", "WARN")
                        note = self.t("elev_declined")
                        continue
                    self.log.add(f"elevation relaunch failed: "
                                 f"{result.detail}", "ERROR")
                    note = (f"{self.t('elev_failed')}: "
                            f"{result.detail}")
        # Session snapshot: overrides never touch saved settings.
        import copy as _copy
        snap = _copy.deepcopy(s)
        snap.connection_mode = mode
        snap.kill_switch = kill
        self.state.begin_connect(s.engine)
        self._connect_detail_text = ""
        self.log.add(f"connect attempt engine={s.engine} mode={mode} "
                     f"country={s.country} lock={s.country_lock}")
        self.refresh_all()
        request = ConnectRequest(
            engine=s.engine, connection_mode=mode,
            country=s.country, country_lock=s.country_lock,
            kill_switch=kill, iran_direct=s.iran_direct,
            routing_mode=s.routing_mode, proxy_port=s.proxy_port)

        def work():
            try:
                result = self.adapter.connect(
                    request,
                    lambda step: self.connect_step.emit(step),
                    settings=snap)
                self.connect_done.emit(result, "")
            except EngineNotWired as exc:
                self.connect_done.emit(None, f"not-wired: {exc}")
            except Exception as exc:  # honest coordinator reason
                self.connect_done.emit(None, str(exc))

        if instant:
            # Render QA / tests: run inline, signals deliver directly.
            work()
        else:
            threading.Thread(target=work, name="tipfree-connect",
                             daemon=True).start()

    def _on_connect_step(self, step: str):
        if self.state.phase is Phase.CONNECTING:
            self.state.advance(step)
            self.refresh_all()

    def _on_connect_detail(self, engine: str, detail: str):
        # Live UI detail only. Coordinators already write each line
        # to the log exactly once; logging here again printed every
        # scan/bootstrap line twice (3.2.0 device log).
        self._connect_detail_text = detail
        if self.state.phase in (Phase.CONNECTING, Phase.CONNECTED):
            self.refresh_all()

    def _on_connect_done(self, result, error: str):
        if error:
            if error.startswith("not-wired:"):
                self.state.mark_error(self.t("engine_not_wired"))
                self.log.add(f"connect failed honestly: {error}", "WARN")
            else:
                self.state.mark_error(error)
                self._persist_session()
                self.log.add(f"connect error: {error}", "ERROR")
        elif result is not None:
            self.state.engine = result.engine
            self.state.summary.engine = result.engine
            self.state.mark_connected(
                exit_country=result.exit_country, exit_ip=result.exit_ip,
                ping_ms=result.ping_ms)
            engine = get_engine(result.engine)
            label = engine.label_fa if self.lang == "fa" else engine.label_en
            self.log.add(f"connected via {label} {result.exit_country} "
                         f"{result.exit_ip} ping={result.ping_ms:.0f}ms")
        self.refresh_all()

    def _on_engine_healing(self, event):
        # Self-healing after a connected engine died: honest
        # reconnecting state (amber halo), never fake-connected.
        phase = (event or {}).get("phase")
        if phase == "reconnecting":
            self.state.begin_connect(event.get("engine")
                                     or self.state.engine)
            self._connect_detail_text = self.t("state_reconnecting")
            self.log.add(
                f"self-heal: {self.t('state_reconnecting')} "
                f"({event.get('attempt')}/{event.get('max_attempts')})",
                "WARN")
            self.refresh_all()
        elif phase == "reconnected":
            self._on_connect_done(event.get("result"), "")
        elif phase == "failed":
            self._on_engine_died(event.get("message") or "")

    def _on_engine_died(self, message: str):
        if self.state.phase in (Phase.CONNECTED, Phase.CONNECTING):
            self.state.mark_error(message)
            self.log.add(message, "ERROR")
            self.refresh_all()

    # updater (real Drive manifest, windows section only)
    def _set_update_ui(self, text=None, btn_text=None, enabled=None):
        for status, btn in getattr(self, "_update_widgets", []):
            if text is not None:
                status.setText(text)
            if btn_text is not None:
                btn.setText(btn_text)
            if enabled is not None:
                btn.setEnabled(enabled)

    def check_update(self, auto: bool = False):
        if self._pending_ready is not None:
            # Automatic checks surface the ready update in the tile;
            # only a user click (or the fresh download) opens install.
            if auto:
                self._set_update_ui(
                    f"{self.t('update_ready')}: "
                    f"v{self._pending_ready.version}"
                    f" · code {self._pending_ready.code}",
                    btn_text=self.t("update_install_now"))
                return
            self.install_pending_update()
            return
        if self._pending_update and self._pending_update.is_newer:
            self._download_pending()
            return
        self._set_update_ui(self.t("update_checking"), enabled=False)

        def work():
            try:
                self.update_result.emit(updater.fetch_manifest(), "")
            except Exception as exc:
                self.update_result.emit(None, str(exc))

        threading.Thread(target=work, daemon=True).start()

    def _on_update_result(self, update, error: str):
        self._set_update_ui(enabled=True)
        if error:
            self._set_update_ui(f"{self.t('update_failed')}: {error}")
            self.log.add(f"update check failed: {error}", "WARN")
        elif update is None or not update.is_complete:
            self._set_update_ui(self.t("update_incomplete"))
            self.log.add("update manifest has no complete windows section", "WARN")
        elif update.is_newer:
            self._pending_update = update
            self._set_update_ui(
                f"{self.t('update_available')}: v{update.version} · code {update.code}",
                btn_text=self.t("update_download"))
            self.log.add(f"windows update available v{update.version} code {update.code}")
        else:
            self._set_update_ui(
                f"v{VERSION} · code {VERSION_CODE} · {self.t('update_uptodate')} "
                f"(manifest windows v{update.version} code {update.code})")
            self.log.add(f"update check: up to date (windows manifest "
                         f"v{update.version} code {update.code})")
        self.refresh_activity()

    def _download_pending(self):
        update = self._pending_update
        if update is None:
            return
        self._set_update_ui(self.t("update_checking"), enabled=False)

        def work():
            try:
                dest = updater.download_update(
                    update, updater.updates_dir(paths.ensure_data_dir()))
                pending_path = updater.save_pending(update, dest)
                pending = updater.load_pending(file=pending_path)
                self.log.add(f"update downloaded+verified: {dest.name} "
                             f"({dest.stat().st_size} bytes)")
                self.update_downloaded.emit(pending, "")
            except Exception as exc:
                self.update_downloaded.emit(None, str(exc))

        threading.Thread(target=work, daemon=True).start()

    def _on_update_downloaded(self, pending, error: str):
        self._set_update_ui(enabled=True)
        if error or pending is None:
            self._set_update_ui(f"{self.t('update_failed')}: {error}")
            self.log.add(f"update download failed: {error}", "WARN")
            self.refresh_activity()
            return
        self._pending_ready = pending
        kind = install.detect_install_type()
        if kind == "setup":
            self._set_update_ui(
                f"{self.t('update_ready')}: v{pending.version}"
                f" · code {pending.code}",
                btn_text=self.t("update_install_now"))
            self.install_pending_update()
        elif kind == "portable":
            self._set_update_ui(self.t("update_portable"))
            QDesktopServices.openUrl(QUrl.fromLocalFile(
                str(updater.updates_dir())))
        else:
            self._set_update_ui(self.t("update_dev"))
        self.refresh_activity()

    def install_pending_update(self):
        """Install only after a fully clean shutdown (branch 7).

        The separate worker waits for this process to exit, re-verifies
        size+SHA-256, installs silently in place and relaunches. If
        any shutdown step fails or times out, nothing is spawned and
        the pending update is kept for the next try.
        """
        pending = self._pending_ready or updater.reconcile_pending()
        if pending is None:
            return
        if install.detect_install_type() != "setup":
            self._on_update_downloaded(pending, "")
            return
        box = QMessageBox(self)
        box.setWindowTitle(self.t("update_confirm_title"))
        box.setText(f"v{VERSION} → v{pending.version}\n"
                    f"{self.t('update_confirm_body')}")
        install_btn = box.addButton(self.t("update_install_now"),
                                    QMessageBox.ButtonRole.AcceptRole)
        box.addButton(self.t("cancel"),
                      QMessageBox.ButtonRole.RejectRole)
        box.exec()
        if box.clickedButton() is not install_btn:
            return
        results = self.shutdown_once()
        if not all(outcome == "ok" for _name, outcome in results):
            self._shutdown_coordinator = None  # allow a later retry
            self._set_update_ui(self.t("update_shutdown_failed"))
            self.log.add(f"update postponed: shutdown not clean {results}",
                         "WARN")
            self.refresh_activity()
            return
        relaunch = sys.executable if getattr(sys, "frozen", False) else ""
        try:
            updater.spawn_update_worker(updater.pending_file(),
                                        relaunch=relaunch)
        except Exception as exc:
            self._set_update_ui(f"{self.t('update_failed')}: {exc}")
            self.log.add(f"update worker spawn failed: {exc}", "ERROR")
            self.refresh_activity()
            return
        self.log.add(f"update worker spawned for v{pending.version}; "
                     "quitting for in-place install")
        self._quitting = True
        QApplication.quit()

    # wizard (quick-start assistant, branch 8 complete)
    def open_wizard(self):
        """Five steps: engine (with a real network probe +
        recommendation — جادوی اتصال), mode, language/theme,
        safety/start, finish+diagnostics. Every choice is a real
        setting, persisted and verified on finish."""
        s = self.store.settings
        dlg = QDialog(self)
        dlg.setWindowTitle(self.t("wizard_title"))
        dlg.setMinimumWidth(680)
        dlg.setMinimumHeight(620)
        # Step 1 (probe rows for every engine + choice grid) is tall;
        # open at a size that fits it without squeezing rows together.
        dlg.resize(760, 920)
        lay = QVBoxLayout(dlg)
        lay.setContentsMargins(28, 20, 28, 20)
        lay.setSpacing(14)
        header = QHBoxLayout()
        header.setSpacing(12)
        well = QFrame(objectName="iconWell")
        well.setFixedSize(36, 36)
        well_lay = QHBoxLayout(well)
        well_lay.setContentsMargins(0, 0, 0, 0)
        lab = QLabel()
        lab.setAlignment(Qt.AlignmentFlag.AlignCenter)
        tint = icons.ICON_TINTS.get("activity", "#2196F3")
        lab.setPixmap(icons.line_icon("activity", tint, 19).pixmap(19, 19))
        well_lay.addWidget(lab)
        header.addWidget(well)
        hcol = QVBoxLayout()
        hcol.setSpacing(2)
        hcol.addWidget(QLabel(self.t("wizard_title"),
                              objectName="premiumTitle"))
        hh = QLabel(self.t("wizard_hint"), objectName="premiumHint")
        hh.setWordWrap(True)
        hcol.addWidget(hh)
        header.addLayout(hcol, 1)
        step_dots = []
        for n in range(1, 6):
            dot = QLabel(str(n), objectName="stepDot")
            dot.setFixedSize(28, 28)
            dot.setAlignment(Qt.AlignmentFlag.AlignCenter)
            step_dots.append(dot)
            header.addWidget(dot)
        lay.addLayout(header)
        stack = QStackedWidget()
        engine_combo = QComboBox()
        for engine in ENGINES:
            engine_combo.addItem(
                engine.label_fa if self.lang == "fa" else engine.label_en,
                engine.key)
        engine_combo.setCurrentIndex(max(engine_combo.findData(s.engine), 0))
        probe_title = QLabel(self.t("wizard_probe_title"),
                             objectName="premiumTitle")
        probe_hint = QLabel(self.t("wizard_probe_hint"),
                            objectName="premiumHint")
        probe_hint.setWordWrap(True)
        probe_label = QLabel(self.t("wizard_probe_running"),
                             objectName="premiumHint")
        probe_label.setWordWrap(True)
        probe_label.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
        probe_again_btn = _raised(QPushButton(
            self.t("wizard_probe_again"), objectName="magicPrimary"))
        probe_again_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        probe_again_btn.setMinimumHeight(48)
        probe_rows_lay = QVBoxLayout()
        probe_rows_lay.setSpacing(8)
        probe_rows_widget = QWidget()
        probe_rows_widget.setLayout(probe_rows_lay)

        def render_probe_rows(probes, recommended):
            while probe_rows_lay.count():
                item = probe_rows_lay.takeAt(0)
                if item.widget() is not None:
                    item.widget().hide()
                    item.widget().deleteLater()
            for probe in probes:
                if probe.key == "auto":
                    continue
                best = probe.key == recommended and probe.ok
                row_frame = QFrame(
                    objectName="probeRowBest" if best else "probeRow")
                row_lay = QHBoxLayout(row_frame)
                row_lay.setContentsMargins(16, 9, 16, 9)
                row_lay.setSpacing(12)
                row_lay.addWidget(QLabel(
                    ("★ " if best else "") + engine_label(probe.key),
                    objectName="probeNameBest" if best else "probeName"))
                detail = QLabel(str(probe.detail), objectName="fieldHint")
                detail.setLayoutDirection(Qt.LayoutDirection.LeftToRight)
                row_lay.addWidget(detail, 1)
                chip = QLabel(
                    f"{probe.ms:.0f} ms" if probe.ok else "✗",
                    objectName="probeMs" if probe.ok else "probeFail")
                chip.setAlignment(Qt.AlignmentFlag.AlignCenter)
                # 30px tall pill: the old 26px chip clipped the
                # ping text at the bottom (Armin's rejected render).
                chip.setFixedSize(92, 30)
                row_frame.setMinimumHeight(48)
                row_lay.addWidget(chip)
                probe_rows_lay.addWidget(row_frame)
        probe_state = {"cancel": None, "result": None, "timer": None}

        def engine_label(key):
            engine = get_engine(key)
            return engine.label_fa if self.lang == "fa" else engine.label_en

        def run_probe():
            if self.state.phase in (Phase.CONNECTED, Phase.CONNECTING):
                probe_label.setText(self.t("wizard_probe_connected"))
                return
            import threading as _threading
            cancel = _threading.Event()
            probe_state["cancel"] = cancel
            probe_state["result"] = None
            probe_label.setText(self.t("wizard_probe_running"))
            probe_again_btn.setEnabled(False)

            probe_state["operator_dpi"] = None
            probe_state["applied"] = False

            def work():
                try:
                    probes = wizard_probe.probe_all(cancel=cancel)
                except Exception as exc:  # probe must never kill wizard
                    probes = [wizard_probe.EngineProbe(
                        "auto", False, detail=str(exc)[:120])]
                # Publish the probe result immediately: operator/DPI
                # detection is slower and must never delay (or lose)
                # the recommendation if the user finishes the wizard.
                probe_state["result"] = probes

            def dpi_work():
                try:
                    probe_state["operator_dpi"] = \
                        wizard_probe.detect_operator_dpi()
                except Exception:
                    probe_state["operator_dpi"] = {}

            _threading.Thread(target=work, name="wizard-probe",
                              daemon=True).start()
            _threading.Thread(target=dpi_work, name="wizard-dpi",
                              daemon=True).start()
            timer = QTimer(dlg)
            probe_state["timer"] = timer

            def poll():
                probes = probe_state.get("result")
                if probes is None:
                    if not dlg.isVisible():
                        cancel.set()
                        timer.stop()
                    return
                if probe_state.get("applied"):
                    # Recommendation already applied; only wait for the
                    # parallel operator/DPI result, then stop.
                    od = probe_state.get("operator_dpi")
                    if od is None:
                        if not dlg.isVisible():
                            timer.stop()
                        return
                    timer.stop()
                    carrier = od.get("carrier") or od.get("operator")
                    if carrier in ("mci", "irancell"):
                        self.store.settings.carrier_profile = carrier
                        self.store.save()
                    dpi = od.get("dpi") or {}
                    extra = " · ".join(str(x) for x in (
                        carrier, dpi.get("label") or dpi.get("mode")
                        if isinstance(dpi, dict) else dpi) if x)
                    if extra and extra not in probe_label.text():
                        probe_label.setText(
                            probe_label.text() + f"\n{extra}")
                    return
                probe_state["applied"] = True
                probe_again_btn.setEnabled(True)
                lines = []
                for probe in probes:
                    if probe.key == "auto":
                        lines.append(probe.detail)
                        continue
                    lines.append(
                        f"{engine_label(probe.key)}: "
                        + (f"{probe.ms:.0f}ms" if probe.ok else "✗")
                        + f" ({probe.detail})")
                recommended = wizard_probe.recommend(
                    [p for p in probes if p.key != "auto"])
                if recommended == "auto":
                    lines.append(self.t("wizard_probe_none"))
                else:
                    lines.append(self.t(
                        "wizard_probe_recommend").format(
                            engine=engine_label(recommended)))
                od = probe_state.get("operator_dpi") or {}
                carrier = od.get("carrier") or od.get("operator")
                if carrier in ("mci", "irancell"):
                    self.store.settings.carrier_profile = carrier
                    self.store.save()
                dpi = od.get("dpi") or {}
                extra = " · ".join(str(x) for x in (
                    carrier, dpi.get("label") or dpi.get("mode")
                    if isinstance(dpi, dict) else dpi) if x)
                probe_label.setText(
                    (lines[-1] if lines else "")
                    + (f"\n{extra}" if extra else ""))
                render_probe_rows(
                    [p for p in probes if p.key != "auto"], recommended)
                # Rows arrive after the dialog opened; grow it so
                # they never overlap/squeeze (rejected render bug).
                needed = dlg.sizeHint().height()
                if needed > dlg.height():
                    dlg.resize(dlg.width(), min(needed, 980))
                index = engine_combo.findData(recommended)
                if index >= 0:
                    engine_combo.setCurrentIndex(index)
                self.log.add(
                    "wizard probe: "
                    + "; ".join(
                        f"{p.key}={'%.0fms' % p.ms if p.ok else 'fail'}"
                        for p in probes)
                    + f" -> recommend {recommended}")

            timer.timeout.connect(poll)
            timer.start(200)

        probe_again_btn.clicked.connect(run_probe)
        mode_combo = QComboBox()
        for value, key in (("tun", "mode_tun"), ("proxy", "mode_proxy"),
                           ("local", "mode_local")):
            mode_combo.addItem(self.t(key), value)
        mode_combo.setCurrentIndex(max(mode_combo.findData(s.connection_mode), 0))
        lang_combo = QComboBox()
        lang_combo.addItem("فارسی", "fa")
        lang_combo.addItem("English", "en")
        lang_combo.setCurrentIndex(max(lang_combo.findData(s.language), 0))
        theme_combo = QComboBox()
        theme_combo.addItem(self.t("theme_dark"), "dark")
        theme_combo.addItem(self.t("theme_light"), "light")
        theme_combo.setCurrentIndex(max(theme_combo.findData(s.theme), 0))

        def check_row(label_key, checked):
            # Visible on/off state (3.2.7): checked rows are green
            # with a ✓; before, toggles looked identical either way.
            btn = QPushButton(objectName="wizardCheck")
            btn.setCheckable(True)
            btn.setChecked(bool(checked))

            def sync_text():
                btn.setText(("✓ " if btn.isChecked() else "○ ")
                            + self.t(label_key))

            btn.toggled.connect(lambda _v: sync_text())
            sync_text()
            return btn

        kill_check = check_row("kill_title", s.kill_switch)
        iran_check = check_row("iran_title", s.iran_direct)
        auto_check = check_row("auto_connect", s.auto_connect)
        start_check = check_row("start_windows", s.start_with_windows)
        connect_now_check = check_row("wizard_connect_now", False)
        finish_label = QLabel(self.t("wizard_finish_hint"),
                              objectName="cardHint")
        finish_label.setWordWrap(True)
        diag_label = QLabel(objectName="cardHint")
        diag_label.setWordWrap(True)
        diag_label.setLayoutDirection(Qt.LayoutDirection.LeftToRight)

        engine_grid = _choice_grid(engine_combo, 4)
        mode_grid = _choice_grid(mode_combo, 3)
        lang_grid = _choice_grid(lang_combo, 2)
        theme_grid = _choice_grid(theme_combo, 2)
        for btn in (kill_check, iran_check, auto_check, start_check,
                    connect_now_check):
            btn.setMinimumHeight(54)
            btn.setCursor(Qt.CursorShape.PointingHandCursor)
        finish_label.setObjectName("premiumHint")
        diag_label.setObjectName("premiumHint")
        pages = (
            ("wizard_step_engine", None),
            ("wizard_step_mode", None),
            ("wizard_step_lang", None),
            ("wizard_step_safety", None),
            ("wizard_step_finish", None),
        )
        for index, (title_key, _none) in enumerate(pages):
            card, page_lay = _premium_card(self.t(title_key), "",
                                           "activity" if index == 0
                                           else "settings")
            if index == 0:
                page_lay.addWidget(probe_title)
                page_lay.addWidget(probe_hint)
                page_lay.addWidget(probe_rows_widget)
                rec_panel = QFrame(objectName="innerPanel")
                rec_lay = QHBoxLayout(rec_panel)
                rec_lay.setContentsMargins(16, 12, 16, 12)
                rec_lay.addWidget(QLabel("★", objectName="chip"))
                rec_lay.addWidget(probe_label, 1)
                page_lay.addWidget(rec_panel)
                page_lay.addWidget(probe_again_btn)
                page_lay.addLayout(engine_grid)
                page_lay.addWidget(engine_combo)
            elif index == 1:
                page_lay.addLayout(mode_grid)
                page_lay.addWidget(mode_combo)
            elif index == 2:
                page_lay.addLayout(lang_grid)
                page_lay.addWidget(lang_combo)
                page_lay.addLayout(theme_grid)
                page_lay.addWidget(theme_combo)
            elif index == 3:
                for w in (kill_check, iran_check, auto_check, start_check):
                    page_lay.addWidget(w)
            else:
                page_lay.addWidget(finish_label)
                diag_panel = QFrame(objectName="innerPanel")
                diag_lay = QVBoxLayout(diag_panel)
                diag_lay.setContentsMargins(16, 12, 16, 12)
                diag_lay.addWidget(diag_label)
                page_lay.addWidget(diag_panel)
                page_lay.addWidget(connect_now_check)
            page_lay.addStretch(1)
            stack.addWidget(card)
        lay.addWidget(stack)
        row = QHBoxLayout()
        back_btn = QPushButton(self.t("back"), objectName="wizardBack")
        back_btn.setMinimumHeight(48)
        back_btn.setMinimumWidth(130)
        back_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        next_btn = _raised(QPushButton(self.t("next"),
                                       objectName="magicPrimary"))
        next_btn.setMinimumHeight(48)
        next_btn.setMinimumWidth(170)
        next_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        row.addWidget(back_btn)
        row.addStretch(1)
        row.addWidget(next_btn)
        lay.addLayout(row)

        def sync():
            # Step 1 carries every probe row; later steps are short.
            # Size the dialog to the step so no page is a tall empty
            # card (or a squeezed one).
            target_h = 920 if stack.currentIndex() == 0 else 640
            if dlg.height() != target_h:
                dlg.resize(dlg.width(), target_h)
            for i, dot in enumerate(step_dots):
                dot.setObjectName(
                    "stepDotOn" if i == stack.currentIndex() else "stepDot")
                dot.style().unpolish(dot)
                dot.style().polish(dot)
            back_btn.setEnabled(stack.currentIndex() > 0)
            next_btn.setText(self.t("finish")
                             if stack.currentIndex() == stack.count() - 1
                             else self.t("next"))
            if stack.currentIndex() == stack.count() - 1:
                rows = system.run_diagnostics()
                bad = [name for name, ok, _d in rows if not ok]
                diag_label.setText(
                    f"diagnostics: {len(rows) - len(bad)}/{len(rows)} OK"
                    + (f" · check: {', '.join(bad)}" if bad else ""))

        def go_back():
            stack.setCurrentIndex(max(0, stack.currentIndex() - 1))
            sync()

        def go_next():
            if stack.currentIndex() < stack.count() - 1:
                stack.setCurrentIndex(stack.currentIndex() + 1)
                sync()
                return
            s.engine = engine_combo.currentData()
            s.connection_mode = mode_combo.currentData()
            s.language = lang_combo.currentData()
            s.theme = theme_combo.currentData()
            s.kill_switch = kill_check.isChecked()
            s.iran_direct = iran_check.isChecked()
            s.auto_connect = auto_check.isChecked()
            s.start_with_windows = start_check.isChecked()
            s.first_run_done = True
            self.state.engine = s.engine
            self.save_settings_verified("quick-start wizard")
            # Reconcile start-with-Windows both ways, not only on.
            system.set_start_with_windows(bool(s.start_with_windows))
            dlg.accept()
            self._build_ui()
            self.refresh_all()
            if connect_now_check.isChecked():
                QTimer.singleShot(300, self.attempt_connect)

        back_btn.clicked.connect(go_back)
        next_btn.clicked.connect(go_next)
        sync()
        run_probe()
        dlg.exec()
        if probe_state.get("cancel") is not None:
            probe_state["cancel"].set()
        return dlg

    # tray + close lifecycle (branch 3: native Windows behavior)
    def _setup_tray(self):
        self.tray = None
        self.tray_disconnect_action = None
        if not QSystemTrayIcon.isSystemTrayAvailable():
            return
        tray = QSystemTrayIcon(icons.icon("shield", 24), self)
        menu = QMenu(self)
        show_action = QAction(self.t("tray_show"), self)
        show_action.triggered.connect(self._show_from_tray)
        self.tray_disconnect_action = QAction(self.t("tray_disconnect"), self)
        self.tray_disconnect_action.setEnabled(False)
        self.tray_disconnect_action.triggered.connect(
            lambda: self.disconnect_now("tray"))
        quit_action = QAction(self.t("tray_quit"), self)
        quit_action.triggered.connect(self.quit_app)
        menu.addAction(show_action)
        menu.addAction(self.tray_disconnect_action)
        menu.addSeparator()
        menu.addAction(quit_action)
        self.tray_menu = menu
        tray.setContextMenu(menu)
        tray.setToolTip(f"TipFree {VERSION} · {self.t('state_off')}")
        tray.activated.connect(
            lambda reason: self._show_from_tray()
            if reason in (QSystemTrayIcon.ActivationReason.Trigger,
                          QSystemTrayIcon.ActivationReason.DoubleClick)
            else None)
        self.tray = tray
        # The tray icon lives while the app runs (close = hide to tray);
        # showing it only after close made quit-from-tray undiscoverable.
        tray.show()

    def _show_from_tray(self):
        lifecycle.raise_window(self)

    def _hide_to_tray(self):
        self.hide()
        if self.tray is not None:
            self.tray.show()
        self.log.add("window closed to tray; connection state kept")
        self.refresh_activity()

    def shutdown_once(self):
        """Ordered shutdown with time caps; safe to call twice."""
        if self._shutdown_coordinator is None:
            def restore_output():
                # With a coordinator, engine-disconnect already stopped
                # engine + output + Kill Switch in that order; calling
                # output.stop() again here could only race it. The
                # fallback covers adapter-less windows/tests.
                if getattr(self.adapter, "coordinator", None) is not None:
                    return
                if self.output is not None:
                    self.output.stop()
                else:
                    lifecycle.restore_own_output(
                        log=lambda m: self.log.add(m))

            self._shutdown_coordinator = lifecycle.ShutdownCoordinator([
                ("engine-disconnect", self.adapter.disconnect, 20.0),
                ("output-restore", restore_output, 8.0),
                ("state-off", self.state.disconnect, 1.0),
                ("settings-save", self.store.save, 2.0),
                ("tray-hide",
                 lambda: self.tray.hide() if self.tray else None, 1.0),
            ], log=lambda m: self.log.add(m))
        return self._shutdown_coordinator.run()

    def quit_app(self):
        if self._quitting:
            return
        self._quitting = True
        self.shutdown_once()
        QApplication.quit()

    def _make_close_dialog(self, connected: bool):
        box = QMessageBox(self)
        if connected:
            box.setWindowTitle(self.t("close_conn_title"))
            box.setText(self.t("close_conn_body"))
            tray_btn = box.addButton(self.t("close_conn_tray"),
                                     QMessageBox.ButtonRole.AcceptRole)
            quit_btn = box.addButton(self.t("close_conn_quit"),
                                     QMessageBox.ButtonRole.DestructiveRole)
        else:
            box.setWindowTitle(self.t("close_dlg_title"))
            box.setText(self.t("close_dlg_body"))
            tray_btn = box.addButton(self.t("close_dlg_tray"),
                                     QMessageBox.ButtonRole.AcceptRole)
            quit_btn = box.addButton(self.t("close_dlg_quit"),
                                     QMessageBox.ButtonRole.DestructiveRole)
        box.addButton(self.t("cancel"), QMessageBox.ButtonRole.RejectRole)
        return box, tray_btn, quit_btn

    def closeEvent(self, event):
        if self._quitting:
            event.accept()
            return
        decision = lifecycle.close_decision(
            self.store.settings.close_behavior, self.state.phase.value,
            self.tray is not None)
        if decision in ("dialog-connected", "dialog-ask"):
            box, tray_btn, quit_btn = self._make_close_dialog(
                decision == "dialog-connected")
            box.exec()
            if box.clickedButton() is tray_btn:
                decision = "tray" if self.tray is not None else "quit"
            elif box.clickedButton() is quit_btn:
                decision = "quit"
            else:
                event.ignore()  # cancel: nothing changes
                return
        if decision == "tray":
            event.ignore()
            self._hide_to_tray()
            return
        self._quitting = True
        self.shutdown_once()
        event.accept()

    # ---------- refresh ----------
    def refresh_connect_tiles(self):
        if not hasattr(self, "split_label"):
            return
        s = self.store.settings
        self.split_label.setText(f"{len(s.bypass_apps)} {self.t('apps_count')}")
        mode_label = {"tun": "TUN", "proxy": self.t("mode_proxy"),
                      "local": self.t("mode_local")}[s.connection_mode]
        engine = get_engine(s.engine)
        self.mode_chip.setText(f"{engine.label_en} · {mode_label}")
        if hasattr(self, "kill_status_label"):
            self.kill_status_label.setText(self._kill_status_text())
            getter = getattr(self.adapter, "kill_switch_status", None)
            status = str(getter() or "") if callable(getter) else ""
            tokens = theme_mod.tokens(s.theme)
            color = (tokens["connected"] if status in ("tunnel", "blocking", "connecting")
                     else tokens["error"] if status == "error"
                     else tokens["muted"])
            self.kill_status_label.setStyleSheet(
                f"color: {color}; font-weight: 600;")
        if hasattr(self, "gateway_label"):
            plan = gateway_mod.gateway_plan(s.gateway_lan)
            if not s.gateway_lan:
                self.gateway_label.setText(self.t("gateway_off"))
            elif plan["ready"]:
                self.gateway_label.setText(
                    self.t("gateway_ready").format(addr=plan["phone_proxy"]))
            else:
                self.gateway_label.setText(self.t("gateway_no_lan"))
        if hasattr(self, "routing_summary_label"):
            try:
                req = output_mod.OutputRequest.from_settings(
                    s, upstream_socks_port=19090)
                summary = output_mod.config_summary(req)
                self.routing_summary_label.setText(
                    f"mode={summary['mode']} routing={summary['routing_mode']} "
                    f"final={summary['final']} rules={summary['rules']} "
                    f"process={summary['process_rules']} "
                    f"domain={summary['domain_rules']} "
                    f"ip={summary['ip_rules']} dns={summary['dns_final']}")
            except Exception as exc:
                self.routing_summary_label.setText(str(exc))

    def _kill_status_text(self) -> str:
        """Honest Kill Switch status: active only when the WFP guard
        itself confirmed the policy (branch 5); intent is not active."""
        s = self.store.settings
        status = ""
        getter = getattr(self.adapter, "kill_switch_status", None)
        if callable(getter):
            try:
                status = str(getter() or "")
            except Exception:
                status = "error"
        if status in ("blocking", "connecting"):
            return self.t("kill_status_armed")
        if status == "tunnel":
            return self.t("kill_status_tunnel")
        if status == "error":
            detail = ""
            err = getattr(self.adapter, "kill_switch_error", None)
            if callable(err):
                detail = str(err() or "")
            return self.t("kill_status_error") + (f": {detail}" if detail else "")
        if not s.kill_switch:
            return self.t("kill_status_off")
        if s.connection_mode != "tun":
            return self.t("kill_status_needs_tun")
        return self.t("kill_status_intent")

    def refresh_activity(self):
        if not hasattr(self, "log_view"):
            return
        self.log_view.setPlainText(self.log.text())
        bar = self.log_view.verticalScrollBar()
        bar.setValue(bar.maximum())
        summary = self.state.summary
        engine = get_engine(summary.engine or self.store.settings.engine)
        self.summary_labels["sum_engine"].setText(
            engine.label_fa if self.lang == "fa" else engine.label_en)
        self.summary_labels["sum_exit"].setText(
            f"{summary.exit_country} · {summary.exit_ip}"
            if summary.exit_ip else "—")
        self.summary_labels["sum_ping"].setText(
            f"{summary.ping_ms:.0f} ms" if summary.ping_ms else "—")
        self.summary_labels["sum_traffic"].setText(
            f"{summary.download_bytes / 1e6:.1f} / "
            f"{summary.upload_bytes / 1e6:.1f} MB")
        self.summary_labels["sum_time"].setText(
            f"{summary.connect_seconds}s" if summary.connect_seconds else "—")
        duration = summary.duration_s
        self.summary_labels["sum_duration"].setText(
            f"{duration:.0f}s" if duration is not None else "—")
        self.summary_labels["sum_attempts"].setText(str(summary.attempts))
        last = load_last_session()
        if hasattr(self, "last_session_label"):
            if last and last.get("engine"):
                self.last_session_label.setText(
                    f"{self.t('last_session')}: {last.get('engine')} · "
                    f"{last.get('exit_country') or '—'} · "
                    f"{last.get('exit_ip') or '—'} · "
                    f"{last.get('duration_s') or '—'}s")
            else:
                self.last_session_label.setText("")
        self.summary_labels["sum_error"].setText(summary.last_error or "—")

    def refresh_all(self):
        phase = self.state.phase
        labels = {Phase.OFF: "state_off", Phase.CONNECTING: "state_connecting",
                  Phase.CONNECTED: "state_connected", Phase.ERROR: "state_error",
                  Phase.DISCONNECTING: "state_connecting"}
        self.state_label.setText(self.t(labels[phase]))
        disc_text = {Phase.OFF: "disc_connect", Phase.ERROR: "disc_connect",
                     Phase.CONNECTING: "disc_connecting",
                     Phase.CONNECTED: "disc_disconnect",
                     Phase.DISCONNECTING: "disc_connecting"}[phase]
        self.disc.setText(self.t(disc_text))
        self.disc.set_state(phase.value)
        tokens = theme_mod.tokens(self.store.settings.theme)
        state_color = {Phase.OFF: tokens["accent"],
                       Phase.ERROR: tokens["error"],
                       Phase.CONNECTING: tokens["connecting"],
                       Phase.CONNECTED: tokens["connected"],
                       Phase.DISCONNECTING: tokens["connecting"]}[phase]
        self.state_label.setStyleSheet(f"color: {state_color};")
        if hasattr(self, "status_pill"):
            dot = {"off": tokens["accent"], "error": tokens["error"],
                   "connecting": tokens["connecting"],
                   "connected": tokens["connected"],
                   "disconnecting": tokens["connecting"]}[phase.value]
            self.status_pill.setText(
                f'<font color="{dot}">●</font>  {self.t(labels[phase])}')
        if phase == Phase.ERROR:
            err = self.state.summary.last_error
            self.state_hint.setText(err)
        elif phase == Phase.CONNECTED:
            self.state_hint.setText(self.t("state_connected_hint"))
        else:
            self.state_hint.setText(self.t("state_off_hint"))
        self.steps_label.setVisible(
            phase in (Phase.CONNECTING, Phase.ERROR)
            or bool(getattr(self, "_connect_detail_text", "")))
        if phase == Phase.OFF:
            self.steps_label.setText(self.t("steps_ready"))
        elif getattr(self, "_connect_detail_text", ""):
            self.steps_label.setText(self._connect_detail_text)
        else:
            done = " ✓ ".join(self.t(f"step_{s}") for s in self.state.done_steps)
            self.steps_label.setText(done or self.t("state_connecting"))
        for i, (step, chip) in enumerate(self.step_chips.items()):
            if step in self.state.done_steps or phase == Phase.CONNECTED:
                mark = "✓"
            elif step == self.state.step:
                mark = "●"
            else:
                mark = str(i + 1)
            chip.setText(f"{mark}  {self.t(f'step_{step}')}")
        self.exit_label.setText(
            f"{self.state.summary.exit_country} · {self.state.summary.exit_ip}"
            if self.state.summary.exit_ip else "— · —")
        self.exit_label.setVisible(bool(self.state.summary.exit_ip))
        self.ping_label.setText(
            f"{self.state.summary.ping_ms:.0f} ms"
            if self.state.summary.ping_ms else "— ms")
        self.traffic_label.setText(
            f"{self.state.summary.download_bytes / 1e6:.1f} / "
            f"{self.state.summary.upload_bytes / 1e6:.1f} MB")
        if hasattr(self, "traffic_down_label"):
            self.traffic_down_label.setText(
                f"{self.state.summary.download_bytes / 1e6:.1f} MB")
            self.traffic_up_label.setText(
                f"{self.state.summary.upload_bytes / 1e6:.1f} MB")
        if hasattr(self, "ping_spark") and phase == Phase.CONNECTED:
            self.ping_spark.push(self.state.summary.ping_ms)
        if getattr(self, "tray_disconnect_action", None) is not None:
            self.tray_disconnect_action.setEnabled(
                phase in (Phase.CONNECTED, Phase.CONNECTING))
        if getattr(self, "tray", None) is not None:
            self.tray.setToolTip(
                f"TipFree {VERSION} · {self.t(labels[phase])}")
        self.refresh_connect_tiles()
        self.refresh_activity()
