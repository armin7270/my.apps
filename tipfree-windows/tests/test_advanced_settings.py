"""Advanced settings: full engine defaults, deep merge, new global
fields, backup with engine settings, gateway modes (explicit/ps5/
socks5/arp). ``advanced.py`` is optional: these tests must pass with
or without it, so they assert the honesty/sanitizing invariants, not
which implementation produced them.
"""
import json
import sys
import types
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from tipfree_windows import gateway
from tipfree_windows.engines import ENGINE_KEYS
from tipfree_windows.settings import (Settings, SettingsStore,
                                      backup_checksum, contains_secret_keys,
                                      payload_checksum)
from tipfree_windows.stores import (DEFAULT_SETTINGS, EngineStore,
                                    default_settings, exportable_settings,
                                    sanitize_engine_settings)

EXPECTED_FIELDS = {
    "xray": {"spoof_method", "fake_sni", "ech", "reality_enabled",
             "reality_public_key", "reality_short_id", "reality_spider_x",
             "profiles", "bookmarks", "verified_configs", "operator",
             "tuning_preset", "mux", "probe_limit", "fallback",
             "config_link", "subscription_url"},
    "pow": {"recipe", "key_fetch", "firewall_profile", "speed_mode",
            "parallel_masque", "lowest_rtt", "direct_psiphon_first",
            "transport", "exit_chain", "h2_fragmentation", "ip_version",
            "scan_mode", "sni_priority", "countries", "strategies"},
    "direct": {"fragment_enabled", "fragment_lengths", "fragment_delays",
               "dns_mode", "custom_resolvers", "udp_noise", "block_quic",
               "ipv6", "scan_mode", "sni_priority"},
    "tor": {"transport", "custom_bridges", "entry_nodes", "exclude_nodes",
            "exclude_exit_nodes", "upstream_proxy", "bootstrap_timeout",
            "stall_timeout", "isolate_streams", "only_80_443", "ipv6",
            "socks_port", "http_port", "control_port", "dns_port",
            "batch_size", "max_batches", "fragment_first"},
    "clean_ip": {"carrier", "cache_cooldown_min", "candidates",
                 "scan_mode", "sni_priority"},
    "gamedns": {"servers", "domains", "disabled_defaults"},
    "geph": {"exit"},
    "auto": {"fast_ping_ms", "race_window_s", "race_window_mid_s",
             "carrier_profile"},
}


def test_default_settings_cover_all_eight_engines_deeply():
    assert set(DEFAULT_SETTINGS) == set(ENGINE_KEYS)
    assert len(DEFAULT_SETTINGS) == 8
    for key, fields in EXPECTED_FIELDS.items():
        assert fields <= set(DEFAULT_SETTINGS[key]), key
    # Nested blocks exist and are dicts/lists, not placeholders.
    assert isinstance(DEFAULT_SETTINGS["xray"]["ech"], dict)
    assert isinstance(DEFAULT_SETTINGS["xray"]["tuning"], dict)
    assert isinstance(DEFAULT_SETTINGS["xray"]["fallback"], dict)
    assert isinstance(DEFAULT_SETTINGS["xray"]["profiles"], list)
    assert isinstance(DEFAULT_SETTINGS["tor"]["custom_bridges"], list)
    # Defaults are deep copies: mutating one store never leaks.
    one = default_settings("pow")
    one["countries"].append("XX")
    assert "XX" not in DEFAULT_SETTINGS["pow"]["countries"]
    assert "XX" not in default_settings("pow")["countries"]


