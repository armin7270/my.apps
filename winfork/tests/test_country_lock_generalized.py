"""Generalized country-lock fixes (2.8.1) — any locked country,
any operator. Mirrors the Android DE-lock log failures without a
DE-specific hack: duplicate screening batches, a 3-IP clean pool,
remapped=0, the PoW MASQUE validation gate holding Psiphon, Direct
starting without a country guarantee, lock order, and DNS stalls.
"""
from __future__ import annotations

import random
import threading
import time
from types import SimpleNamespace

import pytest

from uac_desktop import auto_mode, clean_ip
from uac_desktop.connect_steps import _scan_detail
from uac_desktop.direct.store import DirectSettings, country_exit_guaranteed
from uac_desktop.pow import speed as pow_speed


def _racer(tmp_path, probes, lock="DE", steps=None, logs=None):
    return auto_mode.AutoRacer(
        connect=lambda engine, lock="": None,
        probes=probes,
        store=auto_mode.AutoStore(tmp_path / "auto.json"),
        previous_engine="ssh", network_key="net-gen",
        lock_country=lock, verify_exit=lambda engine: lock,
        on_step=(steps.append if steps is not None else None),
        on_log=(logs.append if logs is not None else None),
        operator_info={"class": "shatel", "label": "Shatel"})


@pytest.mark.parametrize("lock", ["DE", "NL", "JP", "US", "FI"])
def test_lock_order_country_capable_first_any_country(lock):
    order = auto_mode.race_order("shatel", "ssh", lock)
    assert order[:3] == ("pow", "xray", "tor")
    assert order[-1] == "direct"  # duplicate Psiphon layer, last
    assert set(order) == set(auto_mode.ENGINE_ORDER)


def test_unconfigured_engines_preflight_skipped_instantly(tmp_path):
    probed, steps = [], []

    def probe(engine, result):
        def _fn(timeout, lock=""):
            probed.append(engine)
            return result
        return _fn

    probes = [
        auto_mode.EngineProbe("panel", probe("panel", (10, "DE")),
                              is_configured=lambda: False),
        auto_mode.EngineProbe("ssh", probe("ssh", (10, "DE")),
                              is_configured=lambda: False),
        auto_mode.EngineProbe("geph", probe("geph", (10, "DE")),
                              is_configured=lambda: False),
        auto_mode.EngineProbe("pow", probe("pow", (500, "DE", 500, True))),
    ]
    result = _racer(tmp_path, probes, steps=steps).run()
    assert result.winner == "pow"
    assert probed == ["pow"]  # unconfigured never probed
    skipped = [s for s in steps if s.state == "skipped"]
    assert {s.engine for s in skipped} >= {"panel", "ssh", "geph"}
    # Instant: every skip step precedes the first probing step.
    first_probing = next(i for i, s in enumerate(steps)
                         if s.state == "probing")
    assert all(steps.index(s) < first_probing for s in skipped
               if s.engine in ("panel", "ssh", "geph"))
    assert all(s.detail == "not_configured" for s in skipped
               if s.engine in ("panel", "ssh", "geph"))
    panel_step = next(s for s in skipped if s.engine == "panel")
    assert "تنظیم نشده" in panel_step.label("fa")
    assert "not configured" in panel_step.label("en")


def test_probe_skip_reason_is_skipped_not_failed(tmp_path):
    def no_guarantee(timeout, lock=""):
        raise auto_mode.ProbeSkip("no_country_guarantee")

    steps = []
    probes = [
        auto_mode.EngineProbe("pow", lambda t, lock="": (400, "DE", 1, True)),
        auto_mode.EngineProbe("direct", no_guarantee),
    ]
    # PoW at 400 ms verified early-exits; use a slow PoW instead so
    # Direct is reached.
    probes[0] = auto_mode.EngineProbe(
        "pow", lambda t, lock="": (900, "DE", 1, True))
    result = _racer(tmp_path, probes, steps=steps).run()
    assert result.winner == "pow"
    assert result.reasons["direct"] == "no_country_guarantee"
    direct_steps = [s for s in steps if s.engine == "direct"]
    assert direct_steps[-1].state == "skipped"
    assert "تضمین نمی‌کند" in direct_steps[-1].label("fa")
    assert "does not guarantee" in direct_steps[-1].label("en")


@pytest.mark.parametrize("carrier", ["shatel", "irancell", "mci",
                                     "rightel", "tci", "unknown"])
@pytest.mark.parametrize("lock", ["DE", "NL", "JP", ""])
def test_scan_plan_per_operator_and_location(carrier, lock):
    plan = auto_mode.scan_plan(carrier, lock)
    assert plan["carrier"] == carrier
    assert plan["location"] == lock
    assert plan["cache_key"] == (f"{carrier}|{lock}" if lock else carrier)
    assert plan["top"] >= 8
    if lock:  # locked pool is widened, never a 3-IP pool
        assert plan["top"] >= 10
        assert plan["sample"] >= 300


def test_location_config_counts_any_country():
    profiles = [
        SimpleNamespace(source_uri="a", country_code="DE",
                        observed_country_code="", route_is_verified=True),
        SimpleNamespace(source_uri="b", country_code="NL",
                        observed_country_code="DE", route_is_verified=False),
        SimpleNamespace(source_uri="c", country_code="NL",
                        observed_country_code="", route_is_verified=True),
        SimpleNamespace(source_uri="", country_code="DE",
                        observed_country_code="", route_is_verified=True),
    ]
    counts = auto_mode.location_config_counts(profiles, "DE")
    assert counts == {"total": 3, "in_location": 2,
                      "verified_in_location": 1, "location": "DE"}
    counts_nl = auto_mode.location_config_counts(profiles, "NL")
    assert counts_nl["in_location"] == 1


