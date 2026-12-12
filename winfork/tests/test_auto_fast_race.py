"""Armin log 2026-12-12: Auto race wasted ~127s probing slow engines
sequentially. Ranked Xray first, previous second; a verified ping
<=800ms ends the race immediately and skips the rest. Ping is separate
from probe duration."""
import os
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
from uac_desktop import auto_mode

def _probe(engine, result, probed):
    def fn(timeout, lock=""):
        probed.append(engine); return result
    return auto_mode.EngineProbe(engine=engine, probe=fn)

def test_xray_first_then_previous_verified_800_early_exit(tmp_path):
    probed, logs = [], []
    probes = [_probe("xray", None, probed),
              _probe("direct",
                     auto_mode.ProbeOutcome(700, "DE", 16233, True), probed),
              _probe("pow",
                     auto_mode.ProbeOutcome(100, "DE", 40155, True), probed),
              _probe("tor", None, probed)]
    racer = auto_mode.AutoRacer(
        connect=lambda e, lock="": None, probes=probes,
        store=auto_mode.AutoStore(tmp_path/"a.json"),
        previous_engine="direct", network_key="net", lock_country="",
        on_log=logs.append,
        operator_info={"class": "irancell", "label": "Irancell"})
    result = racer.run()
    assert result.winner == "direct" and result.ping_ms == 700
    # Ranked Xray probed first, previous Direct second; PoW/Tor skipped.
    assert probed == ["xray", "direct"]
    assert result.reasons["pow"] == "early_exit"
    assert result.reasons["tor"] == "early_exit"
    assert any("ping=700ms probe_ms=16233 verified" in x for x in logs)
    assert any("early exit: direct at 700ms" in x for x in logs)

def test_verified_over_800_does_not_early_exit(tmp_path):
    probed = []
    probes = [_probe("xray", auto_mode.ProbeOutcome(900, "", 900, True),
                     probed),
              _probe("pow", auto_mode.ProbeOutcome(100, "", 500, True),
                     probed),
              _probe("tor", None, probed)]
    racer = auto_mode.AutoRacer(
        connect=lambda e, lock="": None, probes=probes,
        store=auto_mode.AutoStore(tmp_path/"a.json"),
        previous_engine="pow", network_key="net", lock_country="",
        operator_info={"class": "unknown", "label": "Unknown"})
    assert racer.run().winner == "pow"
    assert probed == ["xray", "pow"]  # 900 verified raced on; 100 won

def test_unverified_slow_ping_still_races(tmp_path):
    probed = []
    racer = auto_mode.AutoRacer(
        connect=lambda e, lock="": None,
        probes=[_probe("xray", 900, probed), _probe("geph", 100, probed)],
        store=auto_mode.AutoStore(tmp_path/"a.json"),
        previous_engine="xray", network_key="net", lock_country="",
        operator_info={"class": "unknown", "label": "Unknown"})
    assert racer.run().winner == "geph"
    assert probed == ["xray", "geph"]