def test_engine_store_deep_merge_and_new_fields_persist(tmp_path):
    # An old store file: partial nested dict, a nested list, an
    # unknown key and a wrong-typed value.
    file = tmp_path / "xray.json"
    file.write_text(json.dumps({
        "engine": "xray",
        "settings": {
            "ech": {"enabled": True},
            "profiles": [{"name": "mine", "host": "example.com"}],
            "probe_limit": "not-a-number",
            "smuggled": True,
        },
        "status": {}, "memory": {},
    }), encoding="utf-8")
    store = EngineStore("xray", file)
    # Nested dict merged: stored value kept, new sibling fields gained.
    assert store.settings["ech"]["enabled"] is True
    assert store.settings["ech"]["fragment"] == "none"
    assert store.settings["tuning"]["preset"] == "balanced"
    # Nested list kept intact; unknown dropped; bad type -> default.
    assert store.settings["profiles"] == [
        {"name": "mine", "host": "example.com"}]
    assert "smuggled" not in store.settings
    assert store.settings["probe_limit"] == 60
    # Every current field present after load...
    assert set(EXPECTED_FIELDS["xray"]) <= set(store.settings)
    # ...and a newly set field is saved and survives a reload.
    store.settings["fake_sni"] = "cover.example.com"
    store.settings["bookmarks"] = [{"name": "b1"}]
    store.save()
    again = EngineStore("xray", file)
    assert again.settings["fake_sni"] == "cover.example.com"
    assert again.settings["bookmarks"] == [{"name": "b1"}]
    on_disk = json.loads(file.read_text(encoding="utf-8"))["settings"]
    assert set(EXPECTED_FIELDS["xray"]) <= set(on_disk)


def test_engine_store_list_replacement_and_type_guard(tmp_path):
    file = tmp_path / "tor.json"
    store = EngineStore("tor", file)
    store.settings["custom_bridges"] = ["webtunnel 1.2.3.4:443 x"]
    store.settings["batch_size"] = True        # bool is not an int here
    store.save()
    again = EngineStore("tor", file)
    assert again.settings["custom_bridges"] == ["webtunnel 1.2.3.4:443 x"]
    assert again.settings["batch_size"] == 8   # fell back, never crashes
    # apply_settings merges over current values, absent fields survive.
    again.apply_settings({"transport": "webtunnel"})
    assert again.settings["transport"] == "webtunnel"
    assert again.settings["custom_bridges"] == ["webtunnel 1.2.3.4:443 x"]


def test_new_global_settings_validate():
    s = Settings.from_dict({
        "carrier_profile": "MCI", "gateway_mode": "PS5",
        "gateway_port": 18080, "reconnect_on_internet": "false",
        "guide_enabled": 0, "coach_seen": ["a", "a", " b ", "", 3],
    })
    assert s.carrier_profile == "mci"
    assert s.gateway_mode == "ps5"
    assert s.gateway_port == 18080
    assert s.reconnect_on_internet is False
    assert s.guide_enabled is False
    assert s.coach_seen == ["a", "b"]

    bad = Settings.from_dict({
        "carrier_profile": "rightel", "gateway_mode": "magic",
        "gateway_port": 80, "reconnect_on_internet": "maybe",
        "guide_enabled": None, "coach_seen": "not-a-list",
    })
    assert bad.carrier_profile == "auto"
    assert bad.gateway_mode == "explicit"
    assert bad.gateway_port == 10810
    assert bad.reconnect_on_internet is True
    assert bad.guide_enabled is True
    assert bad.coach_seen == []

    defaults = Settings()
    assert defaults.carrier_profile == "auto"
    assert defaults.gateway_mode == "explicit"
    assert defaults.gateway_port == 10810
    assert defaults.reconnect_on_internet is True
    assert defaults.guide_enabled is True
    assert defaults.coach_seen == []


