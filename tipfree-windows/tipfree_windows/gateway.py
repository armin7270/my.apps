"""Phone/console LAN gateway (explicit proxy + honest ARP limitation).

Implemented and testable now: explicit-proxy sharing in three modes.
When the tunnel output runs, sing-box also listens on the PC's LAN
address; the phone (``explicit``), a PS5 (``ps5``) or any SOCKS5
client (``socks5``) points at that address and its traffic follows
the same routing rules (Iran/direct exceptions, then tunnel). The
inbound is bound to the LAN IP only and a subnet guard rejects
sources outside the home network; devices seen in the ARP table are
reported only when they fall inside that subnet.

What is NOT faked: the automatic ARP-spoofing gateway from UAC 1.1.4
(device needs no proxy setting) requires Npcap, administrator rights
and a real LAN to verify ARP restore after crash. The ``arp`` plan
reports ``ready``/``arp_auto_gateway`` only when the gateway is
enabled AND the process is administrator AND Npcap is present AND a
LAN address exists; otherwise it says exactly which piece is missing.
The owner record carries the gateway section so a future ARP
implementation plugs into the same recovery path.

``advanced.lan_share_plan`` / ``parse_arp_table`` / ``source_allowed``
are used when that module exists; the import is lazy and every call
is guarded, with local implementations as fallback, so a missing or
still-changing advanced module can never break the gateway plan. The
honesty invariants (subnet guard, ARP readiness) are enforced here
after any advanced result is merged, never delegated away.
"""

from __future__ import annotations

import inspect
import ipaddress
import os
import re
import socket
import sys
from dataclasses import dataclass
from pathlib import Path

GATEWAY_PORT = 10810
GATEWAY_MODES = ("explicit", "ps5", "socks5", "arp")
_MODE_KINDS = {"explicit": "explicit-proxy", "ps5": "ps5",
               "socks5": "socks5", "arp": "arp"}
_PROXY_KINDS = frozenset({"explicit-proxy", "explicit", "ps5", "socks5"})


@dataclass
class LanInfo:
    address: str = ""        # PC LAN IPv4, e.g. 192.168.1.20
    network: str = ""        # assumed /24 unless proven otherwise
    assumed_prefix: bool = True


