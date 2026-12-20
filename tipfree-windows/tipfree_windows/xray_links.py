"""Xray config links: parse VLESS / VMess / Trojan, build outbound.

Restored 3.2.7 (Armin: clean-version decision cancelled, removed
engines return). Auto mode fetches the same public alive-config
feeds the upstream desktop/Android apps use (Freeport alive list,
Patterniha free configs as fallback; mirrors raw -> jsDelivr ->
GitHub API), ranks candidates by real TCP/TLS reachability, and
the coordinator tries them in order with real-traffic proof.
User links and subscription URLs are first-class too.

Attribution: feature design follows Floxu1 UAC-SNI-Spoofer
(Windows GPL-3.0 / Android AGPL-3.0) and Patterniha free-config
lists; code here is our own implementation for TipsTopNetwork.
"""

from __future__ import annotations

import base64
import json
import socket
import ssl
import time
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field

AUTO_FEEDS = (
    "https://raw.githubusercontent.com/mhammaddawudi/freeport/configs/alive.txt",
    "https://cdn.jsdelivr.net/gh/mhammaddawudi/freeport@configs/alive.txt",
    "https://fastly.jsdelivr.net/gh/mhammaddawudi/freeport@configs/alive.txt",
    "https://raw.githubusercontent.com/patterniha/Free-Configs/main/configs.txt",
    "https://cdn.jsdelivr.net/gh/patterniha/Free-Configs@main/configs.txt",
)


@dataclass
class XrayLink:
    raw: str
    protocol: str                 # vless | vmess | trojan
    address: str
    port: int
    credential: str               # uuid / password (never logged)
    name: str = ""
    params: dict = field(default_factory=dict)
    ms: float | None = None

    @property
    def label(self) -> str:
        return self.name or f"{self.protocol} {self.address}:{self.port}"


def _b64decode(text: str) -> bytes:
    padded = text.strip().replace("-", "+").replace("_", "/")
    padded += "=" * (-len(padded) % 4)
    return base64.b64decode(padded)


def parse_link(raw: str) -> XrayLink | None:
    raw = (raw or "").strip()
    if not raw or "://" not in raw:
        return None
    scheme = raw.split("://", 1)[0].lower()
    try:
        if scheme in ("vless", "trojan"):
            parsed = urllib.parse.urlparse(raw)
            if not parsed.hostname or not parsed.port:
                return None
            params = dict(urllib.parse.parse_qsl(parsed.query))
            return XrayLink(
                raw=raw, protocol=scheme, address=parsed.hostname,
                port=int(parsed.port),
                credential=urllib.parse.unquote(parsed.username or ""),
                name=urllib.parse.unquote(parsed.fragment or ""),
                params=params)
        if scheme == "vmess":
            payload = json.loads(_b64decode(raw.split("://", 1)[1]))
            params = {k: str(payload.get(k) or "") for k in
                      ("net", "type", "host", "path", "tls", "sni",
                       "alpn", "fp", "scy", "aid")}
            return XrayLink(
                raw=raw, protocol="vmess",
                address=str(payload.get("add") or ""),
                port=int(payload.get("port") or 0),
                credential=str(payload.get("id") or ""),
                name=str(payload.get("ps") or ""), params=params)
    except (ValueError, TypeError, json.JSONDecodeError):
        return None
    return None


def parse_links(text: str) -> list[XrayLink]:
    """Links from plain text or a base64 subscription body."""
    text = (text or "").strip()
    if not text:
        return []
    if "://" not in text:
        try:
            text = _b64decode(text).decode("utf-8", "replace")
        except Exception:
            return []
    links, seen = [], set()
    for line in text.replace("\r", "\n").split("\n"):
        link = parse_link(line.strip())
        if link and link.raw not in seen and link.credential:
            seen.add(link.raw)
            links.append(link)
    return links


def fetch_text(url: str, timeout: float = 15.0, opener=None) -> str:
    request = urllib.request.Request(
        url, headers={"User-Agent": "TipFree-Windows",
                      "Accept": "text/plain,*/*"})
    open_fn = opener or urllib.request.urlopen
    with open_fn(request, timeout=timeout) as response:
        return response.read().decode("utf-8", "replace")


def fetch_auto_links(feeds=AUTO_FEEDS, timeout: float = 15.0,
                     opener=None, progress=None) -> list[XrayLink]:
    """First feed that yields links wins; mirrors in order."""
    progress = progress or (lambda _m: None)
    for url in feeds:
        try:
            links = parse_links(fetch_text(url, timeout, opener))
        except Exception as exc:
            progress(f"Xray auto feed failed ({url.split('/')[2]}): "
                     f"{str(exc)[:80]}")
            continue
        if links:
            progress(f"Xray auto feed {url.split('/')[2]}: "
                     f"{len(links)} configs")
            return links
    return []


