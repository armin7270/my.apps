"""Desktop settings store (branch 1: Windows-only identity/data).

One JSON file in ``%APPDATA%\\TipFree\\settings.json``. Unknown keys are
dropped, invalid values fall back to defaults, and a corrupt file is
backed up instead of crashing the app. Backup export/import round-trips
through the same validation, so a hand-edited backup cannot smuggle in
a forbidden engine or an out-of-range port.
"""

from __future__ import annotations

import hashlib
import json
import os
import time
from dataclasses import asdict, dataclass, field
from pathlib import Path

from . import paths
from .engines import ENGINE_KEYS, is_valid_engine
from .stores import (EngineStore, exportable_settings,
                     sanitize_engine_settings)
from .version import VERSION, VERSION_CODE

CONNECTION_MODES = ("tun", "proxy", "local")
ROUTING_MODES = ("all", "bypass", "only")
CLOSE_BEHAVIORS = ("tray", "quit", "ask")
THEMES = ("dark", "light")
LANGUAGES = ("fa", "en")
DNS_CHOICES = ("tunnel", "cloudflare", "google", "system")
CARRIER_PROFILES = ("auto", "mci", "irancell")
GATEWAY_MODES = ("explicit", "ps5", "socks5", "arp")
GATEWAY_DEFAULT_PORT = 10810        # gateway.GATEWAY_PORT


def _as_bool(value: object, default: bool) -> bool:
    """Bool coercion that also understands hand-edited JSON strings."""
    if isinstance(value, bool):
        return value
    if isinstance(value, str):
        lowered = value.strip().lower()
        if lowered in ("true", "1", "yes", "on"):
            return True
        if lowered in ("false", "0", "no", "off", ""):
            return False
        return default
    if isinstance(value, (int, float)):
        return bool(value)
    return default

COUNTRIES = (
    ("auto", "خودکار", "Auto"),
    ("BEST", "بهترین پینگ", "Best ping"),
    ("DE", "آلمان", "Germany"),
    ("NL", "هلند", "Netherlands"),
    ("FI", "فنلاند", "Finland"),
    ("US", "آمریکا", "United States"),
    ("GB", "بریتانیا", "United Kingdom"),
    ("FR", "فرانسه", "France"),
    ("SE", "سوئد", "Sweden"),
    ("CH", "سوئیس", "Switzerland"),
    ("TR", "ترکیه", "Türkiye"),
    ("AE", "امارات", "UAE"),
)
COUNTRY_CODES = tuple(c[0] for c in COUNTRIES)


