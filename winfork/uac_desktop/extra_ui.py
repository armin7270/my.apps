"""Extra Engines page — Tor + WebTunnel, Geph.

The two engines merged from the Blackdey feature set, presented as cards
in the fork's own design language. Each card owns one coordinator (see
``uac_desktop/extra/``); connections run on worker threads and report
through a Qt signal. Only one extra engine may hold the Windows system
proxy at a time — the page enforces that, mirroring the built-in engines'
"two engines never run at once" rule.
"""
from __future__ import annotations

import threading

from PySide6.QtCore import Qt, Signal
from PySide6.QtWidgets import (QApplication, QCheckBox, QComboBox, QFileDialog,
                               QFrame, QHBoxLayout, QLabel, QLineEdit, QListWidget,
                               QPlainTextEdit, QPushButton, QScrollArea, QVBoxLayout,
                               QWidget)

from .auto_ui import AutoSettingsWidget
from .extra import ENGINE_GEPH, ENGINE_TOR
from .bpb_ui import BpbSettingsWidget
from .panel_engine import ENGINE_PANEL, PanelCoordinator
from .panel_ui import PanelConfigsPage
from .ssh_engine import ENGINE_SSH, SshCoordinator, SshSettingsWidget
from .extra.common import EngineError
from .extra.geph import GephCoordinator, create_free_account, fetch_exit_countries
from .extra.store import STORE
from .extra.torengine import TorCoordinator


class _Card:
    def __init__(self, engine: str, frame: QFrame, status: QLabel,
                 connect_btn: QPushButton) -> None:
        self.engine = engine
        self.frame = frame
        self.status = status
        self.connect_btn = connect_btn
        self.phase = "disconnected"


