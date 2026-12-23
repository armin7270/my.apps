import pathlib, unittest
R=pathlib.Path(__file__).resolve().parent.parent
def read(p): return (R/p).read_text()
class Diag3032(unittest.TestCase):
    def test_direct_core_matures(self):
        d=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/DirectEngine.kt")
        self.assertIn("FIRST_ROUTE_BUDGET_MS = 30_000L",d)
        self.assertIn("scanCache",d)
        self.assertIn('File(directory, "endpoint-cache.json").delete()',d)
        self.assertGreaterEqual(d.count("deadline - 3_000"),3)
    def test_gamedns_domain(self):
        g=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/CleanGameEngines.kt")
        self.assertGreaterEqual(g.count("domainConnect = true"),3)
    def test_diagnostic_honest(self):
        m=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/MainActivity.kt")
        self.assertIn("allNetworks",m)
        self.assertIn("direct-underlay",read("lib/main.dart"))
        self.assertIn("scope:",read("lib/core/diagnostic_report.dart"))
    def test_race_window(self):
        o=read("lib/core/orchestrator.dart")
        self.assertIn("pingMs > 2000",o)
        self.assertIn("Duration(seconds: 30) - elapsed",o)  # 3.0.39: 40s window parked ready Tor
if __name__=="__main__": unittest.main()
