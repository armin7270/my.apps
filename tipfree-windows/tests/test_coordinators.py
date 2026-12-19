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
    BaseCoordinator, EngineCoordinator, GameDnsCoordinator, ScanOutcome,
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


def test_dns_wire_and_local_udp_probe():
    packet = proof.dns_query_packet(0x1234, "example.com")
    assert packet[:2] == b"\x12\x34" and b"example" in packet
    answer = struct.pack("!HHHHHH", 0x1234, 0x8180, 1, 1, 0, 0) + b"\x00" * 16
    assert proof.dns_answer_ok(answer, 0x1234)
    assert not proof.dns_answer_ok(answer, 0x9999)

    # Local UDP may be blocked in some sandboxes; drive dns_probe's
    # real wire code through a fake datagram socket instead.
    sent = {}

    class FakeUdp:
        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

        def settimeout(self, timeout):
            sent["timeout"] = timeout

        def sendto(self, data, addr):
            sent["data"] = data
            sent["addr"] = addr

        def recvfrom(self, size):
            qid = struct.unpack("!H", sent["data"][:2])[0]
            reply = struct.pack("!HHHHHH", qid, 0x8180, 1, 1, 0, 0)
            return reply + sent["data"][12:], sent["addr"]

    original = proof.socket.socket
    proof.socket.socket = lambda *a, **k: FakeUdp()
    try:
        ms = proof.dns_probe("10.202.10.10", "example.com", 2)
    finally:
        proof.socket.socket = original
    assert ms is not None and ms >= 0
    assert sent["addr"] == ("10.202.10.10", 53)
    assert b"example" in sent["data"]


# ---------------------------------------------------------------- scans
def test_clean_scan_second_sni_only_when_needed():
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


def test_clean_scan_cancel():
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


def test_dns_race_cost_and_failures():
    servers = [scan.DnsServer("10.0.0.1", "fast-flaky", "x"),
               scan.DnsServer("10.0.0.2", "steady", "x"),
               scan.DnsServer("10.0.0.3", "dead", "x")]

    def query(ip, domain, timeout):
        if ip.endswith(".1"):
            return 10.0 if domain == "a.example" else None
        if ip.endswith(".2"):
            return 50.0
        return None

    ranked = scan.race_dns(servers, ["a.example", "b.example"],
                           query=query)
    assert [r.server.ip for r in ranked] == ["10.0.0.2", "10.0.0.1"]
    assert ranked[0].median_ms == 50.0


# ---------------------------------------------------------------- stores
def test_engine_stores_isolated_corrupt_and_route_memory(tmp_path):
    direct = EngineStore("direct", tmp_path / "direct.json")
    tor = EngineStore("tor", tmp_path / "tor.json")
    direct.update_status(phase="connected", selected="162.159.198.2:443")
    direct.remember(selected_peer="162.159.198.2:443")
    assert EngineStore("direct", tmp_path / "direct.json").status.phase \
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
    outer._owners = {"direct", "pow"}
    outer.release("pow")       # race loser must not kill the winner
    assert not proc.stopped and outer._proc is proc
    outer.release("direct")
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


def test_gamedns_coordinator_dns_only(tmp_path, monkeypatch):
    monkeypatch.setenv("TIPFREE_DATA_DIR", str(tmp_path))
    game = GameDnsCoordinator(
        store=EngineStore("gamedns", tmp_path / "gamedns.json"))
    ranked = [scan.DnsRaceResult(
        scan.DnsServer("10.202.10.10", "Radar Game", "gaming-ir"),
        [12.0, 14.0, 13.0])]
    monkeypatch.setattr(coord_mod.scan, "race_dns",
                        lambda *a, **k: ranked)
    monkeypatch.setattr(coord_mod.proof, "dns_probe",
                        lambda *a, **k: 13.0)
    monkeypatch.setattr(
        coord_mod.proof, "fetch_trace_direct",
        lambda timeout=15: proof.TraceResult("91.98.1.1", "IR", 20))
    outcome = game.scan(None, threading.Event())
    assert outcome.accepted == 1 and outcome.selected == "10.202.10.10"
    session = game.start(outcome, None, threading.Event())
    assert session.socks_port == 0
    assert session.dns_server == "10.202.10.10"
    assert game.probe_traffic() == 13.0
    trace = game.prove_exit()
    assert (trace.country, trace.ip) == ("IR", "91.98.1.1")
    assert game.deliverable == frozenset()  # no locked country, honestly