def _seed_profile(root: Path) -> SettingsStore:
    store = SettingsStore(root / "settings.json")
    store.settings.engine = "xray"
    store.settings.carrier_profile = "irancell"
    store.settings.gateway_mode = "socks5"
    store.settings.gateway_port = 18081
    store.settings.coach_seen = ["welcome"]
    store.save()
    xray = EngineStore("xray", root / "engines" / "xray.json")
    xray.settings["config_link"] = "vless://secret-uuid@example.com:443"
    xray.settings["subscription_url"] = "https://example.com/sub?token=x"
    xray.settings["fake_sni"] = "cover.example.com"
    xray.settings["profiles"] = [
        {"name": "mine", "host": "example.com", "uuid": "secret-uuid",
         "link": "vless://secret-uuid@example.com:443"}]
    xray.save()
    tor = EngineStore("tor", root / "engines" / "tor.json")
    tor.settings["custom_bridges"] = ["webtunnel 1.2.3.4:443 abc"]
    tor.settings["upstream_proxy"] = "socks5://user:pass@127.0.0.1:1080"
    tor.save()
    return store


def test_backup_roundtrip_with_engine_settings(tmp_path):
    store = _seed_profile(tmp_path / "a")
    backup = store.export_backup(tmp_path / "backup.json")
    payload = json.loads(backup.read_text(encoding="utf-8"))
    # All eight engines, sanitized: no credential/subscription link.
    assert set(payload["engine_settings"]) == set(ENGINE_KEYS)
    text = backup.read_text(encoding="utf-8")
    assert "secret-uuid" not in text
    assert "subscription_url" not in text
    assert "config_link" not in text
    assert "user:pass" not in text
    assert not contains_secret_keys(payload)
    assert payload["engine_settings"]["xray"]["fake_sni"] == \
        "cover.example.com"
    assert payload["engine_settings"]["tor"]["custom_bridges"] == \
        ["webtunnel 1.2.3.4:443 abc"]
    # Checksum covers the whole payload, settings checksum kept.
    assert payload["payload_sha256"] == payload_checksum(payload)
    assert payload["settings_sha256"] == backup_checksum(
        payload["settings"])

    # Restore into a fresh profile: settings + engine settings land.
    other = SettingsStore(tmp_path / "b" / "settings.json")
    restored = other.import_backup(backup)
    assert restored.engine == "xray"
    assert restored.carrier_profile == "irancell"
    assert restored.gateway_mode == "socks5"
    assert restored.gateway_port == 18081
    assert restored.coach_seen == ["welcome"]
    xray = EngineStore("xray", tmp_path / "b" / "engines" / "xray.json")
    assert xray.settings["fake_sni"] == "cover.example.com"
    assert xray.settings["config_link"] == ""     # never in the backup
    tor = EngineStore("tor", tmp_path / "b" / "engines" / "tor.json")
    assert tor.settings["custom_bridges"] == ["webtunnel 1.2.3.4:443 abc"]

    # Restoring over a profile that HAS a local link keeps the link:
    # the sanitized backup simply has nothing to say about it.
    local = EngineStore("xray", tmp_path / "a" / "engines" / "xray.json")
    assert local.settings["config_link"].startswith("vless://")
    store.import_backup(backup)
    local = EngineStore("xray", tmp_path / "a" / "engines" / "xray.json")
    assert local.settings["config_link"].startswith("vless://")


def test_backup_tamper_and_old_backup_compat(tmp_path):
    store = _seed_profile(tmp_path / "a")
    backup = store.export_backup(tmp_path / "backup.json")
    payload = json.loads(backup.read_text(encoding="utf-8"))
    # Tampering with engine settings breaks the payload checksum.
    payload["engine_settings"]["tor"]["batch_size"] = 99
    tampered = tmp_path / "tampered.json"
    tampered.write_text(json.dumps(payload), encoding="utf-8")
    other = SettingsStore(tmp_path / "b" / "settings.json")
    with pytest.raises(ValueError):
        other.import_backup(tampered)

    # Old backup (settings only, settings checksum): imports fine and
    # leaves engine stores untouched.
    old_settings = Settings(engine="tor").to_dict()
    old = {"app": "TipFree", "platform": "windows",
           "settings": old_settings,
           "settings_sha256": backup_checksum(old_settings)}
    old_path = tmp_path / "old.json"
    old_path.write_text(json.dumps(old), encoding="utf-8")
    tor_file = tmp_path / "b" / "engines" / "tor.json"
    tor = EngineStore("tor", tor_file)
    tor.settings["batch_size"] = 5
    tor.save()
    restored = other.import_backup(old_path)
    assert restored.engine == "tor"
    assert EngineStore("tor", tor_file).settings["batch_size"] == 5

    # A hand-edited backup cannot plant credentials into a store.
    evil = {"platform": "windows",
            "settings": Settings().to_dict(),
            "engine_settings": {"xray": {
                "config_link": "vless://planted@example.com:443",
                "subscription_url": "https://example.com/sub",
                "fake_sni": "ok.example.com"}}}
    evil_path = tmp_path / "evil.json"
    evil_path.write_text(json.dumps(evil), encoding="utf-8")
    other.import_backup(evil_path)
    xray = EngineStore("xray", tmp_path / "b" / "engines" / "xray.json")
    assert "planted" not in xray.settings["config_link"]
    assert xray.settings["subscription_url"] == ""
    assert xray.settings["fake_sni"] == "ok.example.com"


