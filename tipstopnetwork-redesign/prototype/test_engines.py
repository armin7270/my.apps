import asyncio
import base64
import ipaddress
import json
import tempfile
import time
import unittest
from pathlib import Path

from engines import (CleanIpScanner, DirectAdapter, EngineError, GameDnsAdapter,
                     GephAdapter, PanelAdapter, PhaseTimeouts, PowAdapter,
                     SshAdapter, SubscriptionParser, TorAdapter, XrayAdapter)
from memory import ConnectionMemory
from orchestrator import Orchestrator, ScanResult
from peer_scan import (ProbeResult, generate_candidates, rank_candidates,
                       scan_peers, select_best)


class FakeBridge:
    """Records every call; handlers map method -> dict | callable(params)."""

    def __init__(self, handlers=None, delay=0.0):
        self.handlers = handlers or {}
        self.delay = delay
        self.calls = []  # (method, params)
        self.in_flight = 0
        self.max_in_flight = 0

    async def call(self, method, params):
        self.calls.append((method, params))
        self.in_flight += 1
        self.max_in_flight = max(self.max_in_flight, self.in_flight)
        try:
            if self.delay:
                await asyncio.sleep(self.delay)
            handler = self.handlers.get(method, {"ok": True})
            if callable(handler):
                result = handler(params)
                if asyncio.iscoroutine(result):
                    result = await result
                return result
            return dict(handler)
        finally:
            self.in_flight -= 1

    def params_for(self, method):
        return [p for m, p in self.calls if m == method]

    def methods(self):
        return [m for m, _ in self.calls]


def direct_bridge(country="IR", latencies=None):
    """Direct bridge whose scan returns per-candidate results."""
    def scan(params):
        results = []
        for i, endpoint in enumerate(params["candidates"]):
            latency = (latencies or {}).get(endpoint, 100 + i)
            results.append({"endpoint": endpoint, "ok": latency is not None,
                            "latency_ms": latency})
        return {"checked": len(results), "total": len(results),
                "results": results}
    return FakeBridge({
        "uac_direct.scan": scan,
        "uac_direct.start": {"ok": True, "socks_endpoint": "127.0.0.1:10808"},
        "uac_direct.probe_traffic": {"ok": True, "ping_ms": 87},
        "uac_direct.prove_exit": {"ok": True, "ip": "203.0.113.9",
                                  "country": country},
        "uac_direct.start_tun": {"ok": True},
        "uac_direct.stop": {"ok": True},
    })


class DirectTests(unittest.IsolatedAsyncioTestCase):
    async def test_direct_success_path_through_orchestrator(self):
        bridge = direct_bridge("IR")
        adapter = DirectAdapter(bridge, verified_peer="162.159.198.31:443")
        r = await Orchestrator([adapter]).connect(lock=None, network_fp="wifi")
        self.assertTrue(r.connected)
        self.assertEqual(r.engine, "uac_direct")
        self.assertEqual(r.exit_country, "IR")
        self.assertTrue(adapter.network_decided_exit)
        scan_params = bridge.params_for("uac_direct.scan")[0]
        self.assertEqual(len(scan_params["candidates"]), 48)
        self.assertEqual(scan_params["candidates"][0], "162.159.198.31:443")
        self.assertEqual(scan_params["preferred_peer"], "162.159.198.31:443")
        self.assertNotIn("forced_peer", scan_params)

    async def test_direct_faster_spread_beats_preferred_peer(self):
        candidates = generate_candidates("162.159.198.31:443")
        fast = candidates[5].endpoint
        bridge = direct_bridge(latencies={"162.159.198.31:443": 300, fast: 40})
        adapter = DirectAdapter(bridge, verified_peer="162.159.198.31:443")
        scan = await adapter.scan(None)
        self.assertEqual(scan.selected, fast)  # preferred, not forced
        self.assertEqual((scan.checked, scan.total, scan.accepted), (48, 48, 48))

    async def test_direct_lock_mismatch_rejected_and_stopped(self):
        bridge = direct_bridge("IR")
        adapter = DirectAdapter(bridge)
        r = await Orchestrator([adapter]).connect(lock="US")
        self.assertFalse(r.connected)
        self.assertIn("mismatch", r.reason)
        self.assertIn("uac_direct.stop", bridge.methods())
        self.assertNotIn("uac_direct.start_tun", bridge.methods())


