// Render QA harness: captures the 5 tabs light+dark FA plus
// Connect EN light at 360x800 to PNGs under
// ~/workspace/tipfree-3034/renders/ for visual comparison with
// the approved Stitch preview. Run explicitly:
//   flutter test test/stitch_render_test.dart
import 'dart:io';
import 'dart:ui' as ui;

// ignore: deprecated_member_use
import 'package:flutter/material.dart' hide StepState;
import 'package:flutter/rendering.dart';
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
  // Latin/mono stand-ins so wordmark/timer/IP render as glyphs
  // instead of Ahem blocks in the capture (device uses system
  // fallback for Rubik/monospace until Rubik is bundled).
  for (final (family, path) in [
    ('Rubik', '/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf'),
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
  } catch (_) {
    // Icon font may already be registered by the test binding.
  }
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  final outDir = Directory(
      '${Platform.environment['HOME']}/workspace/tipfree-3034/renders');

  Future<void> capture(
    WidgetTester tester,
    String name, {
    required int tab,
    required ShellThemeMode theme,
    bool fa = true,
    bool connected = false,
  }) async {
    tester.view.physicalSize = const Size(360, 800);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    final key = GlobalKey();
    await tester.pumpWidget(RepaintBoundary(
      key: key,
      child: TipsTopApp(
        updateCheckerForTest: _upToDate,
        languageForTest: fa,
        themeModeForTest: theme,
        initialTabForTest: tab,
        initialConnectedForTest: connected,
        initialEngineForTest: connected ? 'Xray' : 'Auto',
        initialConnectedEngineForTest: connected ? 'Xray' : null,
        initialLockForTest: 'DE',
        initialExitCountryForTest: connected ? 'DE' : null,
        initialExitIpForTest: connected ? '185.220.101.48' : null,
        initialPingForTest: connected ? 42 : null,
        initialElapsedForTest: connected
            ? const Duration(hours: 1, minutes: 14, seconds: 28)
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
      ),
    ));
    await tester.pump(const Duration(milliseconds: 400));
    expect(tester.takeException(), isNull, reason: name);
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

  testWidgets('render stitch screens', (tester) async {
    await _loadFonts();
    const names = ['connect', 'engines', 'activity', 'configs', 'settings'];
    for (var tab = 0; tab < 5; tab++) {
      await capture(tester, '${names[tab]}-light-fa',
          tab: tab, theme: ShellThemeMode.light);
      await capture(tester, '${names[tab]}-dark-fa',
          tab: tab, theme: ShellThemeMode.dark, connected: tab == 0);
    }
    await capture(tester, 'connect-light-en',
        tab: 0, theme: ShellThemeMode.light, fa: false);
  });
}
