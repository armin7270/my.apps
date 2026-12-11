"""Auto fast-reconnect memory: record / candidate / TTL / strikes / plan.

Synthetic and Qt-free (auto_ui is imported only for its age formatter,
which must stay importable headless).
"""
from __future__ import annotations

import json
import time

from uac_desktop import auto_mode, auto_ui

NOW = 1_800_000_000.0  # fixed epoch; all ages are injected


def _store(tmp_path, name="auto.json"):
    return auto_mode.AutoStore(tmp_path / name)


def _record(store, **overrides):
    kwargs = dict(config_ref="panel:cfg-1", locked_country="DE",
                  exit_ip="203.0.113.7", exit_country="DE",
                  network_key="net-home", now=NOW)
    kwargs.update(overrides)
    return store.record_success("panel", **kwargs)


def test_record_candidate_info_and_persistence(tmp_path):
    store = _store(tmp_path)
    assert store.memory_info(now=NOW) is None
    assert store.memory_candidate("net-home", "DE", now=NOW) is None

    record = _record(store)
    assert record is not None and record.strikes == 0
    candidate = store.memory_candidate("net-home", "DE", now=NOW + 3600)
    assert candidate == record
    assert candidate.config_ref == "panel:cfg-1"
    assert candidate.exit_ip == "203.0.113.7"

    info = store.memory_info(now=NOW + 3600)
    assert info["engine"] == "panel" and info["exit_country"] == "DE"
    assert info["age_s"] == 3600 and info["usable"] and not info["expired"]

    # Survives a reload from disk (additive last_success key).
    reloaded = _store(tmp_path)
    assert reloaded.memory_candidate("net-home", "DE", now=NOW) == record
    raw = json.loads((tmp_path / "auto.json").read_text(encoding="utf-8"))
    assert raw["last_success"]["config_ref"] == "panel:cfg-1"


def test_record_rejects_unknown_engine_and_wrong_country(tmp_path):
    store = _store(tmp_path)
    assert store.record_success("auto", now=NOW) is None
    assert store.record_success("nope", now=NOW) is None
    # Verified exit contradicting the lock is never remembered, and a
    # previous good memory is kept.
    good = _record(store)
    assert _record(store, exit_country="NL", now=NOW + 10) is None
    assert store.memory_candidate("net-home", "DE", now=NOW + 20) == good
    # A bogus exit IP is blanked, not fatal.
    record = _record(store, exit_ip="not-an-ip", now=NOW + 30)
    assert record is not None and record.exit_ip == ""


def test_ttl_expiry(tmp_path):
    store = _store(tmp_path)
    _record(store)
    just_fresh = NOW + auto_mode.MEMORY_TTL_SECONDS - 1
    assert store.memory_candidate("net-home", "DE", now=just_fresh)
    expired_at = NOW + auto_mode.MEMORY_TTL_SECONDS + 1
    assert store.memory_candidate("net-home", "DE", now=expired_at) is None
    info = store.memory_info(now=expired_at)
    assert info["expired"] and not info["usable"]  # UI can show stale


def test_strikes_invalidate_after_two_and_success_resets(tmp_path):
    store = _store(tmp_path)
    record = _record(store)
    assert store.record_failure(expected_at=record.at) is False
    candidate = store.memory_candidate("net-home", "DE", now=NOW + 60)
    assert candidate is not None and candidate.strikes == 1
    # A stale expected_at never strikes the current record.
    assert store.record_failure(expected_at=NOW - 999) is False
    assert store.memory_info(now=NOW)["strikes"] == 1
    # Second consecutive failure forgets it.
    assert store.record_failure(expected_at=record.at) is True
    assert store.memory_info(now=NOW) is None
    assert store.record_failure() is False  # nothing to strike

    # A fresh success resets the count.
    record = _record(store, now=NOW + 100)
    assert store.record_failure(expected_at=record.at) is False
    _record(store, now=NOW + 200)
    assert store.memory_info(now=NOW + 200)["strikes"] == 0


