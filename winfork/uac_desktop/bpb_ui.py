"""BPB settings widget (Windows parity with Android BpbSettingsPanel).

Ranged fragment, UDP noise, sanction bypass, Block presets and the
Chain Proxy exit. All off by default; changes save immediately to
``uac_desktop.bpb``'s store and apply on the next connect. The chain
link is write-only in the UI: a saved link is shown masked (protocol
badge + host:port), never echoed back.

FA/EN + RTL: every label carries both texts and ``set_language``
re-renders; layout direction follows the window (Qt mirrors rows in
RTL automatically). Styling uses the app design tokens (brand blue
#2196F3 on the dark navy surfaces) via object names shared with the
extra-engines page, plus a small local sheet for inputs.
"""
from __future__ import annotations

from dataclasses import replace

try:
    from PySide6.QtCore import Qt
    from PySide6.QtWidgets import (QCheckBox, QComboBox, QGridLayout,
                                   QHBoxLayout, QLabel, QLineEdit,
                                   QPlainTextEdit, QPushButton, QSpinBox,
                                   QVBoxLayout, QWidget)
    _HAS_QT = True
except Exception:  # headless import (tests) must not require Qt
    _HAS_QT = False

from . import bpb

_CATEGORY_LABELS = {
    "openai": ("OpenAI", "OpenAI"),
    "googleAi": ("Google AI", "Google AI"),
    "microsoft": ("مایکروسافت", "Microsoft"),
    "oracle": ("Oracle", "Oracle"),
    "docker": ("Docker", "Docker"),
    "adobe": ("Adobe", "Adobe"),
    "epicGames": ("Epic Games", "Epic Games"),
    "intel": ("Intel", "Intel"),
    "amd": ("AMD", "AMD"),
    "nvidia": ("NVIDIA", "NVIDIA"),
    "asus": ("ASUS", "ASUS"),
    "hp": ("HP", "HP"),
    "lenovo": ("Lenovo", "Lenovo"),
}

_STYLE = """
QWidget#bpbSettings QLineEdit, QWidget#bpbSettings QPlainTextEdit,
QWidget#bpbSettings QComboBox, QWidget#bpbSettings QSpinBox {
    background: #0B1220; color: #E8EEF7; border: 1px solid #2A3A55;
    border-radius: 8px; padding: 4px 8px; min-height: 22px; }
QWidget#bpbSettings QLineEdit:focus, QWidget#bpbSettings QPlainTextEdit:focus,
QWidget#bpbSettings QComboBox:focus, QWidget#bpbSettings QSpinBox:focus {
    border-color: #2196F3; }
QWidget#bpbSettings QPushButton {
    background: rgba(33,150,243,0.16); color: #E8EEF7;
    border: 1px solid #2196F3; border-radius: 999px; padding: 4px 14px; }
QWidget#bpbSettings QPushButton:hover { background: rgba(33,150,243,0.28); }
QLabel#bpbSection { color: #E8EEF7; font-weight: 700; }
QLabel#bpbHint { color: #8CA3BF; }
QLabel#bpbStatus { color: #F59E0B; }
"""


