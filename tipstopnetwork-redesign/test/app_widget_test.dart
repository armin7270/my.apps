// First-frame smoke test: the home screen must render on a phone
// size with no layout exception (regression: 3.0.4 blank screen from
// Row(stretch) with unbounded height inside the scrolling column).
// ignore: deprecated_member_use
// ignore: deprecated_member_use
import 'package:flutter/material.dart' hide StepState;
import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/engine_contract.dart';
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
    expect(find.byKey(const ValueKey('brand-title')), findsOneWidget);
    expect(find.text('قفل کشور'), findsWidgets);
    expect(find.text('ترافیک زنده'), findsOneWidget);
    expect(find.text('قطع — آماده برای اتصال امن'), findsOneWidget);
    expect(find.text('00:00:00'), findsOneWidget);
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
  previewLayoutTests();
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
  expect(find.text('آلمان'), findsWidgets);
  expect(tester.takeException(), isNull);
}

void countryPickerTests() {
  testWidgets('my location card opens country picker and selection sticks',
      (tester) => _openPickerAndChooseGermany(tester, 'my-location-card'));
  testWidgets('location card opens country picker and selection sticks (exact Stitch has no more-button)',
      (tester) => _openPickerAndChooseGermany(tester, 'my-location-card'));

  testWidgets('settled home checklist: header and nav inside phone bounds',
      (tester) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const TipsTopApp());
    await tester.pump(const Duration(milliseconds: 150));
    expect(tester.takeException(), isNull);
    // Approved redesign header: wordmark + TipFree/version line
    // + green Free chip on one aligned line.
    expect(find.textContaining('TipFree · نسخه'), findsOneWidget);
    expect(find.byKey(const ValueKey('free-chip')), findsOneWidget);
    expect(find.text('رایگان'), findsOneWidget);
    expect(find.byKey(const ValueKey('state-pills')), findsOneWidget);
    expect(find.byKey(const ValueKey('home-tiles')), findsOneWidget);
    expect(find.byKey(const ValueKey('brand-title')), findsOneWidget);
    for (final label in ['اتصال', 'موتورها', 'فعالیت', 'کانفیگ', 'تنظیمات']) {
      final finder = find.text(label);
      expect(finder, findsWidgets);
      final rect = tester.getRect(finder.last);
      expect(rect.bottom, lessThanOrEqualTo(844));
      expect(rect.top, greaterThanOrEqualTo(0));
    }
    // Idle home has no checklist panel (it appears while connecting).
    expect(find.byKey(const ValueKey('connect-checklist')), findsNothing);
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
      'settings: preview update row, manual check shows result + SnackBar',
      (tester) async {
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
    await tester.scrollUntilVisible(button, 300,
        scrollable: find.byType(Scrollable).first);
    await tester.pump(const Duration(milliseconds: 300));
    expect(button, findsOneWidget);
    expect(find.text('بررسی به‌روزرسانی'), findsOneWidget);
    expect(find.text('بررسی'), findsOneWidget);
    expect(find.text('TipFree v$currentVersion'), findsWidgets);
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
    expect(find.text('نسخه جدید در دسترس است'), findsOneWidget);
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
    expect(find.text('نسخه جدید در دسترس است'), findsOneWidget);
    await tester.tap(find.text('به‌روزرسانی'));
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
  testWidgets('preview layout: disc centred, engines in own tab',
      (tester) async {
    tester.view.physicalSize = const Size(390, 1400);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const TipsTopApp());
    await tester.pump(const Duration(milliseconds: 200));
    expect(tester.takeException(), isNull);
    final disc = tester.getRect(find.byKey(const ValueKey('power-disc')));
    expect((disc.center.dx - 195).abs(), lessThan(2),
        reason: 'power disc must sit on the exact screen centre');
    expect(disc.width, 232, reason: 'disc 176 + symmetric halo room');
    expect(find.byKey(const ValueKey('engine-grid')), findsNothing,
        reason: 'engines moved out of the connect tab');
    expect(find.text('ترافیک زنده'), findsOneWidget);
    expect(find.text('قفل کشور'), findsWidgets);
    expect(find.byKey(const ValueKey('connect-timer')), findsOneWidget);
    expect(find.byKey(const ValueKey('state-halo')), findsOneWidget);
    expect(find.byKey(const ValueKey('brand-header')), findsOneWidget);
    expect(find.byKey(const ValueKey('brand-title')), findsOneWidget);
    // No top icon rail and no halo explanation labels any more.
    expect(find.byKey(const ValueKey('engine-rail-top')), findsNothing);
    expect(find.textContaining('هاله قرمز'), findsNothing);
  });
}

