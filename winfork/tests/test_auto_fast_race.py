"""Armin logs 2026-12-12/13: Auto race wasted ~85-127s probing slow
engines sequentially. 2.8.2: probes run in PARALLEL and a verified
ping <=800ms ends the race immediately, abandoning slow probes
instead of waiting for them. Ping is separate from probe duration."""
import os
import threading
import time

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
from uac_desktop import auto_mode


def _probe(engine, result, probed):
    def fn(timeout, lock=""):
        probed.append(engine)
        return result
    return auto_mode.EngineProbe(engine=engine, probe=fn)


def _slow(engine, probed, release):
    def fn(timeout, lock=""):
        probed.append(engine)
        release.wait(timeout=30)
        return auto_mode.ProbeOutcome(100, "DE", 40155, True)
    return auto_mode.EngineProbe(engine=engine, probe=fn)


def test_parallel_race_verified_800_early_exit_abandons_slow(tmp_path):
    probed, logs = [], []
    release = threading.Event()
    probes = [_probe("xray", None, probed),
              _probe("direct",
                     auto_mode.ProbeOutcome(700, "DE", 16233, True), probed),
              _slow("pow", probed, release),
              _slow("tor", probed, release)]
    racer = auto_mode.AutoRacer(
        connect=lambda e, lock="": None, probes=probes,
        store=auto_mode.AutoStore(tmp_path / "a.json"),
        previous_engine="direct", network_key="net", lock_country="",
        on_log=logs.append,
        operator_info={"class": "irancell", "label": "Irancell"})
    started = time.monotonic()
    try:
        result = racer.run()
    finally:
        release.set()
    # Direct's verified 700ms wins at once; slow PoW/Tor are abandoned
    # (reported early_exit), not waited out.
    assert time.monotonic() - started < 5
    assert result.winner == "direct" and result.ping_ms == 700
    assert result.reasons["pow"] == "early_exit"
    assert result.reasons["tor"] == "early_exit"
    assert any("ping=700ms probe_ms=16233 verified" in x for x in logs)
    assert any("early exit: direct at 700ms" in x for x in logs)


def test_verified_over_800_does_not_early_exit(tmp_path):
    probed = []
    racer = auto_mode.AutoRacer(
        connect=lambda e, lock="": None,
        probes=[_probe("xray", auto_mode.ProbeOutcome(900, "", 900, True),
                       probed),
                _probe("pow", auto_mode.ProbeOutcome(100, "", 500, True),
                       probed),
                _probe("tor", None, probed)],
        store=auto_mode.AutoStore(tmp_path / "a.json"),
        previous_engine="pow", network_key="net", lock_country="",
        operator_info={"class": "unknown", "label": "Unknown"})
    assert racer.run().winner == "pow"
    # Parallel: every engine was probed; fastest verified wins.
    assert set(probed) == {"xray", "pow", "tor"}


def test_unverified_slow_ping_still_races(tmp_path):
    probed = []
    racer = auto_mode.AutoRacer(
        connect=lambda e, lock="": None,
        probes=[_probe("xray", 900, probed), _probe("geph", 100, probed)],
        store=auto_mode.AutoStore(tmp_path / "a.json"),
        previous_engine="xray", network_key="net", lock_country="",
        operator_info={"class": "unknown", "label": "Unknown"})
    assert racer.run().winner == "geph"
    assert set(probed) == {"xray", "geph"}


def test_pow_direct_family_serialised_others_parallel(tmp_path):
    """PoW/Direct share the Aether family: never probed at the same
    instant; Xray overlaps with them."""
    probed = []
    state = {"active": set(), "overlap_family": False,
             "xray_overlapped": False}
    lock = threading.Lock()

    def mk(engine, ping):
        def fn(timeout, lock_country=""):
            with lock:
                if engine in ("pow", "direct") and \
                        state["active"] & {"pow", "direct"}:
                    state["overlap_family"] = True
                if engine == "xray" and state["active"]:
                    state["xray_overlapped"] = True
                state["active"].add(engine)
            time.sleep(0.2)
            with lock:
                state["active"].discard(engine)
            probed.append(engine)
            return ping
        return auto_mode.EngineProbe(engine=engine, probe=fn)

    racer = auto_mode.AutoRacer(
        connect=lambda e, lock="": None,
        probes=[mk("pow", 900), mk("direct", 950), mk("xray", 920)],
        store=auto_mode.AutoStore(tmp_path / "a.json"),
        previous_engine="pow", network_key="net", lock_country="DE",
        verify_exit=lambda _e: "DE",
        operator_info={"class": "irancell", "label": "Irancell"})
    # Locked outcomes need verified exit; plain pings fail the lock,
    # so this only asserts probe scheduling, via the lock error.
    try:
        racer.run()
    except auto_mode.AutoCountryLockError:
        pass
    assert set(probed) == {"pow", "direct", "xray"}
    assert not state["overlap_family"]
