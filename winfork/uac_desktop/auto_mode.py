"""Auto engine mode (Windows parity with Android ``engine/auto/``).

Auto is *not* another engine: it is a separate boolean layered over the
existing selection, exactly like Android's ``AutoModeStore``. The user's
last real engine is persisted separately (``last_real_engine`` — never an
``"auto"`` engine id, so no engine switch/theme/status code ever sees it)
and doubles as the fallback when every probe fails.

The race (Android ``connectAutoRace`` semantics):

1. A fresh per-network winner (6 h TTL, keyed by a network fingerprint)
   connects directly; the race only runs when that connect fails.
2. Otherwise engines are probed in PARALLEL (2.8.2; the sequential
   race summed every slow budget — US lock on Irancell took ~85 s
   before Tor won). Launch order still follows the ranking below and
   PoW/Direct (same Aether family, shared ports/data dir) are
   serialised against each other, but Xray/Tor/Geph/Panel/SSH run
   concurrently with them, so the race costs the slowest *needed*
   probe, not the sum. Unlocked, the ranked Xray
   config is probed first (Android speed fix: sequential probing of the
   slow engines first wasted ~127 s), then the previous engine, then
   the operator order; Tor's slow bootstrap stays last unless it is the
   previous engine. Under a country lock (any locked country, not one
   special case) the order is PoW, Xray, Tor, Panel, SSH, Geph, Direct:
   engines that can target the locked country by construction first,
   config-dependent engines next (unconfigured ones are preflight-skipped
   instantly, before any probing), and Direct last — its locked exit is
   the same Psiphon layer as PoW, so it is the duplicate, slowest path.
   Probes are SOCKS-level *real* pings: one real HTTPS request through
   the engine's SOCKS port, timed. A probe must leave its core stopped
   (Tor may stay warm for adoption, never Connected) and must never
   publish Connected.
3. Early exit: a *verified* ping ≤ 800 ms wins immediately and the
   remaining slow engines are skipped; under a lock the verified exit
   must also match the locked country. Unlocked, an unverified ping
   ≤ 300 ms is still good enough. Remaining engines are reported
   ``skipped`` with the ``early_exit`` reason (FA/EN live steps).
4. Candidates are the ranked winners; the winner connects, and on failure
   exactly one fallback (next-best probed, else the previous engine) is
   tried before the error surfaces. All probes failing falls back to the
   previous engine instead of dead-ending.

Fast-reconnect memory: the last *successful* Auto connection (engine,
opaque ``config_ref``, locked country, verified exit IP/country,
timestamp, network fingerprint) is persisted for 7 days. The next Auto
connect tries that exact connection first — one bounded, verified
attempt — and only falls back to the cached winner / full race when it
fails. Two consecutive fast-reconnect failures forget it. See
``AutoStore.record_success`` / ``memory_candidate`` / ``record_failure``
and ``plan_fast_reconnect``; ``AutoRacer`` runs the memory attempt when
the parent supplies ``memory_connect`` (it owns config selection and
must enforce the timeout budget it is handed).

This module is UI-independent. The parent registers one probe callable
per engine it can start SOCKS-only (``EngineProbe``) and one
``connect(engine_id)`` callable that runs the existing per-engine connect
path; visible race steps are delivered through the ``on_step`` callback
(engine + state + live ping, FA/EN labels) for the connect overlay.
``run()`` blocks — call it on a worker thread, like the coordinators.
"""

from __future__ import annotations

import hashlib
import importlib
import ipaddress
import json
import socket
import threading
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

from .paths import DATA_DIR

STORE_FILE = DATA_DIR / "auto-engine.json"

#: Probe order (Android order minus Serverless, which Windows does not
#: have; Direct precedes PoW as they share the Aether family).
ENGINE_ORDER = ("xray", "geph", "direct", "panel", "ssh", "pow", "tor")
#: Probe order under a country lock (any country): PoW/Xray/Tor can
#: target the locked country by construction, so they go first;
#: Panel/SSH/Geph are config-dependent (preflight instant-skip when
#: unconfigured); Direct is last (same Psiphon country layer as PoW).
LOCK_ENGINE_ORDER = ("pow", "xray", "tor", "panel", "ssh", "geph", "direct")
#: Engines whose locked exit is targeted by construction.
LOCK_CAPABLE_ENGINES = ("pow", "xray", "tor")
ENGINE_LABELS = {
    "xray": ("Xray", "Xray"),
    "geph": ("Geph", "Geph"),
    "direct": ("TIP Direct", "TIP Direct"),
    "panel": ("TIP Panel", "TIP Panel"),
    "ssh": ("TIP SSH", "TIP SSH"),
    "pow": ("TIP PoW", "TIP PoW"),
    "tor": ("Tor + WebTunnel", "Tor + WebTunnel"),
}
#: Per-engine *unlocked Auto* probe budgets in seconds. With the
#: parallel race (2.8.2) a generous budget no longer taxes the winner:
#: a verified early exit abandons slow probes instead of waiting for
#: them, so PoW/Direct/Tor get time to behave like their manual
#: upstream connect (same scan mode/strategy/provider memory — the
#: probe must not be a degraded turbo variant of the winner connect).
#: A manual PoW/Direct connect never reads this table.
PROBE_TIMEOUTS = {
    "xray": 30.0, "geph": 25.0, "direct": 30.0, "panel": 25.0,
    "ssh": 25.0, "pow": 30.0, "tor": 45.0,
}
#: Probe budgets under a country lock (any country). PoW covers the
#: MASQUE outer leg plus a 60 s Psiphon region establish (the old
#: 25 s region phase timed out on Irancell US while Tor eventually
#: won at ~85 s); Xray covers full parallel screening (up to 72
#: candidates, not a truncated 4); Tor covers a cold bootstrap.
#: Because probes run in parallel these budgets overlap — the race
#: deadline below, not their sum, bounds the wait.
LOCK_PROBE_TIMEOUTS = {
    "xray": 60.0, "geph": 25.0, "direct": 45.0, "panel": 25.0,
    "ssh": 25.0, "pow": 100.0, "tor": 60.0,
}
#: Overall locked-race probe deadline (seconds, memory/cache excluded).
LOCK_RACE_DEADLINE_S = 150.0
#: Fast upstream-like priority (Armin, 2.8.2): Auto with no lock —
#: and a US lock, whose exit is then verified for real — first tries
#: TIP Direct MASQUE+WARP *without* Psiphon, exactly as upstream
#: connects, before any scan/race. Quick fail (this budget) falls
#: back to memory/cache/race; nothing is removed. Other locks skip
#: it: a bare WARP exit cannot promise their country.
FAST_DIRECT_LOCKS = ("", "US")
FAST_DIRECT_TIMEOUT_S = 20.0


def fast_direct_applies(lock: str = "") -> bool:
    return normalize_lock(lock) in FAST_DIRECT_LOCKS


#: Engines sharing one core family/ports/data dir: never probed at the
#: same instant (the second waits, and is skipped if the race is
#: decided meanwhile). Everything else probes in parallel.
PROBE_FAMILY_GROUPS = (frozenset(("pow", "direct")),)
EARLY_EXIT_PING_MS = 300
#: A probe that already verified real HTTPS through its SOCKS port at
#: or under this ping is a proven-good winner: accept it at once and
#: skip the remaining slow engines instead of burning ~127 s probing
#: PoW/Direct/Tor for a maybe-better ping (Android log, Armin
#: 2026-12-12). One bar, locked or not; under a lock the verified exit
#: country must additionally match the lock (lock honesty).
VERIFIED_EARLY_EXIT_PING_MS = 800
#: Back-compat name for the same bar under a country lock.
LOCK_EARLY_EXIT_PING_MS = VERIFIED_EARLY_EXIT_PING_MS
WINNER_TTL_SECONDS = 6 * 60 * 60  # a network's winner is trusted 6 hours

#: Fast-reconnect memory: the last successful Auto connection is tried
#: first for 7 days; 2 consecutive failed fast attempts forget it.
MEMORY_TTL_SECONDS = 7 * 24 * 60 * 60
MEMORY_MAX_STRIKES = 2
#: Bounded budget for the single memory attempt, per engine. Deliberately
#: below the probe budgets (a known-good connection should come up fast;
#: Tor/PoW/Direct bootstraps are inherently slower). The parent's
#: ``memory_connect`` must raise by this deadline — the racer never
#: abandons a connect thread, which could still be mutating engine state
#: while the race probes.
MEMORY_TIMEOUTS = {
    "xray": 15.0, "geph": 20.0, "direct": 15.0, "panel": 20.0,
    "ssh": 20.0, "pow": 15.0, "tor": 35.0,
}
#: Locked fast-reconnect keeps the full PoW/Direct budget (a locked
#: Psiphon exit legitimately takes longer); unlocked Auto is cut.
LOCK_MEMORY_TIMEOUTS = {**MEMORY_TIMEOUTS, "direct": 45.0, "pow": 75.0,
                        "tor": 60.0, "xray": 30.0}
MEMORY_DEFAULT_TIMEOUT = 20.0


def memory_timeout_s(engine: str, lock: str = "") -> float:
    """Bounded fast-reconnect budget (seconds) for one engine."""
    table = LOCK_MEMORY_TIMEOUTS if normalize_lock(lock) else MEMORY_TIMEOUTS
    return table.get(engine, MEMORY_DEFAULT_TIMEOUT)

ProbeFn = Callable[[float, str], "ProbeOutcome | tuple | int | None"]
# (timeout_s, lock_country) -> outcome | (ping_ms, exit_country) | ping | None
ConnectFn = Callable[[str, str], None]      # (engine, lock_country); raises


@dataclass(frozen=True)
class ProbeOutcome:
    """One probe result: real ping + verified exit country ('' unknown)."""

    ping_ms: int
    exit_country: str = ""
    probe_ms: int = 0       # total probe duration, NOT the ping
    verified: bool = False  # real HTTPS verified through probe SOCKS


def normalize_outcome(raw) -> ProbeOutcome | None:
    if raw is None:
        return None
    probe_ms, verified = 0, False
    if isinstance(raw, ProbeOutcome):
        ping, country = raw.ping_ms, raw.exit_country
        probe_ms, verified = raw.probe_ms, raw.verified
    elif isinstance(raw, (tuple, list)) and raw:
        ping = raw[0]
        country = raw[1] if len(raw) > 1 else ""
        probe_ms = raw[2] if len(raw) > 2 else 0
        verified = bool(raw[3]) if len(raw) > 3 else False
    else:
        ping, country = raw, ""
    try:
        ping = int(ping); probe_ms = int(probe_ms or 0)
    except (TypeError, ValueError):
        return None
    if ping <= 0:
        return None
    return ProbeOutcome(ping, str(country or "").strip().upper(),
                        max(0, probe_ms), verified)


def normalize_lock(code: str | None) -> str:
    key = str(code or "").strip().upper()
    return key if len(key) == 2 and key.isalpha() and key.isascii() else ""


# --------------------------------------------------------------------------
# Country lock catalogue (flag derived from the ISO code)
# --------------------------------------------------------------------------

