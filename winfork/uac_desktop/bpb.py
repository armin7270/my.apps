"""BPB package (Windows parity with Android ``engine/bpb/``).

Ranged TLS fragment, UDP noise, sanction bypass, Block presets and the
Chain Proxy exit, reimplemented in Python for the bundled Xray core.
Inspired by BPB-VPN (bia-pain-bache/BPB-VPN, GPL-3.0) — behavior and
config shapes only; this is original code, mirroring the Android
``BpbSettings`` / ``BpbXrayConfig`` / ``BlockLists`` / ``ChainProxy`` /
``UdpNoiseMaker`` semantics.

Everything is off by default: with default settings every hook returns
``None``/empty and generated Xray configs are byte-identical to builds
without this package. Settings live in their own app-private JSON file
(``bpb-settings.json``) so built-in Storage migrations never see them;
the chain URI carries credentials — it is stored only there, shown
masked, and never logged (logs carry protocol badge + host:port only).

Hook contract consumed by ``panel_engine`` (all optional there, all
real here): ``sanction_routing_rules`` / ``block_routing_rules`` /
``sanction_dns_servers`` / ``block_dns_servers`` / ``chain_outbound`` /
``chain_routing_rules`` / ``fragment_finalmask`` /
``udp_noise_finalmask``. The main Xray builder in ``engine.py`` uses
:func:`apply_to_xray_config` + :func:`apply_fragment` +
:func:`send_udp_noise_burst` directly.
"""
from __future__ import annotations

import copy
import hashlib
import ipaddress
import json
import os
import random
import re
import socket
import threading
import time
import urllib.parse
from dataclasses import dataclass, field, replace
from pathlib import Path
from typing import Callable, Iterable, Sequence

from .paths import BIN, DATA_DIR

STORE_FILE = DATA_DIR / "bpb-settings.json"
LogFn = Callable[[str], None]

SANCTION_DNS_TAG = "dns-sanction"
BLOCK_DNS_TAG = "dns-block"
CHAIN_TAG = "chain-exit"
DEFAULT_SANCTION_DNS = "178.22.122.100"  # Shecan, as in BPB-VPN/Android
MAX_NOISE_COUNT = 12
MAX_NOISE_SIZE = 512
MAX_CUSTOM_DOMAINS = 200
MAX_CHAIN_URI = 4096
FRAGMENT_PACKETS = ("tlshello", "1-1", "1-2", "1-3", "1-5")
CHAIN_SCHEMES = ("vless", "trojan", "vmess", "ss", "wireguard", "wg",
                 "socks", "socks5", "socks5h", "http", "https")

# Same 13 preset groups BPB-VPN/Android ship; tags are verified against
# the bundled geosite.dat at runtime by the block/sanction guard below
# (a rule naming a missing category makes Xray refuse the whole config).
SANCTION_CATEGORIES: tuple[tuple[str, str], ...] = (
    ("openai", "geosite:openai"),
    ("googleAi", "geosite:google-deepmind"),
    ("microsoft", "geosite:microsoft"),
    ("oracle", "geosite:oracle"),
    ("docker", "geosite:docker"),
    ("adobe", "geosite:adobe"),
    ("epicGames", "geosite:epicgames"),
    ("intel", "geosite:intel"),
    ("amd", "geosite:amd"),
    ("nvidia", "geosite:nvidia"),
    ("asus", "geosite:asus"),
    ("hp", "geosite:hp"),
    ("lenovo", "geosite:lenovo"),
)
SANCTION_KEYS = frozenset(key for key, _ in SANCTION_CATEGORIES)

# Toggle key -> (geosite category, geoip category or None); Android
# BlockLists.PRESETS verbatim.
BLOCK_PRESETS: tuple[tuple[str, str, str | None], ...] = (
    ("ads", "category-ads-all", None),
    ("malware", "malware", "malware"),
    ("phishing", "phishing", "phishing"),
)


# --------------------------------------------------------------------------
# Ranges + settings
# --------------------------------------------------------------------------

@dataclass(frozen=True)
class BpbRange:
    """Inclusive ``min-max`` range, written to Xray as ``"100-200"``."""

    min: int
    max: int

    def validated(self, lo: int, hi: int) -> "BpbRange":
        a = min(max(int(self.min), lo), hi)
        b = min(max(int(self.max), lo), hi)
        return BpbRange(a, b) if a <= b else BpbRange(b, a)

    @property
    def xray(self) -> str:
        return str(self.min) if self.min == self.max else f"{self.min}-{self.max}"

    __str__ = xray  # type: ignore[assignment]

    @classmethod
    def parse(cls, raw: object) -> "BpbRange | None":
        if isinstance(raw, (list, tuple)) and len(raw) == 2:
            try:
                lo, hi = int(raw[0]), int(raw[1])
            except (TypeError, ValueError):
                return None
            return cls(lo, hi) if lo <= hi else cls(hi, lo)
        if isinstance(raw, (int, float)):
            return cls(int(raw), int(raw))
        parts = [p.strip() for p in
                 str(raw or "").strip().replace("–", "-").split("-")
                 if p.strip()]
        try:
            if len(parts) == 1:
                value = int(parts[0])
                return cls(value, value)
            if len(parts) == 2:
                lo, hi = int(parts[0]), int(parts[1])
                return cls(lo, hi) if lo <= hi else cls(hi, lo)
        except ValueError:
            return None
        return None

    def to_json(self) -> list[int]:
        return [self.min, self.max]


