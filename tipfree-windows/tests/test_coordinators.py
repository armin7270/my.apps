"""Branch 6: proof, scans, stores, coordinators, Auto, facade."""
import http.server
import json
import os
import socket
import struct
import sys
import threading
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import pytest

from tipfree_windows import coordinators as coord_mod
from tipfree_windows import output, proof, scan
from tipfree_windows.adapter import ConnectRequest, EngineAdapter
from tipfree_windows.coordinators import (
    BaseCoordinator, EngineCoordinator, ScanOutcome,
    Session, TorCoordinator, geph_config, is_domestic, parse_geph_exits,
    psiphon_config)
from tipfree_windows.helpers import EngineError, sanitize_line
from tipfree_windows.owner import OwnerStore
from tipfree_windows.settings import Settings
from tipfree_windows.stores import EngineStore, RouteMemory


# ---------------------------------------------------------------- proof
def test_judge_exit_lock_rules():
    good = proof.TraceResult("185.220.1.1", "DE", 42)
    assert proof.judge_exit(good, "DE")[0]
    assert proof.judge_exit(good, None)[0]
    assert not proof.judge_exit(good, "US")[0]
    for country in ("T1", "", "D"):
        trace = proof.TraceResult("185.220.1.1", country, 42)
        assert not proof.judge_exit(trace, None)[0]
        assert not proof.judge_exit(trace, "DE")[0]
    assert not proof.judge_exit(proof.TraceResult("", "DE", 1), None)[0]
    parsed = proof.parse_trace("ip=1.2.3.4\nloc=ir\n", 12)
    assert (parsed.ip, parsed.country, parsed.ping_ms) == ("1.2.3.4", "IR", 12)


def test_proof_through_local_socks_and_trace_server():
    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            body = b"ip=185.220.1.9\nloc=DE\n"
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args):
            pass

    server = http.server.HTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    relay = coord_mod._SocksRelay(fragment=True)  # direct leg + split
    port = relay.start()
    try:
        trace = proof.fetch_trace_via_socks(
            port, 5, dest_host="127.0.0.1",
            dest_port=server.server_port, server_hostname="127.0.0.1",
            use_tls=False)
        assert trace.ip == "185.220.1.9" and trace.country == "DE"
        assert trace.ping_ms >= 0
        assert proof.socks_connect_probe(
            port, "127.0.0.1", server.server_port, timeout=3)
    finally:
        relay.stop()
        server.shutdown()


# ---------------------------------------------------------------- scans
def test_pow_peer_scan_second_sni_only_when_needed():
    candidates = [f"162.159.198.{2 + i * 5}" for i in range(24)]
    calls = []

    def prober(ip, sni, timeout):
        calls.append((ip, sni))
        if sni == "chatgpt.com":
            return 30.0 if ip == candidates[0] else None
        return 20.0 if ip == candidates[1] else None

    result = scan.scan_clean_peers(prober=prober, candidates=candidates)
    assert result.checked == 24 and len(result.accepted) == 2
    assert result.selected_peer == f"{candidates[1]}:443"
    assert result.selected_sni == "chess.com"
    assert any(sni == "chess.com" for _ip, sni in calls)

    calls.clear()

    def prober_many(ip, sni, timeout):
        calls.append(sni)
        return 10.0 if ip in candidates[:4] else None

    result = scan.scan_clean_peers(prober=prober_many,
                                   candidates=candidates)
    assert len(result.accepted) == 4
    assert set(calls) == {"chatgpt.com"}  # enough accepted: no 2nd SNI


def test_pow_peer_scan_cancel():
    cancel = threading.Event()
    cancel.set()
    with pytest.raises(scan.ScanCancelled):
        scan.scan_clean_peers(cancel=cancel,
                              prober=lambda *a: 1.0,
                              candidates=["1.1.1.1"])


def test_bridge_parse_dedupe_placeholder_and_ranking():
    fp = "A" * 40
    text = "\n".join([
        f"webtunnel 203.0.113.1:443 {fp} url=https://a.example.com/p1",
        f"webtunnel 203.0.113.1:443 {'B' * 40} url=https://a.example.com/p2",
        f"webtunnel [2001:db8:1::1]:443 {fp} url=https://b.example.com/",
        "obfs4 203.0.113.2:443 cert=x",
        "webtunnel broken",
    ])
    bridges = scan.parse_bridges(text)
    assert len(bridges) == 2
    assert bridges[0].fingerprint == "B" * 40  # last fingerprint wins
    assert bridges[0].path == "/p2"
    assert bridges[1].endpoint.startswith("192.0.2.")
    assert "[2001:db8:" not in bridges[1].line

    result = scan.scan_bridges(
        bridges * 2, warm_line=bridges[1].line,
        prober=lambda b, timeout: 5.0 if b.host.startswith("b.") else None)
    assert result.live and result.ranked[0].host.startswith("b.")


