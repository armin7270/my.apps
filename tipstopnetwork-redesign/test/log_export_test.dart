import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/engine_contract.dart';
import 'package:tipstopnetwork/core/log_export.dart';

void main() {
  test('sanitize redacts credentials, bearer and URL queries', () {
    final line = sanitizeLogLine(
        'token=abc123 password: hunter2 Bearer xyz '
        'https://x.workers.dev/sub?token=zzz&u=1');
    expect(line, isNot(contains('abc123')));
    expect(line, isNot(contains('hunter2')));
    expect(line, isNot(contains('xyz')));
    expect(line, isNot(contains('zzz')));
    expect(line, contains('[redacted]'));
  });

  test('step line carries engine, phase, state, reason and ping', () {
    final line = stepLogLine(
      const ConnectionStep('TIP Direct', StepPhase.exit, StepState.rejected,
          detail: 'exit IR does not satisfy lock US', pingMs: 42),
      DateTime(2026, 12, 16, 20, 30, 45),
    );
    expect(line, contains('2026-12-16 20:30:45'));
    expect(line, contains('TIP Direct'));
    expect(line, contains('rejected'));
    expect(line, contains('ping=42ms'));
    expect(line, contains('exit IR'));
  });

  test('log text header has version and time; filename has both', () {
    final at = DateTime(2026, 12, 16, 20, 30, 45);
    final text = buildLogText(
      lines: const ['[2026-12-16 20:30:45] connect requested'],
      generatedAt: at,
      platform: 'android',
      engine: 'Auto',
      lock: 'US',
      status: 'Rejected: x',
    );
    expect(appVersion, '3.0.13+14');
    expect(text, contains('version: 3.0.13+14'));
    expect(text, contains('generated: 2026-12-16 20:30:45'));
    expect(text, contains('country-lock: US'));
    expect(logFileName(at),
        'tipstopnetwork-log-${appVersion.split('+').first}-20261216-203045.txt');
  });
}
