"""Windows 2.7.6 Auto speed/memory/scan (Armin 2026-12-12):
verified <=800ms ends the race, remembered connection first with no
race/scan before it, parallel scan visibly running with live counts,
cut PoW/Direct Auto budgets, Direct DNS fast-fail + bad-edge
blacklist, warm Tor probe reuse."""
from __future__ import annotations

import os
import threading
import time
from types import SimpleNamespace

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

import sys
from unittest.mock import MagicMock

# Windows-only modules pulled in transitively by extra.common/engine;
# stubbed so the warm-Tor chassis test also runs on Linux CI.
for _name in ("winreg", "pydivert"):
    sys.modules.setdefault(_name, MagicMock())

from uac_desktop import auto_mode, clean_ip
from uac_desktop.connect_steps import ConnectStepsModel
from uac_desktop.direct import probe as direct_probe
from uac_desktop.direct.store import DirectStore
from uac_desktop.extra import common as extra_common


def _probe(engine, result, probed=None, budgets=None):
    def fn(timeout, lock=""):
        if probed is not None:
            probed.append(engine)
        if budgets is not None:
            budgets[engine] = timeout
        return result
    return auto_mode.EngineProbe(engine=engine, probe=fn)


def _racer(tmp_path, probes, **kw):
    kw.setdefault("operator_info", {"class": "unknown", "label": "Unknown"})
    return auto_mode.AutoRacer(
        connect=kw.pop("connect", lambda e, lock="": None),
        probes=probes,
        store=kw.pop("store", auto_mode.AutoStore(tmp_path / "a.json")),
        previous_engine=kw.pop("previous_engine", "xray"),
        network_key=kw.pop("network_key", "net"),
        lock_country=kw.pop("lock_country", ""), **kw)


# -- budgets / order / ranking -------------------------------------------

def test_pow_direct_auto_budgets_cut_locked_full():
    # Parallel race (2.8.2): generous budgets overlap and a verified
    # early exit abandons slow probes, so PoW/Direct behave like
    # their manual upstream connect. Manual never reads these tables.
    assert auto_mode.PROBE_TIMEOUTS["pow"] == 30.0
    assert auto_mode.PROBE_TIMEOUTS["direct"] == 30.0
    assert auto_mode.LOCK_PROBE_TIMEOUTS["pow"] == 100.0
    assert auto_mode.LOCK_PROBE_TIMEOUTS["direct"] == 45.0
    assert auto_mode.memory_timeout_s("pow") == 15.0
    assert auto_mode.memory_timeout_s("pow", "DE") == 75.0
    assert auto_mode.memory_timeout_s("direct", "DE") == 45.0
    assert auto_mode.VERIFIED_EARLY_EXIT_PING_MS == 800
    assert auto_mode.LOCK_EARLY_EXIT_PING_MS == 800


def test_race_order_xray_first_previous_second():
    assert auto_mode.race_order("irancell", "direct", "")[:3] == (
        "xray", "direct", "pow")
    assert auto_mode.race_order("unknown", "tor", "")[:2] == ("xray", "tor")
    assert auto_mode.race_order("irancell", "direct", "NL") == \
        auto_mode.LOCK_ENGINE_ORDER


def _profile(pid, **kw):
    base = dict(id=pid, name=pid, source_uri="vless://x",
                observed_country_code="", country_code="",
                route_is_verified=False, last_ping_ok=False,
                last_ping_ms=0.0)
    base.update(kw)
    return SimpleNamespace(**base)


def test_ranked_xray_profiles_measured_then_verified_lock():
    profiles = [
        _profile("selected", country_code="DE"),
        _profile("verified-slow", country_code="DE",
                 route_is_verified=True, last_ping_ok=True,
                 last_ping_ms=400),
        _profile("measured", country_code="DE"),
        _profile("wrong-country", country_code="NL",
                 route_is_verified=True, last_ping_ok=True,
                 last_ping_ms=50),
        _profile("failed", country_code="DE"),
        _profile("no-uri", source_uri="", country_code="DE"),
    ]
    measured = {"measured": {"ok": True, "ms": 120},
                "failed": {"ok": False, "ms": 0}}
    ranked = auto_mode.ranked_xray_profiles(
        profiles, measured, selected_id="selected", lock="DE")
    assert [p.id for p in ranked] == [
        "measured", "verified-slow", "selected", "failed"]


