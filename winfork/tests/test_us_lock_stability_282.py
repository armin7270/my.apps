"""2.8.2: fast upstream-like Direct priority, parallel race,
single-flight scans, full Xray screening, longer Psiphon region
establish, connected-scan throttling and switch-before-drop.

Context: Android build360 / Irancell Auto US lock took ~85 s (Tor
slow win, PoW Psiphon 25 s timeout, Xray screening truncated 4/72,
Direct instant fail, exit lookup via wrong SOCKS, speed drops from
background rescans). Armin: upstream is fast on US because it is
simply Direct MASQUE+WARP without Psiphon — Auto must try that
first (no lock, and US lock with verified exit), manual stays
upstream-identical, no feature is removed.
"""
from __future__ import annotations

import json
import threading
import time

from uac_desktop import auto_mode, clean_ip
from uac_desktop.pow import config as pow_config


def _racer(tmp_path, probes, connect=None, logs=None, **kw):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    return auto_mode.AutoRacer(
        connect=connect or (lambda e, _lock="": None),
        probes=probes, store=store,
        on_log=(logs.append if logs is not None else None),
        previous_engine=kw.pop("previous_engine", "xray"),
        network_key=kw.pop("network_key", "net-282"),
        operator_info={"class": "irancell", "label": "Irancell"},
        **kw), store


def _probe(engine, result):
    return auto_mode.EngineProbe(
        engine=engine, probe=lambda _t, _l="", r=result: r)


# -- fast Direct priority ------------------------------------------------

def test_fast_direct_first_no_lock_before_scan_and_race(tmp_path):
    calls, scans, probed = [], [], []

    def fast(lock, timeout):
        calls.append((lock, timeout))

    def scan(operator, report=None, lock=None, stop=None):
        scans.append(lock)
        return "scanned"

    racer, _ = _racer(
        tmp_path,
        [auto_mode.EngineProbe(
            engine="xray",
            probe=lambda _t, _l="": probed.append("xray") or 100)],
        lock_country="", fast_direct_connect=fast,
        background_scan=scan)
    result = racer.run()
    assert result.winner == "direct"
    assert calls == [("", auto_mode.FAST_DIRECT_TIMEOUT_S)]
    assert scans == [] and probed == []  # no scan/race before it


def test_fast_direct_us_lock_verified_exit_wins(tmp_path):
    racer, _ = _racer(
        tmp_path, [_probe("tor", (100, "US", 100, True))],
        lock_country="US", verify_exit=lambda _e: "US",
        fast_direct_connect=lambda lock, timeout: None)
    result = racer.run()
    assert result.winner == "direct" and result.exit_country == "US"


def test_fast_direct_us_lock_wrong_exit_falls_back_to_race(tmp_path):
    cleaned = []
    racer, _ = _racer(
        tmp_path, [_probe("tor", (100, "US", 100, True))],
        lock_country="US", verify_exit=lambda _e: "DE",
        fast_direct_connect=lambda lock, timeout: None,
        cleanup=lambda: cleaned.append(True))
    # WARP exit verified DE != US lock: torn down, race runs, Tor's
    # verified US exit wins the fallback connect check... verify_exit
    # still says DE, so the locked race must fail honestly instead
    # of connecting wrong-country.
    try:
        racer.run()
        raise AssertionError("expected lock error")
    except auto_mode.AutoCountryLockError:
        pass
    assert cleaned  # wrong-exit Direct was torn down


def test_fast_direct_quick_fail_falls_back(tmp_path):
    def fast(lock, timeout):
        raise RuntimeError("MASQUE did not come up")

    racer, _ = _racer(
        tmp_path, [_probe("xray", 400)], lock_country="",
        fast_direct_connect=fast, cleanup=lambda: None)
    assert racer.run().winner == "xray"


def test_fast_direct_skipped_for_other_locks(tmp_path):
    calls = []
    racer, _ = _racer(
        tmp_path, [_probe("pow", (100, "DE", 100, True))],
        lock_country="DE", verify_exit=lambda _e: "DE",
        fast_direct_connect=lambda lock, timeout: calls.append(lock))
    assert racer.run().winner == "pow"
    assert calls == []  # bare WARP cannot promise DE
    assert auto_mode.fast_direct_applies("")
    assert auto_mode.fast_direct_applies("US")
    assert not auto_mode.fast_direct_applies("DE")


# -- scan stop / single-flight -------------------------------------------

def test_scan_stopped_when_winner_chosen(tmp_path):
    stop_seen = {}

    def scan(operator, report=None, lock=None, stop=None):
        stop_seen["event"] = stop
        stop.wait(timeout=10)
        return "stopped" if stop.is_set() else "ran-full"

    racer, _ = _racer(
        tmp_path,
        [_probe("xray", auto_mode.ProbeOutcome(100, "", 100, True))],
        lock_country="", background_scan=scan)
    assert racer.run().winner == "xray"
    assert stop_seen["event"].is_set()


