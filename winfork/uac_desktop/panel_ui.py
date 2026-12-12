"""Panel configs page — «کانفیگ‌های پنل» / Panel configs (TIP Panel).

Windows parity with the Android ``PanelSettingsPanel``: BPB-style panel
subscription links (one per line) and hand-pasted configs are imported,
tap/click to select, copy/share export, optional Cloudflare worker usage
card. The page is a self-contained widget the parent embeds; all engine
work lives in :mod:`uac_desktop.panel_engine`.

Parent integration::

    from .panel_ui import PanelConfigsPage, is_configured

    page = PanelConfigsPage(window, show_setup_hint=not is_configured())
    page.connect_requested.connect(...)   # enforce one-engine rule, then
    page.start_connection()               # ...or page.stop_connection()
    page.status_changed.connect(...)      # (phase, fa, en)
    page.selection_changed.connect(...)   # config id
    page.configured_changed.connect(...)  # bool, for Home routing
    page.set_language("fa" | "en"); page.set_dark_mode(True | False)
    page.set_setup_hint(True)             # routed here unconfigured
    page.shutdown()                       # on app exit

Pass ``coordinator=`` (and optionally ``manage_connection=True``) to let
the page's Connect button drive a coordinator directly instead of only
emitting :attr:`PanelConfigsPage.connect_requested`. ``window`` is
duck-typed like ``extra_ui``: ``window.language`` (``"fa"``/``"en"``) and
``window.bridge.log`` are used when present.

Secrets: subscription URLs are shown query-stripped, the CF token field
is masked and cleared after saving, exports carry a credentials warning,
and nothing secret is logged (counts/hashes only, via panel_engine).
"""
from __future__ import annotations

import re
import threading
import time
from dataclasses import replace

from PySide6.QtCore import Qt, Signal
from PySide6.QtGui import QColor, QFont
from PySide6.QtWidgets import (QApplication, QFileDialog, QFrame, QHBoxLayout,
                               QLabel, QLineEdit, QListWidget, QListWidgetItem,
                               QPlainTextEdit, QProgressBar, QPushButton,
                               QScrollArea, QVBoxLayout, QWidget)

from . import panel_engine as pe

# Android palette (unified design decision): dark #0B1220 / #131C2E /
# accent #2196F3; light #F6F8FB / #FFFFFF.
_DARK = {
    "bg": "#0B1220", "surface": "rgba(19,28,46,0.82)",
    "surface_solid": "#131C2E", "text": "#E8EEF7", "muted": "#8CA3BF",
    "border": "rgba(140,163,191,0.28)", "accent": "#2196F3",
    "on_accent": "#FFFFFF", "amber": "#F59E0B", "green": "#22C55E",
    "red": "#FF7A88", "input": "rgba(11,18,32,0.65)",
    "selected": "rgba(33,150,243,0.20)",
}
_LIGHT = {
    "bg": "#F6F8FB", "surface": "rgba(255,255,255,0.85)",
    "surface_solid": "#FFFFFF", "text": "#0E1A2B", "muted": "#5B718C",
    "border": "rgba(91,113,140,0.30)", "accent": "#2196F3",
    "on_accent": "#FFFFFF", "amber": "#D97706", "green": "#16A34A",
    "red": "#DC2626", "input": "rgba(246,248,251,0.9)",
    "selected": "rgba(33,150,243,0.14)",
}

_SECRET_RE = re.compile(
    r"(?:vless|trojan|vmess|ss|wireguard|wg)://\S+|https?://\S+[?&]\S+",
    re.IGNORECASE)


def _redact(text: str) -> str:
    return _SECRET_RE.sub("…", str(text or ""))[:600]


def is_configured(store: pe.PanelStore | None = None) -> bool:
    """True when a panel config is imported (Home routing / setup hint)."""
    return pe.is_configured(store)