def _range_or(raw: object, default: BpbRange) -> BpbRange:
    return BpbRange.parse(raw) or default


_DOMAIN_RE = re.compile(
    r"^(?=.{1,253}$)([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$")


def normalize_domain(raw: object) -> str | None:
    """One user domain -> bare host, or None (Android whitelist parity)."""
    value = str(raw or "").strip().lower()
    value = re.sub(r"^[a-z][a-z0-9+.-]*://", "", value)
    value = value.split("/")[0].split("?")[0].split("#")[0]
    value = value.split("@")[-1].split(":")[0].strip(".")
    value = value.removeprefix("*.").removeprefix("domain:").removeprefix("full:")
    return value if _DOMAIN_RE.match(value) else None


def is_usable_dns_address(raw: str) -> bool:
    """IP literal, ``tcp://IP``/``udp://IP``, or an https DoH URL."""
    value = str(raw or "").strip()
    if not value or any(c.isspace() or c in '"\\' for c in value):
        return False
    if value.startswith("https://"):
        return "/dns-query" in value
    host = value
    for prefix in ("tcp://", "udp://"):
        host = host.removeprefix(prefix)
    host = host.removeprefix("[").removesuffix("]")
    try:
        ipaddress.ip_address(host)
        return True
    except ValueError:
        return False


