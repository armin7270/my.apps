// Render QA harness (approved TipPro-language redesign):
// captures all screens light+dark FA (connect disconnected light,
// connected dark, connecting checklist, engines, activity,
// configs, settings, bypass sheet, QR sheet, add-config sheet,
// update dialog) + EN connect/settings at 390x844 to PNGs under
// ~/workspace/tipfree-3035/renders/ for side-by-side comparison
// with ~/workspace/tipfree-3035/exact-evidence/stitch-renders-390x844/.
// Run explicitly: flutter test test/stitch_render_test.dart
import 'dart:io';
import 'dart:ui' as ui;

// ignore: deprecated_member_use
import 'package:flutter/material.dart' hide StepState;
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:tipstopnetwork/core/engine_contract.dart';
import 'package:tipstopnetwork/core/updater.dart';
import 'package:tipstopnetwork/main.dart';

Future<UpdateInfo> _upToDate() async => UpdateInfo(
    version: currentVersion,
    code: currentVersionCode,
    apkFileId: 'id',
    sha256: 'a' * 64,
    size: 1);

Future<UpdateInfo> _newer() async => UpdateInfo(
    version: '3.0.40',
    code: currentVersionCode + 1,
    apkFileId: 'id',
    sha256: 'a' * 64,
    size: 19300000);

const _profiles =
    'vless://00000000-0000-0000-0000-000000000001@de.example.com:443?security=reality#Germany-Frankfurt\n'
    'vless://00000000-0000-0000-0000-000000000002@nl.example.com:443?security=tls#Netherlands-Amsterdam\n'
    'vless://00000000-0000-0000-0000-000000000003@gb.example.com:443?security=tls#UK-London\n'
    'vless://00000000-0000-0000-0000-000000000004@fr.example.com:443?security=tls#France-Paris\n'
    'https://example.com/subscription';

