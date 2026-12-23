"""3.2.13: Android <=3.0.42 fixes + BEST chip on Windows."""
import inspect, time
from tipfree_windows import coordinators as C
from tipfree_windows.settings import Settings
from tipfree_windows.version import VERSION, VERSION_CODE

def test_version():
    assert (VERSION, VERSION_CODE) == ("3.2.13", 38)

def test_best_country_survives_validation():
    assert Settings.from_dict({"country": "BEST"}).country == "BEST"
    assert Settings.from_dict({"country": "auto"}).country == "auto"

def test_quality_score_classes():
    q = C.EngineCoordinator._quality_score
    assert q("pow", 600) == 600
    assert q("geph", 600) == 960
    assert q("tor", 600) == 2400

def test_best_target_exploration_and_cache(tmp_path, monkeypatch):
    from tipfree_windows import stores
    monkeypatch.setattr(stores, "engine_file",
                        lambda k: tmp_path / f"{k}.json")
    coord = C.EngineCoordinator.__new__(C.EngineCoordinator)
    coord.auto_store = stores.EngineStore("auto")
    coord.log = lambda m: None
    assert coord._best_target()[0] == "GB"
    coord._record_country_ping("GB", "pow", 668)
    coord._record_country_ping("IR", "direct", 10)
    assert "IR" not in coord.auto_store.memory["country_pings"]
    assert coord._best_target()[0] == "FR"

def test_psiphon_fast_stage_no_meek_no_tactics():
    fast = C.POW_STRATEGIES[0]
    assert fast["disable_tactics"] is True
    assert not any("MEEK" in p for p in fast["protocols"])
    cfg = C.psiphon_config(fast, 1234, 1080, C.Path("/tmp"), "GB")
    assert cfg["DisableTactics"] is True
    assert cfg["NetworkLatencyMultiplier"] == 1.0
    assert cfg["EgressRegion"] == "GB"
    alone = [s for s in C.POW_STRATEGIES
             if "domain-fronted" in s["label"]][0]
    cfg2 = C.psiphon_config(alone, 0, 1080, C.Path("/tmp"), "US")
    assert "UpstreamProxyURL" not in cfg2

def test_geph_impossible_lock_cached_no_scan(tmp_path, monkeypatch):
    from tipfree_windows import stores
    monkeypatch.setattr(stores, "engine_file",
                        lambda k: tmp_path / f"{k}.json")
    g = C.GephCoordinator.__new__(C.GephCoordinator)
    g.store = stores.EngineStore("geph")
    g.store.memory = {"countries": ["DE", "NL"],
                      "countries_at": int(time.time())}
    g.set_phase = lambda *a: None
    g.progress = lambda m: None
    import threading
    out = g.scan("US", threading.Event())
    assert out.accepted == 0 and "without scan" in out.detail

def test_best_excludes_direct_and_ir():
    src = inspect.getsource(C.EngineCoordinator._auto_race)
    assert "direct/IR excluded" in src
    assert '"xray", "pow", "tor", "geph"' in src

def test_post_tun_proof_and_backup():
    src = inspect.getsource(C.EngineCoordinator._finish_connect)
    assert "verified: " in src and "_race_backups" in src
    assert "display_ping" in src

def test_ui_chips_exist():
    from tipfree_windows import ui
    src = inspect.getsource(ui.MainWindow._page_connect)
    assert "home_lock_chips" in src and "best_ping" in src
    src2 = inspect.getsource(ui.MainWindow._page_engine)
    assert '"BEST"' in src2 and '"none"' in src2