def test_lock_matching_policy(tmp_path):
    store = _store(tmp_path)
    _record(store)  # locked DE, verified exit DE
    assert store.memory_candidate("net-home", "DE", now=NOW)
    assert store.memory_candidate("net-home", "", now=NOW)  # no lock now
    assert store.memory_candidate("net-home", "NL", now=NOW) is None

    # Recorded unlocked but verified exit DE: usable under a DE lock.
    _record(store, locked_country="", now=NOW + 10)
    assert store.memory_candidate("net-home", "DE", now=NOW + 10)
    assert store.memory_candidate("net-home", "NL", now=NOW + 10) is None

    # Exit unknown: only the lock it was recorded under matches.
    _record(store, exit_country="", exit_ip="", now=NOW + 20)
    assert store.memory_candidate("net-home", "DE", now=NOW + 20)
    assert store.memory_candidate("net-home", "NL", now=NOW + 20) is None
    assert store.memory_candidate("net-home", "", now=NOW + 20)


def test_network_match_or_unknown_policy(tmp_path):
    store = _store(tmp_path)
    _record(store)  # network net-home
    assert store.memory_candidate("net-home", "DE", now=NOW)
    assert store.memory_candidate("net-cafe", "DE", now=NOW) is None
    # Unknown current network does not lose the fast path.
    assert store.memory_candidate("", "DE", now=NOW)
    # Unknown recorded network matches any current network.
    _record(store, network_key="", now=NOW + 10)
    assert store.memory_candidate("net-cafe", "DE", now=NOW + 10)


def test_clear_memory(tmp_path):
    store = _store(tmp_path)
    assert store.clear_memory() is False
    _record(store)
    assert store.clear_memory() is True
    assert store.memory_info(now=NOW) is None
    assert store.memory_candidate("net-home", "DE", now=NOW) is None


def test_corrupted_and_partial_records_are_tolerated(tmp_path):
    path = tmp_path / "auto.json"
    for payload in (
            {"last_success": "junk"},
            {"last_success": {"engine": "panel"}},               # no at
            {"last_success": {"engine": "auto", "at": NOW}},     # bad engine
            {"last_success": {"engine": "panel", "at": "soon"}},
            {"last_success": {"engine": "panel", "at": NOW + 99999}},
            {"last_success": {"engine": "panel", "at": NOW,
                              "strikes": 5}},                    # struck out
    ):
        path.write_text(json.dumps(payload), encoding="utf-8")
        store = _store(tmp_path)
        assert store.memory_candidate("net", "", now=NOW) is None, payload

    # Partial but usable: optional fields default, junk fields blanked.
    path.write_text(json.dumps({"last_success": {
        "engine": "xray", "at": NOW, "exit_ip": "bogus",
        "exit_country": "deu", "strikes": "x"}}), encoding="utf-8")
    candidate = _store(tmp_path).memory_candidate("", "", now=NOW)
    assert candidate is not None and candidate.engine == "xray"
    assert candidate.exit_ip == "" and candidate.exit_country == ""
    assert candidate.strikes == 0

    # Whole file corrupted: store still loads with defaults.
    path.write_text("{not json", encoding="utf-8")
    assert _store(tmp_path).memory_info(now=NOW) is None


def test_plan_fast_reconnect(tmp_path):
    store = _store(tmp_path)
    plan = auto_mode.plan_fast_reconnect(store, "net-home", "DE", now=NOW)
    assert plan.attempts == ("race",) and plan.memory_timeout_s == 0

    _record(store)
    plan = auto_mode.plan_fast_reconnect(store, "net-home", "DE", now=NOW)
    assert plan.attempts == ("memory", "race")
    assert plan.memory.engine == "panel"
    assert plan.memory_timeout_s == auto_mode.MEMORY_TIMEOUTS["panel"] == 20.0
    # Bounded below the probe budget for every engine.
    for engine in auto_mode.ENGINE_ORDER:
        assert 0 < auto_mode.memory_timeout_s(engine) \
            <= auto_mode.PROBE_TIMEOUTS[engine]


