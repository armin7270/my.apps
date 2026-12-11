"""Auto settings widget (Windows parity with Android AutoSettingsPanel).

Race explanation + order with last probe results, fast-reconnect memory
(last successful Auto connection: engine, verified exit, age + clear),
cached winner for the current network+lock (age + clear), Auto toggle
synced with the rail, and the country lock picker (any country by
default; searchable flag/name/code list, FA/EN). Persisted via
``uac_desktop.auto_mode``; changes apply on the next Auto connect. The
memory section shows an empty state until a success is recorded, so it
is safe before the connect flow wires ``record_success``.
"""
from __future__ import annotations

import time
from typing import Callable

try:
    from PySide6.QtCore import Qt
    from PySide6.QtWidgets import (QCheckBox, QHBoxLayout, QLabel, QLineEdit,
                                   QListWidget, QListWidgetItem, QPushButton,
                                   QVBoxLayout, QWidget)
    _HAS_QT = True
except Exception:  # headless import (tests) must not require Qt
    _HAS_QT = False

from . import auto_mode

_STYLE = """
QWidget#autoSettings QLineEdit, QWidget#autoSettings QListWidget {
    background: #0B1220; color: #E8EEF7; border: 1px solid #2A3A55;
    border-radius: 8px; padding: 4px 8px; }
QWidget#autoSettings QLineEdit:focus { border-color: #2196F3; }
QWidget#autoSettings QPushButton {
    background: rgba(33,150,243,0.16); color: #E8EEF7;
    border: 1px solid #2196F3; border-radius: 999px; padding: 4px 14px; }
QWidget#autoSettings QPushButton:hover { background: rgba(33,150,243,0.28); }
QLabel#autoSection { color: #E8EEF7; font-weight: 700; }
QLabel#autoHint { color: #8CA3BF; }
QLabel#autoStatus { color: #F59E0B; }
QLabel#autoRaceRow { color: #E8EEF7; }
"""


