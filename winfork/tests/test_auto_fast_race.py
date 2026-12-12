"""Armin log 2026-12-12: Auto race took ~3 min. Previous winner first,
verified-HTTPS probe early-exits, ping separate from probe duration."""
import os
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
from uac_desktop import auto_mode

def test_previous_first_verified_early_exit_skips_pow_tor(tmp_path):
    probed, logs = [], []
    def probe(engine, result):
        def fn(timeout, lock=""):
            probed.append(engine); return result
        return auto_mode.EngineProbe(engine=engine, probe=fn)
    probes = [probe("xray", None),
              probe("direct", auto_mode.ProbeOutcome(900, "DE", 16233, True)),
              probe("pow", auto_mode.ProbeOutcome(100, "DE", 40155, True)),
              probe("tor", None)]
    racer = auto_mode.AutoRacer(
        connect=lambda e, lock="": None, probes=probes,
        store=auto_mode.AutoStore(tmp_path/"a.json"),
        previous_engine="direct", network_key="net", lock_country="",
        on_log=logs.append)
    result = racer.run()
    assert result.winner == "direct" and result.ping_ms == 900
    assert probed == ["direct"]  # xray/pow/tor never probed
    assert any("ping=900ms probe_ms=16233 verified" in x for x in logs)

def test_unverified_slow_ping_still_races(tmp_path):
    probed = []
    def probe(engine, result):
        def fn(timeout, lock=""):
            probed.append(engine); return result
        return auto_mode.EngineProbe(engine=engine, probe=fn)
    racer = auto_mode.AutoRacer(
        connect=lambda e, lock="": None,
        probes=[probe("xray", 900), probe("geph", 100)],
        store=auto_mode.AutoStore(tmp_path/"a.json"),
        previous_engine="xray", network_key="net", lock_country="")
    assert racer.run().winner == "geph"
    assert probed == ["xray", "geph"]