#: (code, English name, Persian name); recommended exits first, mirroring
#: the Android Auto country picker.
COUNTRIES: tuple[tuple[str, str, str], ...] = (
    ("DE", "Germany", "آلمان"), ("NL", "Netherlands", "هلند"),
    ("FR", "France", "فرانسه"), ("FI", "Finland", "فنلاند"),
    ("AT", "Austria", "اتریش"), ("CH", "Switzerland", "سوئیس"),
    ("PL", "Poland", "لهستان"), ("SG", "Singapore", "سنگاپور"),
    ("JP", "Japan", "ژاپن"), ("US", "United States", "آمریکا"),
    ("GB", "United Kingdom", "بریتانیا"), ("CA", "Canada", "کانادا"),
    ("SE", "Sweden", "سوئد"), ("TR", "Türkiye", "ترکیه"),
    ("AE", "United Arab Emirates", "امارات"), ("AU", "Australia", "استرالیا"),
    ("BE", "Belgium", "بلژیک"), ("CZ", "Czechia", "چک"),
    ("DK", "Denmark", "دانمارک"), ("ES", "Spain", "اسپانیا"),
    ("IE", "Ireland", "ایرلند"), ("IN", "India", "هند"),
    ("IT", "Italy", "ایتالیا"), ("NO", "Norway", "نروژ"),
    ("RO", "Romania", "رومانی"), ("RS", "Serbia", "صربستان"),
    ("ID", "Indonesia", "اندونزی"), ("HK", "Hong Kong", "هنگ‌کنگ"),
    ("KR", "South Korea", "کره جنوبی"), ("TW", "Taiwan", "تایوان"),
    ("IL", "Israel", "اسرائیل"), ("IS", "Iceland", "ایسلند"),
    ("UA", "Ukraine", "اوکراین"), ("BG", "Bulgaria", "بلغارستان"),
    ("HR", "Croatia", "کرواسی"), ("HU", "Hungary", "مجارستان"),
    ("LT", "Lithuania", "لیتوانی"), ("LV", "Latvia", "لتونی"),
    ("EE", "Estonia", "استونی"), ("GR", "Greece", "یونان"),
    ("PT", "Portugal", "پرتغال"), ("SK", "Slovakia", "اسلواکی"),
    ("SI", "Slovenia", "اسلوونی"), ("LU", "Luxembourg", "لوکزامبورگ"),
    ("MT", "Malta", "مالت"), ("CY", "Cyprus", "قبرس"),
    ("AR", "Argentina", "آرژانتین"), ("BR", "Brazil", "برزیل"),
    ("MX", "Mexico", "مکزیک"), ("CL", "Chile", "شیلی"),
    ("ZA", "South Africa", "آفریقای جنوبی"), ("NZ", "New Zealand", "نیوزیلند"),
    ("MY", "Malaysia", "مالزی"), ("TH", "Thailand", "تایلند"),
    ("VN", "Vietnam", "ویتنام"), ("PH", "Philippines", "فیلیپین"),
    ("QA", "Qatar", "قطر"), ("SA", "Saudi Arabia", "عربستان"),
    ("KW", "Kuwait", "کویت"), ("GE", "Georgia", "گرجستان"),
    ("AM", "Armenia", "ارمنستان"), ("AZ", "Azerbaijan", "آذربایجان"),
    ("KZ", "Kazakhstan", "قزاقستان"), ("MD", "Moldova", "مولداوی"),
)
_COUNTRY_BY_CODE = {code: (en, fa) for code, en, fa in COUNTRIES}

#: Psiphon egress regions actually offered (AvailableEgressRegions from
#: the live log, 2026-12-11). TR/AE are NOT Psiphon exits — offering them
#: as lock countries made Auto hang and then fail (Armin's bug report).
PSIPHON_EGRESS_COUNTRIES = frozenset(
    "AT AU BE BR CA CH CZ DE DK ES FI FR GB ID IE IN IT JP KR LT NL NO "
    "PL RO RS SE SG US".split())
#: Conservative Tor exit countries: only countries with a substantial,
#: stable Tor exit population (ExitNodes={cc} StrictNodes must have a
#: real chance). TR/AE deliberately absent.
TOR_EXIT_COUNTRIES = frozenset(
    "AT BE BG CA CH CZ DE DK EE ES FI FR GB GR HR HU IE IS IT LT LU LV "
    "NL NO PL PT RO SE SI SK UA US".split())


def geph_cached_exit_countries() -> frozenset:
    """Geph exit countries cached from the last broker net_status fetch
    (extra-engines.json ``geph.exit_countries``); empty when unknown."""
    try:
        raw = json.loads(
            (DATA_DIR / "extra-engines.json").read_text(encoding="utf-8"))
        codes = raw.get("geph", {}).get("exit_countries", [])
        return frozenset(c for c in (normalize_lock(str(x)) for x in codes)
                         if c)
    except Exception:
        return frozenset()


def supported_lock_codes(geph_cached=None) -> frozenset:
    """Lock countries at least one engine can really exit from:
    Psiphon egress + conservative Tor exits + cached Geph exits."""
    cached = (geph_cached_exit_countries() if geph_cached is None
              else frozenset(normalize_lock(c) for c in geph_cached))
    return PSIPHON_EGRESS_COUNTRIES | TOR_EXIT_COUNTRIES | cached


def is_supported_lock(code: str, geph_cached=None) -> bool:
    key = normalize_lock(code)
    return bool(key) and key in supported_lock_codes(geph_cached)


def supported_countries(geph_cached=None) -> tuple[tuple[str, str, str], ...]:
    """Picker catalogue: only supported lock countries (recommended
    order first, then the rest of the catalogue order)."""
    codes = supported_lock_codes(geph_cached)
    return tuple(entry for entry in COUNTRIES if entry[0] in codes)


def engine_lock_support(engine: str, lock: str, geph_cached=None):
    """True/False when known whether ``engine`` can exit ``lock``;
    None when config-dependent (Xray/Panel/SSH) or unknown (Geph with
    no cached exit list yet). False = fast-fail, never probe."""
    key = normalize_lock(lock)
    if not key:
        return True
    if engine in ("pow", "direct"):  # both exit via Psiphon under a lock
        return key in PSIPHON_EGRESS_COUNTRIES
    if engine == "tor":
        return key in TOR_EXIT_COUNTRIES
    if engine == "geph":
        cached = (geph_cached_exit_countries() if geph_cached is None
                  else frozenset(normalize_lock(c) for c in geph_cached))
        return (key in cached) if cached else None
    return None


#: Per-engine lock-failure reasons (FA, EN) for the honest error.
LOCK_REASON_TEXT = {
    "unsupported_country": ("خروجی این کشور را ندارد",
                            "has no exit in this country"),
    "not_configured": ("تنظیم نشده است", "is not configured"),
    "no_config": ("کانفیگی برای این کشور ندارد",
                  "has no config for this country"),
    "no_country_guarantee": (
        "خروجی این کشور را تضمین نمی‌کند (بدون لایهٔ کشوری سایفون)",
        "does not guarantee this country's exit (no Psiphon country layer)"),
    "no_probe": ("در دسترس نیست", "is unavailable"),
    "timeout": ("در مهلتش پاسخ نداد", "did not answer in time"),
    "deadline": ("مهلت کلی مسابقه تمام شد", "race deadline reached"),
    "wrong_exit": ("خروجی واقعی‌اش کشور دیگری بود",
                   "its verified exit was another country"),
    "connect_failed": ("وصل نشد", "failed to connect"),
    "early_exit": ("نیازی به سنجشش نشد (موتور قبلی کافی بود)",
                   "not probed (an earlier engine was good enough)"),
    "cancelled": ("لغو شد", "was cancelled"),
    "busy": ("در حال استفاده است", "is busy with another session"),
    "failed": ("پاسخ نداد", "did not answer"),
}


def lock_reason_text(reason: str, language: str = "fa") -> str:
    fa, en = LOCK_REASON_TEXT.get(reason, LOCK_REASON_TEXT["failed"])
    return en if language == "en" else fa


class ProbeSkip(Exception):
    """Probe fast-fail with a machine-readable lock reason."""

    def __init__(self, reason: str) -> None:
        self.reason = reason
        super().__init__(reason)