@dataclass(frozen=True)
class BpbSettings:
    # 1) Ranged TLS ClientHello fragmentation (finalmask "fragment").
    fragment_enabled: bool = False
    fragment_packets: str = "tlshello"
    fragment_length: BpbRange = BpbRange(100, 200)
    fragment_delay_ms: BpbRange = BpbRange(10, 20)
    fragment_max_split: BpbRange = BpbRange(0, 0)  # 0 = keep edge default
    # 2) UDP noise (native burst before connect; finalmask on UDP outbounds).
    udp_noise_enabled: bool = False
    udp_noise_count: int = 4
    udp_noise_size: BpbRange = BpbRange(40, 70)
    udp_noise_delay_ms: BpbRange = BpbRange(1, 5)
    udp_noise_reset_seconds: BpbRange = BpbRange(30, 60)
    # 3) Sanction bypass: sanctioned foreign services resolve via an
    #    anti-sanction DNS and route direct. Orthogonal to Iran-direct.
    sanction_enabled: bool = False
    sanction_dns: str = DEFAULT_SANCTION_DNS
    sanction_categories: frozenset = SANCTION_KEYS
    sanction_custom_domains: tuple = ()
    # 4) Block presets (geosite-guarded, see block_plan).
    block_ads: bool = False
    block_malware: bool = False
    block_phishing: bool = False
    # 5) Chain Proxy exit (dialerProxy through the main outbound).
    chain_enabled: bool = False
    chain_uri: str = ""

    @property
    def block_enabled(self) -> bool:
        return self.block_ads or self.block_malware or self.block_phishing

    @property
    def sanction_active(self) -> bool:
        return bool(self.sanction_enabled and
                    (self.sanction_categories or self.sanction_custom_domains))

    def sanction_domain_entries(self) -> list[str]:
        if not self.sanction_active:
            return []
        presets = [tag for key, tag in SANCTION_CATEGORIES
                   if key in self.sanction_categories]
        return presets + [f"domain:{d}" for d in self.sanction_custom_domains]

    def validated(self) -> "BpbSettings":
        packets = str(self.fragment_packets or "").strip().lower()
        dns = str(self.sanction_dns or "").strip()[:256]
        uri = str(self.chain_uri or "").strip()[:MAX_CHAIN_URI]
        scheme = uri.split("://", 1)[0].lower() if "://" in uri else ""
        domains = sorted({d for d in
                          (normalize_domain(x)
                           for x in self.sanction_custom_domains) if d})
        return replace(
            self,
            fragment_packets=packets if packets in FRAGMENT_PACKETS else "tlshello",
            fragment_length=self.fragment_length.validated(1, 2000),
            fragment_delay_ms=self.fragment_delay_ms.validated(0, 1000),
            fragment_max_split=self.fragment_max_split.validated(0, 1000),
            udp_noise_count=min(max(int(self.udp_noise_count), 1), MAX_NOISE_COUNT),
            udp_noise_size=self.udp_noise_size.validated(1, MAX_NOISE_SIZE),
            udp_noise_delay_ms=self.udp_noise_delay_ms.validated(0, 50),
            udp_noise_reset_seconds=self.udp_noise_reset_seconds.validated(5, 300),
            sanction_dns=dns if is_usable_dns_address(dns) else DEFAULT_SANCTION_DNS,
            sanction_categories=frozenset(self.sanction_categories) & SANCTION_KEYS,
            sanction_custom_domains=tuple(domains[:MAX_CUSTOM_DOMAINS]),
            chain_uri=uri if (uri and not any(c.isspace() for c in uri)
                              and scheme in CHAIN_SCHEMES) else "",
        )

    def to_json(self) -> dict:
        return {
            "fragment_enabled": self.fragment_enabled,
            "fragment_packets": self.fragment_packets,
            "fragment_length": self.fragment_length.to_json(),
            "fragment_delay_ms": self.fragment_delay_ms.to_json(),
            "fragment_max_split": self.fragment_max_split.to_json(),
            "udp_noise_enabled": self.udp_noise_enabled,
            "udp_noise_count": self.udp_noise_count,
            "udp_noise_size": self.udp_noise_size.to_json(),
            "udp_noise_delay_ms": self.udp_noise_delay_ms.to_json(),
            "udp_noise_reset_seconds": self.udp_noise_reset_seconds.to_json(),
            "sanction_enabled": self.sanction_enabled,
            "sanction_dns": self.sanction_dns,
            "sanction_categories": sorted(self.sanction_categories),
            "sanction_custom_domains": list(self.sanction_custom_domains),
            "block_ads": self.block_ads,
            "block_malware": self.block_malware,
            "block_phishing": self.block_phishing,
            "chain_enabled": self.chain_enabled,
            "chain_uri": self.chain_uri,
        }

    @classmethod
    def from_json(cls, raw: object) -> "BpbSettings":
        if not isinstance(raw, dict):
            return cls()
        d = cls()
        cats = raw.get("sanction_categories")
        domains = raw.get("sanction_custom_domains")
        return cls(
            fragment_enabled=bool(raw.get("fragment_enabled", False)),
            fragment_packets=str(raw.get("fragment_packets", "tlshello")),
            fragment_length=_range_or(raw.get("fragment_length"), d.fragment_length),
            fragment_delay_ms=_range_or(raw.get("fragment_delay_ms"), d.fragment_delay_ms),
            fragment_max_split=_range_or(raw.get("fragment_max_split"), d.fragment_max_split),
            udp_noise_enabled=bool(raw.get("udp_noise_enabled", False)),
            udp_noise_count=int(raw.get("udp_noise_count", 4) or 4),
            udp_noise_size=_range_or(raw.get("udp_noise_size"), d.udp_noise_size),
            udp_noise_delay_ms=_range_or(raw.get("udp_noise_delay_ms"), d.udp_noise_delay_ms),
            udp_noise_reset_seconds=_range_or(
                raw.get("udp_noise_reset_seconds"), d.udp_noise_reset_seconds),
            sanction_enabled=bool(raw.get("sanction_enabled", False)),
            sanction_dns=str(raw.get("sanction_dns", DEFAULT_SANCTION_DNS)),
            sanction_categories=frozenset(cats) if isinstance(cats, (list, tuple, set))
            else SANCTION_KEYS,
            sanction_custom_domains=tuple(domains) if isinstance(domains, (list, tuple))
            else (),
            block_ads=bool(raw.get("block_ads", False)),
            block_malware=bool(raw.get("block_malware", False)),
            block_phishing=bool(raw.get("block_phishing", False)),
            chain_enabled=bool(raw.get("chain_enabled", False)),
            chain_uri=str(raw.get("chain_uri", "")),
        ).validated()


class BpbStore:
    """App-private JSON store (Android BpbSettingsStore parity)."""

    def __init__(self, path: Path = STORE_FILE) -> None:
        self._path = Path(path)
        self._lock = threading.Lock()
        self._settings = BpbSettings()
        try:
            self._settings = BpbSettings.from_json(
                json.loads(self._path.read_text(encoding="utf-8")))
        except (OSError, ValueError):
            pass

    def snapshot(self) -> BpbSettings:
        with self._lock:
            return self._settings

    def update(self, settings: BpbSettings) -> BpbSettings:
        settings = settings.validated()
        with self._lock:
            self._settings = settings
            try:
                self._path.parent.mkdir(parents=True, exist_ok=True)
                tmp = self._path.with_suffix(".tmp")
                tmp.write_text(json.dumps(settings.to_json(),
                                          ensure_ascii=False, indent=1),
                               encoding="utf-8")
                try:
                    os.chmod(tmp, 0o600)  # chain URI credentials inside
                except OSError:
                    pass
                tmp.replace(self._path)
            except OSError:
                pass
        return settings


