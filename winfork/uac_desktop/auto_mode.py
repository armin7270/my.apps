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

ProbeFn = Callable[[float], "int | None"]   # (timeout_s) -> ping ms | None
ConnectFn = Callable[[str], None]           # raises on failure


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
                            "winners": {}}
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

    def cached_winner(self, network_key: str,
                      now: float | None = None) -> str | None:
        """Fresh cached winner for this network, or None when absent/stale."""
        if not network_key:
            return None
        entry = self._data["winners"].get(network_key)
        if not isinstance(entry, dict):
            return None
        at = entry.get("at")
        engine = str(entry.get("engine") or "")
        if engine not in ENGINE_ORDER or not isinstance(at, (int, float)):
            return None
        age = (time.time() if now is None else now) - float(at)
        if age < 0 or age > WINNER_TTL_SECONDS:
            return None
        return engine

    def record_winner(self, network_key: str, engine: str,
                      ping_ms: int = 0) -> None:
        if not network_key or engine not in ENGINE_ORDER:
            return
        with self._lock:
            self._data["winners"][network_key] = {
                "engine": engine, "ping_ms": int(ping_ms or 0),
                "at": time.time(),
            }
            self._save_locked()

    def clear_winner(self, network_key: str) -> None:
        if not network_key:
            return
        with self._lock:
            self._data["winners"].pop(network_key, None)
            self._save_locked()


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