@dataclass
class Settings:
    # identity (stamped on save; informational)
    app_version: str = VERSION
    version_code: int = VERSION_CODE
    # connection page
    engine: str = "auto"
    connection_mode: str = "tun"          # tun | proxy | local
    kill_switch: bool = True
    iran_direct: bool = True
    gateway_lan: bool = False             # phone gateway (branch 4)
    carrier_profile: str = "auto"         # auto | mci | irancell
    gateway_mode: str = "explicit"        # explicit | ps5 | socks5 | arp
    gateway_port: int = GATEWAY_DEFAULT_PORT
    reconnect_on_internet: bool = True    # reconnect when internet returns
    guide_enabled: bool = True            # in-app guide / coach marks
    coach_seen: list = field(default_factory=list)   # seen coach ids
    country: str = "auto"
    country_lock: bool = False
    # routing page
    routing_mode: str = "bypass"          # all | bypass | only
    bypass_apps: list = field(default_factory=list)      # process names
    direct_domains: list = field(default_factory=list)
    direct_ips: list = field(default_factory=list)       # IP / CIDR
    # settings page
    auto_connect: bool = False
    start_with_windows: bool = False
    check_updates_on_start: bool = True
    close_behavior: str = "tray"          # tray | quit | ask
    dns: str = "tunnel"
    tun_filter_ipv6: bool = True
    tun_filter_webrtc: bool = True
    tun_filter_quic: bool = False
    tun_mtu: int = 1400                   # 1200-1500 (repair ladder 1280)
    tun_stack: str = "mixed"              # mixed | gvisor | system
    proxy_port: int = 10808
    theme: str = "light"  # premium preview: light is the hero default
    language: str = "fa"
    first_run_done: bool = False

    def validate(self) -> "Settings":
        if not is_valid_engine(self.engine):
            self.engine = "auto"
        if self.connection_mode not in CONNECTION_MODES:
            self.connection_mode = "tun"
        if self.routing_mode not in ROUTING_MODES:
            self.routing_mode = "bypass"
        if self.close_behavior not in CLOSE_BEHAVIORS:
            self.close_behavior = "tray"
        if self.theme not in THEMES:
            self.theme = "light"
        if self.language not in LANGUAGES:
            self.language = "fa"
        if self.dns not in DNS_CHOICES:
            self.dns = "tunnel"
        if self.country not in COUNTRY_CODES:
            self.country = "auto"
        carrier = (self.carrier_profile.strip().lower()
                   if isinstance(self.carrier_profile, str) else "")
        self.carrier_profile = carrier if carrier in CARRIER_PROFILES \
            else "auto"
        mode = (self.gateway_mode.strip().lower()
                if isinstance(self.gateway_mode, str) else "")
        self.gateway_mode = mode if mode in GATEWAY_MODES else "explicit"
        try:
            self.gateway_port = int(self.gateway_port)
        except (TypeError, ValueError):
            self.gateway_port = GATEWAY_DEFAULT_PORT
        if isinstance(self.gateway_port, bool) or \
                not (1024 <= self.gateway_port <= 65535):
            self.gateway_port = GATEWAY_DEFAULT_PORT
        self.reconnect_on_internet = _as_bool(
            self.reconnect_on_internet, True)
        self.guide_enabled = _as_bool(self.guide_enabled, True)
        coach = self.coach_seen if isinstance(self.coach_seen, list) else []
        seen_coach: set[str] = set()
        cleaned_coach = []
        for item in coach:
            if isinstance(item, str) and item.strip() and \
                    item.strip() not in seen_coach:
                seen_coach.add(item.strip())
                cleaned_coach.append(item.strip())
        self.coach_seen = cleaned_coach[:200]
        try:
            self.proxy_port = int(self.proxy_port)
        except (TypeError, ValueError):
            self.proxy_port = 10808
        if not (1024 <= self.proxy_port <= 65535):
            self.proxy_port = 10808
        try:
            self.tun_mtu = int(self.tun_mtu)
        except (TypeError, ValueError):
            self.tun_mtu = 1400
        if not (1200 <= self.tun_mtu <= 1500):
            self.tun_mtu = 1400
        if self.tun_stack not in ("mixed", "gvisor", "system"):
            self.tun_stack = "mixed"
        for name in ("bypass_apps", "direct_domains", "direct_ips"):
            value = getattr(self, name)
            if not isinstance(value, list):
                value = []
            cleaned = []
            seen: set[str] = set()
            for item in value:
                if isinstance(item, str) and item.strip():
                    key = (item.strip().lower() if name == "bypass_apps"
                           else item.strip())
                    if key not in seen:
                        seen.add(key)
                        cleaned.append(item.strip())
            setattr(self, name, cleaned[:500])
        for name in ("kill_switch", "iran_direct", "gateway_lan", "country_lock",
                     "auto_connect", "start_with_windows",
                     "check_updates_on_start", "tun_filter_ipv6",
                     "tun_filter_webrtc", "tun_filter_quic", "first_run_done"):
            setattr(self, name, bool(getattr(self, name)))
        self.app_version = VERSION
        self.version_code = VERSION_CODE
        return self

    def to_dict(self) -> dict:
        return asdict(self.validate())

    @classmethod
    def from_dict(cls, data: object) -> "Settings":
        if not isinstance(data, dict):
            return cls()
        known = {f for f in cls.__dataclass_fields__}  # type: ignore[attr-defined]
        return cls(**{k: v for k, v in data.items() if k in known}).validate()


SECRET_KEY_HINTS = ("token", "password", "secret", "credential",
                    "api_key", "apikey", "private", "cookie", "auth")


def backup_checksum(settings: dict) -> str:
    canonical = json.dumps(settings, ensure_ascii=False, sort_keys=True,
                           separators=(",", ":"))
    return hashlib.sha256(canonical.encode("utf-8")).hexdigest()


_CHECKSUM_KEYS = frozenset({"payload_sha256", "settings_sha256",
                            "checksum", "sha256"})


def payload_checksum(payload: dict) -> str:
    """SHA-256 over the whole backup payload, checksum fields aside.

    Covers settings AND engine_settings (and platform/version), so
    tampering with any part of a new backup is detected on import.
    """
    body = {k: v for k, v in payload.items() if k not in _CHECKSUM_KEYS}
    return backup_checksum(body)


def contains_secret_keys(data: object) -> bool:
    """True if any key in a nested structure looks secret-bearing."""
    if isinstance(data, dict):
        return any(any(hint in str(k).lower() for hint in SECRET_KEY_HINTS)
                   or contains_secret_keys(v) for k, v in data.items())
    if isinstance(data, list):
        return any(contains_secret_keys(v) for v in data)
    return False