def _age_text(age_s: float, language: str) -> str:
    minutes = int(age_s // 60)
    if minutes < 1:
        return "just now" if language == "en" else "همین حالا"
    if minutes < 60:
        return f"{minutes} min ago" if language == "en" else f"{minutes} دقیقه پیش"
    hours = minutes // 60
    if hours < 24:
        return f"{hours} h ago" if language == "en" else f"{hours} ساعت پیش"
    days = hours // 24
    return f"{days} d ago" if language == "en" else f"{days} روز پیش"


if _HAS_QT:
    class AutoSettingsWidget(QWidget):
        """Embeddable Auto settings card body (parent adds the shell)."""

        def __init__(self, parent=None, *, language: str = "fa",
                     store: auto_mode.AutoStore | None = None,
                     on_toggle: Callable[[bool], None] | None = None,
                     on_lock_changed: Callable[[str], None] | None = None,
                     is_busy: Callable[[], bool] | None = None) -> None:
            super().__init__(parent)
            self.setObjectName("autoSettings")
            self.setStyleSheet(_STYLE)
            self._language = "en" if language == "en" else "fa"
            self._store = store or auto_mode.get_store()
            self._on_toggle = on_toggle
            self._on_lock_changed = on_lock_changed
            self._is_busy = is_busy or (lambda: False)
            self._labels: list[tuple[object, str, str]] = []
            self.setLayoutDirection(
                Qt.LeftToRight if self._language == "en" else Qt.RightToLeft)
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

        def set_language(self, language: str) -> None:
            self._language = "en" if language == "en" else "fa"
            self.setLayoutDirection(
                Qt.LeftToRight if self._language == "en" else Qt.RightToLeft)
            for widget, fa, en in self._labels:
                widget.setText(self.tr(fa, en))
            self.refresh()

        # -- layout ------------------------------------------------------
        def _build(self) -> None:
            root = QVBoxLayout(self)
            root.setContentsMargins(0, 0, 0, 0)
            root.setSpacing(8)
            root.addWidget(self._label(
                "حالت خودکار موتورها را با درخواست واقعی می‌سنجد و سریع‌ترین را وصل می‌کند؛ "
                "پینگ زیر ۳۰۰ میلی‌ثانیه (با قفل کشور زیر ۸۰۰) همان‌جا انتخاب می‌شود، پنل/SSH تنظیم‌نشده رد می‌شوند و "
                "برندهٔ هر شبکه ۶ ساعت به یاد می‌ماند. آخرین اتصال موفق هم ۷ روز ذخیره می‌شود و "
                "دفعهٔ بعد اول همان امتحان می‌شود تا مسابقه از اول شروع نشود.",
                "Auto probes engines with a real request and connects the fastest; "
                "a ping under 300 ms (800 ms under a country lock) wins immediately, unconfigured Panel/SSH are "
                "skipped, and each network's winner is remembered for 6 hours. The "
                "last successful connection is kept for 7 days and tried first next "
                "time, so the race does not restart from scratch.",
                "autoHint"))

            self.toggle = QCheckBox(self.tr(
                "حالت خودکار روشن باشد", "Auto mode on"))
            self._labels.append((self.toggle, "حالت خودکار روشن باشد",
                                 "Auto mode on"))
            self.toggle.toggled.connect(self._toggle_changed)
            root.addWidget(self.toggle)
            self.busy_hint = self._label(
                "برای تغییر، اول اتصال فعلی را قطع کن.",
                "Disconnect first to change this.", "autoStatus")
            self.busy_hint.hide()
            root.addWidget(self.busy_hint)

            # Country lock
            root.addWidget(self._label("قفل کشور", "Country lock",
                                       "autoSection"))
            root.addWidget(self._label(
                "اگر کشوری انتخاب کنی، Auto فقط موتوری را وصل می‌کند که خروجی واقعی‌اش "
                "همان کشور باشد؛ اگر هیچ‌کدام نتوانند، به کشور دیگری وصل نمی‌شود. "
                "فقط کشورهایی در فهرست‌اند که سایفون، تور یا Geph واقعاً خروجی دارند "
                "(مثلاً ترکیه و امارات خروجی سایفون/تور ندارند و در فهرست نیستند).",
                "Pick a country and Auto only connects an engine whose real exit "
                "is that country; if none can, it will not connect elsewhere. "
                "Only countries Psiphon, Tor or Geph really exit from are listed "
                "(e.g. Türkiye and the UAE have no Psiphon/Tor exit).",
                "autoHint"))
            self.lock_notice = QLabel()
            self.lock_notice.setObjectName("autoStatus")
            self.lock_notice.setWordWrap(True)
            self.lock_notice.hide()
            root.addWidget(self.lock_notice)
            self.lock_current = QLabel()
            self.lock_current.setObjectName("autoRaceRow")
            root.addWidget(self.lock_current)
            self.lock_search = QLineEdit()
            self.lock_search.setPlaceholderText(self.tr(
                "جستجوی کشور…", "Search countries…"))
            self.lock_search.textChanged.connect(self._fill_countries)
            root.addWidget(self.lock_search)
            self.lock_list = QListWidget()
            self.lock_list.setMaximumHeight(180)
            self.lock_list.itemClicked.connect(self._country_picked)
            root.addWidget(self.lock_list)

            # Race order + last results
            root.addWidget(self._label(
                "ترتیب مسابقه و آخرین نتیجه", "Race order and last result",
                "autoSection"))
            self.race_rows: dict[str, QLabel] = {}
            for engine in auto_mode.ENGINE_ORDER:
                row = QLabel()
                row.setObjectName("autoRaceRow")
                self.race_rows[engine] = row
                root.addWidget(row)
            self.race_empty = self._label(
                "هنوز مسابقه‌ای در این نشست انجام نشده.",
                "No race yet this session.", "autoHint")
            root.addWidget(self.race_empty)

            # Fast-reconnect memory (last successful Auto connection)
            root.addWidget(self._label(
                "وصل‌شدن سریع (آخرین اتصال موفق)",
                "Fast reconnect (last successful connection)",
                "autoSection"))
            root.addWidget(self._label(
                "اتصال بعدی اول همین را با یک تلاش کوتاه و بررسی‌شده امتحان می‌کند؛ "
                "اگر جواب نداد مسابقهٔ موتورها شروع می‌شود و بعد از دو بار جواب‌ندادن "
                "پشت سر هم، این حافظه پاک می‌شود.",
                "The next connect tries this first with one short verified "
                "attempt; if it does not answer, the engine race runs, and "
                "after two failures in a row this memory is forgotten.",
                "autoHint"))
            self.memory_label = QLabel()
            self.memory_label.setObjectName("autoRaceRow")
            self.memory_label.setWordWrap(True)
            root.addWidget(self.memory_label)
            memory_clear_row = QHBoxLayout()
            self.clear_memory_btn = QPushButton(self.tr(
                "پاک‌کردن حافظهٔ وصل‌شدن سریع", "Clear fast-reconnect memory"))
            self._labels.append((self.clear_memory_btn,
                                 "پاک‌کردن حافظهٔ وصل‌شدن سریع",
                                 "Clear fast-reconnect memory"))
            self.clear_memory_btn.clicked.connect(self._clear_memory)
            memory_clear_row.addWidget(self.clear_memory_btn)
            memory_clear_row.addStretch(1)
            root.addLayout(memory_clear_row)

            # Cached winner
            root.addWidget(self._label(
                "برندهٔ ذخیره‌شدهٔ این شبکه", "Cached winner for this network",
                "autoSection"))
            self.winner_label = QLabel()
            self.winner_label.setObjectName("autoRaceRow")
            self.winner_label.setWordWrap(True)
            root.addWidget(self.winner_label)
            clear_row = QHBoxLayout()
            self.clear_winner_btn = QPushButton(self.tr(
                "پاک‌کردن برندهٔ ذخیره‌شده", "Clear cached winner"))
            self._labels.append((self.clear_winner_btn,
                                 "پاک‌کردن برندهٔ ذخیره‌شده",
                                 "Clear cached winner"))
            self.clear_winner_btn.clicked.connect(self._clear_winner)
            clear_row.addWidget(self.clear_winner_btn)
            clear_row.addStretch(1)
            root.addLayout(clear_row)

        # -- state ---------------------------------------------------------
        def refresh(self) -> None:
            self.toggle.blockSignals(True)
            self.toggle.setChecked(self._store.enabled)
            self.toggle.blockSignals(False)
            self.lock_search.setPlaceholderText(self.tr(
                "جستجوی کشور…", "Search countries…"))
            cleared = ""
            pop = getattr(self._store, "pop_cleared_lock_notice", None)
            if callable(pop):
                try:
                    cleared = pop()
                except Exception:
                    cleared = ""
            if cleared:
                self.lock_notice.setText(self.tr(
                    f"قفل قبلی ({auto_mode.country_label(cleared, 'fa')}) پاک شد، "
                    "چون هیچ موتوری خروجی آن کشور را ندارد؛ کشور دیگری انتخاب کن.",
                    f"Your previous lock ({auto_mode.country_label(cleared, 'en')}) "
                    "was cleared because no engine exits from that country; "
                    "pick another one."))
                self.lock_notice.show()
            lock = self._store.locked_country
            self.lock_current.setText(self.tr(
                f"قفل فعلی: {auto_mode.country_label(lock, 'fa')}",
                f"Current lock: {auto_mode.country_label(lock, 'en')}"))
            self._fill_countries(self.lock_search.text())
            self._refresh_race()
            self._refresh_memory()
            self._refresh_winner()

        def _fill_countries(self, query: str = "") -> None:
            query = (query or "").strip().lower()
            lock = self._store.locked_country
            self.lock_list.clear()
            any_label = self.tr("🌐 هر کشوری (بدون قفل)",
                                "🌐 Any country (no lock)")
            if not query or query in any_label.lower():
                item = QListWidgetItem(any_label + (" ✓" if not lock else ""))
                item.setData(Qt.UserRole, "")
                self.lock_list.addItem(item)
            for code, en, fa in auto_mode.supported_countries():
                label = (f"{auto_mode.country_flag(code)} "
                         f"{fa if self._language != 'en' else en} ({code})")
                if query and query not in label.lower() \
                        and query not in en.lower() and query not in fa:
                    continue
                item = QListWidgetItem(label + (" ✓" if code == lock else ""))
                item.setData(Qt.UserRole, code)
                self.lock_list.addItem(item)

        def _refresh_race(self) -> None:
            race = self._store.last_race()
            results = race.get("results") if isinstance(race, dict) else None
            has = isinstance(results, dict) and bool(results)
            self.race_empty.setVisible(not has)
            for engine, row in self.race_rows.items():
                name = auto_mode.engine_label(engine, self._language)
                entry = results.get(engine) if has else None
                if not isinstance(entry, dict):
                    row.setText(f"{name}")
                    continue
                state = entry.get("state", "")
                ping = entry.get("ping_ms")
                country = entry.get("exit_country") or ""
                reason = str(entry.get("reason") or "")
                if state == "done" and ping:
                    text = f"{name} · {ping}ms"
                    if country:
                        text += f" · {country}"
                elif state in ("skipped", "failed") and reason:
                    # Honest per-engine reason (not configured, no exit
                    # in the locked country, timeout, …), not a bare
                    # "skipped / no answer".
                    text = (f"{name} · "
                            f"{auto_mode.lock_reason_text(reason, self._language)}")
                elif state == "skipped":
                    text = self.tr(f"{name} · رد شد", f"{name} · skipped")
                elif state == "failed":
                    text = self.tr(f"{name} · پاسخ نداد",
                                   f"{name} · no answer")
                else:
                    text = name
                if race.get("winner") == engine:
                    text += self.tr(" · برنده", " · winner")
                row.setText(text)

        def _refresh_memory(self) -> None:
            # Tolerate a store without memory support / nothing recorded
            # yet (connect flow may not wire record_success yet).
            info = None
            getter = getattr(self._store, "memory_info", None)
            if callable(getter):
                try:
                    info = getter()
                except Exception:
                    info = None
            if not info:
                self.memory_label.setText(self.tr(
                    "هنوز اتصال موفق Auto برای وصل‌شدن سریع ذخیره نشده؛ "
                    "بعد از اولین اتصال موفق اینجا دیده می‌شود.",
                    "No successful Auto connection saved for fast reconnect "
                    "yet; it will appear here after the first one."))
                self.clear_memory_btn.setEnabled(False)
                return
            name = auto_mode.engine_label(info["engine"], self._language)
            parts = [name]
            exit_country = info.get("exit_country") or ""
            if exit_country:
                parts.append(auto_mode.country_label(exit_country,
                                                     self._language))
            if info.get("exit_ip"):
                parts.append(str(info["exit_ip"]))
            parts.append(_age_text(info.get("age_s") or 0, self._language))
            if info.get("expired"):
                parts.append(self.tr("منقضی شده", "expired"))
            elif info.get("strikes"):
                strikes = int(info["strikes"])
                parts.append(self.tr(f"{strikes} تلاش ناموفق",
                                     f"{strikes} failed attempt"))
            self.memory_label.setText(" · ".join(parts))
            self.clear_memory_btn.setEnabled(True)

        def _refresh_winner(self) -> None:
            try:
                network_key = auto_mode.network_fingerprint()
            except Exception:
                network_key = ""
            info = self._store.winner_info(network_key) if network_key else None
            if not info:
                self.winner_label.setText(self.tr(
                    "برنده‌ای برای این شبکه ذخیره نشده؛ اتصال بعدی مسابقه می‌دهد.",
                    "No winner cached for this network; the next connect races."))
                self.clear_winner_btn.setEnabled(False)
                return
            name = auto_mode.engine_label(info["engine"], self._language)
            ping = f" · {info['ping_ms']}ms" if info["ping_ms"] else ""
            age = _age_text(info["age_s"], self._language)
            lock = self._store.locked_country
            lock_text = (f" · {auto_mode.country_label(lock, self._language)}"
                         if lock else "")
            self.winner_label.setText(f"{name}{ping} · {age}{lock_text}")
            self.clear_winner_btn.setEnabled(True)

        # -- actions ---------------------------------------------------------
        def _toggle_changed(self, on: bool) -> None:
            if self._is_busy():
                self.busy_hint.show()
                self.toggle.blockSignals(True)
                self.toggle.setChecked(self._store.enabled)
                self.toggle.blockSignals(False)
                return
            self.busy_hint.hide()
            if self._on_toggle is not None:
                self._on_toggle(bool(on))
            else:
                auto_mode.set_auto_enabled(bool(on), self._store)
            self.refresh()

        def _country_picked(self, item: QListWidgetItem) -> None:
            code = str(item.data(Qt.UserRole) or "")
            self._store.set_locked_country(code)
            if self._on_lock_changed is not None:
                self._on_lock_changed(code)
            self.refresh()

        def _clear_memory(self) -> None:
            clearer = getattr(self._store, "clear_memory", None)
            if callable(clearer):
                try:
                    clearer()
                except Exception:
                    pass
            self.refresh()

        def _clear_winner(self) -> None:
            try:
                self._store.clear_winner(auto_mode.network_fingerprint())
            except Exception:
                self._store.clear_all_winners()
            self.refresh()


__all__ = ["AutoSettingsWidget"] if _HAS_QT else []