class ExtraEnginesPage(QWidget):
    _status_signal = Signal(str, str, str, str)  # engine, phase, fa, en
    _action_signal = Signal(str, object)        # action, payload

    def __init__(self, window) -> None:
        super().__init__(window)
        self._window = window
        self._status_signal.connect(self._on_status)
        self._action_signal.connect(self._on_action)
        self._active: str | None = None
        self._coordinators = {
            ENGINE_TOR: TorCoordinator(on_log=self._log),
            ENGINE_GEPH: GephCoordinator(on_log=self._log),
            ENGINE_PANEL: PanelCoordinator(on_log=self._log),
            ENGINE_SSH: SshCoordinator(on_log=self._log),
        }
        self.panel_page: PanelConfigsPage | None = None
        self._cards: dict[str, _Card] = {}
        self._build()

    # -- helpers ------------------------------------------------------------
    def tr(self, fa: str, en: str) -> str:
        return en if getattr(self._window, "language", "fa") == "en" else fa

    def _log(self, text: str) -> None:
        bridge = getattr(self._window, "bridge", None)
        if bridge is not None and hasattr(bridge, "log"):
            try:
                bridge.log.emit(text)
            except Exception:
                pass

    def _emit(self, engine: str):
        def status(phase: str, fa: str, en: str) -> None:
            self._status_signal.emit(engine, phase, fa, en)
        return status

    # -- layout ---------------------------------------------------------------
    def _build(self) -> None:
        scroll = QScrollArea(self)
        scroll.setWidgetResizable(True)
        outer = QVBoxLayout(self)
        outer.setContentsMargins(0, 0, 0, 0)
        outer.addWidget(scroll)
        body = QWidget()
        scroll.setWidget(body)
        root = QVBoxLayout(body)
        root.setContentsMargins(28, 24, 28, 24)
        root.setSpacing(14)

        title = QLabel(self.tr("موتورهای بیشتر", "More Engines"))
        title.setObjectName("pageTitle")
        root.addWidget(title)
        intro = QLabel(self.tr(
            "موتورهای Tor + WebTunnel و Geph و TIP Panel و TIP SSH. در هر لحظه فقط یکی از این موتورها می‌تواند وصل باشد.",
            "Tor + WebTunnel, Geph, TIP Panel and TIP SSH engines. Only one of them can be connected at a time."))
        intro.setWordWrap(True)
        root.addWidget(intro)

        root.addWidget(self._auto_card())
        root.addWidget(self._tor_card())
        root.addWidget(self._geph_card())
        root.addWidget(self._panel_card())
        root.addWidget(self._ssh_card())
        root.addWidget(self._bpb_card())
        root.addStretch()

    def _auto_card(self) -> QFrame:
        frame = QFrame()
        frame.setObjectName("extraEngineCard")
        layout = QVBoxLayout(frame)
        layout.setContentsMargins(16, 14, 16, 14)
        layout.setSpacing(8)
        title = QLabel(self.tr("تنظیمات خودکار", "Auto settings"))
        title.setObjectName("extraEngineTitle")
        layout.addWidget(title)
        language = getattr(self._window, "language", "fa")

        def _toggle(on: bool) -> None:
            setter = getattr(self._window, "_set_auto_mode", None)
            if callable(setter):
                setter(bool(on))

        def _lock_changed(_code: str) -> None:
            sync = getattr(self._window, "_sync_engine_switch", None)
            if callable(sync):
                sync()

        def _busy() -> bool:
            checker = getattr(self._window, "_engine_busy", None)
            try:
                return bool(checker()) if callable(checker) else False
            except Exception:
                return False

        self.auto_settings = AutoSettingsWidget(
            self, language=language, on_toggle=_toggle,
            on_lock_changed=_lock_changed, is_busy=_busy)
        layout.addWidget(self.auto_settings)
        return frame

    def _card_shell(self, engine: str, title_fa: str, title_en: str,
                    desc_fa: str, desc_en: str) -> tuple[QFrame, QVBoxLayout, _Card]:
        frame = QFrame()
        frame.setObjectName("extraEngineCard")
        layout = QVBoxLayout(frame)
        layout.setContentsMargins(16, 14, 16, 14)
        layout.setSpacing(8)
        header = QHBoxLayout()
        title = QLabel(self.tr(title_fa, title_en))
        title.setObjectName("extraEngineTitle")
        header.addWidget(title, 1)
        status = QLabel(self.tr("قطع است", "Disconnected"))
        status.setObjectName("extraEngineStatus")
        header.addWidget(status)
        connect_btn = QPushButton(self.tr("اتصال", "Connect"))
        connect_btn.setObjectName("extraConnectButton")
        connect_btn.setCursor(Qt.PointingHandCursor)
        connect_btn.clicked.connect(lambda: self._toggle(engine))
        header.addWidget(connect_btn)
        layout.addLayout(header)
        desc = QLabel(self.tr(desc_fa, desc_en))
        desc.setWordWrap(True)
        desc.setObjectName("extraEngineDesc")
        layout.addWidget(desc)
        card = _Card(engine, frame, status, connect_btn)
        self._cards[engine] = card
        return frame, layout, card

    # -- Tor ------------------------------------------------------------------
    def _tor_card(self) -> QFrame:
        frame, layout, _card = self._card_shell(
            ENGINE_TOR, "Tor + WebTunnel", "Tor + WebTunnel",
            "شبکه تور از روی پل‌های WebTunnel. پل‌های خودتان را بچسبانید یا از فهرست داخلی استفاده کنید.",
            "The Tor network over WebTunnel bridges. Paste your own bridges or use the built-in list.")
        settings = STORE.section(ENGINE_TOR)
        self.tor_bridges = QPlainTextEdit()
        self.tor_bridges.setPlaceholderText("webtunnel 1.2.3.4:443 …")
        self.tor_bridges.setPlainText(str(settings.get("bridges", "")))
        self.tor_bridges.setMaximumHeight(90)
        layout.addWidget(self.tor_bridges)
        self.tor_builtin = QCheckBox(self.tr("استفاده از پل‌های داخلی", "Use the built-in bridges"))
        self.tor_builtin.setChecked(bool(settings.get("use_builtin_bridges", True)))
        layout.addWidget(self.tor_builtin)
        return frame

    def _geph_card(self) -> QFrame:
        frame, layout, _card = self._card_shell(
            ENGINE_GEPH, "Geph", "Geph",
            "شبکه Geph. حساب رایگان ناشناس بسازید یا با کد حساب خودتان وارد شوید و کشور خروجی را انتخاب کنید.",
            "The Geph network. Create a free anonymous account or sign in with your account code and pick an exit country.")
        settings = STORE.section(ENGINE_GEPH)
        self.geph_secret = QLineEdit(str(settings.get("secret", "")))
        self.geph_secret.setEchoMode(QLineEdit.Password)
        self.geph_secret.setPlaceholderText(self.tr("کد حساب Geph", "Geph account code"))
        layout.addWidget(self.geph_secret)
        row = QHBoxLayout()
        create_btn = QPushButton(self.tr("ساخت حساب رایگان", "Create free account"))
        create_btn.clicked.connect(self._geph_create_account)
        row.addWidget(create_btn)
        exits_btn = QPushButton(self.tr("دریافت فهرست خروجی‌ها", "Load exit list"))
        exits_btn.clicked.connect(self._geph_load_exits)
        row.addWidget(exits_btn)
        self.geph_country = QComboBox()
        self.geph_country.setEditable(True)
        self.geph_country.addItem(self.tr("خودکار", "Auto"), "")
        saved = str(settings.get("country", ""))
        if saved:
            self.geph_country.addItem(saved, saved)
            self.geph_country.setCurrentIndex(1)
        row.addWidget(self.geph_country, 1)
        layout.addLayout(row)
        return frame

    # -- TIP Panel ------------------------------------------------------------
    def _panel_card(self) -> QFrame:
        frame, layout, _card = self._card_shell(
            ENGINE_PANEL, "کانفیگ‌های پنل", "Panel configs",
            "اشتراک پنل کلودفلر خودت (VLESS/Trojan/WARP) یا ورود دستی کانفیگ‌ها.",
            "Your Cloudflare panel subscription (VLESS/Trojan/WARP) or manual config import.")
        language = getattr(self._window, "language", "fa")
        self.panel_page = PanelConfigsPage(
            self, coordinator=self._coordinators[ENGINE_PANEL],
            manage_connection=False)
        try:
            self.panel_page.set_language(language)
        except Exception:
            pass
        self.panel_page.connect_requested.connect(
            lambda: self._toggle(ENGINE_PANEL))
        self.panel_page.disconnect_requested.connect(
            lambda: self._toggle(ENGINE_PANEL))
        layout.addWidget(self.panel_page)
        return frame

    # -- BPB package ------------------------------------------------------------
    def _bpb_card(self) -> QFrame:
        frame = QFrame()
        frame.setObjectName("extraEngineCard")
        layout = QVBoxLayout(frame)
        layout.setContentsMargins(16, 14, 16, 14)
        layout.setSpacing(8)
        title = QLabel(self.tr(
            "تنظیمات BPB (فرگمنت، نویز، تحریم، مسدودسازی، زنجیره)",
            "BPB settings (fragment, noise, sanction, block, chain)"))
        title.setObjectName("extraEngineTitle")
        layout.addWidget(title)
        language = getattr(self._window, "language", "fa")
        self.bpb_settings = BpbSettingsWidget(self, language=language)
        layout.addWidget(self.bpb_settings)
        return frame

    def set_language(self, language: str) -> None:
        for widget in (getattr(self, "auto_settings", None),
                       getattr(self, "bpb_settings", None),
                       getattr(self, "panel_page", None),
                       getattr(self, "ssh_settings", None)):
            setter = getattr(widget, "set_language", None)
            if callable(setter):
                try:
                    setter(language)
                except Exception:
                    pass

    # -- TIP SSH --------------------------------------------------------------
    def _ssh_card(self) -> QFrame:
        frame, layout, _card = self._card_shell(
            ENGINE_SSH, "TIP SSH", "TIP SSH",
            "تونل SSH از سرور خودت. اول سرور و نام کاربری را وارد کن.",
            "SSH tunnel via your own server. Add host and username first.")
        language = getattr(self._window, "language", "fa")
        self.ssh_settings = SshSettingsWidget(self, language=language)
        layout.addWidget(self.ssh_settings)
        return frame

    def _geph_create_account(self) -> None:
        card = self._cards[ENGINE_GEPH]
        card.status.setText(self.tr("در حال ساخت حساب رایگان…", "Creating a free account…"))

        def work() -> None:
            try:
                secret = create_free_account(
                    lambda p: self._status_signal.emit(
                        ENGINE_GEPH, "starting",
                        f"در حال ساخت حساب… {int(p * 100)}٪", f"Creating account… {int(p * 100)}%"))
                self._action_signal.emit("geph_secret", secret)
            except Exception as exc:  # noqa: BLE001
                self._action_signal.emit("geph_error", str(exc))

        threading.Thread(target=work, daemon=True).start()

    def _geph_load_exits(self) -> None:
        secret = self.geph_secret.text().strip()

        def work() -> None:
            try:
                exits = fetch_exit_countries(secret)
                self._action_signal.emit("geph_exits", exits)
            except Exception as exc:  # noqa: BLE001
                self._action_signal.emit("geph_error", str(exc))

        threading.Thread(target=work, daemon=True).start()

    # -- connect / disconnect ---------------------------------------------------
    def _save_card_settings(self, engine: str) -> None:
        if engine == ENGINE_TOR:
            settings = STORE.section(ENGINE_TOR)
            settings["bridges"] = self.tor_bridges.toPlainText()
            settings["use_builtin_bridges"] = self.tor_builtin.isChecked()
        elif engine == ENGINE_GEPH:
            settings = STORE.section(ENGINE_GEPH)
            settings["secret"] = self.geph_secret.text().strip()
            settings["country"] = str(self.geph_country.currentData() or
                                      self.geph_country.currentText()).strip()
            if settings["country"] in ("Auto", "خودکار"):
                settings["country"] = ""
        STORE.save()

    def _toggle(self, engine: str) -> None:
        card = self._cards[engine]
        coordinator = self._coordinators[engine]
        if coordinator.connected:
            card.connect_btn.setEnabled(False)
            threading.Thread(target=self._run_stop, args=(engine,), daemon=True).start()
            return
        if self._active is not None and self._active != engine:
            card.status.setText(self.tr(
                "اول موتور فعال فعلی را قطع کنید.",
                "Disconnect the currently active engine first."))
            return
        self._save_card_settings(engine)
        self._active = engine
        card.connect_btn.setEnabled(False)
        threading.Thread(target=self._run_start, args=(engine,), daemon=True).start()

    def _run_start(self, engine: str) -> None:
        coordinator = self._coordinators[engine]
        try:
            coordinator.start(self._emit(engine))
        except Exception as exc:  # noqa: BLE001 - precise engine errors surface verbatim
            self._status_signal.emit(engine, "error", str(exc), str(exc))
            if self._active == engine:
                self._active = None

    def _run_stop(self, engine: str) -> None:
        coordinator = self._coordinators[engine]
        try:
            coordinator.stop(self._emit(engine))
        finally:
            if self._active == engine:
                self._active = None

    # -- signal handlers ----------------------------------------------------------
    def _on_status(self, engine: str, phase: str, fa: str, en: str) -> None:
        card = self._cards.get(engine)
        if card is None:
            return
        card.phase = phase
        card.status.setText(self.tr(fa, en))
        if phase in ("connected", "disconnected", "error"):
            card.connect_btn.setEnabled(True)
            card.connect_btn.setText(
                self.tr("قطع اتصال", "Disconnect") if phase == "connected"
                else self.tr("اتصال", "Connect"))
            if phase in ("disconnected", "error") and self._active == engine:
                self._active = None

    def _on_action(self, action: str, payload: object) -> None:
        if action == "wg_warp" and isinstance(payload, dict):
            self._wg_add_tunnel(str(payload["name"]), str(payload["conf"]), "warp")
            (self._cards.get('wireguard').status.setText if 'wireguard' in self._cards else lambda *_: None)(
                self.tr("تونل WARP ساخته شد.", "WARP tunnel created."))
        elif action == "wg_error":
            (self._cards.get('wireguard').status.setText if 'wireguard' in self._cards else lambda *_: None)(str(payload))
        elif action == "geph_secret":
            self.geph_secret.setText(str(payload))
            STORE.section(ENGINE_GEPH)["secret"] = str(payload)
            STORE.save()
            self._cards[ENGINE_GEPH].status.setText(
                self.tr("حساب رایگان ساخته و ذخیره شد.", "Free account created and saved."))
        elif action == "geph_exits" and isinstance(payload, list):
            try:
                STORE.section(ENGINE_GEPH)["exit_countries"] = sorted(
                    {str(code).strip().upper() for code, _label in payload
                     if str(code).strip()})
                STORE.save()
            except Exception:
                pass
            current = self.geph_country.currentText()
            self.geph_country.clear()
            self.geph_country.addItem(self.tr("خودکار", "Auto"), "")
            for code, label in payload:
                self.geph_country.addItem(f"{label} ({code})", code)
            self.geph_country.setCurrentText(current)
            self._cards[ENGINE_GEPH].status.setText(
                self.tr("فهرست خروجی‌ها به‌روز شد.", "Exit list updated."))
        elif action == "geph_error":
            self._cards[ENGINE_GEPH].status.setText(str(payload))

    # -- shutdown -------------------------------------------------------------------
    def shutdown(self) -> None:
        if self.panel_page is not None:
            try:
                self.panel_page.shutdown()
            except Exception:
                pass
        for coordinator in self._coordinators.values():
            try:
                if coordinator.connected:
                    coordinator.stop()
            except Exception:
                pass