# ---------------------------------------------------------------- stores
def test_engine_stores_isolated_corrupt_and_route_memory(tmp_path):
    pow_store1 = EngineStore("pow", tmp_path / "pow1.json")
    tor = EngineStore("tor", tmp_path / "tor.json")
    pow_store1.update_status(phase="connected", selected="162.159.198.2:443")
    pow_store1.remember(selected_peer="162.159.198.2:443")
    assert EngineStore("pow", tmp_path / "pow1.json").status.phase \
        == "connected"
    assert tor.status.phase == "off" and not tor.memory

    bad = tmp_path / "geph.json"
    bad.write_text("{not json", encoding="utf-8")
    geph = EngineStore("geph", bad)
    assert geph.status.phase == "off"
    assert list(tmp_path.glob("geph.corrupt-*.json"))

    unknown = tmp_path / "pow.json"
    unknown.write_text(json.dumps({
        "engine": "pow",
        "settings": {"countries": ["DE"], "smuggled": True},
        "status": {"phase": "scan", "evil": 1},
        "memory": {}}), encoding="utf-8")
    pow_store = EngineStore("pow", unknown)
    assert pow_store.settings["countries"] == ["DE"]
    assert "smuggled" not in pow_store.settings

    memory = RouteMemory(EngineStore("auto", tmp_path / "auto.json"))
    for i in range(40):
        memory.store_route(f"net{i}", "DE", engine="tor",
                           exit_country="DE", ping_ms=10)
    assert len(memory.store.memory["routes"]) == 32
    assert memory.lookup("net39", "DE")["engine"] == "tor"
    assert memory.lookup("net39", "US") is None


# ------------------------------------------------------- engine contracts
def test_psiphon_config_and_notices(tmp_path, monkeypatch):
    monkeypatch.setenv("TIPFREE_DATA_DIR", str(tmp_path))
    config = psiphon_config(coord_mod.POW_STRATEGIES[0], 19001, 19002,
                            tmp_path, "DE")
    assert config["EgressRegion"] == "DE"
    assert config["UpstreamProxyURL"] == "socks5://127.0.0.1:19001"
    assert config["LocalSocksProxyPort"] == 19002
    assert "TLS-OSSH" in config["LimitTunnelProtocols"]

    outer = coord_mod.OuterCore(app_dir=tmp_path)
    pow_coord = coord_mod.PowCoordinator(
        outer, store=EngineStore("pow", tmp_path / "pow.json"))
    pow_coord._on_line('PSIPHON {"noticeType":"ListeningSocksProxyPort",'
                       '"data":{"port":19077}}')
    pow_coord._on_line('PSIPHON {"noticeType":"Tunnels","count":1}')
    pow_coord._on_line('PSIPHON {"noticeType":"ConnectedServerRegion",'
                       '"region":"DE"}')
    assert pow_coord._listening_port == 19077
    assert pow_coord._connected.is_set()
    assert pow_coord._region == "DE"
    pow_coord._on_line('PSIPHON {"noticeType":"Tunnels",'
                       '"data":{"count":0}}')
    assert not pow_coord._connected.is_set()


def test_geph_exits_config_and_secret_sanitizing(tmp_path):
    net_status = {"exits": {
        "a": ["x", {"country": "de", "city": "Frankfurt", "load": 0.2},
              {"category": "core", "allowed_levels": ["Free", "Plus"]}],
        "b": ["x", {"country": "US", "city": "NYC", "load": 0.1},
              {"category": "core", "allowed_levels": ["Plus"]}],
        "bad": ["x", {"country": "XXX"}],
    }}
    exits = parse_geph_exits(net_status)
    assert [(e.country, e.city) for e in exits] == [
        ("DE", "Frankfurt"), ("US", "NYC")]
    assert exits[0].allows(plus=False) and exits[0].allows(plus=True)
    assert not exits[1].allows(plus=False) and exits[1].allows(plus=True)

    config = geph_config("1234567890123456", "DE|Frankfurt", False,
                         19003, 19004, tmp_path / "cache")
    assert config["exit_constraint"] == {
        "country_city": ["DE", "Frankfurt"]}
    assert config["socks5_listen"] == "127.0.0.1:19003"
    assert sanitize_line("secret 1234567890123456 here",
                         "1234567890123456") == ""
    assert "1234567890123456" not in sanitize_line(
        "code 1234567890123456")