class SettingsStore:
    def __init__(self, file: Path | None = None):
        self.file = file or paths.settings_file()
        self.settings = self._load()

    def _load(self) -> Settings:
        try:
            raw = self.file.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError):
            return Settings()
        try:
            return Settings.from_dict(json.loads(raw))
        except (ValueError, TypeError):
            # Keep the corrupt file for diagnosis; start clean.
            try:
                backup = self.file.with_name(
                    f"settings.corrupt-{int(time.time())}.json")
                self.file.replace(backup)
            except OSError:
                pass
            return Settings()

    def save(self) -> Path:
        self.file.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.file.with_suffix(".json.tmp")
        payload = json.dumps(self.settings.to_dict(),
                             ensure_ascii=False, indent=2)
        # Flush + fsync before the atomic replace, so a selection the
        # UI reported as saved is really on disk after close/reopen
        # (3.2.7 split-tunnel persistence fix).
        with tmp.open("w", encoding="utf-8") as handle:
            handle.write(payload)
            handle.flush()
            os.fsync(handle.fileno())
        tmp.replace(self.file)
        return self.file

    def reload(self) -> Settings:
        """Fresh settings read back from disk (save verification)."""
        return SettingsStore(self.file).settings

    def _engine_stores(self, engine_stores=None) -> dict:
        """Engine stores for backup, keyed by engine.

        Accepts a ``{key: EngineStore}`` dict or an iterable of
        stores; by default the stores beside this settings file
        (``<data dir>/engines/<key>.json``), so a custom settings
        path (tests, portable) backs up its own engines, never the
        real profile's.
        """
        if engine_stores is None:
            root = self.file.parent / "engines"
            return {key: EngineStore(key, root / f"{key}.json")
                    for key in ENGINE_KEYS}
        if isinstance(engine_stores, dict):
            return {key: store for key, store in engine_stores.items()
                    if key in ENGINE_KEYS}
        return {store.key: store for store in engine_stores
                if getattr(store, "key", None) in ENGINE_KEYS}

    def export_backup(self, dest: Path, engine_stores=None) -> Path:
        """Export settings + every engine's settings — never secrets.

        ``Settings.to_dict`` carries known, validated fields only, and
        each engine's settings pass through
        ``stores.exportable_settings`` (advanced sanitize when present
        plus a local credential strip), so no token/password/config
        or subscription link can ride along. ``payload_sha256`` is a
        SHA-256 over the whole payload; ``settings_sha256`` is kept
        so older builds can still verify the settings section.
        """
        dest.parent.mkdir(parents=True, exist_ok=True)
        settings = self.settings.to_dict()
        stores = self._engine_stores(engine_stores)
        engine_settings = {
            key: (stores[key].exportable_settings() if key in stores
                  else exportable_settings(key, {}))
            for key in ENGINE_KEYS
        }
        payload = {
            "app": "TipFree",
            "platform": "windows",
            "version": VERSION,
            "version_code": VERSION_CODE,
            "exported_at": int(time.time()),
            "settings": settings,
            "engine_settings": engine_settings,
            "settings_sha256": backup_checksum(settings),
        }
        payload["payload_sha256"] = payload_checksum(payload)
        dest.write_text(json.dumps(payload, ensure_ascii=False, indent=2),
                        encoding="utf-8")
        return dest

    def import_backup(self, src: Path, engine_stores=None) -> Settings:
        if src.stat().st_size > 4 * 1024 * 1024:
            raise ValueError("backup file too large")
        data = json.loads(src.read_text(encoding="utf-8"))
        engine_settings = None
        if isinstance(data, dict) and isinstance(data.get("settings"), dict):
            if data.get("platform") not in (None, "windows"):
                raise ValueError("backup is not for TipFree Windows")
            if data.get("payload_sha256"):
                if data["payload_sha256"] != payload_checksum(data):
                    raise ValueError(
                        "backup checksum mismatch; not restored")
            elif data.get("settings_sha256"):
                # Old backup: checksum covered the settings section.
                if data["settings_sha256"] != \
                        backup_checksum(data["settings"]):
                    raise ValueError(
                        "backup checksum mismatch; not restored")
            if isinstance(data.get("engine_settings"), dict):
                engine_settings = data["engine_settings"]
            data = data["settings"]
        # from_dict drops unknown keys (incl. any secret-like field a
        # hand-edited backup might carry) and validates every value.
        self.settings = Settings.from_dict(data)
        self.save()
        if engine_settings:
            # Apply to the engine stores. Sanitized again on the way
            # in (a hand-edited backup cannot plant a credential or
            # subscription link), deep-merged over current local
            # values so absent fields — notably the local config
            # link — survive the restore. Old backups without an
            # engine_settings section leave the stores untouched.
            stores = self._engine_stores(engine_stores)
            for key in ENGINE_KEYS:
                section = engine_settings.get(key)
                if isinstance(section, dict) and key in stores:
                    stores[key].apply_settings(
                        sanitize_engine_settings(key, section))
        return self.settings
