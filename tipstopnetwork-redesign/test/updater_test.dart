import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/updater.dart';

void main() {
  test('update source is Google Drive only', () {
    final url = driveDirectUrl('abc123');
    expect(url, startsWith('https://drive.usercontent.google.com/'));
    expect(url, isNot(contains('github')));
  });

  test('current version is 3.0.9+10', () {
    expect(currentVersion, '3.0.9');
    expect(currentVersionCode, 10);
  });

  test('newer code wins, same/older does not', () {
    UpdateInfo info(int code) => UpdateInfo(
        version: 'x', code: code, apkFileId: 'id', sha256: 'a' * 64, size: 1);
    expect(info(currentVersionCode + 1).isNewer, isTrue);
    expect(info(currentVersionCode).isNewer, isFalse);
    expect(info(currentVersionCode - 1).isNewer, isFalse);
  });

  test('auto-check runs on every open, no time throttle', () {
    final now = DateTime(2026, 12, 17, 17, 40);
    // Regression: 3.0.6 checked at 17:27 and the 6h throttle hid 3.0.7.
    expect(shouldAutoCheck(DateTime(2026, 12, 17, 17, 27), now), isTrue);
    expect(shouldAutoCheck(now, now), isTrue);
    expect(shouldAutoCheck(null, now), isTrue);
    expect(autoCheckThrottle, Duration.zero);
  });

  test('gate: one auto check per session, manual always runs', () {
    final gate = UpdateCheckGate();
    expect(gate.claimAutoCheck(), isTrue);
    expect(gate.claimAutoCheck(), isFalse);
    expect(gate.claimManualCheck(), isTrue);
    expect(gate.claimManualCheck(), isTrue);
    expect(UpdateCheckGate().claimAutoCheck(), isTrue);
  });
}
