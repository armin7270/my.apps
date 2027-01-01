import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/problem_report.dart';

void main() {
  group('maskSecrets', () {
    test('masks every secret shape, keeps protocol and label', () {
      const secrets = [
        'hunter2pass',
        'tok_live_abcdef123456',
        'sk-secretkey98765',
        'abc.def.ghi',
        'sessionid=xyz987',
        'https://panel.example/sub?token=SUBSECRET123',
        '550e8400-e29b-41d4-a716-446655440000',
        'user@example.com',
        '09123456789',
        '5.121.199.140',
      ];
      final line = 'password=hunter2pass token: tok_live_abcdef123456 '
          'api_key=sk-secretkey98765 Authorization: Bearer abc.def.ghi '
          'Cookie: sessionid=xyz987 '
          'sub https://panel.example/sub?token=SUBSECRET123 '
          'vless://550e8400-e29b-41d4-a716-446655440000@host:443#NL%20Amsterdam '
          'mail user@example.com mobile 09123456789 ip 5.121.199.140 '
          'local 127.0.0.1 tun 198.18.0.2';
      final out = maskSecrets(line);
      for (final s in secrets) {
        expect(out.contains(s), isFalse, reason: 'leaked $s in $out');
      }
      expect(out, contains('vless://*** (NL Amsterdam)'));
      expect(out, contains('127.0.0.1'));
      expect(out, contains('198.18.0.2'));
      expect(out, contains('***'));
    });
  });

  group('buildProblemReport', () {
    test('fixed template, 300-line cap, empty log, honest status', () {
      final lines = List.generate(350, (i) => 'line $i token=secret$i');
      final report = buildProblemReport(
        generatedAt: DateTime(2027, 1, 1, 10, 30),
        device: '21091116UG',
        os: 'Android 15',
        network: 'Wi-Fi',
        connected: false,
        connecting: true,
        lines: lines,
      );
      expect(report, contains('TipsTopNetwork — گزارش مشکل'));
      expect(report, contains('اپ: TipFree اندروید'));
      expect(report, contains('وضعیت: در حال اتصال'));
      expect(report, contains('--- پایان گزارش ---'));
      expect(report.contains('line 49 '), isFalse);
      expect(report, contains('line 349 token=***'));
      expect(report.contains('secret349'), isFalse);

      final empty = buildProblemReport(
        generatedAt: DateTime(2027, 1, 1),
        device: 'x',
        os: 'y',
        network: 'داده موبایل',
        connected: false,
        connecting: false,
        lines: const [],
      );
      expect(empty, contains('لاگی ثبت نشده'));
      expect(empty, contains('وضعیت: قطع'));
    });
  });
}
