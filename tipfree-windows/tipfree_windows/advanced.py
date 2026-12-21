"""Pure, Qt-free advanced logic for TipFree Windows.

This module implements the testable core of the UAC feature gaps:
carrier/DPI classification, public-IP and ECH lookups, SNI finding,
Gene strategies, Xray profile/spoof handling, Clean-IP cache,
fragmentation, resolvers, Tor/PoW config building, LAN gateway
guards, reconnect watching, the step-by-step guide and backup
sanitising.  Nothing here imports Qt or touches the filesystem;
network access only happens through injectable ``opener`` callables
so every function is unit-testable offline.

Attribution: feature design follows Floxu1 UAC-SNI-Spoofer
(Windows GPL-3.0 / Android AGPL-3.0); code here is our own
implementation for TipsTopNetwork.
"""

from __future__ import annotations

import base64
import binascii
import copy
import hashlib
import ipaddress
import json
import re
import time
import urllib.parse
import urllib.request

__all__ = [
    "CARRIER_PROFILES", "operator_from_asn", "dpi_classify",
    "apply_carrier_profile",
    "PUBLIC_IP_SOURCES", "parse_public_ip_payload", "fetch_public_ip",
    "clear_public_ip_cache",
    "ECH_RESOLVERS", "parse_ech_doh", "EchCache", "fetch_ech_config",
    "decode_sni_source", "sni_maker", "SniFinder", "sni_lab_probe",
    "SAFE_GENE_OPS", "DANGEROUS_GENE_OPS", "validate_strategies",
    "GenePool", "apply_gene_ops",
    "SPOOF_METHODS", "spoof_plan", "edit_xray_uri", "redact_xray_uri",
    "XrayUri", "XrayProfileStore", "validate_reality", "validate_ech",
    "CleanIpCache",
    "FRAGMENT_VARIANTS", "fragment_plan", "split_client_hello",
    "parse_resolvers", "race_resolvers",
    "TOR_TRANSPORTS", "build_torrc", "torrc_extra_lines",
    "POW_RECIPES", "KEY_FETCH_METHODS", "pow_outer_config",
    "parse_arp_table", "lan_share_plan", "source_allowed",
    "ReconnectWatcher",
    "GUIDE_STEPS", "CoachState",
    "sanitize_engine_settings",
]

# ----------------------------------------------------------------------
# small helpers
# ----------------------------------------------------------------------

_DOMAIN_RE = re.compile(
    r"^(?=.{1,253}$)(?!-)[a-z0-9-]{1,63}(?<!-)"
    r"(\.(?!-)[a-z0-9-]{1,63}(?<!-))+$")


def _get(settings, key, default=None):
    if settings is None:
        return default
    if isinstance(settings, dict):
        return settings.get(key, default)
    return getattr(settings, key, default)


def _first(settings, keys, default=None):
    for key in keys:
        value = _get(settings, key, None)
        if value is not None and value != "":
            return value
    return default


def _as_dict(settings) -> dict:
    if settings is None:
        return {}
    if isinstance(settings, dict):
        return copy.deepcopy(settings)
    if hasattr(settings, "__dict__"):
        return copy.deepcopy(vars(settings))
    return {}


def _clamp_int(value, default, lo, hi) -> int:
    try:
        number = int(float(value))
    except (TypeError, ValueError):
        return default
    return max(lo, min(hi, number))


def _clamp_float(value, default, lo, hi) -> float:
    try:
        number = float(value)
    except (TypeError, ValueError):
        return default
    return max(lo, min(hi, number))


def _clean_domain(value) -> str:
    text = str(value or "").strip().lower()
    text = re.sub(r"^[a-z][a-z0-9+.-]*://", "", text)
    text = text.split("/")[0].split("?")[0].split("#")[0]
    text = text.split("@")[-1]
    if ":" in text:
        text = text.rsplit(":", 1)[0]
    return text.strip("*. ")


def _valid_domain(value) -> bool:
    return bool(_DOMAIN_RE.match(_clean_domain(value)))


def _no_newline(value, what="value") -> str:
    text = str(value).strip()
    if "\n" in text or "\r" in text:
        raise ValueError(f"{what} must not contain newlines")
    return text


def _fetch_json(opener, url, timeout, headers=None):
    """Fetch JSON through an injectable opener.

    ``opener(url, timeout=...)`` may return bytes, str, a dict, or a
    response object with ``read()``.  The default opener is
    :func:`urllib.request.urlopen` with a plain user agent.
    """
    if opener is None:
        request = urllib.request.Request(
            url, headers={"User-Agent": "TipFree/3.2",
                          **(headers or {})})
        with urllib.request.urlopen(request, timeout=timeout) as resp:
            raw = resp.read()
    else:
        try:
            raw = opener(url, timeout=timeout)
        except TypeError:
            raw = opener(url)
        if hasattr(raw, "read"):
            raw = raw.read()
    if isinstance(raw, dict):
        return raw
    if isinstance(raw, bytes):
        raw = raw.decode("utf-8", "replace")
    return json.loads(raw)


# ----------------------------------------------------------------------
# carrier / DPI
# ----------------------------------------------------------------------

_MCI_ASNS = {"197207", "58224"}        # MCI (Hamrah Aval), TCI/MCI ranges
_IRANCELL_ASNS = {"44244"}             # MTN Irancell
_MCI_WORDS = ("mci", "hamrah", "mobile communication company of iran",
              "همراه اول", "شرکت ارتباطات سیار")
_IRANCELL_WORDS = ("irancell", "mtn irancell", "ایرانسل")


def operator_from_asn(org="", asn="") -> str:
    """Classify an operator as ``'mci'``, ``'irancell'`` or ``'other'``.

    Accepts the org string and ASN in either order, a combined
    ``"AS44244 MTN Irancell"`` string, or a dict with org/asn keys.
    """
    if isinstance(org, dict):
        asn = org.get("asn", asn)
        org = org.get("org") or org.get("organization") or ""
    text = f"{org or ''} {asn or ''}".lower()
    numbers = set(re.findall(r"\b(?:as)?(\d{3,6})\b", text))
    if numbers & _IRANCELL_ASNS or any(w in text for w in _IRANCELL_WORDS):
        return "irancell"
    if numbers & _MCI_ASNS or any(w in text for w in _MCI_WORDS):
        return "mci"
    return "other"


def dpi_classify(fragment_ok, plain_ok, ech_ok) -> dict:
    """Classify DPI behaviour from three probe outcomes."""
    fragment_ok, plain_ok, ech_ok = (bool(fragment_ok), bool(plain_ok),
                                     bool(ech_ok))
    if plain_ok:
        kind, recommendation = "open", "plain"
    elif fragment_ok and ech_ok:
        kind, recommendation = "sni_dpi", "fragment_or_ech"
    elif fragment_ok:
        kind, recommendation = "sni_dpi_fragmentable", "fragment"
    elif ech_ok:
        kind, recommendation = "sni_dpi_ech_only", "ech"
    else:
        kind, recommendation = "hard_block", "tunnel"
    return {"kind": kind, "recommendation": recommendation,
            "fragment_ok": fragment_ok, "plain_ok": plain_ok,
            "ech_ok": ech_ok}


# Carrier overlays: plain data, deep-copied on every apply so one
# carrier's profile can never leak into another (isolated overlay).
CARRIER_PROFILES = {
    "mci": {
        "label": "MCI (Hamrah Aval)",
        "settings": {
            "carrier_profile": "mci",
            "fragment_variant": "sni", "fragment_length": 8,
            "fragment_delay_ms": 20, "fragment_max_split": 8,
            "spoof_method": "combined",
            "pow_recipe": "balanced", "pow_key_fetch": "fragment",
            "firewall_profile": "mci",
            "scan_mode": "balanced",
        },
        "engines": {
            "direct": {"fragment_variant": "sni", "fragment_length": 8,
                       "fragment_delay_ms": 20},
            "pow": {"recipe": "balanced", "key_fetch": "fragment"},
            "xray": {"spoof_method": "combined"},
        },
    },
    "irancell": {
        "label": "Irancell",
        "settings": {
            "carrier_profile": "irancell",
            "fragment_variant": "record", "fragment_length": 16,
            "fragment_delay_ms": 10, "fragment_max_split": 6,
            "spoof_method": "fragment",
            "pow_recipe": "fast", "pow_key_fetch": "direct",
            "firewall_profile": "irancell",
            "scan_mode": "fast",
        },
        "engines": {
            "direct": {"fragment_variant": "record",
                       "fragment_length": 16, "fragment_delay_ms": 10},
            "pow": {"recipe": "fast", "key_fetch": "direct"},
            "xray": {"spoof_method": "fragment"},
        },
    },
    "other": {"label": "Other", "settings": {"carrier_profile": "other"},
              "engines": {}},
    "auto": {"label": "Auto", "settings": {}, "engines": {}},
}


def apply_carrier_profile(settings, carrier) -> dict:
    """Return a new settings dict with the carrier overlay applied.

    The input is never mutated and the returned dict shares no
    mutable state with ``CARRIER_PROFILES`` or the input, so overlays
    stay isolated per carrier.  Nested per-engine dicts (``direct``,
    ``pow``, ``xray`` …) receive their engine slice of the profile.
    """
    carrier = str(carrier or "auto").lower()
    if carrier not in CARRIER_PROFILES:
        carrier = "other"
    profile = CARRIER_PROFILES[carrier]
    result = _as_dict(settings)
    result.update(copy.deepcopy(profile["settings"]))
    for engine, overlay in profile["engines"].items():
        if isinstance(result.get(engine), dict):
            merged = copy.deepcopy(result[engine])
            merged.update(copy.deepcopy(overlay))
            result[engine] = merged
    result["carrier_profile"] = carrier
    return result


# ----------------------------------------------------------------------
# public IP
# ----------------------------------------------------------------------

PUBLIC_IP_SOURCES = (
    ("ipwho.is", "https://ipwho.is/"),
    ("ipapi.co", "https://ipapi.co/json/"),
    ("freeipapi", "https://freeipapi.com/api/json"),
)

_PUBLIC_IP_CACHE: dict = {"at": 0.0, "value": None}


def _norm_asn(value) -> str:
    text = str(value or "").strip()
    match = re.search(r"(\d+)", text)
    return match.group(1) if match else ""