def test_tor_domestic_password_and_missing_bridges(tmp_path, monkeypatch):
    monkeypatch.setenv("TIPFREE_DATA_DIR", str(tmp_path))
    monkeypatch.delenv("TIPFREE_BIN_DIR", raising=False)
    assert is_domestic("www.digikala.com")
    assert is_domestic("example.ir")
    assert not is_domestic("example.com")
    hashed = coord_mod._hashed_control_password("test-password")
    assert hashed.startswith("16:") and len(hashed) > 60
    tor = TorCoordinator(store=EngineStore("tor", tmp_path / "tor.json"),
                         app_dir=tmp_path)
    with pytest.raises(EngineError) as exc:
        tor.scan(None, threading.Event())
    assert exc.value.code == "HELPER_MISSING"
    assert "tor-bridges-webtunnel.txt" in str(exc.value)


def test_outer_core_ownership_and_contract(tmp_path, monkeypatch):
    monkeypatch.setenv("TIPFREE_DATA_DIR", str(tmp_path))
    outer = coord_mod.OuterCore(app_dir=tmp_path)

    class FakeProc:
        running = True
        stopped = False

        def stop(self, timeout=3.0):
            self.stopped = True

    proc = FakeProc()
    outer._proc = proc
    outer._owners = {"pow", "tor"}
    outer.release("tor")       # race loser must not kill the winner
    assert not proc.stopped and outer._proc is proc
    outer.release("pow")
    assert proc.stopped and outer._proc is None

    class Result:
        returncode = 0
        stdout = "direct-config/1 " + "a" * 64 + "\n"

    monkeypatch.setattr(coord_mod.subprocess, "run",
                        lambda *a, **k: Result())
    outer._verify_contract(tmp_path / "uac-direct.exe")
    Result.stdout = "direct-config/9 nope\n"
    with pytest.raises(EngineError):
        outer._verify_contract(tmp_path / "uac-direct.exe")


# ---------------------------------------------------------------- facade
class FakeCoordinator(BaseCoordinator):
    def __init__(self, key, label, store, events, *, ping=100.0,
                 country="DE", ip="185.220.1.1", delay=0.0,
                 deliverable=None, resource_group=None,
                 network_decided=False, fail=None, traces=None):
        self.key = key
        self.label = label
        self.deliverable = deliverable
        self.resource_group = resource_group
        self.network_decided = network_decided
        super().__init__(store=store)
        self.events = events
        self.ping = ping
        self.country = country
        self.ip = ip
        self.delay = delay
        self.fail = fail
        self.traces = list(traces or [])
        self.alive = False
        self.stop_count = 0
        self.scan_count = 0

    def scan(self, lock, cancel):
        self.scan_count += 1
        self.events.append((self.key, "scan", time.monotonic()))
        if self.delay:
            time.sleep(self.delay)
        if cancel.is_set():
            raise EngineError(f"{self.label} cancelled", code="CANCELLED")
        if self.fail == "scan":
            raise EngineError(f"{self.label} scan failed",
                              code="SCAN_EMPTY")
        return ScanOutcome(10, 10, 3, f"{self.key}-selected", "ok")

    def start(self, outcome, lock, cancel):
        self.events.append((self.key, "start", time.monotonic()))
        if self.fail == "start":
            raise EngineError(
                f"{self.label} helper missing", code="HELPER_MISSING")
        self.alive = True
        self.session = Session(
            self.key, socks_port=19101,
            detail=f"{self.key} session")
        return self.session

    def probe_traffic(self, timeout=20.0):
        self.events.append((self.key, "traffic", time.monotonic()))
        return self.ping

    def prove_exit(self, timeout=20.0, retry=False):
        self.events.append((self.key, "exit", time.monotonic()))
        if self.traces:
            return self.traces.pop(0)
        return proof.TraceResult(self.ip, self.country, self.ping)

    def running(self):
        return self.session is not None and self.alive

    def stop(self):
        self.stop_count += 1
        self.events.append((self.key, "stop", time.monotonic()))
        self.alive = False
        super().stop()

    def helper_paths(self):
        return [Path("bin") / "uac-direct.exe"]