if _HAS_QT:
    class BpbSettingsWidget(QWidget):
        """Embeddable BPB settings card body (parent adds the shell)."""

        def __init__(self, parent=None, *, language: str = "fa",
                     store: bpb.BpbStore | None = None) -> None:
            super().__init__(parent)
            self.setObjectName("bpbSettings")
            self.setStyleSheet(_STYLE)
            self._language = "en" if language == "en" else "fa"
            self._store = store or bpb.get_store()
            self._labels: list[tuple[object, str, str]] = []
            self._build()
            self.refresh()

        # -- i18n ------------------------------------------------------
        def tr(self, fa: str, en: str) -> str:  # noqa: A003 - Qt idiom
            return en if self._language == "en" else fa

        def _label(self, fa: str, en: str, name: str = "") -> QLabel:
            label = QLabel(self.tr(fa, en))
            if name:
                label.setObjectName(name)
            label.setWordWrap(True)
            self._labels.append((label, fa, en))
            return label

        def _check(self, fa: str, en: str) -> QCheckBox:
            box = QCheckBox(self.tr(fa, en))
            self._labels.append((box, fa, en))
            return box

        def set_language(self, language: str) -> None:
            self._language = "en" if language == "en" else "fa"
            self.setLayoutDirection(
                Qt.LeftToRight if self._language == "en" else Qt.RightToLeft)
            for widget, fa, en in self._labels:
                widget.setText(self.tr(fa, en))
            self._refresh_status()

        # -- layout ------------------------------------------------------
        def _build(self) -> None:
            root = QVBoxLayout(self)
            root.setContentsMargins(0, 0, 0, 0)
            root.setSpacing(8)
            root.addWidget(self._label(
                "ترفندهای اضافهٔ اتصال با الهام از BPB-VPN. همه پیش‌فرض خاموش‌اند و از اتصال بعدی اعمال می‌شوند.",
                "Extra connection tricks inspired by BPB-VPN. All off by default; changes apply on the next connect.",
                "bpbHint"))

            # Fragment
            root.addWidget(self._label("فرگمنت بازه‌ای", "Ranged fragment",
                                       "bpbSection"))
            self.fragment_enabled = self._check(
                "فعال‌سازی فرگمنت بازه‌ای (تکه‌کردن ClientHello با اندازهٔ تصادفی)",
                "Enable ranged fragment (split the ClientHello into random-sized pieces)")
            root.addWidget(self.fragment_enabled)
            row = QHBoxLayout()
            row.addWidget(self._label("بسته‌ها", "Packets"))
            self.fragment_packets = QComboBox()
            self.fragment_packets.addItems(list(bpb.FRAGMENT_PACKETS))
            row.addWidget(self.fragment_packets)
            row.addWidget(self._label("بازهٔ طول", "Length range"))
            self.fragment_length = QLineEdit()
            self.fragment_length.setPlaceholderText("100-200")
            row.addWidget(self.fragment_length)
            row.addWidget(self._label("بازهٔ تأخیر (ms)", "Delay range (ms)"))
            self.fragment_delay = QLineEdit()
            self.fragment_delay.setPlaceholderText("10-20")
            row.addWidget(self.fragment_delay)
            row.addWidget(self._label("حداکثر تکه (۰ = خودکار)",
                                      "Max split (0 = automatic)"))
            self.fragment_max_split = QLineEdit()
            self.fragment_max_split.setPlaceholderText("0")
            row.addWidget(self.fragment_max_split)
            root.addLayout(row)

            # UDP noise
            root.addWidget(self._label("نویز UDP", "UDP noise", "bpbSection"))
            self.noise_enabled = self._check(
                "فعال‌سازی نویز UDP (چند بستهٔ تصادفی پیش از اتصال)",
                "Enable UDP noise (a few random packets before connecting)")
            root.addWidget(self.noise_enabled)
            row = QHBoxLayout()
            row.addWidget(self._label("تعداد بسته", "Packets"))
            self.noise_count = QSpinBox()
            self.noise_count.setRange(1, bpb.MAX_NOISE_COUNT)
            row.addWidget(self.noise_count)
            row.addWidget(self._label("بازهٔ اندازه (بایت)", "Size range (bytes)"))
            self.noise_size = QLineEdit()
            self.noise_size.setPlaceholderText("40-70")
            row.addWidget(self.noise_size)
            row.addWidget(self._label("بازهٔ تأخیر (ms)", "Delay range (ms)"))
            self.noise_delay = QLineEdit()
            self.noise_delay.setPlaceholderText("1-5")
            row.addWidget(self.noise_delay)
            root.addLayout(row)

            # Sanction bypass
            root.addWidget(self._label("دور زدن تحریم", "Sanction bypass",
                                       "bpbSection"))
            self.sanction_enabled = self._check(
                "فعال‌سازی دور زدن تحریم (سرویس‌های تحریمی مستقیم و با DNS ضدتحریم)",
                "Enable sanction bypass (sanctioned services go direct via anti-sanction DNS)")
            root.addWidget(self.sanction_enabled)
            grid = QGridLayout()
            self.category_boxes: dict[str, QCheckBox] = {}
            for index, (key, _tag) in enumerate(bpb.SANCTION_CATEGORIES):
                fa, en = _CATEGORY_LABELS.get(key, (key, key))
                box = self._check(fa, en)
                self.category_boxes[key] = box
                grid.addWidget(box, index // 4, index % 4)
            root.addLayout(grid)
            row = QHBoxLayout()
            row.addWidget(self._label("DNS ضدتحریم", "Anti-sanction DNS"))
            self.sanction_dns = QLineEdit()
            self.sanction_dns.setPlaceholderText(bpb.DEFAULT_SANCTION_DNS)
            row.addWidget(self.sanction_dns, 1)
            root.addLayout(row)
            root.addWidget(self._label(
                "دامنه‌های اضافه (هر خط یکی)", "Extra domains (one per line)"))
            self.sanction_domains = QPlainTextEdit()
            self.sanction_domains.setMaximumHeight(64)
            root.addWidget(self.sanction_domains)

            # Block presets
            root.addWidget(self._label("مسدودسازی", "Block", "bpbSection"))
            self.block_ads = self._check("مسدودسازی تبلیغات", "Block ads")
            self.block_malware = self._check("مسدودسازی بدافزار", "Block malware")
            self.block_phishing = self._check(
                "مسدودسازی فیشینگ", "Block phishing")
            for box in (self.block_ads, self.block_malware,
                        self.block_phishing):
                root.addWidget(box)
            root.addWidget(self._label(
                "اگر دسته‌ای در دادهٔ جغرافیایی فعلی نباشد، آن گزینه بی‌اثر می‌ماند و اتصال خراب نمی‌شود؛ دادهٔ جغرافیایی را به‌روز کنید.",
                "If a category is absent from the current geo data, that toggle stays inert instead of breaking the connection; update the geo data.",
                "bpbHint"))

            # Chain proxy
            root.addWidget(self._label(
                "خروجی زنجیره‌ای (Chain Proxy)", "Chain Proxy exit",
                "bpbSection"))
            root.addWidget(self._label(
                "پروکسی دوم از داخل تونل اصلی شماره‌گیری می‌شود و خروجی نهایی همان سرور زنجیره است. روی Xray و TIP Panel اعمال می‌شود.",
                "A second proxy dialed through the main tunnel; the final exit is the chain server. Applies to Xray and TIP Panel.",
                "bpbHint"))
            self.chain_enabled = self._check(
                "فعال‌سازی خروجی زنجیره‌ای", "Enable Chain Proxy exit")
            root.addWidget(self.chain_enabled)
            self.chain_status = QLabel("")
            self.chain_status.setObjectName("bpbHint")
            root.addWidget(self.chain_status)
            row = QHBoxLayout()
            self.chain_uri = QLineEdit()
            self.chain_uri.setEchoMode(QLineEdit.Password)
            self.chain_uri.setPlaceholderText(
                "vless://… / trojan://… / socks5://… / http://…")
            row.addWidget(self.chain_uri, 1)
            self.chain_apply = QPushButton()
            self._labels.append((self.chain_apply, "اعمال لینک زنجیره",
                                 "Apply chain link"))
            self.chain_apply.clicked.connect(self._apply_chain)
            row.addWidget(self.chain_apply)
            self.chain_clear = QPushButton()
            self._labels.append((self.chain_clear, "پاک کردن", "Clear"))
            self.chain_clear.clicked.connect(self._clear_chain)
            row.addWidget(self.chain_clear)
            root.addLayout(row)

            self.status = QLabel("")
            self.status.setObjectName("bpbStatus")
            self.status.setWordWrap(True)
            root.addWidget(self.status)

            for box in (self.fragment_enabled, self.noise_enabled,
                        self.sanction_enabled, self.block_ads,
                        self.block_malware, self.block_phishing,
                        self.chain_enabled, *self.category_boxes.values()):
                box.toggled.connect(lambda _v: self._save())
            self.fragment_packets.currentTextChanged.connect(
                lambda _v: self._save())
            self.noise_count.valueChanged.connect(lambda _v: self._save())
            for edit in (self.fragment_length, self.fragment_delay,
                         self.fragment_max_split, self.noise_size,
                         self.noise_delay, self.sanction_dns):
                edit.editingFinished.connect(self._save)
            self.sanction_domains.focusOutEvent = self._domains_focus_out  # type: ignore[method-assign]

        # -- state ---------------------------------------------------------
        def refresh(self) -> None:
            s = self._store.snapshot()
            widgets = [self.fragment_enabled, self.noise_enabled,
                       self.sanction_enabled, self.block_ads,
                       self.block_malware, self.block_phishing,
                       self.chain_enabled, *self.category_boxes.values()]
            for widget in widgets:
                widget.blockSignals(True)
            try:
                self.fragment_enabled.setChecked(s.fragment_enabled)
                self.fragment_packets.setCurrentText(s.fragment_packets)
                self.fragment_length.setText(s.fragment_length.xray)
                self.fragment_delay.setText(s.fragment_delay_ms.xray)
                self.fragment_max_split.setText(s.fragment_max_split.xray)
                self.noise_enabled.setChecked(s.udp_noise_enabled)
                self.noise_count.setValue(s.udp_noise_count)
                self.noise_size.setText(s.udp_noise_size.xray)
                self.noise_delay.setText(s.udp_noise_delay_ms.xray)
                self.sanction_enabled.setChecked(s.sanction_enabled)
                for key, box in self.category_boxes.items():
                    box.setChecked(key in s.sanction_categories)
                self.sanction_dns.setText(s.sanction_dns)
                self.sanction_domains.setPlainText(
                    "\n".join(s.sanction_custom_domains))
                self.block_ads.setChecked(s.block_ads)
                self.block_malware.setChecked(s.block_malware)
                self.block_phishing.setChecked(s.block_phishing)
                self.chain_enabled.setChecked(s.chain_enabled)
            finally:
                for widget in widgets:
                    widget.blockSignals(False)
            self._refresh_status()

        def _refresh_status(self) -> None:
            s = self._store.snapshot()
            label = bpb.masked_chain_label(s)
            self.chain_status.setText(
                self.tr(f"لینک ذخیره‌شده: {label}", f"Saved link: {label}")
                if label else self.tr("لینکی ذخیره نشده است.",
                                      "No chain link saved."))
            notes = []
            plan = bpb.block_plan(s)
            if plan.missing:
                names = ", ".join(plan.missing)
                notes.append(self.tr(
                    f"دستهٔ مسدودسازی در دادهٔ جغرافیایی نیست: {names} — دادهٔ جغرافیایی را به‌روز کنید.",
                    f"Block category missing from geo data: {names} — update the geo data."))
            missing_sanction = bpb.sanction_missing_categories(s)
            if missing_sanction:
                names = ", ".join(missing_sanction)
                notes.append(self.tr(
                    f"گروه تحریمی در دادهٔ جغرافیایی نیست و رد می‌شود: {names}",
                    f"Sanction group missing from geo data and skipped: {names}"))
            self.status.setText("\n".join(notes))

        def _domains_focus_out(self, event) -> None:
            QPlainTextEdit.focusOutEvent(self.sanction_domains, event)
            self._save()

        def _collect(self) -> bpb.BpbSettings:
            current = self._store.snapshot()
            return replace(
                current,
                fragment_enabled=self.fragment_enabled.isChecked(),
                fragment_packets=self.fragment_packets.currentText(),
                fragment_length=bpb.BpbRange.parse(
                    self.fragment_length.text()) or current.fragment_length,
                fragment_delay_ms=bpb.BpbRange.parse(
                    self.fragment_delay.text()) or current.fragment_delay_ms,
                fragment_max_split=bpb.BpbRange.parse(
                    self.fragment_max_split.text())
                or current.fragment_max_split,
                udp_noise_enabled=self.noise_enabled.isChecked(),
                udp_noise_count=self.noise_count.value(),
                udp_noise_size=bpb.BpbRange.parse(
                    self.noise_size.text()) or current.udp_noise_size,
                udp_noise_delay_ms=bpb.BpbRange.parse(
                    self.noise_delay.text()) or current.udp_noise_delay_ms,
                sanction_enabled=self.sanction_enabled.isChecked(),
                sanction_categories=frozenset(
                    key for key, box in self.category_boxes.items()
                    if box.isChecked()),
                sanction_dns=self.sanction_dns.text().strip()
                or bpb.DEFAULT_SANCTION_DNS,
                sanction_custom_domains=tuple(
                    line.strip() for line in
                    self.sanction_domains.toPlainText().splitlines()
                    if line.strip()),
                block_ads=self.block_ads.isChecked(),
                block_malware=self.block_malware.isChecked(),
                block_phishing=self.block_phishing.isChecked(),
                chain_enabled=self.chain_enabled.isChecked(),
            )

        def _save(self) -> None:
            self._store.update(self._collect())
            self._refresh_status()

        def _apply_chain(self) -> None:
            uri = self.chain_uri.text().strip()
            if not uri:
                return
            if bpb.parse_chain_uri(uri) is None:
                self.status.setText(self.tr(
                    "لینک زنجیره معتبر نیست؛ ذخیره نشد.",
                    "That chain link is not valid; it was not saved."))
                return
            current = self._collect()
            self._store.update(replace(current, chain_uri=uri,
                                       chain_enabled=True))
            self.chain_uri.clear()
            self.refresh()

        def _clear_chain(self) -> None:
            current = self._collect()
            self._store.update(replace(current, chain_uri="",
                                       chain_enabled=False))
            self.chain_uri.clear()
            self.refresh()
else:  # pragma: no cover - headless
    BpbSettingsWidget = None  # type: ignore[assignment]

__all__ = ["BpbSettingsWidget"]
