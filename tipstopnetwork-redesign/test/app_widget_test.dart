// First-frame smoke test: the home screen must render on a phone
// size with no layout exception (regression: 3.0.4 blank screen from
// Row(stretch) with unbounded height inside the scrolling column).
// ignore: deprecated_member_use
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/updater.dart';
import 'package:tipstopnetwork/main.dart';

void main() {
  testWidgets('home renders without exception on phone size', (tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const TipsTopApp());
    await tester.pump(const Duration(milliseconds: 100));
    expect(tester.takeException(), isNull);
    expect(find.byKey(const ValueKey('brand-subheader')), findsOneWidget);
    expect(find.text('قفل کشور'), findsOneWidget);
    expect(find.text('لوکیشن من'), findsOneWidget);
  });

  testWidgets('home renders without exception on narrow size', (tester) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const TipsTopApp());
    await tester.pump(const Duration(milliseconds: 100));
    final ex = tester.takeException();
    if (ex != null) debugPrint('LAYOUT-EXCEPTION: $ex');
    expect(ex, isNull);
  });
  countryPickerTests();
  manualUpdateTests();
  originalLayoutTests();
  themeModeTests();
}

Future<void> _openPickerAndChooseGermany(
    WidgetTester tester, String key) async {
  tester.view.physicalSize = const Size(390, 1400);
  tester.view.devicePixelRatio = 1.0;
  addTearDown(tester.view.reset);
  await tester.pumpWidget(const TipsTopApp());
  await tester.pump(const Duration(milliseconds: 150));
  expect(tester.takeException(), isNull);

  final target = find.byKey(ValueKey(key));
  expect(target, findsOneWidget);
  await tester.ensureVisible(target);
  await tester.pump(const Duration(milliseconds: 250));
  await tester.tap(target);
  await tester.pump(const Duration(milliseconds: 600));

  expect(find.text('انتخاب کشور'), findsOneWidget);
  expect(find.byType(TextField), findsOneWidget);
  expect(find.widgetWithText(ListTile, 'خودکار (بدون قفل)'), findsOneWidget);
  expect(find.text('پیشنهادی'), findsOneWidget);
  expect(find.text('همه کشورها'), findsOneWidget);

  await tester.enterText(find.byType(TextField), 'آلمان');
  await tester.pump(const Duration(milliseconds: 250));
  final germany = find.widgetWithText(ListTile, 'آلمان');
  expect(germany, findsOneWidget);
  await tester.testTextInput.receiveAction(TextInputAction.done);
  await tester.pump(const Duration(milliseconds: 350));
  await tester.ensureVisible(germany);
  await tester.pump(const Duration(milliseconds: 250));
  await tester.tap(find.descendant(of: germany, matching: find.text('آلمان')));
  await tester.pump();
  await tester.pump(const Duration(seconds: 2));

  expect(find.text('انتخاب کشور'), findsNothing);
  expect(find.text('آلمان (DE)'), findsWidgets);
  expect(tester.takeException(), isNull);
}

void countryPickerTests() {
  testWidgets('my location card opens country picker and selection sticks',
      (tester) => _openPickerAndChooseGermany(tester, 'my-location-card'));
  testWidgets('country lock card opens country picker and selection sticks',
      (tester) => _openPickerAndChooseGermany(tester, 'country-lock-card'));
  testWidgets('country tile opens country picker and selection sticks',
      (tester) => _openPickerAndChooseGermany(tester, 'country-tile'));

  testWidgets('settled home checklist: header and nav inside phone bounds',
      (tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const TipsTopApp());
    await tester.pump(const Duration(milliseconds: 150));
    expect(tester.takeException(), isNull);
    expect(find.text('v3.0.25'), findsOneWidget);
    expect(find.byKey(const ValueKey('brand-subheader')), findsOneWidget);
    for (final label in ['اتصال', 'فعالیت', 'تنظیمات', 'تغییرات']) {
      final finder = find.text(label);
      expect(finder, findsWidgets);
      final rect = tester.getRect(finder.last);
      expect(rect.bottom, lessThanOrEqualTo(844));
      expect(rect.top, greaterThanOrEqualTo(0));
    }
    // Idle home has no oversized live-steps panel.
    expect(find.text('قدم‌های اتصال'), findsNothing);
  });
}