def test_sanitize_fallback_without_advanced(monkeypatch):
    # Force the advanced module away: local sanitize must still hold.
    monkeypatch.setitem(sys.modules, "tipfree_windows.advanced", None)
    cleaned = sanitize_engine_settings("xray", {
        "config_link": "vless://x@example.com", "fake_sni": "a.com",
        "profiles": [{"name": "p", "password": "hunter2"}]})
    assert "config_link" not in cleaned
    assert cleaned["fake_sni"] == "a.com"
    assert "password" not in cleaned["profiles"][0]
    exported = exportable_settings("xray", {"fake_sni": "a.com"})
    assert exported["fake_sni"] == "a.com"
    assert "config_link" not in exported


def test_sanitize_uses_advanced_when_present(monkeypatch):
    fake = types.ModuleType("tipfree_windows.advanced")
    fake.sanitize_engine_settings = lambda engine, settings: {
        **settings, "fake_sni": "from-advanced.example.com"}
    monkeypatch.setitem(sys.modules, "tipfree_windows.advanced", fake)
    exported = exportable_settings(
        "xray", {"config_link": "vless://x@example.com"})
    assert exported["fake_sni"] == "from-advanced.example.com"
    # Local strip still guarantees no credential rides along.
    assert "config_link" not in exported


LAN = gateway.LanInfo(address="192.168.1.20", network="192.168.1.0/24")
ARP_TEXT = """Interface: 192.168.1.20 --- 0x6
  Internet Address      Physical Address      Type
  192.168.1.1           aa-bb-cc-dd-ee-01     dynamic
  192.168.1.50          aa-bb-cc-dd-ee-02     dynamic
  192.168.1.20          aa-bb-cc-dd-ee-03     static
  192.168.1.255         ff-ff-ff-ff-ff-ff     static
  10.0.0.9              aa-bb-cc-dd-ee-04     dynamic
"""


