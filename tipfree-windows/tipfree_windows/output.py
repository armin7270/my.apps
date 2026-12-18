"""Unified output layer (branch 4): TUN / system proxy / local proxy.

One sing-box process serves every mode, fed by the engine coordinator's
local SOCKS exit (branch 6): TUN captures the whole device, system-proxy
mode points WinINET at a local mixed inbound with transactional restore,
local mode only listens on 127.0.0.1. Split tunneling is real sing-box
process_name rules; Iran-direct is .ir domain suffix plus optional
packaged geoip/geosite rule-sets; direct domain/IP/CIDR rules, DNS
inside the tunnel, IPv6/WebRTC/QUIC filters and MTU/stack alternatives
all come from the UAC 1.1.4 skeleton (Floxu1, GPL-3.0).

Ownership is the branch-3 unified owner record: written before any
system mutation, helpers inside a kill-on-close job, proxy watchdog
armed in proxy mode. If the sing-box helper is not packaged yet, start
fails honestly — no fake output, no fake "connected".
"""

from __future__ import annotations

import json
import os
import socket
import subprocess
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

from . import lifecycle, paths, routing
from .owner import OwnerStore, helper_identity, new_record
from .proxy import WindowsProxy, default_backend

Log = Callable[[str], None]
MODES = ("tun", "proxy", "local")
ROUTING_MODES = ("all", "bypass", "only")
STACKS = ("mixed", "gvisor", "system")
# (stack, mtu) repair ladder from the UAC TUN guard, tried in order by
# the coordinator when a TUN attempt fails health checks.
TUN_ATTEMPTS = (("mixed", 1400), ("gvisor", 1280), ("system", 1280))
HELPER_PROCESSES = ("sing-box.exe", "uac-direct.exe", "uac-psiphon.exe",
                    "tor.exe", "lyrebird.exe", "geph5-client.exe",
                    "tipfree-wfp-guard.exe", "TipFree.exe")
SING_BOX_VERSION = "1.13.14"


class OutputError(RuntimeError):
    pass


@dataclass
class OutputRequest:
    mode: str = "tun"                    # tun | proxy | local
    upstream_socks_port: int = 0         # engine coordinator's SOCKS exit
    listen_port: int = 10808             # mixed inbound (proxy/local/tun)
    routing_mode: str = "bypass"         # all | bypass | only
    bypass_apps: list = field(default_factory=list)
    direct_domains: list = field(default_factory=list)
    direct_ips: list = field(default_factory=list)
    iran_direct: bool = True
    dns: str = "tunnel"                  # tunnel | cloudflare | google | system
    filter_ipv6: bool = True
    filter_webrtc: bool = True
    filter_quic: bool = False
    mtu: int = 1400
    stack: str = "mixed"
    gateway_enabled: bool = False
    gateway_listen: str = ""             # LAN IP for phone explicit proxy
    gateway_port: int = 10810
    gateway_network: str = ""            # e.g. 192.168.1.0/24
    rule_set_dir: Path | None = None     # packaged geoip/geosite .srs
    dns_only: bool = False               # GameDNS: DNS-only TUN
    dns_server: str = ""                 # GameDNS winner resolver

    @classmethod
    def from_settings(cls, settings, upstream_socks_port: int,
                      gateway_listen: str = "",
                      gateway_network: str = "",
                      dns_server: str = "") -> "OutputRequest":
        return cls(
            mode=settings.connection_mode,
            upstream_socks_port=upstream_socks_port,
            listen_port=settings.proxy_port,
            routing_mode=settings.routing_mode,
            bypass_apps=list(settings.bypass_apps),
            direct_domains=list(settings.direct_domains),
            direct_ips=list(settings.direct_ips),
            iran_direct=settings.iran_direct,
            dns=settings.dns,
            filter_ipv6=settings.tun_filter_ipv6,
            filter_webrtc=settings.tun_filter_webrtc,
            filter_quic=settings.tun_filter_quic,
            mtu=getattr(settings, "tun_mtu", 1400),
            stack=getattr(settings, "tun_stack", "mixed"),
            gateway_enabled=settings.gateway_lan,
            gateway_listen=gateway_listen,
            gateway_network=gateway_network,
            rule_set_dir=paths.bundle_root() / "assets" / "rules",
            dns_only=bool(dns_server),
            dns_server=dns_server,
        )


