// Approved TipPro-language redesign structure (dark navy +
// light/white): 5-tab nav, every screen renders light/dark
// FA/EN at 360x800 and narrow 320 without exception/overflow;
// configs + changelog + sheets reachable.
// ignore: deprecated_member_use
import 'package:flutter/material.dart' hide StepState;
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/updater.dart';
import 'package:tipstopnetwork/main.dart';

Future<UpdateInfo> _upToDate() async => UpdateInfo(
    version: currentVersion,
    code: currentVersionCode,
    apkFileId: 'id',
    sha256: 'a' * 64,
    size: 1);

const _profiles =
    'vless://00000000-0000-0000-0000-000000000001@de.example.com:443?security=reality#Germany-Frankfurt\n'
    'vless://00000000-0000-0000-0000-000000000002@nl.example.com:443?security=tls#Netherlands-Amsterdam\n'
    'https://example.com/subscription';

TipsTopApp _app({
  int tab = 0,
  bool fa = true,
  ShellThemeMode theme = ShellThemeMode.light,
  bool connected = false,
}) =>
    TipsTopApp(
      updateCheckerForTest: _upToDate,
      languageForTest: fa,
      themeModeForTest: theme,
      initialTabForTest: tab,
      initialConnectedForTest: connected,
      initialLockForTest: 'DE',
      initialXrayProfilesForTest: _profiles,
      initialLogLinesForTest: const [
        '[14:32:01] [INFO] TipFree core init',
        '[14:32:02] [OK] Handshake DE-FRA',
      ],
    );

