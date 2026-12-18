"""Phone LAN gateway (branch 4 safe part + honest ARP limitation).

What is implemented and testable now: an explicit-proxy gateway. When
the tunnel output runs, sing-box also listens on the PC's LAN address;
the phone sets that address as its Wi-Fi proxy and its traffic follows
the same routing rules (Iran/direct exceptions, then tunnel). The
inbound is bound to the LAN IP only and route rules reject sources
outside the home network.

What is NOT faked: the automatic ARP-spoofing gateway from UAC 1.1.4
(phone needs no proxy setting) requires Npcap, administrator rights and
a real LAN to verify ARP restore after crash; it is not enabled until
those exist on Armin's network. The plan reports that limitation
explicitly and the owner record carries the gateway section so a future
ARP implementation plugs into the same recovery path.
"""

from __future__ import annotations

import ipaddress
import socket
from dataclasses import dataclass

GATEWAY_PORT = 10810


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


def gateway_plan(enabled: bool, lan: LanInfo | None = None,
                 port: int = GATEWAY_PORT) -> dict:
    """Structured, honest gateway plan for UI/diagnostics/tests."""
    lan = lan if lan is not None else detect_lan()
    plan = {
        "enabled": bool(enabled),
        "kind": "explicit-proxy",
        "listen": lan.address,
        "port": int(port),
        "network": lan.network,
        "assumed_prefix": lan.assumed_prefix,
        "phone_proxy": f"{lan.address}:{port}" if lan.address else "",
        "arp_auto_gateway": False,
        "arp_limitation": (
            "automatic ARP gateway needs Npcap + administrator + real-LAN "
            "verification; not enabled, not faked"),
        "ready": bool(enabled and lan.address),
        "warning": (
            "any device on the home network that knows the address can "
            "use this proxy while the tunnel runs; trusted LAN only"),
    }
    if enabled and not lan.address:
        plan["ready"] = False
        plan["warning"] = "no LAN address detected; gateway cannot listen"
    return plan


def recover_gateway(record: dict, arp_restorer=None) -> bool:
    """Recovery hook for the owner record's gateway section.

    Explicit-proxy state dies with the sing-box inbound: nothing to
    restore. A future ARP section must go through a real restorer;
    without one we report failure so the record is kept, never pretend.
    """
    section = record.get("gateway") if isinstance(record, dict) else None
    if not section:
        return True
    if section.get("kind") == "explicit-proxy":
        return True
    if arp_restorer is not None:
        return bool(arp_restorer(record))
    return False
