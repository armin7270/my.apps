"""Per-engine store + status + settings (branch 6).

Shared connection settings (mode, routing, kill switch, country) stay
in the branch-1 ``settings.json``. Everything engine-specific lives in
its own file under ``%APPDATA%\\TipFree\\engines\\<key>.json``: the
engine's settings, its last status and its healthy-route memory
(selected peer/bridge/exit, proven exit, ping). One engine's
corrupt or hand-edited file can never break another engine, and no
secret is ever stored here (the Geph account stays DPAPI-encrypted in
its own file, handled by the Geph coordinator).
"""

from __future__ import annotations

import copy
import hashlib
import inspect
import itertools
import json
import os
import re
import socket
import threading
import time
from dataclasses import asdict, dataclass, field
from pathlib import Path

from . import paths
from .engines import ENGINE_KEYS

_SNI_PRIORITY = ["chatgpt.com", "chess.com"]

# Complete per-engine defaults for all eight engines. Nested dicts are
# merged deeply on load (see ``_deep_merge``): a store file written by
# an older build keeps every value it has and gains every field added
# since, instead of the whole nested block being replaced or dropped.
# Lists are replaced wholesale (a shorter stored list is a deliberate
# deletion, never resurrected from the defaults).
DEFAULT_SETTINGS: dict[str, dict] = {
    "auto": {
        "fast_ping_ms": 1800,
        "race_window_s": 25,
        "race_window_mid_s": 10,
        "carrier_profile": "auto",      # auto | mci | irancell
    },
    "xray": {
        "spoof_method": "combined",
        "fake_sni": "chatgpt.com",
        "ech": {"enabled": False, "config_list": "", "fragment": "none"},
        "ech_enabled": False,
        "reality_enabled": False,
        "reality_public_key": "",
        "reality_short_id": "",
        "reality_spider_x": "",
        "reality_server_name": "",
        "reality_fingerprint": "chrome",
        "profiles": [],
        "bookmarks": [],
        "verified_configs": [],
        "operator": "auto",             # auto | mci | irancell
        "tuning_preset": "balanced",
        "tuning": {"preset": "balanced", "fake_probe_enabled": True,
                   "fake_probe_count": 1, "fake_probe_delay_ms": 5,
                   "multi_fragment_size": 5, "sni_split_delay_ms": 5,
                   "tls_record_delay_ms": 5, "route_probe_timeout_ms": 8000,
                   "initial_race_enabled": True,
                   "strategy_cache_enabled": True,
                   "warm_tcp_pool_enabled": True, "warm_tcp_pool_size": 2,
                   "log_level": "normal"},
        "mux": False,
        "mux_concurrency": 8,
        "probe_limit": 60,
        "fallback": {"enabled": True, "attempts": 6},
        "fallback_attempts": 6,
        "config_link": "",
        "subscription_url": "",
    },
    "direct": {
        "fragment_enabled": False,
        "fragment_variant": "A",
        "fragment_lengths": "6,98,1",
        "fragment_delays": "0",
        "fragment_max_split": 0,
        "fragment_second_stage_enabled": True,
        "fragment_second_lengths": "114,1",
        "fragment_second_delays": "1",
        "fragment_second_max_split": 11,
        "fragment_tcp_enabled": False,
        "fragment_tcp_lengths": "1",
        "fragment_tcp_delays": "1",
        "fragment_tcp_max_split": 201,
        "dns_mode": "auto",
        "custom_resolvers": [],
        "udp_noise": False,
        "block_quic": True,
        "ipv6": False,
        "scan_mode": "balanced",        # fast | balanced | deep
        "sni_priority": list(_SNI_PRIORITY),
    },
    "pow": {
        "recipe": "auto",
        "key_fetch": "auto",
        "firewall_profile": "auto",     # auto | mci | irancell
        "speed_mode": "balanced",
        "speed_irancell_h3": False,
        "speed_startup_test": False,
        "parallel_masque": False,
        "lowest_rtt": False,
        "lowest_rtt_ip": False,
        "direct_psiphon_first": False,
        "transport": "auto",
        "outer_transport": "auto",
        "exit_chain": True,
        "exit_mode": "chain",           # chain | warp | psiphon
        "h2_fragmentation": True,
        "ip_version": "auto",           # auto | v4 | v6 | both
        "masque_ip_version": "auto",
        "scan_mode": "balanced",        # fast/turbo | balanced | deep/thorough
        "sni_priority": list(_SNI_PRIORITY),
        "countries": ["US", "DE", "NL", "GB", "FR", "CA", "JP", "SG"],
        "strategies": ["direct", "fronted"],
    },
    "tor": {
        "transport": "auto",
        "custom_bridges": [],
        "entry_nodes": [],
        "exclude_nodes": [],
        "exclude_exit_nodes": ["ir"],
        "upstream_proxy": "",
        "bootstrap_timeout": 75,
        "bootstrap_timeout_s": 75,
        "stall_timeout": 24,
        "stall_timeout_s": 24,
        "isolate_streams": False,
        "only_80_443": False,
        "reachable_80_443_only": False,
        "ipv6": False,
        "use_ipv6": False,
        "socks_port": 0,                # 0 = pick a free port at start
        "http_port": 0,
        "control_port": 0,
        "dns_port": 0,
        "batch_size": 8,
        "max_batches": 3,
        "fragment_first": True,
    },
    "geph": {"exit": ""},          # "" = lightest allowed / lock country
    "clean_ip": {
        "carrier": "auto",              # auto | mci | irancell
        "cache_cooldown_min": 30,
        "candidates": [],
        "scan_mode": "balanced",
        "sni_priority": list(_SNI_PRIORITY),
    },
    "gamedns": {
        "servers": [],                  # user resolvers, added to defaults
        "domains": [],                  # [] = built-in game domains
        "disabled_defaults": [],
    },
}