def parse_public_ip_payload(source, payload) -> dict:
    """Normalise one provider payload to ip/country/city/asn/org/tz."""
    if isinstance(payload, (str, bytes)):
        payload = json.loads(payload)
    if not isinstance(payload, dict):
        raise ValueError("public IP payload is not an object")
    if payload.get("success") is False or payload.get("error"):
        raise ValueError(f"{source} reported an error")
    connection = payload.get("connection") or {}
    timezone = payload.get("timezone") or payload.get("timeZone") or ""
    if isinstance(timezone, dict):
        timezone = timezone.get("id") or timezone.get("name") or ""
    ip = str(payload.get("ip") or payload.get("ipAddress")
             or payload.get("query") or "").strip()
    try:
        ip = str(ipaddress.ip_address(ip))
    except ValueError:
        raise ValueError(f"{source} returned no valid IP") from None
    return {
        "ip": ip,
        "country": str(payload.get("country") or payload.get("countryName")
                       or payload.get("country_name") or ""),
        "city": str(payload.get("city") or payload.get("cityName") or ""),
        "asn": _norm_asn(payload.get("asn") or connection.get("asn")
                         or payload.get("as")),
        "org": str(payload.get("org") or payload.get("organization")
                   or connection.get("org")
                   or payload.get("asnOrganization")
                   or payload.get("isp") or ""),
        "timezone": str(timezone),
        "source": str(source),
    }


def clear_public_ip_cache() -> None:
    _PUBLIC_IP_CACHE.update(at=0.0, value=None)


def fetch_public_ip(opener=None, timeout=5.0, use_cache=True,
                    cache_ttl=300.0, clock=time.time) -> dict:
    """Fetch public-IP info, trying each source until one answers.

    Results are cached in memory for ``cache_ttl`` seconds; a copy is
    returned so callers cannot poison the cache.
    """
    now = clock()
    if (use_cache and _PUBLIC_IP_CACHE["value"] is not None
            and now - _PUBLIC_IP_CACHE["at"] < cache_ttl):
        return dict(_PUBLIC_IP_CACHE["value"])
    errors = []
    for source, url in PUBLIC_IP_SOURCES:
        try:
            payload = _fetch_json(opener, url, timeout)
            info = parse_public_ip_payload(source, payload)
        except Exception as exc:  # try the next source
            errors.append(f"{source}: {exc}")
            continue
        _PUBLIC_IP_CACHE.update(at=now, value=dict(info))
        return dict(info)
    raise RuntimeError("public IP lookup failed (" + "; ".join(errors)
                       + ")")


# ----------------------------------------------------------------------
# ECH (Encrypted Client Hello) via DoH type-65
# ----------------------------------------------------------------------

ECH_RESOLVERS = (
    "https://cloudflare-dns.com/dns-query",
    "https://dns.google/resolve",
    "https://doh.dns.sb/dns-query",
)

_ECH_RE = re.compile(r'ech="?([A-Za-z0-9+/=_-]{16,})"?')


def parse_ech_doh(payload) -> str:
    """Extract the base64 ECHConfigList from a DoH JSON answer."""
    if isinstance(payload, (str, bytes)):
        try:
            payload = json.loads(payload)
        except (ValueError, UnicodeDecodeError):
            match = _ECH_RE.search(str(payload))
            return match.group(1) if match else ""
    if isinstance(payload, list):
        answers = payload
    elif isinstance(payload, dict):
        answers = payload.get("Answer") or payload.get("answer") or []
    else:
        return ""
    for answer in answers:
        if not isinstance(answer, dict):
            continue
        if answer.get("type") not in (65, "65", None):
            continue
        data = str(answer.get("data") or "")
        match = _ECH_RE.search(data)
        if match:
            return match.group(1)
        # Some resolvers return the bare base64 config list.
        token = data.strip().strip('"')
        if re.fullmatch(r"[A-Za-z0-9+/=_-]{24,}", token):
            return token
    return ""


class EchCache:
    """Small TTL cache for ECH configs (negative results cached too)."""

    def __init__(self, ttl=3600.0, clock=time.time):
        self.ttl = float(ttl)
        self._clock = clock
        self._entries: dict[str, tuple[float, str]] = {}

    def get(self, domain, now=None):
        entry = self._entries.get(_clean_domain(domain))
        if entry is None:
            return None
        expires, value = entry
        if (self._clock() if now is None else now) >= expires:
            self._entries.pop(_clean_domain(domain), None)
            return None
        return value

    def put(self, domain, config, ttl=None, now=None) -> None:
        at = self._clock() if now is None else now
        self._entries[_clean_domain(domain)] = (
            at + (self.ttl if ttl is None else float(ttl)),
            str(config or ""))

    def __contains__(self, domain) -> bool:
        return self.get(domain) is not None

    def clear(self) -> None:
        self._entries.clear()

    def prune(self, now=None) -> int:
        at = self._clock() if now is None else now
        dead = [k for k, (exp, _v) in self._entries.items() if at >= exp]
        for key in dead:
            del self._entries[key]
        return len(dead)


def fetch_ech_config(domain, opener=None, cache=None, timeout=5.0) -> str:
    """Fetch the ECH config for ``domain`` from DoH resolvers.

    Returns the base64 ECHConfigList, or ``""`` when no resolver
    publishes one.  Raises only when every resolver errors.
    """
    domain = _clean_domain(domain)
    if not _valid_domain(domain):
        raise ValueError(f"invalid domain: {domain!r}")
    if cache is not None:
        cached = cache.get(domain)
        if cached is not None:
            return cached
    errors = []
    for resolver in ECH_RESOLVERS:
        url = (f"{resolver}?name={urllib.parse.quote(domain)}&type=65")
        try:
            payload = _fetch_json(opener, url, timeout,
                                  headers={"Accept": "application/dns-json"})
        except Exception as exc:
            errors.append(f"{resolver}: {exc}")
            continue
        config = parse_ech_doh(payload)
        if config:
            if cache is not None:
                cache.put(domain, config)
            return config
    if errors and len(errors) == len(ECH_RESOLVERS):
        raise RuntimeError("ECH lookup failed (" + "; ".join(errors) + ")")
    if cache is not None:
        cache.put(domain, "")
    return ""


# ----------------------------------------------------------------------
# SNI source / maker / finder / lab
# ----------------------------------------------------------------------

def _b64_maybe(text: str) -> str | None:
    compact = re.sub(r"\s+", "", text)
    if len(compact) < 16 or not re.fullmatch(r"[A-Za-z0-9+/=_-]+", compact):
        return None
    padded = compact.replace("-", "+").replace("_", "/")
    padded += "=" * (-len(padded) % 4)
    try:
        decoded = base64.b64decode(padded, validate=False)
        return decoded.decode("utf-8")
    except (binascii.Error, UnicodeDecodeError, ValueError):
        return None


def decode_sni_source(text) -> list[str]:
    """Decode an SNI candidate source into a deduped domain list.

    Accepts a list, plain lines/commas, a JSON list or object, a
    base64 blob (standard or URL-safe) of any of those, URLs and
    ``host:port`` forms.  Invalid tokens are dropped.
    """
    if text is None:
        return []
    if isinstance(text, (list, tuple, set)):
        items: list = []
        for item in text:
            items.extend(decode_sni_source(item))
        return list(dict.fromkeys(items))
    if isinstance(text, dict):
        for key in ("sni", "snis", "domains", "candidates", "hosts"):
            if key in text:
                return decode_sni_source(text[key])
        return decode_sni_source(list(text.keys()))
    raw = str(text).strip()
    if not raw:
        return []
    if raw[0] in "[{":
        try:
            return decode_sni_source(json.loads(raw))
        except ValueError:
            pass
    if "." not in raw or re.fullmatch(r"[A-Za-z0-9+/=_-]+", raw):
        decoded = _b64_maybe(raw)
        if decoded and decoded.strip() != raw:
            found = decode_sni_source(decoded)
            if found:
                return found
    tokens = re.split(r"[\s,;|]+", urllib.parse.unquote(raw))
    result = []
    for token in tokens:
        domain = _clean_domain(token)
        if _valid_domain(domain) and domain not in result:
            result.append(domain)
    return result


def _tester_outcome(raw):
    """Normalise a tester return to (ms|None, country, error)."""
    if raw is None or raw is False:
        return None, "", ""
    if isinstance(raw, dict):
        if raw.get("ok") is False:
            return None, str(raw.get("country") or ""), str(
                raw.get("error") or "")
        ms = raw.get("ms", raw.get("latency_ms"))
        return (float(ms) if ms is not None else None,
                str(raw.get("country") or ""), str(raw.get("error") or ""))
    if isinstance(raw, (tuple, list)):
        ms = raw[0] if raw else None
        country = str(raw[1]) if len(raw) > 1 and raw[1] else ""
        return (float(ms) if ms is not None else None, country, "")
    if raw is True:
        return 0.0, "", ""
    return float(raw), "", ""


def _sni_score(ms) -> float:
    if ms is None:
        return 0.0
    return round(max(0.0, 1000.0 - float(ms)) / 10.0, 2)


def sni_maker(candidates, tester, country=None, limit=None) -> list[dict]:
    """Probe candidates and return healthy SNIs, fastest first.

    ``tester(sni)`` returns milliseconds, ``None`` for failure, or a
    dict/tuple carrying ms and optionally the exit country; when
    ``country`` is given and the tester reports a different country
    the candidate is dropped.
    """
    healthy = []
    for sni in decode_sni_source(candidates):
        try:
            ms, seen_country, _err = _tester_outcome(tester(sni))
        except Exception:
            continue
        if ms is None:
            continue
        if country and seen_country and \
                seen_country.upper() != str(country).upper():
            continue
        healthy.append({"sni": sni, "ms": float(ms),
                        "score": _sni_score(ms),
                        "country": seen_country.upper()})
    healthy.sort(key=lambda item: item["ms"])
    return healthy[:limit] if limit else healthy