class PeerScanTests(unittest.IsolatedAsyncioTestCase):
    def test_generate_48_preferred_first_spread_in_subnet(self):
        candidates = generate_candidates(
            verified_peer="162.159.198.31:443",
            cached_peers=["162.159.198.200:443", "162.159.198.31:443"])
        self.assertEqual(len(candidates), 48)
        self.assertEqual(candidates[0].endpoint, "162.159.198.31:443")
        self.assertEqual(candidates[0].source, "verified")
        self.assertEqual(candidates[1].endpoint, "162.159.198.200:443")
        self.assertEqual(candidates[1].source, "cache")
        self.assertEqual(len({c.endpoint for c in candidates}), 48)
        net = ipaddress.ip_network("162.159.198.0/24")
        for c in candidates:
            self.assertIn(ipaddress.ip_address(c.ip), net)
        self.assertFalse(any(hasattr(c, "forced") for c in candidates))

    def test_select_best_fastest_wins_preferred_only_tiebreak(self):
        candidates = generate_candidates("162.159.198.31:443")
        results = {candidates[0].endpoint: (True, 250),
                   candidates[3].endpoint: (True, 60),
                   candidates[4].endpoint: (False, None)}
        self.assertEqual(select_best(candidates, results),
                         candidates[3].endpoint)
        tied = {candidates[0].endpoint: (True, 60),
                candidates[3].endpoint: (True, 60)}
        self.assertEqual(select_best(candidates, tied), candidates[0].endpoint)
        self.assertIsNone(select_best(candidates, {}))

    async def test_scan_peers_honest_counts_and_log(self):
        candidates = generate_candidates("162.159.198.31:443")

        async def probe(candidate):
            if candidate.source == "verified":
                return ProbeResult(candidate.endpoint, True, 200)
            return ProbeResult(candidate.endpoint,
                               candidate.ip.endswith(".38"), 50)

        with self.assertLogs("tipstopnetwork.peer_scan", level="INFO") as logs:
            outcome = await scan_peers(candidates, probe)
        self.assertEqual((outcome.checked, outcome.total), (48, 48))
        self.assertGreaterEqual(outcome.accepted, 1)
        self.assertNotEqual(outcome.selected, "162.159.198.31:443")
        self.assertTrue(any("[SCAN] checked=48/48" in line
                            for line in logs.output))