class FakeOutput:
    def __init__(self, events, fail_times=0,
                 fail_message="sing-box exited during startup"):
        self.events = events
        self.running = False
        self.requests = []
        self.fail_times = fail_times
        self.fail_message = fail_message

    def start(self, request):
        self.requests.append(request)
        self.events.append(("output", "start", time.monotonic()))
        if self.fail_times > 0:
            self.fail_times -= 1
            raise output.OutputError(self.fail_message)
        self.running = True
        return {"mode": request.mode}

    def stop(self):
        self.events.append(("output", "stop", time.monotonic()))
        self.running = False


class FakeKill:
    def __init__(self, events):
        self.events = events
        self.status = "off"
        self.last_error = ""

    @property
    def running(self):
        return self.status in ("connecting", "blocking", "tunnel")

    def start(self, allowed, connect_app=None):
        self.events.append(("kill", "start", time.monotonic()))
        self.connect_app = connect_app
        self.status = "connecting"
        return {"status": self.status}

    def begin_connect(self):
        self.events.append(("kill", "connect", time.monotonic()))
        self.status = "connecting"

    def seal_connected(self):
        self.events.append(("kill", "seal", time.monotonic()))
        self.status = "tunnel"

    def set_tunnel(self, allowed):
        self.events.append(
            ("kill", "tunnel" if allowed else "block", time.monotonic()))
        self.status = "tunnel" if allowed else "blocking"

    def stop(self):
        self.events.append(("kill", "stop", time.monotonic()))
        self.status = "off"


_counter = [0]


def make_facade(tmp_path, monkeypatch, specs=None, output_fake=None,
                kill_fake=None, on_death=None, on_heal=None,
                heal_backoff=(0.05, 0.05, 0.05)):
    _counter[0] += 1
    root = tmp_path / f"case{_counter[0]}"
    root.mkdir(parents=True)
    monkeypatch.setenv("TIPFREE_DATA_DIR", str(root / "data"))
    monkeypatch.delenv("TIPFREE_BIN_DIR", raising=False)
    bin_dir = root / "bin"
    bin_dir.mkdir()
    for name in ("sing-box.exe", "uac-direct.exe", "uac-psiphon.exe",
                 "tor.exe", "lyrebird.exe", "geph5-client.exe"):
        (bin_dir / name).write_bytes(b"fake")
    events = []
    defaults = {
        "pow": dict(label="TIP PoW",
                    deliverable=frozenset(coord_mod.POW_COUNTRIES),
                    resource_group="warp-outer"),
        "tor": dict(label="Tor+WebTunnel"),
        "geph": dict(label="Geph"),
    }
    coordinators = {}
    for key, spec in defaults.items():
        merged = dict(spec)
        merged.update((specs or {}).get(key, {}))
        coordinators[key] = FakeCoordinator(
            key, merged.pop("label"),
            EngineStore(key, root / f"{key}.json"), events, **merged)
    facade = EngineCoordinator(
        output_manager=output_fake or FakeOutput(events),
        kill_manager=kill_fake or FakeKill(events),
        coordinators=coordinators, app_dir=root,
        owner_store=OwnerStore(root / "owner.json"),
        on_death=on_death, on_heal=on_heal,
        heal_backoff=heal_backoff)
    return facade, events, coordinators


def settings_for(engine="pow", **kw):
    base = dict(engine=engine, connection_mode="tun", kill_switch=True,
                country="auto", country_lock=False, gateway_lan=False,
                proxy_port=10808)
    base.update(kw)
    return Settings(**base)


def event_names(events):
    return [(who, what) for who, what, _at in events]


def test_manual_connect_order_and_disconnect(tmp_path, monkeypatch):
    facade, events, coords = make_facade(tmp_path, monkeypatch)
    steps = []
    result = facade.connect(settings_for("pow"), steps.append)
    assert result.engine == "pow" and result.exit_country == "DE"
    assert steps == ["scan", "engine", "traffic", "exit", "output"]
    names = event_names(events)
    assert names.index(("kill", "start")) < names.index(("pow", "scan"))
    assert names.index(("pow", "exit")) < names.index(("output", "start"))
    assert names.index(("output", "start")) < names.index(("kill", "seal"))
    assert facade.kill_switch_status() == "tunnel"
    assert coords["pow"].store.status.phase == "connected"
    facade.disconnect()
    names = event_names(events)
    assert names[-3:] == [("pow", "stop"), ("output", "stop"),
                          ("kill", "stop")]
    assert facade.kill_switch_status() == "off"
    assert facade.active is None