class SingleFlight:
    """Share one in-flight call per key; concurrent duplicates wait
    for and return the same result instead of re-running the work.

    The duplicated Xray screening batches / clean-IP scans (two
    identical scans racing each other and the winner) are the bug
    this kills: the race scan, the stability rescan and a second
    probe for the same operator+location now join the one running
    scan. A finished call is forgotten, so the next caller runs
    fresh. Exceptions propagate to every waiter."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._inflight: dict[str, dict] = {}

    def run(self, key: str, fn):
        """Return (result, shared) — shared=True when this caller
        joined an identical call already in flight."""
        with self._lock:
            entry = self._inflight.get(key)
            if entry is None:
                entry = {"done": threading.Event(), "result": None,
                         "error": None}
                self._inflight[key] = entry
                owner = True
            else:
                owner = False
        if not owner:
            entry["done"].wait()
            if entry["error"] is not None:
                raise entry["error"]
            return entry["result"], True
        try:
            entry["result"] = fn()
            return entry["result"], False
        except BaseException as exc:  # share the failure honestly
            entry["error"] = exc
            raise
        finally:
            with self._lock:
                if self._inflight.get(key) is entry:
                    self._inflight.pop(key, None)
            entry["done"].set()

    def inflight(self, key: str) -> bool:
        with self._lock:
            return key in self._inflight


def country_flag(code: str) -> str:
    key = normalize_lock(code)
    if not key:
        return "🌐"
    return "".join(chr(0x1F1E6 + ord(ch) - ord("A")) for ch in key)


def country_name(code: str, language: str = "fa") -> str:
    key = normalize_lock(code)
    en, fa = _COUNTRY_BY_CODE.get(key, (key, key))
    return en if language == "en" else fa


def country_label(code: str, language: str = "fa") -> str:
    key = normalize_lock(code)
    if not key:
        return "Any country" if language == "en" else "هر کشوری"
    return f"{country_flag(key)} {country_name(key, language)} ({key})"


def engine_label(engine: str, language: str = "fa") -> str:
    fa, en = ENGINE_LABELS.get(engine, (engine, engine))
    return en if language == "en" else fa


# --------------------------------------------------------------------------
# Fast-reconnect memory record
# --------------------------------------------------------------------------

def _clean_exit_ip(value) -> str:
    text = str(value or "").strip()
    try:
        return str(ipaddress.ip_address(text)) if text else ""
    except ValueError:
        return ""  # a bogus IP never sinks the whole record


@dataclass(frozen=True)
class AutoMemoryRecord:
    """Last successful Auto connection, persisted for fast reconnect.

    ``config_ref`` is opaque to this module: the caller stores whatever
    identity it needs to restore the exact config (e.g. an Xray profile
    id or a Panel config id) and interprets it on the memory attempt.
    ``locked_country`` is the lock in force at success time ("" = none);
    ``exit_ip``/``exit_country`` are the *verified* exit ("" = unknown).
    ``clean_ip`` is the verified clean edge/gateway the win rode ("" =
    unknown), ``operator`` the detected operator class, and
    ``network_key`` the network fingerprint — together with engine +
    config_ref this is the full last-successful connection, restored
    instantly on the next connect before any race/scan runs.
    """

    engine: str
    at: float
    config_ref: str = ""
    locked_country: str = ""
    exit_ip: str = ""
    exit_country: str = ""
    network_key: str = ""
    strikes: int = 0
    clean_ip: str = ""
    operator: str = ""

    def age_s(self, now: float | None = None) -> float:
        return max(0.0, (time.time() if now is None else now) - self.at)

    def is_expired(self, now: float | None = None) -> bool:
        return self.age_s(now) > MEMORY_TTL_SECONDS

    def to_dict(self) -> dict:
        return {"engine": self.engine, "at": self.at,
                "config_ref": self.config_ref,
                "locked_country": self.locked_country,
                "exit_ip": self.exit_ip, "exit_country": self.exit_country,
                "network_key": self.network_key, "strikes": self.strikes,
                "clean_ip": self.clean_ip, "operator": self.operator}

    @classmethod
    def from_dict(cls, raw, now: float | None = None) -> "AutoMemoryRecord | None":
        """Tolerant parse: corrupted/partial records yield None or a
        record with the unusable fields blanked, never an exception."""
        if not isinstance(raw, dict):
            return None
        engine = str(raw.get("engine") or "")
        at = raw.get("at")
        if engine not in ENGINE_ORDER or isinstance(at, bool) \
                or not isinstance(at, (int, float)) or float(at) <= 0:
            return None
        at = float(at)
        # Small clock skew is clamped by age_s(); a far-future stamp is
        # corruption, not a memory that would stay fresh for years.
        # (Checked only against an explicit ``now`` so strike/clear can
        # always reach the stored record; candidate/info resolve it.)
        if now is not None and at - now > 300:
            return None
        try:
            strikes = max(0, int(raw.get("strikes") or 0))
        except (TypeError, ValueError):
            strikes = 0
        return cls(
            engine=engine, at=at,
            config_ref=str(raw.get("config_ref") or "")[:512],
            locked_country=normalize_lock(str(raw.get("locked_country") or "")),
            exit_ip=_clean_exit_ip(raw.get("exit_ip")),
            exit_country=normalize_lock(str(raw.get("exit_country") or "")),
            network_key=str(raw.get("network_key") or "")[:128],
            strikes=strikes,
            clean_ip=_clean_exit_ip(raw.get("clean_ip")),
            operator=str(raw.get("operator") or "")[:32])


@dataclass(frozen=True)
class FastReconnectPlan:
    """Ordered Auto connect plan: memory attempt first, then the race.

    ``attempts`` is ``("memory", "race")`` when a usable memory record
    exists, else ``("race",)`` ("race" includes the cached-winner fast
    path). ``memory_timeout_s`` is the bounded budget for the memory
    attempt (0 when there is none).
    """

    memory: AutoMemoryRecord | None
    lock: str = ""
    network_key: str = ""

    @property
    def attempts(self) -> tuple[str, ...]:
        return ("memory", "race") if self.memory is not None else ("race",)

    @property
    def memory_timeout_s(self) -> float:
        return (memory_timeout_s(self.memory.engine, self.lock)
                if self.memory else 0.0)


# --------------------------------------------------------------------------
# Store: enabled flag + last real engine + per-network winners
# --------------------------------------------------------------------------

class AutoStore:
    """App-private JSON store (Android AutoModeStore parity)."""

    def __init__(self, path: Path = STORE_FILE) -> None:
        self._path = Path(path)
        self._lock = threading.Lock()
        self._data: dict = {"enabled": False, "last_real_engine": "",
                            "locked_country": "", "winners": {},
                            "last_race": {}, "last_success": {}}
        try:
            raw = json.loads(self._path.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                self._data.update(raw)
        except (OSError, ValueError):
            pass
        if not isinstance(self._data.get("winners"), dict):
            self._data["winners"] = {}
        # A stored lock no engine can exit (e.g. TR/AE from the old
        # picker) is cleared once, with a notice for the UI to show.
        self._cleared_unsupported_lock = ""
        stored_lock = normalize_lock(str(self._data.get("locked_country")
                                         or ""))
        if stored_lock and not is_supported_lock(stored_lock):
            self._data["locked_country"] = ""
            self._cleared_unsupported_lock = stored_lock
            self._save_locked()

    def pop_cleared_lock_notice(self) -> str:
        """Unsupported stored lock cleared at load ('' = none); the UI
        shows it once so the user knows why their lock vanished."""
        code = self._cleared_unsupported_lock
        self._cleared_unsupported_lock = ""
        return code

    def _save_locked(self) -> None:
        try:
            self._path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self._path.with_suffix(".tmp")
            tmp.write_text(json.dumps(self._data, ensure_ascii=False, indent=1),
                           encoding="utf-8")
            tmp.replace(self._path)
        except OSError:
            pass

    # Auto is a boolean layered over the selection, never an engine id.
    @property
    def enabled(self) -> bool:
        return bool(self._data.get("enabled"))

    def set_enabled(self, value: bool) -> None:
        with self._lock:
            self._data["enabled"] = bool(value)
            self._save_locked()

    @property
    def last_real_engine(self) -> str:
        """The user's last real engine (separate from Auto; fallback)."""
        value = str(self._data.get("last_real_engine") or "")
        return value if value in ENGINE_ORDER else ""

    def record_last_real_engine(self, engine: str) -> None:
        if engine not in ENGINE_ORDER:
            return  # "auto" and unknowns are never persisted as an engine
        with self._lock:
            self._data["last_real_engine"] = engine
            self._save_locked()

    # Country lock: "" = any country (default, race unchanged); else an
    # uppercase ISO code every probe/connect must verify as its exit.
    @property
    def locked_country(self) -> str:
        return normalize_lock(str(self._data.get("locked_country") or ""))

    def set_locked_country(self, code: str) -> bool:
        """Store a lock; unsupported countries are refused (stored as
        no lock) so a hang-then-fail lock can never be saved again."""
        key = normalize_lock(code)
        if key and not is_supported_lock(key):
            key = ""
            with self._lock:
                self._data["locked_country"] = ""
                self._save_locked()
            return False
        with self._lock:
            self._data["locked_country"] = key
            self._save_locked()
        return True

    @staticmethod
    def _winner_key(network_key: str, lock: str) -> str:
        # Keyed by lock too: changing the locked country must never reuse
        # a winner verified for another country (Android parity).
        return f"{network_key}|{normalize_lock(lock)}"

    def _resolve_lock(self, lock: str | None) -> str:
        return self.locked_country if lock is None else normalize_lock(lock)

    def winner_info(self, network_key: str, lock: str | None = None,
                    now: float | None = None) -> dict | None:
        """Fresh cached winner details {engine, ping_ms, at, age_s}."""
        if not network_key:
            return None
        entry = self._data["winners"].get(
            self._winner_key(network_key, self._resolve_lock(lock)))
        if not isinstance(entry, dict):
            return None
        at = entry.get("at")
        engine = str(entry.get("engine") or "")
        if engine not in ENGINE_ORDER or not isinstance(at, (int, float)):
            return None
        age = (time.time() if now is None else now) - float(at)
        if age < 0 or age > WINNER_TTL_SECONDS:
            return None
        return {"engine": engine,
                "ping_ms": int(entry.get("ping_ms") or 0),
                "at": float(at), "age_s": age}

    def cached_winner(self, network_key: str, lock: str | None = None,
                      now: float | None = None) -> str | None:
        """Fresh cached winner for this network+lock, or None."""
        info = self.winner_info(network_key, lock, now)
        return info["engine"] if info else None

    def record_winner(self, network_key: str, engine: str,
                      ping_ms: int = 0, lock: str | None = None) -> None:
        if not network_key or engine not in ENGINE_ORDER:
            return
        with self._lock:
            self._data["winners"][
                self._winner_key(network_key, self._resolve_lock(lock))] = {
                "engine": engine, "ping_ms": int(ping_ms or 0),
                "at": time.time(),
            }
            self._save_locked()

    def clear_winner(self, network_key: str, lock: str | None = None) -> None:
        if not network_key:
            return
        with self._lock:
            self._data["winners"].pop(
                self._winner_key(network_key, self._resolve_lock(lock)), None)
            self._save_locked()

    def clear_all_winners(self) -> None:
        with self._lock:
            self._data["winners"] = {}
            self._save_locked()

    # -- Fast-reconnect memory (last successful Auto connection) --------
    def record_success(self, engine: str, *, config_ref: str = "",
                       locked_country: str | None = None,
                       exit_ip: str = "", exit_country: str = "",
                       network_key: str | None = None,
                       clean_ip: str = "", operator: str = "",
                       now: float | None = None) -> AutoMemoryRecord | None:
        """Remember a verified successful Auto connection.

        Call only once the connection is verified up. ``locked_country``
        None means the store's current lock; ``network_key`` None means
        fingerprint the current network ("" stores unknown). A success
        resets the failure strikes. Returns the stored record, or None
        (nothing stored, previous memory kept) for an unknown engine or
        a verified exit that contradicts the lock.
        """
        if engine not in ENGINE_ORDER:
            return None
        lock = (self.locked_country if locked_country is None
                else normalize_lock(locked_country))
        exit_cc = normalize_lock(exit_country)
        if lock and exit_cc and exit_cc != lock:
            return None
        if network_key is None:
            try:
                network_key = network_fingerprint()
            except Exception:
                network_key = ""
        record = AutoMemoryRecord(
            engine=engine, at=float(time.time() if now is None else now),
            config_ref=str(config_ref or "")[:512], locked_country=lock,
            exit_ip=_clean_exit_ip(exit_ip), exit_country=exit_cc,
            network_key=str(network_key or "")[:128], strikes=0,
            clean_ip=_clean_exit_ip(clean_ip),
            operator=str(operator or "")[:32])
        with self._lock:
            self._data["last_success"] = record.to_dict()
            self._save_locked()
        return record

    def _memory_record(self, now: float | None = None) -> AutoMemoryRecord | None:
        return AutoMemoryRecord.from_dict(self._data.get("last_success"), now)

    def memory_candidate(self, network_key: str | None = None,
                         lock: str | None = None,
                         now: float | None = None) -> AutoMemoryRecord | None:
        """The memory record to try first, or None to go straight to race.

        Policy: fresh within ``MEMORY_TTL_SECONDS`` (7 days) and under
        ``MEMORY_MAX_STRIKES`` failures. Network must match, unless
        either side is unknown ("") — a fingerprint failure must not
        lose the fast path; the attempt is verified and strike-bounded.
        Lock: no current lock always matches; under a lock the record
        must prove that country — verified ``exit_country`` equal to the
        lock, or (exit unknown) it was recorded under that same lock.
        ``network_key``/``lock`` None mean current fingerprint / store
        lock; pass "" explicitly for unknown network / no lock.
        """
        now = time.time() if now is None else now
        record = self._memory_record(now)
        if record is None or record.is_expired(now) \
                or record.strikes >= MEMORY_MAX_STRIKES:
            return None
        if network_key is None:
            try:
                network_key = network_fingerprint()
            except Exception:
                network_key = ""
        if network_key and record.network_key \
                and network_key != record.network_key:
            return None
        current_lock = self._resolve_lock(lock)
        if current_lock and record.exit_country != current_lock \
                and not (not record.exit_country
                         and record.locked_country == current_lock):
            return None
        return record

    def record_failure(self, *, expected_at: float | None = None) -> bool:
        """Count one failed fast-reconnect attempt against the memory.

        Invalidates (clears) the record at ``MEMORY_MAX_STRIKES``
        consecutive failures; returns True when it was invalidated.
        Pass the attempted record's ``at`` as ``expected_at`` so a newer
        success recorded meanwhile is never struck. A success resets
        the count, so strikes are consecutive by construction.
        """
        with self._lock:
            record = self._memory_record()
            if record is None:
                return False
            if expected_at is not None and record.at != float(expected_at):
                return False
            strikes = record.strikes + 1
            if strikes >= MEMORY_MAX_STRIKES:
                self._data["last_success"] = {}
                self._save_locked()
                return True
            self._data["last_success"] = {
                **record.to_dict(), "strikes": strikes}
            self._save_locked()
            return False

    def clear_memory(self) -> bool:
        """Forget the remembered connection. True if one was stored."""
        with self._lock:
            existed = self._memory_record() is not None
            self._data["last_success"] = {}
            self._save_locked()
            return existed

    def memory_info(self, now: float | None = None) -> dict | None:
        """Stored memory for the settings UI (no network/lock filtering),
        or None when nothing usable is stored. Includes ``age_s``,
        ``expired`` and ``usable`` so the UI can show stale state."""
        now = time.time() if now is None else now
        record = self._memory_record(now)
        if record is None:
            return None
        expired = record.is_expired(now)
        return {**record.to_dict(), "age_s": record.age_s(now),
                "expired": expired,
                "usable": not expired
                and record.strikes < MEMORY_MAX_STRIKES,
                "ttl_s": MEMORY_TTL_SECONDS,
                "max_strikes": MEMORY_MAX_STRIKES}

    # Last race snapshot for the Auto settings page.
    def record_race(self, results: dict, winner: str, lock: str) -> None:
        with self._lock:
            self._data["last_race"] = {
                "at": time.time(), "winner": winner,
                "lock": normalize_lock(lock), "results": results,
            }
            self._save_locked()

    def last_race(self) -> dict:
        race = self._data.get("last_race")
        return race if isinstance(race, dict) else {}


_STORE: AutoStore | None = None


def get_store() -> AutoStore:
    global _STORE
    if _STORE is None:
        _STORE = AutoStore()
    return _STORE


def is_auto_enabled(store: AutoStore | None = None) -> bool:
    return (store or get_store()).enabled


def set_auto_enabled(value: bool, store: AutoStore | None = None) -> None:
    (store or get_store()).set_enabled(value)


def network_fingerprint() -> str:
    """Stable per-network key without reading SSIDs or sending traffic.

    Hash of the local address the OS would use for the default route plus
    the matching interface name (psutil when available). Changing network
    (home Wi-Fi vs tethering vs cable) changes the key; the raw values are
    never stored, only the hash.
    """
    local_ip = ""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.connect(("8.8.8.8", 80))  # UDP connect: no packet is sent
            local_ip = str(sock.getsockname()[0])
    except OSError:
        local_ip = socket.gethostname()
    iface = ""
    try:
        import psutil
        for name, addrs in psutil.net_if_addrs().items():
            if any(getattr(a, "address", "") == local_ip for a in addrs):
                iface = name
                break
    except Exception:
        pass
    raw = f"{iface}|{local_ip}"
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:32]