# -- verified early exit / lock honesty ----------------------------------

def test_locked_verified_800_wrong_exit_never_wins(tmp_path):
    probed = []
    probes = [
        _probe("panel", None, probed), _probe("ssh", None, probed),
        _probe("geph", None, probed),
        # Verified 100ms but exit DE under NL lock: rejected outright.
        _probe("xray", auto_mode.ProbeOutcome(100, "DE", 100, True), probed),
        _probe("pow", auto_mode.ProbeOutcome(800, "NL", 900, True), probed),
        _probe("direct", auto_mode.ProbeOutcome(50, "NL", 50, True), probed),
        _probe("tor", None, probed),
    ]
    racer = _racer(tmp_path, probes, lock_country="NL",
                   verify_exit=lambda e: "NL")
    result = racer.run()
    # Parallel race: first verified-good completion wins; the
    # wrong-exit Xray never wins. (Direct's 50ms is family-serialised
    # behind PoW, so PoW's verified 800 lands first.)
    assert result.winner in ("pow", "direct")
    # Wrong-exit Xray is rejected, or abandoned by the early exit
    # before its rejection lands — either way it never wins.
    assert result.reasons["xray"] in ("wrong_exit", "early_exit")


def test_locked_unverified_fast_ping_does_not_early_exit(tmp_path):
    probed = []
    probes = [
        _probe("panel", None, probed), _probe("ssh", None, probed),
        _probe("geph", (100, "NL"), probed),  # no verified flag
        _probe("xray", auto_mode.ProbeOutcome(700, "NL", 700, True), probed),
        _probe("pow", None, probed), _probe("direct", None, probed),
        _probe("tor", None, probed),
    ]
    racer = _racer(tmp_path, probes, lock_country="NL",
                   verify_exit=lambda e: "NL")
    result = racer.run()
    assert set(probed) >= {"geph", "xray"}  # parallel probing
    assert result.winner == "xray"  # verified 700 wins


# -- remembered connection first -----------------------------------------

def _remembered_store(tmp_path):
    store = auto_mode.AutoStore(tmp_path / "a.json")
    store.record_success(
        "xray", config_ref="xray:cfg-1", locked_country="",
        exit_ip="203.0.113.7", exit_country="DE", network_key="net",
        clean_ip="104.16.0.9", operator="irancell")
    return store


def test_memory_full_persistence_roundtrip(tmp_path):
    store = _remembered_store(tmp_path)
    record = auto_mode.AutoStore(tmp_path / "a.json").memory_candidate(
        "net", "")
    assert record is not None
    assert (record.engine, record.config_ref, record.clean_ip,
            record.exit_ip, record.exit_country, record.operator,
            record.network_key) == (
                "xray", "xray:cfg-1", "104.16.0.9", "203.0.113.7",
                "DE", "irancell", "net")
    info = store.memory_info()
    assert info["clean_ip"] == "104.16.0.9"
    assert info["operator"] == "irancell"


def test_remembered_first_no_race_no_scan_no_operator_lookup(
        tmp_path, monkeypatch):
    store = _remembered_store(tmp_path)
    probed, scans, logs = [], [], []
    monkeypatch.setattr(
        auto_mode, "detect_operator",
        lambda *a, **k: (_ for _ in ()).throw(AssertionError("lookup")))
    seen = {}

    def memory_connect(record, timeout):
        seen["record"] = record
        seen["timeout"] = timeout

    racer = auto_mode.AutoRacer(
        connect=lambda e, lock="": probed.append(e),
        probes=[_probe("xray", 10, probed), _probe("pow", 10, probed)],
        store=store, previous_engine="pow", network_key="net",
        lock_country="", memory_connect=memory_connect,
        background_scan=lambda op, report=None: scans.append(op),
        on_log=logs.append)  # no operator_info: lookup would be needed
    result = racer.run()
    assert result.from_memory and result.winner == "xray"
    assert result.clean_ip == "104.16.0.9"
    assert result.operator == "irancell"
    assert probed == [] and scans == []  # no race, no scan before memory
    assert seen["record"].config_ref == "xray:cfg-1"
    assert any("no race/scan before remembered" in x for x in logs)
    assert any("remembered xray" in x and "clean_ip=104.16.0.9" in x
               for x in logs)