def test_wrong_country_cleanup_releases_kill_switch(tmp_path, monkeypatch):
    """3.2.0 device log: after every connect error the guard stayed
    armed, DNS died and the whole connection looked dead. A failed
    attempt must hand the internet back immediately."""
    facade, events, coords = make_facade(
        tmp_path, monkeypatch,
        specs={"tor": dict(country="US")})
    with pytest.raises(EngineError) as exc:
        facade.connect(settings_for("tor", country="DE",
                                    country_lock=True),
                       lambda step: None)
    assert exc.value.code == "EXIT_REJECTED"
    assert coords["tor"].session is None and coords["tor"].stop_count >= 1
    assert not facade.output.running
    assert facade.kill_switch_status() == "off"
    assert event_names(events)[-1] == ("kill", "stop")


def test_lock_prefilter_before_arming(tmp_path, monkeypatch):
    facade, events, coords = make_facade(tmp_path, monkeypatch)
    # Exact 3.2.0 device case: TIP PoW + TR lock.
    with pytest.raises(EngineError) as exc:
        facade.connect(settings_for("pow", country="TR",
                                    country_lock=True),
                       lambda step: None)
    assert exc.value.code == "LOCK_UNDELIVERABLE"
    assert "نمی‌تواند خروجی TR بدهد" in str(exc.value)
    assert coords["pow"].scan_count == 0
    # Preflight runs BEFORE arming: the network was never touched.
    assert not [e for e in event_names(events) if e[0] == "kill"]
    assert facade.kill_switch_status() == "off"


def test_auto_fast_win_and_loser_cleanup(tmp_path, monkeypatch):
    facade, _events, coords = make_facade(
        tmp_path, monkeypatch,
        specs={"pow": dict(ping=100, delay=0.02),
               "tor": dict(ping=50, delay=0.4),
               "geph": dict(ping=60, delay=0.4)})
    result = facade.connect(settings_for("auto"), lambda step: None)
    assert result.engine == "pow"  # fast proof wins immediately
    facade.disconnect()
    assert set(coords) == {"pow", "tor", "geph"}


def test_auto_slow_window_lowest_proven_ping(tmp_path, monkeypatch):
    facade, _events, coords = make_facade(
        tmp_path, monkeypatch,
        specs={"pow": dict(ping=200),
               "tor": dict(ping=100),
               "geph": dict(ping=50, delay=0.15)})
    facade.auto_store.settings.update(
        {"fast_ping_ms": 10, "race_window_mid_s": 0.4,
         "race_window_s": 0.4})
    result = facade.connect(settings_for("auto"), lambda step: None)
    assert result.engine == "geph" and result.ping_ms == 50
    assert coords["tor"].session is None
    assert coords["pow"].session is None
    remembered = facade.memory.lookup(
        coord_mod.network_fingerprint(), None)
    assert remembered and remembered["engine"] == "geph"
    facade.disconnect()


def test_auto_lock_prefilter_and_parallel_race(tmp_path, monkeypatch):
    # PoW cannot deliver TR: visible prefilter, no scan; Tor/Geph race.
    facade, _events, coords = make_facade(
        tmp_path, monkeypatch,
        specs={"tor": dict(ping=90, country="TR"),
               "geph": dict(fail="scan")})
    facade.auto_store.settings.update(
        {"fast_ping_ms": 10, "race_window_mid_s": 0.5,
         "race_window_s": 0.5})
    result = facade.connect(
        settings_for("auto", country="TR", country_lock=True),
        lambda step: None)
    assert coords["pow"].scan_count == 0
    assert coords["pow"].store.status.phase == "error"
    assert result.engine == "tor"
    facade.disconnect()


def test_engine_switch_collects_previous(tmp_path, monkeypatch):
    facade, events, coords = make_facade(tmp_path, monkeypatch)
    facade.connect(settings_for("pow"), lambda step: None)
    facade.connect(settings_for("tor"), lambda step: None)
    names = event_names(events)
    assert names.index(("pow", "stop")) < names.index(("tor", "scan"))
    assert coords["pow"].session is None
    assert facade.active.key == "tor"
    facade.disconnect()


