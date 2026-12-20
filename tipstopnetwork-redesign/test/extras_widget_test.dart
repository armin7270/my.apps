// 3.0.25 extras UI: the Settings extras card renders with its
// real toggles/actions (native state mocked at the channel).
// ignore: deprecated_member_use
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/updater.dart';
import 'package:tipstopnetwork/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
      const MethodChannel('tipstopnetwork/engine'),
      (call) async {
        switch (call.method) {
          case 'getExtrasState':
            return {
              'lanShare': false,
              'lan': {'address': '192.168.1.5', 'port': 18080},
              'trackerBlock': true,
              'trackerDomains': 60,
              'bootConnect': false,
              'gps': {'active': false, 'lat': 0, 'lng': 0},
              'paused': false,
              'pauseDeadlineMs': 0,
              'traffic': {
                'month': '2026-12',
                'monthRx': 1048576,
                'monthTx': 524288,
                'months': [
                  {'month': '2026-12', 'rx': 1048576, 'tx': 524288},
                ],
              },
            };
          case 'getSplitSelection':
            return <String>[];
          case 'getKillSwitch':
          case 'killSwitchBlocking':
            return false;
          case 'connectionStatus':
            return {'connected': false};
          default:
            return null;
        }
      },
    );
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('tipstopnetwork/engine'), null);
  });

  testWidgets('settings extras card: toggles, gps, ledger render',
      (tester) async {
    tester.view.physicalSize = const Size(390, 1400);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(TipsTopApp(
      updateCheckerForTest: () async => UpdateInfo(
          version: currentVersion,
          code: currentVersionCode,
          apkFileId: 'id',
          sha256: 'a' * 64,
          size: 1),
    ));
    await tester.pump(const Duration(milliseconds: 300));
    await tester.tap(find.text('تنظیمات').last);
    await tester.pump(const Duration(milliseconds: 600));
    final card = find.byKey(const ValueKey('extras-card'));
    await tester.scrollUntilVisible(card, 300,
        scrollable: find.byType(Scrollable).first);
    await tester.pump(const Duration(milliseconds: 300));
    expect(card, findsOneWidget);
    expect(find.byKey(const ValueKey('lan-share-toggle')), findsOneWidget);
    expect(find.byKey(const ValueKey('tracker-toggle')), findsOneWidget);
    expect(find.byKey(const ValueKey('boot-toggle')), findsOneWidget);
    expect(find.byKey(const ValueKey('gps-open')), findsOneWidget);
    expect(find.byKey(const ValueKey('traffic-ledger')), findsOneWidget);
    expect(find.textContaining('دفتر ترافیک ماهانه'), findsWidgets);
    expect(tester.takeException(), isNull);
  });
}
