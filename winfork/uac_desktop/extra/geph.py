"""Geph engine (Blackdey/Android parity).

Launches the official ``geph5-client.exe`` with a JSON config file — the
same launch shape and the same verbatim broker table / broker keys as the
Android app (upstream geph5-app default-config @ geph5-client-v0.5.5).
Control is the newline-delimited JSON-RPC 2.0 protocol over a loopback
TCP port (Windows has no private unix-socket guarantee). Free anonymous
accounts are created through the client's own registration RPC; sign-in
is by account secret (code); the exit picker is fed by ``net_status``.
"""
from __future__ import annotations

import hashlib
import json
import socket
import time
from pathlib import Path
from typing import Callable

from ..paths import DATA_DIR
from . import ENGINE_GEPH
from .common import CoreProcess, EngineError, SocksEngineCoordinator, StatusFn, require_binary
from .store import STORE

SOCKS_PORT = 21828
HTTP_PORT = 21829
CONTROL_PORT = 21830


def _fronted(front: str, host: str) -> dict:
    return {"fronted": {"front": front, "host": host}}


def broker_table() -> dict:
    return {
        "priority_race": {
            "1500": {"aws_lambda": {
                "function_name": "geph-lambda-bouncer",
                "region": "us-east-1",
                "obfs_key": "855MJGAMB58MCPJBB97NADJ36D64WM2T:C4TN2M1H68VNMRVCCH57GDV2C5VN6V3RB8QMWP235D0P4RT2ACV7GVTRCHX3EC37",
            }},
            "1000": _fronted("https://gcore.com/", "broker-gcore.geph.io"),
            "0": _fronted("https://fonts.bunny.net/", "geph-broker-d5ff98b7.b-cdn.net"),
            "500": _fronted("https://www.cdn77.com/", "1826209743.rsc.cdn77.org"),
        }
    }


def broker_keys() -> dict:
    return {
        "master": "88c1d2d4197bed815b01a22cadfc6c35aa246dddb553682037a118aebfaa3954",
        "mizaru_free": "0558216cbab7a9c46f298f4c26e171add9af87d0694988b8a8fe52ee932aa754",
        "mizaru_plus": "cf6f58868c6d9459b3a63bc2bd86165631b3e916bad7f62b578cd9614e0bcb3b",
        "mizaru_bw": "3082010a0282010100d0ae53a794ea37bf2e100cb3a872177ec6c11e8375fdcbf92960ce0293465674eb1426a1841b7622a58979a5ff3f8aa2301a621545e9b90bb39d1a6bfda19d6ca1aae74a3192ddfd2b9558eb652c3c2c22f42bdde272852fb67d93cae5846213512c474bf799844aee019bf718f6fa64223be06364459fc8dec66796b141d450d730c4fffe1cac7df8f05591560afa44bcf274f6c0e2303b39c21ab09d19b459ee594512b8341f3d407c026e2509f42c6d89f82f6a3a36fd5c05ad423cd99ad39089403eb9122ea60ef6648afff65438e8e26ce41fa55b9b18741965c77a627bae947bd38fc345e9adab42d6c458f6e194e4232cfd3f04924d5a5e932fe769610203010001",
    }


def build_config(secret: str, exit_country: str, dry_run: bool,
                 socks_listen: str | None, cache_file: Path) -> dict:
    constraint: object = "auto" if not exit_country else {"country": exit_country.upper()}
    return {
        "socks5_listen": socks_listen,
        "http_proxy_listen": None,
        "pac_listen": None,
        "control_listen": f"127.0.0.1:{CONTROL_PORT}",
        "control_listen_unix": None,
        "exit_constraint": constraint,
        "allow_direct": not dry_run,
        "cache": str(cache_file).replace("\\", "/"),
        "broker": broker_table(),
        "tunneled_broker": {"direct": "https://broker.geph.io"},
        "broker_keys": broker_keys(),
        "port_forward": [],
        "spoof_dns": False,
        "passthrough_china": False,
        "allow_lan": True,
        "dry_run": dry_run,
        "credentials": {"secret": secret or ""},
        "sess_metadata": {"filter": {"nsfw": False, "ads": False}},
        "task_limit": None,
    }


def cache_file_for(secret: str) -> Path:
    folder = DATA_DIR / "extra" / "geph"
    folder.mkdir(parents=True, exist_ok=True)
    digest = hashlib.sha256((secret or "anon").encode("utf-8")).hexdigest()[:32]
    return folder / f"db-{digest}"