def test_death_monitor_seals_kill_switch(tmp_path, monkeypatch):
    # Death with no heal possible (engine keeps failing): guard
    # seals immediately and stays sealed after heal exhaustion.
    deaths = []
    facade, _events, coords = make_facade(
        tmp_path, monkeypatch, on_death=deaths.append,
        specs={"tor": dict(fail="scan")})
    # first connect must succeed: clear the failure, then re-arm it
    coords["tor"].fail = None
    facade.connect(settings_for("tor"), lambda step: None)
    assert facade.kill_switch_status() == "tunnel"
    coords["tor"].fail = "scan"
    coords["tor"].alive = False
    deadline = time.monotonic() + 6
    while not deaths and time.monotonic() < deadline:
        time.sleep(0.05)
    assert deaths
    assert facade.kill_switch_status() == "blocking"
    facade.disconnect()
    assert facade.kill_switch_status() == "off"


def test_self_heal_reconnects_same_engine_lock_mode(tmp_path,
                                                    monkeypatch):
    heals = []
    facade, events, coords = make_facade(
        tmp_path, monkeypatch, on_heal=heals.append,
        specs={"pow": dict(country="US")})
    facade.connect(settings_for("pow", country="US",
                                country_lock=True),
                   lambda step: None)
    assert facade.active.key == "pow"
    coords["pow"].alive = False  # engine dies while connected
    deadline = time.monotonic() + 6
    while not any(h["phase"] == "reconnected" for h in heals) \
            and time.monotonic() < deadline:
        time.sleep(0.05)
    phases = [h["phase"] for h in heals]
    assert phases[0] == "reconnecting"
    assert "reconnected" in phases
    assert facade.active is not None and facade.active.key == "pow"
    assert facade.kill_switch_status() == "tunnel"
    # Kill Switch never fully stopped during healing (no leak window)
    assert ("kill", "stop") not in event_names(events)
    facade.disconnect()
    assert facade.kill_switch_status() == "off"


def test_manual_disconnect_never_self_heals(tmp_path, monkeypatch):
    heals = []
    facade, _events, coords = make_facade(
        tmp_path, monkeypatch, on_heal=heals.append)
    facade.connect(settings_for("tor"), lambda step: None)
    facade.disconnect()
    coords["tor"].alive = False
    time.sleep(0.4)
    assert heals == []
    assert facade.active is None


def test_self_heal_cancelled_by_user_disconnect(tmp_path,
                                                monkeypatch):
    heals = []
    facade, _events, coords = make_facade(
        tmp_path, monkeypatch, on_heal=heals.append,
        heal_backoff=(30.0, 30.0))
    facade.connect(settings_for("tor"), lambda step: None)
    coords["tor"].alive = False
    time.sleep(1.3)  # monitor notices, heal waits in backoff
    facade.disconnect()
    time.sleep(0.3)
    assert not any(h["phase"] == "reconnected" for h in heals)
    assert facade.active is None
    assert facade.kill_switch_status() == "off"


def test_h3_diagnostic_log_throttled(tmp_path):
    lines = []
    outer = coord_mod.OuterCore(log=lines.append, app_dir=tmp_path)
    for i in range(50):
        outer._on_line(json.dumps(
            {"type": "log",
             "message": f"H3 diagnostic: peer carrier H2 tx={i}"}))
    diag = [l for l in lines if "H3 diagnostic" in l]
    assert len(diag) == 1  # first only; rest suppressed for 60s
    assert "tx=49" in outer._diag_latest  # latest kept for diagnosis
    outer._diag_last_logged = 0.0
    outer._on_line(json.dumps(
        {"type": "log", "message": "H3 diagnostic: peer tx=99"}))
    diag = [l for l in lines if "H3 diagnostic" in l]
    assert len(diag) == 2 and "suppressed" in diag[1]


def test_tun_repair_ladder_and_no_retry_on_missing_helper(
        tmp_path, monkeypatch):
    events = []
    output_fake = FakeOutput(events, fail_times=1)
    facade, _events, _coords = make_facade(
        tmp_path, monkeypatch, output_fake=output_fake)
    facade.connect(settings_for("pow"), lambda step: None)
    assert [(r.stack, r.mtu) for r in output_fake.requests] == [
        ("mixed", 1400), ("gvisor", 1280)]
    facade.disconnect()

    events2 = []
    output_fake2 = FakeOutput(
        events2, fail_times=5,
        fail_message="sing-box helper is not packaged in bin/")
    facade2, _e2, _c2 = make_facade(
        tmp_path, monkeypatch, output_fake=output_fake2)
    with pytest.raises(output.OutputError):
        facade2.connect(settings_for("pow"), lambda step: None)
    assert len(output_fake2.requests) == 1  # ladder cannot fix missing bin
    facade2.disconnect()


