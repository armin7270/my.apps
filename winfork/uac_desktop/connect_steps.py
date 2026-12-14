"""Visible connection steps (Windows parity with the Android checklist).

Armin asked to SEE what Windows is doing while connecting, step by step,
like Android. This module is a pure observer: it never drives a connect,
it only renders events that already exist —

* Auto race steps (``auto_mode.AutoStep`` via ``on_step``: pending /
  probing / done / skipped / failed / cached / memory / winner /
  fallback) plus the ``[auto] …`` log lines that carry the honest
  per-engine reasons (not configured, no exit in the locked country,
  timeout, wrong exit, …).
* Engine log lines for manual connects: MASQUE clean-IP scan, clean IP
  accepted, WARP key/cert, MASQUE session, Psiphon region/connect,
  Xray config tries, verified exit, TUN / Windows proxy.
* The home connection visual state (connecting / connected / error /
  disconnected) for the final row and the collapse-to-summary.

No fake steps: a row exists only after a real event named it, a row is
"done" only after a real success line, and counts/details are copied
from the lines themselves. The model is Qt-free (unit-testable); the
card widget below is a compact Stitch overlay on Home that appears
while connecting and collapses to a one-line summary when connected,
so Home stays no-scroll at 1280x860.
"""
from __future__ import annotations

import re
import time
from dataclasses import dataclass, field

from . import auto_mode

try:
    from PySide6.QtCore import Qt, QTimer
    from PySide6.QtWidgets import (QFrame, QHBoxLayout, QLabel, QPushButton,
                                   QScrollArea, QVBoxLayout, QWidget)
    _HAS_QT = True
except Exception:  # headless import (tests) must not require Qt
    _HAS_QT = False

# Row states: queued | running | done | skipped | failed | winner
TERMINAL = ("done", "skipped", "failed", "winner")

_STAMP_RE = re.compile(r"^\[\d{1,2}:\d{2}:\d{2}\]\s?")
_ENGINES = "|".join(auto_mode.ENGINE_ORDER)

# Phase rows: key -> (fa, en). Created only when a real log line hits.
_PHASES = {
    "key": ("کلید و گواهی وارپ", "WARP key & certificate"),
    "scan": ("اسکن موازی آی‌پی تمیز/کانفیگ",
             "Parallel clean-IP/config scan"),
    "operator": ("اپراتور", "Operator"),
    "clean_ip": ("آی‌پی تمیز پذیرفته شد", "Clean IP accepted"),
    "masque": ("نشست MASQUE", "MASQUE session"),
    "psiphon": ("سایفون", "Psiphon"),
    "autopick": ("سنجش کانفیگ‌ها", "Probing configs"),
    "config": ("کانفیگ Xray", "Xray config"),
    "direct": ("TIP Direct", "TIP Direct"),
    "panel": ("TIP Panel", "TIP Panel"),
    "ssh": ("TIP SSH", "TIP SSH"),
    "exit": ("خروجی تأیید شد", "Exit verified"),
    "tun": ("تونل سیستم (TUN)", "System tunnel (TUN)"),
    "proxy": ("پروکسی ویندوز", "Windows proxy"),
    "connected": ("متصل شد", "Connected"),
}


@dataclass
class Step:
    key: str
    state: str = "queued"
    fa: str = ""
    en: str = ""
    detail_fa: str = ""
    detail_en: str = ""
    engine: str = ""

    def text(self, language: str = "fa") -> str:
        return self.en if language == "en" else self.fa

    def detail(self, language: str = "fa") -> str:
        return self.detail_en if language == "en" else self.detail_fa


def _scan_detail(detail: str) -> tuple[str, str]:
    """FA/EN live scan counts from a ``tried=N ok=M carrier=X lock=CC
    configs=C verified_configs=V remapped=R`` detail (real counts
    only, copied from the scan; lock is any selected country)."""
    tried = re.search(r"tried=(\d+)", detail or "")
    ok = re.search(r"ok=(\d+)", detail or "")
    carrier = re.search(r"carrier=(\S+)", detail or "")
    lock = re.search(r"lock=(\S+)", detail or "")
    configs = re.search(r"configs=(\d+)", detail or "")
    verified = re.search(r"verified_configs=(\d+)", detail or "")
    remapped = re.search(r"remapped=(\d+)", detail or "")
    if not tried:
        text = str(detail or "")
        return text, text
    fa = f"{tried.group(1)} آدرس بررسی شد · {ok.group(1) if ok else 0} سالم"
    en = (f"{tried.group(1)} addresses probed · "
          f"{ok.group(1) if ok else 0} verified")
    if lock and lock.group(1) != "any":
        fa += f" · قفل {lock.group(1)}"
        en += f" · lock {lock.group(1)}"
    if configs:
        fa += f" · {configs.group(1)} کانفیگ این موقعیت"
        en += f" · {configs.group(1)} location configs"
    if verified:
        fa += f" · {verified.group(1)} تأییدشده"
        en += f" · {verified.group(1)} verified-route"
    if remapped:
        fa += f" · {remapped.group(1)} کانفیگ با آی‌پی تمیز"
        en += f" · {remapped.group(1)} remapped"
    if carrier:
        fa += f" · {carrier.group(1)}"
        en += f" · {carrier.group(1)}"
    return fa, en


