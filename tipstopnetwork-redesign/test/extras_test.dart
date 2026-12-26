// 3.0.25 extras: pure-logic tests for every added feature
// (QR/file/clipboard import parsing, config builder, auto-fetch
// parsing, ECH resolution parsing, speed-test math, live graph
// series, monthly ledger deltas, GPS validation, pause timing).
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/extras.dart';

void main() {
  group('xray profile import (QR/file/clipboard funnel)', () {
    const vless =
        'vless://11111111-2222-3333-4444-555555555555@example.com:443'
        '?type=ws&security=tls&sni=cdn.example.com&path=%2Fws#My%20Server';
    const trojan = 'trojan://secret@trojan.example.net:8443?sni=a.b.c#T1';

    test('parses vless with label/security/network/sni', () {
      final link = parseXrayLink(vless)!;
      expect(link.protocol, 'vless');
      expect(link.host, 'example.com');
      expect(link.port, 443);
      expect(link.label, 'My Server');
      expect(link.security, 'tls');
      expect(link.network, 'ws');
      expect(link.sni, 'cdn.example.com');
    });

    test('extracts links from prose, dedupes, drops junk', () {
      final text = 'hello $vless world\n$trojan\n$vless\nnot-a-link';
      expect(extractXrayConfigs(text), [vless, trojan]);
    });

    test('extracts from a base64 subscription body', () {
      final body = base64.encode(utf8.encode('$vless\n$trojan'));
      expect(extractXrayConfigs(body), [vless, trojan]);
    });

    test('empty/junk input extracts nothing, honestly', () {
      expect(extractXrayConfigs(''), isEmpty);
      expect(extractXrayConfigs('just some words'), isEmpty);
      expect(parseXrayLink('https://example.com'), isNull);
      expect(parseXrayLink('vless://'), isNull);
    });

    test('merge keeps existing lines and counts only new', () {
      final merged = mergeXrayProfiles(
          'https://sub.example/list\n$vless', [vless, trojan]);
      expect(merged.added, 1);
      expect(merged.text.split('\n'), [
        'https://sub.example/list',
        vless,
        trojan,
      ]);
    });

    test('cap bounds a hostile import', () {
      final many = [
        for (var i = 0; i < 50; i++)
          'trojan://pw@h$i.example.com:443#s$i',
      ].join('\n');
      expect(extractXrayConfigs(many, cap: 10).length, 10);
    });
  });

  group('config builder', () {
    test('builds a parseable vless link round-trip', () {
      final link = buildXrayLink(
        protocol: 'vless',
        host: 'srv.example.com',
        port: 443,
        credential: '11111111-2222-3333-4444-555555555555',
        label: 'Built',
        network: 'ws',
        security: 'tls',
        sni: 'cdn.example.com',
        path: '/ws',
      )!;
      final parsed = parseXrayLink(link)!;
      expect(parsed.host, 'srv.example.com');
      expect(parsed.label, 'Built');
      expect(parsed.network, 'ws');
      expect(parsed.sni, 'cdn.example.com');
    });

    test('builds vmess/ss/trojan parseable links', () {
      for (final protocol in ['vmess', 'trojan', 'ss']) {
        final link = buildXrayLink(
          protocol: protocol,
          host: 'srv.example.com',
          port: 8443,
          credential: protocol == 'vmess'
              ? '11111111-2222-3333-4444-555555555555'
              : 'secret',
        );
        expect(link, isNotNull, reason: protocol);
        expect(parseXrayLink(link!), isNotNull, reason: protocol);
      }
    });

    test('invalid fields build nothing', () {
      expect(
          buildXrayLink(
              protocol: 'vless', host: '', port: 443, credential: 'x'),
          isNull);
      expect(
          buildXrayLink(
              protocol: 'vless',
              host: 'a b.com',
              port: 443,
              credential: 'x'),
          isNull);
      expect(
          buildXrayLink(
              protocol: 'vless',
              host: 'a.com',
              port: 70000,
              credential: 'x'),
          isNull);
      expect(
          buildXrayLink(
              protocol: 'unknown',
              host: 'a.com',
              port: 443,
              credential: 'x'),
          isNull);
    });
  });

  group('auto-fetch + ECH', () {
    test('sources are jsDelivr mirror first, GitHub raw fallback', () {
      // 3.0.47: raw GitHub stalls on Irancell, so the reachable
      // mirror must not wait behind it.
      expect(autoConfigSources.first, contains('cdn.jsdelivr.net'));
      expect(autoConfigSources.last, contains('raw.githubusercontent.com'));
      expect(autoConfigSources.join(), contains('patterniha/Free-Configs'));
    });

    test('3.0.47: dead/empty/invalid source falls through to mirror',
        () async {
      final tried = <String>[];
      final result = await fetchAutoConfigs(
        sources: const ['https://a.example/list', 'https://b.example/list'],
        fetchBody: (source) async {
          tried.add(source);
          if (source.contains('a.example')) {
            throw const SocketExceptionForTest();
          }
          return '# comment\ntrojan://pw@h.example.com:443#s1\n';
        },
      );
      expect(tried.length, 2);
      expect(result.ok, isTrue);
      expect(result.source, 'https://b.example/list');
      expect(result.configs.length, 1);
      expect(result.failures.length, 1);
    });

    test('3.0.47: body with no valid config does not stop the fetch',
        () async {
      var calls = 0;
      final result = await fetchAutoConfigs(
        sources: const ['https://a.example/list', 'https://b.example/list'],
        fetchBody: (source) async {
          calls++;
          return calls == 1
              ? '<html>blocked</html>'
              : 'vless://u@h.example.com:443?security=tls#x';
        },
      );
      expect(result.ok, isTrue);
      expect(result.configs.length, 1);
    });

    test('3.0.47: all sources failing reports every failure', () async {
      final result = await fetchAutoConfigs(
        sources: const ['https://a.example/list', 'https://b.example/list'],
        fetchBody: (source) async => throw const SocketExceptionForTest(),
      );
      expect(result.ok, isFalse);
      expect(result.configs, isEmpty);
      expect(result.failures.length, 2);
    });

    test('fetched body parses and caps', () {
      final body = [
        for (var i = 0; i < 300; i++) 'trojan://pw@h$i.example.com:443#s$i',
      ].join('\n');
      expect(parseAutoConfigBody(body).length, autoConfigCap);
    });

    test('ech extracted from DoH HTTPS answer', () {
      final ech = 'AEX+DQBB' + 'A' * 40;
      final json = jsonEncode({
        'Answer': [
          {'type': 65, 'data': '1 . alpn="h2,h3" ech="$ech"'},
        ],
      });
      expect(echFromDohJson(json), ech);
      expect(echFromDohJson('{"Answer":[]}'), '');
      expect(echFromDohJson('not json'), '');
      expect(
          echFromDohJson(jsonEncode({
            'Answer': [
              {'type': 65, 'data': '1 . alpn="h2"'},
            ],
          })),
          '');
    });

    test('ech hosts: tls hostnames without own ech only', () {
      final links = [
        'vless://u@1.2.3.4:443?security=tls&sni=cdn.example.com#1',
        'vless://u@host.example.org:443?security=tls#2',
        'vless://u@host.example.org:443?security=reality#3',
        'trojan://pw@h.example.net:443?ech=${'A' * 40}#4',
        'vless://u@1.2.3.4:443?security=tls#5',
      ];
      expect(echHostsNeeded(links),
          ['cdn.example.com', 'host.example.org']);
    });
  });

  group('speed test + live graph math', () {
    test('mbps and formatting', () {
      expect(mbps(1250000, const Duration(seconds: 1)), closeTo(10, 0.001));
      expect(mbps(0, const Duration(seconds: 1)), 0);
      expect(formatBytes(512), '512 B');
      expect(formatBytes(1536), '1.5 KB');
      expect(formatBytes(10 * 1024 * 1024), '10.0 MB');
      expect(formatRate(0), '0 B/s');
    });

    test('graph points normalise and keep spikes', () {
      expect(graphPoints([]), isEmpty);
      expect(graphPoints([0, 0, 0]), [0, 0, 0]);
      final points = graphPoints([0, 50, 100, 25]);
      expect(points, [0, 0.5, 1, 0.25]);
      final many = graphPoints(
          [for (var i = 0; i < 600; i++) i == 300 ? 1000.0 : 1.0]);
      expect(many.length, 60);
      expect(many.reduce((a, b) => a > b ? a : b), 1);
    });
  });

  group('monthly ledger deltas', () {
    test('normal, reset and unsupported counters', () {
      expect(counterDelta(100, 250), 150);
      expect(counterDelta(1000, 40), 40); // reboot reset
      expect(counterDelta(100, -1), 0); // UNSUPPORTED
      expect(counterDelta(-1, 100), 0);
    });

    test('month key', () {
      expect(monthKey(DateTime(2026, 12, 20)), '2026-12');
      expect(monthKey(DateTime(2027, 1, 5)), '2027-01');
    });
  });

  group('gps + pause', () {
    test('coordinate validation', () {
      expect(validCoordinates(35.6892, 51.3890), isTrue);
      expect(validCoordinates(91, 0), isFalse);
      expect(validCoordinates(0, 181), isFalse);
      expect(validCoordinates(0, 0), isFalse);
      expect(validCoordinates(null, 10), isFalse);
      expect(gpsPresets.length, greaterThanOrEqualTo(6));
      for (final preset in gpsPresets) {
        expect(validCoordinates(preset.lat, preset.lng), isTrue,
            reason: preset.nameEn);
      }
    });

    test('pause remaining clamps at zero', () {
      final now = DateTime(2026, 12, 20, 23, 0);
      expect(
          pauseRemaining(
              now.millisecondsSinceEpoch + 15 * 60000, now),
          const Duration(minutes: 15));
      expect(pauseRemaining(now.millisecondsSinceEpoch - 1, now),
          Duration.zero);
      expect(pauseMinuteOptions, [5, 15, 30, 60]);
    });
  });
}


/// Stand-in network failure for auto-fetch fallback tests.
class SocketExceptionForTest implements Exception {
  const SocketExceptionForTest();
  @override
  String toString() => 'SocketExceptionForTest';
}
