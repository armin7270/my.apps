"""Auto country-lock fix: supported picker, fast-fail, honest reasons.

Mirrors the Android fix for Armin's TR-lock hang: Psiphon/Tor have no
TR/AE exit, so those countries leave the picker, a stored unsupported
lock is cleared with a notice, unsupported engines are never probed,
locked probe budgets/deadline are tight, and failure lists per-engine
reasons in FA/EN instead of hanging on an unprobed fallback.
"""
from __future__ import annotations

import json
import threading
import time

import pytest

from uac_desktop import auto_mode


def _store(tmp_path, lock=""):
    path = tmp_path / "auto.json"
    if lock:
        path.write_text(json.dumps({"locked_country": lock}),
                        encoding="utf-8")
    return auto_mode.AutoStore(path)


def test_picker_only_supported_countries():
    codes = [c for c, _en, _fa in auto_mode.supported_countries(geph_cached=[])]
    assert "TR" not in codes and "AE" not in codes
    assert "QA" not in codes and "HK" not in codes
    for code in ("DE", "NL", "US", "BR", "KR", "BG", "IS", "UA"):
        assert code in codes
    # Cached Geph exits join the picker; uncached ones do not.
    assert "TR" in [c for c, _e, _f in
                    auto_mode.supported_countries(geph_cached=["TR"])]


def test_engine_lock_support():
    assert auto_mode.engine_lock_support("pow", "TR") is False
    assert auto_mode.engine_lock_support("direct", "AE") is False
    assert auto_mode.engine_lock_support("pow", "DE") is True
    assert auto_mode.engine_lock_support("tor", "TR") is False
    assert auto_mode.engine_lock_support("tor", "BG") is True
    assert auto_mode.engine_lock_support("geph", "TR", ["DE"]) is False
    assert auto_mode.engine_lock_support("geph", "TR", []) is None
    assert auto_mode.engine_lock_support("xray", "TR") is None
    assert auto_mode.engine_lock_support("ssh", "TR") is None


def test_stored_unsupported_lock_cleared_with_notice(tmp_path):
    store = _store(tmp_path, lock="TR")
    assert store.locked_country == ""
    assert store.pop_cleared_lock_notice() == "TR"
    assert store.pop_cleared_lock_notice() == ""  # shown once
    reloaded = _store(tmp_path)
    assert reloaded.locked_country == ""
    # Supported lock survives; unsupported set is refused.
    assert store.set_locked_country("DE") is True
    assert store.locked_country == "DE"
    assert store.set_locked_country("AE") is False
    assert store.locked_country == ""


def _racer(tmp_path, probes, lock="DE", connect=None, previous="ssh"):
    return auto_mode.AutoRacer(
        connect=connect or (lambda engine, lock="": None),
        probes=probes, store=_store(tmp_path), previous_engine=previous,
        network_key="net-test", lock_country=lock,
        verify_exit=lambda engine: lock)


def test_unsupported_engines_never_probed_and_reasons_honest(tmp_path):
    probed = []

    def probe(engine):
        def _probe(timeout, lock=""):
            probed.append(engine)
            return None
        return auto_mode.EngineProbe(engine=engine, probe=_probe)

    racer = _racer(tmp_path, [probe(e) for e in auto_mode.ENGINE_ORDER],
                   lock="TR")
    with pytest.raises(auto_mode.AutoCountryLockError) as excinfo:
        racer.run()
    # Psiphon-family + Tor fast-fail without probing; no SSH fallback hang.
    assert "pow" not in probed and "direct" not in probed
    assert "tor" not in probed
    reasons = excinfo.value.reasons
    assert reasons["pow"] == "unsupported_country"
    assert reasons["tor"] == "unsupported_country"
    message = str(excinfo.value)
    assert "ترکیه" in message and "Türkiye" in message
    assert "خروجی این کشور را ندارد" in message
    assert "has no exit in this country" in message


def test_locked_probe_budgets_and_deadline(tmp_path, monkeypatch):
    budgets = {}

    def slow(engine):
        def _probe(timeout, lock=""):
            budgets[engine] = timeout
            time.sleep(0.5)  # outlives the 0.12s race deadline
            return None
        return auto_mode.EngineProbe(engine=engine, probe=_probe)

    monkeypatch.setattr(auto_mode, "LOCK_RACE_DEADLINE_S", 0.12)
    racer = _racer(tmp_path, [slow(e) for e in auto_mode.ENGINE_ORDER],
                   lock="DE")
    with pytest.raises(auto_mode.AutoCountryLockError) as excinfo:
        racer.run()
    assert budgets  # country-capable engines probed first
    assert all(budgets[e] <= auto_mode.LOCK_PROBE_TIMEOUTS[e]
               for e in budgets)
    assert "deadline" in excinfo.value.reasons.values()


def test_cancel_during_hung_probe_is_prompt(tmp_path):
    def hung(timeout, lock=""):
        time.sleep(30)
        return 10

    racer = _racer(tmp_path, [auto_mode.EngineProbe(
        engine="tor", probe=hung)], lock="DE")
    threading.Timer(0.2, racer.cancel).start()
    started = time.monotonic()
    with pytest.raises(auto_mode.AutoRaceError):
        racer.run()
    assert time.monotonic() - started < 3.0


def test_probe_skip_reason_and_lock_win(tmp_path):
    def no_config(timeout, lock=""):
        raise auto_mode.ProbeSkip("no_config")

    def winner(timeout, lock=""):
        return (120, "DE")

    racer = _racer(tmp_path, [
        auto_mode.EngineProbe(engine="xray", probe=no_config),
        auto_mode.EngineProbe(engine="pow", probe=winner)], lock="DE")
    result = racer.run()
    assert result.winner == "pow" and result.exit_country == "DE"
