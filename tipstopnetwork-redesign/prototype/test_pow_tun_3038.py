import pathlib, unittest
R = pathlib.Path(__file__).resolve().parent.parent
def read(p): return (R/p).read_text()
class T(unittest.TestCase):
    def test_pow_tun_disallows_own_package(self):
        self.assertIn("service.startTun(mtu, dns, splitPort, disallowOwnPackage = true, powThroughput = true)",
                      read("android/app/src/main/kotlin/ir/tipstopnetwork/app/PowEngine.kt"))
    def test_fast_stage_disables_tactics(self):
        s=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/PowEngine.kt")
        self.assertIn('put("DisableTactics", strategy.disableTactics)',s)
        self.assertIn("disableTactics = true",s)
    def test_only_active_tunnel_emits_connected(self):
        s=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/PowEngine.kt")
        self.assertNotIn('"ConnectedServer", "ActiveTunnel"',s)
    def test_geph_cached_countries(self):
        self.assertIn("allowedCountries",read("android/app/src/main/kotlin/ir/tipstopnetwork/app/GephEngine.kt"))
    def test_xray_auto_eligibility(self):
        self.assertIn("bool get autoEligible => hasProfile",read("lib/core/adapters.dart"))
    def test_diagnostic_skips_not_errors(self):
        self.assertIn("has no exit in",read("lib/core/diagnostic_report.dart"))
    def test_version(self):
        self.assertIn("version: 3.0.44+2045",read("pubspec.yaml"))
if __name__=="__main__": unittest.main()