def test_dns_only_output_config():
    cfg = output.build_singbox_config(output.OutputRequest(
        mode="tun", dns_only=True, dns_server="10.202.10.10",
        listen_port=10808, upstream_socks_port=0))
    assert cfg["route"]["final"] == "direct"
    assert cfg["outbounds"] == [{"type": "direct", "tag": "direct"}]
    assert cfg["dns"]["servers"][0]["server"] == "10.202.10.10"
    assert cfg["dns"]["servers"][0]["detour"] == "direct"
    assert cfg["dns"]["final"] == "remote-dns"
    assert output.validate_config(cfg) == []
    with pytest.raises(output.OutputError):
        output.build_singbox_config(output.OutputRequest(
            mode="proxy", dns_only=True, dns_server="10.202.10.10"))


@pytest.mark.skipif(not os.environ.get("TIPFREE_SINGBOX"),
                    reason="real sing-box binary not provided")
def test_dns_only_config_real_singbox_check(tmp_path):
    cfg = output.build_singbox_config(output.OutputRequest(
        mode="tun", dns_only=True, dns_server="10.202.10.10",
        listen_port=10808, upstream_socks_port=0))
    path = tmp_path / "gamedns.json"
    path.write_text(json.dumps(cfg), encoding="utf-8")
    ok, detail = output.check_with_binary(
        Path(os.environ["TIPFREE_SINGBOX"]), path)
    assert ok, detail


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
            self.key,
            socks_port=0 if self.key == "gamedns" else 19101,
            dns_server="10.202.10.10" if self.key == "gamedns" else "",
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
                kill_fake=None, on_death=None):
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
        "direct": dict(label="TIP Direct", deliverable=frozenset({"IR"}),
                       resource_group="warp-outer", network_decided=True,
                       country="IR", ip="91.98.1.1"),
        "pow": dict(label="TIP PoW",
                    deliverable=frozenset(coord_mod.POW_COUNTRIES),
                    resource_group="warp-outer"),
        "tor": dict(label="Tor+WebTunnel"),
        "geph": dict(label="Geph"),
        "clean_ip": dict(label="Clean IP", deliverable=frozenset({"IR"}),
                         resource_group="warp-outer",
                         network_decided=True, country="IR",
                         ip="91.98.1.1"),
        "gamedns": dict(label="GameDNS", deliverable=frozenset(),
                        country="IR", ip="91.98.1.1"),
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
        on_death=on_death)
    return facade, events, coordinators


