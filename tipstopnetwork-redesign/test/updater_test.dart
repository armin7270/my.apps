import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/updater.dart';

void main() {
  test('update source is Google Drive only', () {
    final url = driveDirectUrl('abc123');
    expect(url, startsWith('https://drive.usercontent.google.com/'));
    expect(url, isNot(contains('github')));
  });

  test('newer code wins, same/older does not', () {
    UpdateInfo info(int code) => UpdateInfo(
        version: 'x', code: code, apkFileId: 'id', sha256: 'a' * 64, size: 1);
    expect(info(currentVersionCode + 1).isNewer, isTrue);
    expect(info(currentVersionCode).isNewer, isFalse);
    expect(info(currentVersionCode - 1).isNewer, isFalse);
  });
}
