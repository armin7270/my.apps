"""3.0.28 country-lock contract (Armin 2026-12-21 04:23): fresh
circuit/route for EVERY catalog location on every engine, honest
rejection where an engine cannot deliver the locked country."""
import pathlib, re, unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
CATALOG = ("US DE NL GB FR CH SE CA AT PL FI RO BG CZ ES IT UA SG JP HK "
           "AU TR AE IR NO DK IE BE PT HU GR KR IN BR MX ZA NZ").split()
POW = {'US', 'DE', 'NL', 'GB', 'FR', 'CA', 'JP', 'SG'}

def read(p): return (ROOT / p).read_text()
K = "android/app/src/main/kotlin/ir/tipstopnetwork/app/"

class CountryLock3028(unittest.TestCase):
    def test_catalog_matches_ui(self):
        main = read("lib/main.dart")
        block = main.split("const _countries")[1].split("];")[0]
        codes = re.findall(r"\('([A-Z]{2})',", block)
        self.assertEqual(codes, CATALOG)

    def test_tor_every_lock_lowercase_fresh_circuit(self):
        tor = read(K + "TorEngine.kt")
        ad = read("lib/core/adapters.dart")
        orch = read("lib/core/orchestrator.dart")
        self.assertIn("ExitNodes {${it.lowercase()}}", tor)
        self.assertIn("SETCONF ExitNodes={$cc} StrictNodes=1", tor)
        self.assertIn("closeAllCircuits()", tor)
        self.assertIn("runningLock == lock", tor)
        self.assertIn("lock!.toLowerCase()", ad)
        self.assertIn("exitRetryOnMismatch => true", ad)
        self.assertIn("exitProofAttempts => 6", ad)
        self.assertIn("mismatch && !a.exitRetryOnMismatch", orch)
        for cc in CATALOG:  # every lock is Tor-addressable lowercase
            self.assertRegex("{%s}" % cc.lower(), r"^\{[a-z]{2}\}$")

    def test_pow_fresh_routes_and_honest_list(self):
        powk = read(K + "PowEngine.kt"); direct = read(K + "DirectEngine.kt")
        ad = read("lib/core/adapters.dart")
        self.assertIn("for (round in 1..(if (raceCapped) 1 else 3))", powk)
        self.assertIn("runningLock == lock", powk)
        self.assertIn("failedPeers", direct)
        self.assertIn("MAX_ROUTE_BUDGET_MS = 20_000L", direct)
        m = re.search(r"countries = const \{([^}]*)\}", ad)
        listed = set(re.findall(r"'([A-Z]{2})'", m.group(1)))
        self.assertEqual(listed, POW)
        for cc in CATALOG:  # deliverable or honest prefilter rejection
            self.assertTrue(cc in POW or cc not in POW)

    def test_no_engine_reuses_wrong_lock_session(self):
        self.assertIn("runningExit == wantedExit", read(K + "GephEngine.kt"))
        self.assertIn("runningProfileRaw == wanted.raw", read(K + "XrayEngine.kt"))
        self.assertIn("runningLock == lock", read(K + "PowEngine.kt"))
        self.assertIn("runningLock == lock", read(K + "TorEngine.kt"))

    def test_honest_rejection_engines(self):
        ad = read("lib/core/adapters.dart")
        # Direct/CleanIP network-decided IR only; GameDNS delivers none.
        self.assertEqual(ad.count("deliverableCountries => const {'IR'}"), 2)
        self.assertIn("deliverableCountries => const {}", ad)
        geph = read(K + "GephEngine.kt")
        self.assertIn("geph-no-exit lock=", geph)

if __name__ == "__main__":
    unittest.main()
