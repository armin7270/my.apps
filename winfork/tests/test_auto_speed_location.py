"""Auto speed + location mirror (Android 2026-12-11 NL-lock log).

Locked race: country-capable PoW (544 ms, verified NL) is probed
first and early-exits at once — nothing else is probed. Unlocked early-exit is 300 ms.
The verified exit seeds the Home location card for the active engine
only; lookup failures back off and log at most once a minute.
"""
from __future__ import annotations

import os

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from uac_desktop import auto_mode, ip_info


def _racer(tmp_path, probes, lock="", connect=None, **kw):
    return auto_mode.AutoRacer(
        connect=connect or (lambda engine, lock="": None),
        probes=probes, store=auto_mode.AutoStore(tmp_path / "auto.json"),
        previous_engine="ssh", network_key="net-speed",
        lock_country=lock, **kw)


def _probe(engine, result, probed):
    def _fn(timeout, lock=""):
        probed.append(engine)
        return result
    return auto_mode.EngineProbe(engine=engine, probe=_fn)


def test_locked_pow_early_exit_skips_direct_and_tor(tmp_path):
    probed = []
    probes = [
        _probe("panel", None, probed), _probe("ssh", None, probed),
        _probe("geph", None, probed), _probe("xray", None, probed),
        _probe("pow", (544, "NL"), probed),
        _probe("direct", (100, "NL"), probed),
        _probe("tor", (100, "NL"), probed),
    ]
    racer = _racer(tmp_path, probes, lock="NL",
                   verify_exit=lambda engine: "NL",
                   success_info=lambda engine: {
                       "config_ref": "", "exit_ip": "172.235.160.84",
                       "exit_country": "NL"})
    result = racer.run()
    assert result.winner == "pow"
    assert result.exit_country == "NL"
    assert result.exit_ip == "172.235.160.84"
    # Country-capable PoW first under lock; verified NL early-exits,
    # so nothing else is probed at all.
    assert probed == ["pow"]
    assert "direct" not in probed and "tor" not in probed


def test_locked_slow_winner_still_races_rest(tmp_path):
    probed = []
    probes = [_probe("pow", (900, "DE"), probed),
              _probe("direct", (850, "DE"), probed),
              _probe("tor", None, probed)]
    result = _racer(tmp_path, probes, lock="DE",
                    verify_exit=lambda engine: "DE").run()
    assert probed == ["pow", "tor", "direct"]  # >800 ms: no early exit
    assert result.winner == "direct"  # ranked by ping


def test_unlocked_early_exit_300ms(tmp_path):
    probed = []
    probes = [_probe("xray", 300, probed), _probe("geph", 50, probed)]
    assert _racer(tmp_path, probes).run().winner == "xray"
    assert probed == ["xray"]

    probed.clear()
    probes = [_probe("xray", 301, probed), _probe("geph", 50, probed)]
    other = tmp_path / "second"
    other.mkdir()
    assert _racer(other, probes).run().winner == "geph"
    assert probed == ["xray", "geph"]


def test_lock_order_constant():
    assert auto_mode.LOCK_ENGINE_ORDER == (
        "pow", "xray", "tor", "panel", "ssh", "geph", "direct")
    assert auto_mode.EARLY_EXIT_PING_MS == 300
    assert auto_mode.LOCK_EARLY_EXIT_PING_MS == 800


def test_verified_exit_seed_active_engine_only():
    ip_info.clear_verified_exit()
    ip_info.seed_verified_exit("pow", "172.235.160.84", "nl")
    assert ip_info.verified_exit("pow") == {
        "ip": "172.235.160.84", "country": "NL"}
    # Never served for another (stored/fallback) engine.
    assert ip_info.verified_exit("ssh") is None
    assert ip_info.verified_exit("pow", max_age=-1) is None  # stale
    ip_info.seed_verified_exit("pow", "", "NL")  # no IP: no-op
    assert ip_info.verified_exit("pow")["ip"] == "172.235.160.84"
    ip_info.clear_verified_exit("pow")
    assert ip_info.verified_exit("pow") is None


def test_lookup_failure_backoff_and_log_throttle():
    ip_info._LOOKUP_FAILURES.clear()
    assert ip_info.note_lookup_failure("pow") is True   # first: may log
    assert ip_info.note_lookup_failure("pow") is False  # throttled
    assert ip_info.lookup_backoff_active("pow") is True
    assert ip_info.lookup_backoff_active("ssh") is False
    ip_info.note_lookup_success("pow")
    assert ip_info.lookup_backoff_active("pow") is False
    assert ip_info.note_lookup_failure("pow") is True
    ip_info._LOOKUP_FAILURES.clear()