void previewLayoutTests() {
  testWidgets(
      'preview home: lock chips, magic card, disc text; engines tab rows',
      (tester) async {
    tester.view.physicalSize = const Size(390, 1600);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const TipsTopApp(
      updateCheckerForTest: _upToDate,
      initialLockForTest: 'DE',
    ));
    await tester.pump(const Duration(milliseconds: 200));
    expect(tester.takeException(), isNull);
    // Disc carries power icon + connect label; timer + status below.
    expect(find.text('اتصال'), findsWidgets);
    expect(find.text('00:00:00'), findsOneWidget);
    expect(find.text('قطع — آماده برای اتصال امن'), findsOneWidget);
    // Engines live in their own tab now: 8 rows + preview subtitles.
    await tester.tap(find.text('موتورها').last);
    await tester.pump(const Duration(milliseconds: 600));
    expect(find.text('موتورها و کشورها'), findsOneWidget);
    for (final name in [
      'Auto',
      'Xray',
      'TIP PoW',
      'TIP Direct',
      'Tor+WebTunnel',
      'Geph',
      'Clean IP',
      'GameDNS',
    ]) {
      expect(find.byKey(ValueKey('engine-tile-$name')), findsOneWidget,
          reason: 'engine tile $name');
      expect(find.text(name), findsWidgets, reason: 'engine name $name');
    }
    for (final sub in [
      'انتخاب هوشمند مسیر',
      'هسته VLESS و Reality',
      'تونل مقاوم اثبات کار',
      'مسیر مستقیم پرسرعت',
      'ناشناس‌سازی وب‌تانل',
      'رایگان: هلند، لهستان، لیتوانی، کانادا',
      'اسکنر آی‌پی تمیز',
      'کاهش پینگ بازی',
    ]) {
      expect(find.text(sub), findsOneWidget, reason: 'subtitle $sub');
    }
    // Back to Connect: country-lock code chips + full picker button.
    await tester.tap(find.text('اتصال').last);
    await tester.pump(const Duration(milliseconds: 600));
    for (final code in [
      'none', 'BEST', 'NL', 'PL', 'LT', 'CA', 'DE', 'GB', 'FR', 'US', 'JP',
      'SG', 'HK', 'AE', 'IR'
    ]) {
      expect(find.byKey(ValueKey('lock-chip-$code')), findsOneWidget,
          reason: 'lock chip $code');
    }
    expect(find.text('Auto'), findsWidgets);
    expect(find.byKey(const ValueKey('country-all-button')), findsNothing, reason: 'no more-button in redesign');
    // Tapping a chip really changes the lock (location card follows).
    final usChip = find.byKey(const ValueKey('lock-chip-US'));
    await tester.ensureVisible(usChip);
    await tester.pump(const Duration(milliseconds: 200));
    await tester.tap(usChip);
    await tester.pump(const Duration(milliseconds: 200));
    await tester.scrollUntilVisible(
        find.byKey(const ValueKey('my-location-card')), -300,
        scrollable: find.byType(Scrollable).first);
    await tester.pump(const Duration(milliseconds: 300));
    expect(find.text('ایالات متحده'), findsWidgets);
    // Connection-magic card with the real-probe button.
    expect(find.byKey(const ValueKey('magic-card')), findsOneWidget);
    expect(find.text('جادوی اتصال'), findsOneWidget);
    expect(find.byKey(const ValueKey('magic-probe')), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('live steps: small top box only, from real steps',
      (tester) async {
    tester.view.physicalSize = const Size(390, 1600);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(TipsTopApp(
      updateCheckerForTest: _upToDate,
      initialStepsForTest: const [
        ConnectionStep('TIP PoW', StepPhase.scan, StepState.done,
            detail: '288 checked, 41 accepted'),
        ConnectionStep('TIP PoW', StepPhase.start, StepState.done),
        ConnectionStep('TIP PoW', StepPhase.traffic, StepState.testing),
      ],
    ));
    await tester.pump(const Duration(milliseconds: 200));
    expect(tester.takeException(), isNull);
    // One compact live-step box at the top of home; the full
    // step list lives in Activity, never a big home panel.
    expect(find.byKey(const ValueKey('connect-checklist')), findsOneWidget);
    expect(find.textContaining('TIP PoW'), findsWidgets);
    expect(find.textContaining('تست ترافیک واقعی'), findsOneWidget);
    expect(find.byKey(const ValueKey('checklist-stage-0')), findsNothing);
    expect(find.text('مراحل اتصال'), findsNothing);
  });

  testWidgets('preview connected EN: disc text + activity log tab',
      (tester) async {
    tester.view.physicalSize = const Size(390, 2600);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const TipsTopApp(
      updateCheckerForTest: _upToDate,
      languageForTest: false,
      initialConnectedForTest: true,
      initialEngineForTest: 'TIP PoW',
      initialLockForTest: 'DE',
      initialLogLinesForTest: [
        '[12:00:00] real traffic ping=621ms exit=DE',
        '[12:00:01] connected — real traffic + TUN proof',
      ],
    ));
    await tester.pump(const Duration(milliseconds: 200));
    expect(tester.takeException(), isNull);
    expect(find.text('Connected'), findsWidgets);
    expect(find.text('Connected — your traffic is protected'), findsOneWidget);
    expect(find.text('Engines'), findsWidgets); // tile + nav
    await tester.tap(find.text('Activity').last);
    await tester.pump(const Duration(milliseconds: 600));
    expect(find.byKey(const ValueKey('live-log-card')), findsOneWidget);
    expect(find.text('Activity log'), findsOneWidget);
    expect(find.text('LIVE'), findsOneWidget);
    expect(find.byKey(const ValueKey('activity-copy-log')), findsOneWidget);
    expect(find.byKey(const ValueKey('activity-diagnostic-copy')),
        findsOneWidget);
    expect(find.textContaining('post-TUN'), findsNothing);
    expect(find.textContaining('real traffic ping=621ms'), findsOneWidget);
  });

  testWidgets('preview settings: segmented, rows, tools, chips',
      (tester) async {
    tester.view.physicalSize = const Size(390, 3600);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(const TipsTopApp(updateCheckerForTest: _upToDate));
    await tester.pump(const Duration(milliseconds: 200));
    await tester.tap(find.text('تنظیمات').last);
    await tester.pump(const Duration(milliseconds: 600));
    expect(tester.takeException(), isNull);
    expect(find.text('زبان برنامه'), findsOneWidget);
    expect(find.text('پوسته نمایش'), findsOneWidget);
    expect(find.text('موتورها و ابزارها'), findsOneWidget);
    expect(find.text('کلید قطع اضطراری (Kill Switch)'), findsOneWidget);
    expect(find.text('مسدودسازی ردیاب‌ها'), findsOneWidget);
    expect(find.text('برنامه‌های عبور مستقیم'), findsOneWidget);
    expect(find.text('بررسی به‌روزرسانی'), findsOneWidget);
    expect(find.byKey(const ValueKey('changelog-open')), findsOneWidget);
    expect(find.byKey(const ValueKey('kill-switch-toggle')), findsOneWidget);
    expect(find.byKey(const ValueKey('split-pick')), findsOneWidget);
    expect(find.byKey(const ValueKey('battery-settings')), findsOneWidget);
    expect(find.byKey(const ValueKey('xray-profiles')), findsOneWidget);
    expect(find.byKey(const ValueKey('sni-scanner')), findsOneWidget);
    expect(find.byKey(const ValueKey('pow-settings')), findsOneWidget);
    expect(find.textContaining('SNI فعلی'), findsOneWidget);
    expect(find.byKey(const ValueKey('settings-problem-report')), findsOneWidget);
    expect(find.byKey(const ValueKey('settings-diagnostic-copy')), findsOneWidget);
    expect(find.byKey(const ValueKey('settings-diagnostic-save')), findsOneWidget);
    expect(find.text('گزارش تشخیصی برای آنا'), findsOneWidget);
    expect(find.byKey(const ValueKey('support-open')), findsOneWidget);
    expect(find.byKey(const ValueKey('lang-chip-fa')), findsOneWidget);
    expect(find.byKey(const ValueKey('lang-chip-en')), findsOneWidget);
    expect(find.byKey(const ValueKey('theme-chip-light')), findsOneWidget);
    expect(find.byKey(const ValueKey('theme-chip-dark')), findsOneWidget);
    expect(find.byKey(const ValueKey('theme-chip-system')), findsNothing, reason: 'segmented is light/dark only');
  });

  testWidgets('language choice is saved through the seam', (tester) async {
    tester.view.physicalSize = const Size(390, 1400);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    final saved = <bool>[];
    await tester.pumpWidget(TipsTopApp(
      updateCheckerForTest: _upToDate,
      onLanguageSavedForTest: saved.add,
    ));
    await tester.pump(const Duration(milliseconds: 200));
    await tester.tap(find.text('EN'));
    await tester.pump(const Duration(milliseconds: 300));
    expect(saved, [false]);
    expect(find.text('Engines'), findsWidgets);
  });
}

Future<UpdateInfo> _upToDate() async => UpdateInfo(
    version: currentVersion,
    code: currentVersionCode,
    apkFileId: 'id',
    sha256: 'a' * 64,
    size: 1);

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
    expect(scaffoldBg(tester), const Color(0xFFE8F4FF));
    expect(find.byIcon(Icons.dark_mode), findsOneWidget);
    await tester.tap(find.byIcon(Icons.dark_mode));
    await tester.pump(const Duration(milliseconds: 400));
    expect(saved.last, ShellThemeMode.dark);
    expect(scaffoldBg(tester), const Color(0xFF050B1A));
    expect(find.byIcon(Icons.light_mode), findsOneWidget);
  });

  testWidgets('each saved mode renders its own background', (tester) async {
    await pumpApp(tester, saved: ShellThemeMode.dark);
    expect(scaffoldBg(tester), const Color(0xFF050B1A));
    await pumpApp(tester, saved: ShellThemeMode.black);
    expect(scaffoldBg(tester), Colors.black);
    await pumpApp(tester, saved: ShellThemeMode.light);
    expect(scaffoldBg(tester), const Color(0xFFE8F4FF));
  });

  testWidgets('system follows platform only when chosen', (tester) async {
    tester.platformDispatcher.platformBrightnessTestValue = Brightness.dark;
    addTearDown(tester.platformDispatcher.clearPlatformBrightnessTestValue);
    await pumpApp(tester); // no saved choice: stays light on dark system
    expect(scaffoldBg(tester), const Color(0xFFE8F4FF));
    await pumpApp(tester, saved: ShellThemeMode.system);
    expect(scaffoldBg(tester), const Color(0xFF050B1A));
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
    expect(find.text('حالت روشن'), findsWidgets);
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
