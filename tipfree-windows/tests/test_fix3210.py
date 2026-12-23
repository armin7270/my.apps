"""3.2.13: root fixes from Armin's 3.2.9 device log (2026-12-21).

1. Outer core died at parse: "unknown field `sni`" — our advanced
   PoW/Direct settings dict was merged raw into the strict
   (deny_unknown_fields) core config, so MASQUE/WARP never ran.
2. Psiphon-alone died once (HelperExit, 61s) and that was final.
3. Xray: "unknown spoof method: 'auto'" from the stored default.
Plus the original's post-connect stages: TUN/output verify,
Page Turbo priming and DNS warm at the exit.
"""
import json
import threading
import time
from contextlib import contextmanager
from pathlib import Path

from tipfree_windows import advanced, coordinators as coord_mod, proof
from tipfree_windows.helpers import EngineError
from tipfree_windows.stores import DEFAULT_SETTINGS, EngineStore


def test_sanitize_outer_config_maps_and_drops_unknown():
    extra = advanced.pow_outer_config({}, "chatgpt.com")
    clean = coord_mod.sanitize_outer_config(extra)
    assert set(clean) <= coord_mod.OUTER_CORE_FIELDS
    assert "sni" not in clean and "recipe" not in clean
    assert clean["direct_h2_sni"] == "chatgpt.com"
    assert clean["pow_h2_sni"] == "chatgpt.com"
    assert clean["obfuscation_profile"] == "balanced"
    assert clean["api_camo"] == "fragment"  # balanced key_fetch
    assert clean["h2_fragmentation"] is True
    assert clean["ip_scan"] == "both"


def test_sanitize_direct_extras():
    clean = coord_mod.sanitize_outer_config({
        "fragment_plan": {"enabled": False},
        "dns_mode": "custom",
        "custom_resolvers": ["9.9.9.9", "1.1.1.1"],
        "udp_noise": True, "block_quic": True, "ipv6": True,
    })
    assert set(clean) <= coord_mod.OUTER_CORE_FIELDS
    assert clean["h2_fragmentation"] is False
    assert clean["dns_servers"] == "9.9.9.9,1.1.1.1"


def test_outer_config_written_is_core_schema_only(tmp_path, monkeypatch):
    """Real path: acquire() writes config.json; every key must be a
    field the strict core accepts, even with advanced extras."""
    captured = {}

    class FakeProc:
        running = True
        returncode = None

        def __init__(self, argv, log=None, on_line=None):
            captured["config"] = json.loads(
                Path(argv[2]).read_text(encoding="utf-8"))
            on_line(json.dumps({"type": "status",
                                "status": "connected"}))

        def stop(self, timeout=2.0):
            pass

    outer = coord_mod.OuterCore(log=lambda m: None)
    monkeypatch.setattr(outer, "helper_path",
                        lambda: tmp_path / "uac-direct.exe")
    monkeypatch.setattr(outer, "_verify_contract", lambda h: None)
    monkeypatch.setattr(coord_mod, "ManagedProcess", FakeProc)
    monkeypatch.setattr(coord_mod.helpers, "socks_greeting_ok",
                        lambda port: True)
    monkeypatch.setattr(coord_mod.proof, "socks_connect_probe",
                        lambda port, timeout=10.0: True)
    monkeypatch.setattr(coord_mod.paths, "data_dir",
                        lambda: tmp_path)
    port = outer.acquire(
        "pow", "chatgpt.com", threading.Event(), timeout=5,
        extra_config=advanced.pow_outer_config(
            {"pow_recipe": "stealth", "pow_key_fetch": "fronted",
             "ip_version": "6"}, "chatgpt.com"))
    assert port > 0
    config = captured["config"]
    assert set(config) <= coord_mod.OUTER_CORE_FIELDS, config
    assert config["obfuscation_profile"] == "firewall"
    assert config["api_camo"] == "ech"
    assert config["ip_scan"] == "v6" and config["ip_scan_strict"]


def test_spoof_auto_maps_to_combined():
    plan = advanced.spoof_plan("auto", "chatgpt.com")
    assert plan["method"] == "combined"
    assert plan["fake_sni"] == "chatgpt.com"
    assert DEFAULT_SETTINGS["xray"]["spoof_method"] == "combined"


def test_psiphon_ladder_retries_after_core_death(tmp_path, monkeypatch):
    store = EngineStore("pow", tmp_path / "pow.json")
    pow_coord = coord_mod.PowCoordinator(
        coord_mod.OuterCore(), log=lambda m: None, store=store)
    calls = []

    def fake_start(helper, entries, strategy, outer_port, lock,
                   cancel, budget):
        calls.append((strategy["label"], budget))
        if len(calls) == 1:
            raise EngineError("Psiphon core exited: HelperExit",
                              code="START_FAILED")
        return 18080

    monkeypatch.setattr(pow_coord, "_start_psiphon", fake_start)
    outcome = coord_mod.ScanOutcome(288, 288, 250, "162.159.36.238")
    alone = [s for s in coord_mod.POW_STRATEGIES
             if "domain-fronted" in s["label"]]
    session = pow_coord._psiphon_ladder(
        Path("uac-psiphon.exe"), Path("server_entries.txt"), alone,
        0, "US", threading.Event(), time.monotonic() + 240, outcome)
    assert session.socks_port == 18080
    assert len(calls) == 2  # death -> fresh-core retry -> connected
    # original budget: domain-fronted 40s establish timeout
    assert alone[0]["timeout"] == 40


def test_consecutive_duplicate_log_lines_print_once(tmp_path):
    lines = []
    store = EngineStore("geph", tmp_path / "geph.json")
    coord = coord_mod.GephCoordinator(
        log=lines.append, store=store) \
        if hasattr(coord_mod, "GephCoordinator") else None
    if coord is None:
        coord = coord_mod.BaseCoordinator(log=lines.append,
                                          store=store)
        coord.key = "geph"
    detail = "no allowed Geph exit in US for this account"
    coord.progress(detail + "; rejected before start")
    coord.set_phase("error", detail)
    coord.set_phase("error", detail)
    assert lines.count(f"[geph] {detail}") == 1


def test_warm_exit_counts_primed_and_never_raises():
    @contextmanager
    def fake_connect(port, host, dest_port, timeout):
        if host.startswith("bad"):
            raise OSError("no route")
        yield object()

    primed, total = proof.warm_exit(
        1080, names=["www.google.com", "bad.example", "x.com"],
        connector=fake_connect)
    assert (primed, total) == (2, 3)
    assert len(proof.WARM_NAMES) == 26
