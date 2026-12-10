"""BPB package (Windows parity): settings, hooks, geo guard, chain."""
from __future__ import annotations

import copy
import json

from uac_desktop import bpb


def _varint(value: int) -> bytes:
    out = bytearray()
    while True:
        byte = value & 0x7F
        value >>= 7
        if value:
            out.append(byte | 0x80)
        else:
            out.append(byte)
            return bytes(out)


def _geo_dat(codes) -> bytes:
    """Minimal geosite.dat/geoip.dat: field-1 entries, field 1 = code,
    field 2 = a skipped blob (domain/IP payload stand-in)."""
    out = bytearray()
    for code in codes:
        raw = code.encode()
        entry = b"\x0a" + _varint(len(raw)) + raw + b"\x12\x03abc"
        out += b"\x0a" + _varint(len(entry)) + entry
    return bytes(out)


def _geo_dir(tmp_path, geosite=(), geoip=()):
    (tmp_path / "geosite.dat").write_bytes(_geo_dat(geosite))
    (tmp_path / "geoip.dat").write_bytes(_geo_dat(geoip))
    return tmp_path


def test_defaults_off_and_byte_identical():
    s = bpb.BpbSettings()
    assert bpb.fragment_finalmask(s) is None
    assert bpb.udp_noise_finalmask(s) is None
    assert bpb.sanction_routing_rules("socks-in", s) == []
    assert bpb.sanction_dns_servers(s) == []
    assert bpb.block_routing_rules("socks-in", s) == []
    assert bpb.block_dns_servers(s) == []
    assert bpb.chain_outbound("proxy", s) is None
    assert bpb.chain_routing_rules("socks-in", "proxy", s) == []
    config = {"inbounds": [{"tag": "socks-in"}],
              "outbounds": [{"tag": "proxy", "protocol": "vless"}],
              "routing": {"domainStrategy": "AsIs", "rules": []}}
    before = copy.deepcopy(config)
    assert bpb.apply_to_xray_config(
        config, inbound_tags=["socks-in"], current=s) is config
    assert config == before
    assert json.dumps(config) == json.dumps(before)


def test_settings_roundtrip_and_validation(tmp_path):
    store = bpb.BpbStore(tmp_path / "bpb.json")
    saved = store.update(bpb.BpbSettings(
        fragment_enabled=True, fragment_packets="bogus",
        fragment_length=bpb.BpbRange(5000, 1), udp_noise_count=99,
        sanction_dns="not a dns", sanction_categories=frozenset(
            {"openai", "nope"}),
        sanction_custom_domains=("HTTPS://Example.COM/path", "bad domain"),
        chain_uri="ftp://example.com"))
    assert saved.fragment_packets == "tlshello"
    assert saved.fragment_length == bpb.BpbRange(1, 2000)
    assert saved.udp_noise_count == bpb.MAX_NOISE_COUNT
    assert saved.sanction_dns == bpb.DEFAULT_SANCTION_DNS
    assert saved.sanction_categories == frozenset({"openai"})
    assert saved.sanction_custom_domains == ("example.com",)
    assert saved.chain_uri == ""
    reloaded = bpb.BpbStore(tmp_path / "bpb.json").snapshot()
    assert reloaded == saved


def test_fragment_and_noise_finalmask_shapes():
    s = bpb.BpbSettings(fragment_enabled=True, udp_noise_enabled=True,
                        udp_noise_count=3)
    mask = bpb.fragment_finalmask(s)
    assert mask == {"tcp": [{"type": "fragment", "settings": {
        "packets": "tlshello", "lengths": ["100-200"],
        "delays": ["10-20"], "maxSplit": "2-2"}}]}
    noise = bpb.udp_noise_finalmask(s)
    packets = noise["udp"][0]["settings"]["noise"]
    assert len(packets) == 3
    assert packets[0] == {"rand": "40-70", "randRange": "0-255",
                          "delay": "1-5"}
    stream = {"network": "tcp", "security": "tls"}
    assert bpb.apply_fragment(stream, "tls", s)
    assert stream["finalmask"] == mask
    # Existing mask and non-TLS are left alone.
    assert not bpb.apply_fragment(stream, "tls", s)
    assert not bpb.apply_fragment({}, "reality", s)