void main() {
  testWidgets('5-tab nav switches through every screen', (tester) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(_app());
    await tester.pump(const Duration(milliseconds: 200));
    for (final label in ['اتصال', 'موتورها', 'فعالیت', 'کانفیگ', 'تنظیمات']) {
      expect(find.text(label), findsWidgets, reason: label);
    }
    final expectations = <int, String>{
      1: 'موتورها و کشورها',
      2: 'گزارش فعالیت',
      3: 'کانفیگ‌های Xray',
      4: 'تنظیمات',
      0: 'قفل کشور',
    };
    for (final entry in expectations.entries) {
      await tester.tap(find.byKey(ValueKey('nav-tab-${entry.key}')));
      await tester.pump(const Duration(milliseconds: 500));
      expect(find.text(entry.value), findsWidgets, reason: 'tab ${entry.key}');
      expect(tester.takeException(), isNull);
    }
  });

  for (final theme in [ShellThemeMode.light, ShellThemeMode.dark]) {
    for (final fa in [true, false]) {
      for (var tab = 0; tab < 5; tab++) {
        testWidgets(
            'tab $tab renders ${theme.name} ${fa ? 'FA' : 'EN'} 360x800',
            (tester) async {
          tester.view.physicalSize = const Size(360, 800);
          tester.view.devicePixelRatio = 1.0;
          addTearDown(tester.view.reset);
          await tester.pumpWidget(
              _app(tab: tab, fa: fa, theme: theme, connected: tab == 0));
          await tester.pump(const Duration(milliseconds: 250));
          expect(tester.takeException(), isNull);
          // Header wordmark + Free chip always present in both
          // themes, never truncated away.
          expect(find.byKey(const ValueKey('brand-header')), findsOneWidget);
          expect(find.byKey(const ValueKey('brand-title')), findsOneWidget);
          expect(find.byKey(const ValueKey('free-chip')), findsOneWidget);
          expect(find.byKey(const ValueKey('bottom-nav')), findsOneWidget);
        });
      }
    }
  }

  testWidgets('narrow 320 width: connect + settings no overflow',
      (tester) async {
    tester.view.physicalSize = const Size(320, 800);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(_app());
    await tester.pump(const Duration(milliseconds: 250));
    expect(tester.takeException(), isNull);
    await tester.tap(find.byKey(const ValueKey('nav-tab-4')));
    await tester.pump(const Duration(milliseconds: 500));
    expect(tester.takeException(), isNull);
    await tester.tap(find.byKey(const ValueKey('nav-tab-3')));
    await tester.pump(const Duration(milliseconds: 500));
    expect(tester.takeException(), isNull);
  });

  testWidgets('configs tab: tiles, subscription, saved rows, add sheet',
      (tester) async {
    tester.view.physicalSize = const Size(360, 1200);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(_app(tab: 3));
    await tester.pump(const Duration(milliseconds: 250));
    expect(find.text('2 سرور ذخیره شده'), findsOneWidget);
    for (final key in [
      'config-add-qr',
      'config-add-clipboard',
      'config-add-file',
      'config-add-manual',
      'subscription-card',
      'config-row-0',
      'config-row-1',
      'config-speed-0',
    ]) {
      expect(find.byKey(ValueKey(key)), findsOneWidget, reason: key);
    }
    expect(find.text('فعال'), findsOneWidget);
    expect(find.text('Germany-Frankfurt'), findsOneWidget);
    // Add-config sheet (manual tile).
    await tester.tap(find.byKey(const ValueKey('config-add-manual')));
    await tester.pump(const Duration(milliseconds: 600));
    expect(tester.takeException(), isNull);
    expect(find.text('افزودن کانفیگ'), findsOneWidget);
    expect(find.text('نشانی اشتراک (Subscription URL)'), findsOneWidget);
    expect(find.byKey(const ValueKey('xray-profiles-save')), findsOneWidget);
    expect(find.text('افزودن به فهرست'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('qr sheet shows corner frame', (tester) async {
    tester.view.physicalSize = const Size(360, 1000);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(_app(tab: 3));
    await tester.pump(const Duration(milliseconds: 250));
    await tester.tap(find.byKey(const ValueKey('config-add-qr')));
    await tester.pump(const Duration(milliseconds: 600));
    expect(find.text('اسکن کد QR'), findsOneWidget);
    expect(find.byKey(const ValueKey('qr-start-scan')), findsOneWidget);
    expect(find.byKey(const ValueKey('qr-from-clipboard')), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('changelog reachable from settings', (tester) async {
    tester.view.physicalSize = const Size(360, 1600);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(_app(tab: 4));
    await tester.pump(const Duration(milliseconds: 250));
    final row = find.byKey(const ValueKey('changelog-open'));
    await tester.scrollUntilVisible(row, 300,
        scrollable: find.byType(Scrollable).first);
    await tester.pump(const Duration(milliseconds: 300));
    await tester.tap(row);
    await tester.pump(const Duration(milliseconds: 600));
    expect(find.text('تازه‌ترین بهبودهای برنامه'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('split picker sheet: search, select all, save', (tester) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
      const MethodChannel('tipstopnetwork/engine'),
      (call) async {
        switch (call.method) {
          case 'listSplitCandidates':
            return [
              {'id': 'com.example.a', 'name': 'App A'},
              {'id': 'com.example.b', 'name': 'App B'},
            ];
          case 'getSplitSelection':
            return <String>[];
          case 'getKillSwitch':
          case 'killSwitchBlocking':
            return false;
          case 'setSplitSelection':
            return true;
          default:
            return null;
        }
      },
    );
    addTearDown(() => TestDefaultBinaryMessengerBinding
        .instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
            const MethodChannel('tipstopnetwork/engine'), null));
    tester.view.physicalSize = const Size(360, 1200);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(_app(tab: 4));
    await tester.pump(const Duration(milliseconds: 300));
    final row = find.byKey(const ValueKey('split-pick'));
    await tester.scrollUntilVisible(row, 200,
        scrollable: find.byType(Scrollable).first);
    await tester.pump(const Duration(milliseconds: 300));
    await tester.tap(row);
    await tester.pump(const Duration(milliseconds: 600));
    expect(find.text('برنامه‌های دور زدن'), findsOneWidget);
    expect(find.byKey(const ValueKey('split-search')), findsOneWidget);
    expect(find.byKey(const ValueKey('split-select-all')), findsOneWidget);
    expect(find.byKey(const ValueKey('split-clear-all')), findsOneWidget);
    expect(find.text('App A'), findsOneWidget);
    expect(find.text('ذخیره تغییرات'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });
}