def plan_fast_reconnect(store: AutoStore | None = None,
                        network_key: str | None = None,
                        lock: str | None = None,
                        now: float | None = None) -> FastReconnectPlan:
    """Ordered attempts for the next Auto connect: [memory, race].

    ``network_key``/``lock`` None mean current fingerprint / store lock
    ("" = unknown network / no lock). The caller runs the memory attempt
    (``plan.memory``) bounded by ``plan.memory_timeout_s``, verifies it,
    calls ``store.record_failure(expected_at=plan.memory.at)`` on
    failure, then falls back to the race. ``AutoRacer`` does exactly
    this when given ``memory_connect``.
    """
    store = store or get_store()
    if network_key is None:
        try:
            network_key = network_fingerprint()
        except Exception:
            network_key = ""
    current_lock = store.locked_country if lock is None \
        else normalize_lock(lock)
    return FastReconnectPlan(
        memory=store.memory_candidate(network_key, current_lock, now),
        lock=current_lock, network_key=network_key)




# --------------------------------------------------------------------------
# Operator detection + per-operator filtering profile (Armin 2026-12-12)
# --------------------------------------------------------------------------

OPERATOR_LABELS = {
    "irancell": "Irancell / ایرانسل",
    "mci": "MCI / همراه اول",
    "rightel": "Rightel / رایتل",
    "shatel": "Shatel / شاتل",
    "tci": "TCI / مخابرات",
    "mobinnet": "MobinNet / مبین‌نت",
    "asiatech": "AsiaTech / آسیاتک",
    "hiweb": "HiWeb / های‌وب",
    "parsonline": "Pars Online / پارس‌آنلاین",
    "pishgaman": "Pishgaman / پیشگامان",
    "fixed": "Fixed / ثابت",
    "unknown": "Unknown / نامشخص",
}
#: Engine order per operator filtering profile (unlocked races).
OPERATOR_ORDER = {
    "irancell": ("pow", "direct", "xray", "geph", "panel", "ssh", "tor"),
    "mci": ("xray", "direct", "pow", "geph", "panel", "ssh", "tor"),
    "rightel": ("xray", "pow", "direct", "geph", "panel", "ssh", "tor"),
    "shatel": ("xray", "pow", "direct", "geph", "panel", "ssh", "tor"),
    "tci": ("xray", "direct", "panel", "ssh", "pow", "geph", "tor"),
    "fixed": ("xray", "direct", "panel", "ssh", "pow", "geph", "tor"),
    "mobinnet": ("xray", "direct", "panel", "ssh", "pow", "geph", "tor"),
    "asiatech": ("xray", "direct", "panel", "ssh", "pow", "geph", "tor"),
    "hiweb": ("xray", "direct", "panel", "ssh", "pow", "geph", "tor"),
    "parsonline": ("xray", "direct", "panel", "ssh", "pow", "geph", "tor"),
    "pishgaman": ("xray", "direct", "panel", "ssh", "pow", "geph", "tor"),
}


def race_order(operator_class: str = "", previous: str = "",
               lock: str = "") -> tuple[str, ...]:
    """Probe order for one Auto race.

    Locked: LOCK_ENGINE_ORDER (country-capable PoW/Xray/Tor first,
    config-dependent Panel/SSH/Geph next, Direct last). Unlocked: the ranked Xray config is
    probed *first* — it is the cheapest verified win and probing the
    slow engines ahead of it wasted ~127 s on Android — then the
    previous engine (known-good on this network), then the operator
    filtering order for the rest.
    """
    if normalize_lock(lock):
        return LOCK_ENGINE_ORDER
    base = OPERATOR_ORDER.get(str(operator_class or ""), ENGINE_ORDER)
    head = ["xray"]
    if previous in ENGINE_ORDER and previous not in head:
        head.append(previous)
    return tuple(head + [e for e in base if e not in head])


def ranked_xray_profiles(profiles, measured: dict | None = None,
                         selected_id: str = "",
                         lock: str = "") -> list:
    """Xray profiles ranked for the Auto probe, best first.

    Duck-typed over the UI profile objects. Only profiles with a
    source URI qualify; under a lock only profiles labelled/observed
    in the locked country (the real exit is still verified through
    the probe SOCKS — ranking never substitutes for verification).
    Order: fresh measured-OK by latency, verified-route with a good
    last ping, verified-route untested, the selected profile, other
    last-ping-OK, the rest; fresh measured failures last. Stable.
    """
    lock = normalize_lock(lock)
    measured = measured or {}

    def country_of(profile) -> str:
        return str(getattr(profile, "observed_country_code", "")
                   or getattr(profile, "country_code", "")
                   or "").strip().upper()

    def key(item):
        index, profile = item
        value = measured.get(getattr(profile, "id", ""))
        if isinstance(value, dict) and value:
            if value.get("ok") and float(value.get("ms", 0) or 0) > 0:
                return (0, float(value["ms"]), index)
            return (6, 0.0, index)
        verified = bool(getattr(profile, "route_is_verified", False))
        ping_ok = bool(getattr(profile, "last_ping_ok", False))
        ping = float(getattr(profile, "last_ping_ms", 0) or 0)
        if verified and ping_ok and ping > 0:
            return (1, ping, index)
        if verified:
            return (2, 0.0, index)
        if selected_id and getattr(profile, "id", "") == selected_id:
            return (3, ping if ping_ok and ping > 0 else 999999.0, index)
        if ping_ok and ping > 0:
            return (4, ping, index)
        return (5, 0.0, index)

    candidates = [
        profile for profile in (profiles or [])
        if getattr(profile, "source_uri", "")
        and (not lock or country_of(profile) == lock)
    ]
    return [profile for _i, profile in sorted(enumerate(candidates), key=key)]


#: Clean-IP/config scan sizing per operator class. Mobile operators get
#: more parallel probes with a shorter per-probe timeout (their edges
#: churn/filter differently); fixed lines get a wider sample. This is
#: sizing only — every candidate is still verified by a real TLS
#: handshake, and the locked exit by real HTTPS through the probe SOCKS.
OPERATOR_SCAN_PROFILES = {
    "irancell": {"sample": 320, "workers": 64, "budget_s": 9.0, "top": 8},
    "mci": {"sample": 320, "workers": 64, "budget_s": 9.0, "top": 8},
    "rightel": {"sample": 280, "workers": 56, "budget_s": 9.0, "top": 8},
    "shatel": {"sample": 280, "workers": 56, "budget_s": 8.0, "top": 8},
    "tci": {"sample": 360, "workers": 64, "budget_s": 10.0, "top": 10},
    "fixed": {"sample": 360, "workers": 64, "budget_s": 10.0, "top": 10},
}
_DEFAULT_SCAN_PROFILE = {"sample": 240, "workers": 50, "budget_s": 8.0,
                         "top": 8}


def scan_plan(operator_class: str = "", lock: str = "",
              connected: bool = False) -> dict:
    """Generalized scan plan for one Auto race: per operator AND per
    selected location (any locked country; "" = any country).

    The clean-IP pool is cached per operator+location, sized from the
    operator profile, and widened under a lock (a locked race needs
    enough verified edges to remap onto location configs instead of a
    3-IP pool that screens to zero)."""
    carrier = str(operator_class or "unknown").strip().lower() or "unknown"
    location = normalize_lock(lock)
    profile = dict(OPERATOR_SCAN_PROFILES.get(carrier,
                                              _DEFAULT_SCAN_PROFILE))
    if location:
        profile["sample"] = int(profile["sample"] * 1.5)
        profile["budget_s"] = float(profile["budget_s"]) + 4.0
        profile["top"] = max(int(profile["top"]), 10)
    if connected:
        # A background scan while traffic is flowing must never steal
        # the winner's bandwidth (speed drops during connected
        # rescans): tiny sample, few workers, short budget. The
        # caller also pauses connected scans entirely while quality
        # is good — this throttled shape is only for a degraded link
        # preparing a switch.
        profile["sample"] = min(int(profile["sample"]), 60)
        profile["workers"] = min(int(profile["workers"]), 4)
        profile["budget_s"] = min(float(profile["budget_s"]), 6.0)
        profile["top"] = min(int(profile["top"]), 5)
    profile.update(carrier=carrier, location=location,
                   connected=bool(connected),
                   throttled=bool(connected),
                   cache_key=f"{carrier}|{location}" if location else carrier)
    return profile


#: Xray screening shape: how many ranked candidates one probe may
#: screen (full screening, not the truncated 4/72) and how many run
#: concurrently per batch. Locked screening is wider because only a
#: verified locked exit counts.
XRAY_SCREEN_CAP_LOCKED = 72
XRAY_SCREEN_CAP_UNLOCKED = 24
XRAY_SCREEN_BATCH_LOCKED = 8
XRAY_SCREEN_BATCH_UNLOCKED = 4


def xray_screening_plan(total: int, lock: str = "") -> dict:
    """Candidates/batches for one Xray probe over ``total`` ranked
    profiles. Honest counts: ``screen_cap`` is the most that will be
    screened; anything beyond it is reported, never silently implied
    screened."""
    locked = bool(normalize_lock(lock))
    cap = XRAY_SCREEN_CAP_LOCKED if locked else XRAY_SCREEN_CAP_UNLOCKED
    batch = (XRAY_SCREEN_BATCH_LOCKED if locked
             else XRAY_SCREEN_BATCH_UNLOCKED)
    planned = max(0, min(int(total or 0), cap))
    return {"total": max(0, int(total or 0)), "screen_cap": planned,
            "batch": batch,
            "batches": (planned + batch - 1) // batch if planned else 0,
            "truncated": max(0, int(total or 0) - planned)}


class StabilityTracker:
    """Connected-quality watchdog decisions (pure, testable).

    ``observe(ping_ms)`` returns "ok", "degraded" (first bad sample:
    prepare — throttled scan — but do not switch yet) or "switch"
    (second consecutive bad sample: switch BEFORE the drop, instead
    of waiting for a dead tunnel). A sample is bad when it is missing
    (None), over the hard ceiling, or far above this connection's own
    good baseline (a link collapsing from 200 ms to 900 ms is dying
    even though 900 ms alone looks survivable)."""

    HARD_CEILING_MS = 1500
    BASELINE_FLOOR_MS = 800
    BASELINE_FACTOR = 3.0

    def __init__(self) -> None:
        self.baseline_ms: int | None = None
        self.bad_streak = 0

    def is_degraded(self, ping_ms) -> bool:
        if ping_ms is None:
            return True
        ping = int(ping_ms)
        if ping > self.HARD_CEILING_MS:
            return True
        return bool(self.baseline_ms
                    and ping > max(self.BASELINE_FLOOR_MS,
                                   self.BASELINE_FACTOR * self.baseline_ms))

    def observe(self, ping_ms) -> str:
        if self.is_degraded(ping_ms):
            self.bad_streak += 1
            return "switch" if self.bad_streak >= 2 else "degraded"
        ping = int(ping_ms)
        self.baseline_ms = (ping if self.baseline_ms is None
                            else min(self.baseline_ms, ping))
        self.bad_streak = 0
        return "ok"


def connected_rescan_due(degraded: bool, since_last_s: float) -> bool:
    """Background rescans are PAUSED while connected and healthy
    (they only cost the winner bandwidth); a degraded link may run
    one throttled preparation scan, at most every 2 minutes."""
    return bool(degraded) and since_last_s >= 120.0


def location_config_counts(profiles, lock: str = "") -> dict:
    """Honest config counts for the live scan step: total profiles,
    profiles labelled/observed in the locked country, and of those the
    ones with a verified route. Counts only — verification of the real
    exit still happens through the probe SOCKS."""
    location = normalize_lock(lock)
    total = in_location = verified = 0
    for profile in profiles or []:
        if not getattr(profile, "source_uri", ""):
            continue
        total += 1
        country = str(getattr(profile, "observed_country_code", "")
                      or getattr(profile, "country_code", "")
                      or "").strip().upper()
        if location and country != location:
            continue
        in_location += 1
        if getattr(profile, "route_is_verified", False):
            verified += 1
    return {"total": total, "in_location": in_location,
            "verified_in_location": verified, "location": location}