def validate_request(req: OutputRequest) -> list[str]:
    errors: list[str] = []
    if req.mode not in MODES:
        errors.append(f"unknown output mode {req.mode!r}")
    if req.routing_mode not in ROUTING_MODES:
        errors.append(f"unknown routing mode {req.routing_mode!r}")
    if req.stack not in STACKS:
        errors.append(f"unknown TUN stack {req.stack!r}")
    ports = [("listen_port", req.listen_port),
             ("gateway_port", req.gateway_port)]
    if not req.dns_only:
        ports.append(("upstream_socks_port", req.upstream_socks_port))
    for name, port in ports:
        if not (1 <= int(port or 0) <= 65535):
            errors.append(f"{name} out of range: {port}")
    if not req.dns_only and req.listen_port == req.upstream_socks_port:
        errors.append("listen_port must differ from upstream_socks_port")
    if req.dns_only:
        if req.mode != "tun":
            errors.append("GameDNS DNS-only output requires TUN mode")
        try:
            routing.normalize_ip_or_cidr(req.dns_server)
            if "/" in req.dns_server:
                raise ValueError
        except ValueError:
            errors.append(f"invalid GameDNS resolver {req.dns_server!r}")
    if not (1200 <= int(req.mtu or 0) <= 1500):
        errors.append(f"MTU out of range 1200-1500: {req.mtu}")
    for app in req.bypass_apps:
        try:
            routing.normalize_process(app)
        except ValueError:
            errors.append(f"invalid bypass app {app!r}")
    for domain in req.direct_domains:
        try:
            routing.normalize_domain(domain)
        except ValueError:
            errors.append(f"invalid direct domain {domain!r}")
    for ip in req.direct_ips:
        try:
            routing.normalize_ip_or_cidr(ip)
        except ValueError:
            errors.append(f"invalid direct IP/CIDR {ip!r}")
    if req.gateway_enabled and req.gateway_listen:
        try:
            routing.normalize_ip_or_cidr(req.gateway_listen)
        except ValueError:
            errors.append(f"invalid gateway listen {req.gateway_listen!r}")
    if req.gateway_network:
        try:
            routing.normalize_ip_or_cidr(req.gateway_network)
        except ValueError:
            errors.append(f"invalid gateway network {req.gateway_network!r}")
    return errors


def _clean_processes(apps: list) -> list[str]:
    protected = {name.lower() for name in HELPER_PROCESSES}
    cleaned: list[str] = []
    for app in apps or []:
        try:
            name = routing.normalize_process(app)
        except ValueError:
            continue
        if name.lower() in protected:
            continue  # helpers always direct; cannot be selected away
        if name.lower() not in {c.lower() for c in cleaned}:
            cleaned.append(name)
    return cleaned


def _rule_sets(req: OutputRequest) -> tuple[list[dict], list[str]]:
    """Packaged Iran geo rule-sets, only when the files really exist."""
    sets, tags = [], []
    if req.rule_set_dir:
        for tag, filename in (("geoip-ir", "geoip-ir.srs"),
                              ("geosite-ir", "geosite-ir.srs")):
            path = Path(req.rule_set_dir) / filename
            if path.exists():
                sets.append({"type": "local", "tag": tag,
                             "format": "binary", "path": str(path)})
                tags.append(tag)
    return sets, tags