class SniFinder:
    """Scored SNI memory: tags, fail streaks, demotion, 24h staleness.

    Two consecutive failures demote an SNI to the bottom of the
    ranking; a success clears the streak and the demotion.  Entries
    not refreshed within ``stale_after`` seconds (24h by default)
    are excluded from :meth:`rank` unless asked for.
    """

    def __init__(self, carrier="auto", stale_after=24 * 3600,
                 clock=time.time):
        self.carrier = str(carrier or "auto").lower()
        self.stale_after = float(stale_after)
        self._clock = clock
        self._entries: dict[str, dict] = {}

    def _entry(self, sni, now):
        sni = _clean_domain(sni)
        if not _valid_domain(sni):
            raise ValueError(f"invalid SNI: {sni!r}")
        entry = self._entries.get(sni)
        if entry is None:
            entry = {"sni": sni, "tag": "", "score": 0.0, "ms": None,
                     "fail_streak": 0, "demoted": False, "successes": 0,
                     "failures": 0, "country": "",
                     "carrier": self.carrier, "updated_at": now}
            self._entries[sni] = entry
        return entry

    def add(self, sni, tag="", country="", now=None) -> dict:
        entry = self._entry(sni, self._clock() if now is None else now)
        if tag:
            entry["tag"] = str(tag)
        if country:
            entry["country"] = str(country).upper()
        return dict(entry)

    def set_tag(self, sni, tag) -> dict:
        entry = self._entry(sni, self._clock())
        entry["tag"] = str(tag or "")
        return dict(entry)

    # ``tag`` as a verb alias, mirroring the UI wording.
    tag = set_tag

    def record(self, sni, ms=None, *, ok=None, tag=None, country="",
               now=None) -> dict:
        """Record one probe: ``ms`` number = success, ``None`` = fail."""
        at = self._clock() if now is None else now
        entry = self._entry(sni, at)
        if tag:
            entry["tag"] = str(tag)
        if country:
            entry["country"] = str(country).upper()
        success = (ms is not None) if ok is None else bool(ok)
        entry["updated_at"] = at
        if success:
            entry["successes"] += 1
            entry["fail_streak"] = 0
            entry["demoted"] = False
            if ms is not None:
                entry["ms"] = float(ms)
                fresh = _sni_score(ms)
                entry["score"] = round(
                    fresh if entry["successes"] == 1
                    else entry["score"] * 0.6 + fresh * 0.4, 2)
            else:
                entry["score"] = round(min(100.0, entry["score"] + 5), 2)
        else:
            entry["failures"] += 1
            entry["fail_streak"] += 1
            entry["score"] = round(max(0.0, entry["score"] - 15), 2)
            if entry["fail_streak"] >= 2:
                entry["demoted"] = True
        return dict(entry)

    def is_stale(self, entry, now=None) -> bool:
        at = self._clock() if now is None else now
        return at - entry["updated_at"] > self.stale_after

    def rank(self, now=None, include_stale=False, tag=None) -> list[dict]:
        at = self._clock() if now is None else now
        rows = []
        for entry in self._entries.values():
            if tag is not None and entry["tag"] != tag:
                continue
            stale = self.is_stale(entry, at)
            if stale and not include_stale:
                continue
            rows.append({**entry, "stale": stale})
        rows.sort(key=lambda r: (r["demoted"], -r["score"],
                                 r["ms"] if r["ms"] is not None else 1e9,
                                 r["sni"]))
        return rows

    def to_dict(self) -> dict:
        return {"carrier": self.carrier,
                "entries": copy.deepcopy(list(self._entries.values()))}

    @classmethod
    def from_dict(cls, data, clock=time.time) -> "SniFinder":
        data = data or {}
        finder = cls(carrier=data.get("carrier", "auto"), clock=clock)
        for entry in data.get("entries") or []:
            if isinstance(entry, dict) and _valid_domain(
                    entry.get("sni", "")):
                merged = finder._entry(entry["sni"],
                                       entry.get("updated_at", clock()))
                merged.update(copy.deepcopy(entry))
        return finder


def sni_lab_probe(domain, tester) -> dict:
    """One structured SNI Lab probe result (never raises)."""
    domain = _clean_domain(domain)
    result = {"domain": domain, "sni": domain, "ok": False, "ms": None,
              "score": 0.0, "country": "", "error": "",
              "verdict": "invalid"}
    if not _valid_domain(domain):
        result["error"] = "invalid domain"
        return result
    try:
        ms, country, error = _tester_outcome(tester(domain))
    except Exception as exc:
        result.update(error=str(exc)[:200], verdict="error")
        return result
    result["country"] = country.upper()
    result["error"] = error
    if ms is None:
        result["verdict"] = "blocked"
        return result
    result.update(ok=True, ms=float(ms), score=_sni_score(ms),
                  verdict="healthy" if ms < 800 else "slow")
    return result


# ----------------------------------------------------------------------
# Gene strategies
# ----------------------------------------------------------------------

SAFE_GENE_OPS = ("record_cut", "sni_cut", "tcp_frag", "delay")
DANGEROUS_GENE_OPS = ("inject_fake", "fake_packet", "rst_inject",
                      "overlap", "desync", "checksum_corrupt",
                      "ttl_manipulation", "sni_replace", "seq_overlap")

_OP_ALIASES = {"cut": "record_cut", "record": "record_cut",
               "sni": "sni_cut", "frag": "tcp_frag",
               "fragment": "tcp_frag", "sleep": "delay",
               "fake": "inject_fake", "rst": "rst_inject"}


def _norm_op(raw) -> dict:
    if isinstance(raw, str):
        raw = {"op": raw}
    if not isinstance(raw, dict):
        raise ValueError(f"gene op is not an object: {raw!r}")
    name = str(raw.get("op") or raw.get("type") or raw.get("name")
               or "").strip().lower()
    name = _OP_ALIASES.get(name, name)
    if name not in SAFE_GENE_OPS + DANGEROUS_GENE_OPS:
        raise ValueError(f"unknown gene op: {name!r}")
    op = {"op": name}
    if name in ("record_cut", "sni_cut"):
        op["offset"] = _clamp_int(
            raw.get("offset", raw.get("at", 1)), 1, 0, 65535)
    elif name == "tcp_frag":
        op["size"] = _clamp_int(raw.get("size", raw.get("length", 64)),
                                64, 1, 65535)
    elif name == "delay":
        op["ms"] = _clamp_int(raw.get("ms", raw.get("delay_ms", 10)),
                              10, 0, 5000)
    else:
        for key in ("offset", "size", "ms", "value"):
            if key in raw:
                op[key] = raw[key]
    return op


def validate_strategies(data) -> list[dict]:
    """Validate/normalise imported Gene strategies.

    Accepts a list, ``{"strategies": [...]}``, or a name→strategy
    mapping.  Each strategy needs a name and a non-empty ops list;
    unknown ops and malformed entries raise ``ValueError``.
    Dangerous ops validate here but are refused at apply time
    unless strict/expert mode is requested.
    """
    if isinstance(data, dict) and "strategies" in data:
        data = data["strategies"]
    if isinstance(data, dict):
        items = []
        for name, strategy in data.items():
            if isinstance(strategy, list):
                strategy = {"ops": strategy}
            if isinstance(strategy, dict):
                items.append({"name": name, **strategy})
        data = items
    if not isinstance(data, list):
        raise ValueError("gene strategies must be a list or object")
    result = []
    for index, strategy in enumerate(data):
        if not isinstance(strategy, dict):
            raise ValueError(f"strategy #{index} is not an object")
        name = str(strategy.get("name") or strategy.get("id")
                   or f"strategy-{index + 1}").strip()
        ops = strategy.get("ops") or strategy.get("operations")
        if not isinstance(ops, list) or not ops:
            raise ValueError(f"strategy {name!r} has no ops")
        result.append({
            "name": name,
            "ops": [_norm_op(op) for op in ops],
            "score": _clamp_float(strategy.get("score", 0), 0, 0, 100),
            "carrier": str(strategy.get("carrier") or ""),
            "country": str(strategy.get("country") or "").upper(),
            "trials": _clamp_int(strategy.get("trials", 0), 0, 0, 10 ** 9),
            "successes": _clamp_int(strategy.get("successes", 0), 0,
                                    0, 10 ** 9),
        })
    return result


class GenePool:
    """Import, learn from and rank Gene strategies."""

    def __init__(self, strategies=None):
        self._strategies: dict[str, dict] = {}
        if strategies:
            self.import_strategies(strategies)

    def import_strategies(self, data) -> int:
        """Import strategies; returns how many were added/replaced."""
        validated = validate_strategies(data)
        for strategy in validated:
            existing = self._strategies.get(strategy["name"])
            if existing and strategy["trials"] == 0:
                strategy["score"] = existing["score"]
                strategy["trials"] = existing["trials"]
                strategy["successes"] = existing["successes"]
            self._strategies[strategy["name"]] = strategy
        return len(validated)

    def record(self, name, ok=True, *, ms=None, score=None) -> dict:
        """Record a trial outcome and update the strategy score."""
        if isinstance(name, dict):
            self.import_strategies([name])
            name = name.get("name") or name.get("id")
        strategy = self._strategies.get(str(name))
        if strategy is None:
            raise KeyError(f"unknown gene strategy: {name!r}")
        strategy["trials"] += 1
        if ok:
            strategy["successes"] += 1
        if score is not None:
            fresh = _clamp_float(score, 0, 0, 100)
        elif ms is not None and ok:
            fresh = _sni_score(ms)
        else:
            fresh = 90.0 if ok else 0.0
        weight = 1.0 if strategy["trials"] == 1 else 0.35
        strategy["score"] = round(
            strategy["score"] * (1 - weight) + fresh * weight, 2)
        return copy.deepcopy(strategy)

    # Learning is recording an outcome against a known strategy.
    learn = record

    def strategies(self, carrier=None, country=None) -> list[dict]:
        rows = [copy.deepcopy(s) for s in self._strategies.values()
                if (not carrier or s["carrier"] in ("", carrier))
                and (not country or s["country"] in
                     ("", str(country).upper()))]
        rows.sort(key=lambda s: (-s["score"], s["name"]))
        return rows

    def best(self, carrier=None, country=None):
        rows = self.strategies(carrier=carrier, country=country)
        return rows[0] if rows else None

    def __len__(self) -> int:
        return len(self._strategies)

    def to_dict(self) -> dict:
        return {"strategies": self.strategies()}

    @classmethod
    def from_dict(cls, data) -> "GenePool":
        pool = cls()
        if data:
            pool.import_strategies(data)
        return pool


def _sni_span(data: bytes):
    """Locate the SNI hostname span inside a TLS ClientHello."""
    try:
        pos = 0
        if len(data) >= 5 and data[0] == 0x16:      # TLS record header
            pos = 5
        if data[pos] != 0x01:                        # ClientHello
            return None
        pos += 4 + 2 + 32                            # hs hdr, ver, random
        pos += 1 + data[pos]                         # session id
        pos += 2 + int.from_bytes(data[pos:pos + 2], "big")
        pos += 1 + data[pos]                         # compression
        ext_end = pos + 2 + int.from_bytes(data[pos:pos + 2], "big")
        pos += 2
        while pos + 4 <= min(ext_end, len(data)):
            ext_type = int.from_bytes(data[pos:pos + 2], "big")
            ext_len = int.from_bytes(data[pos + 2:pos + 4], "big")
            body = pos + 4
            if ext_type == 0:                        # server_name
                p = body + 2                         # list length
                if data[p] != 0:
                    return None
                name_len = int.from_bytes(data[p + 1:p + 3], "big")
                start = p + 3
                return start, start + name_len
            pos = body + ext_len
    except (IndexError, ValueError):
        return None
    return None


def _cut_chunks(chunks, offset):
    out, seen = [], 0
    for chunk in chunks:
        if seen < offset < seen + len(chunk):
            cut = offset - seen
            out.extend([chunk[:cut], chunk[cut:]])
        else:
            out.append(chunk)
        seen += len(chunk)
    return [c for c in out if c]


