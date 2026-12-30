import base64, pathlib, re, unittest
R=pathlib.Path(__file__).resolve().parent.parent
def read(p): return (R/p).read_text()
class Xray3048(unittest.TestCase):
    def test_basekey_exactly_32_bytes(self):
        s=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/XrayEngine.kt")
        m=re.search(r'XUDP_BASE_KEY = "([^"]+)"',s); self.assertIsNotNone(m)
        self.assertEqual(len(base64.urlsafe_b64decode(m.group(1)+'='*(-len(m.group(1))%4))),32)
        self.assertIn("XUDP_BASE_KEY,",s)
        self.assertNotIn('"tipstopnetwork-xray",',s)
    def test_scan_lock_and_parallel(self):
        s=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/XrayEngine.kt")
        for marker in ["countryTier","labelCountry","newFixedThreadPool(16)","no Xray profile for lock","xray probe summary"]:
            self.assertIn(marker,s)
    def test_tor_zero_live_and_pow_window_and_speed(self):
        tor=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/TorEngine.kt")
        self.assertIn('"accepted" to live.size',tor)
        self.assertIn("scanCacheEmptyKey",tor)
        self.assertNotIn("launching unprobed batch",tor)
        orch=read("lib/core/orchestrator.dart")
        self.assertIn("this.fastPingMs = 800",orch)
        self.assertIn("autoForeign || effectiveLock != null",orch)
    def test_geph_label_and_ip_ltr(self):
        main=read("lib/main.dart")
        self.assertIn("کشورهای رایگان Geph: NL",main)
        self.assertNotIn("Text(t('رایگان Geph'",main)
        self.assertIn("موتور وصل‌شده:",main)
        self.assertIn("\\u2066${exitIp",main)
    def test_3049_log_fixes(self):
        orch=read("lib/core/orchestrator.dart")
        self.assertIn("GameDNS exit is IR; not a VPN winner",orch)
        tor=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/TorEngine.kt")
        self.assertIn("SCAN_BUDGET_MS = 2_500L",tor)
        self.assertIn("< 600_000",tor)
        main=read("lib/main.dart")
        self.assertIn("auroraGradient",main)
        self.assertIn("0.80, [Color(0xFF8B7CF6)",main)
    def test_version(self):
        self.assertIn("version: 3.0.49+2050",read("pubspec.yaml"))
if __name__=="__main__": unittest.main()