def classify_operator(provider: str) -> str:
    """Map an ASN/ISP provider string to an operator class."""
    text = str(provider or "").lower()
    rules = (
        ("mci", ("mci", "ir-mci", "hamrah", "mobile communication company of iran")),
        ("irancell", ("irancell", "iran cell", "mtn")),
        ("rightel", ("rightel", "right tel")),
        ("shatel", ("shatel",)),
        ("mobinnet", ("mobinnet", "mobin net")),
        ("asiatech", ("asiatech", "asia tech")),
        ("hiweb", ("hiweb", "hi web")),
        ("parsonline", ("pars online", "parsonline")),
        ("pishgaman", ("pishgaman",)),
        ("tci", ("telecommunication company of iran", "tci", "mokhaberat")),
    )
    for cls, needles in rules:
        if any(n in text for n in needles):
            return cls
    return "unknown"


def detect_operator(network_key: str = "", timeout: float = 2.0) -> dict:
    """Detect operator from public IP ASN/provider, cached per network.

    Returns {class, label, provider, asn}; never raises. Cache lives in
    DATA_DIR/operator.json keyed by the network fingerprint (6 h TTL),
    so repeat connects show the operator instantly with no traffic.
    ``timeout`` is the *total* budget across endpoints — operator
    detection must never stall the race for two sequential lookups.
    """
    cache_file = DATA_DIR / "operator.json"
    now = time.time()
    try:
        raw = json.loads(cache_file.read_text(encoding="utf-8"))
        if (raw.get("network_key") == network_key and network_key
                and now - float(raw.get("at", 0)) < 6 * 3600):
            return {k: str(raw.get(k, "")) for k in
                    ("class", "label", "provider", "asn")}
    except Exception:
        pass
    provider, asn = "", ""
    endpoints = (
        "https://ipwho.is/",
        "http://ip-api.com/json/?fields=isp,org,as",
    )
    import urllib.request
    deadline = time.monotonic() + max(0.2, float(timeout))
    for url in endpoints:
        remaining = deadline - time.monotonic()
        if remaining <= 0.2:
            break
        try:
            req = urllib.request.Request(
                url, headers={"User-Agent": "TipsTopNetwork"})
            with urllib.request.urlopen(req, timeout=remaining) as resp:
                data = json.loads(resp.read(65536).decode("utf-8", "replace"))
            conn = data.get("connection") or {}
            provider = str(conn.get("isp") or conn.get("org")
                           or data.get("isp") or data.get("org") or "")
            asn = str(conn.get("asn") or data.get("as") or "")
            if provider:
                break
        except Exception:
            continue
    cls = classify_operator(provider)
    info = {"class": cls, "label": OPERATOR_LABELS.get(cls, cls),
            "provider": provider[:80], "asn": asn[:40]}
    if provider and network_key:
        try:
            DATA_DIR.mkdir(parents=True, exist_ok=True)
            cache_file.write_text(json.dumps(
                {**info, "network_key": network_key, "at": now}),
                encoding="utf-8")
        except Exception:
            pass
    return info


# --------------------------------------------------------------------------
# SOCKS-level real ping + feature-detected default probes
# --------------------------------------------------------------------------

def socks_ping_ms(socks_port: int, timeout: float = 10.0) -> int | None:
    """One real HTTPS request through a SOCKS port, timed (ms) or None.

    This is the probe primitive for engines the parent can start
    SOCKS-only: start core -> ``socks_ping_ms(port)`` -> stop core.
    """
    from .extra.common import verify_through_socks
    started = time.perf_counter()
    if not verify_through_socks(socks_port, timeout=timeout):
        return None
    return max(1, int((time.perf_counter() - started) * 1000))


def exit_info_through_socks(socks_port: int,
                            timeout: float = 8.0) -> tuple[str, str]:
    """Verified (exit_ip, exit_country) through a SOCKS port.

    Either element is "" when unknown. This is what the parent feeds
    ``record_success`` / the racer's ``success_info`` after a connect.
    """
    try:
        from .extra.common import exit_info_through_socks as _exit_info
        info = _exit_info(socks_port, timeout=timeout)
    except Exception:
        return "", ""
    if not info:
        return "", ""
    ip = _clean_exit_ip(info[0] if len(info) > 0 else "")
    country = normalize_lock(str(info[1] if len(info) > 1 else ""))
    return ip, country


def exit_country_through_socks(socks_port: int,
                               timeout: float = 8.0) -> str:
    """Verified exit country code through a SOCKS port, '' if unknown."""
    return exit_info_through_socks(socks_port, timeout=timeout)[1]


def probe_outcome(socks_port: int, ping_ms: int | None,
                  lock_country: str = "") -> ProbeOutcome | None:
    """Outcome for a live probe SOCKS port; under a lock the real exit
    country must verify as the locked one, else the probe fails."""
    if not ping_ms:
        return None
    lock = normalize_lock(lock_country)
    if not lock:
        # ping_ms comes from socks_ping_ms: one real verified HTTPS
        # request through this SOCKS port, timed.
        return ProbeOutcome(int(ping_ms), "", 0, True)
    country = exit_country_through_socks(socks_port)
    if country != lock:
        return None
    return ProbeOutcome(int(ping_ms), country, 0, True)


@dataclass
class EngineProbe:
    """One raceable engine. ``probe(timeout_s, lock_country)`` returns a
    ProbeOutcome / (ping, exit_country) / ping ms or None
    and must leave the engine stopped; ``is_configured`` returning False
    skips the engine without probing (reported ``skipped``)."""

    engine: str
    probe: ProbeFn
    is_configured: Callable[[], bool] | None = None
    timeout: float | None = None  # default: PROBE_TIMEOUTS[engine]

    @property
    def budget(self) -> float:
        return self.timeout if self.timeout else PROBE_TIMEOUTS.get(self.engine, 30.0)

    def budget_for(self, lock: str = "") -> float:
        """Probe budget, tightened under a country lock."""
        base = self.budget
        if normalize_lock(lock):
            # Locked budgets can exceed base (PoW DE needs 55s).
            return LOCK_PROBE_TIMEOUTS.get(self.engine, base)
        return base


def _ssh_probe() -> EngineProbe | None:
    # Lazy like Geph/Tor: ssh_engine pulls in extra.common -> engine.py
    # (winreg), so registration reads the store file directly and the
    # coordinator is only imported when the probe actually runs.
    def probe(timeout: float, lock: str = ""):
        # Errors propagate: _probe_one logs the real exception instead
        # of an unexplained "did not answer".
        from . import ssh_engine
        return ssh_engine.SshCoordinator().probe(timeout, lock)

    def configured() -> bool:
        try:
            raw = json.loads(
                (DATA_DIR / "ssh-engine.json").read_text(encoding="utf-8"))
            return bool(str(raw.get("host", "")).strip()
                        and str(raw.get("username", "")).strip()
                        and (raw.get("password") or raw.get("private_key")))
        except Exception:
            return False

    return EngineProbe(engine="ssh", probe=probe,
                       is_configured=configured)


def _panel_probe() -> EngineProbe:
    """TIP Panel probe, fully lazy like SSH/Geph/Tor.

    Registration must never fail or silently drop the engine (that made
    Auto look like it only ever probed one engine): the module import,
    coordinator construction and configured check all happen inside the
    callables, and any failure surfaces as a skipped/failed probe with
    a logged reason instead of a missing engine.
    """
    def _load():
        for module_name in ("panel_engine", "panel"):
            try:
                return importlib.import_module(f".{module_name}", __package__)
            except Exception:
                continue
        return None

    def probe(timeout: float, lock: str = ""):
        module = _load()
        if module is None:
            raise ProbeSkip("no_probe")
        for attr in ("PanelCoordinator", "TipPanelCoordinator", "Coordinator"):
            cls = getattr(module, attr, None)
            if cls is None:
                continue
            coordinator = cls()
            probe_fn = getattr(coordinator, "probe", None)
            if callable(probe_fn):
                return probe_fn(timeout, lock)
        probe_fn = getattr(module, "probe", None)
        if callable(probe_fn):
            return probe_fn(timeout, lock)
        raise ProbeSkip("no_probe")

    def configured() -> bool:
        module = _load()
        if module is None:
            return False
        is_configured = getattr(module, "is_configured", None)
        if callable(is_configured):
            return bool(is_configured())
        for attr in ("PanelCoordinator", "TipPanelCoordinator", "Coordinator"):
            cls = getattr(module, attr, None)
            if cls is not None:
                check = getattr(cls(), "is_configured", None)
                return bool(check()) if callable(check) else True
        return False

    return EngineProbe(engine="panel", probe=probe,
                       is_configured=configured)


def _geph_probe() -> EngineProbe:
    # Fully lazy (see _panel_probe): registration always succeeds, the
    # coordinator/store are only touched when the race reaches Geph.
    # Unconfigured = no Geph account secret saved yet (free account is
    # created from the Geph card); that skip is logged with its reason.
    def probe(timeout: float, lock: str = ""):
        from .extra.geph import GephCoordinator
        return GephCoordinator().probe(timeout, lock)

    def configured() -> bool:
        from .extra.store import STORE
        return bool(str(STORE.section("geph").get("secret", "")).strip())

    return EngineProbe(engine="geph", probe=probe,
                       is_configured=configured)


def _tor_probe() -> EngineProbe:
    # Fully lazy (see _panel_probe). Tor counts as configured with the
    # built-in bridges (the default) or user bridges.
    def probe(timeout: float, lock: str = ""):
        from .extra.torengine import TorCoordinator
        return TorCoordinator().probe(timeout, lock)

    def configured() -> bool:
        from .extra.store import STORE
        settings = STORE.section("tor")
        return bool(str(settings.get("bridges", "")).strip()
                    or settings.get("use_builtin_bridges", True))

    return EngineProbe(engine="tor", probe=probe,
                       is_configured=configured)


def default_probes(extra: dict[str, EngineProbe] | None = None) -> list[EngineProbe]:
    """Race probes in ENGINE_ORDER.

    SSH, Panel, Geph and Tor are feature-detected here (their
    coordinators expose SOCKS-only ``probe()``); Xray/Direct/PoW probes
    must be supplied by the parent via ``extra`` (only the parent owns
    those controllers/settings). Engines with no probe are reported
    ``skipped`` by the racer, never silently won.
    """
    found: dict[str, EngineProbe] = dict(extra or {})
    # Panel/SSH/Geph/Tor are always registered (lazy probes): every
    # engine is probed or skipped with a logged reason, never silently
    # absent from the race.
    for engine, factory in (("geph", _geph_probe), ("tor", _tor_probe),
                            ("ssh", _ssh_probe), ("panel", _panel_probe)):
        if engine not in found:
            found[engine] = factory()
    return [found[engine] for engine in ENGINE_ORDER if engine in found]


# --------------------------------------------------------------------------
# Race
# --------------------------------------------------------------------------