def build_singbox_config(req: OutputRequest) -> dict:
    errors = validate_request(req)
    if errors:
        raise OutputError("; ".join(errors))
    apps = _clean_processes(req.bypass_apps)
    domains = [routing.normalize_domain(d) for d in req.direct_domains]
    ips = [routing.normalize_ip_or_cidr(i) for i in req.direct_ips]
    rule_sets, iran_tags = _rule_sets(req) if req.iran_direct else ([], [])

    rules: list[dict] = [{"action": "sniff", "timeout": "300ms"}]
    if req.mode == "tun":
        rules.append({"protocol": "dns", "action": "hijack-dns"})
        rules.append({"port": 53, "action": "hijack-dns"})
    # Loop prevention: our own helpers never enter the tunnel.
    rules.append({"process_name": list(HELPER_PROCESSES),
                  "action": "route", "outbound": "direct"})
    # Leak filters (UAC TUN guard semantics).
    if req.filter_ipv6:
        rules.append({"ip_version": 6, "action": "reject",
                      "method": "default"})
    if req.filter_webrtc:
        rules.append({"protocol": "stun", "action": "reject"})
    if req.filter_quic:
        rules.append({"protocol": "quic", "action": "reject"})
        rules.append({"network": "udp", "port": 443, "action": "reject"})
    # LAN gateway: only the home network may use the phone inbound.
    if req.gateway_enabled and req.gateway_listen and req.gateway_network:
        rules.append({"inbound": "gateway-in",
                      "source_ip_cidr": [req.gateway_network],
                      "invert": True, "action": "reject"})
    # Private/LAN destinations stay direct (except gateway clients
    # reaching out, handled by the source rule below).
    rules.append({"ip_is_private": True, "action": "route",
                  "outbound": "direct"})
    if domains:
        rules.append({"domain_suffix": domains, "action": "route",
                      "outbound": "direct"})
    if ips:
        rules.append({"ip_cidr": ips, "action": "route",
                      "outbound": "direct"})
    if req.iran_direct:
        rules.append({"domain_suffix": ["ir"], "action": "route",
                      "outbound": "direct"})
        if iran_tags:
            rules.append({"rule_set": iran_tags, "action": "route",
                          "outbound": "direct"})
    # Phone gateway clients always tunnel (after direct exceptions).
    if req.gateway_enabled and req.gateway_network and not req.dns_only:
        rules.append({"source_ip_cidr": [req.gateway_network],
                      "action": "route", "outbound": "proxy"})
    # Split tunneling by process name. GameDNS is DNS-only: everything
    # except hijacked DNS goes direct (lowest ping, exit unchanged).
    final = "direct" if req.dns_only else "proxy"
    if not req.dns_only and req.routing_mode == "bypass" and apps:
        rules.append({"process_name": apps, "action": "route",
                      "outbound": "direct"})
    elif not req.dns_only and req.routing_mode == "only":
        if apps:
            rules.append({"process_name": apps, "action": "route",
                          "outbound": "proxy"})
        final = "direct"

    inbounds: list[dict] = []
    if req.mode == "tun":
        inbounds.append({
            "type": "tun", "tag": "tun-in", "interface_name": "TipFree",
            "address": ["172.19.0.1/30", "fdfe:dcba:9876::1/126"],
            "mtu": int(req.mtu), "auto_route": True,
            "strict_route": not bool(req.gateway_network),
            "stack": req.stack,
        })
    inbounds.append({"type": "mixed", "tag": "local-in",
                     "listen": "127.0.0.1",
                     "listen_port": int(req.listen_port)})
    if req.gateway_enabled and req.gateway_listen:
        inbounds.append({"type": "mixed", "tag": "gateway-in",
                         "listen": req.gateway_listen,
                         "listen_port": int(req.gateway_port)})

    remote_server = (req.dns_server if req.dns_only else
                     "8.8.8.8" if req.dns == "google" else "1.1.1.1")
    dns_rules: list[dict] = []
    local_suffixes = list(domains) + (["ir"] if req.iran_direct else [])
    if local_suffixes and req.dns != "system":
        dns_rules.append({"domain_suffix": local_suffixes,
                          "action": "route", "server": "local-dns"})
    config = {
        "log": {"level": "warn", "timestamp": True},
        "dns": {
            "servers": [
                {"type": "udp" if req.dns_only else "tcp",
                 "tag": "remote-dns",
                 "server": remote_server, "server_port": 53,
                 "detour": "direct" if req.dns_only else "proxy"},
                {"type": "local", "tag": "local-dns"},
            ],
            "rules": dns_rules,
            "final": ("remote-dns" if req.dns_only else
                      "local-dns" if req.dns == "system" else "remote-dns"),
            "strategy": "ipv4_only" if req.filter_ipv6 else "prefer_ipv4",
        },
        "inbounds": inbounds,
        "outbounds": (
            [{"type": "direct", "tag": "direct"}] if req.dns_only else
            [{"type": "socks", "tag": "proxy", "server": "127.0.0.1",
              "server_port": int(req.upstream_socks_port), "version": "5"},
             {"type": "direct", "tag": "direct"}]),
        "route": {
            "rules": rules,
            "final": final,
            "auto_detect_interface": True,
            "default_domain_resolver": "local-dns",
        },
    }
    if rule_sets:
        config["route"]["rule_set"] = rule_sets
    problems = validate_config(config)
    if problems:
        raise OutputError("generated config invalid: " + "; ".join(problems))
    return config


