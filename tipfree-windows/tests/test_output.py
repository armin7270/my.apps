"""Branch 4: unified output config, split routing, gateway, manager."""
import json
import os
import socket
import sys
import threading
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import pytest

from tipfree_windows import gateway, output
from tipfree_windows.owner import OwnerStore
from tipfree_windows.proxy import MemoryBackend, applied_values, entries_equal, snapshot_values
from tipfree_windows.settings import Settings

USER_PROXY = {
    "ProxyEnable": {"exists": True, "value": 1, "type": 4},
    "ProxyServer": {"exists": True, "value": "10.0.0.9:3128", "type": 1},
    "ProxyOverride": {"exists": True, "value": "intranet.local", "type": 1},
}


def req(**kw):
    base = dict(mode="tun", upstream_socks_port=19090, listen_port=10808,
                routing_mode="bypass", bypass_apps=["chrome.exe"],
                direct_domains=["example.ir"], direct_ips=["10.9.0.0/16"])
    base.update(kw)
    return output.OutputRequest(**base)


def rules(cfg):
    return cfg["route"]["rules"]


def test_tun_config_whole_device():
    cfg = output.build_singbox_config(req())
    tun = cfg["inbounds"][0]
    assert tun["type"] == "tun" and tun["interface_name"] == "TipFree"
    assert tun["auto_route"] is True and tun["strict_route"] is True
    assert tun["mtu"] == 1400 and tun["stack"] == "mixed"
    assert {"protocol": "dns", "action": "hijack-dns"} in rules(cfg)
    assert cfg["dns"]["final"] == "remote-dns"
    assert cfg["dns"]["servers"][0]["detour"] == "proxy"
    assert cfg["route"]["final"] == "proxy"
    assert output.validate_config(cfg) == []


def test_proxy_and_local_inbounds():
    for mode in ("proxy", "local"):
        cfg = output.build_singbox_config(req(mode=mode))
        assert [i["type"] for i in cfg["inbounds"]] == ["mixed"]
        assert cfg["inbounds"][0]["listen"] == "127.0.0.1"
        assert not any(r.get("action") == "hijack-dns" for r in rules(cfg))


def test_split_bypass_process_rule_real():
    cfg = output.build_singbox_config(req())
    assert {"process_name": ["chrome.exe"], "action": "route",
            "outbound": "direct"} in rules(cfg)
    # helpers always direct and cannot be selected away
    cfg2 = output.build_singbox_config(
        req(bypass_apps=["sing-box.exe", "TipFree.exe", "firefox.exe"]))
    process_rules = [r["process_name"] for r in rules(cfg2)
                     if "process_name" in r]
    assert ["firefox.exe"] in process_rules
    assert not any("sing-box.exe" in names and len(names) == 1
                   for names in process_rules)


def test_routing_only_and_all():
    cfg = output.build_singbox_config(req(routing_mode="only"))
    assert cfg["route"]["final"] == "direct"
    assert {"process_name": ["chrome.exe"], "action": "route",
            "outbound": "proxy"} in rules(cfg)
    cfg = output.build_singbox_config(req(routing_mode="all"))
    assert cfg["route"]["final"] == "proxy"
    assert not any(r.get("process_name") == ["chrome.exe"]
                   for r in rules(cfg))


def test_iran_and_direct_rules_and_dns():
    cfg = output.build_singbox_config(req())
    assert {"domain_suffix": ["ir"], "action": "route",
            "outbound": "direct"} in rules(cfg)
    assert {"domain_suffix": ["example.ir"], "action": "route",
            "outbound": "direct"} in rules(cfg)
    assert {"ip_cidr": ["10.9.0.0/16"], "action": "route",
            "outbound": "direct"} in rules(cfg)
    dns_local = [r for r in cfg["dns"]["rules"]
                 if r.get("server") == "local-dns"]
    assert dns_local and "ir" in dns_local[0]["domain_suffix"]
    cfg_off = output.build_singbox_config(req(iran_direct=False))
    assert not any(r.get("domain_suffix") == ["ir"] for r in rules(cfg_off))


def test_iran_rule_sets_only_when_packaged(tmp_path):
    cfg = output.build_singbox_config(req(rule_set_dir=tmp_path))
    assert "rule_set" not in cfg["route"]  # no fake geo data
    (tmp_path / "geoip-ir.srs").write_bytes(b"fake")
    cfg = output.build_singbox_config(req(rule_set_dir=tmp_path))
    assert cfg["route"]["rule_set"][0]["tag"] == "geoip-ir"
    assert any(r.get("rule_set") == ["geoip-ir"] for r in rules(cfg))


