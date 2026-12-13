"""Auto race completeness: every engine probed or honestly skipped,
early-exit bars, lock order/budgets, winner connect + cleanup.

Regression context (Armin, Windows): Auto appeared to only probe
TIP PoW and never connect. The racer side must (a) always register
Panel/SSH/Geph/Tor probes, (b) log a reason for every skip/failure,
(c) keep racing after a failed memory/cached attempt, and (d) clean
up a failed winner so the fallback can connect.
"""
from __future__ import annotations

import threading
import time

from uac_desktop import auto_mode


def _probe(engine, result, configured=True):
    return auto_mode.EngineProbe(
        engine=engine,
        probe=lambda _t, _lock="", r=result: r,
        is_configured=(lambda: True) if configured else (lambda: False))


def _racer(tmp_path, probes, connect=None, logs=None, **kw):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    return auto_mode.AutoRacer(
        connect=connect or (lambda e, _lock="": None),
        probes=probes, store=store,
        on_log=(logs.append if logs is not None else None),
        previous_engine=kw.pop("previous_engine", "xray"),
        network_key=kw.pop("network_key", "net-reasons"), **kw), store


def test_default_probes_register_every_engine():
    extra = {name: _probe(name, 10) for name in ("xray", "direct", "pow")}
    probes = auto_mode.default_probes(extra)
    # Panel/SSH/Geph/Tor are always registered (lazy), never silently
    # absent; with the parent's Xray/Direct/PoW that is all 7 engines.
    assert [p.engine for p in probes] == list(auto_mode.ENGINE_ORDER)
    assert {p.engine for p in auto_mode.default_probes()} == {
        "panel", "ssh", "geph", "tor"}


def test_all_engines_probed_and_skips_logged(tmp_path):
    logs, probed_order, connected = [], [], []

    def mk(engine, ping):
        def probe(_t, _lock=""):
            probed_order.append(engine)
            return ping
        return auto_mode.EngineProbe(engine=engine, probe=probe)

    probes = [
        mk("xray", 900), mk("geph", 700), mk("direct", 600),
        _probe("panel", 10, configured=False),   # unconfigured: skip
        _probe("ssh", 10, configured=False),     # unconfigured: skip
        mk("pow", 500), mk("tor", 800),
    ]
    racer, store = _racer(
        tmp_path, probes,
        connect=lambda e, _lock="": connected.append(e), logs=logs)
    result = racer.run()
    # No ping <= 300 ms, so every configured engine is probed (in
    # parallel, 2.8.2), and the fastest (PoW) actually connects.
    assert set(probed_order) == {"xray", "geph", "direct", "pow", "tor"}
    assert result.winner == "pow" and connected == ["pow"]
    assert result.reasons["panel"] == "not_configured"
    assert result.reasons["ssh"] == "not_configured"
    text = "\n".join(logs)
    assert "engine=panel skipped: not configured" in text
    assert "engine=ssh skipped: not configured" in text
    assert "probing engine=tor" in text
    race = store.last_race()["results"]
    assert race["panel"]["reason"] == "not_configured"
    assert race["pow"]["state"] == "done"


def test_unlocked_early_exit_bar_is_300ms(tmp_path):
    assert auto_mode.EARLY_EXIT_PING_MS == 300
    probed = []
    release = threading.Event()

    def mk(engine, ping):
        return auto_mode.EngineProbe(
            engine=engine,
            probe=lambda _t, _l="", e=engine, p=ping: probed.append(e) or p)

    def slow_tor(_t, _l=""):
        probed.append("tor")
        release.wait(timeout=30)
        return 10

    racer, _ = _racer(tmp_path, [mk("xray", 301), mk("geph", 300),
                                 auto_mode.EngineProbe(
                                     engine="tor", probe=slow_tor)])
    try:
        result = racer.run()
    finally:
        release.set()
    # 300 ms unverified wins at once; slow Tor is abandoned.
    assert result.winner == "geph"
    assert result.reasons["tor"] == "early_exit"


