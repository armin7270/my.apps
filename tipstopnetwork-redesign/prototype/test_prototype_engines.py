"""Static contract tests for the TIP Front / TIP Conduit prototypes.

No Flutter/Kotlin toolchain is assumed here; these assert the native
config-construction invariants in PowEngine.kt source (the same file
CI compiles), mirroring the Dart adapter/orchestrator tests:

- Front: direct Psiphon, NO UpstreamProxyURL, only FRONTED-MEEK-*.
- Conduit: inproxy client on, only INPROXY-WEBRTC-* protocols.
- Inproxy off for PoW/Front; EgressRegion carries the lock.
- Prototype TUN disallows our own package (DNS-loop lesson).
- Prototypes are manual-only (autoEligible=false in Dart).
"""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
POW = (ROOT / "android/app/src/main/kotlin/ir/tipstopnetwork/app/PowEngine.kt").read_text()
ADAPTERS = (ROOT / "lib/core/adapters.dart").read_text()
ORCH = (ROOT / "lib/core/orchestrator.dart").read_text()
MAIN_KT = (ROOT / "android/app/src/main/kotlin/ir/tipstopnetwork/app/MainActivity.kt").read_text()
MAIN_DART = (ROOT / "lib/main.dart").read_text()


class PrototypeEngineContractTests(unittest.TestCase):
    def test_front_protocols_only_fronted_meek(self):
        self.assertIn(
            'protocols = listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH")',
            POW,
        )
        # Not the custom Akamai/Fastly model.
        self.assertNotIn("FRONTED-MEEK-CDN-OSSH", POW.replace(
            "NOT the custom Akamai/Fastly\n *    FRONTED-MEEK-CDN-OSSH", ""))

    def test_conduit_protocols_only_inproxy_webrtc(self):
        for proto in (
            "INPROXY-WEBRTC-OSSH",
            "INPROXY-WEBRTC-SSH",
            "INPROXY-WEBRTC-TLS-OSSH",
            "INPROXY-WEBRTC-QUIC-OSSH",
        ):
            self.assertIn(f'"{proto}"', POW)

    def test_upstream_proxy_only_when_outer_port_present(self):
        # The put is guarded; prototype start passes outerPort=null.
        self.assertIn("if (outerPort != null) {", POW)
        self.assertIn('put("UpstreamProxyURL", "socks5://127.0.0.1:$outerPort")', POW)
        self.assertIn("startPsiphon(\n                        strategy, null,", POW)

    def test_inproxy_only_for_conduit(self):
        self.assertIn('put("InproxyEnabled", mode == Mode.CONDUIT)', POW)
        self.assertIn('put("InproxyAllowClient", mode == Mode.CONDUIT)', POW)
        self.assertNotIn('put("InproxyEnabled", true)', POW)

    def test_egress_region_is_lock(self):
        self.assertIn('put("EgressRegion", lock ?: "")', POW)

    def test_prototype_tun_disallows_own_package(self):
        self.assertIn("disallowOwnPackage = true", POW)
        self.assertIn("udpBlocked = mode == Mode.FRONT", POW)

    def test_prototype_probe_is_fresh_not_cached(self):
        self.assertIn("fresh = mode != Mode.POW", POW)

    def test_registered_native_and_ui(self):
        self.assertIn("PowEngine.Mode.FRONT", MAIN_KT)
        self.assertIn("PowEngine.Mode.CONDUIT", MAIN_KT)
        self.assertIn("'TIP Front'", MAIN_DART)
        self.assertIn("'TIP Conduit'", MAIN_DART)
        self.assertIn("'tip_front': 'TIP Front'", MAIN_DART)
        self.assertIn("'tip_conduit': 'TIP Conduit'", MAIN_DART)

    def test_wrong_protocol_connection_rejected_and_retried(self):
        # 2026-12-19 device log: Front connected QUIC-OSSH and
        # Conduit connected OSSH despite LimitTunnelProtocols.
        self.assertIn('"WRONG_PROTOCOL"', POW)
        self.assertIn("proto !in strategy.protocols", POW)
        self.assertIn("PROTOTYPE_ATTEMPTS", POW)
        self.assertIn('if (e.code != "WRONG_PROTOCOL") break', POW)

    def test_authoritative_protocol_notice_only(self):
        self.assertIn('"ConnectedServer", "ActiveTunnel"', POW)
        self.assertIn('"ConnectingServer"', POW)
        self.assertIn("attemptProtocol", POW)
        self.assertNotIn("protocol selected", POW)

    def test_tunnel_protocol_pinned_for_prototypes(self):
        self.assertIn("if (mode == Mode.POW) \"\" else strategy.protocols.first()", POW)
        self.assertIn('put("InproxyEnableProxy", false)', POW)
        # InitialLimit phase only for PoW now.
        self.assertIn("if (mode == Mode.POW) {\n            put(\"InitialLimitTunnelProtocols\"", POW)

    def test_tun_starts_vpn_service_like_other_engines(self):
        self.assertIn("private fun ensureVpnService", POW)
        self.assertIn("val service = ensureVpnService(timeoutMs, cancelled)", POW)
        self.assertNotIn(
            'throw EngineException("TUN_FAILED", "TipsVpnService is not running',
            POW,
        )

    def test_log_header_uses_last_attempt_engine(self):
        self.assertIn("lastAttemptEngine = engine;", MAIN_DART)
        self.assertEqual(MAIN_DART.count("engine: lastAttemptEngine ?? engine"), 2)

    def test_manual_only_in_dart(self):
        self.assertEqual(ADAPTERS.count("bool get autoEligible => false"), 2)
        self.assertIn("? a.autoEligible", ORCH)


if __name__ == "__main__":
    unittest.main()
