"""TIP Panel engine (Windows parity with the Android TIP Panel engine).

Configs imported from a BPB-style panel subscription (VLESS / Trojan /
VMess / Shadowsocks / WireGuard-WARP URIs, the full Xray JSON the panel's
normal/fragment/warp/warp-pro subscriptions return, and sing-box JSON
basics) run through the bundled Xray core as a loopback SOCKS5 outbound,
exactly like the Android ``engine/panel`` package this mirrors. Inspired
by BPB-VPN (bia-pain-bache/BPB-VPN, GPL-3.0) — behavior only; this is
original Python.

Chassis: :class:`PanelCoordinator` plugs into the extra-engine contract
(``uac_desktop.extra.common.SocksEngineCoordinator``): Xray serves the
SOCKS port, real HTTPS traffic is verified *through* it, only then is the
Windows system proxy applied (transactional ``WindowsProxy``, restored on
disconnect), and an HTTP relay on the paired port forwards WinINET
``http=`` traffic through the same SOCKS port.

Privacy rules (Android parity, non-negotiable):

* subscription URLs carry the panel's secure path (a full-access key) and
  the Cloudflare token is a credential — neither is ever logged, and log
  lines carry only counts and the non-reversible source key (SHA-256
  prefix of the URL);
* the subscription URL is only ever displayed query-stripped
  (:attr:`PanelSubscription.display_url`);
* exported config text contains credentials — callers show the warning,
  this module never logs it;
* the CF token lives outside :class:`PanelState` (only ``has_cf_token``
  rides into UI state), is shown masked, and is sent only to
  ``api.cloudflare.com``.

BPB hooks: sanction-bypass / block-list / chain-proxy / fragment /
UDP-noise support is provided by the parallel ``uac_desktop.bpb`` module
when present. This module feature-detects it defensively (see
:func:`_bpb_hooks`) and works standalone without it. Preferred hook
contract for ``bpb.py`` (all optional, all may return ``None``/empty):

* ``sanction_routing_rules(inbound_tag="socks-in") -> list[dict]``
* ``block_routing_rules(inbound_tag="socks-in") -> list[dict]``
* ``sanction_dns_servers() -> list[dict]`` / ``block_dns_servers()``
* ``chain_outbound(proxy_tag="proxy") -> dict | None`` (an Xray outbound
  whose ``streamSettings.sockopt.dialerProxy`` is ``proxy_tag``)
* ``chain_routing_rules(inbound_tag="socks-in", proxy_tag="proxy")``
* ``fragment_finalmask() -> dict | None`` (the ``finalmask`` value)
* ``udp_noise_finalmask() -> dict | None``

Rules must reference outbound tags ``proxy`` / ``direct`` / ``block`` /
``dns-out`` or the chain outbound's tag; rules pointing anywhere else are
dropped (counted in the log) rather than breaking the whole config.
"""
from __future__ import annotations

import base64
import copy
import hashlib
import json
import os
import re
import subprocess
import threading
import time
import urllib.parse
from dataclasses import dataclass, field, replace
from pathlib import Path
from typing import Callable, Iterable, Sequence

import requests

from .paths import BIN, DATA_DIR

# --------------------------------------------------------------------------
# Extra-engine chassis (defensive import: extra.common pulls in engine.py,
# which is Windows-only via winreg; the parser/store below stay importable
# and testable off-Windows, where the coordinator refuses to start).
# --------------------------------------------------------------------------
try:  # pragma: no cover - exercised on Windows
    from .extra.common import (CoreProcess, EngineError,
                               SocksEngineCoordinator, StatusFn,
                               exit_info_through_socks, require_binary,
                               verify_through_socks)
    _CHASSIS_AVAILABLE = True
except Exception:  # pragma: no cover - off-Windows fallback
    _CHASSIS_AVAILABLE = False
    StatusFn = Callable[[str, str, str], None]  # type: ignore[assignment]

    class EngineError(RuntimeError):
        """Precise, user-facing engine failure (shown verbatim in the UI)."""

    def require_binary(name: str) -> Path:
        path = BIN / name
        if not path.is_file():
            raise EngineError(
                f"Core binary is not bundled: bin\\{name} is missing. "
                "Reinstall TipsTopNetwork or rebuild with install-engine.ps1.")
        return path

    class CoreProcess:  # minimal stand-in; see extra/common.py for the real one
        def __init__(self, argv, cwd=None, on_line=None):  # noqa: ANN001
            raise EngineError("TIP Panel requires the Windows chassis "
                              "(uac_desktop.extra.common).")

    class SocksEngineCoordinator:  # minimal stand-in, same shape
        engine_id = "extra"
        socks_port = 21808
        http_port = 21809

        def __init__(self, on_log=None):  # noqa: ANN001
            self._log = on_log or (lambda _text: None)
            self._proc = None
            self._relay = None
            self._lock = threading.Lock()
            self.connected = False
            self._cleanup_files: list[Path] = []

        def _launch(self, status):  # noqa: ANN001, ANN202
            raise NotImplementedError

        def _verify_timeout(self) -> float:
            return 30.0

        def start(self, status):  # noqa: ANN001, ANN202
            raise EngineError("TIP Panel requires the Windows chassis "
                              "(uac_desktop.extra.common).")

        def stop(self, status=None):  # noqa: ANN001, ANN202
            self.connected = False
            if status is not None:
                status("disconnected", "قطع شد", "Disconnected")

        def workdir(self, name: str) -> Path:
            folder = DATA_DIR / "extra" / name
            folder.mkdir(parents=True, exist_ok=True)
            return folder

    def verify_through_socks(socks_port: int, timeout: float = 8.0) -> bool:
        return False

    def exit_info_through_socks(socks_port: int, timeout: float = 8.0):  # noqa: ANN202
        return None


ENGINE_PANEL = "panel"
SOCKS_PORT = 21848   # extra-engine port family: tor 21808, geph 21828, panel 21848
HTTP_PORT = 21849
MAX_CONFIGS = 2_000
STALE_SECONDS = 6 * 60 * 60          # auto-refresh subscriptions older than 6h
MAX_PAYLOAD_BYTES = 8 * 1024 * 1024
FETCH_TIMEOUT = 20.0
FREE_DAILY_CAP = 100_000
MANUAL_SOURCE_KEY = "manual"
STORE_FILE = DATA_DIR / "panel-engine.json"
_CF_GRAPHQL_URL = "https://api.cloudflare.com/client/v4/graphql"

PROTOCOL_BADGES = {
    "vless": "VLESS",
    "trojan": "Trojan",
    "vmess": "VMess",
    "shadowsocks": "SS",
    "wireguard": "WARP",
}
SUPPORTED_PROTOCOLS = frozenset(PROTOCOL_BADGES)