_STORE: BpbStore | None = None


def get_store() -> BpbStore:
    global _STORE
    if _STORE is None:
        _STORE = BpbStore()
    return _STORE


def settings() -> BpbSettings:
    return get_store().snapshot()


# --------------------------------------------------------------------------
# Geo category guard (Android BlockLists.categoryNames)
# --------------------------------------------------------------------------

def category_names(path: Path) -> set[str]:
    """Category codes in a geosite.dat/geoip.dat (protobuf field-1
    entries, each with field 1 = code). Empty set on any parse problem
    (fail-safe: emit no such rules instead of a config Xray rejects)."""
    try:
        data = Path(path).read_bytes()
    except OSError:
        return set()
    out: set[str] = set()
    i = 0
    n = len(data)

    def varint() -> int:
        nonlocal i
        result = shift = 0
        while i < n:
            byte = data[i]
            i += 1
            result |= (byte & 0x7F) << shift
            if not byte & 0x80:
                return result
            shift += 7
            if shift > 63:
                raise ValueError("varint")
        raise ValueError("eof")

    def skip(wire: int, end: int) -> None:
        nonlocal i
        if wire == 0:
            varint()
        elif wire == 1:
            i += 8
        elif wire == 5:
            i += 4
        elif wire == 2:
            length = varint()
            if length < 0 or i + length > end:
                raise ValueError("length")
            i += length
        else:
            raise ValueError(f"wire {wire}")
        if i > end:
            raise ValueError("overflow")

    try:
        while i < n:
            tag = varint()
            field_no, wire = tag >> 3, tag & 7
            if wire != 2 or field_no != 1:
                skip(wire, n)
                continue
            length = varint()
            if length < 0 or i + length > n:
                raise ValueError("length")
            end = i + length
            while i < end:
                inner = varint()
                inner_field, inner_wire = inner >> 3, inner & 7
                if inner_field == 1 and inner_wire == 2:
                    inner_len = varint()
                    if inner_len < 0 or i + inner_len > end:
                        raise ValueError("inner length")
                    code = data[i:i + inner_len].decode(
                        "utf-8", "replace").strip().lower()
                    if code:
                        out.add(code)
                    i += inner_len
                else:
                    skip(inner_wire, end)
            i = end
    except (ValueError, IndexError):
        return set()
    return out


@dataclass(frozen=True)
class BlockPlan:
    domain_entries: tuple = ()
    ip_entries: tuple = ()
    active: tuple = ()
    missing: tuple = ()

    @property
    def is_active(self) -> bool:
        return bool(self.domain_entries or self.ip_entries)


_plan_cache: dict = {}
_plan_lock = threading.Lock()


def block_plan(current: BpbSettings | None = None, *,
               geo_dir: Path | None = None,
               log: LogFn | None = None) -> BlockPlan:
    """Resolve block toggles against the bundled geo data (cached by
    dat size+mtime). Missing categories are logged, never emitted."""
    s = (current or settings()).validated()
    wanted = [preset for preset in BLOCK_PRESETS
              if {"ads": s.block_ads, "malware": s.block_malware,
                  "phishing": s.block_phishing}[preset[0]]]
    if not wanted:
        return BlockPlan()
    folder = Path(geo_dir) if geo_dir is not None else BIN
    geosite_file, geoip_file = folder / "geosite.dat", folder / "geoip.dat"

    def stamp(path: Path) -> str:
        try:
            st = path.stat()
            return f"{st.st_size}:{st.st_mtime_ns}"
        except OSError:
            return "missing"

    key = (",".join(p[0] for p in wanted), str(folder),
           stamp(geosite_file), stamp(geoip_file))
    with _plan_lock:
        cached = _plan_cache.get(key)
    if cached is not None:
        return cached
    geosite_cats = category_names(geosite_file)
    geoip_cats = category_names(geoip_file)
    domains: list[str] = []
    ips: list[str] = []
    active: list[str] = []
    missing: list[str] = []
    for preset, geosite, geoip in wanted:
        any_hit = False
        if geosite in geosite_cats:
            domains.append(f"geosite:{geosite}")
            any_hit = True
        if geoip and geoip in geoip_cats:
            ips.append(f"geoip:{geoip}")
            any_hit = True
        (active if any_hit else missing).append(preset)
    plan = BlockPlan(tuple(domains), tuple(ips), tuple(active), tuple(missing))
    with _plan_lock:
        _plan_cache.clear()
        _plan_cache[key] = plan
    if log is not None:
        if plan.is_active:
            note = (f" missing={','.join(missing)} (geo data has no such "
                    "category yet — update geo data in Settings)"
                    if missing else "")
            log(f"[BLOCK] active={','.join(active)}{note}")
        elif missing:
            log(f"[BLOCK] {','.join(missing)} unavailable: category absent "
                "from geo data — update geo data in Settings")
    return plan