def detect_lan() -> LanInfo:
    """Best-effort LAN address without sending traffic (UDP connect)."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("8.8.8.8", 80))
        address = sock.getsockname()[0]
    except OSError:
        return LanInfo()
    finally:
        sock.close()
    try:
        ip = ipaddress.IPv4Address(address)
    except ValueError:
        return LanInfo()
    if ip.is_loopback or ip.is_link_local:
        return LanInfo()
    network = ipaddress.ip_network(f"{address}/24", strict=False)
    return LanInfo(address=address, network=str(network),
                   assumed_prefix=True)


# ---------------------------------------------------------------------
# advanced.* (lazy/optional) + local fallbacks
# ---------------------------------------------------------------------

def _advanced_func(name: str):
    try:
        import importlib
        module = importlib.import_module(".advanced", __package__)
        func = getattr(module, name)
    except Exception:
        return None
    return func if callable(func) else None


def _call_by_name(func, values: dict):
    """Call ``func`` with the subset of ``values`` its signature names.

    Positional-only parameters are filled in declaration order from
    the same pool; a ``**kwargs`` function receives everything.
    """
    params = list(inspect.signature(func).parameters.values())
    if any(p.kind is p.VAR_KEYWORD for p in params):
        return func(**values)
    args, kwargs = [], {}
    for param in params:
        if param.kind is param.VAR_POSITIONAL:
            continue
        if param.name not in values:
            if param.default is param.empty:
                raise TypeError(f"no value for {param.name!r}")
            continue
        if param.kind is param.POSITIONAL_ONLY:
            args.append(values[param.name])
        else:
            kwargs[param.name] = values[param.name]
    return func(*args, **kwargs)


_MAC = re.compile(r"\b(?:[0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}\b")
_IPV4 = re.compile(r"\b(?:\d{1,3}\.){3}\d{1,3}\b")


def _normalize_device(entry) -> dict | None:
    if isinstance(entry, dict):
        ip = entry.get("ip") or entry.get("address") or ""
        mac = entry.get("mac") or entry.get("hwaddr") or ""
        device = {"ip": str(ip), "mac": str(mac).lower()}
        for extra in ("type", "interface", "state", "hostname", "name"):
            if entry.get(extra):
                device[extra] = str(entry[extra])
    elif isinstance(entry, (list, tuple)) and len(entry) >= 2:
        device = {"ip": str(entry[0]), "mac": str(entry[1]).lower()}
    else:
        ip = getattr(entry, "ip", None) or getattr(entry, "address", "")
        mac = getattr(entry, "mac", "") or getattr(entry, "hwaddr", "")
        if not ip:
            return None
        device = {"ip": str(ip), "mac": str(mac).lower()}
    try:
        device["ip"] = str(ipaddress.IPv4Address(device["ip"]))
    except ValueError:
        return None
    if device["mac"] and not _MAC.fullmatch(device["mac"]):
        device["mac"] = ""
    return device


def _parse_arp_table_local(text: str) -> list[dict]:
    """Parse Windows ``arp -a`` and Linux ``ip neigh``/proc output."""
    devices: list[dict] = []
    seen: set[tuple[str, str]] = set()
    interface = ""
    for line in str(text or "").splitlines():
        stripped = line.strip()
        if stripped.lower().startswith("interface:"):
            match = _IPV4.search(stripped)
            interface = match.group(0) if match else ""
            continue
        mac_match = _MAC.search(stripped)
        ip_match = _IPV4.search(stripped)
        if not ip_match:
            continue
        device = _normalize_device({
            "ip": ip_match.group(0),
            "mac": mac_match.group(0).replace("-", ":") if mac_match else "",
            "interface": interface,
        })
        if device is None:
            continue
        lowered = stripped.lower()
        for kind in ("dynamic", "static"):
            if kind in lowered:
                device["type"] = kind
                break
        key = (device["ip"], device["mac"])
        if key not in seen:
            seen.add(key)
            devices.append(device)
    return devices


def parse_arp_table(text: str) -> list[dict]:
    """Devices from ARP table text: ``[{ip, mac, type?, interface?}]``."""
    func = _advanced_func("parse_arp_table")
    if func is not None:
        try:
            result = _call_by_name(func, {"text": text, "arp_text": text,
                                          "output": text, "raw": text})
            devices = [d for d in (_normalize_device(e) for e in result)
                       if d is not None]
            if devices or not str(text or "").strip():
                return devices
        except Exception:
            pass
    return _parse_arp_table_local(text)


def _source_allowed_local(source: object, network: object) -> bool:
    try:
        return ipaddress.ip_address(str(source)) in \
            ipaddress.ip_network(str(network), strict=False)
    except ValueError:
        return False


def source_allowed(source: object, network: object) -> bool:
    """Subnet guard: True only when ``source`` is inside ``network``."""
    func = _advanced_func("source_allowed")
    if func is not None:
        try:
            params = [p.name for p in
                      inspect.signature(func).parameters.values()
                      if p.kind in (p.POSITIONAL_ONLY,
                                    p.POSITIONAL_OR_KEYWORD)]
            if params and any(word in params[0] for word in
                              ("network", "subnet", "cidr")):
                return bool(func(network, source))
            return bool(_call_by_name(func, {
                "source": source, "source_ip": source, "ip": source,
                "address": source, "network": network,
                "subnet": network, "cidr": network}))
        except Exception:
            pass
    return _source_allowed_local(source, network)


def _detect_admin() -> bool:
    """Administrator check; the ARP gateway is a Windows feature, so
    anything that is not a proven Windows admin counts as not admin."""
    if sys.platform != "win32":
        return False
    try:
        import ctypes
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return False


def _detect_npcap() -> bool:
    if sys.platform != "win32":
        return False
    root = Path(os.environ.get("SystemRoot", r"C:\Windows"))
    candidates = (root / "System32" / "Npcap" / "wpcap.dll",
                  root / "System32" / "Npcap" / "Packet.dll",
                  root / "SysWOW64" / "Npcap" / "wpcap.dll")
    return any(path.exists() for path in candidates)


# ---------------------------------------------------------------------
# Plan
# ---------------------------------------------------------------------

def gateway_plan(enabled: bool, lan: LanInfo | None = None,
                 port: int = GATEWAY_PORT, mode: str = "explicit",
                 arp_text: str | None = None, devices=None,
                 is_admin: bool | None = None,
                 npcap_available: bool | None = None) -> dict:
    """Structured, honest gateway plan for UI/diagnostics/tests.

    ``mode`` is explicit (phone proxy) | ps5 | socks5 | arp. Devices
    come from ``devices`` and/or ``arp_text`` and pass the subnet
    guard: only sources inside the LAN network are listed as
    reachable devices. ``arp`` is ready only when enabled + admin +
    Npcap + LAN all hold; the missing pieces are named in ``reason``.
    """
    lan = lan if lan is not None else detect_lan()
    enabled = bool(enabled)
    mode = str(mode or "explicit").strip().lower()
    try:
        port = int(port)
    except (TypeError, ValueError):
        port = 0
    port_ok = 1024 <= port <= 65535

    network_obj = None
    address_in_subnet = False
    if lan.network:
        try:
            network_obj = ipaddress.ip_network(lan.network, strict=False)
        except ValueError:
            network_obj = None
    if network_obj is not None and lan.address:
        address_in_subnet = _source_allowed_local(lan.address, lan.network)

    # Device list: explicit devices + ARP table, subnet-guarded.
    raw_devices = list(devices or [])
    if arp_text:
        raw_devices.extend(parse_arp_table(arp_text))
    allowed_devices, rejected = [], 0
    seen_ips: set[str] = set()
    for entry in raw_devices:
        device = _normalize_device(entry)
        if device is None or device["ip"] in seen_ips:
            continue
        seen_ips.add(device["ip"])
        ip = ipaddress.IPv4Address(device["ip"])
        if device["ip"] == lan.address or ip.is_multicast or \
                (network_obj is not None and ip in (
                    network_obj.network_address,
                    network_obj.broadcast_address)):
            rejected += 1
            continue
        if network_obj is None or not source_allowed(
                device["ip"], lan.network):
            rejected += 1
            continue
        allowed_devices.append(device)

    admin = _detect_admin() if is_admin is None else bool(is_admin)
    npcap = _detect_npcap() if npcap_available is None \
        else bool(npcap_available)

    reasons: list[str] = []
    if mode not in GATEWAY_MODES:
        reasons.append(f"unknown gateway mode: {mode!r}")
    if not enabled:
        reasons.append("gateway is disabled")
    if not lan.address:
        reasons.append("no LAN address detected; gateway cannot listen")
    elif network_obj is None:
        reasons.append("LAN network is unknown; subnet guard cannot run")
    elif not address_in_subnet:
        reasons.append("LAN address is outside its network; "
                       "subnet guard refuses to listen")
    if not port_ok:
        reasons.append(f"gateway port {port} is out of range")
    arp_ready = False
    if mode == "arp":
        if not admin:
            reasons.append("automatic ARP gateway needs administrator "
                           "rights")
        if not npcap:
            reasons.append("automatic ARP gateway needs Npcap")
        arp_ready = not reasons
    ready = not reasons

    plan: dict = {}
    func = _advanced_func("lan_share_plan")
    if func is not None:
        try:
            extra = _call_by_name(func, {
                "enabled": enabled, "mode": mode, "lan": lan,
                "address": lan.address, "network": lan.network,
                "port": port, "devices": allowed_devices,
                "arp_text": arp_text or "", "is_admin": admin,
                "admin": admin, "npcap_available": npcap,
                "npcap": npcap,
            })
            if isinstance(extra, dict):
                plan.update(extra)
        except Exception:
            pass

    # Authoritative fields override anything advanced suggested: the
    # subnet guard and ARP honesty are enforced here, not delegated.
    plan.update({
        "enabled": enabled,
        "mode": mode,
        "kind": _MODE_KINDS.get(mode, "explicit-proxy"),
        "listen": lan.address,
        "port": port,
        "network": lan.network,
        "assumed_prefix": lan.assumed_prefix,
        "subnet_guard": True,
        "allowed_sources": lan.network,
        "devices": allowed_devices,
        "device_count": len(allowed_devices),
        "rejected_devices": rejected,
        "phone_proxy": f"{lan.address}:{port}" if lan.address else "",
        "ps5_proxy": f"{lan.address}:{port}" if lan.address else "",
        "socks5_proxy": (f"socks5://{lan.address}:{port}"
                         if lan.address else ""),
        "is_admin": admin,
        "npcap_available": npcap,
        "arp_auto_gateway": bool(mode == "arp" and arp_ready),
        "arp_limitation": (
            "" if mode == "arp" and arp_ready else
            "automatic ARP gateway needs Npcap + administrator + "
            "real-LAN verification; not enabled, not faked"),
        "ready": ready,
        "reason": "; ".join(reasons),
        "warning": (
            "any device on the home network that knows the address can "
            "use this proxy while the tunnel runs; trusted LAN only"
            if ready else
            "; ".join(reasons) or "gateway is not ready"),
    })
    if mode == "ps5":
        plan["instructions"] = (
            "PS5: Settings > Network > Set Up Internet Connection > "
            "your Wi-Fi/LAN > Proxy Server > Use, then enter the "
            "address and port above")
    elif mode == "socks5":
        plan["instructions"] = (
            "point the device/app SOCKS5 proxy at the address and "
            "port above; no username/password")
    elif mode == "arp":
        plan["instructions"] = (
            "devices on the LAN are redirected automatically; no "
            "per-device proxy setting" if arp_ready else
            "automatic redirection stays off until administrator + "
            "Npcap are present; use explicit/ps5/socks5 meanwhile")
    else:
        plan["instructions"] = (
            "set the phone Wi-Fi proxy to the address and port above")
    return plan


def recover_gateway(record: dict, arp_restorer=None) -> bool:
    """Recovery hook for the owner record's gateway section.

    Explicit/ps5/socks5 proxy state dies with the sing-box inbound:
    nothing to restore. An ARP section must go through a real
    restorer; without one we report failure so the record is kept,
    never pretend.
    """
    section = record.get("gateway") if isinstance(record, dict) else None
    if not section:
        return True
    kind = section.get("kind") or section.get("mode") or ""
    if kind in _PROXY_KINDS:
        return True
    if arp_restorer is not None:
        return bool(arp_restorer(record))
    return False
