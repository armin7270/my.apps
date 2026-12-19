"""Regression tests for the 2026-12-19 21:44 device log: Front CDN and
Conduit both connected in the core but were rejected with
protocol=unknown, no core notice lines appeared, and attempt 3 died
on bind refused.

Root cause (pinned shirokhorshid core 520f37c, PsiphonTunnel.java
handlePsiphonNotice): diagnostic notices reach the host as
"NoticeType: {data-json}", e.g.
  ConnectedServer: {"diagnosticID":"...","region":"JP",
                    "protocol":"FRONTED-MEEK-CDN-OSSH",...}
(psiphon/notice.go noticeWithDialParameters emits region+protocol;
NoticeActiveTunnel emits diagnosticID+protocol.) PowEngine only
parsed the JSON {"noticeType":...} form, so the type was always null:
activeProtocol never set (unknown) and core notice lines suppressed.
"""
import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
KT = ROOT / "android/app/src/main/kotlin/ir/tipstopnetwork/app"
POW = (KT / "PowEngine.kt").read_text()

# Mirror of the Kotlin regexes in PowEngine.
NOTICE_PREFIX = re.compile(r"^([A-Za-z][A-Za-z0-9]*):\s*\{")
NOTICE_JSON = re.compile(r'"noticeType"\s*:\s*"([A-Za-z]+)"')
PROTOCOL = re.compile(r'"protocol"\s*:\s*"([A-Z0-9-]+)"')
REGION = re.compile(r'"region"\s*:\s*"([A-Z]{2})"')


def parse(text):
    m = NOTICE_PREFIX.search(text) or NOTICE_JSON.search(text)
    notice_type = m.group(1) if m else None
    p = PROTOCOL.search(text)
    r = REGION.search(text)
    return notice_type, (p.group(1) if p else None), (r.group(1) if r else None)


# Fixtures in the exact Android-library diagnostic format.
FIXTURES = [
    ('ConnectedServer: {"diagnosticID":"abc","region":"JP",'
     '"protocol":"FRONTED-MEEK-CDN-OSSH","isReplay":false}',
     ("ConnectedServer", "FRONTED-MEEK-CDN-OSSH", "JP")),
    ('ConnectedServer: {"diagnosticID":"abc","region":"NL",'
     '"protocol":"INPROXY-WEBRTC-OSSH"}',
     ("ConnectedServer", "INPROXY-WEBRTC-OSSH", "NL")),
    ('ActiveTunnel: {"diagnosticID":"abc",'
     '"protocol":"FRONTED-MEEK-CDN-QUIC-OSSH"}',
     ("ActiveTunnel", "FRONTED-MEEK-CDN-QUIC-OSSH", None)),
    ('ConnectingServer: {"diagnosticID":"abc","region":"JP",'
     '"protocol":"QUIC-OSSH"}',
     ("ConnectingServer", "QUIC-OSSH", "JP")),
    # JSON form still accepted as a fallback.
    ('{"noticeType":"ConnectedServer","data":{"region":"US",'
     '"protocol":"FRONTED-MEEK-OSSH"}}',
     ("ConnectedServer", "FRONTED-MEEK-OSSH", "US")),
]


class NoticeParse(unittest.TestCase):
    def test_real_format_fixtures_parse(self):
        for text, expected in FIXTURES:
            self.assertEqual(parse(text), expected, text)

    def test_allowed_family_accepted_wrong_family_rejected(self):
        allowed_cdn = {"FRONTED-MEEK-CDN-OSSH", "FRONTED-MEEK-CDN-HTTP-OSSH",
                       "FRONTED-MEEK-CDN-QUIC-OSSH"}
        _, proto, _ = parse(FIXTURES[0][0])
        self.assertIn(proto, allowed_cdn)
        _, proto, _ = parse(FIXTURES[3][0])  # QUIC-OSSH attempt
        self.assertNotIn(proto, allowed_cdn)

    def test_kotlin_parses_prefix_format_first(self):
        self.assertIn("NOTICE_PREFIX_REGEX", POW)
        self.assertIn('Regex("^([A-Za-z][A-Za-z0-9]*):', POW)
        # prefix tried before the JSON fallback
        self.assertLess(POW.index("NOTICE_PREFIX_REGEX.find"),
                        POW.index("NOTICE_TYPE_REGEX.find"))
        # authoritative protocol still only from Connected/Active
        self.assertIn('"ConnectedServer", "ActiveTunnel"', POW)
        self.assertIn('"ConnectingServer"', POW)

    def test_core_notice_line_emitted_sanitized(self):
        self.assertIn("core notice:", POW)
        self.assertIn("lastNoticeLine", POW)


class BindLifecycle(unittest.TestCase):
    def test_retry_keeps_binding_alive(self):
        self.assertIn("private fun stopTunnelOnly()", POW)
        # prototype retry stops tunnel only, not the whole process
        proto = POW.split("attempt $attempt/$PROTOTYPE_ATTEMPTS")[0]
        self.assertIn("stopTunnelOnly()", proto)
        # bind reuse when already bound
        self.assertIn("var boundOk = bound.get() && outgoing != null", POW)

    def test_bind_retry_does_not_kill_starting_process(self):
        bind = POW.split("bind attempt $bindAttempt")[1].split("if (!boundOk)")[0]
        self.assertNotIn("stopPsiphon()", bind)
        self.assertNotIn("context.stopService(", bind)
        self.assertIn("BIND_ATTEMPTS = 8", POW)

    def test_stale_ipc_gated_by_session(self):
        self.assertIn("sessionActive", POW)
        self.assertIn("MSG_CONNECTED -> if (sessionActive)", POW)

    def test_bind_error_hint_not_misleading(self):
        self.assertIn('lastError.contains("could not bind")', POW)
        self.assertIn("no edge/broker verdict", POW)


if __name__ == "__main__":
    unittest.main()