void manualUpdateTests() {
  UpdateInfo info(int code) => UpdateInfo(
      version: '3.0.11',
      code: code,
      apkFileId: 'id',
      sha256: 'a' * 64,
      size: 1);

  testWidgets(
      'settings: big update button visible without scrolling, '
      'manual check shows result + SnackBar', (tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
        TipsTopApp(updateCheckerForTest: () async => info(currentVersionCode)));
    await tester.pump(const Duration(milliseconds: 300));
    // Go to Settings tab.
    await tester.tap(find.text('تنظیمات').last);
    await tester.pump(const Duration(milliseconds: 600));
    final button = find.byKey(const ValueKey('manual-update-check'));
    expect(button, findsOneWidget);
    expect(find.text('بررسی آپدیت'), findsOneWidget);
    // Top of Settings: fully inside the phone viewport, no scrolling
    // (regression: 3.0.8 hid it as a small pill in the second card).
    final rect = tester.getRect(button);
    expect(rect.top, greaterThanOrEqualTo(0));
    expect(rect.bottom, lessThanOrEqualTo(844),
        reason: 'update button must be visible without scrolling');
    expect(rect.width, greaterThan(300),
        reason: 'update button must be big/full-width');
    await tester.tap(button);
    await tester.pump(const Duration(milliseconds: 100));
    // Immediate feedback in the status text…
    var status =
        tester.widget<Text>(find.byKey(const ValueKey('update-status'))).data!;
    expect(
      status.contains('بررسی') || status.contains('به‌روز'),
      isTrue,
      reason: 'manual check must show a result immediately: $status',
    );
    await tester.pump(const Duration(milliseconds: 600));
    status =
        tester.widget<Text>(find.byKey(const ValueKey('update-status'))).data!;
    expect(status, contains('به‌روز'));
    // …and a SnackBar, so the result cannot be missed.
    expect(find.byType(SnackBar), findsOneWidget);
    await tester.pump(const Duration(seconds: 5));
    expect(tester.takeException(), isNull);
  });

  testWidgets('auto-check newer build: dialog, then banner stays on home',
      (tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(TipsTopApp(
        updateCheckerForTest: () async => info(currentVersionCode + 1)));
    await tester.pump(const Duration(milliseconds: 600));
    // Automatic check on open offers the update…
    expect(find.text('آپدیت تازه آماده است'), findsOneWidget);
    await tester.tap(find.text('بعداً'));
    await tester.pump(const Duration(milliseconds: 600));
    // …and dismissing it leaves a visible banner with an update
    // button at the top of home (never lost).
    expect(find.byKey(const ValueKey('update-banner')), findsOneWidget);
    expect(find.byKey(const ValueKey('update-banner-action')), findsOneWidget);
    final banner = tester.getRect(find.byKey(const ValueKey('update-banner')));
    expect(banner.top, greaterThanOrEqualTo(0));
    expect(banner.bottom, lessThanOrEqualTo(844));
    expect(tester.takeException(), isNull);
  });
  testWidgets(
      'banner shows live download bar + percent, then clear error + retry',
      (tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(TipsTopApp(
      updateCheckerForTest: () async => info(currentVersionCode + 1),
      updateDownloaderForTest: (info, {onProgress, onPhase, onLog}) async {
        onLog?.call('update download started (test)');
        onPhase?.call(UpdatePhase.downloading);
        onProgress?.call(0.42);
        // Hold the download open so the banner state is observable,
        // then fail like a stalled Drive stream would.
        await Future<void>.delayed(const Duration(milliseconds: 800));
        throw const UpdateException(UpdateErrorKind.stalled, 'test stall');
      },
    ));
    await tester.pump(const Duration(milliseconds: 600));
    expect(find.text('آپدیت تازه آماده است'), findsOneWidget);
    await tester.tap(find.text('آپدیت کن'));
    await tester.pump(const Duration(milliseconds: 300));
    // Progress is ON THE HOME BANNER: bar + percent, not hidden in
    // Settings (regression: Armin saw no download at all).
    expect(
        find.byKey(const ValueKey('update-banner-progress')), findsOneWidget);
    final bar = tester.widget<LinearProgressIndicator>(
        find.byKey(const ValueKey('update-banner-progress')));
    expect(bar.value, closeTo(0.42, 0.001));
    expect(find.textContaining('42٪'), findsWidgets);
    expect(find.textContaining('در حال دانلود آپدیت'), findsWidgets);
    // Stall -> clear Persian reason + retry stays on the banner.
    await tester.pump(const Duration(milliseconds: 900));
    await tester.pump(const Duration(milliseconds: 300));
    expect(find.textContaining('دانلود آپدیت متوقف شد'), findsWidgets);
    expect(find.text('تلاش دوباره'), findsOneWidget);
    expect(find.byKey(const ValueKey('update-banner-progress')), findsNothing);
    await tester.pump(const Duration(seconds: 5));
    expect(tester.takeException(), isNull);
  });
}

