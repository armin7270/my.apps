"""Auto race wiring: probe registration + race execution semantics."""
from __future__ import annotations

from uac_desktop import auto_mode


def test_default_probes_cover_panel_ssh_geph_tor():
    probes = {p.engine for p in auto_mode.default_probes()}
    # Panel/SSH/Geph/Tor are feature-detected in auto_mode itself;
    # Xray/Direct/PoW come from the parent via ``extra``.
    assert {"panel", "ssh", "geph", "tor"} <= probes
    extra = {name: auto_mode.EngineProbe(engine=name,
                                         probe=lambda _t, _lock='': 10)
             for name in ("xray", "direct", "pow")}
    probes = [p.engine for p in auto_mode.default_probes(extra)]
    assert probes == list(auto_mode.ENGINE_ORDER)


def test_race_connects_winner_and_records(tmp_path):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    connected = []
    probes = [
        auto_mode.EngineProbe(engine="xray", probe=lambda _t, _lock='': None),
        auto_mode.EngineProbe(engine="geph", probe=lambda _t, _lock='': 90),
        auto_mode.EngineProbe(engine="direct", probe=lambda _t, _lock='': 40),
    ]
    racer = auto_mode.AutoRacer(
        connect=lambda e, _lock='': connected.append(e), probes=probes, store=store,
        previous_engine="xray", network_key="net-1")
    result = racer.run()
    # 90ms is under the early-exit bar, so Direct is never probed.
    assert result.winner == "geph"
    assert connected == ["geph"]
    assert store.cached_winner("net-1") == "geph"
    assert store.last_real_engine == "geph"


def test_race_fallback_and_all_fail(tmp_path):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    attempts = []

    def connect(engine, _lock=''):
        attempts.append(engine)
        if engine == "geph":
            raise RuntimeError("boom")

    probes = [
        auto_mode.EngineProbe(engine="geph", probe=lambda _t, _lock='': 400),
        auto_mode.EngineProbe(engine="tor", probe=lambda _t, _lock='': 500),
    ]
    racer = auto_mode.AutoRacer(
        connect=connect, probes=probes, store=store,
        previous_engine="xray", network_key="net-2")
    result = racer.run()
    assert result.winner == "tor"
    assert attempts == ["geph", "tor"]

    # Every probe fails -> previous engine is tried, never a fake win.
    attempts.clear()
    racer = auto_mode.AutoRacer(
        connect=lambda e, _lock='': attempts.append(e),
        probes=[auto_mode.EngineProbe(engine="geph",
                                      probe=lambda _t, _lock='': None)],
        store=store, previous_engine="pow", network_key="net-3")
    assert racer.run().winner == "pow"
    assert attempts == ["pow"]


def test_unconfigured_probes_are_skipped(tmp_path):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    steps = []
    probes = [auto_mode.EngineProbe(
        engine="panel", probe=lambda _t, _lock='': 10,
        is_configured=lambda: False)]
    racer = auto_mode.AutoRacer(
        connect=lambda engine, _lock='': None, probes=probes, store=store,
        on_step=steps.append, previous_engine="xray",
        network_key="net-4")
    assert racer.run().winner == "xray"
    assert any(s.engine == "panel" and s.state == "skipped" for s in steps)
    # The race never publishes a Connected state.
    assert all(s.state != "connected" for s in steps)


# -- country lock -------------------------------------------------------

def test_lock_store_and_winner_keying(tmp_path):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    assert store.locked_country == ""
    store.set_locked_country("de")
    assert store.locked_country == "DE"
    store.record_winner("net", "geph", 90, "DE")
    assert store.cached_winner("net", "DE") == "geph"
    # Changing the lock never reuses a wrong-country winner.
    assert store.cached_winner("net", "NL") is None
    assert store.cached_winner("net", "") is None
    info = store.winner_info("net", "DE")
    assert info["engine"] == "geph" and info["ping_ms"] == 90
    store.clear_winner("net", "DE")
    assert store.cached_winner("net", "DE") is None
    store.set_locked_country("")
    assert store.locked_country == ""


def test_lock_race_rejects_wrong_country_probe(tmp_path):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    connected = []
    probes = [
        # Fast but wrong country: must be rejected under the lock.
        auto_mode.EngineProbe(engine="xray",
                              probe=lambda _t, _l="": (50, "NL")),
        # Unverifiable exit under lock: also rejected.
        auto_mode.EngineProbe(engine="geph", probe=lambda _t, _l="": 60),
        auto_mode.EngineProbe(engine="direct",
                              probe=lambda _t, _l="": (900, "DE")),
    ]
    racer = auto_mode.AutoRacer(
        connect=lambda e, _l="": connected.append(e), probes=probes,
        store=store, previous_engine="xray", network_key="net-lock",
        lock_country="DE", verify_exit=lambda _e: "DE")
    result = racer.run()
    assert result.winner == "direct" and connected == ["direct"]
    assert result.exit_country == "DE"
    assert store.cached_winner("net-lock", "DE") == "direct"
    race = store.last_race()
    assert race["winner"] == "direct" and race["lock"] == "DE"
    assert race["results"]["direct"]["exit_country"] == "DE"


def test_lock_total_failure_is_honest(tmp_path):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    connected = []
    probes = [auto_mode.EngineProbe(
        engine="geph", probe=lambda _t, _l="": (80, "NL"))]
    racer = auto_mode.AutoRacer(
        connect=lambda e, _l="": connected.append(e), probes=probes,
        store=store, previous_engine="tor", network_key="net-lock2",
        lock_country="DE", verify_exit=lambda _e: "NL")
    try:
        racer.run()
        raise AssertionError("expected AutoCountryLockError")
    except auto_mode.AutoCountryLockError as exc:
        assert "DE" in str(exc) and "آلمان" in str(exc)
    # Under a lock the unprobed previous engine is never tried (that
    # was the SSH-labelled hang) — fail honestly, connect nothing.
    assert connected == []


def test_lock_post_connect_mismatch_tears_down(tmp_path):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    cleaned = []
    probes = [
        auto_mode.EngineProbe(engine="geph",
                              probe=lambda _t, _l="": (900, "DE")),
        auto_mode.EngineProbe(engine="tor",
                              probe=lambda _t, _l="": (950, "DE")),
    ]
    exits = {"geph": "NL", "tor": "DE"}  # geph lied/moved after probe
    racer = auto_mode.AutoRacer(
        connect=lambda e, _l="": None, probes=probes, store=store,
        previous_engine="xray", network_key="net-lock3",
        lock_country="DE", verify_exit=lambda e: exits[e],
        cleanup=lambda: cleaned.append(True))
    result = racer.run()
    assert result.winner == "tor" and cleaned


def test_country_catalogue_labels():
    assert auto_mode.country_name("DE", "fa") == "آلمان"
    assert auto_mode.country_name("NL", "en") == "Netherlands"
    assert auto_mode.country_flag("DE") == "🇩🇪"
    assert "هر کشوری" in auto_mode.country_label("", "fa")
    codes = [c for c, _en, _fa in auto_mode.COUNTRIES]
    assert len(codes) == len(set(codes)) and "DE" in codes
