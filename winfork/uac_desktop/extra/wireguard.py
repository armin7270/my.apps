"""WireGuard engine (Blackdey/Android parity).

WireGuard runs as an Xray *userspace* outbound (the bundled ``xray.exe``),
exactly like the Android app: a ``.conf`` tunnel (imported, pasted, or a
one-click Cloudflare WARP registration) becomes an Xray config with a
SOCKS inbound and a ``wireguard`` outbound. No kernel TUN is involved.
"""
from __future__ import annotations

import base64
import json
import socket
import urllib.request
import uuid
from datetime import datetime, timezone
from pathlib import Path

from . import ENGINE_WIREGUARD
from .common import CoreProcess, EngineError, SocksEngineCoordinator, StatusFn, require_binary
from .store import STORE
from .x25519 import generate_private_key_b64, public_key_b64

WARP_REG_URL = "https://api.cloudflareclient.com/v0a4471/reg"


# ---------------------------------------------------------------------------
# .conf parsing
# ---------------------------------------------------------------------------

def parse_conf(text: str) -> dict:
    section: str | None = None
    interface: dict[str, str] = {}
    peers: list[dict[str, str]] = []
    current: dict[str, str] | None = None
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith(("#", ";")):
            continue
        if line.startswith("[") and line.endswith("]"):
            name = line[1:-1].strip().lower()
            if name == "interface":
                section, current = "interface", interface
            elif name == "peer":
                current = {}
                peers.append(current)
                section = "peer"
            else:
                section, current = None, None
            continue
        if current is None or "=" not in line:
            continue
        key, _, value = line.partition("=")
        current[key.strip().lower()] = value.strip()
    if "amnezia" in text.lower() or interface.get("jmin"):
        raise EngineError(
            "AmneziaWG configs are not supported by the Xray WireGuard outbound. "
            "Import a plain WireGuard .conf instead."
        )
    if not interface.get("privatekey"):
        raise EngineError("The config has no [Interface] PrivateKey.")
    if not peers or not peers[0].get("publickey") or not peers[0].get("endpoint"):
        raise EngineError("The config has no complete [Peer] (PublicKey + Endpoint).")
    return {"interface": interface, "peers": peers}


def _split_csv(value: str) -> list[str]:
    return [part.strip() for part in value.split(",") if part.strip()]


def _resolve_endpoint(endpoint: str) -> str:
    host, _, port = endpoint.rpartition(":")
    host = host.strip("[]")
    if not host or not port:
        return endpoint
    try:
        socket.inet_aton(host)
        return endpoint
    except OSError:
        pass
    try:
        infos = socket.getaddrinfo(host, int(port), socket.AF_INET, socket.SOCK_DGRAM)
        if infos:
            return f"{infos[0][4][0]}:{port}"
    except (OSError, ValueError):
        pass
    return endpoint


def build_xray_config(conf_text: str, socks_port: int) -> dict:
    parsed = parse_conf(conf_text)
    interface, peer = parsed["interface"], parsed["peers"][0]
    addresses = _split_csv(interface.get("address", ""))
    if not addresses:
        raise EngineError("The config has no [Interface] Address.")
    dns_servers = _split_csv(interface.get("dns", "")) or ["1.1.1.1", "9.9.9.9"]
    try:
        mtu = int(interface.get("mtu", "1280"))
    except ValueError:
        mtu = 1280
    wg_peer: dict = {
        "publicKey": peer["publickey"],
        "endpoint": _resolve_endpoint(peer["endpoint"]),
        "allowedIPs": _split_csv(peer.get("allowedips", "0.0.0.0/0, ::/0")),
    }
    if peer.get("presharedkey"):
        wg_peer["preSharedKey"] = peer["presharedkey"]
    if peer.get("persistentkeepalive"):
        try:
            wg_peer["keepAlive"] = int(peer["persistentkeepalive"])
        except ValueError:
            pass
    settings: dict = {
        "secretKey": interface["privatekey"],
        "address": addresses,
        "peers": [wg_peer],
        "mtu": mtu,
        "domainStrategy": "ForceIPv4",
        "dns": dns_servers,
    }
    reserved = _split_csv(interface.get("reserved", ""))
    if len(reserved) == 3:
        try:
            settings["reserved"] = [int(x) for x in reserved]
        except ValueError:
            pass
    return {
        "log": {"loglevel": "warning"},
        "dns": {"servers": dns_servers, "queryStrategy": "UseIPv4"},
        "inbounds": [{
            "tag": "socks-in", "listen": "127.0.0.1", "port": socks_port,
            "protocol": "socks",
            "settings": {"auth": "noauth", "udp": True},
            "sniffing": {"enabled": True, "destOverride": ["http", "tls", "quic"], "routeOnly": True},
        }],
        "outbounds": [
            {"tag": "proxy", "protocol": "wireguard", "settings": settings},
            {"tag": "direct", "protocol": "freedom"},
        ],
        "routing": {
            "domainStrategy": "IPIfNonMatch",
            "rules": [
                {"type": "field", "ip": ["geoip:private"], "outboundTag": "direct"},
                {"type": "field", "network": "tcp,udp", "outboundTag": "proxy"},
            ],
        },
    }