def test_sanction_rules_dns_and_geo_guard(tmp_path):
    geo = _geo_dir(tmp_path, geosite=["openai", "microsoft"])
    s = bpb.BpbSettings(sanction_enabled=True,
                        sanction_custom_domains=("example.com",))
    rules = bpb.sanction_routing_rules(["socks-in", "http-in"], s,
                                       geo_dir=geo)
    assert rules[0] == {"type": "field", "inboundTag": ["dns-sanction"],
                        "outboundTag": "direct"}
    domains = rules[1]["domain"]
    assert "geosite:openai" in domains
    assert "geosite:docker" not in domains  # absent from dat: guarded
    assert "domain:example.com" in domains
    assert rules[1]["inboundTag"] == ["socks-in", "http-in"]
    servers = bpb.sanction_dns_servers(s, geo_dir=geo)
    assert servers[0]["address"] == "178.22.122.100"
    assert servers[0]["tag"] == "dns-sanction"
    assert "docker" in bpb.sanction_missing_categories(s, geo_dir=geo)


def test_block_plan_geosite_guarded(tmp_path):
    geo = _geo_dir(tmp_path, geosite=["category-ads-all"],
                   geoip=[])
    logs = []
    s = bpb.BpbSettings(block_ads=True, block_malware=True,
                        block_phishing=True)
    plan = bpb.block_plan(s, geo_dir=geo, log=logs.append)
    assert plan.domain_entries == ("geosite:category-ads-all",)
    assert plan.ip_entries == ()
    assert plan.active == ("ads",)
    assert plan.missing == ("malware", "phishing")
    assert any("missing=malware,phishing" in line for line in logs)
    rules = bpb.block_routing_rules("socks-in", s, geo_dir=geo)
    assert rules[0]["inboundTag"] == ["dns-block"]
    assert rules[1]["domain"] == ["geosite:category-ads-all"]
    assert rules[1]["outboundTag"] == "block"
    servers = bpb.block_dns_servers(s, geo_dir=geo)
    assert servers[0]["skipFallback"] is True

    # Malware present in both dat files -> domain + IP rules.
    geo2 = _geo_dir(tmp_path / "b", geosite=["malware"], geoip=["malware"]) \
        if (tmp_path / "b").mkdir() is None else None
    plan2 = bpb.block_plan(bpb.BpbSettings(block_malware=True), geo_dir=geo2)
    assert plan2.domain_entries == ("geosite:malware",)
    assert plan2.ip_entries == ("geoip:malware",)


def test_block_missing_dat_emits_nothing(tmp_path):
    logs = []
    s = bpb.BpbSettings(block_ads=True)
    plan = bpb.block_plan(s, geo_dir=tmp_path, log=logs.append)
    assert not plan.is_active
    assert plan.missing == ("ads",)
    assert bpb.block_routing_rules("socks-in", s, geo_dir=tmp_path) == []
    assert any("unavailable" in line for line in logs)


def test_category_names_parse_and_fail_safe(tmp_path):
    dat = tmp_path / "geosite.dat"
    dat.write_bytes(_geo_dat(["OpenAI", "category-ads-all"]))
    assert bpb.category_names(dat) == {"openai", "category-ads-all"}
    dat.write_bytes(b"\xff\xff garbage")
    assert bpb.category_names(dat) == set()
    assert bpb.category_names(tmp_path / "missing.dat") == set()


def test_chain_socks_http_and_masking():
    s = bpb.BpbSettings(chain_enabled=True,
                        chain_uri="socks5://user:secret@1.2.3.4:1080")
    logs = []
    outbound = bpb.chain_outbound("proxy", s, log=logs.append)
    assert outbound["tag"] == "chain-exit"
    assert outbound["protocol"] == "socks"
    assert outbound["streamSettings"]["sockopt"]["dialerProxy"] == "proxy"
    rules = bpb.chain_routing_rules(["socks-in"], "proxy", s)
    assert [r["network"] for r in rules] == ["tcp", "udp"]
    assert all(r["outboundTag"] == "chain-exit" for r in rules)
    assert bpb.masked_chain_label(s) == "SOCKS · 1.2.3.4:1080"
    assert all("secret" not in line for line in logs)

    http = bpb.BpbSettings(chain_enabled=True,
                           chain_uri="http://5.6.7.8:8080")
    rules = bpb.chain_routing_rules(["socks-in"], "proxy", http)
    # HTTP chains are TCP-only: UDP stays on the main outbound.
    assert rules[0]["outboundTag"] == "chain-exit"
    assert rules[1]["outboundTag"] == "proxy"


