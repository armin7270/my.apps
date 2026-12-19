"""Contract tests for the 2026-12-19 bundled fixes (Armin: all changes
in one APK, not skin-only): Auto post-TUN proof + fallback, GameDNS
domain probe, Clean IP fresh ping, Front CDN/Conduit core notice log,
cancel preserved."""
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
KT = ROOT / "android/app/src/main/kotlin/ir/tipstopnetwork/app"


def read(p):
    return p.read_text()


class TunProofFixes(unittest.TestCase):
    def test_auto_post_tun_proof_and_fallback(self):
        orch = read(ROOT / "lib/core/orchestrator.dart")
        self.assertIn("probeThroughTun", orch)
        self.assertIn("post-TUN proof failed", orch)
        self.assertIn("fall back to the next proven/racing backup", orch)
        # backup not cancelled before proof: raceOver only after verdict
        self.assertIn("NOT cancelled until a winner", orch)
        contract = read(ROOT / "lib/core/engine_contract.dart")
        self.assertIn("probeThroughTun", contract)
        handler = read(KT / "EngineChannelHandler.kt")
        self.assertIn('"probeThroughTun"', handler)

    def test_domain_connect_native(self):
        trace = read(KT / "SocksTrace.kt")
        self.assertIn("domainConnect", trace)
        self.assertIn("atyp=3", trace)
        for f in ("PowEngine.kt", "DirectEngine.kt", "GephEngine.kt",
                  "TorEngine.kt", "CleanGameEngines.kt"):
            self.assertIn("probeThroughTun", read(KT / f), f)

    def test_gamedns_domain_probe_no_system_fallback(self):
        cg = read(KT / "CleanGameEngines.kt")
        self.assertIn("domain CONNECT via dns=", cg)
        self.assertIn("NO silent system-DNS", cg)
        self.assertNotIn("?: InetAddress.getByName(host).hostAddress", cg)
        self.assertIn("udpBlocked = true", cg)
        self.assertIn("resolveVia(dnsServer, host", cg)

    def test_clean_ip_fresh_ping(self):
        direct = read(KT / "DirectEngine.kt")
        self.assertIn('fetchTrace(timeoutMs, cancelled, "TRAFFIC_FAILED", fresh = true)', direct)

    def test_core_notice_log_sanitized(self):
        pow_ = read(KT / "PowEngine.kt")
        self.assertIn("core notice:", pow_)
        self.assertIn("lastNoticeLine", pow_)
        # sanitized: only type/protocol/region emitted
        self.assertIn("never", pow_.split("core notice:")[0][-400:])

    def test_cancel_preserved(self):
        orch = read(ROOT / "lib/core/orchestrator.dart")
        self.assertIn("cancelled by user", orch)
        main = read(ROOT / "lib/main.dart")
        self.assertIn("لغو اتصال", main)

    def test_tun_idempotency_compares_route(self):
        svc = read(KT / "TipsVpnService.kt")
        self.assertIn("tunSocksPort == socksPort", svc)


if __name__ == "__main__":
    unittest.main()
