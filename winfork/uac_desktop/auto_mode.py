"""Auto engine mode (Windows parity with Android ``engine/auto/``).

Auto is *not* another engine: it is a separate boolean layered over the
existing selection, exactly like Android's ``AutoModeStore``. The user's
last real engine is persisted separately (``last_real_engine`` — never an
``"auto"`` engine id, so no engine switch/theme/status code ever sees it)
and doubles as the fallback when every probe fails.

The race (Android ``connectAutoRace`` semantics):

1. A fresh per-network winner (6 h TTL, keyed by a network fingerprint)
   connects directly; the race only runs when that connect fails.
2. Otherwise engines are probed in order — Xray, Geph, Direct, Panel,
   SSH, PoW, Tor (cheapest/most-likely first, Tor's slow bootstrap last;
   Panel/SSH are feature-detected and skipped when the module is absent
   or unconfigured). Probes are SOCKS-level *real* pings: one real HTTPS
   request through the engine's SOCKS port, timed. A probe must leave its
   core stopped and must never publish Connected.
3. A ping ≤ 150 ms is good enough: early exit, remaining engines are
   reported ``skipped``.
4. Candidates are the ranked winners; the winner connects, and on failure
   exactly one fallback (next-best probed, else the previous engine) is
   tried before the error surfaces. All probes failing falls back to the
   previous engine instead of dead-ending.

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
ENGINE_LABELS = {
    "xray": ("Xray", "Xray"),
    "geph": ("Geph", "Geph"),
    "direct": ("TIP Direct", "TIP Direct"),
    "panel": ("TIP Panel", "TIP Panel"),
    "ssh": ("TIP SSH", "TIP SSH"),
    "pow": ("TIP PoW", "TIP PoW"),
    "tor": ("Tor + WebTunnel", "Tor + WebTunnel"),
}
#: Per-engine probe budgets in seconds (Android probeEngine timeouts).
PROBE_TIMEOUTS = {
    "xray": 30.0, "geph": 20.0, "direct": 45.0, "panel": 25.0,
    "ssh": 25.0, "pow": 45.0, "tor": 60.0,
}
EARLY_EXIT_PING_MS = 150
WINNER_TTL_SECONDS = 6 * 60 * 60  # a network's winner is trusted 6 hours

ProbeFn = Callable[[float, str], "ProbeOutcome | tuple | int | None"]
# (timeout_s, lock_country) -> outcome | (ping_ms, exit_country) | ping | None
ConnectFn = Callable[[str, str], None]      # (engine, lock_country); raises


@dataclass(frozen=True)
class ProbeOutcome:
    """One probe result: real ping + verified exit country ('' unknown)."""

    ping_ms: int
    exit_country: str = ""


def normalize_outcome(raw) -> ProbeOutcome | None:
    if raw is None:
        return None
    if isinstance(raw, ProbeOutcome):
        ping, country = raw.ping_ms, raw.exit_country
    elif isinstance(raw, (tuple, list)) and raw:
        ping = raw[0]
        country = raw[1] if len(raw) > 1 else ""
    else:
        ping, country = raw, ""
    try:
        ping = int(ping)
    except (TypeError, ValueError):
        return None
    if ping <= 0:
        return None
    return ProbeOutcome(ping, str(country or "").strip().upper())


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
# Store: enabled flag + last real engine + per-network winners
# --------------------------------------------------------------------------

class AutoStore:
    """App-private JSON store (Android AutoModeStore parity)."""

    def __init__(self, path: Path = STORE_FILE) -> None:
        self._path = Path(path)
        self._lock = threading.Lock()
        self._data: dict = {"enabled": False, "last_real_engine": "",
                            "locked_country": "", "winners": {},
                            "last_race": {}}
        try:
            raw = json.loads(self._path.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                self._data.update(raw)
        except (OSError, ValueError):
            pass
        if not isinstance(self._data.get("winners"), dict):
            self._data["winners"] = {}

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

    def set_locked_country(self, code: str) -> None:
        with self._lock:
            self._data["locked_country"] = normalize_lock(code)
            self._save_locked()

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


def exit_country_through_socks(socks_port: int,
                               timeout: float = 8.0) -> str:
    """Verified exit country code through a SOCKS port, '' if unknown."""
    try:
        from .extra.common import exit_info_through_socks
        info = exit_info_through_socks(socks_port, timeout=timeout)
    except Exception:
        return ""
    if not info:
        return ""
    return normalize_lock(str(info[1] if len(info) > 1 else ""))


def probe_outcome(socks_port: int, ping_ms: int | None,
                  lock_country: str = "") -> ProbeOutcome | None:
    """Outcome for a live probe SOCKS port; under a lock the real exit
    country must verify as the locked one, else the probe fails."""
    if not ping_ms:
        return None
    lock = normalize_lock(lock_country)
    if not lock:
        return ProbeOutcome(int(ping_ms))
    country = exit_country_through_socks(socks_port)
    if country != lock:
        return None
    return ProbeOutcome(int(ping_ms), country)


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


def _ssh_probe() -> EngineProbe | None:
    # Lazy like Geph/Tor: ssh_engine pulls in extra.common -> engine.py
    # (winreg), so registration reads the store file directly and the
    # coordinator is only imported when the probe actually runs.
    def probe(timeout: float, lock: str = ""):
        try:
            from . import ssh_engine
            return ssh_engine.SshCoordinator().probe(timeout, lock)
        except Exception:
            return None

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


def _panel_probe() -> EngineProbe | None:
    """Feature-detect the TIP Panel module from the parallel workstream.

    Accepts any of ``panel_engine`` / ``panel`` exposing a coordinator
    class with ``probe(timeout)`` and/or module-level ``is_configured()``;
    absent or unconfigured panel is simply skipped in the race.
    """
    for module_name in ("panel_engine", "panel"):
        try:
            module = importlib.import_module(f".{module_name}", __package__)
        except Exception:
            continue
        is_configured = getattr(module, "is_configured", None)
        for attr in ("PanelCoordinator", "TipPanelCoordinator", "Coordinator"):
            cls = getattr(module, attr, None)
            if cls is None:
                continue
            try:
                coordinator = cls()
            except Exception:
                continue
            probe = getattr(coordinator, "probe", None)
            if not callable(probe):
                continue
            configured = is_configured
            if not callable(configured):
                configured = getattr(coordinator, "is_configured", None)
            return EngineProbe(
                engine="panel",
                probe=lambda timeout, lock="", p=probe: p(timeout, lock),
                is_configured=configured if callable(configured) else None,
            )
        probe_fn = getattr(module, "probe", None)
        if callable(probe_fn):
            return EngineProbe(
                engine="panel",
                probe=lambda timeout, lock="", p=probe_fn: p(timeout, lock),
                is_configured=is_configured if callable(is_configured) else None,
            )
    return None


def _geph_probe() -> EngineProbe | None:
    # Coordinator import is lazy: extra.common pulls in engine.py
    # (Windows-only via winreg), while registration must stay
    # importable/testable off-Windows. The probe itself returns None
    # when the coordinator cannot load.
    try:
        from .extra.store import STORE
    except Exception:
        return None

    def probe(timeout: float, lock: str = ""):
        try:
            from .extra.geph import GephCoordinator
            return GephCoordinator().probe(timeout, lock)
        except Exception:
            return None

    return EngineProbe(
        engine="geph",
        probe=probe,
        is_configured=lambda: bool(
            str(STORE.section("geph").get("secret", "")).strip()),
    )


def _tor_probe() -> EngineProbe | None:
    try:
        from .extra.store import STORE
    except Exception:
        return None

    def probe(timeout: float, lock: str = ""):
        try:
            from .extra.torengine import TorCoordinator
            return TorCoordinator().probe(timeout, lock)
        except Exception:
            return None

    def configured() -> bool:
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
    if "geph" not in found:
        probe = _geph_probe()
        if probe is not None:
            found["geph"] = probe
    if "tor" not in found:
        probe = _tor_probe()
        if probe is not None:
            found["tor"] = probe
    if "ssh" not in found:
        probe = _ssh_probe()
        if probe is not None:
            found["ssh"] = probe
    if "panel" not in found:
        probe = _panel_probe()
        if probe is not None:
            found["panel"] = probe
    return [found[engine] for engine in ENGINE_ORDER if engine in found]


# --------------------------------------------------------------------------
# Race
# --------------------------------------------------------------------------

@dataclass(frozen=True)
class AutoStep:
    """One visible race step for the connect overlay.

    ``state``: pending | probing | done | failed | skipped | cached |
    winner | fallback. There is deliberately no "connected" state: the
    race never publishes Connected — the winner's real connect path does.
    """

    engine: str
    state: str
    ping_ms: int | None = None
    exit_country: str = ""

    def label(self, language: str = "fa") -> str:
        name = engine_label(self.engine, language)
        if self.state == "probing":
            return (f"در حال سنجش {name}…" if language != "en"
                    else f"Probing {name}…")
        if self.state == "done" and self.ping_ms:
            suffix = f" · {self.exit_country}" if self.exit_country else ""
            return f"{name} · {self.ping_ms}ms{suffix}"
        if self.state == "failed":
            return (f"{name} پاسخ نداد" if language != "en"
                    else f"{name} did not answer")
        if self.state == "skipped":
            return (f"{name} رد شد" if language != "en" else f"{name} skipped")
        if self.state == "cached":
            return (f"{name} (برنده قبلی این شبکه)" if language != "en"
                    else f"{name} (cached winner for this network)")
        if self.state == "winner":
            return (f"انتخاب خودکار: {name}" if language != "en"
                    else f"Auto picked {name}")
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


class AutoRaceError(RuntimeError):
    """Winner and its one fallback both failed to connect."""


class AutoCountryLockError(AutoRaceError):
    """No engine could verify the locked exit country (bilingual)."""

    def __init__(self, lock: str) -> None:
        self.lock = normalize_lock(lock)
        fa = country_name(self.lock, "fa")
        en = country_name(self.lock, "en")
        super().__init__(
            f"هیچ موتوری نتوانست با خروجی {fa} ({self.lock}) وصل شود؛ "
            f"برای امنیت به کشور دیگری وصل نشدیم. / "
            f"No engine could connect with a {en} ({self.lock}) exit; "
            f"not connected to another country.")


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
                 verify_exit: Callable[[str], str] | None = None) -> None:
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
        self._cancelled = threading.Event()

    def cancel(self) -> None:
        self._cancelled.set()

    def _step(self, engine: str, state: str, ping_ms: int | None = None,
              exit_country: str = "") -> None:
        try:
            self._on_step(AutoStep(engine, state, ping_ms, exit_country))
        except Exception:
            pass

    def _probe_one(self, probe: EngineProbe) -> ProbeOutcome | None:
        """Run one probe with its budget; a hung probe thread is abandoned
        (daemon) and cleanup() is invoked so the next probe starts clean.
        Under a country lock an outcome whose verified exit is not the
        locked country (including unverifiable) is a failed probe."""
        result: dict[str, ProbeOutcome | None] = {}

        def work() -> None:
            try:
                outcome = normalize_outcome(probe.probe(probe.budget, self._lock))
                if outcome is not None and self._lock \
                        and outcome.exit_country != self._lock:
                    self._log(
                        f"[auto] probe {probe.engine} exit="
                        f"{outcome.exit_country or 'unknown'} != lock "
                        f"{self._lock}; rejected")
                    outcome = None
                result["outcome"] = outcome
            except Exception:
                result["outcome"] = None

        thread = threading.Thread(target=work, name=f"auto-probe-{probe.engine}",
                                  daemon=True)
        thread.start()
        thread.join(timeout=probe.budget + 5.0)
        if thread.is_alive():
            self._log(f"[auto] probe {probe.engine} timed out; cleaning up")
            try:
                self._cleanup()
            except Exception:
                pass
            return None
        return result.get("outcome")

    def _connect_checked(self, engine: str, *, strict: bool) -> str:
        """Connect one candidate; under a lock verify the real exit.

        A verified mismatch always tears down (cleanup) and raises.
        An unverifiable exit only fails when ``strict`` (unprobed
        fallback); a probed/cached winner already proved its exit.
        Returns the verified exit country ("" when unknown/no lock).
        """
        self._connect(engine, self._lock)
        if not self._lock or self._verify_exit is None:
            return self._lock
        try:
            country = normalize_lock(self._verify_exit(engine))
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

    def run(self) -> AutoResult:
        """Race, connect the winner (one fallback), return the result.

        Raises AutoRaceError when the winner and fallback both fail, or
        AutoCountryLockError when a country lock cannot be honoured —
        never a silent wrong-country connect.
        """
        if self._lock:
            self._log(f"[auto] country lock={self._lock}")
        for engine in ENGINE_ORDER:
            self._step(engine, "pending")
        race_record: dict[str, dict] = {}

        def record(engine: str, state: str,
                   outcome: ProbeOutcome | None = None) -> None:
            race_record[engine] = {
                "state": state,
                "ping_ms": outcome.ping_ms if outcome else None,
                "exit_country": outcome.exit_country if outcome else "",
            }

        # Fast path: this network+lock already has a fresh winner.
        cached = self._store.cached_winner(self._network_key, self._lock)
        if cached and not self._cancelled.is_set():
            self._log(f"[auto] cached winner={cached} for this network")
            self._step(cached, "cached")
            self._step(cached, "probing")
            try:
                country = self._connect_checked(cached, strict=False)
                self._step(cached, "winner", exit_country=country)
                self._store.record_last_real_engine(cached)
                self._log(f"[auto] winner={cached} (cached)")
                return AutoResult(winner=cached, from_cache=True,
                                  exit_country=country)
            except Exception as exc:
                self._log(f"[auto] cached winner {cached} failed "
                          f"({type(exc).__name__}); racing")
                self._store.clear_winner(self._network_key, self._lock)
                self._cleanup()

        outcomes: dict[str, ProbeOutcome] = {}
        probed: dict[str, int | None] = {}
        early_winner: str | None = None
        for engine in ENGINE_ORDER:
            if self._cancelled.is_set():
                raise AutoRaceError("Auto race cancelled")
            probe = self._probes.get(engine)
            if probe is None or (probe.is_configured is not None
                                 and not _safe_configured(probe)):
                probed[engine] = None
                record(engine, "skipped")
                self._step(engine, "skipped")
                continue
            self._step(engine, "probing")
            outcome = self._probe_one(probe)
            probed[engine] = outcome.ping_ms if outcome else None
            if outcome is None:
                record(engine, "failed")
                self._step(engine, "failed")
                self._log(f"[auto] probe engine={engine} failed")
                continue
            outcomes[engine] = outcome
            record(engine, "done", outcome)
            self._step(engine, "done", outcome.ping_ms, outcome.exit_country)
            self._log(f"[auto] probe engine={engine} ping={outcome.ping_ms}ms"
                      + (f" exit={outcome.exit_country}"
                         if outcome.exit_country else ""))
            if outcome.ping_ms <= EARLY_EXIT_PING_MS:
                early_winner = engine
                self._log(f"[auto] early exit: {engine} at "
                          f"{outcome.ping_ms}ms is good enough")
                for rest in ENGINE_ORDER:
                    if rest not in probed:
                        probed[rest] = None
                        record(rest, "skipped")
                        self._step(rest, "skipped")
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
        elif self._previous:
            self._log(f"[auto] every probe failed; falling back to "
                      f"{self._previous}"
                      + (" (strict lock verification)" if self._lock else ""))
            candidates = [self._previous]
        elif self._lock:
            self._store.record_race(race_record, "", self._lock)
            raise AutoCountryLockError(self._lock)
        else:
            raise AutoRaceError(
                "Auto: every engine probe failed and no previous engine is saved")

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
                self._log(f"[auto] {candidate} connect failed "
                          f"({type(exc).__name__})"
                          + ("; trying next best" if index == 0
                             and len(candidates) > 1 else ""))
                if index == 0 and len(candidates) > 1:
                    self._cleanup()
                continue
            ping = outcome.ping_ms if outcome else 0
            self._store.record_winner(self._network_key, candidate, ping,
                                      self._lock)
            self._store.record_last_real_engine(candidate)
            self._store.record_race(race_record, candidate, self._lock)
            self._log(f"[auto] connected via {candidate}"
                      + (f" (probe {ping}ms)" if ping else ""))
            return AutoResult(winner=candidate, ping_ms=ping, probed=probed,
                              exit_country=country)
        self._store.record_race(race_record, "", self._lock)
        if self._lock:
            raise AutoCountryLockError(self._lock) from last_error
        raise AutoRaceError(
            f"Auto connect failed: {last_error}") from last_error


def _safe_configured(probe: EngineProbe) -> bool:
    try:
        return bool(probe.is_configured and probe.is_configured())
    except Exception:
        return False


__all__ = [
    "ENGINE_ORDER", "ENGINE_LABELS", "PROBE_TIMEOUTS", "COUNTRIES",
    "EARLY_EXIT_PING_MS", "WINNER_TTL_SECONDS",
    "AutoStore", "AutoRacer", "AutoResult", "AutoStep", "AutoRaceError",
    "AutoCountryLockError", "ProbeOutcome", "normalize_outcome",
    "normalize_lock", "country_flag", "country_name", "country_label",
    "EngineProbe", "default_probes", "socks_ping_ms", "probe_outcome",
    "exit_country_through_socks",
    "get_store", "is_auto_enabled", "set_auto_enabled",
    "network_fingerprint", "engine_label",
]