def test_missing_helper_engine_honest_others_still_work(
        tmp_path, monkeypatch):
    facade, _events, coords = make_facade(
        tmp_path, monkeypatch, specs={"tor": dict(fail="start")})
    with pytest.raises(EngineError) as exc:
        facade.connect(settings_for("tor"), lambda step: None)
    assert exc.value.code == "HELPER_MISSING"
    assert coords["tor"].store.status.phase == "error"
    facade.disconnect()
    result = facade.connect(settings_for("pow"), lambda step: None)
    assert result.engine == "pow"
    facade.disconnect()


def test_adapter_delegates_to_coordinator(tmp_path, monkeypatch):
    facade, _events, _coords = make_facade(tmp_path, monkeypatch)
    adapter = EngineAdapter(facade)
    steps = []
    result = adapter.connect(
        ConnectRequest("pow", "tun", "auto", False, True, True,
                       "bypass", 10808),
        steps.append, settings=settings_for("pow"))
    assert result.engine == "pow"
    assert adapter.kill_switch_status() == "tunnel"
    assert adapter.engine_status("pow")["phase"] == "connected"
    adapter.disconnect()
    assert adapter.kill_switch_status() == "off"


def test_every_engine_bootstraps_in_connect_phase_then_seals(
        tmp_path, monkeypatch):
    """3.2.0 device bug regression, all engines incl. Auto.

    Kill Switch must arm in CONNECTING phase before any scan (so the
    in-process bootstrap is not sealed shut) and seal only after the
    TUN output starts (proof already done by then).
    """
    for engine in ("pow", "tor", "geph", "auto"):
        facade, events, _coords = make_facade(tmp_path, monkeypatch)
        facade.connect(settings_for(engine), lambda step: None)
        names = event_names(events)
        first_scan = min(names.index((key, "scan")) for key in
                         ("pow", "tor", "geph") if (key, "scan") in names)
        assert names.index(("kill", "start")) < first_scan, engine
        assert names.index(("output", "start")) < names.index(
            ("kill", "seal")), engine
        assert facade.kill_switch_status() == "tunnel", engine
        facade.disconnect()
        assert facade.kill_switch_status() == "off", engine


def test_retry_after_failure_rearms_cleanly(tmp_path, monkeypatch):
    facade, events, _coords = make_facade(
        tmp_path, monkeypatch,
        specs={"tor": dict(country="US")})
    with pytest.raises(EngineError):
        facade.connect(settings_for("tor", country="DE",
                                    country_lock=True),
                       lambda step: None)
    # Failure released the guard; retry re-arms from scratch and a
    # manual engine bootstraps and seals normally.
    assert facade.kill_switch_status() == "off"
    facade.connect(settings_for("pow"), lambda step: None)
    assert event_names(events).count(("kill", "start")) == 2
    assert facade.kill_switch_status() == "tunnel"
    facade.disconnect()
    assert facade.kill_switch_status() == "off"


def test_progress_logs_exactly_once():
    """3.2.0 device log printed every scan line twice."""
    logs, details = [], []

    class _Coord(coord_mod.BaseCoordinator):
        key = "pow"
        label = "TIP PoW"

    coord = _Coord(
        log=logs.append, detail=lambda k, m: details.append((k, m)),
        store=EngineStore("pow", Path("/tmp") / "pow-log-test.json"))
    coord.progress("PoW scan 48/48 accepted=0")
    assert logs == ["[pow] PoW scan 48/48 accepted=0"]
    assert details == [("pow", "PoW scan 48/48 accepted=0")]
    ui_source = (Path(__file__).resolve().parent.parent
                 / "tipfree_windows" / "ui.py").read_text(encoding="utf-8")
    handler = ui_source.split("def _on_connect_detail")[1].split(
        "def ")[0]
    assert "log.add" not in handler