@dataclass
class ConnectStepsModel:
    """Ordered checklist derived only from real connect events."""

    rows: dict[str, Step] = field(default_factory=dict)
    active: bool = False
    finished: str = ""          # "" | "connected" | "error"
    lock: str = ""
    winner: str = ""
    exit_country: str = ""
    started_at: float = 0.0
    _scan_tried: int = 0
    _scan_rejected: int = 0
    _config_fails: int = 0

    # -- lifecycle ------------------------------------------------------
    def begin(self, *, lock: str = "") -> None:
        self.rows.clear()
        self.active = True
        self.finished = ""
        self.lock = auto_mode.normalize_lock(lock) if lock else ""
        self.winner = ""
        self.exit_country = ""
        self.started_at = time.monotonic()
        self._scan_tried = self._scan_rejected = self._config_fails = 0

    def reset(self) -> None:
        self.rows.clear()
        self.active = False
        self.finished = ""
        self.winner = ""
        self.exit_country = ""

    @property
    def visible(self) -> bool:
        return self.active and bool(self.rows)

    def elapsed_s(self) -> float:
        return max(0.0, time.monotonic() - self.started_at) \
            if self.started_at else 0.0

    # -- row helpers ------------------------------------------------------
    def _row(self, key: str) -> Step:
        row = self.rows.get(key)
        if row is None:
            if key.startswith("engine:"):
                engine = key.split(":", 1)[1]
                fa, en = auto_mode.ENGINE_LABELS.get(engine, (engine, engine))
                row = Step(key, fa=fa, en=en, engine=engine)
            else:
                fa, en = _PHASES.get(key, (key, key))
                row = Step(key, fa=fa, en=en)
            self.rows[key] = row
        return row

    def _set(self, key: str, state: str, detail_fa: str = "",
             detail_en: str = "") -> bool:
        row = self._row(key)
        # Never downgrade a settled row because a duplicate/echo event
        # arrived late; a winner may still turn into a real failure
        # (connect_failed) and a done probe into the winner.
        if row.state in TERMINAL and state in ("queued", "running"):
            return False
        if row.state == "winner" and state == "done":
            return False
        changed = (row.state != state or row.detail_fa != detail_fa
                   or row.detail_en != detail_en)
        row.state = state
        if detail_fa or detail_en:
            row.detail_fa, row.detail_en = detail_fa, detail_en
        return changed

    def _reason(self, engine: str, state: str, reason: str) -> bool:
        text_fa = auto_mode.lock_reason_text(reason, "fa")
        text_en = auto_mode.lock_reason_text(reason, "en")
        return self._set(f"engine:{engine}", state, text_fa, text_en)

    # -- Auto race steps (typed on_step events) ---------------------------
    def apply_auto_step(self, engine: str, state: str,
                        ping_ms: int | None = None,
                        exit_country: str = "",
                        detail: str = "") -> bool:
        if not self.active:
            self.begin()
        if engine == "scan":
            # Only rendered when a scan actually launched/reported.
            fa, en = _scan_detail(detail)
            if state == "scan_done":
                return self._set("scan", "done", fa, en)
            if state == "scan_failed":
                return self._set(
                    "scan", "failed",
                    f"اسکن موازی ناموفق بود: {detail}",
                    f"parallel scan failed: {detail}")
            return self._set("scan", "running", fa, en)
        if engine == "operator":
            return self._set("operator", "done", detail, detail)
        if engine not in auto_mode.ENGINE_ORDER:
            return False
        key = f"engine:{engine}"
        if state == "pending":
            return self._set(key, "queued",
                             "در صف سنجش", "queued for probing")
        if state == "probing":
            return self._set(key, "running", "در حال سنجش…", "probing…")
        if state == "done":
            detail = f"{ping_ms}ms" if ping_ms else ""
            if exit_country:
                detail = f"{detail} · {exit_country}".strip(" ·")
                self.exit_country = exit_country
            return self._set(key, "done", detail, detail)
        if state in ("failed", "skipped"):
            row = self._row(key)
            if row.detail_fa and row.state in TERMINAL:
                return False  # reason already recorded from the log line
            reason = detail if detail in auto_mode.LOCK_REASON_TEXT \
                else ("failed" if state == "failed" else "skipped")
            return self._reason(engine, state, reason)
        if state == "cached":
            return self._set(key, "running",
                             "برندهٔ قبلی این شبکه؛ اتصال مستقیم…",
                             "cached winner for this network; connecting…")
        if state == "memory":
            detail_fa = "وصل‌شدن سریع با اتصال موفق قبلی…"
            detail_en = "fast reconnect via last successful connection…"
            if exit_country:
                detail_fa += f" · خروجی {exit_country}"
                detail_en += f" · exit {exit_country}"
            return self._set(key, "running", detail_fa, detail_en)
        if state == "memory_failed":
            return self._set(
                key, "failed",
                "این بار جواب نداد؛ مسابقهٔ موتورها شروع می‌شود",
                "did not answer this time; racing engines")
        if state in ("winner", "fallback"):
            self.winner = engine
            if exit_country:
                self.exit_country = exit_country
            detail = f"{ping_ms}ms" if ping_ms else ""
            if exit_country:
                detail = f"{detail} · {exit_country}".strip(" ·")
            label_fa = "برندهٔ خودکار؛ در حال اتصال…" if state == "winner" \
                else "موتور جایگزین؛ در حال اتصال…"
            label_en = "Auto winner; connecting…" if state == "winner" \
                else "fallback engine; connecting…"
            if detail:
                label_fa = f"{label_fa} · {detail}"
                label_en = f"{label_en} · {detail}"
            return self._set(key, "winner", label_fa, label_en)
        return False

    # -- home visual state --------------------------------------------------
    def apply_visual(self, state: str, *, engine_label: str = "") -> bool:
        if state == "connecting":
            if not self.active or self.finished:
                self.begin()
            return True
        if state == "connected":
            if not self.active:
                return False
            self.finished = "connected"
            # The race demonstrably ended: engines still queued were
            # never probed because the winner connected first.
            for row in self.rows.values():
                if row.state == "queued" and row.engine:
                    self._reason(row.engine, "skipped", "early_exit")
            detail_fa = detail_en = ""
            if self.winner:
                name = auto_mode.engine_label(self.winner, "fa")
                detail_fa = f"با {name}"
                detail_en = f"via {auto_mode.engine_label(self.winner, 'en')}"
            elif engine_label:
                detail_fa = detail_en = engine_label
            if self.exit_country:
                detail_fa = f"{detail_fa} · خروجی {self.exit_country}".strip(" ·")
                detail_en = f"{detail_en} · exit {self.exit_country}".strip(" ·")
            return self._set("connected", "done", detail_fa, detail_en)
        if state == "error":
            if not self.active:
                return False
            self.finished = "error"
            return self._set("connected", "failed",
                             "اتصال ناموفق بود؛ گزارش زنده را ببین",
                             "connection failed; see Live Logs")
        if state in ("disconnected", "disconnecting"):
            if self.finished == "error" and state == "disconnecting":
                return False
            was = self.active
            self.reset()
            return was
        return False

    # -- log lines ------------------------------------------------------------
    def apply_log(self, message: str) -> bool:
        text = _STAMP_RE.sub("", str(message or "").strip())
        if not text:
            return False
        if text.startswith("[auto]"):
            return self._apply_auto_log(text)
        if not self.active:
            # Manual phase lines only count inside a connect the home
            # visual already announced; stray engine chatter while idle
            # must not pop the card up.
            return False
        return self._apply_engine_log(text)

    def _apply_auto_log(self, text: str) -> bool:
        if not self.active:
            self.begin()
        if text.startswith("[auto] clean scan started"):
            return self._set("scan", "running",
                             "اسکن موازی شروع شد…",
                             "parallel scan started…")
        m = re.match(r"\[auto\] clean scan running: (.+)$", text)
        if m:
            fa, en = _scan_detail(m.group(1))
            return self._set("scan", "running", fa, en)
        m = re.match(r"\[auto\] parallel clean scan: (.+)$", text)
        if m:
            fa, en = _scan_detail(m.group(1))
            return self._set("scan", "done", fa, en)
        m = re.match(r"\[auto\] parallel clean scan failed: (.+)$", text)
        if m:
            return self._set("scan", "failed",
                             f"اسکن موازی ناموفق بود: {m.group(1)}",
                             f"parallel scan failed: {m.group(1)}")
        m = re.match(r"\[auto\] clean scan verified feed: ip=(\S+)", text)
        if m:
            return self._set("clean_ip", "done", m.group(1), m.group(1))
        m = re.match(r"\[auto\] (tor) warm probe (reused|kept)", text)
        if m:
            row = self._row("engine:tor")
            state = "winner" if row.state == "winner" else "running"
            return self._set(
                "engine:tor", state,
                "تور گرمِ سنجش قبلی؛ بدون راه‌اندازی دوباره…",
                "warm Tor probe reused; no restart…")
        m = re.search(r"DNS failed; edge (\S+) blacklisted", text)
        if m:
            return self._set(
                "engine:direct", "failed",
                f"DNS جواب نداد؛ لبهٔ {m.group(1)} در فهرست سیاه رفت",
                f"DNS failed; edge {m.group(1)} blacklisted")
        m = re.match(r"\[auto\] race order=([\w>]+) lock=(\w+)", text)
        if m:
            changed = False
            if m.group(2) not in ("any", ""):
                self.lock = m.group(2)
            for engine in m.group(1).split(">"):
                changed |= self.apply_auto_step(engine, "pending")
            return changed
        m = re.match(r"\[auto\] country lock=(\w+)", text)
        if m:
            self.lock = m.group(1)
            return True
        m = re.match(rf"\[auto\] probing engine=({_ENGINES})\b", text)
        if m:
            return self.apply_auto_step(m.group(1), "probing")
        m = re.match(rf"\[auto\] probe engine=({_ENGINES}) skipped: (.+)$", text)
        if m:
            reason_text = m.group(2)
            reason = ("early_exit" if "early exit" in reason_text
                      else "not_configured"
                      if "not configured" in reason_text
                      else "no_country_guarantee"
                      if "no country guarantee" in reason_text
                      or "does not guarantee" in reason_text
                      else "no_probe" if "no probe" in reason_text
                      else "deadline" if "deadline" in reason_text
                      else "unsupported_country"
                      if "unsupported country" in reason_text
                      or "exit" in reason_text
                      else "skipped")
            return self._reason(m.group(1), "skipped", reason)
        m = re.match(rf"\[auto\] probe engine=({_ENGINES}) failed \((\w+)\)", text)
        if m:
            return self._reason(m.group(1), "failed", m.group(2))
        m = re.match(rf"\[auto\] probe engine=({_ENGINES}) ping=(\d+)ms"
                     r"(?: probe_ms=\d+)?(?: verified)?(?: exit=(\w+))?", text)
        if m:
            return self.apply_auto_step(m.group(1), "done",
                                        int(m.group(2)), m.group(3) or "")
        m = re.match(rf"\[auto\] probe ({_ENGINES}) exit=(\w+) != lock", text)
        if m:
            return self._reason(m.group(1), "failed", "wrong_exit")
        m = re.match(rf"\[auto\] early exit: ({_ENGINES}) at (\d+)ms", text)
        if m:
            return self._set(f"engine:{m.group(1)}", "done",
                             f"{m.group(2)}ms · به‌اندازهٔ کافی سریع بود",
                             f"{m.group(2)}ms · fast enough, race stopped")
        m = re.match(rf"\[auto\] fast reconnect via ({_ENGINES})\b(.*)$",
                     text)
        if m:
            country = re.search(r"country=(\w{2})", m.group(2))
            return self.apply_auto_step(
                m.group(1), "memory",
                exit_country=country.group(1) if country else "")
        m = re.match(rf"\[auto\] fast reconnect ({_ENGINES}) failed", text)
        if m:
            return self.apply_auto_step(m.group(1), "memory_failed")
        m = re.match(rf"\[auto\] cached winner=({_ENGINES})", text)
        if m:
            return self.apply_auto_step(m.group(1), "cached")
        m = re.match(rf"\[auto\] (winner|fallback)=({_ENGINES})", text)
        if m:
            row = self._row(f"engine:{m.group(2)}")
            ping = None
            hit = re.search(r"(\d+)ms", row.detail_en)
            if hit:
                ping = int(hit.group(1))
            return self.apply_auto_step(m.group(2), m.group(1), ping,
                                        self.exit_country)
        m = re.match(rf"\[auto\] ({_ENGINES}) connect failed", text)
        if m:
            return self._reason(m.group(1), "failed", "connect_failed")
        m = re.match(rf"\[auto\] connected via ({_ENGINES})", text)
        if m:
            self.winner = m.group(1)
            name = auto_mode.engine_label(m.group(1), "fa")
            return self._set(f"engine:{m.group(1)}", "winner",
                             f"وصل شد با {name}",
                             f"connected via "
                             f"{auto_mode.engine_label(m.group(1), 'en')}")
        if text.startswith("[auto] failed:"):
            self.finished = "error"
            return self._set("connected", "failed",
                             "حالت خودکار ناموفق بود",
                             "Auto mode failed")
        # The typed on_step echo ui.py logs: "[auto] <engine> <state> …"
        m = re.match(rf"\[auto\] ({_ENGINES}) (pending|probing|done|failed|"
                     r"skipped|cached|memory|memory_failed|winner|fallback)"
                     r"(?: (\d+)ms)?(?: exit=(\w+))?", text)
        if m:
            return self.apply_auto_step(
                m.group(1), m.group(2),
                int(m.group(3)) if m.group(3) else None, m.group(4) or "")
        return False

    def _apply_engine_log(self, text: str) -> bool:
        # fix368 parity: Android's per-engine scan report line
        # "[SCAN] engine=X checked=a/b accepted=c selected=.. source=.."
        # renders as the same visible scan step with honest counts.
        m = re.match(
            r"\[SCAN\] engine=(\S+) checked=(\d+)/(\d+) accepted=(\d+)"
            r"(?: selected=(\S+))?(?: source=(\S+))?(?: running=(true|false))?",
            text)
        if m:
            engine, checked, total, accepted, selected, source, running = m.groups()
            fa = f"{checked}/{total} بررسی شد · {accepted} پذیرفته شد"
            en = f"{checked}/{total} checked · {accepted} accepted"
            if selected and selected != "none":
                fa += f" · {selected}"
                en += f" · {selected}"
            if source:
                fa += f" · {source}"
                en += f" · {source}"
            if running == "true":
                state = "running"
            elif int(accepted) > 0:
                state = "done"
            elif int(checked) == 0 and source == "cache":
                state = "skipped"
            else:
                state = "failed"
            return self._set("scan", state, fa, en)
        m = re.search(r"DNS failed; edge (\S+) blacklisted", text)
        if m:
            return self._set(
                "direct", "failed",
                f"DNS جواب نداد؛ لبهٔ {m.group(1)} در فهرست سیاه رفت",
                f"DNS failed; edge {m.group(1)} blacklisted")
        # --- WARP key / certificate ---
        if re.match(r"(Key fetch|Key:? |Cert:? |Clean-IP scan for the key|New certificate|New MASQUE certificate)", text):
            if re.match(r"(Key fetch done|Cert: MASQUE certificate saved|"
                        r"Key:? saved WARP key|Key fetch: .* won|Cert:? MASQUE certificate saved|New certificate saved)", text):
                return self._set("key", "done", "آماده است", "ready")
            return self._set("key", "running", "در حال گرفتن کلید…",
                             "fetching the key…")
        # --- MASQUE clean-IP scan (real tried/rejected counts) ---
        if re.match(r"(Scanning |Scan \S+ trying|Scan MASQUE gateways|"
                    r"Clean-IP scan|Direct IP scan \d+|Clean HTTP/2 list|"
                    r"Clean list empty|Trying saved clean address|"
                    r"Saved clean address rejected|Every saved address failed)", text):
            self._scan_tried += 1
            return self._set(
                "scan", "running",
                f"{self._scan_tried} آدرس بررسی شد"
                + (f" · {self._scan_rejected} رد شد" if self._scan_rejected else ""),
                f"{self._scan_tried} addresses probed"
                + (f" · {self._scan_rejected} rejected" if self._scan_rejected else ""))
        if text.startswith("Rejected ") or re.match(
                r"Scan \S+ (timeout|reset|eof|400|access-denied|certificate|other)$",
                text):
            self._scan_rejected += 1
            return self._set(
                "scan", "running",
                f"{self._scan_tried} آدرس بررسی شد · {self._scan_rejected} رد شد",
                f"{self._scan_tried} addresses probed · "
                f"{self._scan_rejected} rejected")
        m = re.match(r"(?:Accepted|Saved clean HTTP/2 address|"
                     r"Saved clean address accepted|Clean IP for key/cert:|"
                     r"CLEAN IP: using session preferred|MASQUE accepted)\s+(\S+)", text)
        if m:
            addr = m.group(1)
            self._set("scan", "done",
                      f"{self._scan_tried} آدرس بررسی شد" if self._scan_tried else "",
                      f"{self._scan_tried} addresses probed" if self._scan_tried else "")
            return self._set("clean_ip", "done", addr, addr)
        if text.startswith("Scan finished"):
            return self._set("scan", "done", "اسکن تمام شد", "scan finished")
        # --- MASQUE session ---
        if text.startswith("MASQUE start"):
            return self._set("masque", "running", "در حال شروع…", "starting…")
        m = re.match(r"Connecting MASQUE over (\S+)", text)
        if m:
            return self._set("masque", "running",
                             f"روی {m.group(1)}…", f"over {m.group(1)}…")
        m = re.match(r"HTTP/(\d) started$", text)
        if m:
            return self._set("masque", "done",
                             f"نشست HTTP/{m.group(1)} بالا آمد",
                             f"HTTP/{m.group(1)} session is up")
        m = re.match(r"Outer attempt (\d+)/(\d+): (.+?) \(", text)
        if m:
            return self._set("masque", "running",
                             f"تلاش {m.group(1)} از {m.group(2)}: {m.group(3)}",
                             f"attempt {m.group(1)}/{m.group(2)}: {m.group(3)}")
        m = re.match(r"(\S+) is carrying the outer leg$", text)
        if m:
            return self._set("masque", "done",
                             f"{m.group(1)} تونل را می‌برد",
                             f"{m.group(1)} is carrying the tunnel")
        if text.startswith("Parallel MASQUE: session"):
            return self._set("masque", "done", "نشست موازی بالا آمد",
                             "parallel session is up")
        if text.startswith("No WARP transport came up"):
            return self._set("masque", "failed",
                             "وارپ بالا نیامد؛ سایفون به‌تنهایی ادامه می‌دهد",
                             "WARP did not come up; Psiphon continues alone")
        # --- Psiphon ---
        m = re.match(r"Psiphon region: (.+)$", text)
        if m:
            return self._set("psiphon", "running",
                             f"منطقه: {m.group(1)}", f"region: {m.group(1)}")
        m = re.match(r"Psiphon connected via (\S+)$", text)
        if m:
            return self._set("psiphon", "done",
                             f"وصل شد (روش {m.group(1)})",
                             f"connected (strategy {m.group(1)})")
        m = re.match(r"Connected in (?:nearby country )?(.+)$", text)
        if m:
            where = m.group(1)
            code = re.search(r"\(([A-Z]{2})\)$", where)
            if code:
                self.exit_country = code.group(1)
            return self._set("psiphon", "done",
                             f"خروجی سایفون: {where}",
                             f"Psiphon exit: {where}")
        # --- Xray config tries / auto-pick ---
        m = re.match(r"AUTO PICK: (?:quality )?probe (?:done )?(\d+)/(\d+)", text)
        if m:
            done = "done" in text
            return self._set("autopick", "done" if done else "running",
                             f"{m.group(1)} از {m.group(2)} کانفیگ",
                             f"{m.group(1)} of {m.group(2)} configs")
        if text.startswith("AUTO PICK:"):
            return self._set("autopick", "running", "در حال سنجش…", "probing…")
        m = re.match(r"CONFIG TRY (\d+)/(\d+) (\S+)", text)
        if m:
            return self._set("config", "running",
                             f"{m.group(1)} از {m.group(2)}: {m.group(3)}",
                             f"{m.group(1)} of {m.group(2)}: {m.group(3)}")
        if text.startswith("CONFIG FAIL"):
            self._config_fails += 1
            return self._set("config", "running",
                             f"{self._config_fails} کانفیگ جواب نداد؛ ادامه…",
                             f"{self._config_fails} config(s) failed; trying next…")
        m = re.match(r"CONFIG WIN (\S+)", text)
        if m:
            return self._set("config", "done", m.group(1), m.group(1))
        m = re.match(r"COUNTRY SELECT (\w+) profiles=(\d+)", text)
        if m:
            return self._set("config", "running",
                             f"قفل {m.group(1)} · {m.group(2)} کانفیگ",
                             f"lock {m.group(1)} · {m.group(2)} configs")
        # --- Direct ---
        m = re.match(r"Direct connecting: (.+)$", text)
        if m:
            return self._set("direct", "running", m.group(1), m.group(1))
        if re.match(r"Direct (Aether|native) (startup|source)", text):
            return self._set("direct", "running", "در حال بالا آمدن…",
                             "starting…")
        if re.match(r"Direct (Aether|native) ready", text):
            return self._set("direct", "done", "آماده است", "ready")
        if text == "Direct connected":
            return self._set("direct", "done", "متصل شد", "connected")
        # --- Panel / SSH ---
        m = re.match(r"\[PANEL\] starting (\S+)", text)
        if m:
            return self._set("panel", "running",
                             f"پروتکل {m.group(1)}…", f"{m.group(1)}…")
        m = re.match(r"\[ssh\] connected (.+)$", text)
        if m:
            return self._set("ssh", "done", m.group(1), m.group(1))
        # --- Verified exit ---
        m = re.match(r"Exit IP (\S+) \((\w+)\)$", text)
        if m:
            self.exit_country = m.group(2)
            return self._set("exit", "done",
                             f"{m.group(1)} · {m.group(2)}",
                             f"{m.group(1)} · {m.group(2)}")
        m = re.match(r"(?:Public IP \(PoW exit\):|Direct public IP:) "
                     r"(\S+)(?: \(?(\w{2})\)?)?", text)
        if m:
            if m.group(2):
                self.exit_country = m.group(2)
            detail = m.group(1) + (f" · {m.group(2)}" if m.group(2) else "")
            return self._set("exit", "done", detail, detail)
        m = re.match(r"\[PANEL\] verified exit ip=(\S+) country=(\S+)", text)
        if m:
            if m.group(2) != "-":
                self.exit_country = m.group(2)
            return self._set("exit", "done",
                             f"{m.group(1)} · {m.group(2)}",
                             f"{m.group(1)} · {m.group(2)}")
        m = re.match(r"\[ssh\] verified exit (\S+)(?: \((\w+)\))?", text)
        if m:
            if m.group(2):
                self.exit_country = m.group(2)
            detail = m.group(1) + (f" · {m.group(2)}" if m.group(2) else "")
            return self._set("exit", "done", detail, detail)
        m = re.match(r"Direct country exit verified (\w+)", text)
        if m:
            self.exit_country = m.group(1)
            return self._set("exit", "done",
                             f"خروجی {m.group(1)} تأیید شد",
                             f"{m.group(1)} exit verified")
        if text.startswith(("Outer path verified",
                            "Direct DNS and HTTPS verified")):
            return self._set("exit", "done", "مسیر خروجی تأیید شد",
                             "exit path verified")
        # --- TUN / Windows proxy ---
        m = re.match(r"TUN verified: DNS (\d+) ms, HTTPS (\d+) ms, "
                     r"exit (\S+) \((\S+)\)", text)
        if m:
            self.exit_country = m.group(4)
            return self._set("tun", "done",
                             f"بررسی شد · خروجی {m.group(3)} ({m.group(4)})",
                             f"verified · exit {m.group(3)} ({m.group(4)})")
        if text.startswith("TUN verified"):
            return self._set("tun", "done", "بررسی شد", "verified")
        if text.startswith("TUN repair"):
            return self._set("tun", "running", "در حال تعمیر خودکار…",
                             "repairing…")
        if text.startswith("TUN check failed"):
            return self._set("tun", "failed", "بررسی تونل ناموفق بود",
                             "tunnel check failed")
        if text.startswith("TUN unavailable"):
            return self._set("tun", "skipped",
                             "در دسترس نبود؛ پروکسی ویندوز استفاده شد",
                             "unavailable; Windows proxy used instead")
        m = re.match(r"Windows system proxy enabled HTTP=(\d+) SOCKS=(\d+)",
                     text)
        if m:
            return self._set("proxy", "done",
                             f"روشن شد (HTTP {m.group(1)}، SOCKS {m.group(2)})",
                             f"on (HTTP {m.group(1)}, SOCKS {m.group(2)})")
        if text.startswith("TIP PoW ready"):
            return self._set("connected", "done",
                             text.replace("TIP PoW ready · ", ""),
                             text.replace("TIP PoW ready · ", ""))
        return False

    # -- presentation -------------------------------------------------------
    def header(self, language: str = "fa") -> str:
        if self.finished == "connected":
            return "Connected" if language == "en" else "متصل شد"
        if self.finished == "error":
            return "Connection failed" if language == "en" else "اتصال ناموفق بود"
        title = "Connection steps" if language == "en" else "مراحل اتصال"
        if self.lock:
            title += f" · {auto_mode.country_label(self.lock, language)}"
        return title

    def summary(self, language: str = "fa") -> str:
        done = sum(1 for r in self.rows.values()
                   if r.state in ("done", "winner"))
        total = len(self.rows)
        if self.finished == "connected":
            parts = ["✓ " + ("Connected" if language == "en" else "وصل شد")]
            if self.winner:
                parts.append(auto_mode.engine_label(self.winner, language))
            if self.exit_country:
                parts.append(("exit " if language == "en" else "خروجی ")
                             + self.exit_country)
            parts.append(f"{done}/{total} "
                         + ("steps" if language == "en" else "مرحله"))
            return " · ".join(parts)
        if self.finished == "error":
            return ("✕ " + ("Connection failed" if language == "en"
                            else "اتصال ناموفق بود")
                    + f" · {done}/{total}")
        return self.header(language)