def probe_link(link: XrayLink, timeout: float = 2.5) -> float | None:
    """Real TCP (+TLS when the config uses it) reachability RTT."""
    started = time.monotonic()
    try:
        raw = socket.create_connection((link.address, link.port),
                                       timeout=timeout)
    except OSError:
        return None
    security = (link.params.get("security")
                or link.params.get("tls") or "").lower()
    if security in ("tls", "reality") or link.protocol == "trojan":
        try:
            raw.settimeout(timeout)
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
            context.check_hostname = False
            context.verify_mode = ssl.CERT_NONE
            sni = (link.params.get("sni") or link.params.get("host")
                   or link.address)
            with context.wrap_socket(raw, server_hostname=sni):
                return (time.monotonic() - started) * 1000.0
        except (OSError, ssl.SSLError):
            try:
                raw.close()
            except OSError:
                pass
            return None
    raw.close()
    return (time.monotonic() - started) * 1000.0


def rank_links(links: list[XrayLink], limit: int = 60,
               operator: str = "auto", prober=probe_link,
               progress=None) -> list[XrayLink]:
    """Probe a bounded wave, fastest proven first.

    Operator profile (MCI / Irancell / auto): on MCI lines ECH and
    Reality configs survive better, so they rank ahead of equal-RTT
    plain TLS — the upstream operator-profile idea, kept honest as
    a ranking preference only.
    """
    progress = progress or (lambda _m: None)
    wave = links[:limit]
    with ThreadPoolExecutor(max_workers=12) as pool:
        results = list(pool.map(lambda link: prober(link), wave))
    for link, ms in zip(wave, results):
        link.ms = ms
    proven = [link for link in wave if link.ms is not None]

    def score(link: XrayLink) -> float:
        value = link.ms or 0.0
        if operator == "mci":
            security = (link.params.get("security") or "").lower()
            if security == "reality" or link.params.get("ech"):
                value *= 0.7
        return value

    proven.sort(key=score)
    progress(f"Xray configs probed {len(wave)}, reachable "
             f"{len(proven)}"
             + (f", best {proven[0].label} {proven[0].ms:.0f}ms"
                if proven else ""))
    return proven


def build_outbound(link: XrayLink, mux: bool = False) -> dict:
    """Xray outbound JSON for one parsed link (no secrets logged)."""
    params = link.params
    network = (params.get("type") or params.get("net")
               or "tcp").lower()
    security = (params.get("security")
                or ("tls" if params.get("tls") == "tls" else "")
                or ("tls" if link.protocol == "trojan" else "")).lower()
    stream: dict = {"network": network}
    if security:
        stream["security"] = security
    host = params.get("host") or ""
    path = params.get("path") or "/"
    if network == "ws":
        stream["wsSettings"] = {"path": path,
                                "headers": {"Host": host} if host else {}}
    elif network == "grpc":
        stream["grpcSettings"] = {
            "serviceName": params.get("serviceName") or path.strip("/")}
    elif network in ("xhttp", "splithttp"):
        stream["xhttpSettings"] = {"path": path, "host": host}
    elif network == "httpupgrade":
        stream["httpupgradeSettings"] = {"path": path, "host": host}
    if security == "tls":
        tls: dict = {"serverName": params.get("sni") or host
                     or link.address,
                     "allowInsecure": params.get("allowInsecure")
                     in ("1", "true")}
        if params.get("fp"):
            tls["fingerprint"] = params["fp"]
        if params.get("alpn"):
            tls["alpn"] = params["alpn"].split(",")
        if params.get("ech"):
            tls["echConfigList"] = params["ech"]
        stream["tlsSettings"] = tls
    elif security == "reality":
        stream["realitySettings"] = {
            "serverName": params.get("sni") or host or link.address,
            "fingerprint": params.get("fp") or "chrome",
            "publicKey": params.get("pbk") or "",
            "shortId": params.get("sid") or "",
            "spiderX": params.get("spx") or "/",
        }
    if link.protocol == "vless":
        user = {"id": link.credential, "encryption":
                params.get("encryption") or "none"}
        if params.get("flow"):
            user["flow"] = params["flow"]
        settings = {"vnext": [{"address": link.address,
                               "port": link.port, "users": [user]}]}
    elif link.protocol == "vmess":
        settings = {"vnext": [{"address": link.address,
                               "port": link.port,
                               "users": [{"id": link.credential,
                                          "alterId": int(params.get(
                                              "aid") or 0),
                                          "security": params.get("scy")
                                          or "auto"}]}]}
    else:  # trojan
        settings = {"servers": [{"address": link.address,
                                 "port": link.port,
                                 "password": link.credential}]}
    outbound = {"tag": "proxy", "protocol": link.protocol,
                "settings": settings, "streamSettings": stream}
    if mux:
        outbound["mux"] = {"enabled": True, "concurrency": 8}
    return outbound


def build_config(link: XrayLink, socks_port: int,
                 mux: bool = False) -> dict:
    return {
        "log": {"loglevel": "warning"},
        "inbounds": [{
            "tag": "socks-in", "listen": "127.0.0.1",
            "port": int(socks_port), "protocol": "socks",
            "settings": {"auth": "noauth", "udp": True},
            "sniffing": {"enabled": True,
                         "destOverride": ["http", "tls"]},
        }],
        "outbounds": [build_outbound(link, mux=mux),
                      {"tag": "direct", "protocol": "freedom"}],
        "routing": {"domainStrategy": "AsIs", "rules": []},
    }
