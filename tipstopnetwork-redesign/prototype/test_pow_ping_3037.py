import pathlib, unittest
ROOT = pathlib.Path(__file__).resolve().parent.parent
def read(p): return (ROOT/p).read_text()
class PowPing3037(unittest.TestCase):
    def test_fast_protocols_first(self):
        s = read("android/app/src/main/kotlin/ir/tipstopnetwork/app/PowEngine.kt")
        fast = s.index("fast protocols through WARP")
        meek = s.index("UNFRONTED-MEEK-OSSH", fast)
        stage1 = s[fast:meek]
        for p in ["SSH", "OSSH", "TLS-OSSH", "SHADOWSOCKS-OSSH"]:
            assert p in stage1
        assert "MEEK" not in stage1.split("workerPool")[0]
    def test_diagnostic_benign(self):
        s = read("lib/core/diagnostic_report.dart")
        assert "core notice: localproxyerror" in s
        assert "none (connected)" in s
    def test_geph_dedupe_and_cache(self):
        s = read("android/app/src/main/kotlin/ir/tipstopnetwork/app/GephEngine.kt")
        assert "distinctBy" in s
        assert "geph-cache" in s
if __name__ == "__main__":
    unittest.main()
