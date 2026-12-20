"""3.2.7 restored engines: Xray/Direct/Clean IP/GameDNS + SNI scan."""
import base64
import json
import sys
import threading
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from tipfree_windows import killswitch, output as output_mod, scan
from tipfree_windows import wizard_probe, xray_links
from tipfree_windows.coordinators import (CleanIpCoordinator,
                                          DirectCoordinator,
                                          EngineCoordinator,
                                          GameDnsCoordinator,
                                          XrayCoordinator)
from tipfree_windows.settings import Settings

VLESS = ("vless://11111111-2222-3333-4444-555555555555@edge.example.com"
         ":443?security=tls&sni=www.google.com&type=ws&host=cdn.example.com"
         "&path=%2Fws&fp=chrome&ech=QUJD#My%20Config")
TROJAN = "trojan://s3cret@host.example.net:8443?sni=a.example.com#T1"


def test_parse_vless_trojan_vmess_and_bad():
    link = xray_links.parse_link(VLESS)
    assert link.protocol == "vless" and link.port == 443
    assert link.name == "My Config"
    assert link.params["ech"] == "QUJD"
    trojan = xray_links.parse_link(TROJAN)
    assert trojan.protocol == "trojan" and trojan.credential == "s3cret"
    vmess_payload = {"add": "1.2.3.4", "port": "443", "id": "uuid-1",
                     "ps": "VM", "net": "ws", "host": "h.example.com",
                     "path": "/p", "tls": "tls", "sni": "s.example.com"}
    vmess = "vmess://" + base64.b64encode(
        json.dumps(vmess_payload).encode()).decode()
    parsed = xray_links.parse_link(vmess)
    assert parsed.protocol == "vmess" and parsed.address == "1.2.3.4"
    assert xray_links.parse_link("not a link") is None
    assert xray_links.parse_link("vless://@") is None


def test_parse_subscription_base64():
    body = base64.b64encode(f"{VLESS}\n{TROJAN}\n".encode()).decode()
    links = xray_links.parse_links(body)
    assert [link.protocol for link in links] == ["vless", "trojan"]


def test_build_outbound_ech_mux_no_secret_in_label():
    link = xray_links.parse_link(VLESS)
    outbound = xray_links.build_outbound(link, mux=True)
    assert outbound["streamSettings"]["tlsSettings"]["echConfigList"] \
        == "QUJD"
    assert outbound["streamSettings"]["wsSettings"]["path"] == "/ws"
    assert outbound["mux"]["enabled"] is True
    assert "11111111" not in link.label
    config = xray_links.build_config(link, 19090)
    assert config["inbounds"][0]["port"] == 19090


def test_auto_feed_mirror_fallback_and_ranking():
    calls = []

    def opener(request, timeout=15):
        calls.append(request.full_url)
        if "raw.githubusercontent" in request.full_url:
            raise OSError("blocked")

        class Resp:
            def read(self):
                return f"{VLESS}\n{TROJAN}\n".encode()

            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False
        return Resp()

    links = xray_links.fetch_auto_links(opener=opener)
    assert len(links) == 2 and len(calls) == 2  # mirror fallback
    ranked = xray_links.rank_links(
        links, prober=lambda link: 50.0 if link.protocol == "trojan"
        else None)
    assert [link.protocol for link in ranked] == ["trojan"]


def test_facade_has_all_engines_gamedns_not_in_auto():
    facade = EngineCoordinator()
    assert set(facade.coordinators) == {
        "xray", "direct", "pow", "tor", "geph", "clean_ip", "gamedns"}
    assert isinstance(facade.coordinators["xray"], XrayCoordinator)
    assert isinstance(facade.coordinators["direct"], DirectCoordinator)
    assert isinstance(facade.coordinators["clean_ip"],
                      CleanIpCoordinator)
    assert isinstance(facade.coordinators["gamedns"],
                      GameDnsCoordinator)
    assert facade.coordinators["gamedns"].deliverable == frozenset()
    text = (Path(__file__).resolve().parent.parent
            / "tipfree_windows" / "coordinators.py").read_text(
                encoding="utf-8")
    assert '("xray", "direct", "pow", "tor", "geph",' in text


def test_gamedns_output_dns_only():
    req = output_mod.OutputRequest.from_settings(
        Settings(), upstream_socks_port=0, dns_server="10.202.10.10")
    assert req.dns_only and req.dns_server == "10.202.10.10"
    config = output_mod.build_singbox_config(req)
    assert config["route"]["final"] == "direct"
    remote = config["dns"]["servers"][0]
    assert remote["server"] == "10.202.10.10"
    assert remote["detour"] == "direct"
    assert config["experimental"]["cache_file"]["enabled"] is True
    bad = output_mod.OutputRequest(dns_only=True, dns_server="nope")
    assert output_mod.validate_request(bad)


def test_dns_race_ranking_injected():
    servers = [scan.DnsServer("1.1.1.1", "A", "public"),
               scan.DnsServer("8.8.8.8", "B", "public")]
    ranked = scan.race_dns(
        servers, domains=["example.com"],
        query=lambda ip, domain, timeout: 10.0 if ip == "8.8.8.8"
        else None)
    assert [r.server.ip for r in ranked] == ["8.8.8.8"]


def test_sni_scan_ranking_injected():
    results = scan.scan_snis(
        snis=["dead.example.com", "live.example.com"],
        peers=["1.1.1.1"],
        prober=lambda peer, sni, timeout: 30.0
        if sni.startswith("live") else None)
    assert results[0].sni == "live.example.com"
    assert results[1].ms is None


def test_killswitch_allows_xray_helper():
    assert "xray.exe" in killswitch.ALLOWED_HELPER_NAMES
    assert "xray.exe" not in killswitch.FORBIDDEN_HELPER_NAMES
    assert "xray.exe" in output_mod.HELPER_PROCESSES


def test_wizard_probe_restored_and_gamedns_never_wins():
    probes = [
        wizard_probe.EngineProbe("gamedns", True, 5.0),
        wizard_probe.EngineProbe("xray", True, 80.0),
        wizard_probe.EngineProbe("direct", True, 100.0),
    ]
    assert wizard_probe.recommend(probes) == "xray"
    only_dns = [wizard_probe.EngineProbe("gamedns", True, 5.0)]
    assert wizard_probe.recommend(only_dns) == "auto"
    result = wizard_probe.probe_all(probers={
        "xray": lambda p, c: wizard_probe.EngineProbe("xray", True, 1),
        "gamedns": lambda p, c: wizard_probe.EngineProbe(
            "gamedns", True, 1),
    })
    assert [p.key for p in result] == ["xray", "gamedns"]