def test_filters_and_mtu_stack_alternatives():
    cfg = output.build_singbox_config(req(filter_quic=True))
    assert {"ip_version": 6, "action": "reject", "method": "default"} in rules(cfg)
    assert {"protocol": "stun", "action": "reject"} in rules(cfg)
    assert {"protocol": "quic", "action": "reject"} in rules(cfg)
    assert cfg["dns"]["strategy"] == "ipv4_only"
    for stack, mtu in output.TUN_ATTEMPTS:
        cfg = output.build_singbox_config(req(stack=stack, mtu=mtu))
        assert cfg["inbounds"][0]["stack"] == stack
        assert cfg["inbounds"][0]["mtu"] == mtu
    cfg = output.build_singbox_config(
        req(filter_ipv6=False, filter_webrtc=False))
    assert not any(r.get("ip_version") == 6 for r in rules(cfg))
    assert cfg["dns"]["strategy"] == "prefer_ipv4"


def test_gateway_inbound_scoped_to_lan():
    cfg = output.build_singbox_config(req(
        gateway_enabled=True, gateway_listen="192.168.1.20",
        gateway_network="192.168.1.0/24"))
    gw = [i for i in cfg["inbounds"] if i["tag"] == "gateway-in"]
    assert gw and gw[0]["listen"] == "192.168.1.20"
    assert any(r.get("inbound") == "gateway-in" and r.get("invert")
               for r in rules(cfg))
    assert any(r.get("source_ip_cidr") == ["192.168.1.0/24"]
               and r.get("outbound") == "proxy" for r in rules(cfg))
    assert cfg["inbounds"][0]["strict_route"] is False


def test_validate_request_rejects_bad_input():
    bad = req(mode="vpn", routing_mode="some", mtu=900, stack="fast",
              bypass_apps=["chrome"], direct_domains=["no domain"],
              direct_ips=["999.1.1.1"], listen_port=19090)
    errors = output.validate_request(bad)
    assert len(errors) >= 7
    with pytest.raises(output.OutputError):
        output.build_singbox_config(bad)


def test_from_settings_and_summary():
    settings = Settings(connection_mode="proxy", routing_mode="only",
                        bypass_apps=["chrome.exe"], tun_mtu=1280,
                        tun_stack="gvisor")
    request = output.OutputRequest.from_settings(settings, 19090)
    summary = output.config_summary(request)
    assert summary["mode"] == "proxy" and summary["final"] == "direct"
    assert summary["process_rules"] >= 2


def test_gateway_plan_honest_about_arp():
    lan = gateway.LanInfo(address="192.168.1.20",
                          network="192.168.1.0/24")
    plan = gateway.gateway_plan(True, lan)
    assert plan["ready"] and plan["phone_proxy"] == "192.168.1.20:10810"
    assert plan["arp_auto_gateway"] is False
    assert "Npcap" in plan["arp_limitation"]
    assert gateway.gateway_plan(True, gateway.LanInfo())["ready"] is False
    assert gateway.recover_gateway(
        {"gateway": {"kind": "explicit-proxy"}}) is True
    assert gateway.recover_gateway(
        {"gateway": {"kind": "arp"}}) is False  # never pretend


def test_manager_missing_binary_fails_honestly(tmp_path, monkeypatch):
    monkeypatch.delenv("TIPFREE_SINGBOX", raising=False)
    manager = output.OutputManager(
        owner_store=OwnerStore(tmp_path / "o.json"),
        proxy_backend=MemoryBackend(),
        singbox_path=tmp_path / "sing-box.exe",
        config_path=tmp_path / "singbox.json")
    with pytest.raises(output.OutputError, match="not packaged"):
        manager.start(req(mode="local"))
    assert OwnerStore(tmp_path / "o.json").read() is None


def _free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


@pytest.mark.skipif(not os.environ.get("TIPFREE_SINGBOX"),
                    reason="real sing-box binary not provided")
