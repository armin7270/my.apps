"""Extra Engines page — Tor + WebTunnel, WireGuard, Geph, Firefox VPN.

The four engines merged from the Blackdey feature set, presented as cards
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

from .extra import ENGINE_FOXY, ENGINE_GEPH, ENGINE_TOR, ENGINE_WIREGUARD
from .extra.common import EngineError
from .extra.foxy import FoxyCoordinator
from .extra.geph import GephCoordinator, create_free_account, fetch_exit_countries
from .extra.store import STORE
from .extra.torengine import TorCoordinator
from .extra.wireguard import WireGuardCoordinator, parse_conf, register_warp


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
            ENGINE_WIREGUARD: WireGuardCoordinator(on_log=self._log),
            ENGINE_GEPH: GephCoordinator(on_log=self._log),
            ENGINE_FOXY: FoxyCoordinator(on_log=self._log),
        }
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
            "موتورهای Tor + WebTunnel، WireGuard، Geph و Firefox VPN. در هر لحظه فقط یکی از این موتورها می‌تواند وصل باشد.",
            "Tor + WebTunnel, WireGuard, Geph and Firefox VPN engines. Only one of them can be connected at a time."))
        intro.setWordWrap(True)
        root.addWidget(intro)

        root.addWidget(self._tor_card())
        root.addWidget(self._wireguard_card())
        root.addWidget(self._geph_card())
        root.addWidget(self._foxy_card())
        root.addStretch()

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

    # -- WireGuard --------------------------------------------------------------
    def _wireguard_card(self) -> QFrame:
        frame, layout, _card = self._card_shell(
            ENGINE_WIREGUARD, "WireGuard", "WireGuard",
            "تونل WireGuard از طریق موتور Xray. فایل ‎.conf‎ وارد کنید یا با یک کلیک تونل رایگان WARP بسازید.",
            "WireGuard tunnels through the Xray core. Import a .conf file or create a free WARP tunnel in one click.")
        self.wg_list = QListWidget()
        self.wg_list.setMaximumHeight(110)
        self.wg_list.currentTextChanged.connect(self._wg_selected)
        layout.addWidget(self.wg_list)
        row = QHBoxLayout()
        import_btn = QPushButton(self.tr("وارد کردن فایل ‎.conf‎", "Import .conf file"))
        import_btn.clicked.connect(self._wg_import_file)
        row.addWidget(import_btn)
        paste_btn = QPushButton(self.tr("وارد کردن از کلیپ‌بورد", "Import from clipboard"))
        paste_btn.clicked.connect(self._wg_import_clipboard)
        row.addWidget(paste_btn)
        warp_btn = QPushButton(self.tr("ساخت تونل WARP رایگان", "Create free WARP tunnel"))
        warp_btn.clicked.connect(self._wg_create_warp)
        row.addWidget(warp_btn)
        delete_btn = QPushButton(self.tr("حذف", "Delete"))
        delete_btn.clicked.connect(self._wg_delete)
        row.addWidget(delete_btn)
        layout.addLayout(row)
        self._wg_refresh_list()
        return frame

    def _wg_refresh_list(self) -> None:
        settings = STORE.section(ENGINE_WIREGUARD)
        self.wg_list.clear()
        for tunnel in settings.get("tunnels") or []:
            self.wg_list.addItem(str(tunnel.get("name", "WireGuard")))
        selected = settings.get("selected", "")
        for i in range(self.wg_list.count()):
            if self.wg_list.item(i).text() == selected:
                self.wg_list.setCurrentRow(i)
                break

    def _wg_selected(self, name: str) -> None:
        if name:
            STORE.section(ENGINE_WIREGUARD)["selected"] = name
            STORE.save()

    def _wg_add_tunnel(self, name: str, conf: str, source: str) -> None:
        try:
            parse_conf(conf)
        except EngineError as exc:
            self._cards[ENGINE_WIREGUARD].status.setText(str(exc))
            return
        settings = STORE.section(ENGINE_WIREGUARD)
        tunnels = [t for t in (settings.get("tunnels") or []) if t.get("name") != name]
        tunnels.append({"name": name, "conf": conf, "source": source})
        settings["tunnels"] = tunnels
        settings["selected"] = name
        STORE.save()
        self._wg_refresh_list()

    def _wg_import_file(self) -> None:
        filename, _ = QFileDialog.getOpenFileName(
            self, self.tr("انتخاب فایل WireGuard", "Choose a WireGuard config"),
            "", "WireGuard (*.conf);;All files (*)")
        if not filename:
            return
        try:
            text = open(filename, encoding="utf-8").read()
        except OSError as exc:
            self._cards[ENGINE_WIREGUARD].status.setText(str(exc))
            return
        from pathlib import Path
        self._wg_add_tunnel(Path(filename).stem, text, "import")

    def _wg_import_clipboard(self) -> None:
        text = QApplication.clipboard().text()
        if "[Interface]" not in text:
            self._cards[ENGINE_WIREGUARD].status.setText(
                self.tr("کلیپ‌بورد کانفیگ WireGuard ندارد.", "The clipboard does not hold a WireGuard config."))
            return
        self._wg_add_tunnel("Imported tunnel", text, "import")

    def _wg_create_warp(self) -> None:
        card = self._cards[ENGINE_WIREGUARD]
        card.status.setText(self.tr("در حال ساخت حساب WARP…", "Creating a WARP account…"))

        def work() -> None:
            try:
                tunnel = register_warp()
                self._action_signal.emit("wg_warp", tunnel)
            except Exception as exc:  # noqa: BLE001
                self._action_signal.emit("wg_error", str(exc))

        threading.Thread(target=work, daemon=True).start()

    def _wg_delete(self) -> None:
        current = self.wg_list.currentItem()
        if current is None:
            return
        settings = STORE.section(ENGINE_WIREGUARD)
        settings["tunnels"] = [t for t in (settings.get("tunnels") or [])
                               if t.get("name") != current.text()]
        if settings.get("selected") == current.text():
            settings["selected"] = ""
        STORE.save()
        self._wg_refresh_list()

    # -- Geph -------------------------------------------------------------------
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

    # -- Foxy -------------------------------------------------------------------
    def _foxy_card(self) -> QFrame:
        frame, layout, _card = self._card_shell(
            ENGINE_FOXY, "Firefox VPN (Foxy)", "Firefox VPN (Foxy)",
            "سرویس IP Protection فایرفاکس (تونل MASQUE). توکن حساب موزیلا (Refresh Token) را بچسبانید.",
            "Firefox IP Protection (MASQUE tunnel). Paste your Mozilla account token (refresh token).")
        settings = STORE.section(ENGINE_FOXY)
        self.foxy_token = QLineEdit(str(settings.get("refresh_token", "")))
        self.foxy_token.setEchoMode(QLineEdit.Password)
        self.foxy_token.setPlaceholderText(self.tr("توکن موزیلا", "Mozilla token"))
        layout.addWidget(self.foxy_token)
        row = QHBoxLayout()
        row.addWidget(QLabel(self.tr("کشور خروجی:", "Exit country:")))
        self.foxy_country = QComboBox()
        self.foxy_country.setEditable(True)
        self.foxy_country.addItems(["", "REC", "DE", "NL", "US", "GB", "FR", "CH", "SE", "CA"])
        saved = str(settings.get("country", ""))
        if saved:
            self.foxy_country.setCurrentText(saved)
        row.addWidget(self.foxy_country, 1)
        layout.addLayout(row)
        return frame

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
        elif engine == ENGINE_FOXY:
            settings = STORE.section(ENGINE_FOXY)
            settings["refresh_token"] = self.foxy_token.text().strip()
            settings["country"] = self.foxy_country.currentText().strip()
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
            self._cards[ENGINE_WIREGUARD].status.setText(
                self.tr("تونل WARP ساخته شد.", "WARP tunnel created."))
        elif action == "wg_error":
            self._cards[ENGINE_WIREGUARD].status.setText(str(payload))
        elif action == "geph_secret":
            self.geph_secret.setText(str(payload))
            STORE.section(ENGINE_GEPH)["secret"] = str(payload)
            STORE.save()
            self._cards[ENGINE_GEPH].status.setText(
                self.tr("حساب رایگان ساخته و ذخیره شد.", "Free account created and saved."))
        elif action == "geph_exits" and isinstance(payload, list):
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
        for coordinator in self._coordinators.values():
            try:
                if coordinator.connected:
                    coordinator.stop()
            except Exception:
                pass