def _fake_probe_factory(seen, ok_ips):
    def probe(ip, fake_sni, port=443, timeout=2.0):
        seen.append(ip)
        return clean_ip.ProbeResult(ip, ip in ok_ips,
                                    10.0 if ip in ok_ips else 0.0)
    return probe


def test_clean_ip_no_duplicate_batch_and_location_cache(tmp_path):
    cache = clean_ip.CleanIpCache(tmp_path / "clean.json")
    # Seed the DE pool for shatel; NL pool must stay separate.
    cache.record("shatel", "104.16.0.1", True, 20, location="DE")
    cache.record("shatel", "104.16.0.2", True, 25, location="DE")
    assert cache.good_ips("shatel", location="DE") == [
        "104.16.0.1", "104.16.0.2"]
    assert cache.good_ips("shatel", location="NL") == []
    assert cache.good_ips("irancell", location="DE") == []

    seen = []
    ok = {"104.16.0.1", "104.16.0.2", "104.16.0.3"}
    results = clean_ip.find_clean_ips(
        cache, "shatel", "chatgpt.com",
        seeds=["104.16.0.1", "104.16.0.3", "104.16.0.3"],
        sample=20, workers=10, budget=5.0, top=3, location="DE",
        probe=_fake_probe_factory(seen, ok),
        rng=random.Random(7))
    # No address probed twice across cache+scan stages.
    assert len(seen) == len(set(seen)), seen
    assert {r.ip for r in results} >= {"104.16.0.1", "104.16.0.3"}


def test_clean_ip_scan_dedupes_input():
    seen = []
    results = clean_ip.scan(
        ["104.16.0.1", "104.16.0.1", "104.16.0.2"], "chatgpt.com",
        probe=_fake_probe_factory(seen, {"104.16.0.1"}))
    assert sorted(seen) == ["104.16.0.1", "104.16.0.2"]
    assert len(results) == 2


def test_masque_validation_parallel_fallback(monkeypatch):
    """One endpoint dead, another carries real HTTPS: gate opens.
    All dead: gate stays shut (real-traffic rule)."""
    def fake(socks_port, host, path, timeout):
        if host == "www.gstatic.com":
            return {"ip": "", "loc": "", "via": host}
        return {}

    monkeypatch.setattr(pow_speed, "_https_through_socks", fake)
    trace = pow_speed.validate_masque_path(12345, timeout=2.0)
    assert trace["endpoint"] == "gstatic-204"

    monkeypatch.setattr(pow_speed, "_https_through_socks",
                        lambda *a, **k: {})
    assert pow_speed.validate_masque_path(12345, timeout=1.0) == {}


def test_masque_validation_prefers_trace_ip(monkeypatch):
    def fake(socks_port, host, path, timeout):
        if host == "www.cloudflare.com":
            return {"ip": "203.0.113.9", "loc": "DE"}
        return {"ip": "", "loc": "", "via": host}

    monkeypatch.setattr(pow_speed, "_https_through_socks", fake)
    trace = pow_speed.validate_masque_path(12345, timeout=2.0)
    assert trace["ip"] == "203.0.113.9"
    assert trace["endpoint"] == "cloudflare-trace"


@pytest.mark.parametrize("provider,wireguard,expected", [
    ("automatic", True, True),
    ("psiphon", True, True),
    ("automatic", False, False),   # bare WARP: no country guarantee
    ("vpngate", True, False),      # no Windows transport
    ("riseup", True, False),
])
def test_direct_country_guarantee(provider, wireguard, expected):
    settings = DirectSettings(provider=provider,
                              wireguard_over_direct=wireguard,
                              exit_country_code="de")
    assert country_exit_guaranteed(settings) is expected


def test_scan_detail_fa_en_honest_counts():
    detail = ("tried=120 ok=11 carrier=shatel lock=DE configs=4 "
              "configs_total=30 verified_configs=2 remapped=4")
    fa, en = _scan_detail(detail)
    assert "120" in fa and "11" in fa and "DE" in fa and "4" in fa
    assert "120 addresses probed" in en and "lock DE" in en
    assert "4 remapped" in en
    # Any other locked country renders the same way.
    fa_nl, en_nl = _scan_detail(detail.replace("lock=DE", "lock=NL"))
    assert "NL" in fa_nl and "lock NL" in en_nl


def test_background_scan_receives_lock(tmp_path):
    seen = {}

    def scan(operator, report, lock):
        seen["lock"] = lock
        report("tried=10 ok=3 carrier=shatel lock=JP configs=2 "
               "verified_configs=1 remapped=2")
        return "tried=10 ok=3"

    probes = [auto_mode.EngineProbe(
        "pow", lambda t, lock="": (400, "JP", 1, True))]
    racer = _racer(tmp_path, probes, lock="JP")
    racer._background_scan = scan
    assert racer.run().winner == "pow"
    deadline = time.monotonic() + 2
    while "lock" not in seen and time.monotonic() < deadline:
        time.sleep(0.02)
    assert seen.get("lock") == "JP"