def default_settings(key: str) -> dict:
    """Deep copy of one engine's defaults (never the shared original)."""
    if key not in ENGINE_KEYS:
        raise KeyError(f"unknown TipFree engine: {key!r}")
    return copy.deepcopy(DEFAULT_SETTINGS[key])


def _deep_merge(default, stored):
    """Merge ``stored`` over ``default`` with the defaults as schema.

    Dicts merge key by key (unknown stored keys are dropped, missing
    keys keep their default); lists replace wholesale but are deep
    copied; a stored value whose type contradicts the default (dict
    where a scalar belongs, bool where an int belongs, ...) falls back
    to the default so a hand-edited store can never crash a
    coordinator that does ``int(settings["batch_size"])``.
    """
    if isinstance(default, dict):
        if not isinstance(stored, dict):
            return copy.deepcopy(default)
        return {k: _deep_merge(v, stored[k]) if k in stored
                else copy.deepcopy(v)
                for k, v in default.items()}
    if isinstance(default, list):
        if isinstance(stored, (list, tuple)):
            return copy.deepcopy(list(stored))
        return copy.deepcopy(default)
    if isinstance(default, bool):
        return stored if isinstance(stored, bool) else default
    if isinstance(default, int):
        if isinstance(stored, bool):
            return default
        return stored if isinstance(stored, int) else default
    if isinstance(default, float):
        if isinstance(stored, bool):
            return default
        return stored if isinstance(stored, (int, float)) else default
    if isinstance(default, str):
        return stored if isinstance(stored, str) else default
    return copy.deepcopy(stored)


def merge_engine_settings(key: str, stored: object,
                          base: dict | None = None) -> dict:
    """``stored`` deep-merged over ``base`` (defaults when omitted)."""
    schema = default_settings(key)
    if base is not None:
        schema = _deep_merge(schema, base)
    return _deep_merge(schema, stored)


# Keys that must never leave this machine in a backup: credentials,
# config/subscription links (they embed uuids/passwords) and anything
# secret-shaped. ``advanced.sanitize_engine_settings`` is the primary
# sanitizer when that module exists; this local pass always runs after
# it as a belt-and-braces guarantee, and alone when it does not.
_SECRET_KEY_NAMES = frozenset({
    "config_link", "subscription_url", "subscription", "link", "uri",
    "source_uri", "url", "uuid", "password", "passwd", "token",
    "secret", "credential", "credentials", "api_key", "apikey",
    "private_key", "cookie", "auth", "session",
})
_SECRET_KEY_HINTS = ("token", "password", "secret", "credential",
                     "api_key", "apikey", "private", "cookie")
_CREDENTIAL_VALUE = re.compile(
    r"^(?:vless|vmess|trojan|ss|ssr|hysteria2?|tuic)://"
    r"|://[^/\s@]+:[^/\s@]+@", re.IGNORECASE)


def _strip_credentials(value):
    if isinstance(value, dict):
        cleaned = {}
        for k, v in value.items():
            name = str(k).lower()
            if name in _SECRET_KEY_NAMES or any(
                    hint in name for hint in _SECRET_KEY_HINTS):
                continue
            if name == "upstream_proxy" and isinstance(v, str) and "@" in v:
                cleaned[k] = ""     # proxy user:pass@host never exported
                continue
            cleaned[k] = _strip_credentials(v)
        return cleaned
    if isinstance(value, list):
        return [_strip_credentials(v) for v in value
                if not (isinstance(v, str)
                        and _CREDENTIAL_VALUE.search(v))]
    if isinstance(value, str) and _CREDENTIAL_VALUE.search(value):
        return ""
    return copy.deepcopy(value)