def validate_config(config: dict) -> list[str]:
    """Structural validation independent of the sing-box binary."""
    errors: list[str] = []
    if not isinstance(config, dict):
        return ["config is not an object"]
    inbound_tags = [i.get("tag") for i in config.get("inbounds") or []]
    outbound_tags = [o.get("tag") for o in config.get("outbounds") or []]
    if len(set(inbound_tags)) != len(inbound_tags) or None in inbound_tags:
        errors.append("inbound tags must be unique and present")
    if len(set(outbound_tags)) != len(outbound_tags) or None in outbound_tags:
        errors.append("outbound tags must be unique and present")
    for outbound in config.get("outbounds") or []:
        if outbound.get("type") not in ("socks", "direct"):
            errors.append(f"forbidden outbound type {outbound.get('type')!r}")
    route = config.get("route") or {}
    if route.get("final") not in outbound_tags:
        errors.append("route.final is not a defined outbound")
    for rule in route.get("rules") or []:
        if rule.get("action") == "route" \
                and rule.get("outbound") not in outbound_tags:
            errors.append(f"rule outbound {rule.get('outbound')!r} undefined")
        if rule.get("inbound") and rule["inbound"] not in inbound_tags:
            errors.append(f"rule inbound {rule['inbound']!r} undefined")
    dns = config.get("dns") or {}
    dns_tags = [s.get("tag") for s in dns.get("servers") or []]
    if dns.get("final") not in dns_tags:
        errors.append("dns.final is not a defined server")
    for inbound in config.get("inbounds") or []:
        if inbound.get("type") == "tun":
            for key in ("interface_name", "address", "mtu", "auto_route",
                        "stack"):
                if key not in inbound:
                    errors.append(f"tun inbound missing {key}")
        if inbound.get("type") == "mixed":
            port = inbound.get("listen_port") or 0
            if not (1 <= int(port) <= 65535):
                errors.append("mixed inbound port out of range")
    return errors


def config_summary(req: OutputRequest) -> dict:
    """Rule counts for the routing page / diagnostics (dry-run build)."""
    config = build_singbox_config(req)
    rules = config["route"]["rules"]
    return {
        "mode": req.mode,
        "routing_mode": req.routing_mode,
        "final": config["route"]["final"],
        "rules": len(rules),
        "process_rules": sum(1 for r in rules if "process_name" in r),
        "domain_rules": sum(1 for r in rules if "domain_suffix" in r),
        "ip_rules": sum(1 for r in rules if "ip_cidr" in r),
        "inbounds": [i["tag"] for i in config["inbounds"]],
        "dns_final": config["dns"]["final"],
    }


def find_singbox(app_dir: Path | None = None) -> Path | None:
    override = os.environ.get("TIPFREE_SINGBOX", "").strip()
    if override and Path(override).exists():
        return Path(override)
    root = app_dir or paths.app_dir()
    name = "sing-box.exe" if sys.platform == "win32" else "sing-box"
    override_dir = os.environ.get("TIPFREE_BIN_DIR", "").strip()
    roots = [Path(override_dir)] if override_dir else []
    roots += [root / "bin", root, paths.bundle_root() / "bin",
              paths.bundle_root()]
    for candidate_root in roots:
        candidate = candidate_root / name
        if candidate.exists():
            return candidate
    return None


def check_with_binary(binary: Path, config_path: Path,
                      timeout: float = 15.0) -> tuple[bool, str]:
    try:
        proc = subprocess.run([str(binary), "check", "-c", str(config_path)],
                              capture_output=True, text=True, timeout=timeout)
    except (OSError, subprocess.TimeoutExpired) as exc:
        return False, str(exc)
    output = (proc.stdout + proc.stderr).strip()
    return proc.returncode == 0, output[-800:]


def is_admin() -> bool:
    if sys.platform != "win32":
        return True
    import ctypes
    try:
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return False


