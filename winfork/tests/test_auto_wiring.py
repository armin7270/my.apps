"""Auto race wiring: probe registration + race execution semantics."""
from __future__ import annotations

from uac_desktop import auto_mode


def test_default_probes_cover_panel_ssh_geph_tor():
    probes = {p.engine for p in auto_mode.default_probes()}
    # Panel/SSH/Geph/Tor are feature-detected in auto_mode itself;
    # Xray/Direct/PoW come from the parent via ``extra``.
    assert {"panel", "ssh", "geph", "tor"} <= probes
    extra = {name: auto_mode.EngineProbe(engine=name,
                                         probe=lambda _t: 10)
             for name in ("xray", "direct", "pow")}
    probes = [p.engine for p in auto_mode.default_probes(extra)]
    assert probes == list(auto_mode.ENGINE_ORDER)


def test_race_connects_winner_and_records(tmp_path):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    connected = []
    probes = [
        auto_mode.EngineProbe(engine="xray", probe=lambda _t: None),
        auto_mode.EngineProbe(engine="geph", probe=lambda _t: 90),
        auto_mode.EngineProbe(engine="direct", probe=lambda _t: 40),
    ]
    racer = auto_mode.AutoRacer(
        connect=connected.append, probes=probes, store=store,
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

    def connect(engine):
        attempts.append(engine)
        if engine == "geph":
            raise RuntimeError("boom")

    probes = [
        auto_mode.EngineProbe(engine="geph", probe=lambda _t: 300),
        auto_mode.EngineProbe(engine="tor", probe=lambda _t: 500),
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
        connect=attempts.append,
        probes=[auto_mode.EngineProbe(engine="geph",
                                      probe=lambda _t: None)],
        store=store, previous_engine="pow", network_key="net-3")
    assert racer.run().winner == "pow"
    assert attempts == ["pow"]


def test_unconfigured_probes_are_skipped(tmp_path):
    store = auto_mode.AutoStore(tmp_path / "auto.json")
    steps = []
    probes = [auto_mode.EngineProbe(
        engine="panel", probe=lambda _t: 10,
        is_configured=lambda: False)]
    racer = auto_mode.AutoRacer(
        connect=lambda engine: None, probes=probes, store=store,
        on_step=steps.append, previous_engine="xray",
        network_key="net-4")
    assert racer.run().winner == "xray"
    assert any(s.engine == "panel" and s.state == "skipped" for s in steps)
    # The race never publishes a Connected state.
    assert all(s.state != "connected" for s in steps)
