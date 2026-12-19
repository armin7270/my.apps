"""Static contract tests for the TIP Front / TIP Conduit / TIP Front CDN prototypes.

No Flutter/Kotlin toolchain is assumed here; these assert the native
config-construction invariants in PowEngine.kt source (the same file
CI compiles), mirroring the Dart adapter/orchestrator tests:

- Front: direct Psiphon, NO UpstreamProxyURL, only FRONTED-MEEK-*.
- Conduit: inproxy client on, only INPROXY-WEBRTC-* protocols.
- Front CDN: only FRONTED-MEEK-CDN-*, core built-in live edge scan
  enabled, no hardcoded public edge IP/SNI in app code.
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
        # Official Front stays the stock fronted-meek family; the CDN
        # family belongs only to the separate FRONT_CDN strategy.
        front_block = POW.split("Mode.FRONT -> Strategy(")[1].split("Mode.CONDUIT")[0]
        self.assertNotIn("CDN", front_block)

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
        self.assertIn("udpBlocked = mode == Mode.FRONT || mode == Mode.FRONT_CDN", POW)

    def test_prototype_probe_is_fresh_not_cached(self):
        self.assertIn("fresh = mode != Mode.POW", POW)

    def test_registered_native_and_ui(self):
        self.assertIn("PowEngine.Mode.FRONT", MAIN_KT)
        self.assertIn("PowEngine.Mode.CONDUIT", MAIN_KT)
        self.assertIn("'TIP Front'", MAIN_DART)
        self.assertIn("'TIP Conduit'", MAIN_DART)
        self.assertIn("'tip_front': 'TIP Front'", MAIN_DART)
        self.assertIn("'tip_conduit': 'TIP Conduit'", MAIN_DART)
        self.assertIn("PowEngine.Mode.FRONT_CDN", MAIN_KT)
        self.assertIn("'TIP Front CDN'", MAIN_DART)
        self.assertIn("'tip_front_cdn': 'TIP Front CDN'", MAIN_DART)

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

    def test_front_cdn_protocols_only_cdn_family(self):
        for proto in (
            "FRONTED-MEEK-CDN-OSSH",
            "FRONTED-MEEK-CDN-HTTP-OSSH",
            "FRONTED-MEEK-CDN-QUIC-OSSH",
        ):
            self.assertIn(f'"{proto}"', POW)
        self.assertIn('Mode.FRONT_CDN -> "tip_front_cdn"', POW)

    def test_front_cdn_builtin_live_scan_no_hardcoded_edge(self):
        # Edge IP/SNI selection is the custom core's built-in live
        # scan; app code must not hardcode public (burned) pairs.
        self.assertIn('put("FrontedMeekCDNScanUseBuiltInSpec", true)', POW)
        self.assertIn("if (mode == Mode.FRONT_CDN) {", POW)
        for burned in ("pypi.org", "a248.e.akamai.net", "23.215.", "92.123."):
            self.assertNotIn(burned, POW)
        # CDN scan keys only for FRONT_CDN, never for PoW/Front/Conduit.
        self.assertEqual(POW.count('put("FrontedMeekCDNScanUseBuiltInSpec"'), 1)

    def test_manual_only_in_dart(self):
        self.assertEqual(ADAPTERS.count("bool get autoEligible => false"), 3)
        self.assertIn("? a.autoEligible", ORCH)

    # Device 2026-12-19 hang: while TIP Front/Conduit were
    # connecting, the disc and engine tiles were disabled for the
    # whole budget — no disconnect, no switch. Cancel must stay
    # reachable and wired end to end.
    def test_cancel_while_connecting_ui_never_dead(self):
        self.assertNotIn("onTap: busy ? null : _onDiscTap", MAIN_DART)
        self.assertIn("onTap: _onDiscTap", MAIN_DART)
        self.assertNotIn(
            "onTap: busy ? null : () => setState(() => engine = name)",
            MAIN_DART,
        )
        self.assertIn("onTap: () => _selectEngine(name)", MAIN_DART)
        self.assertIn("unawaited(cancelConnect());", MAIN_DART)
        self.assertIn("cancelConnect(thenEngine: name)", MAIN_DART)
        self.assertIn("connect cancelled by user", MAIN_DART)
        self.assertIn("cancelToken: token", MAIN_DART)

    def test_cancel_token_bound_through_orchestrator_and_adapters(self):
        self.assertIn("CancelToken? cancelToken", ORCH)
        self.assertIn("a.cancelToken = cancelToken", ORCH)
        self.assertIn("cancelled by user", ORCH)
        # Every native phase carries the token; stop() never does.
        self.assertEqual(ADAPTERS.count("cancelToken: cancelToken"), 5)
        self.assertIn("CancelToken? cancelToken;", ADAPTERS)

    def test_native_cancel_checks_in_retry_and_bind(self):
        # Retry loop and bind wait honour the handler cancel flag
        # promptly instead of burning the whole budget.
        self.assertIn(
            'if (cancelled()) throw EngineException("CANCELLED", "$label start cancelled")',
            POW,
        )
        self.assertIn("bindLatch.await(100, TimeUnit.MILLISECONDS)", POW)
        self.assertNotIn("bindLatch.await(minOf(budgetMs, BIND_WAIT_MS)", POW)


if __name__ == "__main__":
    unittest.main()