def settings_for(engine="direct", **kw):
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
    result = facade.connect(settings_for("direct"), steps.append)
    assert result.engine == "direct" and result.exit_country == "IR"
    assert steps == ["scan", "engine", "traffic", "exit", "output"]
    names = event_names(events)
    assert names.index(("kill", "start")) < names.index(("direct", "scan"))
    assert names.index(("direct", "exit")) < names.index(("output", "start"))
    assert names.index(("output", "start")) < names.index(("kill", "seal"))
    assert facade.kill_switch_status() == "tunnel"
    assert coords["direct"].store.status.phase == "connected"
    facade.disconnect()
    names = event_names(events)
    assert names[-3:] == [("direct", "stop"), ("output", "stop"),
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


def test_lock_prefilter_and_gamedns_mode_honesty(tmp_path, monkeypatch):
    facade, events, coords = make_facade(tmp_path, monkeypatch)
    with pytest.raises(EngineError) as exc:
        facade.connect(settings_for("direct", country="DE",
                                    country_lock=True),
                       lambda step: None)
    assert exc.value.code == "LOCK_UNDELIVERABLE"
    assert "نمی‌تواند خروجی DE بدهد" in str(exc.value)
    assert coords["direct"].scan_count == 0
    # Preflight runs BEFORE arming: the network was never touched.
    assert not [e for e in event_names(events) if e[0] == "kill"]
    assert facade.kill_switch_status() == "off"
    # Exact 3.2.0 device case: TIP PoW + TR lock.
    with pytest.raises(EngineError) as exc:
        facade.connect(settings_for("pow", country="TR",
                                    country_lock=True),
                       lambda step: None)
    assert exc.value.code == "LOCK_UNDELIVERABLE"
    assert "TR" in str(exc.value)
    assert coords["pow"].scan_count == 0
    assert not [e for e in event_names(events) if e[0] == "kill"]
    assert facade.kill_switch_status() == "off"

    with pytest.raises(EngineError) as exc:
        facade.connect(settings_for("gamedns", connection_mode="proxy"),
                       lambda step: None)
    assert exc.value.code == "MODE_UNSUPPORTED"

    result = facade.connect(settings_for("gamedns"), lambda step: None)
    assert result.engine == "gamedns" and result.exit_country == "IR"
    request = facade.output.requests[-1]
    assert request.dns_only and request.dns_server == "10.202.10.10"
    assert request.upstream_socks_port == 0
    facade.disconnect()


def test_auto_fast_win_and_loser_cleanup(tmp_path, monkeypatch):
    facade, _events, coords = make_facade(
        tmp_path, monkeypatch,
        specs={"direct": dict(ping=100, delay=0.02),
               "tor": dict(ping=50, delay=0.4),
               "geph": dict(ping=60, delay=0.4)})
    result = facade.connect(settings_for("auto"), lambda step: None)
    assert result.engine == "direct"  # fast proof wins immediately
    assert coords["pow"].scan_count == 0  # same outer group, never ran
    facade.disconnect()


def test_auto_slow_window_lowest_proven_ping(tmp_path, monkeypatch):
    facade, _events, coords = make_facade(
        tmp_path, monkeypatch,
        specs={"direct": dict(ping=200, country="IR"),
               "tor": dict(ping=100),
               "geph": dict(ping=50, delay=0.15)})
    facade.auto_store.settings.update(
        {"fast_ping_ms": 10, "race_window_mid_s": 0.4,
         "race_window_s": 0.4})
    result = facade.connect(settings_for("auto"), lambda step: None)
    assert result.engine == "geph" and result.ping_ms == 50
    assert coords["tor"].session is None
    assert coords["direct"].session is None
    remembered = facade.memory.lookup(
        coord_mod.network_fingerprint(), None)
    assert remembered and remembered["engine"] == "geph"
    facade.disconnect()


def test_auto_group_sequencing_and_lock_prefilter(tmp_path, monkeypatch):
    facade, events, coords = make_facade(
        tmp_path, monkeypatch,
        specs={"direct": dict(delay=0.25, fail="scan"),
               "pow": dict(ping=80),
               "tor": dict(ping=90, delay=0.05),
               "geph": dict(fail="scan")})
    facade.auto_store.settings.update(
        {"fast_ping_ms": 10, "race_window_mid_s": 0.5,
         "race_window_s": 0.5})
    result = facade.connect(
        settings_for("auto", country="DE", country_lock=True),
        lambda step: None)
    # Direct/Clean IP cannot deliver DE: visible prefilter, no scan.
    assert coords["direct"].scan_count == 0
    assert coords["clean_ip"].scan_count == 0
    assert coords["direct"].store.status.phase == "error"
    assert result.engine in ("pow", "tor")
    facade.disconnect()

    # Warp-outer group is sequential; Tor runs in parallel with it.
    facade2, events2, _coords2 = make_facade(
        tmp_path, monkeypatch,
        specs={"direct": dict(delay=0.25, fail="scan", country="IR"),
               "pow": dict(ping=80),
               "tor": dict(ping=90, delay=0.05),
               "geph": dict(fail="scan")})
    facade2.auto_store.settings.update(
        {"fast_ping_ms": 10, "race_window_mid_s": 0.6,
         "race_window_s": 0.6})
    result2 = facade2.connect(settings_for("auto"), lambda step: None)
    times = {(who, what): at for who, what, at in events2}
    assert times[("tor", "scan")] < times[("pow", "scan")]
    assert times[("pow", "scan")] >= times[("direct", "scan")] + 0.2
    assert result2.engine == "pow"
    facade2.disconnect()


def test_engine_switch_collects_previous(tmp_path, monkeypatch):
    facade, events, coords = make_facade(tmp_path, monkeypatch)
    facade.connect(settings_for("direct"), lambda step: None)
    facade.connect(settings_for("tor"), lambda step: None)
    names = event_names(events)
    assert names.index(("direct", "stop")) < names.index(("tor", "scan"))
    assert coords["direct"].session is None
    assert facade.active.key == "tor"
    facade.disconnect()


def test_death_monitor_seals_kill_switch(tmp_path, monkeypatch):
    deaths = []
    facade, _events, coords = make_facade(
        tmp_path, monkeypatch, on_death=deaths.append)
    facade.connect(settings_for("tor"), lambda step: None)
    assert facade.kill_switch_status() == "tunnel"
    coords["tor"].alive = False
    deadline = time.monotonic() + 4
    while not deaths and time.monotonic() < deadline:
        time.sleep(0.05)
    assert deaths and "sealed" in deaths[0]
    assert facade.kill_switch_status() == "blocking"
    facade.disconnect()
    assert facade.kill_switch_status() == "off"


def test_tun_repair_ladder_and_no_retry_on_missing_helper(
        tmp_path, monkeypatch):
    events = []
    output_fake = FakeOutput(events, fail_times=1)
    facade, _events, _coords = make_facade(
        tmp_path, monkeypatch, output_fake=output_fake)
    facade.connect(settings_for("direct"), lambda step: None)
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
        facade2.connect(settings_for("direct"), lambda step: None)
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
    result = facade.connect(settings_for("direct"), lambda step: None)
    assert result.engine == "direct"
    facade.disconnect()


def test_adapter_delegates_to_coordinator(tmp_path, monkeypatch):
    facade, _events, _coords = make_facade(tmp_path, monkeypatch)
    adapter = EngineAdapter(facade)
    steps = []
    result = adapter.connect(
        ConnectRequest("direct", "tun", "auto", False, True, True,
                       "bypass", 10808),
        steps.append, settings=settings_for("direct"))
    assert result.engine == "direct"
    assert adapter.kill_switch_status() == "tunnel"
    assert adapter.engine_status("direct")["phase"] == "connected"
    adapter.disconnect()
    assert adapter.kill_switch_status() == "off"


def test_every_engine_bootstraps_in_connect_phase_then_seals(
        tmp_path, monkeypatch):
    """3.2.0 device bug regression, all engines incl. GameDNS/Auto.

    Kill Switch must arm in CONNECTING phase before any scan (so the
    in-process bootstrap is not sealed shut) and seal only after the
    TUN output starts (proof already done by then).
    """
    for engine in ("direct", "pow", "tor", "geph", "clean_ip",
                   "gamedns", "auto"):
        facade, events, _coords = make_facade(tmp_path, monkeypatch)
        facade.connect(settings_for(engine), lambda step: None)
        names = event_names(events)
        assert names.index(("kill", "start")) < names.index(
            (engine if engine != "auto" else "direct", "scan")), engine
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
    facade.connect(settings_for("direct"), lambda step: None)
    assert event_names(events).count(("kill", "start")) == 2
    assert facade.kill_switch_status() == "tunnel"
    facade.disconnect()
    assert facade.kill_switch_status() == "off"


def test_progress_logs_exactly_once():
    """3.2.0 device log printed every scan line twice."""
    logs, details = [], []

    class _Coord(coord_mod.BaseCoordinator):
        key = "direct"
        label = "TIP Direct"

    coord = _Coord(
        log=logs.append, detail=lambda k, m: details.append((k, m)),
        store=EngineStore("direct", Path("/tmp") / "direct-log-test.json"))
    coord.progress("Direct clean scan 48/48 accepted=0")
    assert logs == ["[direct] Direct clean scan 48/48 accepted=0"]
    assert details == [("direct", "Direct clean scan 48/48 accepted=0")]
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
        tmp_path, monkeypatch, specs={"direct": dict(fail="scan")})
    with pytest.raises(EngineError):
        facade.connect(settings_for("direct"), lambda step: None)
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
        facade.connect(settings_for("direct"), lambda step: None)
    assert facade.kill_switch_status() == "off"
    assert not facade.output.running

    # Auto: every engine fails
    facade, _e, _c = make_facade(
        tmp_path, monkeypatch,
        specs={key: dict(fail="scan") for key in
               ("direct", "pow", "tor", "geph", "clean_ip")})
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
    """Connected engine death stays sealed (no leak); an impossible
    retry releases it instead of trapping the machine offline."""
    deaths = []
    facade, _e, coords = make_facade(
        tmp_path, monkeypatch, on_death=deaths.append)
    facade.connect(settings_for("tor"), lambda step: None)
    coords["tor"].alive = False
    deadline = time.monotonic() + 4
    while not deaths and time.monotonic() < deadline:
        time.sleep(0.05)
    assert facade.kill_switch_status() == "blocking"
    with pytest.raises(EngineError) as exc:
        facade.connect(settings_for("pow", country="TR",
                                    country_lock=True),
                       lambda step: None)
    assert exc.value.code == "LOCK_UNDELIVERABLE"
    assert facade.kill_switch_status() == "off"


def test_engine_store_concurrent_saves_never_raise(tmp_path):
    """GameDNS race progress fires from a thread pool; concurrent
    saves to one file must not collide on a shared tmp name."""
    file = tmp_path / "gamedns.json"
    stores = [EngineStore("gamedns", file) for _ in range(3)]
    errors = []

    def hammer(store, n):
        try:
            for i in range(40):
                store.update_status(detail=f"resolver {n}-{i}",
                                    checked=i)
                store.remember(resolver=f"10.0.0.{n}")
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
    assert data["engine"] == "gamedns"
    assert not list(tmp_path.glob("*.tmp"))


def test_engine_store_save_survives_winerror32(tmp_path, monkeypatch):
    """A sharing violation on rename retries, then gives up quietly;
    persistence failure never kills the connect with a raw error."""
    file = tmp_path / "gamedns.json"
    store = EngineStore("gamedns", file)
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