class PanelConfigsPage(QWidget):
    """Dedicated Panel configs page widget (glass cards, FA/EN, RTL-aware)."""

    status_changed = Signal(str, str, str)   # phase, fa, en
    selection_changed = Signal(str)          # config id
    configs_changed = Signal()
    configured_changed = Signal(bool)
    connect_requested = Signal()
    disconnect_requested = Signal()

    _status_signal = Signal(str, str, str)
    _action_signal = Signal(str, object)

    def __init__(self, window=None, *, coordinator=None, store=None,
                 show_setup_hint: bool = False, language: str | None = None,
                 dark: bool | None = None,
                 manage_connection: bool | None = None) -> None:
        super().__init__(window if isinstance(window, QWidget) else None)
        self._window = window
        self._store = store or pe.get_store()
        self._coordinator = coordinator or pe.PanelCoordinator(
            on_log=self._log, store=self._store)
        self._manage_connection = (coordinator is not None
                                   if manage_connection is None
                                   else bool(manage_connection))
        self._language = (language or getattr(window, "language", "fa")
                          or "fa")
        self._language = "en" if self._language == "en" else "fa"
        self._dark = self._detect_dark() if dark is None else bool(dark)
        self._show_setup_hint = bool(show_setup_hint)
        self._phase = "disconnected"
        self._status_text = ("", "")
        self._notice = ("", "")        # (text, kind) kind: info/amber/green/red
        self._busy = False
        self._last_auto_refresh = 0.0
        self._last_configured = self.is_configured()
        self._status_signal.connect(self._on_status)
        self._action_signal.connect(self._on_action)
        self._build()
        self.refresh_view()

    # -- public API -----------------------------------------------------------
    @property
    def coordinator(self) -> pe.PanelCoordinator:
        return self._coordinator

    @property
    def store(self) -> pe.PanelStore:
        return self._store

    def is_configured(self) -> bool:
        return self._store.is_configured()

    def selected_config(self) -> pe.PanelConfig | None:
        return self._store.snapshot().selected_config

    def set_language(self, language: str) -> None:
        language = "en" if language == "en" else "fa"
        if language != self._language:
            self._language = language
            self._rebuild()

    def set_dark_mode(self, dark: bool) -> None:
        if bool(dark) != self._dark:
            self._dark = bool(dark)
            self._apply_style()

    def set_setup_hint(self, show: bool) -> None:
        self._show_setup_hint = bool(show)
        self.refresh_view()

    def reload(self) -> None:
        self.refresh_view()

    refresh_page = reload

    def set_connection_state(self, phase: str, fa: str = "",
                             en: str = "") -> None:
        """Parent-driven status (when the parent owns the coordinator).
        Does not re-emit status_changed."""
        self._apply_status(phase, fa, en, emit=False)

    def start_connection(self) -> None:
        if self._coordinator.connected or self._busy:
            return
        self._busy = True
        self._refresh_connect_button()

        def work() -> None:
            try:
                self._coordinator.start(
                    lambda phase, fa, en: self._status_signal.emit(
                        phase, fa, en))
            except Exception as error:  # noqa: BLE001 - shown verbatim
                self._status_signal.emit(
                    "error", _redact(str(error)), _redact(str(error)))
            finally:
                self._action_signal.emit("connect_done", None)

        threading.Thread(target=work, daemon=True,
                         name="panel-connect").start()

    def stop_connection(self) -> None:
        def work() -> None:
            try:
                self._coordinator.stop(
                    lambda phase, fa, en: self._status_signal.emit(
                        phase, fa, en))
            except Exception:
                self._status_signal.emit("disconnected", "قطع شد",
                                         "Disconnected")

        threading.Thread(target=work, daemon=True,
                         name="panel-disconnect").start()

    def shutdown(self) -> None:
        try:
            if self._coordinator.connected:
                self._coordinator.stop()
        except Exception:
            pass

    # -- helpers ----------------------------------------------------------------
    def tr(self, fa: str, en: str) -> str:
        return en if self._language == "en" else fa

    def _detect_dark(self) -> bool:
        try:
            from . import theme
            return theme.effective_mode() != "light"
        except Exception:
            return True

    def _log(self, text: str) -> None:
        bridge = getattr(self._window, "bridge", None)
        if bridge is not None and hasattr(bridge, "log"):
            try:
                bridge.log.emit(_redact(text))
            except Exception:
                pass

    def _palette(self) -> dict:
        return _DARK if self._dark else _LIGHT

    def _set_notice(self, text: str, kind: str = "info") -> None:
        self._notice = (text, kind)
        self._refresh_notice()

    # -- layout -------------------------------------------------------------------
    def _build(self) -> None:
        self.setObjectName("panelPage")
        self.setLayoutDirection(
            Qt.RightToLeft if self._language == "fa" else Qt.LeftToRight)
        outer = self.layout() or QVBoxLayout(self)
        while outer.count():
            item = outer.takeAt(0)
            if item.widget() is not None:
                item.widget().deleteLater()
        outer.setContentsMargins(0, 0, 0, 0)
        scroll = QScrollArea(self)
        scroll.setWidgetResizable(True)
        scroll.setFrameShape(QFrame.NoFrame)
        outer.addWidget(scroll)
        body = QWidget()
        scroll.setWidget(body)
        root = QVBoxLayout(body)
        root.setContentsMargins(28, 24, 28, 24)
        root.setSpacing(14)

        title = QLabel(self.tr("کانفیگ‌های پنل", "Panel configs"))
        title.setObjectName("panelTitle")
        root.addWidget(title)
        subtitle = QLabel(self.tr(
            "موتور پنل · ورود، انتخاب و خروجی کانفیگ‌ها",
            "TIP Panel · import, select and export configs"))
        subtitle.setObjectName("panelMuted")
        root.addWidget(subtitle)

        self._setup_banner = self._banner("", "amber")
        root.addWidget(self._setup_banner)
        intro = self._banner(self.tr(
            "تیپ پنل: آدرس پنل خودتان (Worker/Pages) یا لینک اشتراک را بچسبانید تا کانفیگ‌های VLESS و Trojan و WARP "
            "آن اینجا وارد شوند — یا کانفیگ‌ها را مستقیم بچسبانید. یکی را "
            "انتخاب کنید و وصل شوید. لینک اشتراک مثل کلید دسترسی کامل است؛ "
            "آن را به کسی ندهید. با الهام از BPB-VPN.",
            "TIP Panel: paste your own panel address (Worker/Pages) or subscription link and its VLESS, Trojan and "
            "WARP configs are imported here — or paste configs directly. "
            "Pick one, then connect. The subscription link is a full-access "
            "key — never share it. Inspired by BPB-VPN (bia-pain-bache)."),
            "info")
        root.addWidget(intro)
        self._status_banner = self._banner("", "green")
        root.addWidget(self._status_banner)
        self._notice_label = self._banner("", "info")
        root.addWidget(self._notice_label)

        root.addWidget(self._connect_card())
        root.addWidget(self._subscriptions_card())
        root.addWidget(self._manual_card())
        root.addWidget(self._configs_card())
        root.addWidget(self._usage_card())
        root.addStretch()
        self._apply_style()

    def _rebuild(self) -> None:
        preserved = {
            "subs": self._subs_input.toPlainText(),
            "manual": self._manual_input.toPlainText(),
            "account": self._account_input.text(),
            "worker": self._worker_input.text(),
        }
        self._build()  # clears and reuses the existing layout
        self._subs_input.setPlainText(preserved["subs"])
        self._manual_input.setPlainText(preserved["manual"])
        self._account_input.setText(preserved["account"])
        self._worker_input.setText(preserved["worker"])
        self.refresh_view()

    def _banner(self, text: str, kind: str) -> QLabel:
        label = QLabel(text)
        label.setWordWrap(True)
        label.setObjectName(f"panelBanner_{kind}")
        label.setVisible(bool(text))
        return label

    def _card(self, title_fa: str, title_en: str) -> tuple[QFrame, QVBoxLayout]:
        frame = QFrame()
        frame.setObjectName("panelCard")
        layout = QVBoxLayout(frame)
        layout.setContentsMargins(16, 14, 16, 14)
        layout.setSpacing(8)
        if title_fa or title_en:
            title = QLabel(self.tr(title_fa, title_en))
            title.setObjectName("panelCardTitle")
            layout.addWidget(title)
        return frame, layout

    def _button(self, fa: str, en: str, handler, primary: bool = False,
                danger: bool = False) -> QPushButton:
        button = QPushButton(self.tr(fa, en))
        button.setObjectName("panelPrimary" if primary else
                             "panelDanger" if danger else "panelButton")
        button.setCursor(Qt.PointingHandCursor)
        button.clicked.connect(handler)
        return button

    def _ltr(self, widget: QWidget) -> QWidget:
        widget.setLayoutDirection(Qt.LeftToRight)
        return widget

    # -- cards ----------------------------------------------------------------------
    def _connect_card(self) -> QFrame:
        frame, layout = self._card("اتصال پنل", "TIP Panel connection")
        row = QHBoxLayout()
        self._connect_status = QLabel(self.tr("قطع است", "Disconnected"))
        self._connect_status.setObjectName("panelMuted")
        self._connect_status.setWordWrap(True)
        row.addWidget(self._connect_status, 1)
        self._connect_button = self._button(
            "اتصال", "Connect", self._toggle_connection, primary=True)
        row.addWidget(self._connect_button)
        layout.addLayout(row)
        return frame

    def _subscriptions_card(self) -> QFrame:
        frame, layout = self._card("لینک اشتراک", "Subscription link(s)")
        self._subs_input = QPlainTextEdit()
        self._ltr(self._subs_input)
        self._subs_input.setPlaceholderText(
            "https://…/sub/raw\nhttps://…/sub/warp")
        self._subs_input.setMaximumHeight(72)
        layout.addWidget(self._subs_input)
        row = QHBoxLayout()
        self._add_fetch_button = self._button(
            "افزودن و دریافت", "Add & fetch", self._add_and_fetch,
            primary=True)
        row.addWidget(self._add_fetch_button)
        self._refresh_button = self._button(
            "به‌روزرسانی", "Refresh", self._refresh_subscriptions)
        row.addWidget(self._refresh_button)
        row.addStretch()
        layout.addLayout(row)
        self._subs_list_layout = QVBoxLayout()
        self._subs_list_layout.setSpacing(6)
        layout.addLayout(self._subs_list_layout)
        return frame

    def _manual_card(self) -> QFrame:
        frame, layout = self._card("ورود دستی کانفیگ", "Import configs by hand")
        hint = QLabel(self.tr(
            "لینک‌های VLESS و Trojan و VMess و Shadowsocks یا WireGuard را "
            "(هر کدام در یک خط)، متن Base64 اشتراک، JSON اکس‌ری/سینگ‌باکس یا "
            "فایل WireGuard ‏.conf را بچسبانید. کانفیگ‌های دستی با "
            "به‌روزرسانی اشتراک پاک نمی‌شوند.",
            "Paste VLESS, Trojan, VMess, Shadowsocks or WireGuard links "
            "(one per line), a Base64 subscription blob, Xray/sing-box JSON, "
            "or a WireGuard .conf. Hand-imported configs stay even when "
            "subscriptions refresh."))
        hint.setObjectName("panelMuted")
        hint.setWordWrap(True)
        layout.addWidget(hint)
        self._manual_input = QPlainTextEdit()
        self._ltr(self._manual_input)
        self._manual_input.setPlaceholderText("vless://…\ntrojan://…")
        self._manual_input.setMaximumHeight(110)
        layout.addWidget(self._manual_input)
        row = QHBoxLayout()
        row.addWidget(self._button("وارد کردن", "Import",
                                   self._import_manual, primary=True))
        self._clear_manual_button = self._button(
            "حذف دستی‌ها", "Delete hand-imported", self._clear_manual,
            danger=True)
        row.addWidget(self._clear_manual_button)
        row.addStretch()
        layout.addLayout(row)
        return frame

    def _configs_card(self) -> QFrame:
        frame, layout = self._card("", "")
        self._configs_title = QLabel()
        self._configs_title.setObjectName("panelCardTitle")
        layout.addWidget(self._configs_title)
        self._configs_empty = QLabel(self.tr(
            "هنوز کانفیگی نیست. بالا لینک اشتراک اضافه کنید یا کانفیگ "
            "بچسبانید.",
            "No configs yet. Add a subscription link or paste configs above."))
        self._configs_empty.setObjectName("panelMuted")
        self._configs_empty.setWordWrap(True)
        layout.addWidget(self._configs_empty)
        self._config_list = QListWidget()
        self._ltr(self._config_list)
        self._config_list.setMinimumHeight(180)
        self._config_list.setMaximumHeight(360)
        self._config_list.itemClicked.connect(self._on_config_clicked)
        layout.addWidget(self._config_list)
        warning = QLabel(self.tr(
            "کانفیگ‌های خروجی داخلشان اطلاعات ورود (کلید و گذرواژه) هست. هر "
            "کس آن را داشته باشد می‌تواند از پنل شما استفاده کند.",
            "Exported configs contain credentials (keys and passwords). "
            "Anyone holding one can use your panel."))
        warning.setObjectName("panelAmber")
        warning.setWordWrap(True)
        layout.addWidget(warning)
        row = QHBoxLayout()
        row.addWidget(self._button("کپی انتخاب‌شده", "Copy selected",
                                   self._copy_selected))
        row.addWidget(self._button("اشتراک انتخاب‌شده (ذخیره فایل)",
                                   "Share selected (save file)",
                                   self._share_selected))
        self._delete_manual_button = self._button(
            "حذف دستی انتخاب‌شده", "Delete selected manual",
            self._delete_selected_manual, danger=True)
        row.addWidget(self._delete_manual_button)
        row.addStretch()
        layout.addLayout(row)
        row2 = QHBoxLayout()
        row2.addWidget(self._button("کپی همه", "Copy all", self._copy_all))
        row2.addWidget(self._button("کپی همه (Base64)", "Copy all (Base64)",
                                    self._copy_all_base64))
        row2.addWidget(self._button("ذخیره همه در فایل", "Save all to file",
                                    self._save_all))
        row2.addStretch()
        layout.addLayout(row2)
        return frame

    def _usage_card(self) -> QFrame:
        frame, layout = self._card("مصرف ورکر (اختیاری)",
                                   "Worker usage (optional)")
        hint = QLabel(self.tr(
            "با توکن API کلودفلر و شناسهٔ حساب، درخواست‌های ورکر در ۲۴ ساعت "
            "گذشته در برابر سقف رایگان روزانهٔ ۱۰۰ هزار نمایش داده می‌شود. "
            "توکن فقط روی همین دستگاه می‌ماند و فقط به کلودفلر ارسال می‌شود.",
            "With a Cloudflare API token + account ID, worker requests in "
            "the last 24h are shown against the 100K free daily cap. The "
            "token stays on this device and is only sent to Cloudflare."))
        hint.setObjectName("panelMuted")
        hint.setWordWrap(True)
        layout.addWidget(hint)
        state = self._store.snapshot()
        self._account_input = QLineEdit(state.cf_account_id)
        self._ltr(self._account_input)
        self._account_input.setPlaceholderText(
            self.tr("شناسهٔ حساب", "Account ID"))
        layout.addWidget(self._account_input)
        self._worker_input = QLineEdit(state.cf_worker_name)
        self._ltr(self._worker_input)
        self._worker_input.setPlaceholderText(
            self.tr("نام ورکر (اختیاری)", "Worker name (optional)"))
        layout.addWidget(self._worker_input)
        self._token_input = QLineEdit()
        self._ltr(self._token_input)
        self._token_input.setEchoMode(QLineEdit.Password)
        layout.addWidget(self._token_input)
        row = QHBoxLayout()
        self._usage_button = self._button(
            "ذخیره و بررسی مصرف", "Save & check usage", self._save_usage,
            primary=True)
        row.addWidget(self._usage_button)
        self._remove_token_button = self._button(
            "حذف توکن", "Remove token", self._remove_token, danger=True)
        row.addWidget(self._remove_token_button)
        row.addStretch()
        layout.addLayout(row)
        self._usage_label = QLabel()
        self._usage_label.setObjectName("panelMuted")
        self._usage_label.setWordWrap(True)
        layout.addWidget(self._usage_label)
        self._usage_bar = QProgressBar()
        self._usage_bar.setRange(0, pe.FREE_DAILY_CAP)
        self._usage_bar.setTextVisible(False)
        layout.addWidget(self._usage_bar)
        return frame

    # -- view refresh -------------------------------------------------------------
    def refresh_view(self) -> None:
        state = self._store.snapshot()
        # Setup banner (routed here unconfigured, Android showSetupHint).
        show_setup = self._show_setup_hint and not state.configs
        self._setup_banner.setText(self.tr(
            "پنل اول به کانفیگ نیاز دارد: لینک اشتراک پنل را پایین اضافه "
            "کنید یا کانفیگ‌ها را دستی بچسبانید. بعد یکی را انتخاب کنید و "
            "وصل شوید.",
            "Panel needs a config first: add your panel subscription link "
            "below, or paste configs by hand. Then pick one and connect."))
        self._setup_banner.setVisible(show_setup)
        self._refresh_notice()
        self._refresh_status_banner()
        self._refresh_connect_button()
        # Subscriptions (display URL is query-stripped; HTTP gets amber).
        while self._subs_list_layout.count():
            item = self._subs_list_layout.takeAt(0)
            widget = item.widget()
            if widget is not None:
                widget.deleteLater()
        for sub in state.subscriptions:
            self._subs_list_layout.addWidget(self._subscription_row(sub))
        self._refresh_button.setEnabled(
            bool(state.subscriptions) and not state.refreshing)
        self._add_fetch_button.setEnabled(not state.refreshing)
        if state.refresh_error:
            self._set_notice(_redact(state.refresh_error), "red")
        # Configs.
        self._configs_title.setText(self.tr(
            f"کانفیگ‌ها ({len(state.configs)})",
            f"Configs ({len(state.configs)})"))
        self._configs_empty.setVisible(not state.configs)
        self._config_list.setVisible(bool(state.configs))
        self._config_list.clear()
        selected = state.selected_config
        palette = self._palette()
        for config in state.configs:
            is_selected = selected is not None and config.id == selected.id
            manual = " · manual" if config.is_manual else ""
            check = "  ✓" if is_selected else ""
            item = QListWidgetItem(
                f"{config.badge:<7} {config.name} — "
                f"{config.endpoint_label}{manual}{check}")
            item.setData(Qt.UserRole, config.id)
            item.setToolTip(f"{config.badge} · {config.endpoint_label}")
            if is_selected:
                font = QFont(item.font())
                font.setBold(True)
                item.setFont(font)
                item.setBackground(QColor(palette["accent"]).lighter(160)
                                   if not self._dark else
                                   QColor(33, 150, 243, 46))
            self._config_list.addItem(item)
            if is_selected:
                self._config_list.setCurrentItem(item)
        has_manual = any(c.is_manual for c in state.configs)
        self._clear_manual_button.setVisible(has_manual)
        self._delete_manual_button.setEnabled(
            selected is not None and selected.is_manual)
        # Usage card.
        self._token_input.setPlaceholderText(
            self.tr("توکن API (ذخیره‌شده — برای جایگزینی بچسبانید)",
                    "API token (saved — paste to replace)")
            if state.has_cf_token else self.tr("توکن API", "API token"))
        self._remove_token_button.setVisible(state.has_cf_token)
        self._usage_button.setEnabled(not state.usage_loading)
        usage = state.usage
        if state.usage_error:
            self._usage_label.setText(_redact(state.usage_error))
            self._usage_bar.setVisible(False)
        elif usage is not None and state.has_cf_token and state.cf_account_id:
            worker = (f" · this worker {usage.worker_requests_24h:,}"
                      if usage.worker_requests_24h > 0 else "")
            self._usage_label.setText(self.tr(
                f"{usage.total_requests_24h:,} از {pe.FREE_DAILY_CAP:,} "
                "درخواست (۲۴ ساعت)",
                f"{usage.total_requests_24h:,} / {pe.FREE_DAILY_CAP:,} "
                f"requests (24h){worker}"))
            self._usage_bar.setValue(
                min(pe.FREE_DAILY_CAP, usage.total_requests_24h))
            self._usage_bar.setVisible(True)
        else:
            self._usage_label.setText("")
            self._usage_bar.setVisible(False)
        configured = bool(state.configs)
        if configured != self._last_configured:
            self._last_configured = configured
            self.configured_changed.emit(configured)

    def _subscription_row(self, sub: pe.PanelSubscription) -> QWidget:
        row_widget = QWidget()
        row = QHBoxLayout(row_widget)
        row.setContentsMargins(0, 2, 0, 2)
        column = QVBoxLayout()
        column.setSpacing(1)
        url_label = QLabel(sub.display_url)
        url_label.setLayoutDirection(Qt.LeftToRight)
        url_label.setObjectName("panelSubUrl")
        column.addWidget(url_label)
        if sub.last_error:
            detail = _redact(sub.last_error)
        elif sub.last_fetched_at > 0:
            when = time.strftime("%Y-%m-%d %H:%M",
                                 time.localtime(sub.last_fetched_at))
            detail = self.tr(f"{sub.config_count} کانفیگ · {when}",
                             f"{sub.config_count} configs · {when}")
        else:
            detail = self.tr("هنوز دریافت نشده", "Not fetched yet")
        detail_label = QLabel(detail)
        detail_label.setObjectName(
            "panelRed" if sub.last_error else "panelMuted")
        column.addWidget(detail_label)
        if sub.is_plain_http:
            http_label = QLabel(self.tr(
                "⚠ HTTP ساده — لینک بدون رمزنگاری ارسال می‌شود",
                "⚠ Plain HTTP — the link travels unencrypted"))
            http_label.setObjectName("panelAmber")
            column.addWidget(http_label)
        row.addLayout(column, 1)
        delete = self._button("حذف", "Remove",
                              lambda _checked=False, url=sub.url:
                              self._remove_subscription(url),
                              danger=True)
        row.addWidget(delete)
        return row_widget

    def _refresh_notice(self) -> None:
        text, kind = self._notice
        self._notice_label.setText(text)
        self._notice_label.setObjectName(f"panelBanner_{kind}")
        self._notice_label.setVisible(bool(text))
        self._notice_label.style().unpolish(self._notice_label)
        self._notice_label.style().polish(self._notice_label)

    def _refresh_status_banner(self) -> None:
        fa, en = self._status_text
        connected = self._phase == "connected"
        self._status_banner.setText(self.tr(fa, en) if (fa or en) else "")
        self._status_banner.setVisible(connected and bool(fa or en))

    def _refresh_connect_button(self) -> None:
        connected = self._coordinator.connected or self._phase == "connected"
        self._connect_button.setText(
            self.tr("قطع اتصال", "Disconnect") if connected
            else self.tr("اتصال", "Connect"))
        self._connect_button.setEnabled(not self._busy)
        fa, en = self._status_text
        if fa or en:
            self._connect_status.setText(self.tr(fa, en))
        elif connected:
            self._connect_status.setText(self.tr("متصل است", "Connected"))
        else:
            selected = self.selected_config()
            if selected is None:
                self._connect_status.setText(self.tr(
                    "کانفیگی نیست — اول اشتراک یا کانفیگ دستی اضافه کنید.",
                    "No config yet — add a subscription or paste configs."))
            else:
                self._connect_status.setText(self.tr(
                    f"قطع است · انتخاب‌شده: {selected.badge} · {selected.name}",
                    f"Disconnected · selected: {selected.badge} · "
                    f"{selected.name}"))

    def showEvent(self, event) -> None:  # noqa: N802 - Qt naming
        super().showEvent(event)
        self.refresh_view()
        # Auto-refresh stale subscriptions (>6h) when the page opens.
        if pe.is_stale(self._store.snapshot()) and \
                time.time() - self._last_auto_refresh > 60:
            self._last_auto_refresh = time.time()
            self._run_refresh()

    # -- actions ---------------------------------------------------------------------
    def _run_thread(self, work, action: str) -> None:
        def run() -> None:
            try:
                payload = work()
            except Exception as error:  # noqa: BLE001
                payload = ("error", _redact(str(error)))
            self._action_signal.emit(action, payload)

        threading.Thread(target=run, daemon=True,
                         name=f"panel-{action}").start()

    def _add_and_fetch(self) -> None:
        text = self._subs_input.toPlainText()
        lines = [line.strip() for line in text.splitlines() if line.strip()]
        added, invalid = pe.add_subscriptions(self._store, text)
        if not added:
            self._set_notice(self.tr(
                "این شبیه لینک اشتراک نیست.",
                "That does not look like a subscription link."), "red")
            return
        self._subs_input.clear()
        if any(line.lower().startswith("http://") for line in lines):
            self._set_notice(self.tr(
                "⚠ لینک HTTP ساده بدون رمزنگاری ارسال می‌شود.",
                "⚠ Plain HTTP link travels unencrypted."), "amber")
        elif invalid:
            self._set_notice(self.tr(
                f"{invalid} خط نامعتبر رد شد.",
                f"{invalid} invalid line(s) skipped."), "amber")
        self.refresh_view()
        self._run_refresh()

    def _refresh_subscriptions(self) -> None:
        self._run_refresh()

    def _run_refresh(self) -> None:
        self._set_notice(self.tr("در حال دریافت اشتراک…",
                                 "Fetching subscription…"), "info")

        def work():
            state = pe.refresh_subscriptions(self._store, self._log)
            return ("ok", len(state.configs), state.refresh_error)

        self._run_thread(work, "refresh")

    def _remove_subscription(self, url: str) -> None:
        pe.remove_subscription(self._store, url)
        self._set_notice(self.tr("اشتراک حذف شد.", "Subscription removed."),
                         "info")
        self.configs_changed.emit()
        self.refresh_view()

    def _import_manual(self) -> None:
        text = self._manual_input.toPlainText()
        if not text.strip():
            return
        added, invalid = pe.import_manual(self._store, text, self._log)
        if added > 0:
            self._manual_input.clear()
            self._set_notice(self.tr(
                f"{added} کانفیگ وارد شد"
                + (f" · {invalid} رد شد" if invalid else ""),
                f"Imported {added} config(s)"
                + (f" · {invalid} skipped" if invalid else "")), "green")
            self.configs_changed.emit()
        else:
            self._set_notice(self.tr(
                "کانفیگ قابل‌استفاده‌ای در این متن پیدا نشد.",
                "No usable config found in that text."), "red")
        self.refresh_view()

    def _clear_manual(self) -> None:
        pe.clear_manual(self._store)
        self._set_notice(self.tr("کانفیگ‌های دستی حذف شدند.",
                                 "Hand-imported configs deleted."), "info")
        self.configs_changed.emit()
        self.refresh_view()

    def _on_config_clicked(self, item: QListWidgetItem) -> None:
        config_id = str(item.data(Qt.UserRole) or "")
        if config_id and pe.select_config(self._store, config_id):
            self.selection_changed.emit(config_id)
            self.refresh_view()

    def _current_config(self) -> pe.PanelConfig | None:
        item = self._config_list.currentItem()
        if item is not None:
            config_id = str(item.data(Qt.UserRole) or "")
            for config in self._store.snapshot().configs:
                if config.id == config_id:
                    return config
        return self.selected_config()

    def _copy_to_clipboard(self, text: str, notice_fa: str,
                           notice_en: str) -> None:
        clipboard = QApplication.clipboard()
        if clipboard is not None:
            clipboard.setText(text)
        self._set_notice(self.tr(notice_fa, notice_en), "green")

    def _copy_selected(self) -> None:
        config = self._current_config()
        if config is None:
            return
        self._copy_to_clipboard(
            pe.export_text([config]),
            "کانفیگ کپی شد. داخلش اطلاعات ورود هست؛ فقط به آدم‌های "
            "مورداعتماد بدهید.",
            "Config copied. It contains credentials — share it only with "
            "people you trust.")

    def _share_selected(self) -> None:
        config = self._current_config()
        if config is not None:
            self._save_to_file(pe.export_text([config]),
                               "tipstopnetwork-panel-config.txt")

    def _delete_selected_manual(self) -> None:
        config = self._current_config()
        if config is None or not config.is_manual:
            return
        pe.remove_manual_config(self._store, config.id)
        self._set_notice(self.tr("کانفیگ دستی حذف شد.",
                                 "Hand-imported config deleted."), "info")
        self.configs_changed.emit()
        self.refresh_view()

    def _copy_all(self) -> None:
        configs = self._store.snapshot().configs
        if configs:
            self._copy_to_clipboard(
                pe.export_text(configs),
                f"هر {len(configs)} کانفیگ کپی شد. داخلشان اطلاعات ورود هست.",
                f"All {len(configs)} configs copied. They contain "
                "credentials.")

    def _copy_all_base64(self) -> None:
        configs = self._store.snapshot().configs
        if configs:
            self._copy_to_clipboard(
                pe.export_base64(configs),
                "همهٔ کانفیگ‌ها به‌صورت متن اشتراک Base64 کپی شد.",
                "All configs copied as Base64 subscription text.")

    def _save_all(self) -> None:
        configs = self._store.snapshot().configs
        if configs:
            self._save_to_file(pe.export_text(configs),
                               "tipstopnetwork-panel-configs.txt")

    def _save_to_file(self, text: str, suggested_name: str) -> None:
        path, _filter = QFileDialog.getSaveFileName(
            self, self.tr("ذخیره کانفیگ‌ها", "Save configs"),
            suggested_name, "Text files (*.txt);;All files (*)")
        if not path:
            return
        try:
            with open(path, "w", encoding="utf-8") as handle:
                handle.write(text + "\n")
        except OSError as error:
            self._set_notice(_redact(str(error)), "red")
            return
        self._set_notice(self.tr(
            "در فایل ذخیره شد. داخلش اطلاعات ورود هست؛ با احتیاط نگه دارید.",
            "Saved to file. It contains credentials — keep it safe."),
            "green")

    def _save_usage(self) -> None:
        account = self._account_input.text().strip()
        worker = self._worker_input.text().strip()
        token = self._token_input.text().strip()
        self._store.update(lambda s: replace(
            s, cf_account_id=account, cf_worker_name=worker))
        if token:
            self._store.save_cf_token(token)
            self._token_input.clear()
        self.refresh_view()

        def work():
            state = pe.refresh_usage(self._store, self._log)
            return ("ok", state.usage_error)

        self._run_thread(work, "usage")

    def _remove_token(self) -> None:
        self._store.save_cf_token("")
        self._token_input.clear()
        self._set_notice(self.tr("توکن حذف شد.", "Token removed."), "info")
        self.refresh_view()

    def _toggle_connection(self) -> None:
        if self._coordinator.connected or self._phase == "connected":
            if self._manage_connection:
                self.stop_connection()
            else:
                self.disconnect_requested.emit()
            return
        if not self.is_configured():
            self._show_setup_hint = True
            self._set_notice(self.tr(
                "پنل اول به کانفیگ نیاز دارد: لینک اشتراک را اضافه کنید یا "
                "کانفیگ دستی بچسبانید.",
                "Panel needs a config first: add a subscription link or "
                "paste configs by hand."), "amber")
            self.refresh_view()
            return
        if self._manage_connection:
            self.start_connection()
        else:
            # Parent enforces the one-engine rule, then calls
            # start_connection() (or drives its own coordinator and
            # reports back through set_connection_state()).
            self.connect_requested.emit()

    # -- signal handlers ----------------------------------------------------------------
    def _on_status(self, phase: str, fa: str, en: str) -> None:
        self._apply_status(phase, fa, en, emit=True)

    def _apply_status(self, phase: str, fa: str, en: str, *,
                      emit: bool) -> None:
        self._phase = phase
        self._status_text = (fa, en)
        if phase in ("connected", "disconnected", "error"):
            self._busy = False
        if phase == "error" and (fa or en):
            self._set_notice(_redact(self.tr(fa, en)), "red")
        self._refresh_status_banner()
        self._refresh_connect_button()
        if emit:
            self.status_changed.emit(phase, fa, en)

    def _on_action(self, action: str, payload: object) -> None:
        if action == "connect_done":
            self._busy = False
            self._refresh_connect_button()
            return
        if isinstance(payload, tuple) and payload and payload[0] == "error":
            self._set_notice(str(payload[1]), "red")
            self.refresh_view()
            return
        if action == "refresh":
            _ok, count, error = payload  # type: ignore[misc]
            if error:
                self._set_notice(_redact(str(error)), "red")
            else:
                self._set_notice(self.tr(
                    f"اشتراک به‌روز شد · {count} کانفیگ",
                    f"Subscription refreshed · {count} configs"), "green")
            self.configs_changed.emit()
        elif action == "usage":
            _ok, error = payload  # type: ignore[misc]
            if error:
                self._set_notice(_redact(str(error)), "red")
        self.refresh_view()

    # -- styling ---------------------------------------------------------------------------
    def _apply_style(self) -> None:
        p = self._palette()
        self.setStyleSheet(f"""
            QWidget#panelPage {{ background: {p["bg"]}; color: {p["text"]}; }}
            QScrollArea {{ background: transparent; border: none; }}
            QScrollArea > QWidget > QWidget {{ background: transparent; }}
            QLabel {{ color: {p["text"]}; background: transparent; }}
            QLabel#panelTitle {{ font-size: 22px; font-weight: 700; }}
            QLabel#panelCardTitle {{ font-size: 14px; font-weight: 600; }}
            QLabel#panelMuted {{ color: {p["muted"]}; font-size: 12px; }}
            QLabel#panelAmber {{ color: {p["amber"]}; font-size: 12px; }}
            QLabel#panelRed {{ color: {p["red"]}; font-size: 12px; }}
            QLabel#panelSubUrl {{ font-size: 12px; }}
            QFrame#panelCard {{
                background: qlineargradient(x1:0,y1:0,x2:1,y2:1,
                    stop:0 {p["surface"]}, stop:1 {p["bg"]});
                border: 1px solid {p["border"]};
                border-radius: 22px;
            }}
            QLabel#panelBanner_info, QLabel#panelBanner_amber,
            QLabel#panelBanner_green, QLabel#panelBanner_red {{
                border-radius: 12px; padding: 10px 12px; font-size: 12px;
                background: {p["surface"]}; border: 1px solid {p["border"]};
            }}
            QLabel#panelBanner_amber {{ color: {p["amber"]};
                border-color: {p["amber"]}; }}
            QLabel#panelBanner_green {{ color: {p["green"]};
                border-color: {p["green"]}; }}
            QLabel#panelBanner_red {{ color: {p["red"]};
                border-color: {p["red"]}; }}
            QPlainTextEdit, QLineEdit, QListWidget {{
                background: {p["input"]}; color: {p["text"]};
                border: 1px solid {p["border"]}; border-radius: 10px;
                padding: 6px 8px; font-size: 12px;
            }}
            QListWidget::item {{ padding: 6px 8px; border-radius: 8px; }}
            QListWidget::item:selected {{ background: {p["selected"]};
                color: {p["text"]}; }}
            QPushButton {{
                border-radius: 999px; padding: 7px 16px; font-size: 12px;
                font-weight: 600;
            }}
            QPushButton#panelPrimary {{ background: {p["accent"]};
                color: {p["on_accent"]}; border: 1px solid {p["accent"]}; }}
            QPushButton#panelButton {{ background: transparent;
                color: {p["accent"]}; border: 1px solid {p["border"]}; }}
            QPushButton#panelDanger {{ background: transparent;
                color: {p["red"]}; border: 1px solid {p["border"]}; }}
            QPushButton:disabled {{ color: {p["muted"]};
                border-color: {p["border"]}; }}
            QProgressBar {{ background: {p["input"]};
                border: 1px solid {p["border"]}; border-radius: 6px;
                height: 10px; }}
            QProgressBar::chunk {{ background: {p["accent"]};
                border-radius: 6px; }}
        """)


# Android-name alias for parent wiring convenience.
PanelSettingsPanel = PanelConfigsPage

__all__ = ["PanelConfigsPage", "PanelSettingsPanel", "is_configured"]