def test_memory_failure_then_full_race_and_visible_scan(tmp_path):
    store = _remembered_store(tmp_path)
    probed, logs, steps = [], [], []

    def memory_connect(record, timeout):
        raise RuntimeError("remembered config dead")

    def scan(operator, report=None):
        report("tried=10 ok=2 carrier=irancell configs=3")
        report("tried=25 ok=4 carrier=irancell configs=3")
        return "tried=25 ok=4 ips=104.16.0.9 carrier=irancell configs=3"

    racer = _racer(
        tmp_path,
        [_probe("xray", auto_mode.ProbeOutcome(500, "", 500, True), probed),
         _probe("pow", None, probed), _probe("tor", None, probed)],
        store=store, previous_engine="pow",
        memory_connect=memory_connect, background_scan=scan,
        on_log=logs.append, on_step=steps.append,
        operator_info={"class": "irancell", "label": "Irancell"})
    result = racer.run()
    assert result.winner == "xray" and not result.from_memory
    # Scan launched only after memory failed, alongside the race.
    text = "\n".join(logs)
    assert text.index("fast reconnect xray failed") < \
        text.index("[auto] clean scan started")
    assert "[auto] clean scan running: tried=10 ok=2" in text
    assert "[auto] parallel clean scan: tried=25 ok=4" in text
    # Give the scan thread a moment to report done.
    deadline = time.monotonic() + 2
    while time.monotonic() < deadline and not any(
            s.state == "scan_done" for s in steps):
        time.sleep(0.02)
    assert any(s.engine == "scan" and s.state == "scan" for s in steps)
    assert any(s.state == "scan_done" for s in steps)


def test_no_scan_claimed_when_no_scan_wired(tmp_path):
    logs, steps = [], []
    racer = _racer(
        tmp_path,
        [_probe("xray", auto_mode.ProbeOutcome(500, "", 500, True))],
        on_log=logs.append, on_step=steps.append)
    assert racer.run().winner == "xray"
    assert not any("clean scan" in x for x in logs)
    assert not any(s.engine == "scan" for s in steps)


# -- connect steps FA/EN ---------------------------------------------------

def test_connect_steps_scan_warm_dns_fa_en():
    model = ConnectStepsModel()
    model.apply_visual("connecting")
    model.apply_log("[auto] clean scan started: parallel clean-IP/"
                    "config scan carrier=irancell")
    assert model.rows["scan"].state == "running"
    model.apply_log("[auto] clean scan running: tried=10 ok=2 "
                    "carrier=irancell configs=3")
    assert "10 آدرس بررسی شد" in model.rows["scan"].detail("fa")
    assert "10 addresses probed" in model.rows["scan"].detail("en")
    assert "2 سالم" in model.rows["scan"].detail("fa")
    assert "2 verified" in model.rows["scan"].detail("en")
    model.apply_log("[auto] parallel clean scan: tried=25 ok=4 "
                    "ips=104.16.0.9 carrier=irancell configs=3")
    assert model.rows["scan"].state == "done"
    model.apply_log("[auto] tor warm probe reused; no restart")
    assert "تور گرم" in model.rows["engine:tor"].detail("fa")
    assert "warm Tor" in model.rows["engine:tor"].detail("en")
    model.apply_log("[auto] Direct DNS failed; edge 104.16.0.9 blacklisted")
    assert model.rows["engine:direct"].state == "failed"
    assert "فهرست سیاه" in model.rows["engine:direct"].detail("fa")
    assert "blacklisted" in model.rows["engine:direct"].detail("en")
    # Typed scan step renders too.
    model2 = ConnectStepsModel()
    model2.apply_visual("connecting")
    assert model2.apply_auto_step(
        "scan", "scan", detail="tried=5 ok=1 carrier=mci configs=2")
    assert "5 addresses probed" in model2.rows["scan"].detail("en")


# -- Direct DNS fast-fail + blacklist --------------------------------------

def test_direct_dns_fast_fail(monkeypatch):
    monkeypatch.setattr(
        direct_probe, "verify_dns",
        lambda port, server, timeout=4: direct_probe.ProbeResult(
            False, "DNS=timeout", dns_ok=False))

    def slow_https(url, port, timeout=4, context=None):
        time.sleep(2)
        return direct_probe.ProbeResult(True, "ok", https_ok=True)

    monkeypatch.setattr(direct_probe, "verify_https", slow_https)
    started = time.monotonic()
    result = direct_probe.verify_payload(1234, "1.1.1.1",
                                         threading.Event())
    assert not result.ok and result.dns_ok is False
    assert "DNS fast-fail" in result.detail
    assert time.monotonic() - started < 1.0  # did not wait out HTTPS


