"""3.2.12: Android 3.0.38/39 stability patterns present in Windows."""
import inspect
from tipfree_windows import coordinators as C
from tipfree_windows.version import VERSION, VERSION_CODE

def test_version():
    assert (VERSION, VERSION_CODE) == ("3.2.12", 37)

def test_cancelled_loser_not_last_error():
    src = inspect.getsource(C.EngineCoordinator._run_engine)
    assert 'exc.code == "CANCELLED"' in src and 'last_error=""' in src

def test_auto_window_capped():
    src = inspect.getsource(C.EngineCoordinator._auto_race)
    assert "min(8.0" in src and "2500" in src

def test_psiphon_local_proxy_error_ignored():
    p = C.PowCoordinator.__new__(C.PowCoordinator)
    import threading
    p._connected = threading.Event(); p._connected.set()
    p._listening_port = 0; p._region = ""; p._diagnostic = ""
    p.progress = lambda m: None
    p._on_line('PSIPHON {"noticeType":"LocalProxyError","data":{}}')
    assert p._connected.is_set()

def test_post_tun_warm_delayed_short():
    src = inspect.getsource(C.EngineCoordinator._post_connect_warm)
    assert "time.sleep(3.0)" in src and "timeout=8.0" in src

def test_tor_live_bridge_cache():
    src = inspect.getsource(C.TorCoordinator.scan)
    assert "live_bridges" in src