@dataclass(frozen=True)
class AutoStep:
    """One visible race step for the connect overlay.

    ``state``: pending | probing | done | failed | skipped | cached |
    memory | memory_failed | winner | fallback. There is deliberately
    no "connected" state: the race never publishes Connected — the
    winner's real connect path does.
    """

    engine: str
    state: str
    ping_ms: int | None = None
    exit_country: str = ""
    detail: str = ""

    def label(self, language: str = "fa") -> str:
        name = engine_label(self.engine, language)
        if self.state == "probing":
            return (f"در حال سنجش {name}…" if language != "en"
                    else f"Probing {name}…")
        if self.state == "done" and self.ping_ms:
            suffix = f" · {self.exit_country}" if self.exit_country else ""
            return f"{name} · {self.ping_ms}ms{suffix}"
        if self.state == "failed":
            reason = lock_reason_text(self.detail, language) \
                if self.detail in LOCK_REASON_TEXT else ""
            base = (f"{name} پاسخ نداد" if language != "en"
                    else f"{name} did not answer")
            return f"{base} ({reason})" if reason else base
        if self.state == "skipped":
            reason = lock_reason_text(self.detail, language) \
                if self.detail in LOCK_REASON_TEXT else ""
            base = (f"{name} رد شد" if language != "en"
                    else f"{name} skipped")
            return f"{base}: {reason}" if reason else base
        if self.state == "cached":
            return (f"{name} (برنده قبلی این شبکه)" if language != "en"
                    else f"{name} (cached winner for this network)")
        if self.state == "memory":
            return (f"وصل‌شدن سریع با {name} (اتصال موفق قبلی)…"
                    if language != "en"
                    else f"Fast reconnect via {name} (last successful)…")
        if self.state == "memory_failed":
            return (f"{name} این بار جواب نداد؛ مسابقهٔ موتورها شروع می‌شود"
                    if language != "en"
                    else f"{name} did not answer this time; racing engines")
        if self.state == "winner":
            return (f"انتخاب خودکار: {name}" if language != "en"
                    else f"Auto picked {name}")
        if self.state == "operator":
            return (f"اپراتور: {self.detail}" if language != "en"
                    else f"Operator: {self.detail}")
        if self.state == "scan":
            return (f"اسکن موازی آی‌پی تمیز/کانفیگ: {self.detail}"
                    if language != "en"
                    else f"Parallel clean-IP/config scan: {self.detail}")
        if self.state == "scan_done":
            return (f"اسکن موازی تمام شد: {self.detail}"
                    if language != "en"
                    else f"Parallel scan done: {self.detail}")
        if self.state == "scan_failed":
            return (f"اسکن موازی ناموفق بود: {self.detail}"
                    if language != "en"
                    else f"Parallel scan failed: {self.detail}")
        if self.state == "fallback":
            return (f"تلاش با موتور جایگزین: {name}" if language != "en"
                    else f"Trying fallback engine: {name}")
        return name


@dataclass
class AutoResult:
    winner: str
    ping_ms: int = 0
    from_cache: bool = False
    probed: dict[str, int | None] = field(default_factory=dict)
    exit_country: str = ""
    exit_ip: str = ""          # verified exit IP, when known (location seed)
    clean_ip: str = ""         # verified clean edge the win rode
    operator: str = ""         # operator class at win time
    from_memory: bool = False   # fast-reconnect attempt won, no race ran
    config_ref: str = ""        # remembered config identity, when known
    reasons: dict[str, str] = field(default_factory=dict)
    # per-engine outcome reason (skipped/failed/early_exit/…) for logs/UI


class AutoRaceError(RuntimeError):
    """Winner and its one fallback both failed to connect."""


class AutoCountryLockError(AutoRaceError):
    """No engine could verify the locked exit country (bilingual)."""

    def __init__(self, lock: str, reasons: dict | None = None) -> None:
        self.lock = normalize_lock(lock)
        self.reasons = dict(reasons or {})
        fa = country_name(self.lock, "fa")
        en = country_name(self.lock, "en")
        fa_lines = "؛ ".join(
            f"{engine_label(e, 'fa')}: {lock_reason_text(r, 'fa')}"
            for e, r in self.reasons.items() if e in ENGINE_ORDER)
        en_lines = "; ".join(
            f"{engine_label(e, 'en')}: {lock_reason_text(r, 'en')}"
            for e, r in self.reasons.items() if e in ENGINE_ORDER)
        super().__init__(
            f"هیچ موتوری نتوانست با خروجی {fa} ({self.lock}) وصل شود؛ "
            f"برای امنیت به کشور دیگری وصل نشدیم."
            + (f" ({fa_lines})" if fa_lines else "") + " / "
            f"No engine could connect with a {en} ({self.lock}) exit; "
            f"not connected to another country."
            + (f" ({en_lines})" if en_lines else ""))