class XrayPanelTests(unittest.IsolatedAsyncioTestCase):
    def _bridge(self, prefix, latencies, country="US"):
        def scan(params):
            cid = params["candidate"]["id"]
            return {"ok": cid in latencies, "latency_ms": latencies.get(cid)}
        return FakeBridge({
            f"{prefix}.scan": scan,
            f"{prefix}.start": {"ok": True, "socks_endpoint": "127.0.0.1:10809"},
            f"{prefix}.probe_traffic": {"ok": True, "ping_ms": 55},
            f"{prefix}.prove_exit": {"ok": True, "ip": "198.51.100.4",
                                     "country": country},
            f"{prefix}.start_tun": {"ok": True},
            f"{prefix}.stop": {"ok": True},
        }, delay=0.02)

    async def test_xray_lock_filter_and_success(self):
        configs = [{"id": "us-1", "country": "US"},
                   {"id": "de-1", "country": "DE"},
                   {"id": "us-2", "country": "US"}]
        bridge = self._bridge("xray", {"us-1": 120, "us-2": 70, "de-1": 10})
        adapter = XrayAdapter(bridge, configs)
        self.assertEqual(adapter.deliverable_countries, {"US", "DE"})
        r = await Orchestrator([adapter]).connect(lock="US")
        self.assertTrue(r.connected)
        scanned = [p["candidate"]["id"] for p in bridge.params_for("xray.scan")]
        self.assertEqual(sorted(scanned), ["us-1", "us-2"])  # de-1 filtered
        start = bridge.params_for("xray.start")[0]
        self.assertEqual(start["selected"], "us-2")  # fastest US config

    async def test_xray_unsupported_country_and_not_configured(self):
        adapter = XrayAdapter(FakeBridge(), [{"id": "de-1", "country": "DE"}])
        with self.assertRaises(EngineError) as ctx:
            await adapter.scan("US")
        self.assertEqual(ctx.exception.code, EngineError.UNSUPPORTED_COUNTRY)
        with self.assertRaises(EngineError) as ctx:
            await XrayAdapter(FakeBridge(), []).scan(None)
        self.assertEqual(ctx.exception.code, EngineError.NOT_CONFIGURED)

    async def test_panel_parallel_scan_fastest_wins(self):
        configs = [{"id": f"p-{i}", "country": "NL"} for i in range(6)]
        bridge = self._bridge("tip_panel",
                              {f"p-{i}": 100 - i * 10 for i in range(6)},
                              country="NL")
        adapter = PanelAdapter(bridge, configs)
        started = time.monotonic()
        scan = await adapter.scan("NL")
        elapsed = time.monotonic() - started
        self.assertEqual((scan.checked, scan.total, scan.accepted), (6, 6, 6))
        self.assertEqual(scan.selected, "p-5")
        self.assertGreater(bridge.max_in_flight, 1)  # genuinely parallel
        self.assertLess(elapsed, 6 * 0.02)  # faster than serial probing

    async def test_panel_not_configured(self):
        with self.assertRaises(EngineError) as ctx:
            await PanelAdapter(FakeBridge(), []).scan(None)
        self.assertEqual(ctx.exception.code, EngineError.NOT_CONFIGURED)


class TorTests(unittest.IsolatedAsyncioTestCase):
    def _bridge(self, proofs):
        proof_iter = iter(proofs)

        def scan(params):
            return {"checked": len(params["bridges"]),
                    "accepted": len(params["bridges"]),
                    "selected": params["bridges"][0]}
        return FakeBridge({
            "tor_webtunnel.scan": scan,
            "tor_webtunnel.start": {"ok": True,
                                    "socks_endpoint": "127.0.0.1:9050"},
            "tor_webtunnel.probe_traffic": {"ok": True, "ping_ms": 900},
            "tor_webtunnel.prove_exit": lambda p: next(proof_iter),
            "tor_webtunnel.new_circuit": {"ok": True},
            "tor_webtunnel.start_tun": {"ok": True},
            "tor_webtunnel.stop": {"ok": True},
        })

    BRIDGES = ["192.0.2.82:443:AAA:webtunnel", "192.0.2.81:443:BBB:webtunnel",
               "192.0.2.82:443:CCC:webtunnel", "192.0.2.83:443:DDD:webtunnel"]

    async def test_t1_rejected_new_circuit_between_retries(self):
        bridge = self._bridge([{"ok": True, "ip": "204.8.96.70",
                                "country": "T1"}] * 3)
        adapter = TorAdapter(bridge, self.BRIDGES, batch_size=2)
        r = await Orchestrator([adapter]).connect(lock="US")
        self.assertFalse(r.connected)
        self.assertIn("unverifiable", r.reason)
        self.assertNotIn("tor_webtunnel.start_tun", bridge.methods())
        self.assertIn("tor_webtunnel.stop", bridge.methods())
        # 3 proof attempts -> exactly 2 new circuits between them
        self.assertEqual(bridge.methods().count("tor_webtunnel.new_circuit"), 2)
        self.assertEqual(bridge.methods().count("tor_webtunnel.prove_exit"), 3)

    async def test_tor_dedupe_batches_and_strict_exit_nodes(self):
        bridge = self._bridge([{"ok": True, "ip": "204.8.96.70",
                                "country": "US"}])
        adapter = TorAdapter(bridge, self.BRIDGES, batch_size=2)
        self.assertEqual(len(adapter.bridges), 3)  # duplicate address deduped
        self.assertIn("192.0.2.82:443:CCC:webtunnel", adapter.bridges)
        r = await Orchestrator([adapter]).connect(lock="US")
        self.assertTrue(r.connected)
        scan_calls = bridge.params_for("tor_webtunnel.scan")
        self.assertEqual(len(scan_calls), 2)  # batches of 2 over 3 bridges
        start = bridge.params_for("tor_webtunnel.start")[0]
        self.assertEqual(start["exit_nodes"], "{US}")
        self.assertTrue(start["strict_nodes"])


