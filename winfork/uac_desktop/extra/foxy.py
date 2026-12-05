"""Foxy / Firefox VPN engine (Blackdey/Android parity, MASQUE path).

Sign-in is by a pasted Mozilla (FxA) token — desktop has no WebView
WebChannel flow. A pasted *refresh* token is exchanged for an access
token at the FxA OAuth endpoint; the access token then fetches a
Guardian proxy pass (``vpn.mozilla.org/api/v1/fpn/token``, with the
``/fpn/activate`` step when the entitlement is inactive). The pass feeds
``foxybox.exe`` — the Vauth sing-box MASQUE fork — with the same config
shape as Android's FoxyBoxConfig: a ``mixed`` inbound and an ``http``
outbound carrying ``Proxy-Authorization: Bearer <pass>`` with a uTLS
firefox fingerprint, trying HTTP versions 2 -> 1 -> 3, and only counting
a version as up when real traffic passes (the fork opens its inbound
even when the MASQUE uplink is dead).
"""
from __future__ import annotations

import json
import time
import urllib.parse
import urllib.request
from pathlib import Path

from . import ENGINE_FOXY
from .common import (CoreProcess, EngineError, SocksEngineCoordinator, StatusFn,
                     require_binary, verify_through_socks, wait_for_socks)
from .store import STORE

FXA_CLIENT_ID = "5882386c6d801776"
FXA_SCOPE = "profile https://identity.mozilla.com/apps/vpn"
OAUTH_TOKEN_URL = "https://oauth.accounts.firefox.com/v1/token"
GUARDIAN_BASE = "https://vpn.mozilla.org"
SERVER_LIST_URL = ("https://firefox.settings.services.mozilla.com/v1/buckets/main/"
                   "collections/vpn-serverlist/records")
USER_AGENT = "TipsTopNetwork/2.0 (Foxy)"


def _request_json(url: str, *, data: bytes | None = None,
                  headers: dict | None = None, timeout: float = 30.0) -> dict:
    request = urllib.request.Request(url, data=data, method="POST" if data is not None else "GET")
    request.add_header("User-Agent", USER_AGENT)
    for key, value in (headers or {}).items():
        request.add_header(key, value)
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def refresh_access_token(refresh_token: str) -> tuple[str, str]:
    body = urllib.parse.urlencode({
        "client_id": FXA_CLIENT_ID,
        "grant_type": "refresh_token",
        "refresh_token": refresh_token,
        "scope": FXA_SCOPE,
    }).encode("utf-8")
    result = _request_json(OAUTH_TOKEN_URL, data=body,
                           headers={"Content-Type": "application/x-www-form-urlencoded"})
    access = str(result.get("access_token", ""))
    if not access:
        raise EngineError("FxA did not return an access token. Paste a fresh token.")
    return access, str(result.get("refresh_token", refresh_token))


def guardian_proxy_pass(access_token: str) -> str:
    headers = {"Authorization": f"Bearer {access_token}"}
    try:
        result = _request_json(f"{GUARDIAN_BASE}/api/v1/fpn/token", headers=headers)
    except Exception:
        # Entitlement may need activation first (same flow as Android).
        _request_json(f"{GUARDIAN_BASE}/api/v1/fpn/activate", data=b"", headers=headers)
        result = _request_json(f"{GUARDIAN_BASE}/api/v1/fpn/token", headers=headers)
    token = str(result.get("token", ""))
    if not token:
        raise EngineError("Guardian did not issue a proxy pass.")
    return token


def fetch_servers() -> list[dict]:
    """Remote-Settings FPN server list -> [{host, port, country}]."""
    result = _request_json(SERVER_LIST_URL)
    servers: list[dict] = []
    for record in result.get("data", []):
        if not isinstance(record, dict):
            continue
        country_obj = record.get("country") if isinstance(record.get("country"), dict) else record
        code = str(country_obj.get("code") or country_obj.get("country_code") or "").upper()
        entries = record.get("servers") or record.get("hosts") or []
        if isinstance(entries, dict):
            entries = [entries]
        for entry in entries:
            if not isinstance(entry, dict):
                continue
            host = str(entry.get("hostname") or entry.get("host") or entry.get("server") or "")
            try:
                port = int(entry.get("port") or 443)
            except (TypeError, ValueError):
                port = 443
            if host:
                servers.append({"host": host, "port": port, "country": code})
        if not entries:
            host = str(record.get("hostname") or record.get("host") or "")
            if host:
                servers.append({"host": host, "port": 443, "country": code})
    return servers