# ---------------------------------------------------------------------------
# Card widget (Stitch overlay on Home)
# ---------------------------------------------------------------------------

_GLYPHS = {"queued": "○", "running": "◐", "done": "✓",
           "skipped": "–", "failed": "✕", "winner": "★"}
_STATE_COLORS = {"queued": "#8CA3BF", "running": "#F59E0B",
                 "done": "#22C55E", "skipped": "#8CA3BF",
                 "failed": "#FF3344", "winner": "#2196F3"}


def _tokens(light: bool) -> dict:
    if light:
        return {"surface": "#FFFFFF", "bg": "#F6F8FB", "text": "#0E1A2B",
                "muted": "#5B718C", "border": "#D7E2EF", "accent": "#2196F3"}
    return {"surface": "#131C2E", "bg": "#0B1220", "text": "#E8EEF7",
            "muted": "#8CA3BF", "border": "#24344F", "accent": "#2196F3"}


if _HAS_QT:
    class ConnectStepsCard(QFrame):
        """Compact live checklist overlay; collapses to a summary chip."""

        MAX_ROWS_HEIGHT = 272

        def __init__(self, parent=None, *, language: str = "fa") -> None:
            super().__init__(parent)
            self.setObjectName("connectStepsCard")
            self.setAttribute(Qt.WA_StyledBackground, True)
            self.model = ConnectStepsModel()
            self._language = "en" if language == "en" else "fa"
            self._collapsed = False
            self._dismissed = False
            self._pulse = False
            root = QVBoxLayout(self)
            root.setContentsMargins(16, 10, 16, 12)
            root.setSpacing(6)
            head = QHBoxLayout()
            head.setSpacing(8)
            self.title_label = QLabel()
            self.title_label.setObjectName("connectStepsTitle")
            self.elapsed_label = QLabel()
            self.elapsed_label.setObjectName("connectStepsElapsed")
            self.toggle_btn = QPushButton("▾")
            self.toggle_btn.setObjectName("connectStepsToggle")
            self.toggle_btn.setFixedSize(30, 30)
            self.toggle_btn.setCursor(Qt.PointingHandCursor)
            self.toggle_btn.clicked.connect(self._toggle_collapsed)
            self.close_btn = QPushButton("✕")
            self.close_btn.setObjectName("connectStepsClose")
            self.close_btn.setFixedSize(30, 30)
            self.close_btn.setCursor(Qt.PointingHandCursor)
            self.close_btn.clicked.connect(self._dismiss)
            head.addWidget(self.title_label, 1)
            head.addWidget(self.elapsed_label)
            head.addWidget(self.toggle_btn)
            head.addWidget(self.close_btn)
            root.addLayout(head)
            self.scroll = QScrollArea()
            self.scroll.setObjectName("connectStepsScroll")
            self.scroll.setWidgetResizable(True)
            self.scroll.setFrameShape(QFrame.NoFrame)
            self.scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarAlwaysOff)
            self.rows_host = QWidget()
            self.rows_layout = QVBoxLayout(self.rows_host)
            self.rows_layout.setContentsMargins(0, 0, 0, 0)
            self.rows_layout.setSpacing(2)
            self.rows_layout.addStretch(1)
            self.scroll.setWidget(self.rows_host)
            root.addWidget(self.scroll)
            self._row_widgets: dict[str, tuple] = {}
            self._tick = QTimer(self)
            self._tick.setInterval(500)
            self._tick.timeout.connect(self._on_tick)
            self._collapse_timer = QTimer(self)
            self._collapse_timer.setSingleShot(True)
            self._collapse_timer.setInterval(2600)
            self._collapse_timer.timeout.connect(
                lambda: self._set_collapsed(True))
            self.refresh_theme()
            self.hide()

        # -- public feed --------------------------------------------------
        def begin(self, *, lock: str = "") -> None:
            self.model.begin(lock=lock)
            self._dismissed = False
            self._collapsed = False
            self._collapse_timer.stop()
            self._rebuild()
            self._sync_visibility()

        def apply_auto_step(self, engine, state, ping_ms=None,
                            exit_country="", detail="") -> None:
            if self.model.apply_auto_step(engine, state, ping_ms,
                                          exit_country, detail):
                self._rebuild()
            self._sync_visibility()

        def apply_log(self, message: str) -> None:
            if self.model.apply_log(message):
                self._rebuild()
            self._sync_visibility()

        def apply_visual(self, state: str, *, engine_label: str = "") -> None:
            was_finished = self.model.finished
            if state == "connecting" and (not self.model.active
                                          or self.model.finished):
                self.begin()
            elif self.model.apply_visual(state, engine_label=engine_label):
                self._rebuild()
            if state == "connected" and self.model.active:
                self._collapsed = False
                self._collapse_timer.start()
            elif state == "error":
                self._collapse_timer.stop()
                self._collapsed = False
            elif state in ("disconnected", "disconnecting"):
                self._collapse_timer.stop()
            self._sync_visibility()

        def set_language(self, language: str) -> None:
            self._language = "en" if language == "en" else "fa"
            self.setLayoutDirection(Qt.LeftToRight if language == "en"
                                    else Qt.RightToLeft)
            self._rebuild()
            self._sync_visibility()

        def refresh_theme(self) -> None:
            try:
                from . import theme as _theme
                light = _theme.effective_mode() == "light"
            except Exception:
                light = False
            t = _tokens(light)
            self.setStyleSheet(f"""
QFrame#connectStepsCard {{ background: {t['surface']};
    border: 1px solid {t['border']}; border-radius: 20px; }}
QLabel#connectStepsTitle {{ color: {t['text']}; font-size: 15px;
    font-weight: 700; }}
QLabel#connectStepsElapsed {{ color: {t['muted']}; font-size: 12px; }}
QPushButton#connectStepsToggle, QPushButton#connectStepsClose {{
    background: {t['bg']}; border: 1px solid {t['border']};
    border-radius: 15px; color: {t['muted']}; font-size: 13px; padding: 0; }}
QPushButton#connectStepsToggle:hover, QPushButton#connectStepsClose:hover {{
    color: {t['text']}; border-color: {t['accent']}; }}
QScrollArea#connectStepsScroll {{ background: transparent; border: none; }}
QScrollArea#connectStepsScroll > QWidget > QWidget {{ background: transparent; }}
QLabel#connectStepGlyph {{ font-size: 15px; font-weight: 700; }}
QLabel#connectStepText {{ color: {t['text']}; font-size: 13.5px; }}
QLabel#connectStepDetail {{ color: {t['muted']}; font-size: 12.5px; }}
QScrollArea#connectStepsScroll QScrollBar:vertical {{ width: 6px;
    background: transparent; margin: 2px 0; }}
QScrollArea#connectStepsScroll QScrollBar::handle:vertical {{
    background: {t['border']}; border-radius: 3px; min-height: 24px; }}
QScrollArea#connectStepsScroll QScrollBar::add-line:vertical,
QScrollArea#connectStepsScroll QScrollBar::sub-line:vertical {{
    height: 0; }}
""")
            self._rebuild()

        # -- internals ------------------------------------------------------
        def _dismiss(self) -> None:
            self._dismissed = True
            self._sync_visibility()

        def _toggle_collapsed(self) -> None:
            self._collapse_timer.stop()
            self._set_collapsed(not self._collapsed)

        def _set_collapsed(self, collapsed: bool) -> None:
            self._collapsed = collapsed
            self._rebuild()
            self._sync_visibility()

        def _on_tick(self) -> None:
            self._pulse = not self._pulse
            self._update_elapsed()
            for key, widgets in self._row_widgets.items():
                glyph = widgets[0]
                row = self.model.rows.get(key)
                if row is not None and row.state == "running":
                    glyph.setText("◐" if self._pulse else "◑")

        def _update_elapsed(self) -> None:
            if self.model.active and not self.model.finished:
                self.elapsed_label.setText(f"{int(self.model.elapsed_s())}s")
            else:
                self.elapsed_label.setText("")

        def _rebuild(self) -> None:
            model = self.model
            self.title_label.setText(
                model.summary(self._language) if self._collapsed
                else model.header(self._language))
            self.toggle_btn.setText("▸" if self._collapsed else "▾")
            self.scroll.setVisible(not self._collapsed)
            # Drop widgets for rows that no longer exist (new connect).
            for key in list(self._row_widgets):
                if key not in model.rows:
                    self._row_widgets.pop(key)[3].deleteLater()
            for key, row in model.rows.items():
                widgets = self._row_widgets.get(key)
                if widgets is None:
                    line = QWidget()
                    layout = QHBoxLayout(line)
                    layout.setContentsMargins(2, 1, 2, 1)
                    layout.setSpacing(8)
                    glyph = QLabel()
                    glyph.setObjectName("connectStepGlyph")
                    glyph.setFixedWidth(20)
                    glyph.setAlignment(Qt.AlignCenter)
                    text = QLabel()
                    text.setObjectName("connectStepText")
                    detail = QLabel()
                    detail.setObjectName("connectStepDetail")
                    detail.setAlignment(Qt.AlignLeft if self._language == "en"
                                        else Qt.AlignRight)
                    layout.addWidget(glyph)
                    layout.addWidget(text)
                    layout.addWidget(detail, 1)
                    self.rows_layout.insertWidget(
                        self.rows_layout.count() - 1, line)
                    widgets = (glyph, text, detail, line)
                    self._row_widgets[key] = widgets
                glyph, text, detail = widgets[:3]
                glyph.setText(_GLYPHS.get(row.state, "○"))
                glyph.setStyleSheet(
                    f"color: {_STATE_COLORS.get(row.state, '#8CA3BF')};")
                text.setText(row.text(self._language))
                detail.setText(row.detail(self._language))
            rows_height = min(self.MAX_ROWS_HEIGHT,
                              30 * max(1, len(model.rows)) + 4)
            self.scroll.setFixedHeight(rows_height if not self._collapsed
                                       else 0)
            self._update_elapsed()
            # Keep the running row in view.
            running = [k for k, r in model.rows.items()
                       if r.state == "running"]
            if running and running[-1] in self._row_widgets:
                glyph = self._row_widgets[running[-1]][0]
                self.scroll.ensureWidgetVisible(
                    self._row_widgets[running[-1]][3], 0, 30)

        def _sync_visibility(self) -> None:
            show = self.model.visible and not self._dismissed
            self.setVisible(show)
            if show:
                if not self._tick.isActive():
                    self._tick.start()
                parent = self.parentWidget()
                if parent is not None:
                    self.raise_()
                    position = getattr(self.window(),
                                       "_position_connect_steps", None)
                    # MainWindow positions us; fall back to bottom anchor.
                    if callable(position):
                        position()
                    else:
                        self.adjustSize()
                        width = min(560, max(320, parent.width() - 24))
                        self.setGeometry((parent.width() - width) // 2,
                                         parent.height() - self.height() - 12,
                                         width, self.height())
            else:
                self._tick.stop()

    __all__ = ["ConnectStepsModel", "ConnectStepsCard", "Step"]
else:
    __all__ = ["ConnectStepsModel", "Step"]
