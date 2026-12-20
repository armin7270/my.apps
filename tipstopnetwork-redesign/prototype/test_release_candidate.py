"""Contract tests for the TipFree Android release candidate (Armin,
2026-12-19 23:35): the three prototype engines (TIP Front, TIP
Conduit, TIP Front CDN) are OUT of the release path — no UI tile, no
adapter, no native registration, no custom core — while the premium
design, cancel-while-connecting, Auto post-TUN proof/fallback,
stay in.
"""
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
REPO = ROOT.parent
KT = ROOT / "android/app/src/main/kotlin/ir/tipstopnetwork/app"

BANNED = (
    "TIP Front", "TIP Conduit", "tip_front", "tip_conduit",
    "FrontAdapter", "ConduitAdapter", "FrontCdnAdapter",
    "FRONTED-MEEK-CDN", "INPROXY-WEBRTC", "FrontedMeekCDN",
    "shirokhorshid",
)


def read(p):
    return p.read_text()


class ReleaseCandidate(unittest.TestCase):
    def test_no_prototype_engines_anywhere_in_release(self):
        targets = [
            ROOT / "lib/main.dart",
            ROOT / "lib/core/adapters.dart",
            ROOT / "lib/core/engine_contract.dart",
            ROOT / "lib/core/orchestrator.dart",
            KT / "MainActivity.kt",
            KT / "PowEngine.kt",
            REPO / ".github/workflows/tipstopnetwork-redesign.yml",
            ROOT / "NOTICE.md",
        ]
        for p in targets:
            text = read(p)
            for banned in BANNED:
                self.assertNotIn(banned, text, f"{banned} in {p.name}")

    def test_official_pinned_core_only(self):
        wf = read(REPO / ".github/workflows/tipstopnetwork-redesign.yml")
        # Stock pinned Psiphon AAR with SHA check; no custom core build.
        self.assertIn("psiphontunnel-2.0.44.aar", wf)
        self.assertIn("sha256sum -c", wf)
        self.assertNotIn("psiphon-GPL-3.0", wf)
        self.assertNotIn("gomobile bind", wf)
        pow_ = read(KT / "PowEngine.kt")
        self.assertIn('put("InproxyEnabled", false)', pow_)
        self.assertIn('put("InproxyAllowClient", false)', pow_)

    def test_release_engine_set_exact(self):
        main = read(ROOT / "lib/main.dart")
        rail = main.split("const engines = [")[1].split("];")[0]
        for name in ("'Auto'", "'TIP PoW'", "'Tor+WebTunnel'", "'Geph'"):
            self.assertIn(name, rail)
        adapters = read(ROOT / "lib/core/adapters.dart")
        for cls in ("PowAdapter(b)", "TorAdapter(b)", "GephAdapter(b)"):
            self.assertIn(cls, adapters)

    def test_cancel_while_connecting_kept(self):
        orch = read(ROOT / "lib/core/orchestrator.dart")
        self.assertIn("cancelled by user", orch)
        main = read(ROOT / "lib/main.dart")
        self.assertIn("لغو اتصال", main)
        self.assertIn("'Cancel'", main)

    def test_auto_fallback_kept(self):
        orch = read(ROOT / "lib/core/orchestrator.dart")
        self.assertIn("probeThroughTun", orch)
        self.assertIn("post-TUN proof failed", orch)

    def test_clean_set_no_removed_engines(self):
        # Armin 2026-12-19 23:57: only Auto/PoW/Tor/Geph; Direct,
        # Clean IP, GameDNS and prototypes gone from UI/contract/
        # native registration. Internal WARP layer stays for PoW.
        main = read(ROOT / "lib/main.dart")
        rail = main.split("const engines = [")[1].split("];")[0]
        for gone in ("TIP Direct", "Clean IP", "GameDNS",
                     "TIP Front", "TIP Conduit"):
            self.assertNotIn(gone, rail)
        self.assertIn("migrateEngineSelection", main)
        self.assertIn("engines.contains(saved) ? saved! : 'Auto'", main)
        adapters = read(ROOT / "lib/core/adapters.dart")
        for gone in ("DirectAdapter", "CleanIpAdapter", "GameDnsAdapter"):
            self.assertNotIn("class " + gone, adapters)
        activity = read(KT / "MainActivity.kt")
        self.assertNotIn("CleanIpEngine", activity)
        self.assertNotIn("GameDnsEngine", activity)
        self.assertNotIn('register(direct)', activity)
        self.assertIn("PowEngine(applicationContext, direct)", activity)
        self.assertFalse((KT / "CleanGameEngines.kt").exists())

    def test_candidate_version(self):
        pub = read(ROOT / "pubspec.yaml")
        self.assertIn("version: 3.0.25+2026", pub)


if __name__ == "__main__":
    unittest.main()


class PowOuterLegBudget(unittest.TestCase):
    """Device 2026-12-19 23:50: PoW US scan healthy, outer leg died
    with 'Direct core not ready within 4965ms' — the 45s outer cap
    split across routes starved the last one."""

    def test_outer_budget_and_route_floor(self):
        pow_ = read(KT / "PowEngine.kt")
        self.assertIn("OUTER_BUDGET_MS = 90_000L", pow_)
        direct = read(KT / "DirectEngine.kt")
        self.assertIn("MIN_ROUTE_BUDGET_MS = 25_000L", direct)
        # deadline extends instead of starting a starved route
        self.assertIn("remaining < MIN_ROUTE_BUDGET_MS", direct)
        self.assertIn("deadline += MIN_ROUTE_BUDGET_MS - remaining", direct)
        # retry falls through to the next scan endpoint
        self.assertIn("trying next scan endpoint", direct)

    def test_stage_logs_and_cancel(self):
        pow_ = read(KT / "PowEngine.kt")
        for stage in ("preparing Direct/WARP outer leg",
                      "outer leg ready in",
                      "starting Psiphon strategy"):
            self.assertIn(stage, pow_)
        direct = read(KT / "DirectEngine.kt")
        self.assertIn("Direct/WARP stage: preparing outer leg route", direct)
        # cancel still honoured inside acquire/acquireOnce loops
        self.assertIn('throw EngineException("CANCELLED", "direct start cancelled")',
                      direct)
        adapters = read(ROOT / "lib/core/adapters.dart")
        self.assertIn("powStartTimeout = Duration(seconds: 210)", adapters)