def _sha256_hex(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def source_key(url: str) -> str:
    """Non-reversible key for a subscription URL (safe to store/log)."""
    return _sha256_hex(url.strip())[:16]


def config_id(key: str, material: str) -> str:
    return "panel:" + _sha256_hex(f"{key}|{material}")[:24]


# --------------------------------------------------------------------------
# Models (mirror Android PanelModels.kt)
# --------------------------------------------------------------------------

@dataclass(frozen=True)
class PanelConfig:
    """One imported config: a ready Xray outbound plus display metadata."""

    id: str
    name: str
    protocol: str                      # vless/trojan/vmess/shadowsocks/wireguard
    outbound: dict                     # Xray outbound (tag rewritten to "proxy")
    raw_uri: str = ""                  # original URI ("" for JSON imports)
    server_host: str = ""
    server_port: int = 0
    source_key: str = ""               # hash of subscription URL, or "manual"
    # Companion outbounds the main outbound dials through (panel chain
    # configs: chain outbound -> dialerProxy -> panel proxy). Kept verbatim
    # apart from tag collision fixes; emitted next to the main outbound.
    extra_outbounds: tuple = ()

    @property
    def badge(self) -> str:
        return PROTOCOL_BADGES.get(self.protocol, self.protocol.upper())

    @property
    def is_manual(self) -> bool:
        return self.source_key == MANUAL_SOURCE_KEY

    @property
    def endpoint_label(self) -> str:
        if not self.server_host:
            return self.badge
        if self.server_port > 0:
            return f"{self.server_host}:{self.server_port}"
        return self.server_host

    def export_text(self) -> str:
        """URI when there is one, else the outbound JSON. Contains secrets."""
        if self.raw_uri:
            return self.raw_uri
        return json.dumps(self.outbound, ensure_ascii=False, separators=(",", ":"))

    def to_dict(self) -> dict:
        return {
            "id": self.id, "name": self.name, "protocol": self.protocol,
            "rawUri": self.raw_uri, "outbound": self.outbound,
            "host": self.server_host, "port": self.server_port,
            "source": self.source_key,
            "extra": list(self.extra_outbounds),
        }

    @classmethod
    def from_dict(cls, raw: object) -> "PanelConfig | None":
        if not isinstance(raw, dict):
            return None
        protocol = str(raw.get("protocol", "")).strip().lower()
        outbound = raw.get("outbound")
        if protocol not in SUPPORTED_PROTOCOLS or not isinstance(outbound, dict):
            return None
        if not str(raw.get("id", "")).strip():
            return None
        extra = raw.get("extra")
        return cls(
            id=str(raw["id"]), name=str(raw.get("name", ""))[:80],
            protocol=protocol, outbound=outbound,
            raw_uri=str(raw.get("rawUri", "") or ""),
            server_host=str(raw.get("host", "") or ""),
            server_port=int(raw.get("port", 0) or 0),
            source_key=str(raw.get("source", "") or ""),
            extra_outbounds=tuple(o for o in extra if isinstance(o, dict))
            if isinstance(extra, list) else (),
        )


@dataclass(frozen=True)
class PanelSubscription:
    url: str
    last_fetched_at: float = 0.0       # epoch seconds
    last_error: str = ""
    config_count: int = 0

    @property
    def is_plain_http(self) -> bool:
        return self.url.strip().lower().startswith("http://")

    @property
    def display_url(self) -> str:
        """Query-stripped display form — safe for UI and logs."""
        clean = self.url.strip()
        cut = min((i for i in (clean.find("?"), clean.find("#")) if i > 0),
                  default=-1)
        # Also strip any userinfo password from the authority.
        try:
            parts = urllib.parse.urlsplit(clean)
            if parts.password:
                host = parts.hostname or ""
                if ":" in host and not host.startswith("["):
                    host = f"[{host}]"
                netloc = host + (f":{parts.port}" if parts.port else "")
                clean = urllib.parse.urlunsplit(
                    (parts.scheme, netloc, parts.path, "", ""))
                return clean + "…"
        except ValueError:
            pass
        return clean[:cut] + "…" if cut > 0 else clean

    @property
    def key(self) -> str:
        return source_key(self.url)

    def to_dict(self) -> dict:
        return {"url": self.url, "fetchedAt": self.last_fetched_at,
                "error": self.last_error, "count": self.config_count}

    @classmethod
    def from_dict(cls, raw: object) -> "PanelSubscription | None":
        if not isinstance(raw, dict) or not str(raw.get("url", "")).strip():
            return None
        return cls(url=str(raw["url"]).strip(),
                   last_fetched_at=float(raw.get("fetchedAt", 0) or 0),
                   last_error=str(raw.get("error", "") or ""),
                   config_count=int(raw.get("count", 0) or 0))


@dataclass(frozen=True)
class PanelUsage:
    total_requests_24h: int = 0
    worker_requests_24h: int = 0
    fetched_at: float = 0.0

    @property
    def fraction_of_cap(self) -> float:
        return min(1.0, max(0.0, self.total_requests_24h / FREE_DAILY_CAP))

    def to_dict(self) -> dict:
        return {"total": self.total_requests_24h,
                "worker": self.worker_requests_24h, "at": self.fetched_at}

    @classmethod
    def from_dict(cls, raw: object) -> "PanelUsage | None":
        if not isinstance(raw, dict):
            return None
        return cls(int(raw.get("total", 0) or 0), int(raw.get("worker", 0) or 0),
                   float(raw.get("at", 0) or 0))


@dataclass(frozen=True)
class PanelState:
    subscriptions: tuple = ()          # tuple[PanelSubscription, ...]
    configs: tuple = ()                # tuple[PanelConfig, ...]
    selected_id: str = ""
    refreshing: bool = False
    refresh_error: str = ""
    cf_account_id: str = ""
    cf_worker_name: str = ""
    has_cf_token: bool = False         # token itself never enters state
    usage: PanelUsage | None = None
    usage_error: str = ""
    usage_loading: bool = False

    @property
    def selected_config(self) -> PanelConfig | None:
        for config in self.configs:
            if config.id == self.selected_id:
                return config
        return self.configs[0] if self.configs else None

    @property
    def manual_configs(self) -> tuple:
        return tuple(c for c in self.configs if c.is_manual)


# --------------------------------------------------------------------------
# Store (mirror Android PanelStore.kt; own JSON file next to the other
# extra-engine settings so built-in Storage migrations never see it)
# --------------------------------------------------------------------------

class PanelStore:
    """Thread-safe persistence for subscriptions, configs and usage creds.

    The CF token is kept out of :class:`PanelState` so it can never ride
    into UI/logs; it is read back only via :meth:`cf_token` for the
    Cloudflare GraphQL call.
    """

    def __init__(self, path: Path = STORE_FILE) -> None:
        self._path = Path(path)
        self._lock = threading.RLock()
        self._cf_token = ""
        self._state = self._load()

    # -- state access -------------------------------------------------------
    def snapshot(self) -> PanelState:
        with self._lock:
            return self._state

    def update(self, transform: Callable[[PanelState], PanelState]) -> PanelState:
        with self._lock:
            self._state = transform(self._state)
            self._persist_locked()
            return self._state

    def cf_token(self) -> str:
        with self._lock:
            return self._cf_token

    def save_cf_token(self, token: str) -> None:
        with self._lock:
            self._cf_token = (token or "").strip()
            self._state = replace(self._state,
                                  has_cf_token=bool(self._cf_token))
            self._persist_locked()

    def is_configured(self) -> bool:
        return self.snapshot().selected_config is not None

    # -- persistence --------------------------------------------------------
    def _load(self) -> PanelState:
        try:
            raw = json.loads(self._path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            raw = {}
        if not isinstance(raw, dict):
            raw = {}
        self._cf_token = str(raw.get("cf_token", "") or "").strip()
        subs = tuple(s for s in (PanelSubscription.from_dict(item)
                                 for item in raw.get("subscriptions", [])
                                 if isinstance(item, dict)) if s)
        configs = tuple(c for c in (PanelConfig.from_dict(item)
                                    for item in raw.get("configs", [])
                                    if isinstance(item, dict)) if c)
        return PanelState(
            subscriptions=subs,
            configs=configs[:MAX_CONFIGS],
            selected_id=str(raw.get("selected_id", "") or ""),
            cf_account_id=str(raw.get("cf_account_id", "") or ""),
            cf_worker_name=str(raw.get("cf_worker_name", "") or ""),
            has_cf_token=bool(self._cf_token),
            usage=PanelUsage.from_dict(raw.get("usage")),
        )

    def _persist_locked(self) -> None:
        state = self._state
        payload = {
            "subscriptions": [s.to_dict() for s in state.subscriptions],
            "configs": [c.to_dict() for c in state.configs[:MAX_CONFIGS]],
            "selected_id": state.selected_id,
            "cf_account_id": state.cf_account_id,
            "cf_worker_name": state.cf_worker_name,
            "cf_token": self._cf_token,
            "usage": state.usage.to_dict() if state.usage else None,
        }
        try:
            self._path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self._path.with_suffix(".tmp")
            tmp.write_text(json.dumps(payload, ensure_ascii=False, indent=1),
                           encoding="utf-8")
            try:
                os.chmod(tmp, 0o600)  # best effort; Windows ACLs govern there
            except OSError:
                pass
            tmp.replace(self._path)
        except OSError:
            pass


_STORE: PanelStore | None = None
_STORE_LOCK = threading.Lock()


def get_store() -> PanelStore:
    """Process-wide store singleton (lazy: no import-time file I/O)."""
    global _STORE
    with _STORE_LOCK:
        if _STORE is None:
            _STORE = PanelStore()
        return _STORE


def is_configured(store: PanelStore | None = None) -> bool:
    """True when a panel config is imported and selectable (Home routing)."""
    return (store or get_store()).is_configured()


# --------------------------------------------------------------------------
# Subscription / paste parser (mirror Android PanelSubscriptionParser.kt)
# --------------------------------------------------------------------------

@dataclass(frozen=True)
class PanelParseResult:
    configs: tuple = ()                # tuple[PanelConfig, ...]
    invalid_count: int = 0
    truncated_count: int = 0           # dropped by the MAX_CONFIGS cap


_URI_RE = re.compile(
    r"(?:vless|trojan|vmess|ss|wireguard|wg)://[^\s<>\"']+", re.IGNORECASE)
_B64_CHARS = re.compile(r"^[A-Za-z0-9+/=_-]+$")


def _b64_decode(text: str) -> bytes | None:
    """Standard/urlsafe Base64, padded or not; None when undecodable."""
    clean = re.sub(r"\s+", "", text or "")
    if not clean or not _B64_CHARS.match(clean):
        return None
    clean = clean.replace("-", "+").replace("_", "/")
    clean += "=" * (-len(clean) % 4)
    try:
        return base64.b64decode(clean, validate=True)
    except (ValueError, base64.binascii.Error):
        return None


def _b64_decode_text(text: str) -> str | None:
    raw = _b64_decode(text)
    if raw is None:
        return None
    try:
        return raw.decode("utf-8")
    except UnicodeDecodeError:
        return None


def _payload_candidates(raw: str) -> list[str]:
    """Raw text plus its whole-payload Base64 decoding, when it is text."""
    out = [raw]
    collapsed = re.sub(r"\s+", "", raw)
    if "://" not in raw and len(collapsed) >= 24:
        decoded = _b64_decode_text(collapsed)
        if decoded and ("://" in decoded
                        or decoded.lstrip().startswith(("{", "["))
                        or "[interface]" in decoded.lower()):
            out.append(decoded)
    return out


def parse_payload(raw: str, key: str) -> PanelParseResult:
    """Parse a subscription payload / pasted text into configs.

    Accepts raw newline URI lists, whole-payload Base64 (the panel's
    ``sub/raw``), full Xray JSON (``sub/normal|fragment|warp|warp-pro``),
    sing-box JSON basics, and WireGuard ``.conf`` text. Deduplicated by
    config id and capped at :data:`MAX_CONFIGS`.
    """
    if not raw or not raw.strip():
        return PanelParseResult()
    configs: dict[str, PanelConfig] = {}
    invalid = 0

    def add(config: PanelConfig | None) -> None:
        nonlocal invalid
        if config is None:
            invalid += 1
        else:
            configs.setdefault(config.id, config)

    for payload in _payload_candidates(raw):
        trimmed = payload.strip()
        if "[interface]" in trimmed.lower():
            for config in _parse_wireguard_conf(trimmed, key):
                add(config)
            continue
        if trimmed.startswith(("{", "[")):
            parsed, bad = _parse_json_payload(trimmed, key)
            for config in parsed:
                add(config)
            invalid += bad
            continue
        for match in _URI_RE.finditer(payload):
            uri = match.group(0).rstrip(",;)]}")
            scheme = uri.split("://", 1)[0].lower()
            if scheme in ("vless", "trojan"):
                add(_parse_vless_trojan(uri, key))
            elif scheme == "vmess":
                add(_parse_vmess(uri, key))
            elif scheme == "ss":
                add(_parse_shadowsocks(uri, key))
            else:  # wireguard / wg
                add(_parse_wireguard_uri(uri, key))
    values = list(configs.values())
    return PanelParseResult(
        configs=tuple(values[:MAX_CONFIGS]),
        invalid_count=invalid,
        truncated_count=max(0, len(values) - MAX_CONFIGS),
    )


def _query_map(query: str) -> dict:
    """First non-empty value per lower-cased key (Android parseQuery)."""
    out: dict[str, str] = {}
    for name, value in urllib.parse.parse_qsl(query or "",
                                              keep_blank_values=True):
        key = name.strip().lower()
        if key and not out.get(key):
            out[key] = value
    return out


def _first(query: dict, *names: str) -> str:
    for name in names:
        value = query.get(name.lower(), "")
        if value:
            return value
    return ""


def _truthy(value: str) -> bool:
    return value.strip().lower() in ("1", "true", "yes", "on")


def _split_host_port(value: str) -> tuple[str, int] | None:
    clean = (value or "").strip()
    if not clean:
        return None
    if clean.startswith("["):
        close = clean.find("]")
        if close < 0:
            return None
        host, rest = clean[1:close], clean[close + 1:].lstrip(":")
        port_text = rest
    else:
        host, sep, port_text = clean.rpartition(":")
        if not sep:
            return None
    try:
        port = int(port_text)
    except ValueError:
        return None
    if host and 1 <= port <= 65535:
        return host, port
    return None


def _endpoint_text(host: str, port: int) -> str:
    return f"[{host}]:{port}" if ":" in host and not host.startswith("[") \
        else f"{host}:{port}"


# -- stream settings shared by vless/trojan/vmess --------------------------

def _stream_settings(*, network: str, security: str, sni: str, host_header: str,
                     path: str, fingerprint: str = "", alpn: Sequence = (),
                     allow_insecure: bool = False, ech: str = "",
                     pinned: str = "", verify_name: str = "",
                     reality_public_key: str = "", reality_short_id: str = "",
                     reality_spider_x: str = "", service_name: str = "",
                     authority: str = "", mode: str = "", extra: str = "",
                     header_type: str = "", finalmask: str = "") -> dict:
    """Xray streamSettings, same shape engine.build_xray_config proves."""
    network = (network or "tcp").strip().lower()
    if network == "tcp":
        network = "raw"          # engine.py normalization (tcp == raw alias)
    elif network == "http":      # sing-box HTTP/2 transport
        network = "xhttp"
    security = (security or "none").strip().lower()
    if security not in ("tls", "reality", "none"):
        security = "tls" if security else "none"
    stream: dict = {"network": network, "security": security}
    if security == "reality":
        reality = {"serverName": sni,
                   "fingerprint": fingerprint or "chrome",
                   "publicKey": reality_public_key,
                   "shortId": reality_short_id}
        if reality_spider_x:
            reality["spiderX"] = reality_spider_x
        stream["realitySettings"] = reality
    elif security == "tls":
        tls: dict = {"allowInsecure": bool(allow_insecure)}
        if sni:
            tls["serverName"] = sni
        if alpn:
            tls["alpn"] = list(alpn)
        if fingerprint:
            tls["fingerprint"] = fingerprint
        if ech:
            tls["echConfigList"] = ech
        if pinned:
            tls["pinnedPeerCertSha256"] = pinned
        if verify_name:
            tls["verifyPeerCertByName"] = verify_name
        stream["tlsSettings"] = tls
    path = path or "/"
    if not path.startswith("/"):
        path = "/" + path
    if network == "ws":
        ws: dict = {"path": path}
        if host_header:
            ws["host"] = host_header
            ws["headers"] = {"Host": host_header}
        stream["wsSettings"] = ws
    elif network == "httpupgrade":
        upgrade: dict = {"path": path}
        if host_header:
            upgrade["host"] = host_header
        stream["httpupgradeSettings"] = upgrade
    elif network == "grpc":
        grpc: dict = {"serviceName": service_name}
        if authority:
            grpc["authority"] = authority
        stream["grpcSettings"] = grpc
    elif network == "xhttp":
        xhttp: dict = {"path": path, "mode": mode or "auto"}
        if host_header:
            xhttp["host"] = host_header
        if extra:
            try:
                parsed_extra = json.loads(extra)
            except ValueError:
                parsed_extra = None
            if isinstance(parsed_extra, dict):
                xhttp["extra"] = parsed_extra
        stream["xhttpSettings"] = xhttp
    elif network == "raw" and header_type == "http":
        stream["rawSettings"] = {"header": _http_obfs_header(
            host_header or sni, path)}
    if finalmask:
        try:
            mask = json.loads(finalmask)
        except ValueError:
            mask = None
        if isinstance(mask, dict):
            stream["finalmask"] = mask
    stream["sockopt"] = {"domainStrategy": "UseIP", "tcpNoDelay": True}
    return stream


def _http_obfs_header(host: str, path: str) -> dict:
    # Mirrors Android PanelOutboundBuilder.httpObfsHeader.
    return {
        "type": "http",
        "request": {
            "version": "1.1", "method": "GET", "path": [path or "/"],
            "headers": {
                "Host": [host],
                "User-Agent": ["Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                               "AppleWebKit/537.36 (KHTML, like Gecko) "
                               "Chrome/120.0.0.0 Safari/537.36"],
                "Accept-Encoding": ["gzip, deflate"],
                "Connection": ["keep-alive"],
                "Pragma": ["no-cache"],
            },
        },
    }


def _alpn_list(value: str) -> list:
    return [part.strip() for part in (value or "").split(",") if part.strip()]


# -- URI configs -------------------------------------------------------------

def _parse_vless_trojan(uri: str, key: str) -> PanelConfig | None:
    try:
        parts = urllib.parse.urlsplit(uri)
        protocol = parts.scheme.lower()
        host = (parts.hostname or "").strip()
        port = parts.port or 443
        credential = urllib.parse.unquote(parts.username or "")
        if not host or not credential or not (1 <= port <= 65535):
            return None
        query = _query_map(parts.query)
        sni = _first(query, "sni", "servername", "host", "authority") or host
        host_header = _first(query, "host", "authority") or sni
        network = _first(query, "type", "network") or (
            "raw" if _first(query, "security").lower() == "reality" else "ws")
        security = _first(query, "security") or "tls"
        stream = _stream_settings(
            network=network, security=security, sni=sni,
            host_header=host_header, path=_first(query, "path") or "/",
            fingerprint=_first(query, "fp", "fingerprint"),
            alpn=_alpn_list(_first(query, "alpn")),
            allow_insecure=_truthy(_first(query, "allowInsecure", "insecure")),
            ech=_first(query, "ech", "echcl", "echConfigList"),
            pinned=_first(query, "pinnedPeerCertSha256", "pcs"),
            verify_name=_first(query, "verifyPeerCertByName", "vcn"),
            reality_public_key=_first(query, "pbk", "publicKey"),
            reality_short_id=_first(query, "sid", "shortId"),
            reality_spider_x=_first(query, "spx", "spiderX"),
            service_name=_first(query, "serviceName"),
            authority=_first(query, "authority"),
            mode=_first(query, "mode"), extra=_first(query, "extra"),
            header_type=_first(query, "headerType"),
            finalmask=_first(query, "fm", "finalmask"),
        )
        if protocol == "trojan":
            settings: dict = {"servers": [{"address": host, "port": port,
                                           "password": credential}]}
        else:
            user: dict = {"id": credential,
                          "encryption": _first(query, "encryption") or "none"}
            flow = _first(query, "flow")
            if flow:
                user["flow"] = flow
            settings = {"vnext": [{"address": host, "port": port,
                                   "users": [user]}]}
            packet = _first(query, "packetEncoding")
            if packet:
                settings["packetEncoding"] = packet
        outbound = {"tag": "proxy", "protocol": protocol,
                    "settings": settings, "streamSettings": stream}
        name = urllib.parse.unquote(parts.fragment or "").strip()
        return PanelConfig(
            id=config_id(key, uri), protocol=protocol, outbound=outbound,
            name=(name or f"{PROTOCOL_BADGES[protocol]} · {host}")[:80],
            raw_uri=uri, server_host=host, server_port=port, source_key=key)
    except (ValueError, TypeError):
        return None


def _parse_vmess(uri: str, key: str) -> PanelConfig | None:
    body = uri.split("://", 1)[1] if "://" in uri else ""
    fragment = ""
    if "#" in body:
        body, fragment = body.split("#", 1)
    decoded = _b64_decode_text(body.strip())
    if decoded and decoded.lstrip().startswith("{"):
        return _vmess_from_json(uri, decoded, key)
    # Query-style vmess://uuid@host:port?... (some panels emit this).
    try:
        parts = urllib.parse.urlsplit(uri)
        host = (parts.hostname or "").strip()
        port = parts.port or 443
        credential = urllib.parse.unquote(parts.username or "")
        if not host or not credential or not (1 <= port <= 65535):
            return None
        query = _query_map(parts.query)
        sni = _first(query, "sni", "servername", "host") or host
        outbound = _vmess_outbound(
            host=host, port=port, credential=credential,
            alter_id=_int_or(_first(query, "aid", "alterId"), 0),
            cipher=_first(query, "scy", "cipher", "encryption") or "auto",
            network=_first(query, "type", "network") or "ws",
            security=_first(query, "security", "tls") or "tls",
            sni=sni, host_header=_first(query, "host") or sni,
            path=_first(query, "path") or "/",
            fingerprint=_first(query, "fp", "fingerprint"),
            alpn=_alpn_list(_first(query, "alpn")),
            header_type=_first(query, "headerType"))
        name = urllib.parse.unquote(fragment or parts.fragment or "").strip()
        return PanelConfig(
            id=config_id(key, uri), protocol="vmess", outbound=outbound,
            name=(name or f"VMess · {host}")[:80], raw_uri=uri,
            server_host=host, server_port=port, source_key=key)
    except (ValueError, TypeError):
        return None


def _vmess_from_json(uri: str, text: str, key: str) -> PanelConfig | None:
    try:
        data = json.loads(text)
    except ValueError:
        return None
    if not isinstance(data, dict):
        return None
    host = str(data.get("add", "") or "").strip()
    port = _int_or(str(data.get("port", "") or ""), 443)
    credential = str(data.get("id", "") or "").strip()
    if not host or not credential or not (1 <= port <= 65535):
        return None
    tls = str(data.get("tls", "") or "").strip().lower()
    sni = str(data.get("sni", "") or "").strip() \
        or str(data.get("host", "") or "").strip() or host
    outbound = _vmess_outbound(
        host=host, port=port, credential=credential,
        alter_id=_int_or(str(data.get("aid", "") or ""), 0),
        cipher=str(data.get("scy", "") or "").strip() or "auto",
        network=str(data.get("net", "") or "").strip() or "ws",
        security="tls" if tls in ("tls", "reality") else "none",
        sni=sni,
        host_header=str(data.get("host", "") or "").strip() or sni,
        path=str(data.get("path", "") or "").strip() or "/",
        fingerprint=str(data.get("fp", "") or "").strip(),
        alpn=_alpn_list(str(data.get("alpn", "") or "")),
        header_type=str(data.get("type", "") or "").strip())
    name = str(data.get("ps", "") or "").strip()
    return PanelConfig(
        id=config_id(key, uri), protocol="vmess", outbound=outbound,
        name=(name or f"VMess · {host}")[:80], raw_uri=uri,
        server_host=host, server_port=port, source_key=key)


def _vmess_outbound(*, host, port, credential, alter_id, cipher, network,
                    security, sni, host_header, path, fingerprint, alpn,
                    header_type) -> dict:
    settings = {"vnext": [{"address": host, "port": port, "users": [
        {"id": credential, "alterId": max(0, alter_id),
         "security": cipher or "auto"}]}]}
    return {"tag": "proxy", "protocol": "vmess", "settings": settings,
            "streamSettings": _stream_settings(
                network=network, security=security, sni=sni,
                host_header=host_header, path=path, fingerprint=fingerprint,
                alpn=alpn, header_type=header_type)}


def _int_or(value: str, default: int) -> int:
    try:
        return int(str(value).strip())
    except (TypeError, ValueError):
        return default


def _parse_shadowsocks(uri: str, key: str) -> PanelConfig | None:
    try:
        name = ""
        body = uri.split("://", 1)[1]
        if "#" in body:
            body, fragment = body.split("#", 1)
            name = urllib.parse.unquote(fragment).strip()
        query = body.split("?", 1)[1] if "?" in body else ""
        if "plugin" in query.lower():
            return None            # ss plugins unsupported (Android parity)
        authority = body.split("?", 1)[0]
        if "@" not in authority:   # legacy: whole authority is Base64
            decoded = _b64_decode_text(authority)
            if not decoded:
                return None
            authority = decoded
        userinfo, _, host_port = authority.rpartition("@")
        if ":" in userinfo:
            credentials = urllib.parse.unquote(userinfo)
        else:
            credentials = _b64_decode_text(userinfo) or ""
        method, sep, password = credentials.partition(":")
        method, password = method.strip(), password
        endpoint = _split_host_port(urllib.parse.unquote(host_port))
        if not sep or not method or not password or endpoint is None:
            return None
        host, port = endpoint
        outbound = {"tag": "proxy", "protocol": "shadowsocks",
                    "settings": {"servers": [
                        {"address": host, "port": port, "method": method,
                         "password": password, "network": "tcp,udp"}]}}
        return PanelConfig(
            id=config_id(key, uri), protocol="shadowsocks", outbound=outbound,
            name=(name or f"SS · {host}")[:80], raw_uri=uri,
            server_host=host, server_port=port, source_key=key)
    except (ValueError, TypeError):
        return None


# -- WireGuard / WARP ---------------------------------------------------------

def wireguard_outbound(*, private_key: str, addresses: Sequence,
                       mtu: int, endpoint: str, public_key: str,
                       preshared_key: str = "", keep_alive: int = 25,
                       reserved: Sequence = ()) -> dict:
    """Xray WireGuard outbound, same shape the BPB panel emits for WARP
    (address incl. WARP IPv6, mtu 1280, reserved bytes, secretKey)."""
    peer: dict = {"endpoint": endpoint, "publicKey": public_key,
                  "keepAlive": max(0, min(65535, int(keep_alive)))}
    if preshared_key:
        peer["preSharedKey"] = preshared_key
    settings: dict = {
        "address": list(addresses) or ["172.16.0.2/32"],
        "mtu": max(576, min(1500, int(mtu or 1280))),
        "peers": [peer],
        "secretKey": private_key,
    }
    clean_reserved = [int(b) for b in reserved if 0 <= int(b) <= 255]
    if clean_reserved:
        settings["reserved"] = clean_reserved
    return {"tag": "proxy", "protocol": "wireguard", "settings": settings}


def _parse_reserved(raw: object) -> list:
    """``1,2,3`` decimal bytes, or a Base64 WARP client_id (3 bytes)."""
    if isinstance(raw, (list, tuple)):
        values = []
        for item in raw:
            try:
                values.append(int(item))
            except (TypeError, ValueError):
                return []
        return values if all(0 <= v <= 255 for v in values) else []
    value = str(raw or "").strip()
    if not value:
        return []
    parts = [part.strip() for part in value.split(",")]
    if all(part.isdigit() and 0 <= int(part) <= 255 for part in parts):
        return [int(part) for part in parts]
    decoded = _b64_decode(value)
    return list(decoded) if decoded else []


def _parse_wireguard_uri(uri: str, key: str) -> PanelConfig | None:
    try:
        parts = urllib.parse.urlsplit(uri)
        private_key = urllib.parse.unquote(parts.username or "").strip()
        host = (parts.hostname or "").strip()
        port = parts.port or 2408
        query = _query_map(parts.query)
        public_key = _first(query, "publickey", "peerpublickey").strip()
        if not private_key or not host or not public_key \
                or not (1 <= port <= 65535):
            return None
        addresses = [a.strip() for a in _first(
            query, "address", "addresses", "localaddress").split(",")
            if a.strip()] or ["172.16.0.2/32"]
        outbound = wireguard_outbound(
            private_key=private_key, addresses=addresses,
            mtu=_int_or(_first(query, "mtu"), 1280),
            endpoint=_endpoint_text(host, port), public_key=public_key,
            preshared_key=_first(query, "presharedkey").strip(),
            keep_alive=_int_or(
                _first(query, "keepalive", "persistentkeepalive"), 25),
            reserved=_parse_reserved(_first(query, "reserved")))
        name = urllib.parse.unquote(parts.fragment or "").strip()
        return PanelConfig(
            id=config_id(key, uri), protocol="wireguard", outbound=outbound,
            name=(name or f"WARP · {host}")[:80], raw_uri=uri,
            server_host=host, server_port=port, source_key=key)
    except (ValueError, TypeError):
        return None


def _parse_wireguard_conf(text: str, key: str) -> list:
    """WireGuard ``.conf`` text; one config per [Interface] block,
    every [Peer] block becomes a peer of that config's outbound."""
    blocks = re.split(r"(?i)(?=\[Interface\])", text)
    configs: list[PanelConfig] = []
    for block in blocks:
        if "[interface]" not in block.lower():
            continue
        interface: dict[str, str] = {}
        peers: list[dict[str, str]] = []
        section: dict | None = None
        for line in block.splitlines():
            clean = line.split("#", 1)[0].strip()
            if not clean:
                continue
            if clean.startswith("["):
                lowered = clean.lower()
                if lowered.startswith("[peer]"):
                    section = {}
                    peers.append(section)
                elif lowered.startswith("[interface]"):
                    section = interface
                else:
                    section = None
                continue
            if section is not None and "=" in clean:
                name, _, value = clean.partition("=")
                section[name.strip().lower()] = value.strip()
        private_key = interface.get("privatekey", "")
        if not private_key or not peers:
            continue
        addresses = [a.strip() for a in interface.get("address", "").split(",")
                     if a.strip()] or ["172.16.0.2/32"]
        peer_dicts = []
        first_endpoint: tuple[str, int] | None = None
        for peer in peers:
            public_key = peer.get("publickey", "")
            endpoint = peer.get("endpoint", "")
            parsed_endpoint = _split_host_port(endpoint)
            if not public_key or parsed_endpoint is None:
                peer_dicts = []
                break
            if first_endpoint is None:
                first_endpoint = parsed_endpoint
            peer_dicts.append((peer, endpoint))
        if not peer_dicts or first_endpoint is None:
            continue
        outbound = wireguard_outbound(
            private_key=private_key, addresses=addresses,
            mtu=_int_or(interface.get("mtu", ""), 1280),
            endpoint=peer_dicts[0][1],
            public_key=peer_dicts[0][0].get("publickey", ""),
            preshared_key=peer_dicts[0][0].get("presharedkey", ""),
            keep_alive=_int_or(peer_dicts[0][0].get("persistentkeepalive", ""), 25),
            reserved=_parse_reserved(
                peer_dicts[0][0].get("reserved")
                or interface.get("reserved", "")))
        for peer, endpoint in peer_dicts[1:]:
            extra_peer: dict = {
                "endpoint": endpoint,
                "publicKey": peer.get("publickey", ""),
                "keepAlive": max(0, min(65535, _int_or(
                    peer.get("persistentkeepalive", ""), 25))),
            }
            if peer.get("presharedkey"):
                extra_peer["preSharedKey"] = peer["presharedkey"]
            outbound["settings"]["peers"].append(extra_peer)
        host, port = first_endpoint
        material = json.dumps(outbound, sort_keys=True)
        configs.append(PanelConfig(
            id=config_id(key, material), protocol="wireguard",
            outbound=outbound, name=f"WARP · {host}"[:80],
            server_host=host, server_port=port, source_key=key))
    return configs


# -- Full Xray / sing-box JSON (panel normal/fragment/warp/warp-pro subs) ----

def _outbound_protocol(outbound: dict) -> str:
    return str(outbound.get("protocol") or outbound.get("type") or "") \
        .strip().lower()


def _dialer_proxy(outbound: dict) -> str:
    stream = outbound.get("streamSettings")
    if isinstance(stream, dict):
        sockopt = stream.get("sockopt")
        if isinstance(sockopt, dict):
            return str(sockopt.get("dialerProxy") or "").strip()
    return str(outbound.get("detour") or "").strip()   # sing-box spelling


def _parse_json_payload(text: str, key: str) -> tuple[list, int]:
    try:
        root = json.loads(text)
    except ValueError:
        return [], 1
    roots = root if isinstance(root, list) else [root]
    configs: list[PanelConfig] = []
    invalid = 0
    for item in roots:
        if isinstance(item, str):
            parsed = parse_payload(item, key)
            configs.extend(parsed.configs)
            invalid += parsed.invalid_count
            continue
        if not isinstance(item, dict):
            invalid += 1
            continue
        nested = item.get("configs")
        if isinstance(nested, list) and "outbounds" not in item:
            sub_configs, sub_invalid = _parse_json_payload(
                json.dumps(nested), key)
            configs.extend(sub_configs)
            invalid += sub_invalid
            continue
        remarks = str(item.get("remarks") or item.get("ps")
                      or item.get("name") or "").strip()
        outbounds = item.get("outbounds")
        endpoints = item.get("endpoints")   # sing-box WireGuard endpoints
        if not isinstance(outbounds, list) and not isinstance(endpoints, list):
            config = _from_json_outbound(item, remarks, key)
            if config is None:
                invalid += 1
            else:
                configs.append(config)
            continue
        pool: list[dict] = []
        for source in (outbounds, endpoints):
            if isinstance(source, list):
                pool.extend(o for o in source if isinstance(o, dict))
        by_tag = {str(o.get("tag") or "").strip(): o for o in pool
                  if str(o.get("tag") or "").strip()}
        candidates = [o for o in pool
                      if _outbound_protocol(o) in SUPPORTED_PROTOCOLS]
        for outbound in candidates:
            tag = str(outbound.get("tag") or "").strip()
            name = remarks
            if remarks and len(candidates) > 1 and tag and tag != "proxy":
                name = f"{remarks} · {tag}"
            elif not name:
                name = tag
            dialer = _dialer_proxy(outbound)
            target = by_tag.get(dialer) if dialer else None
            if dialer and target is not None \
                    and _outbound_protocol(target) in SUPPORTED_PROTOCOLS:
                # Panel chain config: chain outbound dials through the
                # panel proxy. Import as ONE config keeping both, instead
                # of dropping the chain (Android drops it; Windows keeps
                # the pair so warp-pro/chain subs work as issued).
                config = _from_json_outbound(
                    outbound, name, key, companion=target)
            elif dialer:
                # Chained through an outbound we are not importing; alone
                # it cannot connect, so skip it (Android parity).
                config = None
            else:
                config = _from_json_outbound(outbound, name, key)
            if config is None:
                invalid += 1
            else:
                configs.append(config)
    return configs, invalid


def _normalized_outbound(outbound: dict, protocol: str) -> dict | None:
    """Xray outbound dict (deep-copied, retagged ``proxy``), translating
    the sing-box shape (type/server/server_port/…) when needed."""
    if "type" in outbound and "protocol" not in outbound:
        return _singbox_to_xray(outbound, protocol)
    normalized = copy.deepcopy(outbound)
    normalized["tag"] = "proxy"
    normalized["protocol"] = protocol
    return normalized


def _from_json_outbound(outbound: dict, name: str, key: str,
                        companion: dict | None = None) -> PanelConfig | None:
    protocol = _outbound_protocol(outbound)
    if protocol not in SUPPORTED_PROTOCOLS:
        return None
    normalized = _normalized_outbound(outbound, protocol)
    if normalized is None:
        return None
    extras: tuple = ()
    if companion is not None:
        companion_protocol = _outbound_protocol(companion)
        companion_normalized = _normalized_outbound(
            companion, companion_protocol)
        if companion_normalized is None:
            return None
        # Main outbound becomes "proxy"; the companion keeps its tag
        # unless that collides, and dialerProxy is rewritten to match.
        companion_tag = str(companion.get("tag") or "").strip()
        if not companion_tag or companion_tag == "proxy":
            companion_tag = "panel-upstream"
        companion_normalized["tag"] = companion_tag
        stream = normalized.setdefault("streamSettings", {})
        if isinstance(stream, dict):
            sockopt = stream.setdefault("sockopt", {})
            if isinstance(sockopt, dict):
                sockopt["dialerProxy"] = companion_tag
            normalized.pop("detour", None)
        extras = (companion_normalized,)
    host, port = _json_endpoint(normalized, protocol)
    material = json.dumps(normalized, sort_keys=True, ensure_ascii=False)
    if extras:
        material += "|" + json.dumps(extras[0], sort_keys=True,
                                      ensure_ascii=False)
    return PanelConfig(
        id=config_id(key, material), protocol=protocol,
        outbound=normalized,
        name=(name or f"{PROTOCOL_BADGES[protocol]} · {host or 'panel'}")[:80],
        server_host=host, server_port=port, source_key=key,
        extra_outbounds=extras)


def _json_endpoint(outbound: dict, protocol: str) -> tuple[str, int]:
    settings = outbound.get("settings")
    if not isinstance(settings, dict):
        return "", 0
    if protocol == "wireguard":
        peers = settings.get("peers")
        endpoint = ""
        if isinstance(peers, list) and peers and isinstance(peers[0], dict):
            endpoint = str(peers[0].get("endpoint") or "")
        return _split_host_port(endpoint) or ("", 0)
    bucket = "vnext" if protocol in ("vless", "vmess") else "servers"
    entries = settings.get(bucket)
    if isinstance(entries, list) and entries and isinstance(entries[0], dict):
        return (str(entries[0].get("address") or ""),
                _int_or(str(entries[0].get("port", "") or ""), 0))
    return "", 0


def _singbox_to_xray(outbound: dict, protocol: str) -> dict | None:
    """Minimal sing-box -> Xray outbound translation (panel sing-box subs)."""
    try:
        host = str(outbound.get("server") or "").strip()
        port = _int_or(str(outbound.get("server_port", "") or ""), 443)
        if protocol == "wireguard":
            addresses = [str(a) for a in outbound.get("local_address") or []
                         if str(a).strip()] or ["172.16.0.2/32"]
            private_key = str(outbound.get("private_key") or "").strip()
            public_key = str(outbound.get("peer_public_key") or "").strip()
            if not private_key or not public_key or not host:
                return None
            return wireguard_outbound(
                private_key=private_key, addresses=addresses,
                mtu=_int_or(str(outbound.get("mtu", "") or ""), 1280),
                endpoint=_endpoint_text(host, port), public_key=public_key,
                preshared_key=str(outbound.get("pre_shared_key") or "").strip(),
                keep_alive=25,
                reserved=_parse_reserved(outbound.get("reserved")))
        if not host or not (1 <= port <= 65535):
            return None
        if protocol == "shadowsocks":
            return {"tag": "proxy", "protocol": "shadowsocks",
                    "settings": {"servers": [
                        {"address": host, "port": port,
                         "method": str(outbound.get("method") or ""),
                         "password": str(outbound.get("password") or ""),
                         "network": "tcp,udp"}]}}
        tls = outbound.get("tls") if isinstance(outbound.get("tls"), dict) else {}
        transport = outbound.get("transport") \
            if isinstance(outbound.get("transport"), dict) else {}
        network = str(transport.get("type") or "tcp").strip().lower() or "tcp"
        tls_enabled = bool(tls.get("enabled"))
        reality = tls.get("reality") if isinstance(tls.get("reality"), dict) else {}
        utls = tls.get("utls") if isinstance(tls.get("utls"), dict) else {}
        headers = transport.get("headers") \
            if isinstance(transport.get("headers"), dict) else {}
        stream = _stream_settings(
            network=network,
            security="reality" if reality.get("enabled")
            else "tls" if tls_enabled else "none",
            sni=str(tls.get("server_name") or "").strip() or host,
            host_header=str(headers.get("Host") or headers.get("host") or ""),
            path=str(transport.get("path") or "/"),
            fingerprint=str(utls.get("fingerprint") or ""),
            alpn=[str(a) for a in tls.get("alpn") or [] if str(a).strip()],
            allow_insecure=bool(tls.get("insecure")),
            reality_public_key=str(reality.get("public_key") or ""),
            reality_short_id=str(reality.get("short_id") or ""),
            service_name=str(transport.get("service_name") or ""),
            authority=str(transport.get("authority") or ""))
        if protocol == "trojan":
            settings: dict = {"servers": [
                {"address": host, "port": port,
                 "password": str(outbound.get("password") or "")}]}
        else:
            user: dict = {"id": str(outbound.get("uuid") or ""),
                          "encryption": str(outbound.get("security") or "auto")
                          if protocol == "vmess" else "none"}
            if protocol == "vmess":
                user["alterId"] = _int_or(
                    str(outbound.get("alter_id", "") or ""), 0)
                user["security"] = user.pop("encryption")
            flow = str(outbound.get("flow") or "").strip()
            if flow:
                user["flow"] = flow
            settings = {"vnext": [{"address": host, "port": port,
                                   "users": [user]}]}
        return {"tag": "proxy", "protocol": protocol,
                "settings": settings, "streamSettings": stream}
    except (TypeError, ValueError):
        return None


# --------------------------------------------------------------------------
# Fetch / refresh / manual import / export (mirror Android PanelFetcher.kt)
# Log lines carry only counts + source keys — never URLs, tokens or configs.
# --------------------------------------------------------------------------

LogFn = Callable[[str], None]


def _noop_log(_text: str) -> None:
    pass


def is_stale(state: PanelState, now: float | None = None) -> bool:
    """True when any subscription is missing a fetch or older than 6h."""
    now = time.time() if now is None else now
    return bool(state.subscriptions) and any(
        now - sub.last_fetched_at > STALE_SECONDS
        for sub in state.subscriptions)


def _is_subscription_url(url: str) -> bool:
    lowered = url.strip().lower()
    return lowered.startswith(("https://", "http://")) and bool(
        urllib.parse.urlsplit(url.strip()).hostname)


def add_subscriptions(store: PanelStore, text: str) -> tuple[int, int]:
    """Add subscription URLs (one per line, deduplicated) without fetching.

    Returns ``(added_or_already_present, invalid)``. Plain HTTP is accepted
    (the UI shows the amber unencrypted warning, Android parity).
    """
    added = invalid = 0
    urls: list[str] = []
    for line in (text or "").splitlines():
        url = line.strip()
        if not url:
            continue
        if _is_subscription_url(url):
            # Bare BPB panel URL (wizard): derive subscription endpoints.
            if "/sub/" in url:
                urls.append(url)
            else:
                urls.append(url.rstrip("/") + "/sub/normal")
                urls.append(url.rstrip("/") + "/sub/warp")
            added += 1
        else:
            invalid += 1
    if urls:
        def merge(state: PanelState) -> PanelState:
            known = {sub.url for sub in state.subscriptions}
            fresh = tuple(PanelSubscription(url=url) for url in urls
                          if url not in known)
            return replace(state, subscriptions=state.subscriptions + fresh)
        store.update(merge)
    return added, invalid


def remove_subscription(store: PanelStore, url: str) -> None:
    """Remove one subscription and the configs it owned."""
    key = source_key(url)

    def merge(state: PanelState) -> PanelState:
        configs = tuple(c for c in state.configs if c.source_key != key)
        return replace(
            state,
            subscriptions=tuple(s for s in state.subscriptions
                                if s.url != url.strip()),
            configs=configs,
            selected_id=_kept_selection(state, configs))
    store.update(merge)


def _kept_selection(state: PanelState, configs: Sequence) -> str:
    if any(c.id == state.selected_id for c in configs):
        return state.selected_id
    return configs[0].id if configs else ""


def _fetch_text(url: str) -> str:
    """GET a subscription payload. Errors are sanitized: requests
    exceptions embed the URL, which must never reach UI/logs."""
    try:
        with requests.get(url, timeout=FETCH_TIMEOUT, stream=True,
                          headers={"User-Agent": "TipsTopNetwork",
                                   "Accept": "*/*"}) as response:
            if not 200 <= response.status_code <= 299:
                raise EngineError(f"HTTP {response.status_code}")
            chunks: list[bytes] = []
            total = 0
            for chunk in response.iter_content(chunk_size=64 * 1024):
                total += len(chunk)
                if total > MAX_PAYLOAD_BYTES:
                    raise EngineError("Subscription payload too large")
                chunks.append(chunk)
    except EngineError:
        raise
    except requests.Timeout:
        raise EngineError("Subscription fetch timed out") from None
    except requests.RequestException:
        raise EngineError("Subscription fetch failed (network error)") from None
    return b"".join(chunks).decode("utf-8", "replace")


def refresh_subscriptions(store: PanelStore,
                          log: LogFn | None = None) -> PanelState:
    """Refresh every subscription. A failed source keeps its last-good
    configs; only its error line changes. Hand-pasted configs survive.
    Selection is preserved when it still exists. Blocking — run on a
    worker thread."""
    log = log or _noop_log
    before = store.snapshot()
    if not before.subscriptions:
        return before
    store.update(lambda s: replace(s, refreshing=True, refresh_error=""))
    first_error = ""
    next_subs: list[PanelSubscription] = []
    next_configs: list[PanelConfig] = []
    for sub in before.subscriptions:
        key = sub.key
        try:
            payload = _fetch_text(sub.url)
            parsed = parse_payload(payload, key)
            if not parsed.configs:
                raise EngineError("No usable configs in subscription")
            next_configs.extend(parsed.configs)
            next_subs.append(replace(
                sub, last_fetched_at=time.time(), last_error="",
                config_count=len(parsed.configs)))
            log(f"[PANEL] subscription {key} refreshed: "
                f"{len(parsed.configs)} configs"
                + (f" ({parsed.invalid_count} skipped)"
                   if parsed.invalid_count else ""))
        except Exception as error:  # noqa: BLE001 - last-good must survive
            detail = (str(error) or type(error).__name__)[:140]
            if not first_error:
                first_error = detail
            next_configs.extend(c for c in before.configs
                                if c.source_key == key)
            next_subs.append(replace(sub, last_error=detail))
            log(f"[PANEL] subscription {key} refresh failed: {detail}")
    next_configs.extend(c for c in before.configs if c.is_manual)
    deduped: list[PanelConfig] = []
    seen: set[str] = set()
    for config in next_configs:
        if config.id not in seen:
            seen.add(config.id)
            deduped.append(config)
    deduped = deduped[:MAX_CONFIGS]

    def merge(state: PanelState) -> PanelState:
        return replace(
            state, subscriptions=tuple(next_subs), configs=tuple(deduped),
            selected_id=_kept_selection(state, deduped),
            refreshing=False, refresh_error=first_error)
    return store.update(merge)


def refresh_if_stale(store: PanelStore,
                     log: LogFn | None = None) -> bool:
    """Auto-refresh entry point for page open: refresh only when stale."""
    if not is_stale(store.snapshot()):
        return False
    refresh_subscriptions(store, log)
    return True


def import_manual(store: PanelStore, text: str,
                  log: LogFn | None = None) -> tuple[int, int]:
    """Import hand-pasted configs (URIs / Base64 / JSON / WG .conf) under
    the manual source key so subscription refresh never wipes them.
    Returns ``(added, invalid)``; the pasted text is never logged."""
    log = log or _noop_log
    parsed = parse_payload(text or "", MANUAL_SOURCE_KEY)
    if not parsed.configs:
        return 0, parsed.invalid_count
    added = 0

    def merge(state: PanelState) -> PanelState:
        nonlocal added
        known = {c.id for c in state.configs}
        fresh = [c for c in parsed.configs if c.id not in known]
        added = len(fresh)
        configs = (list(state.configs) + fresh)[:MAX_CONFIGS]
        return replace(
            state, configs=tuple(configs),
            selected_id=state.selected_id or (configs[0].id if configs else ""))
    store.update(merge)
    log(f"[PANEL] manual import: {added} added, "
        f"{parsed.invalid_count} skipped")
    return added, parsed.invalid_count


def remove_manual_config(store: PanelStore, config_id_value: str) -> None:
    def merge(state: PanelState) -> PanelState:
        configs = tuple(c for c in state.configs
                        if not (c.id == config_id_value and c.is_manual))
        return replace(state, configs=configs,
                       selected_id=_kept_selection(state, configs))
    store.update(merge)


def clear_manual(store: PanelStore) -> None:
    def merge(state: PanelState) -> PanelState:
        configs = tuple(c for c in state.configs if not c.is_manual)
        return replace(state, configs=configs,
                       selected_id=_kept_selection(state, configs))
    store.update(merge)


def select_config(store: PanelStore, config_id_value: str) -> bool:
    state = store.snapshot()
    if not any(c.id == config_id_value for c in state.configs):
        return False
    store.update(lambda s: replace(s, selected_id=config_id_value))
    return True


def export_text(configs: Iterable[PanelConfig]) -> str:
    """One config per line (URI or outbound JSON). Contains credentials —
    callers show the secrets warning; never log the result."""
    return "\n".join(config.export_text() for config in configs)


def export_base64(configs: Iterable[PanelConfig]) -> str:
    """All configs as one Base64 subscription blob. Contains credentials."""
    return base64.b64encode(
        export_text(configs).encode("utf-8")).decode("ascii")


# --------------------------------------------------------------------------
# Cloudflare worker usage (mirror Android PanelFetcher.refreshUsage)
# --------------------------------------------------------------------------

_USAGE_QUERY = """
query GetUsage($accountTag: String!, $scriptName: String!, $start: String!, $end: String!) {
  viewer {
    accounts(filter: { accountTag: $accountTag }) {
      total: workersInvocationsAdaptive(limit: 100, filter: { datetime_geq: $start, datetime_leq: $end }) {
        sum { requests }
      }
      worker: workersInvocationsAdaptive(
        limit: 100
        filter: { scriptName: $scriptName, datetime_geq: $start, datetime_leq: $end }
      ) {
        sum { requests }
      }
    }
  }
}
""".strip()


def _iso_utc(epoch: float) -> str:
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(epoch))


def refresh_usage(store: PanelStore,
                  log: LogFn | None = None) -> PanelState:
    """Workers requests in the last 24h vs the 100K free cap
    (``workersInvocationsAdaptive``). The token goes only to
    api.cloudflare.com and is never logged or shown. Blocking."""
    log = log or _noop_log
    state = store.snapshot()
    token = store.cf_token()
    if not token or not state.cf_account_id.strip():
        return state
    store.update(lambda s: replace(s, usage_loading=True, usage_error=""))
    try:
        end = time.time()
        body = {
            "query": _USAGE_QUERY,
            "variables": {
                "accountTag": state.cf_account_id.strip(),
                "scriptName": state.cf_worker_name.strip(),
                "start": _iso_utc(end - 24 * 3600),
                "end": _iso_utc(end),
            },
        }
        try:
            response = requests.post(
                _CF_GRAPHQL_URL, json=body, timeout=FETCH_TIMEOUT,
                headers={"Authorization": f"Bearer {token}",
                         "Content-Type": "application/json",
                         "User-Agent": "TipsTopNetwork"})
        except requests.Timeout:
            raise EngineError("Cloudflare usage check timed out") from None
        except requests.RequestException:
            raise EngineError(
                "Cloudflare usage check failed (network error)") from None
        try:
            payload = response.json()
        except ValueError:
            payload = {}
        if not isinstance(payload, dict):
            payload = {}
        errors = payload.get("errors")
        if isinstance(errors, list) and errors:
            message = ""
            if isinstance(errors[0], dict):
                message = str(errors[0].get("message") or "")
            raise EngineError(
                (message or "Cloudflare usage query failed")[:140])
        if not 200 <= response.status_code <= 299:
            raise EngineError(f"HTTP {response.status_code}")
        accounts = (((payload.get("data") or {}).get("viewer") or {})
                    .get("accounts") or [])
        if not accounts or not isinstance(accounts[0], dict):
            raise EngineError("No usage data for this account")
        account = accounts[0]

        def total_for(field_name: str) -> int:
            rows = account.get(field_name)
            total = 0
            if isinstance(rows, list):
                for row in rows:
                    if isinstance(row, dict) and isinstance(
                            row.get("sum"), dict):
                        total += int(row["sum"].get("requests") or 0)
            return total

        usage = PanelUsage(total_requests_24h=total_for("total"),
                           worker_requests_24h=total_for("worker"),
                           fetched_at=time.time())
        store.update(lambda s: replace(s, usage=usage, usage_loading=False,
                                       usage_error=""))
        log(f"[PANEL] worker usage 24h total={usage.total_requests_24h} "
            f"worker={usage.worker_requests_24h} cap={FREE_DAILY_CAP}")
    except Exception as error:  # noqa: BLE001 - surfaced in the usage card
        detail = (str(error) or type(error).__name__)[:140]
        if token and token in detail:      # belt and braces
            detail = detail.replace(token, "…")
        store.update(lambda s: replace(s, usage_loading=False,
                                       usage_error=detail))
        log(f"[PANEL] usage refresh failed: {detail}")
    return store.snapshot()


# --------------------------------------------------------------------------
# Xray config (mirror Android PanelXrayConfig.kt, Windows chassis shape:
# loopback SOCKS inbound only — the chassis HTTP relay owns the http port)
# --------------------------------------------------------------------------

# Copied minimal logic from engine.iran_direct_rules() / routing_data
# (read-only reference; engine.py is owned by another agent and is
# Windows-only to import). Iranian destinations go out directly via the
# bundled geosite/geoip .dat (XRAY_LOCATION_ASSET points at bin/).
_LOCAL_NETWORKS = ("127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12",
                   "192.168.0.0/16", "169.254.0.0/16", "::1/128",
                   "fc00::/7", "fe80::/10")


def iran_direct_rules() -> list:
    return [
        {"type": "field", "ip": ["geoip:private"], "outboundTag": "direct"},
        {"type": "field", "domain": ["geosite:category-ir", r"regexp:\.ir$"],
         "outboundTag": "direct"},
        {"type": "field", "ip": ["geoip:ir"], "outboundTag": "direct"},
    ]


def _bpb_module():
    """The parallel BPB module when present; None standalone."""
    try:
        from . import bpb  # type: ignore[attr-defined]
        return bpb
    except Exception:
        return None


def _call_hook(module, names: Sequence, *args, **kwargs):
    """First existing callable among ``names``; tolerant of signature
    drift (retries with fewer arguments). Returns None on any failure —
    a broken hook must never break the panel connection."""
    if module is None:
        return None
    for name in names:
        fn = getattr(module, name, None)
        if not callable(fn):
            continue
        for attempt_args, attempt_kwargs in (
                (args, kwargs), (args, {}), ((), {})):
            try:
                return fn(*attempt_args, **attempt_kwargs)
            except TypeError:
                continue
            except Exception:
                return None
        return None
    return None


def _hook_rules(value) -> list:
    """Normalize a hook result to a list of Xray routing-rule dicts."""
    if value is None:
        return []
    if isinstance(value, str):
        try:
            value = json.loads(value)
        except ValueError:
            return []
    if isinstance(value, dict):
        value = [value]
    if isinstance(value, (list, tuple)):
        return [copy.deepcopy(rule) for rule in value
                if isinstance(rule, dict)]
    return []


def _hook_dict(value) -> dict | None:
    if isinstance(value, str):
        try:
            value = json.loads(value)
        except ValueError:
            return None
    if isinstance(value, dict):
        if set(value) == {"finalmask"} and isinstance(value["finalmask"], dict):
            return copy.deepcopy(value["finalmask"])
        return copy.deepcopy(value)
    return None


def prepare_outbound(config: PanelConfig, module=None) -> dict:
    """Retag the imported outbound to ``proxy`` and apply the user's BPB
    fragment/noise when the config does not already carry a finalmask
    (a panel fragment sub / ``fm`` link is left exactly as imported)."""
    outbound = copy.deepcopy(config.outbound)
    outbound["tag"] = "proxy"
    stream = outbound.get("streamSettings")
    if not isinstance(stream, dict):
        stream = None
    has_finalmask = bool(stream and "finalmask" in stream)
    if not has_finalmask and module is not None:
        if config.protocol == "wireguard":
            mask = _hook_dict(_call_hook(
                module, ("udp_noise_finalmask", "udpNoiseFinalMask",
                         "noise_finalmask")))
        elif stream and stream.get("security") == "tls":
            mask = _hook_dict(_call_hook(
                module, ("fragment_finalmask", "fragmentFinalMask")))
        else:
            mask = None
        if mask:
            if stream is None:
                stream = {}
                outbound["streamSettings"] = stream
            stream["finalmask"] = mask
    return outbound


def build_xray_config(config: PanelConfig, *, socks_port: int = SOCKS_PORT,
                      iran_direct: bool = True,
                      direct_domains: Sequence = (),
                      direct_ips: Sequence = (),
                      use_bpb_hooks: bool = True,
                      log: LogFn | None = None) -> dict:
    """Full Xray config: selected panel config as ``proxy`` behind a
    loopback SOCKS inbound; private LAN, whitelist and Iran-direct go
    ``direct``; BPB sanction/block/chain hooks apply when ``bpb.py``
    exposes them; everything else goes ``proxy`` (or the chain exit)."""
    log = log or _noop_log
    module = _bpb_module() if use_bpb_hooks else None

    proxy_outbound = prepare_outbound(config, module)
    extras = [copy.deepcopy(extra) for extra in config.extra_outbounds]

    chain_outbound = _hook_dict(_call_hook(
        module, ("chain_outbound", "chainOutbound", "chain_proxy_outbound"),
        proxy_tag="proxy")) if module is not None else None
    chain_tag = ""
    if chain_outbound is not None and _outbound_protocol(chain_outbound) \
            in SUPPORTED_PROTOCOLS | {"socks", "http"}:
        chain_tag = str(chain_outbound.get("tag") or "chain").strip() or "chain"
        if chain_tag in ("proxy", "direct", "block", "dns-out"):
            chain_tag = "chain"
        chain_outbound["tag"] = chain_tag
        stream = chain_outbound.setdefault("streamSettings", {})
        if isinstance(stream, dict):
            sockopt = stream.setdefault("sockopt", {})
            if isinstance(sockopt, dict):
                sockopt.setdefault("dialerProxy", "proxy")
    else:
        chain_outbound = None

    outbounds: list[dict] = [proxy_outbound, *extras]
    if chain_outbound is not None:
        outbounds.append(chain_outbound)
    outbounds += [
        {"tag": "direct", "protocol": "freedom", "settings": {},
         "streamSettings": {"sockopt": {"domainStrategy": "UseIP"}}},
        {"tag": "dns-out", "protocol": "dns",
         "settings": {"rewriteNetwork": "tcp",
                      "rules": [{"qType": "1,28", "action": "hijack"},
                                {"action": "return", "rCode": 0}]}},
        {"tag": "block", "protocol": "blackhole", "settings": {}},
    ]
    known_tags = {str(o.get("tag") or "") for o in outbounds}

    def checked(rules: list, label: str) -> list:
        kept, dropped = [], 0
        for rule in rules:
            rule.setdefault("type", "field")
            rule.setdefault("inboundTag", ["socks-in"])
            if str(rule.get("outboundTag") or "") in known_tags:
                kept.append(rule)
            else:
                dropped += 1
        if dropped:
            log(f"[PANEL] dropped {dropped} {label} rule(s) with unknown "
                "outbound tag")
        return kept

    sanction_rules = checked(_hook_rules(_call_hook(
        module, ("sanction_routing_rules", "sanctionRoutingRules",
                 "sanction_rules"), inbound_tag="socks-in")),
        "sanction") if module is not None else []
    block_rules = checked(_hook_rules(_call_hook(
        module, ("block_routing_rules", "blockRoutingRules", "block_rules"),
        inbound_tag="socks-in")), "block") if module is not None else []
    chain_rules = checked(_hook_rules(_call_hook(
        module, ("chain_routing_rules", "chainRoutingRules"),
        inbound_tag="socks-in", proxy_tag="proxy")),
        "chain") if module is not None else []

    rules: list[dict] = [
        {"type": "field", "inboundTag": ["socks-in"],
         "ip": list(_LOCAL_NETWORKS), "outboundTag": "direct"},
        {"type": "field", "inboundTag": ["socks-in"], "network": "tcp,udp",
         "port": "53", "outboundTag": "dns-out"},
    ]
    rules += sanction_rules
    domains = [f"domain:{d}" for d in direct_domains if str(d).strip()]
    if domains:
        rules.append({"type": "field", "inboundTag": ["socks-in"],
                      "domain": domains, "outboundTag": "direct"})
    ips = [str(ip) for ip in direct_ips if str(ip).strip()]
    if ips:
        rules.append({"type": "field", "inboundTag": ["socks-in"],
                      "ip": ips, "outboundTag": "direct"})
    if iran_direct:
        for rule in iran_direct_rules():
            rule = dict(rule)
            rule["inboundTag"] = ["socks-in"]
            rules.append(rule)
    # Block presets after whitelist/sanction/Iran-direct (Android priority).
    rules += block_rules
    if chain_rules:
        rules += chain_rules
    else:
        rules.append({"type": "field", "inboundTag": ["socks-in"],
                      "network": "tcp,udp",
                      "outboundTag": chain_tag or "proxy"})

    dns_servers: list[dict] = []
    if module is not None:
        for names in (("sanction_dns_servers", "sanctionDnsServers"),
                      ("block_dns_servers", "blockDnsServers")):
            dns_servers += _hook_rules(_call_hook(module, names))
    if dns_servers:
        # BPB sanction/block servers are domain-scoped with
        # skipFallback; other names still need a resolver (Android
        # splices them before its normal resolvers). The DNS module
        # dials through the main outbound — never the chain exit, or
        # resolving the chain's own hostname would be circular.
        dns_servers.append({"address": "1.1.1.1", "timeoutMs": 3000,
                            "skipFallback": False})
        rules.insert(0, {"type": "field", "inboundTag": ["dns-query"],
                         "outboundTag": "proxy"})
    config_dict: dict = {
        "log": {"loglevel": "warning", "dnsLog": False},
        "inbounds": [{
            "tag": "socks-in", "listen": "127.0.0.1", "port": int(socks_port),
            "protocol": "socks",
            "settings": {"auth": "noauth", "udp": True, "ip": "127.0.0.1"},
            "sniffing": {"enabled": True,
                         "destOverride": ["http", "tls", "quic"],
                         "routeOnly": True},
        }],
        "outbounds": outbounds,
        # AsIs (engine.py): resolving every name locally would let poisoned
        # DNS answers send blocked sites "direct"; domain rules use the
        # sniffed SNI/Host, IP rules only see literal-IP destinations.
        "routing": {"domainStrategy": "AsIs", "rules": rules},
    }
    if dns_servers:
        config_dict["dns"] = {"servers": dns_servers, "tag": "dns-query"}
    return config_dict


# --------------------------------------------------------------------------
# Coordinator
# --------------------------------------------------------------------------

class _XrayProcess(CoreProcess):
    """CoreProcess + environment (XRAY_LOCATION_ASSET). Minimal copy of
    the launch half of extra.common.CoreProcess (attribution: that class
    has no env parameter); drain/stop/poll/tail are inherited."""

    def __init__(self, argv, cwd=None, on_line=None, env=None):  # noqa: ANN001
        self._proc = subprocess.Popen(
            argv, cwd=str(cwd) if cwd else None,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            stdin=subprocess.DEVNULL, env=env,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        self._tail: list[str] = []
        self._on_line = on_line
        self._reader = threading.Thread(target=self._drain, daemon=True)
        self._reader.start()


_SECRET_LINE_RE = re.compile(
    r"(?:vless|trojan|vmess|ss|wireguard|wg)://\S+|https?://\S+[?&]\S+",
    re.IGNORECASE)


def _redact_line(line: str) -> str:
    """Xray log lines may carry dial addresses; never let a URI or a
    query-bearing URL (subscription secret) reach the app log."""
    return _SECRET_LINE_RE.sub("…", line)[:300]


class PanelCoordinator(SocksEngineCoordinator):
    """TIP Panel coordinator: bundled Xray + selected panel config.

    ``start(status)`` / ``stop(status)`` follow the extra-engine shape
    (status = ``(phase, fa_text, en_text)``); Connected is published only
    after real traffic passes through the SOCKS port (chassis rule), the
    verified exit IP/country is reported in the connected status and via
    :attr:`exit_ip` / :attr:`exit_country`, and a health watchdog tears
    the session down (restoring the system proxy) when the core dies or
    traffic stops passing.
    """

    engine_id = ENGINE_PANEL
    socks_port = SOCKS_PORT
    http_port = HTTP_PORT

    def __init__(self, on_log: LogFn | None = None,
                 store: PanelStore | None = None, *,
                 iran_direct: bool = True,
                 direct_domains: Sequence = (),
                 direct_ips: Sequence = (),
                 watchdog_interval: float = 30.0,
                 watchdog_failures: int = 3) -> None:
        super().__init__(on_log)
        self._store = store
        self._iran_direct = iran_direct
        self._direct_domains = tuple(direct_domains)
        self._direct_ips = tuple(direct_ips)
        self._watchdog_interval = max(5.0, float(watchdog_interval))
        self._watchdog_failures = max(1, int(watchdog_failures))
        self._status: StatusFn | None = None
        self._generation = 0
        self._watchdog_stop = threading.Event()
        self.active_config: PanelConfig | None = None
        self.exit_ip = ""
        self.exit_country = ""
        # Auto country lock: config chosen by probe/pre-scan for this
        # session; stored selection is never rewritten.
        self._config_override: PanelConfig | None = None

    # -- helpers -------------------------------------------------------------
    @property
    def store(self) -> PanelStore:
        if self._store is None:
            self._store = get_store()
        return self._store

    def is_configured(self) -> bool:
        return self.store.is_configured()

    def selected_config(self) -> PanelConfig | None:
        if self._config_override is not None:
            return self._config_override
        return self.store.snapshot().selected_config

    def _lock_candidates(self, lock: str) -> list[PanelConfig]:
        """Configs to try under a country lock (bounded, Android parity):
        name-hint matches first (flag/ISO/country name), then the
        selected config, then the rest. Verification decides."""
        state = self.store.snapshot()
        configs = list(state.configs)
        if not configs:
            return []
        try:
            from .auto_mode import country_flag, country_name
            hints = {lock.lower(), country_flag(lock),
                     country_name(lock, "en").lower(),
                     country_name(lock, "fa")}
        except Exception:
            hints = {lock.lower()}

        def hinted(config: PanelConfig) -> bool:
            name = (config.name or "").lower()
            return any(hint and hint.lower() in name for hint in hints)

        selected = state.selected_config
        ordered = [c for c in configs if hinted(c)]
        if selected is not None and selected not in ordered:
            ordered.append(selected)
        ordered += [c for c in configs if c not in ordered]
        # Screen each distinct config once — duplicate imports of the
        # same URI/endpoint must not form a duplicate identical batch.
        deduped, seen = [], set()
        for config in ordered:
            key = (config.raw_uri
                   or f"{config.protocol}://{config.server_host}:"
                      f"{config.server_port}/{config.name}")
            if key in seen:
                continue
            seen.add(key)
            deduped.append(config)
        return deduped[:4]

    def _verify_timeout(self) -> float:
        return 45.0        # WireGuard/WARP handshakes can be slow to settle

    # -- lifecycle -------------------------------------------------------------
    def start(self, status: StatusFn, lock_country: str = "") -> None:
        self._status = status
        self.exit_ip = ""
        self.exit_country = ""
        lock = str(lock_country or "").strip().upper()
        if lock and self._config_override is None:
            # SOCKS-only pre-scan (bounded): find a config whose real
            # exit is the locked country before any proxy is enabled.
            found = self._probe_locked(lock, 25.0)
            if found is None:
                raise EngineError(
                    f"هیچ کانفیگ پنلی با خروجی {lock} پیدا نشد؛ اتصال برقرار نشد. / "
                    f"No panel config with a {lock} exit was found; not connected.")
        try:
            super().start(status, lock)  # launch -> verify -> proxy -> connected
        except Exception:
            self.active_config = None
            for path in self._cleanup_files:
                try:
                    path.unlink(missing_ok=True)
                except OSError:
                    pass
            self._cleanup_files = []
            raise
        self._generation += 1
        generation = self._generation
        self._watchdog_stop = threading.Event()
        threading.Thread(target=self._report_exit, args=(generation,),
                         daemon=True, name="panel-exit-verify").start()
        threading.Thread(target=self._watchdog, args=(generation,),
                         daemon=True, name="panel-watchdog").start()

    def stop(self, status: StatusFn | None = None) -> None:
        self._generation += 1
        self._watchdog_stop.set()
        self.active_config = None
        self._config_override = None
        super().stop(status)

    def _launch(self, status: StatusFn) -> CoreProcess:
        config = self.selected_config()
        if config is None:
            raise EngineError(
                "No panel config yet — add your panel subscription in "
                "Panel configs (کانفیگ‌های پنل) first.")
        self.active_config = config
        # BPB: resolve block/chain plans once so missing geo
        # categories / the chain badge are logged (never credentials).
        try:
            from . import bpb as _bpb
            _bpb.block_plan(log=self._log)
            _bpb.chain_plan(log=self._log)
        except Exception:
            pass
        binary_name = "xray.exe" if os.name == "nt" else "xray"
        binary = require_binary(binary_name)
        folder = self.workdir("panel")
        xray_config = build_xray_config(
            config, socks_port=self.socks_port,
            iran_direct=self._iran_direct,
            direct_domains=self._direct_domains,
            direct_ips=self._direct_ips, log=self._log)
        config_file = folder / "xray-panel.json"
        config_file.write_text(
            json.dumps(xray_config, ensure_ascii=False), encoding="utf-8")
        try:
            os.chmod(config_file, 0o600)
        except OSError:
            pass
        # Contains credentials: deleted by the chassis teardown on stop.
        self._cleanup_files.append(config_file)
        status("starting",
               f"در حال شروع پنل… {config.badge} · {config.name}",
               f"Starting TIP Panel… {config.badge} · {config.name}")
        self._log(f"[PANEL] starting {config.protocol} "
                  f"\"{config.name}\" socks=127.0.0.1:{self.socks_port}")
        # geosite:/geoip: rules resolve against XRAY_LOCATION_ASSET; the
        # .dat files ship in bin/ next to xray.exe (direct/output.py and
        # the Android coordinator set the same variable).
        env = {**os.environ, "XRAY_LOCATION_ASSET": str(BIN)}
        return _XrayProcess(
            [str(binary), "run", "-config", str(config_file)],
            cwd=folder, env=env,
            on_line=lambda line: self._log(f"[panel-xray] {_redact_line(line)}"))

    # -- verified exit + health watchdog --------------------------------------
    def _report_exit(self, generation: int) -> None:
        info = exit_info_through_socks(self.socks_port)
        if not info or generation != self._generation or not self.connected:
            return
        ip, country = info
        self.exit_ip, self.exit_country = ip, country
        config = self.active_config
        label = f"{config.badge} · {config.name}" if config else "TIP Panel"
        suffix = f" ({country})" if country else ""
        self._log(f"[PANEL] verified exit ip={ip} country={country or '-'}")
        if self._status is not None:
            self._status(
                "connected",
                f"متصل شد · پنل · {label} · خروجی واقعی: {ip}{suffix}",
                f"Connected · TIP Panel · {label} · verified exit: {ip}{suffix}")

    def _probe_one_config(self, config: PanelConfig, timeout: float,
                          lock: str):
        """Launch one config SOCKS-only; ping (+verified country) or None."""
        self._config_override = config
        proc = None
        started = time.monotonic()
        try:
            proc = self._launch(lambda *_a: None)
            deadline = started + max(1.0, float(timeout))
            while time.monotonic() < deadline:
                if proc.poll() is not None:
                    return None
                remaining = deadline - time.monotonic()
                ping_started = time.perf_counter()
                if verify_through_socks(
                        self.socks_port, timeout=min(4.0, remaining)):
                    # Real timed HTTPS ping; probe_ms is total duration.
                    ping = max(1, int(
                        (time.perf_counter() - ping_started) * 1000))
                    probe_ms = int((time.monotonic() - started) * 1000)
                    if not lock:
                        return (ping, "", probe_ms, True)
                    info = exit_info_through_socks(self.socks_port)
                    country = str(info[1]).strip().upper() if info else ""
                    if country != lock:
                        self._log(
                            f"[auto] panel config \"{config.name}\" exit="
                            f"{country or 'unknown'} != lock {lock}")
                        return None
                    return (ping, country, probe_ms, True)
                time.sleep(0.5)
            return None
        except Exception:  # noqa: BLE001 - probe failure is a race result
            return None
        finally:
            if proc is not None:
                try:
                    proc.stop()
                except Exception:
                    pass
            for path in self._cleanup_files:
                try:
                    path.unlink(missing_ok=True)
                except OSError:
                    pass
            self._cleanup_files = []

    def _probe_locked(self, lock: str, timeout: float):
        """Try lock candidates in order; on success keep the winning
        config as the session override and return its outcome."""
        per_config = max(6.0, float(timeout) / 2)
        for config in self._lock_candidates(lock):
            outcome = self._probe_one_config(config, per_config, lock)
            if outcome is not None:
                self._config_override = config
                return outcome
        self._config_override = None
        return None

    def probe(self, timeout: float = 25.0, lock_country: str = ""):
        """Auto-race probe: launch core SOCKS-only, real ping, teardown.

        Never touches the system proxy, never publishes Connected; skipped
        (None) when unconfigured or a session is live. Under a country
        lock, bounded candidate configs are tried until one's real exit
        verifies as the locked country.
        """
        if self.connected or not self.is_configured():
            return None
        lock = str(lock_country or "").strip().upper()
        try:
            if lock:
                return self._probe_locked(lock, timeout)
            selected = self.store.snapshot().selected_config
            if selected is None:
                return None
            return self._probe_one_config(selected, timeout, "")
        finally:
            self.active_config = None
            if not lock:
                self._config_override = None

    def healthy(self) -> bool:
        """One real request through the session SOCKS port (Android parity)."""
        proc = self._proc
        return bool(self.connected and proc is not None
                    and proc.poll() is None
                    and verify_through_socks(self.socks_port))

    def _watchdog(self, generation: int) -> None:
        failures = 0
        while not self._watchdog_stop.wait(self._watchdog_interval):
            if generation != self._generation or not self.connected:
                return
            proc = self._proc
            if proc is not None and proc.poll() is not None:
                self._fail(generation,
                           "هستهٔ پنل (Xray) متوقف شد؛ اتصال قطع شد.",
                           "TIP Panel core (Xray) exited; disconnected.")
                return
            if verify_through_socks(self.socks_port):
                failures = 0
                continue
            failures += 1
            self._log(f"[PANEL] health check failed "
                      f"({failures}/{self._watchdog_failures})")
            if failures >= self._watchdog_failures:
                self._fail(generation,
                           "ترافیک از پنل عبور نمی‌کند؛ اتصال قطع شد.",
                           "No traffic passes through TIP Panel; disconnected.")
                return

    def _fail(self, generation: int, fa: str, en: str) -> None:
        if generation != self._generation:
            return
        self._generation += 1
        self.active_config = None
        try:
            # Chassis stop: restores the Windows proxy, kills the core.
            SocksEngineCoordinator.stop(self)
        except Exception:
            pass
        self._log(f"[PANEL] watchdog teardown: {en}")
        if self._status is not None:
            self._status("error", fa, en)


__all__ = [
    "ENGINE_PANEL", "SOCKS_PORT", "HTTP_PORT", "MAX_CONFIGS",
    "STALE_SECONDS", "FREE_DAILY_CAP", "MANUAL_SOURCE_KEY",
    "PROTOCOL_BADGES", "SUPPORTED_PROTOCOLS", "EngineError",
    "PanelConfig", "PanelSubscription", "PanelUsage", "PanelState",
    "PanelStore", "PanelParseResult", "PanelCoordinator",
    "get_store", "is_configured", "is_stale", "source_key", "config_id",
    "parse_payload", "wireguard_outbound", "add_subscriptions",
    "remove_subscription", "refresh_subscriptions", "refresh_if_stale",
    "import_manual", "remove_manual_config", "clear_manual",
    "select_config", "export_text", "export_base64", "refresh_usage",
    "iran_direct_rules", "prepare_outbound", "build_xray_config",
]