class OtherAdapterTests(unittest.IsolatedAsyncioTestCase):
    async def test_pow_preferred_not_forced_and_deliverable(self):
        bridge = FakeBridge({
            "uac_pow.scan": {"checked": 48, "total": 48, "accepted": 9,
                             "selected": "162.159.198.77:443"}})
        adapter = PowAdapter(bridge, deliverable_countries={"NL", "DE"},
                             preferred_peer="162.159.198.31:443")
        scan = await adapter.scan("NL")
        self.assertEqual(scan.selected, "162.159.198.77:443")
        params = bridge.params_for("uac_pow.scan")[0]
        self.assertEqual(params["preferred_peer"], "162.159.198.31:443")
        self.assertNotIn("forced_peer", params)
        with self.assertRaises(EngineError) as ctx:
            await adapter.scan("US")
        self.assertEqual(ctx.exception.code, EngineError.UNSUPPORTED_COUNTRY)

    async def test_ssh_honest_1_of_1_and_real_probe(self):
        bridge = FakeBridge({
            "tip_ssh.scan": {"ok": True},
            "tip_ssh.start": {"ok": True, "socks_endpoint": "127.0.0.1:1080"},
            "tip_ssh.probe_traffic": {"ok": True, "ping_ms": 140},
            "tip_ssh.prove_exit": {"ok": True, "ip": "198.51.100.8",
                                   "country": "DE"},
            "tip_ssh.start_tun": {"ok": True},
            "tip_ssh.stop": {"ok": True},
        })
        adapter = SshAdapter(bridge, host="198.51.100.8", port=2222)
        scan = await adapter.scan("DE")
        self.assertEqual((scan.checked, scan.total, scan.accepted), (1, 1, 1))
        self.assertEqual(scan.selected, "198.51.100.8:2222")
        r = await Orchestrator([SshAdapter(bridge, host="198.51.100.8",
                                           port=2222)]).connect(lock="DE")
        self.assertTrue(r.connected)
        with self.assertRaises(EngineError) as ctx:
            await SshAdapter(FakeBridge()).scan(None)
        self.assertEqual(ctx.exception.code, EngineError.NOT_CONFIGURED)

    async def test_geph_and_game_dns(self):
        bridge = FakeBridge({
            "geph.scan": {"checked": 4, "total": 4, "accepted": 2,
                          "selected": "geph-nl"},
            "game_dns.scan": lambda p: {"ok": True, "latency_ms": 30},
        })
        geph = GephAdapter(bridge, deliverable_countries={"NL"},
                           exit_country="NL")
        self.assertEqual((await geph.scan("NL")).selected, "geph-nl")
        with self.assertRaises(EngineError) as ctx:
            await geph.scan("US")
        self.assertEqual(ctx.exception.code, EngineError.UNSUPPORTED_COUNTRY)

        dns = GameDnsAdapter(bridge, dns_servers=["203.0.113.53",
                                                  "198.51.100.53"])
        self.assertTrue(dns.network_decided_exit)
        scan = await dns.scan(None)
        self.assertEqual((scan.checked, scan.total, scan.accepted), (2, 2, 2))
        with self.assertRaises(EngineError) as ctx:
            await GameDnsAdapter(bridge, []).scan(None)
        self.assertEqual(ctx.exception.code, EngineError.NOT_CONFIGURED)

    async def test_clean_ip_scanner_ranks(self):
        async def probe(candidate):
            latency = {"203.0.113.1:443": 90, "203.0.113.2:443": 45}.get(
                candidate.endpoint)
            return ProbeResult(candidate.endpoint, latency is not None, latency)
        scanner = CleanIpScanner(probe_fn=probe)
        scan = await scanner.scan(["203.0.113.1:443", "203.0.113.2:443",
                                   "203.0.113.3:443"])
        self.assertEqual((scan.checked, scan.total, scan.accepted), (3, 3, 2))
        self.assertEqual(scan.selected, "203.0.113.2:443")
        self.assertEqual(scanner.ranked_endpoints,
                         ["203.0.113.2:443", "203.0.113.1:443"])


