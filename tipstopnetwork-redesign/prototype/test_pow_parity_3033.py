import pathlib, unittest
R=pathlib.Path(__file__).resolve().parent.parent
def read(p): return (R/p).read_text()
class PowParity3033(unittest.TestCase):
    def test_early_exit_scan(self):
        d=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/DirectEngine.kt")
        self.assertIn("ExecutorCompletionService",d)
        self.assertIn("earlyWinner",d)
        self.assertIn("3/3 samples",d)
        self.assertIn('"npmjs.com", "chatgpt.com"',d)
        self.assertIn('"scan_mode", scanMode',d)
        self.assertIn("CACHE_MAX_AGE_MS",d)
        self.assertIn("forgetRememberedRoute",d)
        self.assertIn("dropped stale cached WARP endpoint",d)
    def test_native_single_strategy(self):
        p=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/PowEngine.kt")
        self.assertIn("native selection through WARP",p)
        self.assertIn("workerPool = 50",p)
        self.assertIn("candidateCount = 50",p)
        self.assertIn("FRONTED-MEEK-OSSH",p)
        self.assertIn("UNFRONTED-MEEK-SESSION-TICKET-OSSH",p)
        self.assertNotIn("domain-fronted (CDN)",p)
        self.assertNotIn("direct through WARP",p)
    def test_post_tun_retry(self):
        p=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/PowEngine.kt")
        self.assertIn("VPN mode (PowPsiphonService)",p)  # 3.0.39 VPN-mode root fix
        self.assertIn('kind == "LocalProxyError"',p)
    def test_no_customer_uac(self):
        for f in ["DirectEngine.kt","PowEngine.kt"]:
            t=read(f"android/app/src/main/kotlin/ir/tipstopnetwork/app/{f}")
            self.assertNotIn('"UAC',t)
if __name__=="__main__": unittest.main()
