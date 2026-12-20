"""Contract tests for the 2026-12-20 device-log fixes (3.0.23):
version constants match pubspec, WARP carrier config parity with
Windows 3.2.4 (clean hints, obfuscation retry, balanced scan),
distinct-peer routes, CONNECT probe retry, faster Tor bootstrap."""
import pathlib, re, unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
KT = ROOT / "android/app/src/main/kotlin/ir/tipstopnetwork/app"

def read(p): return p.read_text()

class LogFixes3023(unittest.TestCase):
    def test_version_constants_match_pubspec(self):
        pub = read(ROOT / "pubspec.yaml")
        m = re.search(r"^version:\s*([\d.]+)\+(\d+)", pub, re.M)
        self.assertIsNotNone(m)
        upd = read(ROOT / "lib/core/updater.dart")
        self.assertIn(f"const currentVersion = '{m.group(1)}';", upd)
        self.assertIn(f"const currentVersionCode = {m.group(2)};", upd)

    def test_warp_carrier_config_parity(self):
        d = read(KT / "DirectEngine.kt")
        for needle in ('"direct_h2_sni"', '"pow_h2_sni"',
                       '"scan_mode", "balanced"',
                       '"endpoint_cache_path"',
                       '"obfuscation_profile", "balanced"',
                       '"retry_obfuscation_profiles", true',
                       '"h2_fragmentation", true',
                       'uac-pow-clean-h2.json', 'seedCleanHints'):
            self.assertIn(needle, d)
        self.assertNotIn('"scan_mode", "turbo"', d)
        self.assertNotIn('"forced_peer"', d)

    def test_routes_distinct_peers_first(self):
        # 3.0.25: up to 8 distinct peers, peer/SNI interleaved so
        # one filtered SNI or dead MASQUE candidate cannot kill
        # every route the same way (device 2026-12-20 22:37).
        d = read(KT / "DirectEngine.kt")
        self.assertIn("distinctBy { it.first }", d)
        self.assertIn(".take(8)", d)
        self.assertIn("routeList", d)
        self.assertIn("candidate stopped", d)
        self.assertIn("pruneCleanHint", d)

    def test_connect_probe_retries(self):
        d = read(KT / "DirectEngine.kt")
        self.assertIn("probeDeadline", d)
        self.assertIn("CONNECT_PROBE_MS = 12_000L", d)

    def test_tor_faster_bootstrap(self):
        tor = read(KT / "TorEngine.kt")
        self.assertIn("minOf(4, liveBridgeCount)", tor)
        self.assertIn("if (percent >= 90) 45_000 else 20_000", tor)
        self.assertIn('CircuitBuildTimeout 15', tor)
        self.assertIn("SCAN_WORKERS = 16", tor)
        self.assertIn("BATCH_BOOTSTRAP_MS = 60_000L", tor)

    def test_no_fake_connected(self):
        # Ready still requires real CONNECT + TLS trace proof.
        d = read(KT / "DirectEngine.kt")
        self.assertIn("core was listening but not passing traffic", d)
        self.assertIn("SocksTrace.fetch", d)

if __name__ == "__main__":
    unittest.main()