def sanction_missing_categories(current: BpbSettings | None = None, *,
                                geo_dir: Path | None = None) -> list[str]:
    """Selected sanction preset keys absent from the bundled geosite.dat
    (same guard as Block: never emit a category Xray would reject)."""
    s = (current or settings()).validated()
    if not s.sanction_active:
        return []
    folder = Path(geo_dir) if geo_dir is not None else BIN
    cats = category_names(folder / "geosite.dat")
    if not cats:
        return []  # dat unreadable: keep Android behavior, Xray reports
    return [key for key, tag in SANCTION_CATEGORIES
            if key in s.sanction_categories
            and tag.removeprefix("geosite:") not in cats]


def _guarded_sanction_entries(s: BpbSettings,
                              geo_dir: Path | None = None) -> list[str]:
    entries = s.sanction_domain_entries()
    missing = set(sanction_missing_categories(s, geo_dir=geo_dir))
    if not missing:
        return entries
    drop = {tag for key, tag in SANCTION_CATEGORIES if key in missing}
    return [entry for entry in entries if entry not in drop]


# --------------------------------------------------------------------------
# Chain Proxy (Android ChainProxy)
# --------------------------------------------------------------------------

@dataclass(frozen=True)
class ChainPlan:
    outbound: dict = field(default_factory=dict)
    protocol_label: str = ""
    host: str = ""
    port: int = 0
    supports_udp: bool = True

    @property
    def is_active(self) -> bool:
        return bool(self.outbound)

    @property
    def endpoint_label(self) -> str:
        if not self.host:
            return self.protocol_label
        return f"{self.host}:{self.port}" if self.port else self.host

    def outbound_for(self, dialer_tag: str) -> dict | None:
        """Chain outbound retagged, dialing through ``dialer_tag``."""
        if not self.is_active:
            return None
        outbound = copy.deepcopy(self.outbound)
        outbound["tag"] = CHAIN_TAG
        outbound.pop("mux", None)
        stream = outbound.get("streamSettings")
        if not isinstance(stream, dict):
            stream = {}
            outbound["streamSettings"] = stream
        sockopt = stream.get("sockopt")
        if not isinstance(sockopt, dict):
            sockopt = {}
            stream["sockopt"] = sockopt
        sockopt["dialerProxy"] = dialer_tag
        sockopt.setdefault("domainStrategy", "UseIP")
        return outbound


def _parse_socks_http(uri: str, *, socks: bool) -> ChainPlan | None:
    try:
        parts = urllib.parse.urlsplit(uri)
        host = parts.hostname or ""
        port = parts.port or 0
    except ValueError:
        return None
    if not host or not (1 <= port <= 65535):
        return None
    user = urllib.parse.unquote(parts.username or "")
    password = urllib.parse.unquote(parts.password or "")
    server: dict = {"address": host, "port": port}
    if user:
        server["users"] = [{"user": user, "pass": password}]
    outbound: dict = {"tag": CHAIN_TAG,
                      "protocol": "socks" if socks else "http",
                      "settings": {"servers": [server]}}
    if not socks and uri.lower().startswith("https://"):
        outbound["streamSettings"] = {
            "network": "tcp", "security": "tls",
            "tlsSettings": {"serverName": host}}
    return ChainPlan(outbound, "SOCKS" if socks else "HTTP",
                     host, port, supports_udp=socks)


def parse_chain_uri(raw_uri: str) -> ChainPlan | None:
    """Parse one chain URI; None when unusable. Never logs the URI.
    VLESS/Trojan/VMess/SS/WireGuard reuse the TIP Panel parser."""
    uri = str(raw_uri or "").strip()
    if not uri or any(c.isspace() for c in uri):
        return None
    scheme = uri.split("://", 1)[0].lower() if "://" in uri else ""
    if scheme not in CHAIN_SCHEMES:
        return None
    if scheme in ("socks", "socks5", "socks5h"):
        return _parse_socks_http(uri, socks=True)
    if scheme in ("http", "https"):
        return _parse_socks_http(uri, socks=False)
    try:
        from .panel_engine import parse_payload
        result = parse_payload(uri, "chain")
    except Exception:
        return None
    if not result.configs:
        return None
    config = result.configs[0]
    return ChainPlan(copy.deepcopy(config.outbound), config.badge,
                     config.server_host, config.server_port,
                     supports_udp=True)


_chain_cache: dict = {}
_chain_lock = threading.Lock()