def test_single_flight_shares_one_call():
    flight = auto_mode.SingleFlight()
    calls = []
    started = threading.Event()
    release = threading.Event()

    def work():
        calls.append(1)
        started.set()
        release.wait(timeout=10)
        return "done"

    results = []
    owner = threading.Thread(
        target=lambda: results.append(flight.run("k", work)))
    owner.start()
    assert started.wait(timeout=5)
    waiter = threading.Thread(
        target=lambda: results.append(flight.run("k", work)))
    waiter.start()
    time.sleep(0.1)
    release.set()
    owner.join(timeout=5)
    waiter.join(timeout=5)
    assert calls == [1]  # duplicate never re-ran
    assert sorted(results) == [("done", False), ("done", True)]
    # Finished call is forgotten: next caller runs fresh.
    assert flight.run("k", lambda: "fresh") == ("fresh", False)


# -- full Xray screening plan --------------------------------------------

def test_xray_screening_full_not_truncated_4_of_72():
    plan = auto_mode.xray_screening_plan(72, "US")
    assert plan["screen_cap"] == 72 and plan["truncated"] == 0
    assert plan["batch"] == 8 and plan["batches"] == 9
    plan = auto_mode.xray_screening_plan(200, "US")
    assert plan["screen_cap"] == 72 and plan["truncated"] == 128
    plan = auto_mode.xray_screening_plan(10, "")
    assert plan["screen_cap"] == 10 and plan["batch"] == 4


# -- PoW establish --------------------------------------------------------

def test_pow_region_establish_60_retry_90_nearby_unchanged():
    cfg = json.loads(pow_config.psiphon_config(
        1821, "/tmp", "US", pow_config.STRATEGY_F))
    assert cfg["EgressRegion"] == "US"
    assert cfg["EstablishTunnelTimeoutSeconds"] == 60
    cfg = json.loads(pow_config.psiphon_config(
        1821, "/tmp", "US", pow_config.STRATEGY_A,
        establish_seconds=pow_config.REGION_RETRY_ESTABLISH_SECONDS))
    assert cfg["EstablishTunnelTimeoutSeconds"] == 90
    # Nearby-country head start (Automatic) keeps upstream 12 s.
    cfg = json.loads(pow_config.psiphon_config(
        1821, "/tmp", "DE", pow_config.STRATEGY_F, region_bias=True))
    assert cfg["EstablishTunnelTimeoutSeconds"] == 12
    # Any-country strategy timeouts unchanged (upstream ladder).
    cfg = json.loads(pow_config.psiphon_config(
        1821, "/tmp", None, pow_config.STRATEGY_A))
    assert cfg["EstablishTunnelTimeoutSeconds"] == 40


def test_locked_budgets_cover_establish_and_screening():
    assert auto_mode.LOCK_PROBE_TIMEOUTS["pow"] >= 90
    assert auto_mode.LOCK_PROBE_TIMEOUTS["xray"] >= 60
    assert auto_mode.LOCK_RACE_DEADLINE_S >= \
        auto_mode.LOCK_PROBE_TIMEOUTS["pow"]


# -- connected scan throttle / watchdog -----------------------------------

def test_connected_scan_plan_throttled():
    plan = auto_mode.scan_plan("irancell", "US", connected=True)
    assert plan["throttled"] and plan["workers"] <= 4
    assert plan["sample"] <= 60 and plan["budget_s"] <= 6
    assert plan["cache_key"] == "irancell|US"
    race = auto_mode.scan_plan("irancell", "US")
    assert not race["throttled"] and race["workers"] > plan["workers"]


def test_connected_rescan_paused_while_healthy():
    assert not auto_mode.connected_rescan_due(False, 99999)
    assert not auto_mode.connected_rescan_due(True, 30)
    assert auto_mode.connected_rescan_due(True, 180)


def test_stability_tracker_switches_before_drop():
    tracker = auto_mode.StabilityTracker()
    assert tracker.observe(200) == "ok"
    assert tracker.observe(250) == "ok"
    # Collapsing vs own baseline (200 -> 900) is degraded even
    # though 900 ms alone is under the hard ceiling.
    assert tracker.observe(900) == "degraded"
    assert tracker.observe(None) == "switch"
    tracker2 = auto_mode.StabilityTracker()
    assert tracker2.observe(300) == "ok"
    assert tracker2.observe(2000) == "degraded"
    assert tracker2.observe(320) == "ok"  # recovered: no switch
    assert tracker2.observe(2000) == "degraded"


def test_find_clean_ips_throttled_not_widened(tmp_path):
    cache = clean_ip.CleanIpCache(tmp_path / "clean.json")
    probed = []

    def fake_probe(ip, sni, port=443, timeout=2.0):
        probed.append(ip)
        return clean_ip.ProbeResult(ip, False, 1.0, "x")

    clean_ip.find_clean_ips(
        cache, "irancell", "chatgpt.com", sample=40, workers=4,
        budget=3.0, top=5, location="US", widen=False,
        probe=fake_probe)
    assert 0 < len(probed) <= 40  # not widened to 300 while connected