def _advanced_sanitize(key: str, settings: dict) -> dict | None:
    """``advanced.sanitize_engine_settings`` when available, else None.

    Imported lazily and called by inspected signature so a missing or
    still-changing advanced module can never break store/backup code.
    """
    try:
        import importlib
        module = importlib.import_module(".advanced", __package__)
        func = getattr(module, "sanitize_engine_settings")
    except Exception:
        return None
    try:
        params = [p for p in inspect.signature(func).parameters.values()
                  if p.kind in (p.POSITIONAL_ONLY, p.POSITIONAL_OR_KEYWORD)]
        names = [p.name for p in params]
        if len(params) >= 2:
            # (engine, settings) unless the names say the reverse.
            if names[0] in ("settings", "data", "value", "raw") and \
                    names[1] in ("engine", "key", "engine_key", "name"):
                result = func(copy.deepcopy(settings), key)
            else:
                result = func(key, copy.deepcopy(settings))
        elif len(params) == 1:
            result = func(copy.deepcopy(settings))
        else:
            result = func()
    except Exception:
        return None
    return result if isinstance(result, dict) else None


def sanitize_engine_settings(key: str, settings: object) -> dict:
    """Credential-free copy of ``settings`` without filling defaults.

    Used on backup import: fields absent from the backup stay absent,
    so applying the result never resets a local value (above all the
    config/subscription link, which backups never carry) to a default.
    """
    data = settings if isinstance(settings, dict) else {}
    sanitized = _advanced_sanitize(key, data)
    return _strip_credentials(sanitized if sanitized is not None else data)


def exportable_settings(key: str, settings: object) -> dict:
    """Backup-safe copy of one engine's settings.

    Deep-merged over the defaults (so every current field is present),
    passed through ``advanced.sanitize_engine_settings`` when that
    module exists, then stripped of credentials/subscription links
    locally regardless. The local store itself is never sanitized:
    config links keep working on this machine, they just do not ride
    along in a backup.
    """
    merged = merge_engine_settings(
        key, settings if isinstance(settings, dict) else {})
    sanitized = _advanced_sanitize(key, merged)
    if sanitized is not None:
        merged = merge_engine_settings(key, sanitized)
    return _strip_credentials(merged)


@dataclass
class EngineStatus:
    phase: str = "off"        # off|scan|start|traffic|exit|output|connected|error
    detail: str = ""
    checked: int = 0
    total: int = 0
    accepted: int = 0
    selected: str = ""
    ping_ms: float | None = None
    exit_country: str = ""
    exit_ip: str = ""
    attempts: int = 0
    last_error: str = ""
    updated_at: int = 0

    def touch(self) -> "EngineStatus":
        self.updated_at = int(time.time())
        return self


def engine_file(key: str) -> Path:
    if key not in ENGINE_KEYS:
        raise KeyError(f"unknown TipFree engine: {key!r}")
    return paths.data_dir() / "engines" / f"{key}.json"


# One writer lock per store file, shared across instances: progress
# callbacks fire from scan thread pools and several EngineStore
# objects can point at the same file. Without
# this, concurrent saves shared one ``.json.tmp`` and Windows raised
# WinError 32 on the rename, killing the whole connect (3.2.0 log).
_FILE_LOCKS: dict[str, threading.Lock] = {}
_FILE_LOCKS_GUARD = threading.Lock()
_TMP_COUNTER = itertools.count()


def _file_lock(file: Path) -> threading.Lock:
    key = os.path.normcase(str(file.resolve()))
    with _FILE_LOCKS_GUARD:
        return _FILE_LOCKS.setdefault(key, threading.Lock())