def chain_plan(current: BpbSettings | None = None, *,
               log: LogFn | None = None) -> ChainPlan:
    s = (current or settings()).validated()
    if not s.chain_enabled or not s.chain_uri:
        return ChainPlan()
    # Hash only: the URI (credentials) never enters logs or cache keys
    # that could be printed.
    key = hashlib.sha256(s.chain_uri.encode("utf-8")).hexdigest()
    with _chain_lock:
        cached = _chain_cache.get(key)
    if cached is not None:
        return cached
    plan = parse_chain_uri(s.chain_uri) or ChainPlan()
    with _chain_lock:
        _chain_cache.clear()
        _chain_cache[key] = plan
    if log is not None:
        if plan.is_active:
            log(f"[CHAIN] active={plan.protocol_label} "
                f"{plan.endpoint_label} udp={plan.supports_udp}")
        else:
            log("[CHAIN] stored chain link could not be parsed — "
                "connecting without the chain exit; check it in BPB settings")
    return plan


def masked_chain_label(current: BpbSettings | None = None) -> str:
    """UI-safe chain summary: badge + host:port, never credentials."""
    s = (current or settings()).validated()
    if not s.chain_uri:
        return ""
    plan = parse_chain_uri(s.chain_uri)
    if plan is None:
        return "—"
    return f"{plan.protocol_label} · {plan.endpoint_label}"


# --------------------------------------------------------------------------
# Finalmask builders (Android BpbXrayConfig)
# --------------------------------------------------------------------------

def fragment_finalmask(current: BpbSettings | None = None,
                       edge_max_split: int = 0) -> dict | None:
    s = (current or settings()).validated()
    if not s.fragment_enabled:
        return None
    max_split = (s.fragment_max_split.xray if s.fragment_max_split.max > 0
                 else str(int(edge_max_split)) if edge_max_split else "2-2")
    return {"tcp": [{"type": "fragment", "settings": {
        "packets": s.fragment_packets,
        "lengths": [s.fragment_length.xray],
        "delays": [s.fragment_delay_ms.xray],
        "maxSplit": max_split,
    }}]}


def udp_noise_finalmask(current: BpbSettings | None = None) -> dict | None:
    s = (current or settings()).validated()
    if not s.udp_noise_enabled:
        return None
    packet = {"rand": s.udp_noise_size.xray, "randRange": "0-255",
              "delay": s.udp_noise_delay_ms.xray}
    return {"udp": [{"type": "noise", "settings": {
        "reset": s.udp_noise_reset_seconds.xray,
        "noise": [dict(packet) for _ in range(s.udp_noise_count)],
    }}]}


def apply_fragment(stream: dict, security: str,
                   current: BpbSettings | None = None) -> bool:
    """Add the ranged fragment mask to a TLS outbound stream that does
    not already carry a finalmask (an existing proven mask — e.g. the
    MCI builtin mask — is left exactly as is)."""
    if security != "tls" or "finalmask" in stream:
        return False
    mask = fragment_finalmask(current)
    if not mask:
        return False
    stream["finalmask"] = mask
    return True


# --------------------------------------------------------------------------
# Routing / DNS hooks (panel_engine contract + engine.py reuse)
# --------------------------------------------------------------------------

def _inbound_list(inbound_tag: str | Sequence[str] | None) -> list[str]:
    if inbound_tag is None:
        return []
    if isinstance(inbound_tag, str):
        return [inbound_tag] if inbound_tag else []
    return [str(tag) for tag in inbound_tag if str(tag)]


def sanction_routing_rules(inbound_tag="socks-in",
                           current: BpbSettings | None = None,
                           *, geo_dir: Path | None = None) -> list[dict]:
    s = (current or settings()).validated()
    entries = _guarded_sanction_entries(s, geo_dir)
    if not entries:
        return []
    rules = [{"type": "field", "inboundTag": [SANCTION_DNS_TAG],
              "outboundTag": "direct"}]
    rule: dict = {"type": "field", "domain": entries,
                  "outboundTag": "direct"}
    inbounds = _inbound_list(inbound_tag)
    if inbounds:
        rule["inboundTag"] = inbounds
    rules.append(rule)
    return rules


def sanction_dns_servers(current: BpbSettings | None = None,
                         *, geo_dir: Path | None = None) -> list[dict]:
    s = (current or settings()).validated()
    entries = _guarded_sanction_entries(s, geo_dir)
    if not entries:
        return []
    return [{"tag": SANCTION_DNS_TAG, "address": s.sanction_dns,
             "domains": entries, "timeoutMs": 3000,
             "skipFallback": True, "finalQuery": True}]