class GephControl:
    """Newline JSON-RPC 2.0 client for the geph5 control port."""

    def __init__(self, port: int = CONTROL_PORT) -> None:
        self._port = port

    def call(self, method: str, params: list | None = None, timeout: float = 15.0):
        request = {"jsonrpc": "2.0", "method": method, "params": params or [], "id": 1}
        with socket.create_connection(("127.0.0.1", self._port), timeout=timeout) as sock:
            sock.settimeout(timeout)
            sock.sendall((json.dumps(request) + "\n").encode("utf-8"))
            data = b""
            while b"\n" not in data:
                chunk = sock.recv(65536)
                if not chunk:
                    raise EngineError("Geph engine closed the control connection")
                data += chunk
        answer = json.loads(data.split(b"\n", 1)[0].decode("utf-8"))
        if "error" in answer and answer["error"]:
            error = answer["error"]
            message = error.get("message") if isinstance(error, dict) else str(error)
            raise EngineError(f"Geph: {message}")
        return answer.get("result")

    @staticmethod
    def _unwrap(value):
        if isinstance(value, dict) and len(value) == 1:
            if "Ok" in value:
                return value["Ok"]
            if "Err" in value:
                raise EngineError(f"Geph: {value['Err']}")
        return value

    def broker_rpc(self, method: str, params: list, timeout: float = 25.0):
        return self._unwrap(self.call("broker_rpc", [method, params], timeout))

    def start_registration(self) -> int:
        value = self._unwrap(self.call("start_registration", timeout=30.0))
        try:
            return int(value)
        except (TypeError, ValueError) as exc:
            raise EngineError("Geph returned no registration index") from exc

    def poll_registration(self, index: int) -> tuple[float, str | None]:
        value = self._unwrap(self.call("poll_registration", [index], timeout=10.0))
        if not isinstance(value, dict):
            return 0.0, None
        secret = value.get("secret")
        progress = value.get("progress") or 0.0
        try:
            progress = float(progress)
        except (TypeError, ValueError):
            progress = 0.0
        return progress, (secret if isinstance(secret, str) and secret.strip() else None)

    def net_status(self, timeout: float = 20.0) -> dict:
        value = self._unwrap(self.call("net_status", timeout=timeout))
        return value if isinstance(value, dict) else {}

    def stop(self) -> None:
        try:
            self.call("stop", timeout=2.0)
        except Exception:
            pass


def exit_countries(net_status: dict) -> list[tuple[str, str]]:
    """Tolerant parse of net_status exits -> [(country_code, label)]."""
    found: list[tuple[str, str]] = []
    exits = None
    for key in ("exits", "exit_list", "available_exits"):
        if isinstance(net_status.get(key), list):
            exits = net_status[key]
            break
    if exits is None and isinstance(net_status.get("status"), dict):
        return exit_countries(net_status["status"])
    for item in exits or []:
        if not isinstance(item, dict):
            continue
        code = str(item.get("country_code") or item.get("country") or item.get("cc") or "").upper()
        label = str(item.get("city") or item.get("name") or item.get("country_name") or code)
        if code and (code, label) not in found:
            found.append((code, label))
    return found


class _DryRun:
    """Short-lived geph5-client used for account work + the exit list."""

    def __init__(self, secret: str = "") -> None:
        self._secret = secret
        self.proc: CoreProcess | None = None
        self.control = GephControl()

    def __enter__(self) -> "_DryRun":
        exe = require_binary("geph5-client.exe")
        folder = DATA_DIR / "extra" / "geph"
        folder.mkdir(parents=True, exist_ok=True)
        config = build_config(self._secret, "", True, None, cache_file_for(self._secret))
        cfg_file = folder / "geph-query.json"
        cfg_file.write_text(json.dumps(config), encoding="utf-8")
        self.proc = CoreProcess([str(exe), "--config", str(cfg_file)], cwd=folder)
        deadline = time.monotonic() + 20.0
        while time.monotonic() < deadline:
            if self.proc.poll() is not None:
                raise EngineError(f"geph5-client exited during startup.\n{self.proc.tail()}")
            try:
                with socket.create_connection(("127.0.0.1", CONTROL_PORT), timeout=1.0):
                    return self
            except OSError:
                time.sleep(0.25)
        raise EngineError("geph5-client control port did not come up.")

    def __exit__(self, *_exc) -> None:
        self.control.stop()
        if self.proc is not None:
            self.proc.stop()


def create_free_account(on_progress: Callable[[float], None] | None = None) -> str:
    """Create a free anonymous Geph account; returns its secret."""
    with _DryRun("") as dry:
        index = dry.control.start_registration()
        deadline = time.monotonic() + 120.0
        while time.monotonic() < deadline:
            progress, secret = dry.control.poll_registration(index)
            if on_progress is not None:
                on_progress(progress)
            if secret:
                return secret
            time.sleep(1.0)
    raise EngineError("Geph free-account registration timed out.")


def fetch_exit_countries(secret: str) -> list[tuple[str, str]]:
    with _DryRun(secret) as dry:
        return exit_countries(dry.control.net_status())


class GephCoordinator(SocksEngineCoordinator):
    engine_id = ENGINE_GEPH
    socks_port = SOCKS_PORT
    http_port = HTTP_PORT

    def _verify_timeout(self) -> float:
        return 75.0

    def _launch(self, status: StatusFn) -> CoreProcess:
        exe = require_binary("geph5-client.exe")
        settings = STORE.section(ENGINE_GEPH)
        secret = str(settings.get("secret", "")).strip()
        country = self._session_lock or str(settings.get("country", "")).strip()
        folder = self.workdir("geph")
        config = build_config(secret, country, False, f"127.0.0.1:{self.socks_port}",
                              cache_file_for(secret))
        cfg_file = folder / "geph.json"
        cfg_file.write_text(json.dumps(config), encoding="utf-8")
        status("starting", "در حال شروع Geph…", "Starting Geph…")
        return CoreProcess(
            [str(exe), "--config", str(cfg_file)], cwd=folder,
            on_line=lambda line: self._log(f"[geph] {line}"),
        )

    def stop(self, status: StatusFn | None = None) -> None:
        GephControl().stop()
        super().stop(status)