void originalLayoutTests() {
  testWidgets('original layout: disc and rail centred on phone width',
      (tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const TipsTopApp());
    await tester.pump(const Duration(milliseconds: 200));
    expect(tester.takeException(), isNull);
    final disc = tester.getRect(find.byKey(const ValueKey('power-disc')));
    expect((disc.center.dx - 195).abs(), lessThan(2),
        reason: 'power disc must sit on the exact screen centre');
    final rail = tester.getRect(find.byKey(const ValueKey('engine-rail-top')));
    expect((rail.center.dx - 195).abs(), lessThan(2),
        reason: 'top engine rail must be centred');
    expect(rail.top, lessThan(disc.top),
        reason: 'engine rail sits above the disc');
    // Wave, location/traffic cards and four tiles still present.
    expect(find.text('لوکیشن من'), findsOneWidget);
    expect(find.text('قفل کشور'), findsOneWidget);
    // Approved 3.0.8 preview: wavy glass sheen on the disc and the
    // four colourful tiles (country/scan/security/settings).
    expect(find.byKey(const ValueKey('disc-sheen')), findsOneWidget);
    // State halo present around the disc (clean red while idle).
    expect(find.byKey(const ValueKey('state-halo')), findsOneWidget);
    expect(find.byKey(const ValueKey('brand-header')), findsOneWidget);
    expect(find.byKey(const ValueKey('brand-subheader')), findsOneWidget);
    for (final label in ['کشور', 'اسکن', 'امنیت', 'تنظیمات']) {
      expect(find.text(label), findsWidgets, reason: 'tile $label');
    }
  });
}