class AutoRacer:
    """Sequential probe race + winner/fallback connect (Android parity)."""

    def __init__(self, connect: ConnectFn,
                 probes: list[EngineProbe] | None = None,
                 *, store: AutoStore | None = None,
                 on_step: Callable[[AutoStep], None] | None = None,
                 on_log: Callable[[str], None] | None = None,
                 previous_engine: str = "",
                 network_key: str | None = None,
                 cleanup: Callable[[], None] | None = None,
                 lock_country: str | None = None,
                 verify_exit: Callable[[str], str] | None = None,
                 memory_connect: Callable[[AutoMemoryRecord, float],
                                          None] | None = None,
                 success_info: Callable[[str], object] | None = None,
                 background_scan: Callable[[dict], object] | None = None,
                 operator_info: dict | None = None,
                 fast_direct_connect: Callable[[str, float], None]
                 | None = None) -> None:
        # memory_connect(record, timeout_s): restore record.config_ref
        # on record.engine and connect, verified, raising on failure or
        # by the timeout deadline. Without it the memory attempt is
        # skipped (successes are still remembered). success_info(engine)
        # -> {"config_ref", "exit_ip", "exit_country"} dict or
        # (config_ref, exit_ip, exit_country) tuple, read after a win so
        # the memory record carries the exact config + verified exit.
        self._connect = connect
        self._probes = {p.engine: p for p in (probes or default_probes())}
        self._store = store or get_store()
        self._on_step = on_step or (lambda _step: None)
        self._log = on_log or (lambda _text: None)
        self._previous = previous_engine if previous_engine in ENGINE_ORDER \
            else self._store.last_real_engine
        self._network_key = network_key if network_key is not None \
            else network_fingerprint()
        self._cleanup = cleanup or (lambda: None)
        # Country lock ("" = any). verify_exit(engine) returns the real
        # exit country of a just-connected engine ("" = unverifiable);
        # it is the post-connect safety net under a lock.
        self._lock = (self._store.locked_country if lock_country is None
                      else normalize_lock(lock_country))
        self._verify_exit = verify_exit
        self._memory_connect = memory_connect
        self._success_info = success_info
        # background_scan(operator_info): parallel clean-IP/config scan
        # launched alongside the race (Armin); operator_info overrides
        # detection (tests / parent already knows).
        self._background_scan = background_scan
        self._operator_info = operator_info
        # fast_direct_connect(lock, timeout_s): connect TIP Direct
        # MASQUE+WARP without Psiphon (upstream-identical session
        # settings), verified, raising on failure/by the deadline.
        self._fast_direct_connect = fast_direct_connect
        self._cancelled = threading.Event()
        # Set once the race has a winner (early exit / connecting):
        # abandoned loser probes must then never run cleanup, which
        # would tear down the winner they lost to.
        self._decided = threading.Event()
        # Stops the parallel clean-IP scan the moment a winner is
        # chosen, so the scan never steals the winner's bandwidth.
        self._scan_stop = threading.Event()

    def cancel(self) -> None:
        """User-initiated cancel (disconnect tap during the race).

        The parent must NOT call this for the race's own winner/memory
        connect or cleanup: those run through the same connect entry
        point, and cancelling there kills the race before the winner
        ever connects (the "only probes PoW, never connects" bug).
        """
        self._cancelled.set()

    @property
    def cancelled(self) -> bool:
        return self._cancelled.is_set()

    def _step(self, engine: str, state: str, ping_ms: int | None = None,
              exit_country: str = "", detail: str = "") -> None:
        try:
            self._on_step(AutoStep(engine, state, ping_ms, exit_country,
                                   detail))
        except Exception:
            pass

    def _probe_one(self, probe: EngineProbe,
                   deadline: float | None = None):
        """Run one probe; returns (outcome, reason).

        Budget is tightened under a lock and capped by the overall race
        deadline. The join runs in slices so a user disconnect cancels
        promptly (<1 s) instead of waiting out a hung Tor/PoW probe; a
        hung probe thread is abandoned (daemon) and cleanup() invoked.
        Under a lock a verified exit that is not the locked country
        (including unverifiable) is a failed probe (``wrong_exit``)."""
        budget = probe.budget_for(self._lock)
        if deadline is not None:
            budget = min(budget, deadline - time.monotonic())
            if budget <= 0.02:
                return None, "deadline"
        result: dict = {}

        def work() -> None:
            try:
                outcome = normalize_outcome(probe.probe(budget, self._lock))
                if outcome is not None and self._lock \
                        and outcome.exit_country != self._lock:
                    self._log(
                        f"[auto] probe {probe.engine} exit="
                        f"{outcome.exit_country or 'unknown'} != lock "
                        f"{self._lock}; rejected")
                    result["outcome"] = None
                    result["reason"] = "wrong_exit"
                    return
                result["outcome"] = outcome
                result["reason"] = "" if outcome else "failed"
            except ProbeSkip as skip:
                result["outcome"] = None
                result["reason"] = skip.reason
            except Exception as exc:  # honest reason, not a silent None
                result["outcome"] = None
                result["reason"] = "failed"
                result["error"] = f"{type(exc).__name__}: {exc}"[:200]

        thread = threading.Thread(target=work, name=f"auto-probe-{probe.engine}",
                                  daemon=True)
        started = time.monotonic()
        thread.start()
        # Grace past the budget for probe teardown, scaled so a tiny
        # test budget does not hang the race for a fixed 5 s.
        wait_until = started + budget + min(5.0, max(1.0, budget * 0.25))
        while thread.is_alive():
            if self._decided.is_set():
                # Race already has a winner: abandon quietly. Never
                # cleanup here — that disconnects the winner.
                return None, "early_exit"
            if self._cancelled.is_set():
                self._log(f"[auto] probe {probe.engine} cancelled; "
                          f"cleaning up")
                # No join on cancel: the race is ending, promptness wins.
                self._stop_probe_thread(probe.engine, thread, wait_s=0.0)
                return None, "cancelled"
            remaining = wait_until - time.monotonic()
            if remaining <= 0:
                if self._decided.is_set():
                    return None, "early_exit"
                self._log(f"[auto] probe {probe.engine} exceeded its "
                          f"{budget:.0f}s budget; cleaning up")
                self._stop_probe_thread(probe.engine, thread)
                return None, "timeout"
            thread.join(timeout=min(0.25, remaining))
        if result.get("error"):
            self._log(f"[auto] probe {probe.engine} error: "
                      f"{result['error']}")
        return result.get("outcome"), result.get("reason", "failed")

    def _stop_probe_thread(self, engine: str,
                           thread: threading.Thread,
                           wait_s: float = 5.0) -> None:
        """Cleanup + bounded wait for an abandoned probe thread.

        A hung probe (PoW/Direct/Tor bootstrap) can still hold its
        core, ports and data dir; starting the next probe or the
        winner connect on top of that zombie is a connect failure of
        its own, so wait (bounded) for the thread to actually die.
        """
        if not self._decided.is_set():
            try:
                self._cleanup()
            except Exception:
                pass
        thread.join(timeout=wait_s)
        if thread.is_alive():
            self._log(f"[auto] probe {engine} still running after "
                      f"cleanup; continuing anyway")

    def _connect_checked(self, engine: str, *, strict: bool) -> str:
        """Connect one candidate; under a lock verify the real exit.

        A verified mismatch always tears down (cleanup) and raises.
        An unverifiable exit only fails when ``strict`` (unprobed
        fallback); a probed/cached winner already proved its exit.
        Returns the verified exit country ("" when unknown/no lock).
        """
        self._connect(engine, self._lock)
        return self._verify_connected(engine, strict=strict)

    def _verify_connected(self, engine: str, *, strict: bool) -> str:
        """Post-connect lock check shared by race/cache/memory wins."""
        if not self._lock or self._verify_exit is None:
            return self._lock
        try:
            country = normalize_lock(self._verify_exit(engine))
            if country in ("T1", "A1", "A2", "XX"):
                # Tor/anonymous geo code, not a country: unknown,
                # never a lock mismatch (Android parity 2.8.3).
                country = ""
        except Exception:
            country = ""
        if country and country != self._lock:
            self._log(f"[auto] {engine} exit={country} != lock "
                      f"{self._lock}; tearing down")
            self._cleanup()
            raise AutoCountryLockError(self._lock)
        if not country and strict:
            self._log(f"[auto] {engine} exit unverifiable under lock "
                      f"{self._lock}; tearing down")
            self._cleanup()
            raise AutoCountryLockError(self._lock)
        return country or self._lock

    def _record_success(self, engine: str, exit_country: str = "",
                        fallback_config_ref: str = "",
                        fallback_exit_ip: str = "",
                        fallback_clean_ip: str = "",
                        fallback_operator: str = "") -> AutoMemoryRecord | None:
        """Remember this win fully for instant reconnect (never raises):
        engine, config, clean IP, verified exit/country, operator and
        network fingerprint."""
        config_ref = fallback_config_ref
        exit_ip, info_country = fallback_exit_ip, ""
        clean_ip, operator = fallback_clean_ip, fallback_operator
        if self._success_info is not None:
            try:
                info = self._success_info(engine)
            except Exception:
                info = None
            if isinstance(info, dict):
                config_ref = str(info.get("config_ref") or "") or config_ref
                exit_ip = str(info.get("exit_ip") or "") or exit_ip
                info_country = str(info.get("exit_country") or "")
                clean_ip = str(info.get("clean_ip") or "") or clean_ip
                operator = str(info.get("operator") or "") or operator
            elif isinstance(info, (tuple, list)):
                values = [str(v or "") for v in info[:5]]
                values += [""] * (5 - len(values))
                config_ref = values[0] or config_ref
                exit_ip = values[1] or exit_ip
                info_country = values[2]
                clean_ip = values[3] or clean_ip
                operator = values[4] or operator
        if not operator and isinstance(self._operator_info, dict):
            operator = str(self._operator_info.get("class") or "")
        try:
            saved = self._store.record_success(
                engine, config_ref=config_ref, locked_country=self._lock,
                exit_ip=exit_ip,
                exit_country=info_country or exit_country,
                network_key=self._network_key,
                clean_ip=clean_ip, operator=operator)
            if saved is not None:
                self._log(
                    f"[auto] remembered {engine}"
                    + (f" config={saved.config_ref}" if saved.config_ref else "")
                    + (f" clean_ip={saved.clean_ip}" if saved.clean_ip else "")
                    + (f" exit={saved.exit_ip}" if saved.exit_ip else "")
                    + (f" country={saved.exit_country}"
                       if saved.exit_country else "")
                    + (f" operator={saved.operator}" if saved.operator else "")
                    + " network=remembered")
            return saved
        except Exception:
            return None

    def run(self) -> AutoResult:
        """Race, connect the winner (one fallback), return the result.

        Raises AutoRaceError when the winner and fallback both fail, or
        AutoCountryLockError when a country lock cannot be honoured —
        never a silent wrong-country connect.
        """
        if self._lock:
            self._log(f"[auto] country lock={self._lock}")
        race_record: dict[str, dict] = {}

        def record(engine: str, state: str,
                   outcome: ProbeOutcome | None = None,
                   reason: str = "") -> None:
            race_record[engine] = {
                "state": state,
                "ping_ms": outcome.ping_ms if outcome else None,
                "exit_country": outcome.exit_country if outcome else "",
                "reason": reason,
            }

        # 0) Fast upstream-like priority (Armin): no lock, or a US
        #    lock verified after connect, first tries TIP Direct
        #    MASQUE+WARP without Psiphon — upstream-identical, before
        #    any scan/race (and before memory/cache, which may be a
        #    slow Tor/PoW winner). Quick fail falls through to
        #    memory/cache/race below; every engine stays available.
        if self._fast_direct_connect is not None \
                and fast_direct_applies(self._lock) \
                and (not self._lock or self._verify_exit is not None) \
                and not self._cancelled.is_set():
            self._log("[auto] fast Direct first: MASQUE+WARP without "
                      "Psiphon (upstream-identical)"
                      + (f", exit must verify {self._lock}"
                         if self._lock else "")
                      + f" (budget {FAST_DIRECT_TIMEOUT_S:.0f}s); "
                      "no scan/race before it")
            self._step("direct", "probing")
            try:
                self._fast_direct_connect(self._lock,
                                          FAST_DIRECT_TIMEOUT_S)
                # US lock: the bare WARP exit only counts when the
                # real exit verifies as US through the active SOCKS;
                # strict=True tears a wrong/unverifiable exit down.
                country = self._verify_connected(
                    "direct", strict=bool(self._lock))
            except Exception as exc:
                self._log(f"[auto] fast Direct failed "
                          f"({type(exc).__name__}: {exc}); "
                          "falling back to memory/race")
                self._step("direct", "failed", detail="failed")
                try:
                    self._cleanup()
                except Exception:
                    pass
            else:
                self._decided.set()
                self._scan_stop.set()
                self._step("direct", "winner", exit_country=country)
                self._store.record_last_real_engine("direct")
                saved = self._record_success("direct", country)
                self._log("[auto] winner=direct (fast MASQUE+WARP, "
                          "no Psiphon"
                          + (f", verified exit={country}"
                             if self._lock else "") + ")")
                record("direct", "done",
                       ProbeOutcome(0, country) if country else None)
                self._store.record_race(race_record, "direct",
                                        self._lock)
                return AutoResult(
                    winner="direct", exit_country=country,
                    exit_ip=saved.exit_ip if saved else "",
                    clean_ip=saved.clean_ip if saved else "",
                    operator=saved.operator if saved else "",
                    config_ref=saved.config_ref if saved else "")

        # 1) Remembered connection next, instantly: no operator
        #    lookup, no clean-IP/config scan, no race probes run
        #    before it. Only its failure starts the full race+scan.
        # Fastest path: last successful Auto connection, one bounded
        # verified attempt, then cached winner / full race on failure.
        memory_failed_engine = ""
        if self._memory_connect is not None \
                and not self._cancelled.is_set():
            plan = plan_fast_reconnect(self._store, self._network_key,
                                       self._lock)
            memory_record = plan.memory
            if memory_record is not None:
                self._log(f"[auto] fast reconnect via {memory_record.engine}"
                          + (f" config={memory_record.config_ref}"
                             if memory_record.config_ref else "")
                          + (f" clean_ip={memory_record.clean_ip}"
                             if memory_record.clean_ip else "")
                          + (f" exit={memory_record.exit_ip}"
                             if memory_record.exit_ip else "")
                          + (f" country={memory_record.exit_country}"
                             if memory_record.exit_country else "")
                          + (f" operator={memory_record.operator}"
                             if memory_record.operator else "")
                          + f" (budget {plan.memory_timeout_s:.0f}s)"
                          + "; no race/scan before remembered")
                self._step(memory_record.engine, "memory",
                           exit_country=memory_record.exit_country)
                try:
                    self._memory_connect(memory_record, plan.memory_timeout_s)
                    country = self._verify_connected(memory_record.engine,
                                                     strict=False)
                except Exception as exc:
                    memory_failed_engine = memory_record.engine
                    invalidated = self._store.record_failure(
                        expected_at=memory_record.at)
                    self._log(f"[auto] fast reconnect {memory_record.engine} "
                              f"failed ({type(exc).__name__}: {exc}); "
                              + ("memory forgotten" if invalidated
                                 else "strike recorded")
                              + "; racing")
                    self._step(memory_record.engine, "memory_failed")
                    self._cleanup()
                else:
                    self._step(memory_record.engine, "winner",
                               exit_country=country)
                    self._store.record_last_real_engine(memory_record.engine)
                    saved = self._record_success(
                        memory_record.engine, country,
                        fallback_config_ref=memory_record.config_ref,
                        fallback_exit_ip=memory_record.exit_ip,
                        fallback_clean_ip=memory_record.clean_ip,
                        fallback_operator=memory_record.operator)
                    self._log(f"[auto] winner={memory_record.engine} (memory)")
                    record(memory_record.engine, "done",
                           ProbeOutcome(0, country) if country else None)
                    self._store.record_race(race_record,
                                            memory_record.engine, self._lock)
                    return AutoResult(
                        winner=memory_record.engine, exit_country=country,
                        exit_ip=(saved.exit_ip if saved else "")
                        or memory_record.exit_ip,
                        from_memory=True,
                        config_ref=memory_record.config_ref,
                        clean_ip=(saved.clean_ip if saved else "")
                        or memory_record.clean_ip,
                        operator=(saved.operator if saved else "")
                        or memory_record.operator)

        # Fast path: this network+lock already has a fresh winner
        # (skipped when it is the engine the memory attempt just failed).
        cached = self._store.cached_winner(self._network_key, self._lock)
        if cached and cached == memory_failed_engine:
            self._log(f"[auto] cached winner {cached} just failed as "
                      f"memory; racing")
            cached = None
        if cached and not self._cancelled.is_set():
            self._log(f"[auto] cached winner={cached} for this network")
            self._step(cached, "cached")
            self._step(cached, "probing")
            try:
                country = self._connect_checked(cached, strict=False)
                self._step(cached, "winner", exit_country=country)
                self._store.record_last_real_engine(cached)
                saved = self._record_success(cached, country)
                self._log(f"[auto] winner={cached} (cached)")
                record(cached, "done",
                       ProbeOutcome(0, country) if country else None)
                self._store.record_race(race_record, cached, self._lock)
                return AutoResult(
                    winner=cached, from_cache=True,
                    exit_country=country,
                    exit_ip=saved.exit_ip if saved else "",
                    clean_ip=saved.clean_ip if saved else "",
                    operator=saved.operator if saved else "")
            except Exception as exc:
                self._log(f"[auto] cached winner {cached} failed "
                          f"({type(exc).__name__}: {exc}); racing")
                self._store.clear_winner(self._network_key, self._lock)
                self._cleanup()

        # 2) Remembered/cached failed (or none): NOW the full race,
        #    with the parallel clean-IP/config scan visibly running
        #    alongside it. The scan step/log only exist when a scan
        #    actually launches — never claimed otherwise.
        operator = self._operator_info
        if operator is None:
            try:
                operator = detect_operator(self._network_key)
            except Exception:
                operator = {"class": "unknown",
                            "label": OPERATOR_LABELS["unknown"]}
        self._operator_info = operator
        self._log(f"[auto] operator={operator.get('label')} "
                  f"class={operator.get('class')} "
                  f"provider={operator.get('provider', '')} "
                  f"asn={operator.get('asn', '')}")
        self._step("operator", "operator",
                   detail=str(operator.get("label", "")))
        order = race_order(str(operator.get("class", "")),
                           self._previous, self._lock)
        for engine in order:
            self._step(engine, "pending")
        self._log("[auto] race order=" + ">".join(order)
                  + f" lock={self._lock or 'any'}"
                  + f" previous={self._previous or '-'}"
                  + " probes=" + (",".join(
                      e for e in order if e in self._probes) or "none"))
        if self._background_scan is not None:
            def _report(detail: str) -> None:
                self._log(f"[auto] clean scan running: {detail}")
                self._step("scan", "scan", detail=detail)

            def _scan() -> None:
                try:
                    import inspect as _inspect
                    try:
                        params = _inspect.signature(
                            self._background_scan).parameters
                        positional = len([
                            p for p in params.values()
                            if p.kind in (p.POSITIONAL_ONLY,
                                          p.POSITIONAL_OR_KEYWORD)])
                    except (TypeError, ValueError):
                        positional = 1
                    # The scan is per operator AND per selected
                    # location: hand it the lock so clean-IP/config
                    # screening targets the locked country (any
                    # country), never a generic pool.
                    if positional >= 4:
                        note = self._background_scan(
                            operator, _report, self._lock,
                            self._scan_stop)
                    elif positional >= 3:
                        note = self._background_scan(
                            operator, _report, self._lock)
                    elif positional == 2:
                        note = self._background_scan(operator, _report)
                    else:
                        note = self._background_scan(operator)
                    self._log(f"[auto] parallel clean scan: "
                              f"{note or 'done'}")
                    self._step("scan", "scan_done",
                               detail=str(note or "done"))
                except Exception as exc:
                    self._log(f"[auto] parallel clean scan failed: "
                              f"{type(exc).__name__}: {exc}")
                    self._step("scan", "scan_failed",
                               detail=f"{type(exc).__name__}: {exc}")
            self._log("[auto] clean scan started: parallel clean-IP/"
                      f"config scan carrier={operator.get('class')}")
            self._step("scan", "scan", detail="started")
            threading.Thread(target=_scan, name="auto-clean-scan",
                             daemon=True).start()

        outcomes: dict[str, ProbeOutcome] = {}
        probed: dict[str, int | None] = {}
        reasons: dict[str, str] = {}
        self._lock_reasons = reasons
        # Preflight instant skips, BEFORE any probing burns a budget:
        # unconfigured Panel/SSH/Geph, engines with no probe, and
        # engines that cannot exit the locked country are reported
        # skipped right now (honest FA/EN reason), so the country-
        # capable engines start immediately.
        for engine in order:
            probe = self._probes.get(engine)
            skip_reason = ""
            if probe is None:
                skip_reason = "no_probe"
            elif probe.is_configured is not None \
                    and not _safe_configured(probe):
                skip_reason = "not_configured"
            elif self._lock and engine_lock_support(
                    engine, self._lock) is False:
                skip_reason = "unsupported_country"
            if skip_reason:
                reasons[engine] = skip_reason
                probed[engine] = None
                record(engine, "skipped", reason=skip_reason)
                self._step(engine, "skipped", detail=skip_reason)
                self._log(f"[auto] probe engine={engine} skipped: "
                          f"{skip_reason.replace('_', ' ')}"
                          + (f" (no {self._lock} exit)"
                             if skip_reason == "unsupported_country"
                             else ""))
        early_winner: str | None = None
        deadline = (time.monotonic() + LOCK_RACE_DEADLINE_S
                    if self._lock else None)
        # PARALLEL race (2.8.2): every remaining engine probes at
        # once; the first verified-good result early-exits and the
        # losers are abandoned (never waited for, never allowed to
        # cleanup over the winner). PoW/Direct share the Aether
        # family (ports/data dir), so those two serialise against
        # each other via a family lock — everything else overlaps.
        # This replaces the sequential race that summed PoW's Psiphon
        # timeout + Xray screening + Tor bootstrap into ~85 s.
        import queue as _queue
        completions: _queue.Queue = _queue.Queue()
        family_locks = {}
        for group in PROBE_FAMILY_GROUPS:
            shared = threading.Lock()  # one lock per family, shared
            for engine in group:
                family_locks[engine] = shared
        pending = [engine for engine in order if engine not in probed]

        def _probe_worker(engine: str) -> None:
            probe = self._probes.get(engine)
            if probe is None:
                completions.put((engine, None, "no_probe"))
                return
            family = family_locks.get(engine)
            if family is not None:
                while not family.acquire(timeout=0.25):
                    if self._decided.is_set() or self._cancelled.is_set():
                        completions.put((engine, None, "early_exit"))
                        return
            try:
                if self._decided.is_set():
                    completions.put((engine, None, "early_exit"))
                    return
                self._step(engine, "probing")
                self._log(f"[auto] probing engine={engine} "
                          f"budget={probe.budget_for(self._lock):.0f}s"
                          + (f" lock={self._lock}" if self._lock else "")
                          + " (parallel)")
                outcome, reason = self._probe_one(probe, deadline)
                completions.put((engine, outcome, reason))
            finally:
                if family is not None:
                    family.release()

        for engine in pending:
            threading.Thread(target=_probe_worker, args=(engine,),
                             name=f"auto-race-{engine}",
                             daemon=True).start()
        remaining = set(pending)
        while remaining and early_winner is None:
            if self._cancelled.is_set():
                self._decided.set()
                self._scan_stop.set()
                raise AutoRaceError("Auto race cancelled")
            if deadline is not None and time.monotonic() >= deadline:
                self._decided.set()
                for engine in list(remaining):
                    probed[engine] = None
                    reasons[engine] = "deadline"
                    record(engine, "skipped", reason="deadline")
                    self._step(engine, "skipped", detail="deadline")
                    self._log(f"[auto] probe engine={engine} skipped: "
                              f"race deadline reached")
                remaining.clear()
                break
            try:
                engine, outcome, reason = completions.get(timeout=0.25)
            except _queue.Empty:
                continue
            if engine not in remaining:
                continue
            remaining.discard(engine)
            if reason == "cancelled":
                self._decided.set()
                self._scan_stop.set()
                raise AutoRaceError("Auto race cancelled")
            probed[engine] = outcome.ping_ms if outcome else None
            if outcome is None:
                reasons[engine] = reason or "failed"
                skip_reasons = ("no_config", "no_country_guarantee",
                                "not_configured", "no_probe",
                                "unsupported_country", "busy",
                                "early_exit")
                state = "skipped" if reasons[engine] in skip_reasons \
                    else "failed"
                record(engine, state, reason=reasons[engine])
                self._step(engine, state, detail=reasons[engine])
                self._log(f"[auto] probe engine={engine} failed "
                          f"({reasons[engine]})")
                continue
            outcomes[engine] = outcome
            record(engine, "done", outcome)
            self._step(engine, "done", outcome.ping_ms, outcome.exit_country)
            self._log(f"[auto] probe engine={engine} ping={outcome.ping_ms}ms"
                      + (f" probe_ms={outcome.probe_ms}"
                         if outcome.probe_ms else "")
                      + (" verified" if outcome.verified else "")
                      + (f" exit={outcome.exit_country}"
                         if outcome.exit_country else ""))
            # Verified <=800 ms wins immediately; unfinished probes
            # are abandoned, not waited for. Under a lock the
            # verified exit must match the locked country. Unlocked,
            # an unverified <=300 ms ping still stops the race. A
            # locked outcome without real-traffic verification never
            # early-exits.
            verified_good = (outcome.verified
                             and outcome.ping_ms
                             <= VERIFIED_EARLY_EXIT_PING_MS
                             and (not self._lock
                                  or outcome.exit_country == self._lock))
            unverified_good = (not self._lock and not outcome.verified
                               and outcome.ping_ms <= EARLY_EXIT_PING_MS)
            if verified_good or unverified_good:
                early_winner = engine
                self._decided.set()
                self._scan_stop.set()
                self._log(f"[auto] early exit: {engine} at "
                          f"{outcome.ping_ms}ms is good enough"
                          + (" verified" if outcome.verified else "")
                          + (f" exit={outcome.exit_country}"
                             if outcome.exit_country else ""))
                for rest in order:
                    if rest not in probed:
                        probed[rest] = None
                        reasons[rest] = "early_exit"
                        record(rest, "skipped", reason="early_exit")
                        self._step(rest, "skipped", detail="early_exit")
                        self._log(f"[auto] probe engine={rest} skipped: "
                                  f"early exit on {engine}")
                break

        ranked = sorted(outcomes, key=lambda e: outcomes[e].ping_ms)
        if early_winner is not None:
            candidates = [early_winner] + [e for e in ranked
                                           if e != early_winner]
        elif ranked:
            candidates = list(ranked)
            # Unlocked, the previous engine is the extra fallback. Under
            # a lock it may only run when it probed into the locked
            # country (already ranked) — never unverified.
            if not self._lock and self._previous \
                    and self._previous not in ranked:
                candidates.append(self._previous)
        elif self._previous and not self._lock:
            self._log(f"[auto] every probe failed; falling back to "
                      f"{self._previous}")
            candidates = [self._previous]
        elif self._lock:
            # Never an unprobed fallback under a lock (that was the
            # SSH-labelled hang): fail fast with per-engine reasons.
            self._store.record_race(race_record, "", self._lock)
            raise AutoCountryLockError(self._lock, reasons)
        else:
            raise AutoRaceError(
                "Auto: every engine probe failed and no previous engine is saved")

        # Winner chosen: stop the parallel scan and bar loser-probe
        # cleanup before connecting, so neither degrades the winner.
        self._decided.set()
        self._scan_stop.set()
        last_error: Exception | None = None
        for index, candidate in enumerate(candidates[:2]):  # winner + fallback
            if self._cancelled.is_set():
                raise AutoRaceError("Auto race cancelled")
            outcome = outcomes.get(candidate)
            self._step(candidate, "winner" if index == 0 else "fallback",
                       outcome.ping_ms if outcome else None,
                       outcome.exit_country if outcome else "")
            self._log(f"[auto] winner={candidate}" if index == 0
                      else f"[auto] fallback={candidate}")
            try:
                country = self._connect_checked(
                    candidate, strict=candidate not in outcomes)
            except Exception as exc:
                last_error = exc
                reasons[candidate] = "connect_failed"
                self._log(f"[auto] {candidate} connect failed "
                          f"({type(exc).__name__}: {exc})"
                          + ("; trying next best" if index == 0
                             and len(candidates) > 1 else ""))
                # Always tear down a half-open winner/fallback, even
                # the last one: leaving it up blocks the next manual
                # connect and fakes a Connected state.
                try:
                    self._cleanup()
                except Exception:
                    pass
                continue
            ping = outcome.ping_ms if outcome else 0
            self._store.record_winner(self._network_key, candidate, ping,
                                      self._lock)
            self._store.record_last_real_engine(candidate)
            # Only a probed or post-verified exit is remembered as
            # verified; an unprobed fallback under a lock with no
            # verifier records the lock alone, not a claimed exit.
            saved = self._record_success(
                candidate,
                (outcome.exit_country if outcome else "")
                or (country if self._verify_exit is not None else ""))
            self._store.record_race(race_record, candidate, self._lock)
            self._log(f"[auto] connected via {candidate}"
                      + (f" (probe {ping}ms)" if ping else ""))
            return AutoResult(
                winner=candidate, ping_ms=ping, probed=probed,
                exit_country=country,
                exit_ip=saved.exit_ip if saved else "",
                clean_ip=saved.clean_ip if saved else "",
                operator=saved.operator if saved else "",
                config_ref=saved.config_ref if saved else "",
                reasons=dict(reasons))
        self._store.record_race(race_record, "", self._lock)
        if self._lock:
            for candidate in candidates[:2]:
                reasons.setdefault(candidate, "connect_failed")
            raise AutoCountryLockError(self._lock, reasons) from last_error
        raise AutoRaceError(
            f"Auto connect failed: {last_error}") from last_error