def apply_gene_ops(client_hello: bytes, ops, strict=False) -> dict:
    """Apply Gene ops to a ClientHello, returning chunks + delay.

    Only the safe ops (``record_cut``, ``sni_cut``, ``tcp_frag``,
    ``delay``) ever transform bytes.  Dangerous ops are rejected
    with ``ValueError`` unless ``strict`` (expert) mode is set, in
    which case they are reported under ``skipped`` and still never
    executed by this pure layer.  Unknown ops always raise.
    """
    data = bytes(client_hello or b"")
    normalised = [_norm_op(op) for op in (ops or [])]
    chunks = [data] if data else []
    delay_ms, applied, skipped = 0, [], []
    span = _sni_span(data)
    for op in normalised:
        name = op["op"]
        if name in DANGEROUS_GENE_OPS:
            if not strict:
                raise ValueError(
                    f"dangerous gene op {name!r} refused without "
                    "strict/expert mode")
            skipped.append(name)
            continue
        if name == "delay":
            delay_ms += op["ms"]
        elif name == "record_cut":
            chunks = _cut_chunks(chunks, op["offset"])
        elif name == "sni_cut":
            base = span[0] if span else max(0, len(data) // 2)
            chunks = _cut_chunks(chunks, base + op["offset"])
        elif name == "tcp_frag":
            size = op["size"]
            chunks = [piece for chunk in chunks
                      for piece in (chunk[i:i + size]
                                    for i in range(0, len(chunk), size))]
        applied.append(name)
    return {"chunks": chunks, "delay_ms": min(delay_ms, 10000),
            "ops_applied": applied, "skipped": skipped}


# ----------------------------------------------------------------------
# Xray spoof / URI editing / profiles
# ----------------------------------------------------------------------

SPOOF_METHODS = ("none", "fragment", "ech", "fake_sni", "combined")

_XRAY_SCHEMES = ("vless", "vmess", "trojan", "ss")
_URI_FIELD_MAP = {           # public field -> query parameter
    "network": "type", "security": "security", "flow": "flow",
    "alpn": "alpn", "fp": "fp", "pbk": "pbk", "sid": "sid",
    "spx": "spx", "ech": "ech", "host": "host", "path": "path",
    "sni": "sni", "type": "type", "header_type": "headerType",
    "service_name": "serviceName", "mode": "mode",
}
_VMESS_FIELD_MAP = {
    "network": "net", "host": "host", "path": "path", "sni": "sni",
    "alpn": "alpn", "fp": "fp", "name": "ps", "type": "type",
    "header_type": "type",
}


class XrayUri(str):
    """An Xray URI string whose repr never leaks the credential."""

    __slots__ = ()

    def __repr__(self) -> str:
        return f"XrayUri({redact_xray_uri(str(self))!r})"


def redact_xray_uri(uri) -> str:
    text = str(uri or "")
    scheme, sep, rest = text.partition("://")
    if not sep:
        return "***" if text else ""
    if scheme.lower() == "vmess":
        return "vmess://***"
    if "@" in rest:
        rest = "***@" + rest.rsplit("@", 1)[1]
    return f"{scheme}://{rest}"


def spoof_plan(method, fake_sni, ech="", fragment=None) -> dict:
    """Build the SNI-spoof plan consumed by the Xray coordinator."""
    method = str(method or "none").strip().lower()
    if method == "auto":
        # Stored default in older builds; auto = the combined plan
        # (fragment + fake SNI + ECH when configured), never an
        # error that kills Xray before it starts (3.2.9 log).
        method = "combined"
    if method not in SPOOF_METHODS:
        raise ValueError(f"unknown spoof method: {method!r}")
    fake = _clean_domain(fake_sni)
    if fake and not _valid_domain(fake):
        raise ValueError(f"invalid fake SNI: {fake_sni!r}")
    ech = str(ech or "").strip()
    if ech and not validate_ech(ech)["ok"]:
        raise ValueError("invalid ECH config")
    want_fragment = method in ("fragment", "combined") \
        if fragment is None else bool(fragment)
    if isinstance(fragment, dict):
        frag = fragment_plan(fragment)
    elif want_fragment:
        frag = fragment_plan({"fragment_variant": "sni",
                              "fragment_length": 8,
                              "fragment_delay_ms": 10,
                              "fragment_max_split": 8})
    else:
        frag = None
    return {
        "method": method,
        "fake_sni": fake if method in ("fake_sni", "combined") else "",
        "ech": ech if method in ("ech", "combined") else "",
        "fragment": frag,
    }


def _b64_encode(raw: bytes) -> str:
    return base64.b64encode(raw).decode("ascii")


def edit_xray_uri(uri, **fields) -> XrayUri:
    """Edit fields of a VLESS/Trojan/SS/VMess URI.

    Editable: network, security, flow, alpn, fp, pbk, sid, spx, ech,
    host, path, sni, name (plus type/header_type/service_name/mode).
    Passing ``None`` or ``""`` removes the field.  The result is a
    ``str`` subclass whose ``repr`` redacts the credential.
    """
    text = str(uri or "").strip()
    scheme = text.split("://", 1)[0].lower() if "://" in text else ""
    if scheme not in _XRAY_SCHEMES:
        raise ValueError(f"unsupported Xray URI scheme: {scheme!r}")
    unknown = set(fields) - set(_URI_FIELD_MAP) - {"name"}
    if unknown:
        raise ValueError(f"unknown Xray URI fields: {sorted(unknown)}")

    if scheme == "vmess":
        payload = json.loads(_b64_maybe(text.split("://", 1)[1])
                             or "{}")
        if not isinstance(payload, dict) or not payload.get("add"):
            raise ValueError("invalid VMess URI")
        for field, value in fields.items():
            if field == "security":
                payload["tls"] = "" if value in (None, "", "none") \
                    else str(value)
            elif field in _VMESS_FIELD_MAP:
                key = _VMESS_FIELD_MAP[field]
                if value in (None, ""):
                    payload.pop(key, None)
                else:
                    payload[key] = str(value)
            else:
                raise ValueError(
                    f"field {field!r} is not editable on VMess")
        encoded = _b64_encode(json.dumps(payload).encode("utf-8"))
        return XrayUri(f"vmess://{encoded}")

    parsed = urllib.parse.urlparse(text)
    if not parsed.hostname or not parsed.port:
        raise ValueError("Xray URI needs host and port")
    params = dict(urllib.parse.parse_qsl(parsed.query,
                                         keep_blank_values=True))
    name = urllib.parse.unquote(parsed.fragment or "")
    for field, value in fields.items():
        if field == "name":
            name = "" if value is None else str(value)
            continue
        key = _URI_FIELD_MAP[field]
        if value in (None, ""):
            params.pop(key, None)
        else:
            params[key] = str(value)
    query = urllib.parse.urlencode(params, quote_via=urllib.parse.quote)
    rebuilt = urllib.parse.urlunparse((
        scheme, parsed.netloc, parsed.path, "", query,
        urllib.parse.quote(name, safe="")))
    return XrayUri(rebuilt)


def validate_ech(ech) -> dict:
    """Validate a base64 ECHConfigList (length-prefixed)."""
    text = str(ech or "").strip()
    if not text:
        return {"ok": False, "errors": ["empty ECH config"]}
    padded = text.replace("-", "+").replace("_", "/")
    padded += "=" * (-len(padded) % 4)
    try:
        raw = base64.b64decode(padded, validate=True)
    except (binascii.Error, ValueError):
        return {"ok": False, "errors": ["ECH config is not base64"]}
    errors = []
    if len(raw) < 4:
        errors.append("ECH config too short")
    elif int.from_bytes(raw[:2], "big") != len(raw) - 2:
        errors.append("ECH config length prefix mismatch")
    return {"ok": not errors, "errors": errors}


def validate_reality(params) -> dict:
    """Validate REALITY parameters from a dict or an Xray URI."""
    if isinstance(params, str):
        query = urllib.parse.urlparse(params).query
        params = dict(urllib.parse.parse_qsl(query))
    params = dict(params or {})
    errors = []
    if str(params.get("security") or "").lower() != "reality":
        errors.append("security is not reality")
    pbk = str(params.get("pbk") or "")
    padded = pbk.replace("-", "+").replace("_", "/")
    padded += "=" * (-len(padded) % 4)
    try:
        key_ok = len(base64.b64decode(padded, validate=True)) == 32
    except (binascii.Error, ValueError):
        key_ok = False
    if not key_ok:
        errors.append("pbk must be a 32-byte base64url public key")
    sid = str(params.get("sid") or "")
    if sid and (len(sid) % 2 or len(sid) > 16
                or not re.fullmatch(r"[0-9a-fA-F]+", sid)):
        errors.append("sid must be even-length hex, at most 16 chars")
    if not _valid_domain(params.get("sni") or ""):
        errors.append("reality needs a valid sni")
    flow = str(params.get("flow") or "")
    if flow and flow != "xtls-rprx-vision":
        errors.append(f"unsupported flow: {flow}")
    if flow and str(params.get("type") or params.get("network")
                    or "tcp") not in ("tcp", "raw", ""):
        errors.append("xtls-rprx-vision requires tcp/raw network")
    ech = params.get("ech")
    if ech and not validate_ech(ech)["ok"]:
        errors.append("invalid ech config")
    return {"ok": not errors, "errors": errors}


def _xray_uri_name(uri: str) -> str:
    scheme = uri.split("://", 1)[0].lower()
    if scheme == "vmess":
        try:
            payload = json.loads(_b64_maybe(uri.split("://", 1)[1])
                                 or "{}")
            return str(payload.get("ps") or "vmess profile")
        except ValueError:
            return "vmess profile"
    fragment = urllib.parse.urlparse(uri).fragment
    return urllib.parse.unquote(fragment) or f"{scheme} profile"


class XrayProfileStore:
    """Profile list logic over plain dicts (add/update/remove/…).

    Profiles are ``{name, uri, protocol, bookmarked,
    verified_country}`` dicts.  Mutators return the full updated
    list (deep-copied) so callers can persist it directly, matching
    the UI contract ``XrayProfileStore(profiles).add(uri) -> list``.
    The store repr shows counts only, never a credential.
    """

    def __init__(self, profiles=None):
        self._profiles: list[dict] = []
        for item in profiles or []:
            if isinstance(item, str):
                item = {"uri": item}
            if isinstance(item, dict) and item.get("uri"):
                self._profiles.append(self._normalise(item))

    @staticmethod
    def _normalise(item: dict) -> dict:
        uri = str(item["uri"]).strip()
        scheme = uri.split("://", 1)[0].lower() if "://" in uri else ""
        return {
            "name": str(item.get("name") or item.get("label")
                        or _xray_uri_name(uri)),
            "uri": uri,
            "protocol": str(item.get("protocol") or scheme),
            "bookmarked": bool(item.get("bookmarked")
                               or item.get("bookmark")),
            "verified_country": str(
                item.get("verified_country") or "").upper(),
        }

    def __repr__(self) -> str:
        return f"XrayProfileStore({len(self._profiles)} profiles)"

    def __len__(self) -> int:
        return len(self._profiles)

    def list(self, bookmarked=None, verified_country=None) -> list[dict]:
        rows = copy.deepcopy(self._profiles)
        if bookmarked is not None:
            rows = [r for r in rows if r["bookmarked"] == bool(bookmarked)]
        if verified_country:
            rows = [r for r in rows if r["verified_country"]
                    == str(verified_country).upper()]
        return rows

    def _find(self, identifier) -> int:
        if isinstance(identifier, int):
            if -len(self._profiles) <= identifier < len(self._profiles):
                return identifier % len(self._profiles)
            raise KeyError(f"profile index out of range: {identifier}")
        text = str(identifier)
        for index, profile in enumerate(self._profiles):
            if text in (profile["uri"], profile["name"]):
                return index
        raise KeyError(f"unknown Xray profile: {redact_xray_uri(text)}")

    def add(self, uri, name=None) -> list[dict]:
        uri = str(uri or "").strip()
        scheme = uri.split("://", 1)[0].lower() if "://" in uri else ""
        if scheme not in _XRAY_SCHEMES:
            raise ValueError(f"unsupported Xray URI scheme: {scheme!r}")
        # Validate structure without keeping the edited copy.
        edit_xray_uri(uri)
        for profile in self._profiles:
            if profile["uri"] == uri:
                if name:
                    profile["name"] = str(name)
                return self.list()
        self._profiles.append(self._normalise(
            {"uri": uri, "name": name or _xray_uri_name(uri)}))
        return self.list()

    def update(self, identifier, fields=None, **kwargs) -> list[dict]:
        profile = self._profiles[self._find(identifier)]
        changes = {**(fields or {}), **kwargs}
        uri_fields = {k: v for k, v in changes.items()
                      if k in _URI_FIELD_MAP or k == "name"}
        if uri_fields:
            profile["uri"] = str(edit_xray_uri(profile["uri"],
                                               **uri_fields))
        if "uri" in changes:
            profile["uri"] = str(changes["uri"])
            profile["protocol"] = profile["uri"].split("://", 1)[0].lower()
        if "name" in changes:
            profile["name"] = str(changes["name"])
        if "bookmarked" in changes:
            profile["bookmarked"] = bool(changes["bookmarked"])
        if "verified_country" in changes:
            profile["verified_country"] = str(
                changes["verified_country"] or "").upper()
        return self.list()

    def remove(self, identifier) -> list[dict]:
        del self._profiles[self._find(identifier)]
        return self.list()

    def bookmark(self, identifier, value=True) -> list[dict]:
        self._profiles[self._find(identifier)]["bookmarked"] = bool(value)
        return self.list()

    def verified_country(self, identifier, country=None):
        """Get the verified country, or set it and return the list."""
        profile = self._profiles[self._find(identifier)]
        if country is None:
            return profile["verified_country"]
        profile["verified_country"] = str(country).upper()
        return self.list()

    def set_verified_country(self, identifier, country) -> list[dict]:
        return self.verified_country(identifier, country)

    def to_dict(self) -> dict:
        return {"profiles": self.list()}

    @classmethod
    def from_dict(cls, data) -> "XrayProfileStore":
        if isinstance(data, dict):
            data = data.get("profiles") or []
        return cls(data)


# ----------------------------------------------------------------------
# Clean-IP cache (per carrier, cooldown, capped)
# ----------------------------------------------------------------------

class CleanIpCache:
    """Per-carrier clean-peer memory.

    Three consecutive failures put a peer in a 30-minute cooldown;
    each carrier keeps at most 60 peers (lowest score evicted).
    ``ordered`` merges session, gene, cached-clean and normal
    candidates in that priority, skipping cooled-down peers.
    """

    CAP = 60
    COOLDOWN = 30 * 60
    FAIL_LIMIT = 3

    def __init__(self, data=None, cap=CAP, cooldown=COOLDOWN,
                 clock=time.time):
        self.cap = int(cap)
        self.cooldown = float(cooldown)
        self._clock = clock
        self._carriers: dict[str, dict[str, dict]] = {}
        if data:
            self._load(data)

    # -- persistence -------------------------------------------------
    def _load(self, data) -> None:
        if isinstance(data, dict) and "carriers" in data:
            data = data["carriers"]
        if not isinstance(data, dict):
            return
        for carrier, peers in data.items():
            bucket = self._carriers.setdefault(str(carrier).lower(), {})
            if isinstance(peers, dict):
                items = peers.items()
            elif isinstance(peers, list):
                items = [(p, {}) if isinstance(p, str)
                         else (p.get("peer", ""), p) for p in peers
                         if isinstance(p, (str, dict))]
            else:
                continue
            for peer, entry in items:
                peer = str(peer or "").strip()
                if not self._valid_peer(peer):
                    continue
                entry = entry if isinstance(entry, dict) else {}
                bucket[peer] = {
                    "peer": peer,
                    "successes": _clamp_int(entry.get("successes", 0),
                                            0, 0, 10 ** 9),
                    "failures": _clamp_int(entry.get("failures", 0),
                                           0, 0, 10 ** 9),
                    "fail_streak": _clamp_int(entry.get("fail_streak", 0),
                                              0, 0, 10 ** 9),
                    "score": _clamp_float(entry.get("score", 0), 0,
                                          -1000, 1000),
                    "source": str(entry.get("source") or "clean"),
                    "last_success": entry.get("last_success"),
                    "last_failure": entry.get("last_failure"),
                    "cooldown_until": entry.get("cooldown_until") or 0,
                    "updated_at": entry.get("updated_at") or 0,
                }
            self._trim(str(carrier).lower())

    @classmethod
    def from_dict(cls, data, clock=time.time) -> "CleanIpCache":
        return cls(data or {}, clock=clock)

    def to_dict(self) -> dict:
        return {"carriers": copy.deepcopy(self._carriers)}

    # -- internals ---------------------------------------------------
    @staticmethod
    def _valid_peer(peer) -> bool:
        try:
            ipaddress.ip_address(str(peer).strip())
            return True
        except ValueError:
            return False

    def _bucket(self, carrier) -> dict:
        return self._carriers.setdefault(str(carrier or "auto").lower(),
                                         {})

    def _trim(self, carrier) -> None:
        bucket = self._carriers.get(carrier, {})
        while len(bucket) > self.cap:
            worst = min(bucket.values(),
                        key=lambda e: (e["score"], e["updated_at"]))
            del bucket[worst["peer"]]

    def _entry(self, carrier, peer, now, source="clean"):
        peer = str(peer or "").strip()
        if not self._valid_peer(peer):
            raise ValueError(f"invalid clean-IP peer: {peer!r}")
        bucket = self._bucket(carrier)
        entry = bucket.get(peer)
        if entry is None:
            entry = {"peer": peer, "successes": 0, "failures": 0,
                     "fail_streak": 0, "score": 0.0, "source": source,
                     "last_success": None, "last_failure": None,
                     "cooldown_until": 0, "updated_at": now}
            bucket[peer] = entry
        return entry

    # -- public API --------------------------------------------------
    def add(self, carrier, peer=None, source="clean", now=None) -> dict:
        if peer is None:            # add(peer) shorthand
            carrier, peer = "auto", carrier
        at = self._clock() if now is None else now
        entry = self._entry(carrier, peer, at, source)
        entry["source"] = source
        entry["updated_at"] = at
        self._trim(str(carrier or "auto").lower())
        return dict(entry)

    def record_success(self, carrier, peer, now=None) -> dict:
        at = self._clock() if now is None else now
        entry = self._entry(carrier, peer, at)
        entry.update(successes=entry["successes"] + 1, fail_streak=0,
                     cooldown_until=0, last_success=at, updated_at=at)
        entry["score"] = round(min(100.0, entry["score"] + 10), 2)
        self._trim(str(carrier or "auto").lower())
        return dict(entry)

    def record_failure(self, carrier, peer, now=None) -> dict:
        at = self._clock() if now is None else now
        entry = self._entry(carrier, peer, at)
        entry.update(failures=entry["failures"] + 1,
                     fail_streak=entry["fail_streak"] + 1,
                     last_failure=at, updated_at=at)
        entry["score"] = round(max(-100.0, entry["score"] - 15), 2)
        if entry["fail_streak"] >= self.FAIL_LIMIT:
            entry["cooldown_until"] = at + self.cooldown
        self._trim(str(carrier or "auto").lower())
        return dict(entry)

    def in_cooldown(self, carrier, peer, now=None) -> bool:
        at = self._clock() if now is None else now
        entry = self._carriers.get(str(carrier or "auto").lower(),
                                   {}).get(str(peer))
        return bool(entry and entry["cooldown_until"] > at)

    def ordered(self, carrier="auto", session=None, gene=None,
                clean=None, normal=None, now=None) -> list[str]:
        """Candidate peers: session > gene > cached clean > normal.

        Also accepts ``ordered(session, gene, clean, normal)`` with
        four lists.  Cooled-down and invalid peers are skipped,
        duplicates removed, result capped at 60.
        """
        if isinstance(carrier, (list, tuple)):
            session, gene, clean, normal = carrier, session, gene, clean
            carrier = "auto"
        at = self._clock() if now is None else now
        bucket = self._carriers.get(str(carrier or "auto").lower(), {})
        cached = [e["peer"] for e in sorted(
            bucket.values(),
            key=lambda e: (-e["score"], -(e["last_success"] or 0),
                           e["peer"]))
            if e["cooldown_until"] <= at]
        cooled = {p for p, e in bucket.items()
                  if e["cooldown_until"] > at}
        result: list[str] = []
        for group in (session, gene, clean, cached, normal):
            for peer in group or []:
                peer = str(peer).strip()
                if (peer and peer not in result and peer not in cooled
                        and self._valid_peer(peer)):
                    result.append(peer)
        return result[:self.cap]


# ----------------------------------------------------------------------
# fragmentation + resolvers
# ----------------------------------------------------------------------

FRAGMENT_VARIANTS = ("sni", "record", "tcp", "fixed", "random")


def _norm_stage(raw) -> dict:
    if isinstance(raw, (list, tuple)):
        raw = {"variant": raw[0] if raw else "sni",
               "length": raw[1] if len(raw) > 1 else 8,
               "delay_ms": raw[2] if len(raw) > 2 else 0,
               "max_split": raw[3] if len(raw) > 3 else 8}
    if not isinstance(raw, dict):
        raise ValueError(f"fragment stage is not an object: {raw!r}")
    variant = str(raw.get("variant") or raw.get("mode") or "sni").lower()
    if variant not in FRAGMENT_VARIANTS:
        raise ValueError(f"unknown fragment variant: {variant!r}")
    length = raw.get("length", raw.get("size", 8))
    length_range = None
    if isinstance(length, (list, tuple)):
        if len(length) != 2:
            raise ValueError("fragment length range needs [min, max]")
        try:
            lo, hi = int(length[0]), int(length[1])
        except (TypeError, ValueError):
            raise ValueError(
                "fragment length range must be integers") from None
        if not 1 <= lo <= hi <= 1500:
            raise ValueError(
                "fragment length range out of range 1..1500")
        length, length_range = lo, [lo, hi]
    else:
        try:
            length = int(length)
        except (TypeError, ValueError):
            raise ValueError(
                "fragment length must be an integer") from None
        if not 1 <= length <= 1500:
            raise ValueError("fragment length out of range 1..1500")
    delay = raw.get("delay_ms", raw.get("delay", 0))
    try:
        delay = int(float(delay))
    except (TypeError, ValueError):
        raise ValueError("fragment delay must be a number") from None
    if not 0 <= delay <= 1000:
        raise ValueError("fragment delay out of range 0..1000ms")
    max_split = raw.get("max_split", raw.get("splits", 8))
    try:
        max_split = int(max_split)
    except (TypeError, ValueError):
        raise ValueError("fragment max_split must be an integer") from None
    if not 1 <= max_split <= 64:
        raise ValueError("fragment max_split out of range 1..64")
    stage = {"variant": variant, "length": int(length),
             "delay_ms": delay, "max_split": max_split}
    if length_range:
        stage["length_range"] = length_range
    return stage


def fragment_plan(stages=None, **overrides) -> dict:
    """Validate a fragment plan from stages or a settings dict.

    Accepts a list of stage dicts, a Direct settings dict
    (``fragment_variant``/``fragment_length``/``fragment_delay_ms``/
    ``fragment_max_split``/``fragment_stages``/``fragment_enabled``,
    or a nested ``fragment`` value), a single stage dict, or None
    for the default SNI plan.  Invalid variant/length/delay/
    max_split raise ``ValueError``.
    """
    cfg = {}
    if isinstance(stages, dict) and not (
            "variant" in stages or "mode" in stages):
        cfg = dict(stages)
        nested = cfg.get("fragment")
        if isinstance(nested, dict):
            merged = dict(nested)
            merged.update({k: v for k, v in cfg.items()
                           if k != "fragment"})
            cfg = merged
        elif nested is False:
            cfg["fragment_enabled"] = False
        stages = cfg.get("fragment_stages") or cfg.get("stages")
        if stages is None:
            stages = [{
                "variant": _first(cfg, ("fragment_variant", "variant"),
                                  "sni"),
                "length": _first(cfg, ("fragment_length", "length"), 8),
                "delay_ms": _first(
                    cfg, ("fragment_delay_ms", "delay_ms", "delay"), 0),
                "max_split": _first(
                    cfg, ("fragment_max_split", "max_split"), 8),
            }]
    if stages is None:
        stages = [{"variant": "sni", "length": 8, "delay_ms": 0,
                   "max_split": 8}]
    if isinstance(stages, dict):
        stages = [stages]
    if overrides:
        stages = [dict(stages[0], **overrides)] + list(stages[1:]) \
            if stages else [overrides]
    enabled = _first(cfg, ("fragment_enabled", "enabled"), True)
    normalised = [_norm_stage(stage) for stage in stages]
    if not enabled:
        normalised = []
    first = normalised[0] if normalised else {
        "variant": "sni", "length": 8, "delay_ms": 0, "max_split": 8}
    return {"enabled": bool(enabled and normalised),
            "stages": normalised, **first}


def split_client_hello(data: bytes, plan=None) -> list[bytes]:
    """Split a ClientHello according to a multi-stage fragment plan.

    Stages apply in order; each stage may produce at most
    ``max_split`` pieces.  ``b"".join(result) == data`` always.
    """
    data = bytes(data or b"")
    if not data:
        return []
    if plan is None or isinstance(plan, (dict, list)):
        plan = fragment_plan(plan)
    chunks = [data]
    span = _sni_span(data)
    for stage in plan["stages"]:
        variant, length = stage["variant"], stage["length"]
        if variant == "sni" and span:
            offset = span[0] + max(1, min(length, span[1] - span[0] - 1)) \
                if span[1] - span[0] > 1 else span[0] + 1
            chunks = _cut_chunks(chunks, offset)
        elif variant == "record":
            chunks = _cut_chunks(chunks, length)
        elif variant in ("tcp", "fixed"):
            chunks = [piece for chunk in chunks
                      for piece in (chunk[i:i + length] for i in
                                    range(0, len(chunk), length))]
        elif variant == "random":
            seed = int.from_bytes(
                hashlib.sha256(data).digest()[:4], "big")
            pieces = []
            for chunk in chunks:
                pos = 0
                while pos < len(chunk):
                    seed = (seed * 1103515245 + 12345) & 0x7FFFFFFF
                    size = 1 + seed % max(1, length)
                    pieces.append(chunk[pos:pos + size])
                    pos += size
            chunks = pieces
        if len(chunks) > stage["max_split"]:
            keep = chunks[:stage["max_split"] - 1]
            keep.append(b"".join(chunks[stage["max_split"] - 1:]))
            chunks = keep
    return [c for c in chunks if c]


def parse_resolvers(text) -> list[str]:
    """Parse custom resolvers: IPs, ``ip:port``, DoH URLs, hostnames."""
    if text is None:
        return []
    if isinstance(text, (list, tuple, set)):
        items: list = []
        for item in text:
            items.extend(parse_resolvers(item))
        return list(dict.fromkeys(items))
    result = []
    for token in re.split(r"[\s,;|]+", str(text)):
        token = token.strip()
        if not token:
            continue
        if token.startswith(("https://", "http://")):
            parsed = urllib.parse.urlparse(token)
            if parsed.hostname:
                result.append(token)
            continue
        host, sep, port = token.rpartition(":")
        candidate = host if sep and port.isdigit() else token
        try:
            ipaddress.ip_address(candidate.strip("[]"))
            result.append(token)
            continue
        except ValueError:
            pass
        if _valid_domain(candidate):
            result.append(token)
    return list(dict.fromkeys(result))


def race_resolvers(resolvers, query_fn) -> dict:
    """Time ``query_fn`` against each resolver; fastest answer wins.

    ``query_fn(resolver)`` may return a truthy result, ``(ok, ms)``
    or a dict with ok/ms.  Returns the winner plus every result.
    """
    results = []
    for resolver in parse_resolvers(resolvers):
        started = time.perf_counter()
        try:
            raw = query_fn(resolver)
            elapsed = (time.perf_counter() - started) * 1000
            if isinstance(raw, dict):
                ok = bool(raw.get("ok", True))
                ms = float(raw.get("ms", elapsed))
                value = raw.get("result", raw)
            elif isinstance(raw, (tuple, list)) and len(raw) == 2 \
                    and isinstance(raw[0], bool):
                ok, ms, value = raw[0], float(raw[1]), raw
            else:
                ok, ms, value = bool(raw), elapsed, raw
            results.append({"resolver": resolver, "ok": ok, "ms": ms,
                            "result": value, "error": ""})
        except Exception as exc:
            results.append({"resolver": resolver, "ok": False,
                            "ms": (time.perf_counter() - started) * 1000,
                            "result": None, "error": str(exc)[:200]})
    healthy = sorted((r for r in results if r["ok"]),
                     key=lambda r: r["ms"])
    winner = healthy[0] if healthy else None
    return {"winner": winner["resolver"] if winner else None,
            "result": winner["result"] if winner else None,
            "ms": winner["ms"] if winner else None,
            "results": sorted(results, key=lambda r: (not r["ok"],
                                                      r["ms"]))}


# ----------------------------------------------------------------------
# Tor
# ----------------------------------------------------------------------

TOR_TRANSPORTS = ("auto", "webtunnel", "snowflake", "obfs4", "custom",
                  "direct")

_TRANSPORT_PLUGINS = {
    "webtunnel": ("webtunnel", "lyrebird"),
    "snowflake": ("snowflake", "snowflake-client"),
    "obfs4": ("obfs4", "obfs4proxy"),
}


def _node_list(value) -> str:
    if value is None or value == "":
        return ""
    if isinstance(value, str):
        items = re.split(r"[\s,;]+", value)
    else:
        items = [str(v) for v in value]
    formatted = []
    for item in items:
        item = _no_newline(item, "node").strip()
        if not item:
            continue
        if re.fullmatch(r"[A-Za-z]{2}", item):
            formatted.append("{" + item.lower() + "}")
        else:
            formatted.append(item)
    return ",".join(formatted)


def _bridge_lines(bridges) -> list[str]:
    if not bridges:
        return []
    if isinstance(bridges, str):
        bridges = bridges.splitlines()
    lines = []
    for bridge in bridges:
        if isinstance(bridge, dict):
            bridge = bridge.get("line") or bridge.get("bridge") or ""
        text = _no_newline(bridge, "bridge")
        if text:
            lines.append(text if text.lower().startswith("bridge ")
                         else f"Bridge {text}")
    return lines


def torrc_extra_lines(settings=None, lock=None) -> list[str]:
    """Extra torrc lines from settings (transport/custom/entry/…).

    Covers transport plugins, custom bridges, entry/exclude/
    exclude-exit nodes, upstream proxy, timeouts, isolate flags,
    only-80/443 reachability, IPv6 and explicitly configured ports.
    Values containing newlines are rejected (torrc injection guard).
    """
    cfg = settings
    lines: list[str] = []
    transport = str(_first(cfg, ("transport", "tor_transport"),
                           "auto")).lower()
    if transport not in TOR_TRANSPORTS:
        raise ValueError(f"unknown Tor transport: {transport!r}")

    custom = _first(cfg, ("custom_bridges", "bridges_custom"), None)
    if transport == "direct":
        lines.append("UseBridges 0")
    elif transport in _TRANSPORT_PLUGINS:
        name, default_exe = _TRANSPORT_PLUGINS[transport]
        exe = _no_newline(_first(
            cfg, (f"{transport}_path", "lyrebird_path", "plugin_path"),
            default_exe), "plugin path")
        lines.append("UseBridges 1")
        lines.append(f"ClientTransportPlugin {name} exec {exe}")
    elif transport == "custom":
        lines.append("UseBridges 1")
    lines.extend(_bridge_lines(custom))

    entry = _node_list(_first(cfg, ("entry_nodes", "entry"), None))
    if entry:
        lines.append(f"EntryNodes {entry}")
    exclude = _node_list(_first(cfg, ("exclude_nodes", "exclude"), None))
    if exclude:
        lines.append(f"ExcludeNodes {exclude}")
    exclude_exit = _node_list(_first(
        cfg, ("exclude_exit_nodes", "exclude_exit"), None))
    if exclude_exit:
        lines.append(f"ExcludeExitNodes {exclude_exit}")
    exit_nodes = _node_list(lock or _first(
        cfg, ("exit_nodes", "exit_country"), None))
    if exit_nodes:
        lines.append(f"ExitNodes {exit_nodes}")
        lines.append("StrictNodes 1")

    upstream = _first(cfg, ("upstream_proxy", "upstream"), None)
    if upstream:
        lines.extend(_upstream_lines(upstream))

    timeouts = {
        "CircuitBuildTimeout": ("circuit_build_timeout",
                                "circuit_timeout"),
        "SocksTimeout": ("socks_timeout",),
        "LearnCircuitBuildTimeout": ("learn_circuit_timeout",),
        "MaxCircuitDirtiness": ("max_circuit_dirtiness",),
        "NewCircuitPeriod": ("new_circuit_period",),
    }
    for option, keys in timeouts.items():
        value = _first(cfg, keys, None)
        if value is not None:
            lines.append(f"{option} "
                         f"{_clamp_int(value, 60, 1, 86400)}")

    isolate = _first(cfg, ("isolate", "isolate_streams"), None)
    socks_port = _first(cfg, ("tor_socks_port", "socks_port"), None)
    if isolate or socks_port:
        flags = []
        if isolate:
            wanted = isolate if isinstance(isolate, (list, tuple)) \
                else ("dest_addr", "dest_port", "client_addr")
            flag_map = {"dest_addr": "IsolateDestAddr",
                        "dest_port": "IsolateDestPort",
                        "client_addr": "IsolateClientAddr",
                        "client_protocol": "IsolateClientProtocol",
                        "socks_auth": "IsolateSOCKSAuth"}
            flags = [flag_map[str(f).lower()] for f in wanted
                     if str(f).lower() in flag_map]
        port = _clamp_int(socks_port, 9050, 1, 65535)
        lines.append(f"SocksPort 127.0.0.1:{port}"
                     + (" " + " ".join(flags) if flags else ""))
    for option, keys in (("ControlPort", ("tor_control_port",
                                          "control_port")),
                         ("DNSPort", ("tor_dns_port", "dns_port")),
                         ("TransPort", ("tor_trans_port", "trans_port"))):
        value = _first(cfg, keys, None)
        if value is not None:
            lines.append(f"{option} 127.0.0.1:"
                         f"{_clamp_int(value, 9051, 1, 65535)}")

    if _first(cfg, ("only_80_443", "only80_443"), None):
        lines.append("ReachableORAddresses *:80,*:443")
        lines.append("ReachableDirAddresses *:80,*:443")
    ipv6 = _first(cfg, ("ipv6", "tor_ipv6"), None)
    if ipv6 is not None:
        lines.append(f"ClientUseIPv6 {1 if ipv6 else 0}")
        if ipv6:
            lines.append("ClientPreferIPv6ORPort 1")
    return lines


def _upstream_lines(upstream) -> list[str]:
    if isinstance(upstream, dict):
        scheme = str(upstream.get("scheme") or "socks5").lower()
        host = _no_newline(upstream.get("host") or "", "upstream host")
        port = _clamp_int(upstream.get("port"), 1080, 1, 65535)
        username = upstream.get("username") or ""
        password = upstream.get("password") or ""
    else:
        parsed = urllib.parse.urlparse(
            upstream if "://" in str(upstream)
            else f"socks5://{upstream}")
        scheme = parsed.scheme.lower()
        host = parsed.hostname or ""
        port = parsed.port or 1080
        username = urllib.parse.unquote(parsed.username or "")
        password = urllib.parse.unquote(parsed.password or "")
    if not host:
        raise ValueError("upstream proxy needs a host")
    if scheme in ("http", "https"):
        lines = [f"HTTPSProxy {host}:{port}"]
        if username:
            lines.append(f"HTTPSProxyAuthenticator "
                         f"{_no_newline(username)}:"
                         f"{_no_newline(password)}")
        return lines
    if scheme in ("socks5", "socks", "socks4"):
        lines = [f"Socks5Proxy {host}:{port}"]
        if username:
            lines.append(f"Socks5ProxyUsername {_no_newline(username)}")
        if password:
            lines.append(f"Socks5ProxyPassword {_no_newline(password)}")
        return lines
    raise ValueError(f"unsupported upstream scheme: {scheme!r}")


def build_torrc(settings=None, bridges=None, lock=None) -> str:
    """Build a complete torrc from settings plus bridge lines."""
    cfg = settings
    lines = []
    data_dir = _first(cfg, ("data_directory", "data_dir"), None)
    if data_dir:
        lines.append(f"DataDirectory {_no_newline(data_dir)}")
    socks_port = _clamp_int(_first(cfg, ("tor_socks_port",
                                         "socks_port"), 9050),
                            9050, 1, 65535)
    if not _first(cfg, ("isolate", "isolate_streams"), None):
        lines.append(f"SocksPort 127.0.0.1:{socks_port}")
    transport = str(_first(cfg, ("transport", "tor_transport"),
                           "auto")).lower()
    if bridges and transport != "direct":
        lines.append("UseBridges 1")
    lines.extend(_bridge_lines(bridges))
    # Extra lines re-state ports/isolate; drop a duplicate plain
    # SocksPort for the same port we already emitted.
    for line in torrc_extra_lines(cfg, lock=lock):
        if line == f"SocksPort 127.0.0.1:{socks_port}":
            continue
        lines.append(line)
    lines.extend(["ClientOnly 1", "SafeLogging 1"])
    return "\n".join(dict.fromkeys(lines)) + "\n"


# ----------------------------------------------------------------------
# PoW (Psiphon-over-WARP) outer config
# ----------------------------------------------------------------------

POW_RECIPES = {
    "balanced": {"parallel": 6, "lowest_rtt": False,
                 "direct_first": False, "h2_fragmentation": True,
                 "key_fetch": "fragment", "firewall_profile": "auto",
                 "timeout_s": 40},
    "fast": {"parallel": 12, "lowest_rtt": True, "direct_first": True,
             "h2_fragmentation": False, "key_fetch": "direct",
             "firewall_profile": "auto", "timeout_s": 25},
    "stealth": {"parallel": 3, "lowest_rtt": False,
                "direct_first": False, "h2_fragmentation": True,
                "key_fetch": "fronted", "firewall_profile": "strict",
                "timeout_s": 60},
    "fronted": {"parallel": 8, "lowest_rtt": False,
                "direct_first": False, "h2_fragmentation": True,
                "key_fetch": "fronted", "firewall_profile": "auto",
                "timeout_s": 60},
}
KEY_FETCH_METHODS = ("direct", "fronted", "fragment", "doh", "tor")
_FIREWALL_PROFILES = ("auto", "mci", "irancell", "strict", "off")


def pow_outer_config(settings, sni) -> dict:
    """Map PoW settings to the outer-helper config dict.

    Recipe defaults are overlaid with explicit settings (speed
    options, parallel, lowest_rtt, direct_first, h2_fragmentation,
    ip_version); unknown recipe/key-fetch/firewall values fall back
    to safe defaults instead of breaking a connect.
    """
    cfg = settings
    recipe_name = str(_first(cfg, ("pow_recipe", "recipe"),
                             "balanced")).lower()
    if recipe_name not in POW_RECIPES:
        recipe_name = "balanced"
    recipe = dict(POW_RECIPES[recipe_name])

    speed = str(_first(cfg, ("speed_mode", "speed"), "")).lower()
    if speed == "fast":
        recipe.update(parallel=12, lowest_rtt=True)
    elif speed in ("stealth", "slow"):
        recipe.update(parallel=3, lowest_rtt=False)

    key_fetch = str(_first(cfg, ("pow_key_fetch", "key_fetch",
                                 "key_fetch_method"),
                           recipe["key_fetch"])).lower()
    if key_fetch not in KEY_FETCH_METHODS:
        key_fetch = recipe["key_fetch"]
    firewall = str(_first(cfg, ("firewall_profile", "firewall"),
                          recipe["firewall_profile"])).lower()
    if firewall not in _FIREWALL_PROFILES:
        firewall = "auto"
    ip_version = str(_first(cfg, ("ip_version", "ip"), "auto")).lower()
    if ip_version not in ("auto", "4", "6", "ipv4", "ipv6"):
        ip_version = "auto"
    ip_version = {"ipv4": "4", "ipv6": "6"}.get(ip_version, ip_version)

    def flag(keys, default):
        value = _first(cfg, keys, None)
        return default if value is None else bool(value)

    h2_frag = flag(("h2_fragmentation", "h2_fragment"),
                   recipe["h2_fragmentation"])
    sni = _clean_domain(sni) or "chatgpt.com"
    return {
        "sni": sni,
        "direct_h2_sni": sni,
        "recipe": recipe_name,
        "key_fetch": key_fetch,
        "firewall_profile": firewall,
        "parallel": _clamp_int(
            _first(cfg, ("parallel", "parallelism"), recipe["parallel"]),
            recipe["parallel"], 1, 32),
        "lowest_rtt": flag(("lowest_rtt",), recipe["lowest_rtt"]),
        "direct_first": flag(("direct_first", "direct_psiphon_first"),
                             recipe["direct_first"]),
        "h2_fragmentation": h2_frag,
        "fragment_plan": fragment_plan(_as_dict(cfg)) if h2_frag
        else fragment_plan({"fragment_enabled": False}),
        "ip_version": ip_version,
        "timeout_s": _clamp_int(
            _first(cfg, ("timeout_s", "timeout"), recipe["timeout_s"]),
            recipe["timeout_s"], 5, 300),
        "scan_mode": str(_first(cfg, ("scan_mode",), "balanced")),
    }


# ----------------------------------------------------------------------
# LAN gateway
# ----------------------------------------------------------------------

_ARP_WIN_RE = re.compile(
    r"^\s*(\d{1,3}(?:\.\d{1,3}){3})\s+"
    r"([0-9a-fA-F]{2}(?:[-:][0-9a-fA-F]{2}){5})\s+(\S+)?")
_ARP_LINUX_RE = re.compile(
    r"^(\S+)\s+\((\d{1,3}(?:\.\d{1,3}){3})\)\s+at\s+"
    r"([0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){5})")


def _network(value):
    if value is None or value == "":
        return None
    if isinstance(value, (ipaddress.IPv4Network,
                          ipaddress.IPv6Network)):
        return value
    return ipaddress.ip_network(str(value), strict=False)


def parse_arp_table(text, network=None) -> list[dict]:
    """Parse Windows ``arp -a`` / Linux ``arp`` output into devices."""
    net = _network(network)
    devices, seen = [], set()
    for line in str(text or "").splitlines():
        match = _ARP_WIN_RE.match(line)
        if match:
            ip, mac, kind = match.group(1), match.group(2), \
                (match.group(3) or "").lower()
            hostname = ""
        else:
            match = _ARP_LINUX_RE.match(line.strip())
            if not match:
                continue
            hostname, ip, mac = match.group(1), match.group(2), \
                match.group(3)
            kind = "dynamic"
        try:
            address = ipaddress.ip_address(ip)
        except ValueError:
            continue
        if net is not None and address not in net:
            continue
        if ip in seen:
            continue
        seen.add(ip)
        devices.append({"ip": ip,
                        "mac": mac.replace("-", ":").lower(),
                        "type": kind, "hostname": hostname})
    return devices


def source_allowed(ip, network=None) -> bool:
    """Subnet guard: is ``ip`` inside ``network`` (or private LAN)?"""
    try:
        address = ipaddress.ip_address(str(ip).strip())
    except ValueError:
        return False
    if network is None or network == "":
        return bool(address.is_private and not address.is_loopback)
    networks = network if isinstance(network, (list, tuple)) \
        else [network]
    for item in networks:
        try:
            if address in _network(item):
                return True
        except ValueError:
            continue
    return False


_LAN_MODES = {"ps5": "http", "http": "http", "socks5": "socks5",
              "socks": "socks5", "explicit": "socks5", "arp": "arp",
              "off": "off"}


def lan_share_plan(mode, address, port, network=None) -> dict:
    """Plan LAN sharing (PS5 HTTP proxy / SOCKS5) with subnet guard.

    The bind address must be a private address inside ``network``
    when one is given; otherwise ``ValueError`` is raised so a
    share can never silently bind a public interface.
    """
    mode = str(mode or "socks5").lower()
    if mode not in _LAN_MODES:
        raise ValueError(f"unknown LAN share mode: {mode!r}")
    address = str(address or "").strip()
    try:
        bind = ipaddress.ip_address(address)
    except ValueError:
        raise ValueError(f"invalid LAN address: {address!r}") from None
    port = _clamp_int(port, 0, 0, 65535)
    if not 1024 <= port <= 65535:
        raise ValueError("LAN share port out of range 1024..65535")
    net = _network(network)
    if mode != "off":
        if not bind.is_private:
            raise ValueError("LAN share address must be private")
        if net is not None and bind not in net:
            raise ValueError("LAN share address outside subnet")
    return {
        "mode": mode,
        "protocol": _LAN_MODES[mode],
        "listen": address,
        "bind": address,
        "port": port,
        "network": str(net) if net else "",
        "allowed_network": str(net) if net else "private",
        "ready": mode != "off",
        "guard": "subnet",
    }


# ----------------------------------------------------------------------
# reconnect watcher
# ----------------------------------------------------------------------

class ReconnectWatcher:
    """Reachability state machine with backoff and manual-stop respect.

    States: ``idle`` → ``watching`` → ``waiting`` (backoff) →
    ``reconnecting`` → ``connected``; ``manual_stop`` is terminal
    until :meth:`start` is called explicitly.  Drive it with
    :meth:`tick` (injectable clock/now) from any timer.
    """

    def __init__(self, reachability, on_reconnect=None, *,
                 base_delay=2.0, max_delay=60.0, max_attempts=None,
                 clock=time.time):
        self._reachability = reachability
        self._on_reconnect = on_reconnect
        self.base_delay = float(base_delay)
        self.max_delay = float(max_delay)
        self.max_attempts = max_attempts
        self._clock = clock
        self.state = "idle"
        self.attempts = 0
        self.next_attempt_at = None
        self.last_delay = 0.0

    def start(self) -> str:
        self.state = "watching"
        self.attempts = 0
        self.next_attempt_at = None
        return self.state

    def stop(self, manual=True) -> str:
        self.state = "manual_stop" if manual else "idle"
        self.next_attempt_at = None
        return self.state

    def manual_stop(self) -> str:
        return self.stop(manual=True)

    @property
    def manual_stopped(self) -> bool:
        return self.state == "manual_stop"

    def notify_disconnected(self, now=None) -> str:
        if self.state in ("manual_stop", "idle"):
            return self.state
        at = self._clock() if now is None else now
        self.state = "waiting"
        self._schedule(at)
        return self.state

    def _schedule(self, at) -> None:
        self.last_delay = min(
            self.max_delay, self.base_delay * (2 ** self.attempts))
        self.next_attempt_at = at + self.last_delay

    def _reachable(self) -> bool:
        try:
            return bool(self._reachability())
        except Exception:
            return False

    def tick(self, now=None) -> dict:
        """Advance the machine; returns a state/action snapshot."""
        at = self._clock() if now is None else now
        action = "none"
        if self.state == "watching":
            if not self._reachable():
                self.state = "waiting"
                self._schedule(at)
                action = "schedule"
            else:
                self.state = "connected"
        elif self.state == "connected":
            if not self._reachable():
                self.state = "waiting"
                self._schedule(at)
                action = "schedule"
        elif self.state == "waiting":
            if self.next_attempt_at is not None \
                    and at >= self.next_attempt_at:
                self.state = "reconnecting"
                self.attempts += 1
                action = "reconnect"
                if self._reachable():
                    self.state = "connected"
                    self.attempts = 0
                    self.next_attempt_at = None
                    if self._on_reconnect is not None:
                        self._on_reconnect()
                elif self.max_attempts is not None \
                        and self.attempts >= self.max_attempts:
                    self.state = "failed"
                    self.next_attempt_at = None
                else:
                    self.state = "waiting"
                    self._schedule(at)
        return {"state": self.state, "action": action,
                "attempts": self.attempts,
                "next_attempt_at": self.next_attempt_at,
                "delay": self.last_delay}


# ----------------------------------------------------------------------
# guide / coach
# ----------------------------------------------------------------------

GUIDE_STEPS = {
    "fa": [
        {"title": "موتور را انتخاب کن",
         "body": "حالت خودکار بهترین موتور را خودش پیدا می‌کند؛ "
                 "اگر خطت خاص است موتور دستی را امتحان کن."},
        {"title": "کشور خروجی",
         "body": "کشور را روی خودکار بگذار یا با قفل کشور خروجی "
                 "را ثابت نگه دار."},
        {"title": "وصل شو",
         "body": "دکمه اتصال را بزن و صبر کن هاله سبز شود؛ سبز "
                 "یعنی ترافیک واقعی رد شده است."},
        {"title": "اگر وصل نشد",
         "body": "از ابزارهای پیشرفته آی‌پی عمومی و اپراتور را "
                 "چک کن و پروفایل اپراتور را اعمال کن."},
        {"title": "SNI و Gene",
         "body": "با SNI Maker دامنه سالم پیدا کن و استراتژی "
                 "Gene را وارد کن تا برش بهتر شود."},
        {"title": "اشتراک‌گذاری در شبکه",
         "body": "برای PS5 یا گوشی، اشتراک LAN را روشن کن تا "
                 "دستگاه‌های خانه از همین اتصال استفاده کنند."},
    ],
    "en": [
        {"title": "Pick an engine",
         "body": "Auto finds the best engine itself; try a manual "
                 "engine if your line is unusual."},
        {"title": "Exit country",
         "body": "Leave the country on Auto, or lock it to keep a "
                 "fixed exit."},
        {"title": "Connect",
         "body": "Press connect and wait for the green halo; green "
                 "means real traffic passed."},
        {"title": "If it fails",
         "body": "Check public IP and operator in advanced tools "
                 "and apply the carrier profile."},
        {"title": "SNI and Gene",
         "body": "Use SNI Maker to find a healthy domain and import "
                 "a Gene strategy for better fragmentation."},
        {"title": "Share on LAN",
         "body": "Turn on LAN sharing for a PS5 or phone so home "
                 "devices use this connection."},
    ],
}


class CoachState:
    """Which guide steps the user has already seen."""

    def __init__(self, seen=None):
        self._seen: set = set(seen or [])

    @property
    def seen(self) -> list:
        return sorted(self._seen, key=lambda v: (str(type(v)), v)) \
            if self._seen else []

    def mark_seen(self, step) -> None:
        self._seen.add(step)

    def is_seen(self, step) -> bool:
        return step in self._seen

    def reset(self) -> None:
        self._seen.clear()

    def next_step(self, lang="fa"):
        steps = GUIDE_STEPS.get(lang) or GUIDE_STEPS["fa"]
        for index, step in enumerate(steps):
            if index not in self._seen and step["title"] not in self._seen:
                return {"index": index, **step}
        return None

    def progress(self, lang="fa") -> dict:
        steps = GUIDE_STEPS.get(lang) or GUIDE_STEPS["fa"]
        done = sum(1 for i, s in enumerate(steps)
                   if i in self._seen or s["title"] in self._seen)
        return {"seen": done, "total": len(steps),
                "complete": done >= len(steps)}

    def to_dict(self) -> dict:
        return {"seen": self.seen}

    @classmethod
    def from_dict(cls, data) -> "CoachState":
        if isinstance(data, dict):
            data = data.get("seen") or []
        return cls(data)


# ----------------------------------------------------------------------
# backup sanitising
# ----------------------------------------------------------------------

_SENSITIVE_KEYS = {
    "credential", "credentials", "config_link", "subscription_url",
    "subscription", "password", "passwd", "token", "secret",
    "api_key", "apikey", "private_key", "uuid", "uri", "auth",
    "authorization", "cookie", "session",
}
_SENSITIVE_SUBSTRINGS = ("password", "token", "secret", "credential",
                         "private_key")
_XRAY_URI_RE = re.compile(r"^(?:vless|vmess|trojan|ss)://", re.I)


def _sensitive_key(key) -> bool:
    name = str(key).lower()
    return name in _SENSITIVE_KEYS or any(
        part in name for part in _SENSITIVE_SUBSTRINGS)


def sanitize_engine_settings(data):
    """Strip secrets from engine settings for a shareable backup.

    Removes credential/config_link/subscription_url/password/token
    (and friends) at any depth, drops bare Xray URIs from lists, and
    keeps everything else — including Xray profiles without their
    ``uri``.  The input is never mutated.
    """
    if isinstance(data, dict):
        result = {}
        for key, value in data.items():
            if _sensitive_key(key):
                continue
            result[key] = sanitize_engine_settings(value)
        return result
    if isinstance(data, (list, tuple)):
        result = []
        for item in data:
            if isinstance(item, str) and _XRAY_URI_RE.match(item.strip()):
                continue
            result.append(sanitize_engine_settings(item))
        return result
    if isinstance(data, str) and _XRAY_URI_RE.match(data.strip()):
        return "[redacted]"
    return copy.deepcopy(data)