def _racer(store, *, memory_connect=None, success_info=None, probes=None,
           connect=None, lock="DE"):
    return auto_mode.AutoRacer(
        connect=connect or (lambda _e, _l="": None),
        probes=probes or [], store=store, previous_engine="xray",
        network_key="net-home", lock_country=lock,
        verify_exit=lambda _e: "DE",
        memory_connect=memory_connect, success_info=success_info)


def test_racer_memory_hit_skips_race_and_refreshes(tmp_path):
    store = _store(tmp_path)
    _record(store, now=time.time() - 3600)
    calls = []

    def memory_connect(record, timeout_s):
        calls.append((record.engine, record.config_ref, timeout_s))

    probes = [auto_mode.EngineProbe(
        engine="geph", probe=lambda _t, _l="": (_ for _ in ()).throw(
            AssertionError("race must not run")))]
    result = _racer(store, memory_connect=memory_connect,
                    probes=probes).run()
    assert result.winner == "panel" and result.from_memory
    assert result.config_ref == "panel:cfg-1"
    assert calls == [("panel", "panel:cfg-1", 20.0)]
    # Refreshed timestamp, config identity preserved.
    info = store.memory_info()
    assert info["config_ref"] == "panel:cfg-1" and info["age_s"] < 60


def test_racer_memory_failure_strikes_then_races_and_rerecords(tmp_path):
    store = _store(tmp_path)
    _record(store, now=time.time() - 3600)
    cleaned = []

    def memory_connect(_record_arg, _timeout_s):
        raise RuntimeError("dead config")

    probes = [auto_mode.EngineProbe(engine="geph",
                                    probe=lambda _t, _l="": (90, "DE"))]
    racer = _racer(store, memory_connect=memory_connect, probes=probes,
                   success_info=lambda _e: {"config_ref": "geph:acct",
                                            "exit_ip": "198.51.100.9",
                                            "exit_country": "DE"})
    racer._cleanup = lambda: cleaned.append(True)
    result = racer.run()
    assert result.winner == "geph" and not result.from_memory
    assert cleaned  # torn down before racing
    # The race win becomes the new memory (strikes reset with it).
    info = store.memory_info()
    assert info["engine"] == "geph" and info["config_ref"] == "geph:acct"
    assert info["exit_ip"] == "198.51.100.9" and info["strikes"] == 0


def test_racer_without_memory_connect_still_records_success(tmp_path):
    store = _store(tmp_path)
    _record(store, now=time.time() - 3600)  # panel memory exists...
    probes = [auto_mode.EngineProbe(engine="xray",
                                    probe=lambda _t, _l="": (80, "DE"))]
    # ...but no memory_connect wired: race runs, win is remembered.
    result = _racer(
        store, probes=probes,
        success_info=lambda _e: ("xray:profile-7", "192.0.2.5", "DE")).run()
    assert result.winner == "xray" and not result.from_memory
    info = store.memory_info()
    assert info["engine"] == "xray" and info["config_ref"] == "xray:profile-7"
    assert info["exit_ip"] == "192.0.2.5" and info["exit_country"] == "DE"
    assert info["locked_country"] == "DE" and info["network_key"] == "net-home"


def test_memory_step_labels_bilingual():
    step = auto_mode.AutoStep("panel", "memory", exit_country="DE")
    assert "TIP Panel" in step.label("en")
    assert "وصل‌شدن سریع" in step.label("fa")
    failed = auto_mode.AutoStep("panel", "memory_failed")
    assert "racing" in failed.label("en") and "مسابقه" in failed.label("fa")


def test_age_text_days_for_memory_ui():
    assert auto_ui._age_text(3 * 24 * 3600, "en") == "3 d ago"
    assert auto_ui._age_text(3 * 24 * 3600, "fa") == "3 روز پیش"
    assert auto_ui._age_text(2 * 3600, "en") == "2 h ago"