def test_manager_real_singbox_local_and_proxy(tmp_path):
    """Real sing-box: local mixed inbound serves, proxy mode applies and
    restores the (memory) system proxy, owner record cleans up."""
    listen = _free_port()
    upstream = _free_port()  # nothing there; output still must start
    backend = MemoryBackend(USER_PROXY)
    store = OwnerStore(tmp_path / "o.json")
    manager = output.OutputManager(
        owner_store=store, proxy_backend=backend,
        config_path=tmp_path / "singbox.json",
        watchdog_spawner=lambda token: True)
    try:
        info = manager.start(req(mode="proxy", listen_port=listen,
                                 upstream_socks_port=upstream,
                                 bypass_apps=[], direct_domains=[],
                                 direct_ips=[]))
        assert manager.running and info["pid"]
        assert entries_equal(snapshot_values(backend),
                             applied_values(listen, listen))
        record = store.read()
        assert record["helpers"][0]["exe"] == "sing-box.exe"
        assert record["proxy"]["snapshot"]["ProxyServer"]["value"] \
            == "10.0.0.9:3128"
        with socket.create_connection(("127.0.0.1", listen), timeout=2):
            pass
    finally:
        manager.stop()
    assert not manager.running
    assert entries_equal(snapshot_values(backend), USER_PROXY)
    assert store.read() is None


@pytest.mark.skipif(not os.environ.get("TIPFREE_SINGBOX"),
                    reason="real sing-box binary not provided")
def test_real_singbox_check_all_modes(tmp_path):
    binary = Path(os.environ["TIPFREE_SINGBOX"])
    for mode in output.MODES:
        for routing_mode in output.ROUTING_MODES:
            cfg = output.build_singbox_config(
                req(mode=mode, routing_mode=routing_mode,
                    gateway_enabled=True, gateway_listen="192.168.1.20",
                    gateway_network="192.168.1.0/24", filter_quic=True))
            path = tmp_path / f"{mode}-{routing_mode}.json"
            path.write_text(json.dumps(cfg), encoding="utf-8")
            ok, detail = output.check_with_binary(binary, path)
            assert ok, f"{mode}/{routing_mode}: {detail}"


@pytest.mark.skipif(not os.environ.get("TIPFREE_SINGBOX"),
                    reason="real sing-box binary not provided")
def test_real_traffic_through_local_output(tmp_path):
    """End-to-end: HTTP request through TipFree local output -> upstream
    SOCKS (second sing-box, direct) -> local HTTP server. Real bytes."""
    import http.server
    import subprocess
    import time

    binary = os.environ["TIPFREE_SINGBOX"]
    upstream_port, listen_port = _free_port(), _free_port()
    upstream_cfg = {
        "log": {"level": "warn"},
        "inbounds": [{"type": "mixed", "tag": "in", "listen": "127.0.0.1",
                      "listen_port": upstream_port}],
        "outbounds": [{"type": "direct", "tag": "direct"}],
        "route": {"final": "direct"},
    }
    upstream_path = tmp_path / "upstream.json"
    upstream_path.write_text(json.dumps(upstream_cfg), encoding="utf-8")
    upstream_proc = subprocess.Popen(
        [binary, "run", "-c", str(upstream_path)],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            body = b"tipfree-output-ok"
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args):
            pass

    server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    manager = output.OutputManager(
        owner_store=OwnerStore(tmp_path / "o.json"),
        proxy_backend=MemoryBackend(),
        config_path=tmp_path / "singbox.json",
        watchdog_spawner=lambda token: True)
    try:
        # wait upstream listen
        for _ in range(50):
            try:
                with socket.create_connection(
                        ("127.0.0.1", upstream_port), timeout=0.2):
                    break
            except OSError:
                time.sleep(0.1)
        manager.start(req(mode="local", listen_port=listen_port,
                          upstream_socks_port=upstream_port,
                          bypass_apps=[], direct_domains=[], direct_ips=[],
                          iran_direct=False, filter_ipv6=False,
                          filter_webrtc=False))
        target = f"http://127.0.0.1:{server.server_port}/"
        with socket.create_connection(("127.0.0.1", listen_port),
                                      timeout=5) as sock:
            sock.sendall(f"GET {target} HTTP/1.0\r\n"
                         f"Host: 127.0.0.1:{server.server_port}\r\n\r\n"
                         .encode())
            response = b""
            while True:
                chunk = sock.recv(4096)
                if not chunk:
                    break
                response += chunk
        assert b"tipfree-output-ok" in response, response[:400]
    finally:
        manager.stop()
        server.shutdown()
        upstream_proc.terminate()
        upstream_proc.wait(timeout=5)