def test_gateway_modes_and_subnet_guard():
    for mode in ("explicit", "ps5", "socks5"):
        plan = gateway.gateway_plan(True, LAN, mode=mode,
                                    arp_text=ARP_TEXT)
        assert plan["ready"] is True, mode
        assert plan["mode"] == mode
        assert plan["subnet_guard"] is True
        assert plan["allowed_sources"] == "192.168.1.0/24"
        # Only in-subnet devices: not self, not broadcast, not 10.x.
        assert [d["ip"] for d in plan["devices"]] == [
            "192.168.1.1", "192.168.1.50"]
        assert plan["devices"][0]["mac"] == "aa:bb:cc:dd:ee:01"
        assert plan["arp_auto_gateway"] is False
    assert gateway.gateway_plan(True, LAN, mode="ps5")["ps5_proxy"] == \
        "192.168.1.20:10810"
    assert gateway.gateway_plan(True, LAN, mode="socks5")[
        "socks5_proxy"] == "socks5://192.168.1.20:10810"
    # Backward-compatible default call.
    plan = gateway.gateway_plan(True, LAN)
    assert plan["ready"] and plan["kind"] == "explicit-proxy"
    assert plan["phone_proxy"] == "192.168.1.20:10810"
    # Disabled / no LAN / address outside subnet / bad mode / bad port.
    assert gateway.gateway_plan(False, LAN)["ready"] is False
    assert gateway.gateway_plan(True, gateway.LanInfo())["ready"] is False
    outside = gateway.LanInfo(address="172.16.0.5",
                              network="192.168.1.0/24")
    plan = gateway.gateway_plan(True, outside)
    assert plan["ready"] is False and "subnet" in plan["reason"]
    assert gateway.gateway_plan(True, LAN, mode="magic")["ready"] is False
    assert gateway.gateway_plan(True, LAN, port=80)["ready"] is False
    assert gateway.source_allowed("192.168.1.9", "192.168.1.0/24")
    assert not gateway.source_allowed("10.0.0.9", "192.168.1.0/24")
    assert not gateway.source_allowed("junk", "192.168.1.0/24")


def test_gateway_arp_honest_readiness():
    # Missing admin and/or Npcap: never ready, reason names the gap.
    plan = gateway.gateway_plan(True, LAN, mode="arp", arp_text=ARP_TEXT,
                                is_admin=False, npcap_available=False)
    assert plan["ready"] is False
    assert plan["arp_auto_gateway"] is False
    assert "administrator" in plan["reason"]
    assert "Npcap" in plan["reason"]
    assert "Npcap" in plan["arp_limitation"]

    plan = gateway.gateway_plan(True, LAN, mode="arp",
                                is_admin=True, npcap_available=False)
    assert plan["ready"] is False and "Npcap" in plan["reason"]
    plan = gateway.gateway_plan(True, LAN, mode="arp",
                                is_admin=False, npcap_available=True)
    assert plan["ready"] is False and "administrator" in plan["reason"]
    # Disabled stays off even with admin + Npcap.
    plan = gateway.gateway_plan(False, LAN, mode="arp",
                                is_admin=True, npcap_available=True)
    assert plan["ready"] is False and plan["arp_auto_gateway"] is False
    # All conditions present: reported ready, devices subnet-guarded.
    plan = gateway.gateway_plan(True, LAN, mode="arp", arp_text=ARP_TEXT,
                                is_admin=True, npcap_available=True)
    assert plan["ready"] is True
    assert plan["arp_auto_gateway"] is True
    assert plan["reason"] == ""
    assert [d["ip"] for d in plan["devices"]] == [
        "192.168.1.1", "192.168.1.50"]


def test_gateway_recover_preserved():
    for kind in ("explicit-proxy", "ps5", "socks5"):
        assert gateway.recover_gateway({"gateway": {"kind": kind}}) is True
    assert gateway.recover_gateway({}) is True
    # ARP without a real restorer: failure reported, never faked.
    assert gateway.recover_gateway({"gateway": {"kind": "arp"}}) is False
    assert gateway.recover_gateway(
        {"gateway": {"mode": "arp"}}) is False
    assert gateway.recover_gateway(
        {"gateway": {"kind": "arp"}},
        arp_restorer=lambda record: True) is True


def test_parse_arp_table_linux_and_windows():
    devices = gateway.parse_arp_table(ARP_TEXT)
    ips = [d["ip"] for d in devices]
    assert "192.168.1.50" in ips and "10.0.0.9" in ips  # parse, no guard
    linux = gateway.parse_arp_table(
        "192.168.1.60 dev wlan0 lladdr aa:bb:cc:dd:ee:05 REACHABLE\n")
    assert linux == [{"ip": "192.168.1.60",
                      "mac": "aa:bb:cc:dd:ee:05", "interface": ""}] \
        or linux[0]["ip"] == "192.168.1.60"
    assert gateway.parse_arp_table("") == []
    assert gateway.parse_arp_table("no devices here") == []