void themeModeTests() {
  Color scaffoldBg(WidgetTester tester) => tester
      .widget<MaterialApp>(find.byType(MaterialApp))
      .theme!
      .scaffoldBackgroundColor;

  Future<void> pumpApp(WidgetTester tester,
      {ShellThemeMode? saved, void Function(ShellThemeMode)? onSaved}) async {
    tester.view.physicalSize = const Size(390, 1400);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const SizedBox()); // fresh app state
    await tester.pumpWidget(TipsTopApp(
      themeModeForTest: saved,
      onThemeModeSavedForTest: onSaved,
      updateCheckerForTest: () async => UpdateInfo(
          version: currentVersion,
          code: currentVersionCode,
          apkFileId: 'id',
          sha256: 'a' * 64,
          size: 1),
    ));
    await tester.pump(const Duration(milliseconds: 200));
    expect(tester.takeException(), isNull);
  }

  testWidgets('default is light, round theme button toggles dark',
      (tester) async {
    // Approved premium preview 2026-12-19: round language + theme
    // buttons in the header; four-way picker stays in Settings.
    final saved = <ShellThemeMode>[];
    await pumpApp(tester, onSaved: saved.add);
    expect(scaffoldBg(tester), const Color(0xFFEEF5FF));
    expect(find.byIcon(Icons.dark_mode), findsOneWidget);
    await tester.tap(find.byIcon(Icons.dark_mode));
    await tester.pump(const Duration(milliseconds: 400));
    expect(saved.last, ShellThemeMode.dark);
    expect(scaffoldBg(tester), const Color(0xFF0A1F44));
    expect(find.byIcon(Icons.light_mode), findsOneWidget);
  });

  testWidgets('each saved mode renders its own background', (tester) async {
    await pumpApp(tester, saved: ShellThemeMode.dark);
    expect(scaffoldBg(tester), const Color(0xFF0A1F44));
    await pumpApp(tester, saved: ShellThemeMode.black);
    expect(scaffoldBg(tester), Colors.black);
    await pumpApp(tester, saved: ShellThemeMode.light);
    expect(scaffoldBg(tester), const Color(0xFFEEF5FF));
  });

  testWidgets('system follows platform only when chosen', (tester) async {
    tester.platformDispatcher.platformBrightnessTestValue = Brightness.dark;
    addTearDown(tester.platformDispatcher.clearPlatformBrightnessTestValue);
    await pumpApp(tester); // no saved choice: stays light on dark system
    expect(scaffoldBg(tester), const Color(0xFFEEF5FF));
    await pumpApp(tester, saved: ShellThemeMode.system);
    expect(scaffoldBg(tester), const Color(0xFF0A1F44));
  });

  testWidgets('settings picker: four modes, choice saved and reopens selected',
      (tester) async {
    final saved = <ShellThemeMode>[];
    await pumpApp(tester, onSaved: saved.add);
    await tester.tap(find.text('تنظیمات').last);
    await tester.pump(const Duration(milliseconds: 600));
    final row = find.byKey(const ValueKey('theme-mode-row'));
    // Settings is a lazy ListView and grew past one screen (Xray /
    // tools / extras cards): the theme row is not even built until
    // scrolled to. scrollUntilVisible builds + reveals it; a plain
    // ensureVisible throws "No element" (CI 50672337267).
    await tester.scrollUntilVisible(row, 300,
        scrollable: find.byType(Scrollable).first);
    await tester.pump(const Duration(milliseconds: 300));
    expect(row, findsOneWidget);
    expect(
        tester
            .widget<Text>(find.byKey(const ValueKey('theme-mode-value')))
            .data,
        'حالت روشن');
    for (final mode in ShellThemeMode.values) {
      await tester.tap(row);
      await tester.pump(const Duration(milliseconds: 500));
      expect(find.text('حالت پوسته'), findsWidgets);
      for (final label in [
        'پیش‌فرض سیستم',
        'حالت روشن',
        'حالت تیره',
        'حالت مشکی'
      ]) {
        expect(find.text(label), findsWidgets, reason: label);
      }
      await tester.tap(find.byKey(ValueKey('theme-option-${mode.name}')));
      await tester.pump(const Duration(milliseconds: 500));
      expect(saved.last, mode);
    }
    // Reopen: last choice (black) is the selected radio.
    await tester.scrollUntilVisible(row, 300,
        scrollable: find.byType(Scrollable).first);
    await tester.pump(const Duration(milliseconds: 300));
    await tester.tap(row);
    await tester.pump(const Duration(milliseconds: 500));
    final group = tester.widget<RadioGroup<ShellThemeMode>>(
        find.byType(RadioGroup<ShellThemeMode>));
    expect(group.groupValue, ShellThemeMode.black);
    expect(scaffoldBg(tester), Colors.black);
    await tester.tap(find.text('لغو'));
    await tester.pump(const Duration(milliseconds: 500));
    expect(tester.takeException(), isNull);
  });

  test('stored engine migration: restored set valid, junk to Auto', () {
    // Full engine set restored 2026-12-20: Direct/Clean IP/GameDNS
    // (and Xray) are real selectable engines again, so a stored
    // selection of them must survive, not migrate away.
    expect(migrateEngineSelection('TIP Direct'), 'TIP Direct');
    expect(migrateEngineSelection('Clean IP'), 'Clean IP');
    expect(migrateEngineSelection('GameDNS'), 'GameDNS');
    expect(migrateEngineSelection('Xray'), 'Xray');
    expect(migrateEngineSelection('TIP PoW'), 'TIP PoW');
    expect(migrateEngineSelection('Tor+WebTunnel'), 'Tor+WebTunnel');
    expect(migrateEngineSelection('Geph'), 'Geph');
    expect(migrateEngineSelection('Auto'), 'Auto');
    // Only genuinely unknown names (removed prototypes / corrupt
    // storage) fall back to Auto.
    expect(migrateEngineSelection('TIP Front'), 'Auto');
    expect(migrateEngineSelection('TIP Conduit'), 'Auto');
    expect(migrateEngineSelection(''), 'Auto');
    expect(migrateEngineSelection(null), 'Auto');
    expect(engines, [
      'Auto',
      'Xray',
      'TIP PoW',
      'TIP Direct',
      'Tor+WebTunnel',
      'Geph',
      'Clean IP',
      'GameDNS',
    ]);
  });
}