def block_routing_rules(inbound_tag="socks-in",
                        current: BpbSettings | None = None,
                        *, geo_dir: Path | None = None,
                        log: LogFn | None = None) -> list[dict]:
    plan = block_plan(current, geo_dir=geo_dir, log=log)
    if not plan.is_active:
        return []
    rules: list[dict] = []
    if plan.domain_entries:
        rules.append({"type": "field", "inboundTag": [BLOCK_DNS_TAG],
                      "outboundTag": "block"})
    inbounds = _inbound_list(inbound_tag)
    if plan.domain_entries:
        rule: dict = {"type": "field", "domain": list(plan.domain_entries),
                      "outboundTag": "block"}
        if inbounds:
            rule["inboundTag"] = inbounds
        rules.append(rule)
    if plan.ip_entries:
        rule = {"type": "field", "ip": list(plan.ip_entries),
                "outboundTag": "block"}
        if inbounds:
            rule["inboundTag"] = inbounds
        rules.append(rule)
    return rules


def block_dns_servers(current: BpbSettings | None = None,
                      *, geo_dir: Path | None = None,
                      log: LogFn | None = None) -> list[dict]:
    plan = block_plan(current, geo_dir=geo_dir, log=log)
    if not plan.domain_entries:
        return []
    # Address is never dialed: the dns-block routing rule blackholes
    # its queries and skipFallback stops fallthrough to real resolvers.
    return [{"tag": BLOCK_DNS_TAG, "address": "1.1.1.1",
             "domains": list(plan.domain_entries), "timeoutMs": 1000,
             "skipFallback": True, "finalQuery": True}]


def chain_outbound(proxy_tag: str = "proxy",
                   current: BpbSettings | None = None,
                   *, log: LogFn | None = None) -> dict | None:
    return chain_plan(current, log=log).outbound_for(proxy_tag)


def chain_routing_rules(inbound_tag="socks-in", proxy_tag: str = "proxy",
                        current: BpbSettings | None = None,
                        *, log: LogFn | None = None) -> list[dict]:
    """Final user-traffic rules: TCP via chain-exit; UDP too, except
    HTTP chains (TCP-only) whose UDP stays on the main outbound."""
    plan = chain_plan(current, log=log)
    if not plan.is_active:
        return []
    inbounds = _inbound_list(inbound_tag) or ["socks-in"]
    udp_tag = CHAIN_TAG if plan.supports_udp else proxy_tag
    return [
        {"type": "field", "inboundTag": inbounds, "network": "tcp",
         "outboundTag": CHAIN_TAG},
        {"type": "field", "inboundTag": inbounds, "network": "udp",
         "outboundTag": udp_tag},
    ]


def dns_servers(current: BpbSettings | None = None,
                *, geo_dir: Path | None = None,
                log: LogFn | None = None) -> list[dict]:
    """Sanction + block DNS servers with a plain fallback resolver
    (only when at least one BPB DNS server exists; queries for other
    names must still resolve — Android splices these before its normal
    resolvers, Windows has none configured by default)."""
    servers = (sanction_dns_servers(current, geo_dir=geo_dir)
               + block_dns_servers(current, geo_dir=geo_dir, log=log))
    if not servers:
        return []
    servers.append({"address": "1.1.1.1", "timeoutMs": 3000,
                    "skipFallback": False})
    return servers