def test_chain_vless_via_panel_parser():
    uri = ("vless://12345678-1234-1234-1234-123456789abc@example.com:443"
           "?security=tls&sni=example.com#chain")
    s = bpb.BpbSettings(chain_enabled=True, chain_uri=uri)
    outbound = bpb.chain_outbound("proxy", s)
    assert outbound["protocol"] == "vless"
    assert outbound["tag"] == "chain-exit"
    assert outbound["streamSettings"]["sockopt"]["dialerProxy"] == "proxy"
    assert "12345678" not in bpb.masked_chain_label(s)
    assert bpb.parse_chain_uri("not a uri") is None
    assert bpb.parse_chain_uri("socks5://no-port") is None


def test_apply_to_xray_config_order(tmp_path):
    geo = _geo_dir(tmp_path, geosite=["openai", "category-ads-all"])
    s = bpb.BpbSettings(
        sanction_enabled=True,
        sanction_categories=frozenset({"openai"}),
        block_ads=True, chain_enabled=True,
        chain_uri="socks5://1.2.3.4:1080")
    config = {
        "inbounds": [{"tag": "socks-in"}, {"tag": "http-in"}],
        "outbounds": [{"tag": "proxy", "protocol": "vless"},
                      {"tag": "direct", "protocol": "freedom"},
                      {"tag": "block", "protocol": "blackhole"}],
        "routing": {"domainStrategy": "AsIs", "rules": [
            {"type": "field", "ip": ["127.0.0.0/8"],
             "outboundTag": "direct"},
            {"type": "field", "domain": ["geosite:category-ir"],
             "outboundTag": "direct"},
        ]},
    }
    out = bpb.apply_to_xray_config(
        config, inbound_tags=["socks-in", "http-in"], current=s, geo_dir=geo)
    tags = [o["tag"] for o in out["outbounds"]]
    assert tags == ["proxy", "chain-exit", "direct", "block"]
    rules = out["routing"]["rules"]
    outbound_tags = [r["outboundTag"] for r in rules]
    # dns rules, LAN, sanction, Iran-direct, block, chain tcp/udp final.
    assert outbound_tags == ["direct", "block", "proxy", "direct",
                             "direct", "direct", "block",
                             "chain-exit", "chain-exit"]
    assert out["dns"]["tag"] == "dns-query"
    assert [srv.get("tag") for srv in out["dns"]["servers"]] == [
        "dns-sanction", "dns-block", None]  # + plain fallback resolver
    assert out["inbounds"][0]["sniffing"]["routeOnly"] is True


def test_udp_noise_bounded_and_ip_literal_only():
    off = bpb.BpbSettings()
    assert bpb.send_udp_noise_burst("127.0.0.1", 9, off) == 0
    on = bpb.BpbSettings(udp_noise_enabled=True, udp_noise_count=2,
                         udp_noise_delay_ms=bpb.BpbRange(0, 0))
    assert bpb.send_udp_noise_burst("example.com", 443, on) == 0
    assert bpb.send_udp_noise_burst("127.0.0.1", 0, on) == 0
    sent = []

    class FakeSocket:
        def __enter__(self):
            return self

        def __exit__(self, *_exc):
            return False

        def sendto(self, payload, address):
            sent.append((len(payload), address))
            return len(payload)

    real_socket = bpb.socket.socket
    bpb.socket.socket = lambda *_a, **_k: FakeSocket()
    try:
        assert bpb.send_udp_noise_burst("127.0.0.1", 443, on) == 2
    finally:
        bpb.socket.socket = real_socket
    assert len(sent) == 2
    assert all(40 <= size <= 70 for size, _addr in sent)