def build_foxybox_config(server: dict, proxy_pass: str, listen_port: int, version: int) -> dict:
    outbound: dict = {
        "type": "http", "tag": "proxy-out",
        "server": server["host"], "server_port": server["port"],
        "version": version,
        "disable_version_fallback": True,
        "dynamic_bearer_token": False,
        "headers": {"Proxy-Authorization": f"Bearer {proxy_pass}"},
        "tls": {"enabled": True, "server_name": server["host"]},
    }
    if version != 3:
        outbound["tls"]["utls"] = {"enabled": True, "fingerprint": "firefox"}
    if version == 2:
        outbound.update({
            "max_concurrent_streams": 100,
            "stream_receive_window": "16 MB",
            "connection_receive_window": "32 MB",
            "idle_timeout": "30s",
            "keep_alive_period": "15s",
        })
    return {
        "log": {"level": "warn", "timestamp": False},
        "dns": {"servers": [{"type": "local", "tag": "local"}], "final": "local"},
        "inbounds": [{
            "type": "mixed", "tag": "mixed-in",
            "listen": "127.0.0.1", "listen_port": listen_port,
        }],
        "outbounds": [outbound, {"type": "direct", "tag": "direct-out"}],
        "route": {
            "rules": [{"ip_is_private": True, "outbound": "direct-out"}],
            "final": "proxy-out",
            "default_domain_resolver": "local",
        },
    }


class FoxyCoordinator(SocksEngineCoordinator):
    engine_id = ENGINE_FOXY
    socks_port = 21838
    http_port = 21839

    def _verify_timeout(self) -> float:
        return 12.0

    def _access_token(self, status: StatusFn) -> str:
        settings = STORE.section(ENGINE_FOXY)
        access = str(settings.get("access_token", "")).strip()
        refresh = str(settings.get("refresh_token", "")).strip()
        if not access and not refresh:
            raise EngineError(
                "Not signed in. Paste your Mozilla (Firefox account) token on the "
                "Firefox VPN card first."
            )
        if refresh:
            status("starting", "در حال تازه‌سازی نشست فایرفاکس…", "Refreshing the Firefox session…")
            try:
                access, new_refresh = refresh_access_token(refresh)
                settings["access_token"] = access
                settings["refresh_token"] = new_refresh
                STORE.save()
                return access
            except Exception:
                if access:
                    return access
                # The pasted token may be an access token rather than a
                # refresh token; try it directly before giving up.
                return refresh
        return access

    def _launch(self, status: StatusFn) -> CoreProcess:
        exe = require_binary("foxybox.exe")
        access = self._access_token(status)
        status("starting", "در حال دریافت مجوز Guardian…", "Fetching the Guardian proxy pass…")
        try:
            proxy_pass = guardian_proxy_pass(access)
        except Exception as exc:  # noqa: BLE001
            raise EngineError(f"Guardian would not issue a proxy pass: {exc}") from exc
        status("starting", "در حال دریافت فهرست سرورها…", "Loading the Firefox server list…")
        try:
            servers = fetch_servers()
        except Exception as exc:  # noqa: BLE001
            raise EngineError(f"Could not load the Firefox server list: {exc}") from exc
        if not servers:
            raise EngineError("Firefox server list is empty right now — try again in a few minutes.")
        wanted = str(STORE.section(ENGINE_FOXY).get("country", "")).strip().upper()
        server = (next((s for s in servers if s["country"] == wanted), None)
                  or next((s for s in servers if s["country"] == "REC"), None)
                  or servers[0])
        folder = self.workdir("foxy")
        cfg_file = folder / "foxybox.json"
        last_tail = ""
        for version in (2, 1, 3):
            config = build_foxybox_config(server, proxy_pass, self.socks_port, version)
            cfg_file.write_text(json.dumps(config, indent=1), encoding="utf-8")
            proc = CoreProcess(
                [str(exe), "run", "-c", str(cfg_file), "-D", str(folder), "--disable-color"],
                cwd=folder, on_line=lambda line: self._log(f"[foxy] {line}"),
            )
            if wait_for_socks(self.socks_port, proc, timeout=10.0):
                deadline = time.monotonic() + 12.0
                while time.monotonic() < deadline and proc.poll() is None:
                    if verify_through_socks(self.socks_port):
                        self._cleanup_files.append(cfg_file)
                        status("starting", f"تونل MASQUE (HTTP/{version}) برقرار شد…",
                               f"MASQUE tunnel (HTTP/{version}) is up…")
                        return proc
                    time.sleep(0.75)
            last_tail = proc.tail()
            proc.stop()
        raise EngineError(
            "Firefox VPN started but no traffic passed through the MASQUE tunnel "
            f"(tried HTTP/2, HTTP/1.1, HTTP/3).\n{last_tail}"
        )