class BaseBehaviourTests(unittest.IsolatedAsyncioTestCase):
    async def test_stop_idempotent(self):
        bridge = direct_bridge()
        adapter = DirectAdapter(bridge)
        scan = await adapter.scan(None)
        await adapter.start(scan)
        await adapter.stop()
        await adapter.stop()
        await adapter.stop()
        self.assertEqual(bridge.methods().count("uac_direct.stop"), 1)

    async def test_phase_timeout_raises_timeout_code(self):
        bridge = FakeBridge(delay=0.2)
        adapter = DirectAdapter(
            bridge, timeouts=PhaseTimeouts(scan=0.01, start=0.01,
                                           traffic=0.01, exit=0.01,
                                           tun=0.01, stop=0.01))
        with self.assertRaises(EngineError) as ctx:
            await adapter.scan(None)
        self.assertEqual(ctx.exception.code, EngineError.TIMEOUT)

    async def test_exit_proof_uses_only_own_socks_endpoint(self):
        bridge_a = direct_bridge("IR")
        bridge_b = FakeBridge({
            "xray.scan": lambda p: {"ok": True, "latency_ms": 50},
            "xray.start": {"ok": True, "socks_endpoint": "127.0.0.1:9999"},
            "xray.prove_exit": {"ok": True, "ip": "198.51.100.4",
                                "country": "US"},
        })
        a, b = DirectAdapter(bridge_a), XrayAdapter(
            bridge_b, [{"id": "us-1", "country": "US"}])
        await a.start(await a.scan(None))
        await b.start(await b.scan("US"))
        await a.prove_exit()
        await b.prove_exit()
        self.assertEqual(
            bridge_a.params_for("uac_direct.prove_exit")[0]["socks_endpoint"],
            "127.0.0.1:10808")
        self.assertEqual(
            bridge_b.params_for("xray.prove_exit")[0]["socks_endpoint"],
            "127.0.0.1:9999")

    async def test_scan_empty_start_and_error_codes(self):
        adapter = DirectAdapter(direct_bridge())
        with self.assertRaises(EngineError) as ctx:
            await adapter.start(ScanResult(48, 48, 0, None))
        self.assertEqual(ctx.exception.code, EngineError.SCAN_EMPTY)
        for code in ("scan_empty", "start_failed", "traffic_failed",
                     "exit_unverifiable", "exit_mismatch", "tun_failed",
                     "cancelled", "not_configured", "unsupported_country"):
            self.assertIn(code, EngineError.CODES)

    async def test_traffic_probe_without_ping_fails(self):
        bridge = direct_bridge()
        bridge.handlers["uac_direct.probe_traffic"] = {"ok": True}
        adapter = DirectAdapter(bridge)
        await adapter.start(await adapter.scan(None))
        with self.assertRaises(EngineError) as ctx:
            await adapter.probe_traffic()
        self.assertEqual(ctx.exception.code, EngineError.TRAFFIC_FAILED)

    async def test_bridge_error_code_preserved(self):
        bridge = FakeBridge({"geph.scan": {
            "ok": False, "error_code": "not_configured",
            "error": "geph account missing"}})
        with self.assertRaises(EngineError) as ctx:
            await GephAdapter(bridge).scan(None)
        self.assertEqual(ctx.exception.code, EngineError.NOT_CONFIGURED)