def test_lock_order_pow_before_direct_and_800ms_early_exit(tmp_path, monkeypatch):
    # No cached Geph exit list: Geph support is unknown, so it probes.
    monkeypatch.setattr(auto_mode, "geph_cached_exit_countries",
                        lambda: frozenset())
    assert auto_mode.LOCK_ENGINE_ORDER.index("pow") < \
        auto_mode.LOCK_ENGINE_ORDER.index("direct")
    assert auto_mode.LOCK_EARLY_EXIT_PING_MS == 800
    probed, budgets = [], {}

    def mk(engine, ping):
        def probe(timeout, _lock=""):
            probed.append(engine)
            budgets[engine] = timeout
            return (ping, "NL", ping, True)  # verified real HTTPS + exit
        return auto_mode.EngineProbe(engine=engine, probe=probe)

    release = threading.Event()

    def slow(engine):
        def probe(timeout, _lock=""):
            probed.append(engine)
            budgets[engine] = timeout
            release.wait(timeout=30)
            return (10, "NL", 10, True)
        return auto_mode.EngineProbe(engine=engine, probe=probe)

    probes = [_probe("panel", 10, configured=False),
              _probe("ssh", 10, configured=False),
              slow("geph"), slow("xray"), mk("pow", 800),
              slow("direct"), slow("tor")]
    racer, _ = _racer(tmp_path, probes, lock_country="NL",
                      verify_exit=lambda _e: "NL")
    try:
        result = racer.run()
    finally:
        release.set()
    # Parallel race: verified NL exit at exactly 800 ms stops the
    # race — slow engines are abandoned, not waited out.
    assert result.winner == "pow"
    assert result.reasons["direct"] == "early_exit"
    assert result.reasons["tor"] == "early_exit"
    # Locked budgets reach the probes.
    assert budgets["pow"] == auto_mode.LOCK_PROBE_TIMEOUTS["pow"]


def test_probe_exception_is_logged_with_reason(tmp_path):
    logs = []

    def boom(_t, _lock=""):
        raise RuntimeError("core binary missing")

    probes = [auto_mode.EngineProbe(engine="xray", probe=boom),
              _probe("geph", 400)]
    racer, store = _racer(tmp_path, probes, logs=logs)
    assert racer.run().winner == "geph"
    text = "\n".join(logs)
    assert "probe xray error: RuntimeError: core binary missing" in text
    assert store.last_race()["results"]["xray"]["reason"] == "failed"


def test_failed_memory_attempt_still_races_all_engines(tmp_path):
    # Regression: a failed fast-reconnect (e.g. remembered PoW) must
    # fall through to the full race, not end the connect.
    probed, connected = [], []

    def mk(engine, ping):
        return auto_mode.EngineProbe(
            engine=engine,
            probe=lambda _t, _l="", e=engine, p=ping: probed.append(e) or p)

    def memory_connect(_record, _timeout):
        raise RuntimeError("remembered PoW did not come up")

    racer, store = _racer(
        tmp_path, [mk("xray", 900), mk("geph", 400), mk("pow", 950)],
        connect=lambda e, _lock="": connected.append(e),
        memory_connect=memory_connect, cleanup=lambda: None)
    store.record_success("pow", network_key="net-reasons")
    result = racer.run()
    assert set(probed) == {"xray", "geph", "pow"}
    assert result.winner == "geph" and connected == ["geph"]
    assert not result.from_memory


def test_winner_connect_failure_cleans_up_and_fallback_connects(tmp_path):
    cleaned, attempts = [], []

    def connect(engine, _lock=""):
        attempts.append(engine)
        if engine == "geph":
            raise RuntimeError("geph connect exploded")

    racer, _ = _racer(
        tmp_path, [_probe("geph", 400), _probe("tor", 500)],
        connect=connect, cleanup=lambda: cleaned.append(True))
    assert racer.run().winner == "tor"
    assert attempts == ["geph", "tor"] and cleaned == [True]


def test_both_candidates_fail_cleanup_runs_for_each(tmp_path):
    cleaned = []

    def connect(engine, _lock=""):
        raise RuntimeError(f"{engine} down")

    racer, _ = _racer(
        tmp_path, [_probe("geph", 400), _probe("tor", 500)],
        connect=connect, cleanup=lambda: cleaned.append(True))
    try:
        racer.run()
        raise AssertionError("expected AutoRaceError")
    except auto_mode.AutoRaceError as exc:
        assert "tor down" in str(exc)
    assert cleaned == [True, True]  # no half-open engine left behind


def test_hung_probe_times_out_and_race_continues(tmp_path):
    release = threading.Event()
    logs = []

    def hung(_t, _lock=""):
        release.wait(timeout=30)
        return 10

    probes = [auto_mode.EngineProbe(engine="pow", probe=hung, timeout=0.1),
              _probe("tor", 400)]
    racer, _ = _racer(tmp_path, probes, logs=logs,
                      cleanup=release.set)
    started = time.monotonic()
    assert racer.run().winner == "tor"
    # Budget 0.1 s + scaled grace, then cleanup releases the zombie
    # and the racer waits for it before probing/connecting on top.
    assert time.monotonic() - started < 5
    assert any("exceeded its" in line and "pow" in line for line in logs)
