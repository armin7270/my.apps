"""3.0.40 contracts: every fault from the 3.0.38 device log.

1. TUN tunnel reconnect + LocalProxyError: Psiphon must run in VPN
   mode (NetworkMonitor NOT_VPN capability), own package still
   disallowed from the TUN.
2. Post-TUN proof 5.2s: bounded first host, no duplicate host,
   tiny settles, attempts logged.
3. Ping 788/954/392: displayed ping = post-TUN proof ping;
   speed-test ping labelled separately.
4. Last-error = cancelled Tor: cancellation is benign in the
   diagnostic and a single skipped step in the orchestrator.
5. Auto 40s quality window: defaults 12s/8s, 30s race cap.
6. Tor bridge scan 5s uncached: 10-minute per-network cache.
7. Tor T1 proof: one second-source check, honest source label.
8. Route 1/11 label: fallback-route wording.
9. Wi-Fi but operator Irancell: active transport wins, SIM
   operator reported separately.
10. Noisy duplicate logs: protocol attempts summarized with
    counts, exact core notices once per session.
"""
import pathlib
import unittest

R = pathlib.Path(__file__).resolve().parent.parent
KT = R / "android/app/src/main/kotlin/ir/tipstopnetwork/app"


def read(p):
    return pathlib.Path(p).read_text()


class LogFixes3039(unittest.TestCase):
    def test_version(self):
        self.assertIn("version: 3.0.46+2047", read(R / "pubspec.yaml"))
        self.assertIn("const currentVersion = '3.0.46';",
                      read(R / "lib/core/updater.dart"))
        self.assertIn("const currentVersionCode = 2047;",
                      read(R / "lib/core/updater.dart"))

    def test_psiphon_vpn_mode_is_the_tun_root_fix(self):
        svc = read(KT / "PowPsiphonService.kt")
        self.assertIn("next.setVpnMode(true)", svc)
        self.assertNotIn("setVpnMode(false)", svc)
        self.assertIn("NET_CAPABILITY_NOT_VPN", svc)
        pow_ = read(KT / "PowEngine.kt")
        self.assertIn(
            "service.startTun(mtu, dns, splitPort, disallowOwnPackage = true, powThroughput = true)",
            pow_)

    def test_post_tun_proof_is_bounded_and_fast(self):
        socks = read(KT / "SocksTrace.kt")
        self.assertIn('listOf("one.one.one.one", "www.cloudflare.com")', socks)
        self.assertNotIn('"one.one.one.one", "one.one.one.one"', socks)
        self.assertIn("minOf(2_500L, left)", socks)
        self.assertIn("System.currentTimeMillis() + 150", socks)
        self.assertNotIn("+ 1_500", socks)
        pow_ = read(KT / "PowEngine.kt")
        self.assertIn("Thread.sleep(150)", pow_)
        self.assertNotIn("Thread.sleep(700)", pow_)
        self.assertIn("attempts=$attempts", pow_)

    def test_displayed_ping_is_post_tun_ping(self):
        orch = read(R / "lib/core/orchestrator.dart")
        self.assertIn("pingMs: tunPing,", orch)
        self.assertGreaterEqual(orch.count("pingMs: tunPing"), 2)
        self.assertIn("pre-TUN ping=", orch)
        main = read(R / "lib/main.dart")
        self.assertIn("speed-test ping", main)
        self.assertIn("پینگ تست سرعت", main)

    def test_cancelled_tor_is_not_last_error(self):
        diag = read(R / "lib/core/diagnostic_report.dart")
        self.assertIn("s.contains('cancelled')", diag)
        orch = read(R / "lib/core/orchestrator.dart")
        self.assertIn("e.code == EngineErrorCode.cancelled", orch)

    def test_quality_window_no_longer_parks_ready_tor(self):
        orch = read(R / "lib/core/orchestrator.dart")
        self.assertIn("raceWindow = const Duration(seconds: 12)", orch)
        self.assertIn("raceWindowMid = const Duration(seconds: 8)", orch)
        self.assertIn("Duration(seconds: 30) - elapsed", orch)
        self.assertNotIn("Duration(seconds: 40)", orch)

    def test_tor_bridge_scan_cached_per_network(self):
        tor = read(KT / "TorEngine.kt")
        self.assertIn("SCAN_CACHE_MS = 10 * 60_000L", tor)
        self.assertIn("scan cache hit", tor)
        self.assertIn("networkCacheKey()", tor)

    def test_tor_t1_proof_honest_single_second_source(self):
        tor = read(KT / "TorEngine.kt")
        self.assertIn('var source = "cloudflare-trace"', tor)
        self.assertIn('source = "ipwho.is"', tor)
        self.assertIn("lock not satisfied", tor)
        self.assertNotIn(
            'progress("exit proof source=cloudflare-trace', tor)

    def test_route_label_says_fallback_candidates(self):
        direct = read(KT / "DirectEngine.kt")
        self.assertIn("fallback route ${index + 1} of ${routeList.size}",
                      direct)
        self.assertNotIn("route candidate ", direct)
        self.assertNotIn('"${index + 1}/${routeList.size}', direct)

    def test_wifi_operator_is_not_sim_operator(self):
        activity = read(KT / "MainActivity.kt")
        self.assertIn("activeOperatorName()", activity)
        self.assertIn('"Wi-Fi"', activity)
        self.assertIn('"simOperator" to simOperator', activity)
        diag = read(R / "lib/core/diagnostic_report.dart")
        self.assertIn("sim-operator:", diag)

    def test_protocol_attempt_logs_summarized(self):
        pow_ = read(KT / "PowEngine.kt")
        self.assertIn("protocol attempts summarized", pow_)
        self.assertIn("attempts=$attempts", pow_)
        self.assertIn("emittedNoticeLines", pow_)
        self.assertNotIn("protocol attempt: $proto", pow_)
        self.assertIn('noticeType != "ConnectingServer"', pow_)


if __name__ == "__main__":
    unittest.main()