class SubscriptionTests(unittest.TestCase):
    def test_parse_vless_trojan_ss(self):
        ss_creds = base64.b64encode(b"aes-256-gcm:s3cret").decode()
        text = "\n".join([
            "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443"
            "?security=tls&type=ws&sni=example.com#NL%20Node",
            "trojan://p%40ss@198.51.100.20:8443?sni=example.org#DE-1",
            f"ss://{ss_creds}@192.0.2.30:8388#SS%20Node",
            "not a link at all",
            "vless://missing-port@example.com#broken",
        ])
        configs = SubscriptionParser.parse(text)
        self.assertEqual([c.protocol for c in configs],
                         ["vless", "trojan", "shadowsocks"])
        vless, trojan, ss = configs
        self.assertEqual((vless.host, vless.port, vless.name),
                         ("203.0.113.10", 443, "NL Node"))
        self.assertEqual(vless.params["security"], "tls")
        self.assertEqual(trojan.credential, "p@ss")
        self.assertEqual((ss.method, ss.credential, ss.port),
                         ("aes-256-gcm", "s3cret", 8388))
        candidate = vless.to_candidate(country="NL")
        self.assertEqual(candidate["country"], "NL")
        self.assertIsNone(vless.to_candidate()["country"])  # never guessed

    def test_parse_legacy_ss_and_base64_blob(self):
        legacy = base64.b64encode(
            b"chacha20-ietf-poly1305:pw@192.0.2.40:8389").decode()
        configs = SubscriptionParser.parse(f"ss://{legacy}#legacy")
        self.assertEqual(len(configs), 1)
        self.assertEqual((configs[0].host, configs[0].port,
                          configs[0].method),
                         ("192.0.2.40", 8389, "chacha20-ietf-poly1305"))

        blob = base64.b64encode(
            b"trojan://pw@198.51.100.9:443#A\n"
            b"vless://uuid@203.0.113.9:443#B").decode()
        configs = SubscriptionParser.parse(blob)
        self.assertEqual([c.name for c in configs], ["A", "B"])


class MemoryTests(unittest.TestCase):
    def test_roundtrip_and_orchestrator_shape(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "memory.json"
            mem = ConnectionMemory(path)
            mem.remember("wifi-home", "US", engine="tor_webtunnel",
                         exit_country="US", exit_ip="204.8.96.70",
                         selected="192.0.2.82:443")
            mem.remember("wifi-home", None, engine="uac_direct",
                         exit_country="IR", exit_ip="203.0.113.9")
            mem.remember("mobile", "US", engine="uac_direct",
                         exit_country="IR", exit_ip="203.0.113.9")

            reloaded = ConnectionMemory(path)
            self.assertEqual(len(reloaded), 3)
            entry = reloaded.get("wifi-home", "US")
            self.assertEqual(entry["engine"], "tor_webtunnel")
            self.assertEqual(entry["exit_country"], "US")
            self.assertIsNone(reloaded.get("wifi-home", "DE"))

            as_dict = reloaded.as_orchestrator_dict()
            self.assertEqual(as_dict[("mobile", "US")]["exit_country"], "IR")
            self.assertEqual(as_dict[("wifi-home", None)]["engine"],
                             "uac_direct")
            json.loads(path.read_text(encoding="utf-8"))  # valid JSON on disk

            self.assertTrue(reloaded.forget("mobile", "US"))
            self.assertFalse(reloaded.forget("mobile", "US"))
            self.assertEqual(len(ConnectionMemory(path)), 2)

    def test_corrupt_file_reads_as_empty(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "memory.json"
            path.write_text("{not json", encoding="utf-8")
            mem = ConnectionMemory(path)
            self.assertEqual(len(mem), 0)
            mem.remember("wifi", None, engine="uac_direct",
                         exit_country="IR")
            self.assertEqual(ConnectionMemory(path).get("wifi")["engine"],
                             "uac_direct")


if __name__ == "__main__":
    unittest.main()