Future<void> _loadFonts() async {
  final vazir = FontLoader('Vazirmatn');
  for (final f in [
    'assets/fonts/vazirmatn_ui_fd_regular.ttf',
    'assets/fonts/vazirmatn_ui_fd_medium.ttf',
    'assets/fonts/vazirmatn_ui_fd_semibold.ttf',
    'assets/fonts/vazirmatn_ui_fd_bold.ttf',
  ]) {
    vazir.addFont(rootBundle.load(f));
  }
  await vazir.load();
  for (final (family, path) in [
    ('monospace', '/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf'),
  ]) {
    try {
      final loader = FontLoader(family);
      loader.addFont(
          Future.value(ByteData.view(File(path).readAsBytesSync().buffer)));
      await loader.load();
    } catch (_) {}
  }
  try {
    final icons = FontLoader('MaterialIcons');
    icons.addFont(rootBundle.load('fonts/MaterialIcons-Regular.otf'));
    await icons.load();
  } catch (_) {}
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  final outDir = Directory(
      '${Platform.environment['HOME']}/workspace/tipfree-3035/renders');

  TipsTopApp app({
    int tab = 0,
    ShellThemeMode theme = ShellThemeMode.light,
    bool fa = true,
    bool connected = false,
    bool busy = false,
    bool newer = false,
  }) =>
      TipsTopApp(
        updateCheckerForTest: newer ? _newer : _upToDate,
        languageForTest: fa,
        themeModeForTest: theme,
        initialTabForTest: tab,
        initialConnectedForTest: connected,
        initialBusyForTest: busy,
        initialEngineForTest: 'Xray',
        initialConnectedEngineForTest: connected ? 'Xray' : null,
        initialLockForTest: 'DE',
        initialExitCountryForTest: connected ? 'DE' : null,
        initialExitIpForTest: connected ? '185.220.101.48' : null,
        initialPingForTest: connected ? 42 : null,
        initialElapsedForTest: connected
            ? const Duration(hours: 1, minutes: 14, seconds: 28)
            : null,
        initialStepsForTest: busy
            ? const [
                ConnectionStep('Clean IP', StepPhase.scan, StepState.done,
                    detail: 'MCI 4G'),
                ConnectionStep('Clean IP', StepPhase.scan, StepState.done,
                    pingMs: 180),
                ConnectionStep('Clean IP', StepPhase.scan, StepState.done,
                    detail: '185.220.*'),
                ConnectionStep(
                    'Clean IP', StepPhase.traffic, StepState.testing),
              ]
            : null,
        initialXrayProfilesForTest: _profiles,
        initialLogLinesForTest: const [
          '[14:32:01] [INFO] TipFree core init',
          '[14:32:01] [DNS] DoH -> 1.1.1.1:443 (18 ms)',
          '[14:32:01] [TLS] uTLS fingerprint: chrome',
          '[14:32:02] [OK] Handshake DE-FRA',
          '[14:32:02] [ROUTE] Bypass rules: IR domains',
          '[14:32:04] [WARN] UDP keepalive jitter 14 ms',
          '[14:32:06] [STAT] RX 48.6 | TX 2.4 Mbps | 42 ms',
        ],
      );

  Future<void> shoot(WidgetTester tester, GlobalKey key, String name) async {
    await tester.runAsync(() async {
      final boundary =
          key.currentContext!.findRenderObject()! as RenderRepaintBoundary;
      final image = await boundary.toImage(pixelRatio: 2.0);
      final bytes = await image.toByteData(format: ui.ImageByteFormat.png);
      outDir.createSync(recursive: true);
      File('${outDir.path}/$name.png')
          .writeAsBytesSync(bytes!.buffer.asUint8List());
    });
  }

  Future<void> capture(
    WidgetTester tester,
    String name, {
    int tab = 0,
    ShellThemeMode theme = ShellThemeMode.light,
    bool fa = true,
    bool connected = false,
    bool busy = false,
    bool newer = false,
    Future<void> Function(WidgetTester)? act,
  }) async {
    tester.view.physicalSize = const Size(390, 844);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    final key = GlobalKey();
    await tester.pumpWidget(const SizedBox());
    await tester.pump(const Duration(milliseconds: 100));
    await tester.pumpWidget(RepaintBoundary(
      key: key,
      child: app(
          tab: tab,
          theme: theme,
          fa: fa,
          connected: connected,
          busy: busy,
          newer: newer),
    ));
    await tester.pump(const Duration(milliseconds: 500));
    if (act != null) {
      await act(tester);
      await tester.pump(const Duration(milliseconds: 300));
      await tester.pump(const Duration(milliseconds: 600));
    }
    expect(tester.takeException(), isNull, reason: name);
    await shoot(tester, key, name);
  }

  testWidgets('render redesign screens light and dark', (tester) async {
    await _loadFonts();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
      const MethodChannel('tipstopnetwork/engine'),
      (call) async {
        switch (call.method) {
          case 'listSplitCandidates':
            return [
              {'id': 'cab.snapp.passenger', 'name': 'اسنپ'},
              {'id': 'ir.divar', 'name': 'دیوار'},
              {'id': 'com.blubank.app', 'name': 'بلوبانک'},
              {'id': 'com.digikala', 'name': 'دیجی‌کالا'},
              {'id': 'org.telegram.messenger', 'name': 'تلگرام'},
              {'id': 'com.whatsapp', 'name': 'واتساپ'},
              {'id': 'com.spotify.music', 'name': 'اسپاتیفای'},
            ];
          case 'getSplitSelection':
            return ['cab.snapp.passenger', 'com.digikala', 'com.blubank.app'];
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

    const names = ['connect', 'engines', 'activity', 'configs', 'settings'];
    for (var tab = 0; tab < 5; tab++) {
      await capture(tester, '${names[tab]}-light-fa', tab: tab);
      await capture(tester, '${names[tab]}-dark-fa',
          tab: tab, theme: ShellThemeMode.dark, connected: tab == 0);
    }
    await capture(tester, 'checklist-light-fa', busy: true);
    await capture(tester, 'checklist-dark-fa',
        busy: true, theme: ShellThemeMode.dark);
    await capture(tester, 'connect-light-en', fa: false);
    await capture(tester, 'settings-dark-en',
        tab: 4, fa: false, theme: ShellThemeMode.dark);
    await capture(tester, 'bypass-light-fa', tab: 4, act: (t) async {
      final row = find.byKey(const ValueKey('split-pick'));
      await t.scrollUntilVisible(row, 200,
          scrollable: find.byType(Scrollable).first);
      await t.pump(const Duration(milliseconds: 300));
      await t.tap(row);
    });
    await capture(tester, 'qr-light-fa', tab: 3, act: (t) async {
      await t.tap(find.byKey(const ValueKey('config-add-qr')));
    });
    await capture(tester, 'add-config-light-fa', tab: 3, act: (t) async {
      await t.tap(find.byKey(const ValueKey('config-add-manual')));
    });
    await capture(tester, 'add-config-dark-fa',
        tab: 3, theme: ShellThemeMode.dark, act: (t) async {
      await t.tap(find.byKey(const ValueKey('config-add-manual')));
    });
    await capture(tester, 'update-light-fa', newer: true);
  });
}