# ------------------------------------------------- 3.2.2 device-log fixes
def test_every_failure_path_releases_kill_switch(tmp_path, monkeypatch):
    """Scan/start/output/Auto failures all restore the internet."""
    # scan failure (accepted=0 class from the device log)
    facade, _e, _c = make_facade(
        tmp_path, monkeypatch, specs={"pow": dict(fail="scan")})
    with pytest.raises(EngineError):
        facade.connect(settings_for("pow"), lambda step: None)
    assert facade.kill_switch_status() == "off"

    # engine start failure
    facade, _e, _c = make_facade(
        tmp_path, monkeypatch, specs={"tor": dict(fail="start")})
    with pytest.raises(EngineError):
        facade.connect(settings_for("tor"), lambda step: None)
    assert facade.kill_switch_status() == "off"

    # output/TUN failure after proof (repair ladder exhausted)
    events = []
    facade, _e, _c = make_facade(
        tmp_path, monkeypatch,
        output_fake=FakeOutput(events, fail_times=99))
    with pytest.raises(output.OutputError):
        facade.connect(settings_for("pow"), lambda step: None)
    assert facade.kill_switch_status() == "off"
    assert not facade.output.running

    # Auto: every engine fails
    facade, _e, _c = make_facade(
        tmp_path, monkeypatch,
        specs={key: dict(fail="scan") for key in
               ("pow", "tor", "geph")})
    with pytest.raises(EngineError) as exc:
        facade.connect(settings_for("auto"), lambda step: None)
    assert exc.value.code == "AUTO_FAILED"
    assert facade.kill_switch_status() == "off"


def test_cancel_during_connect_releases_kill_switch(tmp_path, monkeypatch):
    facade, _e, _c = make_facade(
        tmp_path, monkeypatch, specs={"tor": dict(delay=0.6)})
    errors = []

    def run():
        try:
            facade.connect(settings_for("tor"), lambda step: None)
        except BaseException as exc:  # noqa: BLE001 - asserted below
            errors.append(exc)

    thread = threading.Thread(target=run)
    thread.start()
    time.sleep(0.15)
    facade.disconnect("user cancel")
    thread.join(timeout=5)
    assert not thread.is_alive()
    assert errors and getattr(errors[0], "code", "") == "CANCELLED"
    assert facade.kill_switch_status() == "off"


def test_death_seal_survives_until_disconnect_or_retry(
        tmp_path, monkeypatch):
    """Connected engine death self-heals under the seal (no leak);
    an impossible manual retry releases it instead of trapping the
    machine offline."""
    heals = []
    facade, _e, coords = make_facade(
        tmp_path, monkeypatch, on_heal=heals.append)
    facade.connect(settings_for("tor"), lambda step: None)
    coords["tor"].alive = False
    deadline = time.monotonic() + 6
    while not any(h["phase"] == "reconnected" for h in heals) \
            and time.monotonic() < deadline:
        time.sleep(0.05)
    assert any(h["phase"] == "reconnected" for h in heals)
    assert facade.kill_switch_status() == "tunnel"
    with pytest.raises(EngineError) as exc:
        facade.connect(settings_for("pow", country="TR",
                                    country_lock=True),
                       lambda step: None)
    assert exc.value.code == "LOCK_UNDELIVERABLE"
    assert facade.kill_switch_status() == "off"


def test_engine_store_concurrent_saves_never_raise(tmp_path):
    """Scan progress fires from thread pools; concurrent
    saves to one file must not collide on a shared tmp name."""
    file = tmp_path / "pow.json"
    stores = [EngineStore("pow", file) for _ in range(3)]
    errors = []

    def hammer(store, n):
        try:
            for i in range(40):
                store.update_status(detail=f"scan {n}-{i}",
                                    checked=i)
                store.remember(selected_peer=f"10.0.0.{n}:443")
        except BaseException as exc:  # noqa: BLE001 - asserted below
            errors.append(exc)

    threads = [threading.Thread(target=hammer, args=(s, n))
               for n, s in enumerate(stores)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=10)
    assert not errors
    data = json.loads(file.read_text(encoding="utf-8"))
    assert data["engine"] == "pow"
    assert not list(tmp_path.glob("*.tmp"))


def test_engine_store_save_survives_winerror32(tmp_path, monkeypatch):
    """A sharing violation on rename retries, then gives up quietly;
    persistence failure never kills the connect with a raw error."""
    file = tmp_path / "pow.json"
    store = EngineStore("pow", file)
    real_replace = Path.replace
    attempts = {"n": 0}

    def flaky(self, target):
        attempts["n"] += 1
        if attempts["n"] <= 2:
            raise PermissionError(32, "being used by another process")
        return real_replace(self, target)

    monkeypatch.setattr(Path, "replace", flaky)
    store.update_status(detail="race done")
    assert json.loads(file.read_text(encoding="utf-8"))["status"][
        "detail"] == "race done"

    def always_locked(self, target):
        raise PermissionError(32, "being used by another process")

    monkeypatch.setattr(Path, "replace", always_locked)
    store.update_status(detail="still fine")  # must not raise
    assert not list(tmp_path.glob("*.tmp"))