def test_direct_bad_edge_blacklist_shared_and_expiry(tmp_path):
    manual = DirectStore(tmp_path / "direct")
    probe_store = DirectStore(tmp_path / "direct-probe")
    assert manual.blacklist_edge("net1", "104.16.0.9:443", reason="dns",
                                 now=1000.0)
    # Probe store sees the manual store's blacklist (shared file).
    assert probe_store.blacklisted_edges("net1", now=1001.0) == \
        ("104.16.0.9",)
    assert probe_store.blacklisted_edges("other-net", now=1001.0) == ()
    assert probe_store.blacklisted_edges(
        "net1", now=1000.0 + DirectStore.BAD_EDGE_TTL_SECONDS + 1) == ()
    assert not manual.blacklist_edge("net1", "not-an-ip")


# -- clean IP progress ------------------------------------------------------

def test_clean_ip_scan_progress_counts(tmp_path):
    cache = clean_ip.CleanIpCache(tmp_path / "clean.json")
    seen = []

    def fake_probe(ip, fake_sni, port=443, timeout=2.0):
        return clean_ip.ProbeResult(ip, ip.endswith(".9"), 10.0)

    results = clean_ip.find_clean_ips(
        cache, "irancell", "chatgpt.com",
        seeds=["104.16.0.9", "104.16.0.10"], sample=0, budget=3.0,
        probe=fake_probe, progress=lambda t, ok: seen.append((t, ok)))
    assert [r.ip for r in results] == ["104.16.0.9"]
    assert seen and seen[-1][1] == 1 and seen[-1][0] >= 2


# -- warm Tor probe ----------------------------------------------------------

class _FakeProc:
    def __init__(self):
        self.stopped = False

    def poll(self):
        return 0 if self.stopped else None

    def stop(self):
        self.stopped = True

    def tail(self, limit=800):
        return ""


class _FakeTor(extra_common.SocksEngineCoordinator):
    engine_id = "tor"
    warm_probe_reuse = True
    warm_ttl_s = 30.0

    def __init__(self, logs):
        self._log = logs.append
        self._proc = None
        self._relay = None
        self._lock = threading.Lock()
        self.connected = False
        self._cleanup_files = []
        self._session_lock = ""
        self.launches = 0
        self._proxy = SimpleNamespace(
            enable=lambda **kw: None, disable=lambda: None)

    def _warm_fingerprint(self):
        return "bridges-v1"

    def _launch(self, status):
        self.launches += 1
        return _FakeProc()


def test_warm_tor_probe_adopted_without_restart(monkeypatch):
    logs = []
    monkeypatch.setattr(extra_common, "verify_through_socks",
                        lambda port, timeout=8.0: True)
    monkeypatch.setattr(extra_common, "wait_for_socks",
                        lambda port, proc, timeout=25.0: True)
    monkeypatch.setattr(
        extra_common, "exit_info_through_socks",
        lambda port, timeout=8.0: ("203.0.113.9", "NL"))
    monkeypatch.setattr(
        extra_common, "HttpRelay",
        lambda *a: SimpleNamespace(start=lambda: None,
                                   stop=lambda: None))
    extra_common._WARM_PROBES.clear()
    probe_coord = _FakeTor(logs)
    outcome = probe_coord.probe(timeout=5, lock_country="NL")
    assert outcome[1] == "NL" and outcome[3] is True
    assert outcome[0] <= 800  # real ping, not bootstrap duration
    assert probe_coord.launches == 1
    assert any("warm probe kept" in x for x in logs)

    # Winner connect on a *different* coordinator adopts the warm core.
    winner = _FakeTor(logs)
    statuses = []
    winner.start(lambda *a: statuses.append(a), lock_country="NL")
    assert winner.connected and winner.launches == 0  # no restart
    assert any("warm probe reused" in x for x in logs)
    assert any("تور گرم" in str(s) for s in statuses)
    winner.stop()
    assert extra_common._WARM_PROBES == {}
