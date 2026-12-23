import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/diagnostic_report.dart';

void main() {
  test('config counts by protocol never expose secrets', () {
    final counts = configProtocolCounts(
        'vless://uuid-secret@host:443?security=tls#name\n'
        'vmess://base64secret\n'
        'trojan://password@host:443\n'
        'ss://secret@host:8388\n'
        'https://example.com/sub?token=secret\n'
        '\n');
    expect(counts, {
      'vless': 1,
      'vmess': 1,
      'trojan': 1,
      'shadowsocks': 1,
      'subscription': 1,
    });
  });

  test('diagnostic report carries every required section, redacted', () {
    final text = buildDiagnosticReport(
      generatedAt: DateTime(2026, 12, 21, 11, 30, 5),
      platform: 'android',
      selectedEngine: 'Auto',
      lastAttemptEngine: 'Auto',
      lock: 'US',
      status: 'connected',
      connected: true,
      busy: false,
      connectedEngine: 'Tor+WebTunnel',
      exitIp: '203.0.113.7',
      exitCountry: 'US',
      pingMs: 321,
      native: const {
        'package': 'ir.tipstopnetwork.app',
        'versionName': '3.0.41',
        'versionCode': '2042',
        'manufacturer': 'Xiaomi',
        'brand': 'Redmi',
        'model': 'Note',
        'device': 'pissarro',
        'androidRelease': '14',
        'sdkInt': 34,
        'abi': 'arm64-v8a',
        'operator': 'Irancell',
        'networkType': 'cellular',
        'networkValidated': true,
        'vpnTransportActive': true,
        'nativeLibraries': 'libgojni.so,libgopsi.so',
        'coreClasses': 'psi.Psi=present,libv2ray=present',
      },
      settings: const {'kill-switch': true, 'pow-sni': 'chatgpt.com'},
      selfTest: const {
        'dnsOk': true,
        'dnsMs': 12,
        'traceOk': true,
        'traceMs': 100,
        'probeIp': '203.0.113.7',
        'probeCountry': 'US',
        'httpsOk': true,
        'httpsMs': 321,
        'verdict': 'alreadyConnected',
      },
      configCounts: const {'vless': 2, 'subscription': 1},
      lines: const [
        '[2026-12-21 11:29:01] connect requested engine=Auto lock=US',
        '[2026-12-21 11:29:20] TIP PoW · start · rejected — '
            'token=supersecret failed',
        '[2026-12-21 11:29:40] connected engine=Tor+WebTunnel exit=US',
      ],
    );
    for (final needle in [
      'TipFree diagnostic report for Ana',
      'generated: 2026-12-21 11:30:05',
      '[app and cores]',
      'app-version: 3.0.41+2042',
      'core-classes: psi.Psi=present',
      '[device and OS]',
      'model: Note',
      'android: 14 (sdk 34)',
      '[current state]',
      'stuck-point: none (connected)',
      '[last error]',
      'TIP PoW',
      '[network]',
      'operator: Irancell',
      'exit-ip: 203.0.113.7',
      'ping-ms: 321',
      '[settings - secrets redacted]',
      'kill-switch: true',
      '[self-test - live probe]',
      'dns-ok: true',
      'verdict: alreadyConnected',
      '[configs - counts only, no secrets]',
      'total: 3',
      'vless: 2',
      '[recent actions - exact times]',
      '[2026-12-21 11:29:01] connect requested',
      '[full activity log - exact times]',
    ]) {
      expect(text, contains(needle), reason: needle);
    }
    expect(text, isNot(contains('supersecret')));
    expect(text, contains('[redacted]'));
    expect(diagnosticFileName(DateTime(2026, 12, 21, 11, 30, 5)),
        'tipfree-diagnostic-3.0.41-20261221-113005.txt');
  });
  test('benign LocalProxyError and eligibility skips are not errors', () {
    final text = buildDiagnosticReport(
      generatedAt: DateTime(2026, 12, 23, 4, 24, 5),
      platform: 'android',
      selectedEngine: 'Auto',
      lastAttemptEngine: 'Auto',
      lock: 'US',
      status: 'connected',
      connected: true,
      busy: false,
      connectedEngine: 'TIP PoW',
      exitIp: '104.236.216.106',
      exitCountry: 'US',
      pingMs: 1399,
      native: const {},
      settings: const {},
      selfTest: const {},
      configCounts: const {},
      lines: const [
        '[2026-12-23 04:23:24] GameDNS · scan · skipped — cannot deliver US',
        '[2026-12-23 04:23:44] TIP PoW · tun · testing ping=1399ms — race winner',
        '[2026-12-23 04:23:44] TIP PoW · start · testing — TIP PoW core notice: LocalProxyError',
        '[2026-12-23 04:23:53] connected engine=TIP PoW exit=US',
      ],
    );
    expect(text, contains('stuck-point: none (connected)'));
    expect(text, contains('[last error]\nnone recorded'));
  });

  test('3.0.39: cancelled Tor is not last-error; wifi vs SIM split', () {
    final text = buildDiagnosticReport(
      generatedAt: DateTime(2026, 12, 23, 6, 2, 43),
      platform: 'android',
      selectedEngine: 'Auto',
      lastAttemptEngine: 'Auto',
      lock: 'US',
      status: 'connected',
      connected: true,
      busy: false,
      connectedEngine: 'TIP PoW',
      exitIp: '104.131.183.182',
      exitCountry: 'US',
      pingMs: 954,
      native: const {
        'operator': 'Wi-Fi',
        'simOperator': 'Irancell',
        'networkType': 'wifi',
      },
      settings: const {},
      selfTest: const {},
      configCounts: const {},
      lines: const [
        '[2026-12-23 06:02:09] Tor+WebTunnel · start · skipped — cancelled — TIP PoW TUN is up',
        '[2026-12-23 06:02:09] Tor+WebTunnel · start · rejected — EngineException(nativeError/CANCELLED): phase start cancelled',
        '[2026-12-23 06:02:14] connected engine=TIP PoW exit=US',
      ],
    );
    expect(text, contains('[last error]\nnone recorded'));
    expect(text, contains('operator: Wi-Fi'));
    expect(text, contains('sim-operator: Irancell'));
    expect(text, contains('network-type: wifi'));
    expect(text, contains('ping-ms: 954'));
  });

  test('3.0.41: stale error before latest connect is not last-error', () {
    final text = buildDiagnosticReport(
      generatedAt: DateTime(2026, 12, 23, 11, 27, 53),
      platform: 'android',
      selectedEngine: 'Auto',
      lastAttemptEngine: 'Auto',
      lock: 'BG',
      status: 'connected',
      connected: true,
      busy: false,
      connectedEngine: 'Tor+WebTunnel',
      exitIp: '45.9.156.22',
      exitCountry: 'BG',
      pingMs: 721,
      native: const {},
      settings: const {},
      selfTest: const {},
      configCounts: const {},
      lines: const [
        '[2026-12-23 11:27:05] Tor+WebTunnel · traffic · rejected — EngineException(nativeError/INTERNAL): SocketException: Connection reset',
        '[2026-12-23 11:27:41] connected engine=Tor+WebTunnel exit=BG 45.9.156.22',
      ],
    );
    expect(text, contains('[last error]\nnone recorded'));
  });
}