@dataclass
class EngineProbe:
    """One raceable engine. ``probe(timeout_s)`` returns ping ms or None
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
    def probe(timeout: float) -> int | None:
        try:
            from . import ssh_engine
            return ssh_engine.SshCoordinator().probe(timeout)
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
                probe=lambda timeout, p=probe: p(timeout),
                is_configured=configured if callable(configured) else None,
            )
        probe_fn = getattr(module, "probe", None)
        if callable(probe_fn):
            return EngineProbe(
                engine="panel",
                probe=lambda timeout, p=probe_fn: p(timeout),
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

    def probe(timeout: float) -> int | None:
        try:
            from .extra.geph import GephCoordinator
            return GephCoordinator().probe(timeout)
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

    def probe(timeout: float) -> int | None:
        try:
            from .extra.torengine import TorCoordinator
            return TorCoordinator().probe(timeout)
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

    def label(self, language: str = "fa") -> str:
        name = engine_label(self.engine, language)
        if self.state == "probing":
            return (f"در حال سنجش {name}…" if language != "en"
                    else f"Probing {name}…")
        if self.state == "done" and self.ping_ms:
            return f"{name} · {self.ping_ms}ms"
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


class AutoRaceError(RuntimeError):
    """Winner and its one fallback both failed to connect."""


class AutoRacer:
    """Sequential probe race + winner/fallback connect (Android parity)."""

    def __init__(self, connect: ConnectFn,
                 probes: list[EngineProbe] | None = None,
                 *, store: AutoStore | None = None,
                 on_step: Callable[[AutoStep], None] | None = None,
                 on_log: Callable[[str], None] | None = None,
                 previous_engine: str = "",
                 network_key: str | None = None,
                 cleanup: Callable[[], None] | None = None) -> None:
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
        self._cancelled = threading.Event()

    def cancel(self) -> None:
        self._cancelled.set()

    def _step(self, engine: str, state: str, ping_ms: int | None = None) -> None:
        try:
            self._on_step(AutoStep(engine, state, ping_ms))
        except Exception:
            pass

    def _probe_one(self, probe: EngineProbe) -> int | None:
        """Run one probe with its budget; a hung probe thread is abandoned
        (daemon) and cleanup() is invoked so the next probe starts clean."""
        result: dict[str, int | None] = {}

        def work() -> None:
            try:
                ping = probe.probe(probe.budget)
                result["ping"] = int(ping) if ping and int(ping) > 0 else None
            except Exception:
                result["ping"] = None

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
        return result.get("ping")

    def run(self) -> AutoResult:
        """Race, connect the winner (one fallback), return the result.

        Raises AutoRaceError when the winner and fallback both fail, or
        when there is nothing to try at all.
        """
        for engine in ENGINE_ORDER:
            self._step(engine, "pending")

        # Fast path: this network already has a fresh winner.
        cached = self._store.cached_winner(self._network_key)
        if cached and not self._cancelled.is_set():
            self._log(f"[auto] cached winner={cached} for this network")
            self._step(cached, "cached")
            self._step(cached, "probing")
            try:
                self._connect(cached)
                self._step(cached, "winner")
                self._store.record_last_real_engine(cached)
                self._log(f"[auto] winner={cached} (cached)")
                return AutoResult(winner=cached, from_cache=True)
            except Exception as exc:
                self._log(f"[auto] cached winner {cached} failed "
                          f"({type(exc).__name__}); racing")
                self._store.clear_winner(self._network_key)
                self._cleanup()

        results: dict[str, int] = {}
        probed: dict[str, int | None] = {}
        early_winner: str | None = None
        for engine in ENGINE_ORDER:
            if self._cancelled.is_set():
                raise AutoRaceError("Auto race cancelled")
            probe = self._probes.get(engine)
            if probe is None or (probe.is_configured is not None
                                 and not _safe_configured(probe)):
                probed[engine] = None
                self._step(engine, "skipped")
                continue
            self._step(engine, "probing")
            ping = self._probe_one(probe)
            probed[engine] = ping
            if ping is None:
                self._step(engine, "failed")
                self._log(f"[auto] probe engine={engine} failed")
                continue
            results[engine] = ping
            self._step(engine, "done", ping)
            self._log(f"[auto] probe engine={engine} ping={ping}ms")
            if ping <= EARLY_EXIT_PING_MS:
                early_winner = engine
                self._log(f"[auto] early exit: {engine} at {ping}ms is good enough")
                for rest in ENGINE_ORDER:
                    if rest not in probed:
                        probed[rest] = None
                        self._step(rest, "skipped")
                break

        ranked = sorted(results, key=lambda e: results[e])
        if early_winner is not None:
            candidates = [early_winner] + [e for e in ranked if e != early_winner]
        elif ranked:
            candidates = ranked + ([self._previous]
                                   if self._previous and self._previous not in ranked
                                   else [])
        elif self._previous:
            self._log(f"[auto] every probe failed; falling back to {self._previous}")
            candidates = [self._previous]
        else:
            raise AutoRaceError(
                "Auto: every engine probe failed and no previous engine is saved")

        last_error: Exception | None = None
        for index, candidate in enumerate(candidates[:2]):  # winner + one fallback
            if self._cancelled.is_set():
                raise AutoRaceError("Auto race cancelled")
            self._step(candidate, "winner" if index == 0 else "fallback",
                       results.get(candidate))
            self._log(f"[auto] winner={candidate}" if index == 0
                      else f"[auto] fallback={candidate}")
            try:
                self._connect(candidate)
            except Exception as exc:
                last_error = exc
                self._log(f"[auto] {candidate} connect failed "
                          f"({type(exc).__name__})"
                          + ("; trying next best" if index == 0
                             and len(candidates) > 1 else ""))
                if index == 0 and len(candidates) > 1:
                    self._cleanup()
                continue
            ping = results.get(candidate, 0)
            self._store.record_winner(self._network_key, candidate, ping)
            self._store.record_last_real_engine(candidate)
            self._log(f"[auto] connected via {candidate}"
                      + (f" (probe {ping}ms)" if ping else ""))
            return AutoResult(winner=candidate, ping_ms=ping, probed=probed)
        raise AutoRaceError(
            f"Auto connect failed: {last_error}") from last_error


def _safe_configured(probe: EngineProbe) -> bool:
    try:
        return bool(probe.is_configured and probe.is_configured())
    except Exception:
        return False


__all__ = [
    "ENGINE_ORDER", "ENGINE_LABELS", "PROBE_TIMEOUTS",
    "EARLY_EXIT_PING_MS", "WINNER_TTL_SECONDS",
    "AutoStore", "AutoRacer", "AutoResult", "AutoStep", "AutoRaceError",
    "EngineProbe", "default_probes", "socks_ping_ms",
    "get_store", "is_auto_enabled", "set_auto_enabled",
    "network_fingerprint", "engine_label",
]