# ---------------------------------------------------------------------------
# Cloudflare WARP one-click registration (same POST as the Android Pow core)
# ---------------------------------------------------------------------------

def register_warp() -> dict:
    private_key = generate_private_key_b64()
    public_key = public_key_b64(private_key)
    serial = uuid.uuid4().hex[:16]
    body = {
        "key": public_key,
        "install_id": "",
        "fcm_token": "",
        "tos": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
        "model": "PC",
        "serial_number": serial,
        "os_version": "",
        "key_type": "curve25519",
        "tunnel_type": "wireguard",
        "locale": "en_US",
    }
    request = urllib.request.Request(
        WARP_REG_URL,
        data=json.dumps(body).encode("utf-8"),
        headers={"Content-Type": "application/json", "User-Agent": "okhttp/3.12.1"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            root = json.loads(response.read().decode("utf-8"))
    except Exception as exc:  # noqa: BLE001 - surfaced verbatim to the user
        raise EngineError(f"WARP registration failed: {exc}") from exc
    config = root.get("config") or {}
    peers = config.get("peers") or []
    if not peers:
        raise EngineError("WARP registration returned no peer.")
    peer = peers[0]
    endpoint = (peer.get("endpoint") or {}).get("v4") or "162.159.192.1:2408"
    addresses = (config.get("interface") or {}).get("addresses") or {}
    v4, v6 = addresses.get("v4", ""), addresses.get("v6", "")
    address_line = f"{v4}/32" + (f", {v6}/128" if v6 else "")
    reserved_line = ""
    try:
        reserved = list(base64.b64decode(config.get("client_id", "")))
        if len(reserved) == 3:
            reserved_line = f"Reserved = {', '.join(str(x) for x in reserved)}\n"
    except Exception:
        pass
    conf = (
        "[Interface]\n"
        f"PrivateKey = {private_key}\n"
        f"Address = {address_line}\n"
        "DNS = 1.1.1.1, 1.0.0.1\n"
        "MTU = 1280\n"
        f"{reserved_line}"
        "\n[Peer]\n"
        f"PublicKey = {peer.get('public_key', '')}\n"
        f"Endpoint = {endpoint}\n"
        "AllowedIPs = 0.0.0.0/0, ::/0\n"
        "PersistentKeepalive = 25\n"
    )
    return {"name": "Cloudflare WARP (free)", "conf": conf, "source": "warp"}


# ---------------------------------------------------------------------------
# Coordinator
# ---------------------------------------------------------------------------

class WireGuardCoordinator(SocksEngineCoordinator):
    engine_id = ENGINE_WIREGUARD
    socks_port = 21818
    http_port = 21819

    def selected_tunnel(self) -> dict | None:
        settings = STORE.section(ENGINE_WIREGUARD)
        tunnels = settings.get("tunnels") or []
        selected = settings.get("selected", "")
        for tunnel in tunnels:
            if tunnel.get("name") == selected:
                return tunnel
        return tunnels[0] if tunnels else None

    def _launch(self, status: StatusFn) -> CoreProcess:
        xray = require_binary("xray.exe")
        tunnel = self.selected_tunnel()
        if tunnel is None:
            raise EngineError(
                "No WireGuard tunnel yet. Import a .conf file or create a free WARP tunnel first."
            )
        config = build_xray_config(str(tunnel.get("conf", "")), self.socks_port)
        folder = self.workdir("wireguard")
        cfg_file = folder / "xray-wg.json"
        cfg_file.write_text(json.dumps(config, indent=1), encoding="utf-8")
        self._cleanup_files.append(cfg_file)
        status("starting", f"در حال شروع WireGuard ({tunnel.get('name', '')})…",
               f"Starting WireGuard ({tunnel.get('name', '')})…")
        return CoreProcess(
            [str(xray), "run", "-c", str(cfg_file)], cwd=folder,
            on_line=lambda line: self._log(f"[wireguard] {line}"),
        )