class EngineStore:
    def __init__(self, key: str, file: Path | None = None):
        if key not in ENGINE_KEYS:
            raise KeyError(f"unknown TipFree engine: {key!r}")
        self.key = key
        self.file = file or engine_file(key)
        self.settings: dict = default_settings(key)
        self.status = EngineStatus()
        self.memory: dict = {}
        self._load()

    def _load(self) -> None:
        try:
            raw = self.file.read_text(encoding="utf-8")
            data = json.loads(raw)
            if not isinstance(data, dict) or data.get("engine") != self.key:
                raise ValueError("not this engine's store")
        except FileNotFoundError:
            return
        except (OSError, ValueError, UnicodeDecodeError):
            try:
                backup = self.file.with_name(
                    f"{self.key}.corrupt-{int(time.time())}.json")
                self.file.replace(backup)
            except OSError:
                pass
            return
        settings = data.get("settings")
        if isinstance(settings, dict):
            # Deep merge: nested dicts keep stored values and gain
            # fields added since the file was written; nested lists
            # (profiles, bridges, candidates, ...) survive intact.
            self.settings = merge_engine_settings(self.key, settings)
        status = data.get("status")
        if isinstance(status, dict):
            known = {f for f in EngineStatus.__dataclass_fields__}
            self.status = EngineStatus(
                **{k: v for k, v in status.items() if k in known})
        memory = data.get("memory")
        if isinstance(memory, dict):
            self.memory = memory

    def save(self) -> Path:
        """Atomic, single-writer, best-effort persistence.

        Status/memory persistence must never kill a connect: a file
        error (WinError 32 sharing violation, antivirus holding the
        file, read-only data dir) is swallowed after bounded retries
        instead of surfacing as a raw connect error.
        """
        with _file_lock(self.file):
            # Normalize through the deep merge so every current field
            # (including ones added after this store file was first
            # written) is persisted, with the right type.
            self.settings = merge_engine_settings(self.key, self.settings)
            payload = {"engine": self.key, "settings": self.settings,
                       "status": asdict(self.status.touch()),
                       "memory": self.memory}
            text = json.dumps(payload, ensure_ascii=False, indent=2)
            tmp = self.file.with_name(
                f".{self.file.name}.{os.getpid()}."
                f"{threading.get_ident()}.{next(_TMP_COUNTER)}.tmp")
            try:
                self.file.parent.mkdir(parents=True, exist_ok=True)
                tmp.write_text(text, encoding="utf-8")
                for attempt in range(6):
                    try:
                        tmp.replace(self.file)
                        break
                    except PermissionError:
                        # WinError 32/5: another process (antivirus,
                        # indexer, a second TipFree) holds the file.
                        if attempt == 5:
                            raise
                        time.sleep(0.05 * (attempt + 1))
            except OSError:
                pass
            finally:
                try:
                    tmp.unlink(missing_ok=True)
                except OSError:
                    pass
        return self.file

    def apply_settings(self, data: object, *,
                       keep_current: bool = True) -> dict:
        """Deep-merge ``data`` into this engine's settings and save.

        With ``keep_current`` (backup import) fields absent from
        ``data`` keep their current local value — a sanitized backup
        has no config/subscription link, and importing it must not
        wipe the link stored on this machine. Without it, absent
        fields fall back to the defaults.
        """
        base = self.settings if keep_current else None
        self.settings = merge_engine_settings(
            self.key, data if isinstance(data, dict) else {}, base=base)
        self.save()
        return self.settings

    def update_settings(self, **fields) -> dict:
        return self.apply_settings(fields)

    def exportable_settings(self) -> dict:
        """Backup-safe settings (sanitized, no credentials/links)."""
        return exportable_settings(self.key, self.settings)

    def update_status(self, **fields) -> EngineStatus:
        for name, value in fields.items():
            if name in EngineStatus.__dataclass_fields__:
                setattr(self.status, name, value)
        self.save()
        return self.status

    def remember(self, **fields) -> None:
        self.memory.update(fields)
        self.save()


def network_fingerprint() -> str:
    """Stable per-network key for healthy-route memory (no SSID/PII).

    The local address the OS would use for internet egress, hashed.
    A different network (home/work/mobile) gets a different memory, so
    a route proven on one line is never trusted blindly on another.
    """
    local = ""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.connect(("8.8.8.8", 80))  # no packet is sent
            local = sock.getsockname()[0]
    except OSError:
        local = "offline"
    return hashlib.sha256(local.encode()).hexdigest()[:16]


class RouteMemory:
    """Auto's remembered healthy route, keyed network + country lock."""

    def __init__(self, store: EngineStore):
        self.store = store

    def _key(self, fingerprint: str, lock: str | None) -> str:
        return f"{fingerprint}|{lock or ''}"

    def lookup(self, fingerprint: str, lock: str | None) -> dict | None:
        routes = self.store.memory.get("routes")
        if isinstance(routes, dict):
            entry = routes.get(self._key(fingerprint, lock))
            if isinstance(entry, dict):
                return entry
        return None

    def store_route(self, fingerprint: str, lock: str | None, *,
                    engine: str, exit_country: str = "",
                    exit_ip: str = "", ping_ms: float | None = None,
                    selected: str = "") -> None:
        routes = self.store.memory.get("routes")
        if not isinstance(routes, dict):
            routes = {}
        routes[self._key(fingerprint, lock)] = {
            "engine": engine, "exit_country": exit_country,
            "exit_ip": exit_ip, "ping_ms": ping_ms, "selected": selected,
            "at": int(time.time()),
        }
        # Keep the memory bounded: newest 32 routes.
        if len(routes) > 32:
            for old in sorted(routes, key=lambda k: routes[k].get("at", 0)
                              )[:len(routes) - 32]:
                del routes[old]
        self.store.memory["routes"] = routes
        self.store.save()