def apply_to_xray_config(config: dict, *, inbound_tags: Sequence[str],
                         main_tag: str = "proxy",
                         current: BpbSettings | None = None,
                         geo_dir: Path | None = None,
                         log: LogFn | None = None) -> dict:
    """Splice sanction/block/chain/DNS into a built Xray config.

    No-op (same dict, byte-identical) when every feature is off or
    inactive. Rule order mirrors Android: sanction after the caller's
    local/whitelist rules are already present, block after Iran-direct,
    chain as the final TCP/UDP rules; the DNS module keeps dialing
    through the main outbound (never the chain — resolving the chain's
    own hostname through itself would be circular).
    """
    s = (current or settings()).validated()
    sanction = sanction_routing_rules(inbound_tags, s, geo_dir=geo_dir)
    block = block_routing_rules(inbound_tags, s, geo_dir=geo_dir, log=log)
    plan = chain_plan(s, log=log)
    chain_rules = chain_routing_rules(inbound_tags, main_tag, s, log=log) \
        if plan.is_active else []
    servers = dns_servers(s, geo_dir=geo_dir, log=log)
    if not (sanction or block or chain_rules or servers):
        return config

    outbounds = config.setdefault("outbounds", [])
    tags = {str(o.get("tag") or "") for o in outbounds if isinstance(o, dict)}
    if chain_rules and CHAIN_TAG not in tags:
        outbound = plan.outbound_for(main_tag)
        if outbound is not None:
            index = next((i for i, o in enumerate(outbounds)
                          if isinstance(o, dict)
                          and o.get("tag") == main_tag), len(outbounds) - 1)
            outbounds.insert(index + 1, outbound)
    if "block" not in tags and block:
        outbounds.append({"tag": "block", "protocol": "blackhole",
                          "settings": {}})

    routing = config.setdefault("routing", {"domainStrategy": "AsIs",
                                            "rules": []})
    rules: list = routing.setdefault("rules", [])
    # DNS-module rules first (their inbound tags are exclusive), then
    # sanction, then the caller's rules, then block, then chain final.
    dns_rules = [r for r in sanction + block
                 if r.get("inboundTag") in ([SANCTION_DNS_TAG],
                                            [BLOCK_DNS_TAG])]
    sanction_rules = [r for r in sanction if r not in dns_rules]
    block_rules = [r for r in block if r not in dns_rules]
    if servers:
        dns_rules.append({"type": "field", "inboundTag": ["dns-query"],
                          "outboundTag": main_tag})
    # Keep caller bypass/local rules ahead of sanction (whitelist and
    # LAN keep priority, Android order); they are the leading rules
    # pointing at direct with process/ip matchers.
    head = 0
    while head < len(rules) and isinstance(rules[head], dict) and (
            "process" in rules[head]
            or (rules[head].get("outboundTag") == "direct"
                and "ip" in rules[head]
                and "domain" not in rules[head])):
        head += 1
    routing["rules"] = (dns_rules + rules[:head] + sanction_rules
                        + rules[head:] + block_rules + chain_rules)
    if servers:
        config["dns"] = {"servers": servers, "tag": "dns-query"}
    # Domain rules need the sniffed SNI/Host (routeOnly: destination
    # is never rewritten) — enable sniffing when BPB domain rules exist.
    if sanction_rules or block_rules:
        for inbound in config.get("inbounds", []):
            if isinstance(inbound, dict) and "sniffing" not in inbound:
                inbound["sniffing"] = {"enabled": True,
                                       "destOverride": ["http", "tls"],
                                       "routeOnly": True}
    return config


# --------------------------------------------------------------------------
# UDP noise burst (Android UdpNoiseMaker)
# --------------------------------------------------------------------------

_MAX_TOTAL_DELAY_MS = 600


def send_udp_noise_burst(host: str, port: int,
                         current: BpbSettings | None = None,
                         *, log: LogFn | None = None) -> int:
    """Bounded native noise burst before connect. IP-literal targets
    only (no DNS can stall connect), at most MAX_NOISE_COUNT packets
    of at most MAX_NOISE_SIZE bytes, total delay capped; every failure
    is swallowed — noise must never block or break connecting."""
    s = (current or settings()).validated()
    if not s.udp_noise_enabled or not (1 <= int(port) <= 65535):
        return 0
    literal = str(host or "").strip().removeprefix("[").removesuffix("]")
    try:
        address = ipaddress.ip_address(literal)
    except ValueError:
        return 0
    family = socket.AF_INET6 if address.version == 6 else socket.AF_INET
    sent = 0
    rng = random.SystemRandom()
    try:
        with socket.socket(family, socket.SOCK_DGRAM) as sock:
            budget_ms = _MAX_TOTAL_DELAY_MS
            for index in range(s.udp_noise_count):
                if index and budget_ms > 0:
                    delay = rng.randint(s.udp_noise_delay_ms.min,
                                        s.udp_noise_delay_ms.max)
                    delay = min(delay, budget_ms)
                    if delay > 0:
                        time.sleep(delay / 1000.0)
                        budget_ms -= delay
                size = rng.randint(s.udp_noise_size.min, s.udp_noise_size.max)
                sock.sendto(os.urandom(size), (str(address), int(port)))
                sent += 1
    except OSError as exc:
        if log is not None:
            log(f"[BPB] UDP noise burst stopped after {sent} packet(s): {exc}")
    if sent and log is not None:
        log(f"[BPB] UDP noise: {sent} packet(s) {s.udp_noise_size}B "
            f"to {host}:{port}")
    return sent


__all__ = [
    "BpbRange", "BpbSettings", "BpbStore", "BlockPlan", "ChainPlan",
    "SANCTION_CATEGORIES", "SANCTION_KEYS", "BLOCK_PRESETS",
    "DEFAULT_SANCTION_DNS", "FRAGMENT_PACKETS", "CHAIN_SCHEMES",
    "SANCTION_DNS_TAG", "BLOCK_DNS_TAG", "CHAIN_TAG",
    "get_store", "settings", "normalize_domain", "is_usable_dns_address",
    "category_names", "block_plan", "sanction_missing_categories",
    "parse_chain_uri", "chain_plan", "masked_chain_label",
    "fragment_finalmask", "udp_noise_finalmask", "apply_fragment",
    "sanction_routing_rules", "sanction_dns_servers",
    "block_routing_rules", "block_dns_servers",
    "chain_outbound", "chain_routing_rules", "dns_servers",
    "apply_to_xray_config", "send_udp_noise_burst",
]