def _safe_configured(probe: EngineProbe) -> bool:
    try:
        return bool(probe.is_configured and probe.is_configured())
    except Exception:
        return False


__all__ = [
    "ENGINE_ORDER", "LOCK_ENGINE_ORDER", "ENGINE_LABELS",
    "PROBE_TIMEOUTS", "COUNTRIES",
    "LOCK_PROBE_TIMEOUTS", "LOCK_RACE_DEADLINE_S",
    "PSIPHON_EGRESS_COUNTRIES", "TOR_EXIT_COUNTRIES",
    "supported_lock_codes", "supported_countries", "is_supported_lock",
    "engine_lock_support", "geph_cached_exit_countries",
    "lock_reason_text", "ProbeSkip",
    "EARLY_EXIT_PING_MS", "LOCK_EARLY_EXIT_PING_MS",
    "VERIFIED_EARLY_EXIT_PING_MS", "WINNER_TTL_SECONDS",
    "MEMORY_TTL_SECONDS", "MEMORY_MAX_STRIKES", "MEMORY_TIMEOUTS",
    "LOCK_MEMORY_TIMEOUTS", "MEMORY_DEFAULT_TIMEOUT", "memory_timeout_s",
    "race_order", "ranked_xray_profiles", "OPERATOR_ORDER",
    "LOCK_CAPABLE_ENGINES", "OPERATOR_SCAN_PROFILES", "scan_plan",
    "SingleFlight", "StabilityTracker", "connected_rescan_due",
    "xray_screening_plan", "FAST_DIRECT_LOCKS", "FAST_DIRECT_TIMEOUT_S",
    "fast_direct_applies", "PROBE_FAMILY_GROUPS",
    "location_config_counts",
    "AutoMemoryRecord", "FastReconnectPlan", "plan_fast_reconnect",
    "AutoStore", "AutoRacer", "AutoResult", "AutoStep", "AutoRaceError",
    "AutoCountryLockError", "ProbeOutcome", "normalize_outcome",
    "normalize_lock", "country_flag", "country_name", "country_label",
    "EngineProbe", "default_probes", "socks_ping_ms", "probe_outcome",
    "exit_country_through_socks", "exit_info_through_socks",
    "get_store", "is_auto_enabled", "set_auto_enabled",
    "network_fingerprint", "engine_label",
]