class OutputManager:
    """Starts/stops the sing-box output process + system proxy state."""

    def __init__(self, log: Log | None = None,
                 owner_store: OwnerStore | None = None,
                 proxy_backend=None,
                 singbox_path: Path | None = None,
                 config_path: Path | None = None,
                 admin_check: Callable[[], bool] = is_admin,
                 watchdog_spawner: Callable[[str], bool] | None = None):
        self.log = log or (lambda _m: None)
        self.store = owner_store or OwnerStore()
        self.proxy = WindowsProxy(
            proxy_backend if proxy_backend is not None else default_backend(),
            self.store, self.log)
        self.singbox_path = singbox_path
        self.config_path = config_path or paths.data_dir() / "singbox.json"
        self.admin_check = admin_check
        self.watchdog_spawner = watchdog_spawner
        self._proc: subprocess.Popen | None = None
        self._job: lifecycle.JobObject | None = None
        self._request: OutputRequest | None = None
        self._log_handle = None

    @property
    def running(self) -> bool:
        return self._proc is not None and self._proc.poll() is None

    @property
    def request(self) -> OutputRequest | None:
        return self._request

    def start(self, req: OutputRequest) -> dict:
        if self.running:
            self.stop()
        errors = validate_request(req)
        if errors:
            raise OutputError("; ".join(errors))
        if req.mode == "tun" and sys.platform == "win32" \
                and not self.admin_check():
            raise OutputError(
                "TUN mode requires administrator access on Windows")
        binary = self.singbox_path or find_singbox()
        if binary is None or not Path(binary).exists():
            raise OutputError(
                f"sing-box {SING_BOX_VERSION} helper is not packaged "
                "in bin/ beside TipFree.exe; output not started, "
                "nothing faked")
        config = build_singbox_config(req)
        self.config_path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.config_path.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(config, ensure_ascii=False, indent=2),
                       encoding="utf-8")
        tmp.replace(self.config_path)
        ok, detail = check_with_binary(Path(binary), self.config_path)
        if not ok:
            raise OutputError(f"sing-box config check failed: {detail}")
        # Owner record before any system mutation. Merge into our
        # existing record so Kill Switch / engine sections (branches
        # 5/6) are never wiped by the output layer.
        existing = self.store.read_or_none()
        if existing is not None and existing.get("pid") == os.getpid():
            record = existing
            record["mode"] = req.mode
        else:
            record = new_record(req.mode)
        if req.mode == "tun":
            record["tun"] = {"interface": "TipFree", "stack": req.stack,
                             "mtu": int(req.mtu)}
        if req.gateway_enabled:
            record["gateway"] = {
                "kind": "explicit-proxy",
                "listen": req.gateway_listen,
                "port": int(req.gateway_port),
                "network": req.gateway_network,
            }
        self.store.write(record)
        try:
            self._job = lifecycle.JobObject(self.log)
            log_path = paths.data_dir() / "singbox.log"
            log_path.parent.mkdir(parents=True, exist_ok=True)
            self._log_handle = log_path.open("ab")
            self._proc = self._job.spawn(
                [str(binary), "run", "-c", str(self.config_path)],
                stdout=self._log_handle, stderr=self._log_handle)
            others = [h for h in (record.get("helpers") or [])
                      if str(h.get("exe") or "").lower()
                      != "sing-box.exe"]
            record["helpers"] = others + [
                helper_identity(self._proc.pid, "sing-box.exe")]
            self.store.write(record)
            self._wait_listen(req)
            if req.mode == "proxy":
                token = self.proxy.enable(req.listen_port, req.listen_port,
                                          mode="proxy")
                self._arm_watchdog(token)
            elif req.mode == "tun":
                token = self.proxy.suspend_for_tun(req.listen_port,
                                                   req.listen_port)
                self._arm_watchdog(token)
        except BaseException:
            self.stop()
            raise
        self._request = req
        self.log(f"output started mode={req.mode} routing={req.routing_mode} "
                 f"listen={req.listen_port} upstream={req.upstream_socks_port}")
        return {"mode": req.mode, "pid": self._proc.pid,
                "config": str(self.config_path)}

    def _arm_watchdog(self, token: str) -> None:
        if self.watchdog_spawner is not None:
            self.watchdog_spawner(token)
        else:
            lifecycle.spawn_proxy_watchdog(token, self.log)

    def _wait_listen(self, req: OutputRequest, timeout: float = 5.0) -> None:
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self._proc is None or self._proc.poll() is not None:
                raise OutputError(
                    "sing-box exited during startup; see singbox.log")
            try:
                with socket.create_connection(
                        ("127.0.0.1", int(req.listen_port)), timeout=0.3):
                    return
            except OSError:
                time.sleep(0.1)
        raise OutputError(
            f"sing-box did not listen on 127.0.0.1:{req.listen_port}")

    def stop(self) -> None:
        """Restore proxy, stop sing-box, clear ownership. Idempotent."""
        try:
            result = self.proxy.disable()
            if result != "none":
                self.log(f"output stop: system proxy {result}")
        except Exception as exc:
            self.log(f"output stop: proxy restore error {exc}")
        if self._proc is not None and self._proc.poll() is None:
            self._proc.terminate()
            try:
                self._proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self._proc.kill()
                try:
                    self._proc.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    self.log("output stop: sing-box did not exit; "
                             "job close will terminate it")
        self._proc = None
        if self._job is not None:
            self._job.close()
            self._job = None
        if self._log_handle is not None:
            try:
                self._log_handle.close()
            except OSError:
                pass
            self._log_handle = None
        # Clear only our own record (token check inside disable already
        # handled the proxy section; helpers/tun/gateway die with stop).
        # An armed Kill Switch section survives: its guard identity is
        # still owed to recovery until the coordinator releases it.
        record = self.store.read_or_none()
        if record is not None and record.get("pid") == os.getpid():
            if record.get("kill_switch"):
                record["helpers"] = [h for h in
                                     (record.get("helpers") or [])
                                     if not h.get("pid")]
                record["tun"] = None
                record["gateway"] = None
                self.store.write(record)
            else:
                self.store.clear(record.get("token"))
        self._request = None
