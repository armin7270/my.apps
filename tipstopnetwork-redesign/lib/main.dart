// material.dart is deprecated since Flutter 3.47 in favour of
// package:material_ui, which needs a pubspec dependency first;
// until that lands, keep the SDK import (verified: swapping the
// import + adding material_ui ^1.14.0 analyzes clean).
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
// ignore: deprecated_member_use
import 'package:flutter/material.dart' hide StepState;

import 'dart:async';
import 'dart:convert';
import 'dart:io' show HttpClient, InternetAddress;
import 'dart:ui' as ui;
import 'dart:math' as math;

import 'core/adapters.dart';
import 'core/diagnostic_report.dart';
import 'core/engine_contract.dart';
import 'core/extras.dart';
import 'core/log_export.dart';
import 'core/memory_store.dart';
import 'core/native_bridge.dart';
import 'core/orchestrator.dart';
import 'core/updater.dart';
import 'core/wizard.dart';

/// TipsTopNetwork redesign shell — UI v3, approved by Armin
/// («اینو خیلی دوست دارم این طراحی رو همینو قرار بده و شروع کن»).
/// The master design is the previous Android/Windows app design
/// (colored shadows, pulsing/orbiting power disc, animated dotted
/// wave, sliding engine indicator) — never the Cloudflare panel theme.
/// Logo law: pale ice-blue double peak beside bold TipsTopNetwork
/// with Network in blue — the single logo for every app.
/// Honesty law: "connected" only after a real request passed the
/// tunnel; country/IP/ping/traffic show real values or «—», never
/// invented numbers.
void main() {
  WidgetsFlutterBinding.ensureInitialized();
  // Never a blank screen: any build-time failure renders a visible,
  // friendly error card (and is logged) instead of an empty page.
  FlutterError.onError = (details) {
    FlutterError.presentError(details);
    debugPrint('TipsTopNetwork UI error: ${details.exceptionAsString()}');
  };
  // Async/native-bridge errors must never vanish silently either
  // (2026-12-18 Tor mid-work close): log them, keep the app alive.
  ui.PlatformDispatcher.instance.onError = (error, stack) {
    debugPrint('TipsTopNetwork async error: $error');
    return true;
  };
  ErrorWidget.builder = (details) => Material(
        color: const Color(0xFF0A1F44),
        child: Center(
          child: Padding(
            padding: const EdgeInsets.all(24),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const Icon(Icons.error_outline,
                    size: 44, color: Color(0xFFFF3344)),
                const SizedBox(height: 12),
                const Text('خطا در نمایش صفحه',
                    style: TextStyle(
                        color: Color(0xFFE8EEF7),
                        fontSize: 18,
                        fontWeight: FontWeight.w800)),
                const SizedBox(height: 6),
                Text(details.exceptionAsString(),
                    textAlign: TextAlign.center,
                    style: const TextStyle(
                        color: Color(0xFF8CA3BF), fontSize: 12)),
              ],
            ),
          ),
        ),
      );
  runApp(const TipsTopApp());
}

/// Shell theme chosen in Settings only (Armin, 2026-12-18, like
/// TipClient): system / light / dark (approved navy) / black.
/// The app default is LIGHT — a fresh install, or an existing user
/// with no saved choice, stays light and never follows the system
/// until the user explicitly picks "system" in Settings.
enum ShellThemeMode { system, light, dark, black }

ShellThemeMode shellThemeFromName(String? name) => ShellThemeMode.values
    .firstWhere((m) => m.name == name, orElse: () => ShellThemeMode.light);

/// v3 design tokens (light / approved navy dark / true black),
/// straight from the approved preview.
class _T {
  const _T(this.mode);
  final ShellThemeMode mode; // effective: light, dark or black
  bool get dark => mode != ShellThemeMode.light;
  bool get black => mode == ShellThemeMode.black;
  // Approved 3.0.25 preview frame gradients (implemented 3.0.26):
  // dark navy -> deep navy -> purple, light near-white -> pale blue.
  Color get bg => black
      ? Colors.black
      : dark
          ? const Color(0xFF0D1530)
          : const Color(0xFFF7FAFF);
  Color get bgMid => black
      ? const Color(0xFF05080F)
      : dark
          ? const Color(0xFF0A0F24)
          : const Color(0xFFEAF1FF);
  Color get bg2 => black
      ? const Color(0xFF05080F)
      : dark
          ? const Color(0xFF120B2E)
          : const Color(0xFFE3ECFF);
  // Premium glass surface (approved preview 2026-12-19): translucent
  // over the gradient background, never flat solid.
  Color get surface => black
      ? const Color(0xFF05080F)
      : dark
          ? Colors.white.withValues(alpha: 0.06)
          : Colors.white.withValues(alpha: 0.72);
  Color get solid => black
      ? const Color(0xFF05080F)
      : dark
          ? const Color(0xFF163468)
          : Colors.white;
  // Stitch design-system elevated surface (2026-12-17 reference).
  Color get surfaceElevated => black
      ? const Color(0xFF101827)
      : dark
          ? const Color(0xFF26508F)
          : Colors.white.withValues(alpha: 0.62);
  Color get outline => black
      ? const Color(0xFF1E2A3D)
      : dark
          ? const Color(0xFF1A3A6E)
          : const Color(0xFFDBE3F0);
  Color get text => dark ? const Color(0xFFEEF2FF) : const Color(0xFF101A33);
  Color get muted => black
      ? const Color(0xFF9FB0C3)
      : dark
          ? const Color(0xFFAEBADD)
          : const Color(0xFF5B718C);
  Color get accent => const Color(0xFF2196F3);
  Color get cyan => const Color(0xFF22D3EE);
  Color get amber => const Color(0xFFF59E0B);
  Color get orange => const Color(0xFFFF8A1E);
  Color get green => dark ? const Color(0xFF22C55E) : const Color(0xFF16A34A);
  Color get red => const Color(0xFFFF3344);
  Color get border => dark
      ? Colors.white.withValues(alpha: 0.10)
      : Colors.white.withValues(alpha: 0.80);
  // Raised glass disc (approved preview): same in light and dark.
  Color get disc1 => const Color(0xFF1E3A8A);
  Color get discA1 => const Color(0xFF2563EB);
  Color get discA2 => const Color(0xFF7DD3FC);
  Color get discHi => const Color(0xFF7DD3FC);
  double get shadowA => dark ? 0.55 : 0.22;

  List<BoxShadow> cardShadow(Color glow) => [
        BoxShadow(
            color: (dark ? Colors.black : const Color(0xFF0E2A5A))
                .withValues(alpha: dark ? 0.28 : 0.05),
            blurRadius: 2,
            offset: const Offset(0, 1)),
        BoxShadow(
            color: (dark ? Colors.black : const Color(0xFF0E2A5A))
                .withValues(alpha: dark ? 0.55 : 0.18),
            blurRadius: 34,
            spreadRadius: -14,
            offset: const Offset(0, 14)),
        BoxShadow(
            color: glow.withValues(alpha: 0.10),
            blurRadius: 26,
            offset: const Offset(0, 8)),
      ];
}

/// Test seam for the Drive download: reports progress/phase exactly
/// like downloadUpdate in updater.dart, returns the APK path.
typedef UpdateDownloaderForTest = Future<String> Function(
  UpdateInfo info, {
  void Function(double progress)? onProgress,
  void Function(UpdatePhase phase)? onPhase,
  void Function(String line)? onLog,
});

class TipsTopApp extends StatefulWidget {
  const TipsTopApp(
      {super.key,
      this.updateCheckerForTest,
      this.updateDownloaderForTest,
      this.themeModeForTest,
      this.onThemeModeSavedForTest,
      this.languageForTest,
      this.onLanguageSavedForTest,
      this.initialStepsForTest,
      this.initialConnectedForTest = false,
      this.initialLogLinesForTest,
      this.initialLockForTest,
      this.initialEngineForTest,
      this.initialBusyForTest = false,
      this.initialWizardProbeTextForTest,
      this.initialWizardRecForTest,
      this.initialConnectedEngineForTest,
      this.initialPingForTest});

  /// Test seam only; production always checks Google Drive.
  @visibleForTesting
  final Future<UpdateInfo> Function()? updateCheckerForTest;
  @visibleForTesting
  final UpdateDownloaderForTest? updateDownloaderForTest;

  /// Test seam: saved theme choice (null = no saved choice = light).
  @visibleForTesting
  final ShellThemeMode? themeModeForTest;
  @visibleForTesting
  final void Function(ShellThemeMode)? onThemeModeSavedForTest;

  /// Test seam: saved UI language (true = Persian). Null = load the
  /// persisted choice; no saved choice defaults to Persian.
  @visibleForTesting
  final bool? languageForTest;
  @visibleForTesting
  final void Function(bool)? onLanguageSavedForTest;

  /// Test seams for the approved-preview structure (checklist, home
  /// activity log): real steps/log injected, nothing fabricated in
  /// production.
  @visibleForTesting
  final List<ConnectionStep>? initialStepsForTest;
  @visibleForTesting
  final bool initialConnectedForTest;
  @visibleForTesting
  final List<String>? initialLogLinesForTest;
  @visibleForTesting
  final String? initialLockForTest;
  @visibleForTesting
  final String? initialEngineForTest;
  @visibleForTesting
  final bool initialBusyForTest;
  @visibleForTesting
  final String? initialWizardProbeTextForTest;
  @visibleForTesting
  final WizardRecommendation? initialWizardRecForTest;
  @visibleForTesting
  final String? initialConnectedEngineForTest;
  @visibleForTesting
  final int? initialPingForTest;
  @override
  State<TipsTopApp> createState() => _TipsTopAppState();
}

class _TipsTopAppState extends State<TipsTopApp> with WidgetsBindingObserver {
  bool fa = true;

  /// Default LIGHT until the user picks otherwise in Settings.
  ShellThemeMode themeMode = ShellThemeMode.light;
  static const _channel = MethodChannel('tipstopnetwork/engine');

  ShellThemeMode get _effective {
    if (themeMode != ShellThemeMode.system) return themeMode;
    return WidgetsBinding.instance.platformDispatcher.platformBrightness ==
            Brightness.dark
        ? ShellThemeMode.dark
        : ShellThemeMode.light;
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    if (widget.themeModeForTest != null) {
      themeMode = widget.themeModeForTest!;
    } else {
      _loadThemeMode();
    }
    if (widget.languageForTest != null) {
      fa = widget.languageForTest!;
    } else {
      _loadLanguage();
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangePlatformBrightness() {
    // Only a user who explicitly chose "system" follows the system.
    if (themeMode == ShellThemeMode.system && mounted) setState(() {});
  }

  Future<void> _loadThemeMode() async {
    try {
      final saved = await _channel.invokeMethod<String>('getThemeMode');
      if (!mounted || saved == null) return; // no choice -> stay light
      setState(() => themeMode = shellThemeFromName(saved));
    } catch (_) {
      // No native store (tests/desktop shell): stay light.
    }
  }

  Future<void> _loadLanguage() async {
    try {
      final saved = await _channel.invokeMethod<String>('getLanguage');
      if (!mounted || saved == null) return; // no choice -> Persian
      setState(() => fa = saved != 'en');
    } catch (_) {
      // No native store (tests/desktop shell): stay Persian.
    }
  }

  /// Language choice persists across restarts (3.0.26).
  void _setLanguage(bool persian) {
    setState(() => fa = persian);
    widget.onLanguageSavedForTest?.call(persian);
    _channel.invokeMethod<void>(
        'setLanguage', {'lang': persian ? 'fa' : 'en'}).catchError((Object _) {});
  }

  void _setThemeMode(ShellThemeMode mode) {
    setState(() => themeMode = mode);
    widget.onThemeModeSavedForTest?.call(mode);
    _channel.invokeMethod<void>(
        'setThemeMode', {'mode': mode.name}).catchError((Object _) {});
  }

  ThemeData _theme(ShellThemeMode effective) {
    final t = _T(effective);
    final isDark = t.dark;
    return ThemeData(
      brightness: isDark ? Brightness.dark : Brightness.light,
      scaffoldBackgroundColor: t.bg,
      colorScheme: ColorScheme(
        brightness: isDark ? Brightness.dark : Brightness.light,
        primary: t.accent,
        onPrimary: Colors.white,
        secondary: t.cyan,
        onSecondary: Colors.white,
        error: t.red,
        onError: Colors.white,
        surface: t.surface,
        onSurface: t.text,
      ),
      dialogTheme: DialogThemeData(backgroundColor: t.solid),
      // Vazirmatn (OFL, bundled in assets/fonts) for Persian;
      // Rubik for Latin — declared here, but no valid local Rubik
      // file exists in the repo yet, so it falls back until bundled.
      fontFamily: fa ? 'Vazirmatn' : 'Rubik',
      fontFamilyFallback: const ['Vazirmatn', 'Rubik'],
    );
  }

  @override
  Widget build(BuildContext context) {
    final effective = _effective;
    return MaterialApp(
      debugShowCheckedModeBanner: false,
      theme: _theme(effective),
      darkTheme: _theme(effective),
      themeMode: ThemeMode.light,
      home: Directionality(
        textDirection: fa ? TextDirection.rtl : TextDirection.ltr,
        child: HomePage(
          fa: fa,
          themeMode: themeMode,
          effectiveTheme: effective,
          updateCheckerForTest: widget.updateCheckerForTest,
          updateDownloaderForTest: widget.updateDownloaderForTest,
          onToggleLang: () => _setLanguage(!fa),
          onSetLang: _setLanguage,
          onThemeModeChanged: _setThemeMode,
          initialStepsForTest: widget.initialStepsForTest,
          initialConnectedForTest: widget.initialConnectedForTest,
          initialLogLinesForTest: widget.initialLogLinesForTest,
          initialLockForTest: widget.initialLockForTest,
          initialEngineForTest: widget.initialEngineForTest,
          initialBusyForTest: widget.initialBusyForTest,
          initialWizardProbeTextForTest:
              widget.initialWizardProbeTextForTest,
          initialWizardRecForTest: widget.initialWizardRecForTest,
          initialConnectedEngineForTest:
              widget.initialConnectedEngineForTest,
          initialPingForTest: widget.initialPingForTest,
        ),
      ),
    );
  }
}

/// Country catalog for the lock picker (search + suggested + all),
/// modelled on the UAC video Armin sent. Code is the ISO exit country
/// that must be proven through the engine's own path before "connected".
const _countries = <(String, String, String)>[
  ('US', 'ایالات متحده', 'United States'),
  ('DE', 'آلمان', 'Germany'),
  ('NL', 'هلند', 'Netherlands'),
  ('GB', 'بریتانیا', 'United Kingdom'),
  ('FR', 'فرانسه', 'France'),
  ('CH', 'سوئیس', 'Switzerland'),
  ('SE', 'سوئد', 'Sweden'),
  ('CA', 'کانادا', 'Canada'),
  ('AT', 'اتریش', 'Austria'),
  ('PL', 'لهستان', 'Poland'),
  ('FI', 'فنلاند', 'Finland'),
  ('RO', 'رومانی', 'Romania'),
  ('BG', 'بلغارستان', 'Bulgaria'),
  ('CZ', 'چک', 'Czechia'),
  ('ES', 'اسپانیا', 'Spain'),
  ('IT', 'ایتالیا', 'Italy'),
  ('UA', 'اوکراین', 'Ukraine'),
  ('SG', 'سنگاپور', 'Singapore'),
  ('JP', 'ژاپن', 'Japan'),
  ('HK', 'هنگ‌کنگ', 'Hong Kong'),
  ('AU', 'استرالیا', 'Australia'),
  ('TR', 'ترکیه', 'Turkey'),
  ('AE', 'امارات', 'UAE'),
  ('IR', 'ایران', 'Iran'),
  ('NO', 'نروژ', 'Norway'),
  ('DK', 'دانمارک', 'Denmark'),
  ('IE', 'ایرلند', 'Ireland'),
  ('BE', 'بلژیک', 'Belgium'),
  ('PT', 'پرتغال', 'Portugal'),
  ('HU', 'مجارستان', 'Hungary'),
  ('GR', 'یونان', 'Greece'),
  ('KR', 'کره جنوبی', 'South Korea'),
  ('IN', 'هند', 'India'),
  ('BR', 'برزیل', 'Brazil'),
  ('MX', 'مکزیک', 'Mexico'),
  ('ZA', 'آفریقای جنوبی', 'South Africa'),
  ('NZ', 'نیوزیلند', 'New Zealand'),
];
const _suggestedCountries = [
  'US', 'DE', 'NL', 'GB', 'FR', 'CH', 'SE', 'CA', 'JP', 'HK'
];

const engines = [
  'Auto',
  'Xray',
  'TIP PoW',
  'TIP Direct',
  'Tor+WebTunnel',
  'Geph',
  'Clean IP',
  'GameDNS',
];

/// Safe migration for a stored/remembered engine selection from an
/// older version: unknown names (old prototypes) fall back to
/// Auto. The full engine set was restored 2026-12-20 (Armin:
/// clean-version decision revoked), so Direct/Clean IP/GameDNS/
/// Xray selections are valid again.
String migrateEngineSelection(String? saved) =>
    engines.contains(saved) ? saved! : 'Auto';

/// Short rail labels + icons + cheerful two-colour pairs per engine
/// (Auto first; colours from Armin's approved 3.0.8 preview).
/// Engine tile dot gradients + icons, exactly the approved preview
/// tiles (3.0.26: the top icon rail became the 2-column engine grid).
const _railMeta = <String, (String, IconData, Color, Color)>{
  'Auto': ('Auto', Icons.radar, Color(0xFFF97316), Color(0xFFEF4444)),
  'Xray': ('Xray', Icons.bolt, Color(0xFF06B6D4), Color(0xFF8B5CF6)),
  'TIP PoW': (
    'TIP PoW',
    Icons.shield_outlined,
    Color(0xFF2563EB),
    Color(0xFF06B6D4)
  ),
  'TIP Direct': (
    'TIP Direct',
    Icons.route,
    Color(0xFF0EA5E9),
    Color(0xFF22C55E)
  ),
  'Tor+WebTunnel': (
    'Tor+WebTunnel',
    Icons.blur_circular,
    Color(0xFF7C3AED),
    Color(0xFF2563EB)
  ),
  'Geph': ('Geph', Icons.public, Color(0xFF22C55E), Color(0xFF0EA5E9)),
  'Clean IP': (
    'Clean IP',
    Icons.cleaning_services_outlined,
    Color(0xFF14B8A6),
    Color(0xFF0EA5E9)
  ),
  'GameDNS': (
    'GameDNS',
    Icons.sports_esports_outlined,
    Color(0xFFF59E0B),
    Color(0xFFEC4899)
  ),
};

/// Preview tile subtitles (Persian / English).
const _engineSubtitle = <String, (String, String)>{
  'Auto': ('خودکار · کیفیت واقعی', 'quality race'),
  'Xray': ('کانفیگ / اشتراک', 'config / subscription'),
  'TIP PoW': ('MASQUE + Psiphon', 'MASQUE + Psiphon'),
  'TIP Direct': ('WARP مستقیم', 'direct WARP'),
  'Tor+WebTunnel': ('پل وب‌تونل', 'webtunnel bridge'),
  'Geph': ('رایگان', 'free'),
  'Clean IP': ('IP تمیز', 'clean edge'),
  'GameDNS': ('DNS بازی', 'gaming DNS'),
};

/// Multi-colour gradient icon (approved preview): mature, cheerful,
/// two happy colours per icon instead of one flat tint.
Widget _gradIcon(IconData icon, Color c1, Color c2, double size) {
  return ShaderMask(
    blendMode: BlendMode.srcIn,
    shaderCallback: (bounds) => LinearGradient(
      begin: Alignment.topLeft,
      end: Alignment.bottomRight,
      colors: [c1, c2],
    ).createShader(bounds),
    child: Icon(icon, size: size, color: Colors.white, shadows: [
      Shadow(color: c1.withValues(alpha: 0.75), blurRadius: 8),
    ]),
  );
}

class HomePage extends StatefulWidget {
  const HomePage(
      {super.key,
      required this.fa,
      required this.themeMode,
      required this.effectiveTheme,
      required this.onToggleLang,
      required this.onSetLang,
      required this.onThemeModeChanged,
      this.updateCheckerForTest,
      this.updateDownloaderForTest,
      this.initialStepsForTest,
      this.initialConnectedForTest = false,
      this.initialLogLinesForTest,
      this.initialLockForTest,
      this.initialEngineForTest,
      this.initialBusyForTest = false,
      this.initialWizardProbeTextForTest,
      this.initialWizardRecForTest,
      this.initialConnectedEngineForTest,
      this.initialPingForTest});
  final bool fa;
  final ShellThemeMode themeMode;
  final ShellThemeMode effectiveTheme;
  @visibleForTesting
  final Future<UpdateInfo> Function()? updateCheckerForTest;
  @visibleForTesting
  final UpdateDownloaderForTest? updateDownloaderForTest;

  final VoidCallback onToggleLang;
  final void Function(bool) onSetLang;
  final void Function(ShellThemeMode) onThemeModeChanged;
  @visibleForTesting
  final List<ConnectionStep>? initialStepsForTest;
  @visibleForTesting
  final bool initialConnectedForTest;
  @visibleForTesting
  final List<String>? initialLogLinesForTest;
  @visibleForTesting
  final String? initialLockForTest;
  @visibleForTesting
  final String? initialEngineForTest;
  @visibleForTesting
  final bool initialBusyForTest;
  @visibleForTesting
  final String? initialWizardProbeTextForTest;
  @visibleForTesting
  final WizardRecommendation? initialWizardRecForTest;
  @visibleForTesting
  final String? initialConnectedEngineForTest;
  @visibleForTesting
  final int? initialPingForTest;
  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage>
    with TickerProviderStateMixin, WidgetsBindingObserver {
  final List<ConnectionStep> steps = [];

  /// Timestamped real log lines for the Activity tab (copy/save/share).
  /// Only real steps, errors and rejection reasons; credentials are
  /// redacted in log_export.dart before export.
  final List<String> logLines = [];
  static const _logChannel = MethodChannel('tipstopnetwork/engine');

  void _log(String line) => logLines
      .add('[${logTimestamp(DateTime.now())}] ${sanitizeLogLine(line)}');

  String get _logText => buildLogText(
        lines: logLines,
        generatedAt: DateTime.now(),
        platform: defaultTargetPlatform.name,
        engine: lastAttemptEngine ?? engine,
        lock: lock,
        status: status,
      );

  void _snack(String faText, String enText) {
    if (!mounted) return;
    ScaffoldMessenger.of(context)
        .showSnackBar(SnackBar(content: Text(t(faText, enText))));
  }

  Future<void> _copyLog() async {
    await Clipboard.setData(ClipboardData(text: _logText));
    _snack('لاگ کپی شد', 'Log copied');
    await _syncNativeState();
  }

  /// Android: system share sheet with a .txt file.
  /// Windows: saves the .txt under Documents/TipsTopNetwork.
  Future<void> _shareLog() async {
    final now = DateTime.now();
    try {
      final saved = await _logChannel.invokeMethod<String>('shareLog', {
        'filename': logFileName(now),
        'text': buildLogText(
          lines: logLines,
          generatedAt: now,
          platform: defaultTargetPlatform.name,
          engine: lastAttemptEngine ?? engine,
          lock: lock,
          status: status,
        ),
      });
      if (saved != null && saved.isNotEmpty) {
        _snack('لاگ ذخیره شد: $saved', 'Log saved: $saved');
      } else {
        _snack('پنجره اشتراک‌گذاری باز شد', 'Share sheet opened');
      }
    } on MissingPluginException {
      await _copyLog();
    } on PlatformException catch (e) {
      _log('share/save log failed: ${e.code} ${e.message ?? ''}');
      await _copyLog();
    }
  }


  /// One-tap diagnostic report for Ana (Armin, 2026-12-21): real
  /// app/core/device/network facts, recent actions and stuck point,
  /// last error, secret-free settings, a LIVE self-test probe and
  /// config counts by protocol. Nothing is fabricated: a failed
  /// probe or missing native fact is reported as such.
  Future<String> _buildDiagnosticReport() async {
    Map<String, Object?> native = {};
    try {
      final raw = await _logChannel
          .invokeMethod<Map<dynamic, dynamic>>('diagnosticInfo');
      if (raw != null) {
        native = raw.map((k, v) => MapEntry(k.toString(), v));
      }
    } catch (e) {
      native = {'error': '$e'};
    }
    var configCounts = <String, int>{};
    try {
      final rawProfiles =
          await _logChannel.invokeMethod<String>('getXrayProfiles') ?? '';
      configCounts = configProtocolCounts(rawProfiles);
    } catch (_) {}
    await _loadExtras();
    // Live self-test: DNS + Cloudflare trace (exit IP/country) +
    // foreign HTTPS timing, measured right now on this network.
    var dnsOk = false;
    var dnsMs = 0;
    String? probeIp;
    String? probeCountry;
    var traceOk = false;
    var traceMs = 0;
    var httpsOk = false;
    var httpsMs = 0;
    String? probeError;
    try {
      final sw = Stopwatch()..start();
      final addrs = await InternetAddress.lookup('www.cloudflare.com')
          .timeout(const Duration(seconds: 6));
      dnsOk = addrs.isNotEmpty;
      dnsMs = sw.elapsedMilliseconds;
    } catch (e) {
      probeError = 'dns: $e';
    }
    final client = HttpClient()
      ..connectionTimeout = const Duration(seconds: 8);
    try {
      final sw = Stopwatch()..start();
      final req = await client
          .getUrl(Uri.parse('https://www.cloudflare.com/cdn-cgi/trace'))
          .timeout(const Duration(seconds: 10));
      final resp = await req.close().timeout(const Duration(seconds: 10));
      final body = await resp.transform(utf8.decoder).join();
      traceMs = sw.elapsedMilliseconds;
      if (resp.statusCode == 200) {
        for (final line in body.split('\n')) {
          if (line.startsWith('ip=')) probeIp = line.substring(3).trim();
          if (line.startsWith('loc=')) {
            probeCountry = line.substring(4).trim();
          }
        }
        traceOk = probeIp != null && probeIp.isNotEmpty;
      }
    } catch (e) {
      probeError = '${probeError ?? ''} trace: $e'.trim();
    }
    try {
      final sw = Stopwatch()..start();
      final req = await client
          .getUrl(Uri.parse('https://www.google.com/generate_204'))
          .timeout(const Duration(seconds: 10));
      final resp = await req.close().timeout(const Duration(seconds: 10));
      await resp.drain<void>();
      httpsOk = resp.statusCode == 204 || resp.statusCode == 200;
      httpsMs = sw.elapsedMilliseconds;
    } catch (e) {
      probeError = '${probeError ?? ''} https: $e'.trim();
    }
    client.close(force: true);
    final verdict = wizardRecommend(WizardProbe(
      dnsOk: dnsOk,
      dnsMs: dnsMs,
      traceOk: traceOk,
      traceMs: traceMs,
      ip: probeIp,
      loc: probeCountry,
      httpsOk: httpsOk,
      httpsMs: httpsMs,
      vpnConnected: connected,
      killSwitchBlocking: killBlocking,
    )).verdict.name;
    _log('diagnostic self-test dnsOk=$dnsOk dnsMs=$dnsMs '
        'traceOk=$traceOk ip=${probeIp ?? '?'} '
        'loc=${probeCountry ?? '?'} httpsOk=$httpsOk '
        'httpsMs=$httpsMs verdict=$verdict');
    return buildDiagnosticReport(
      generatedAt: DateTime.now(),
      platform: defaultTargetPlatform.name,
      selectedEngine: engine,
      lastAttemptEngine: lastAttemptEngine,
      lock: lock,
      status: status,
      connected: connected,
      busy: busy,
      connectedEngine: connectedEngine,
      exitIp: exitIp,
      exitCountry: exitCountry,
      pingMs: lastPingMs,
      native: native,
      settings: {
        'language': widget.fa ? 'fa' : 'en',
        'theme': widget.themeMode.name,
        'kill-switch': killSwitch,
        'kill-switch-blocking': killBlocking,
        'direct-bypass-apps-count': splitSelection.length,
        'pow-sni': powSni ?? 'unknown',
        'operator': operatorName,
        'lan-share': extras['lanShare'] == true,
        'tracker-block': extras['trackerBlock'] == true,
        'boot-connect': extras['bootConnect'] == true,
        'paused': paused,
      },
      selfTest: {
        // App process is disallowed from its own TUN, so this
        // probe measures the direct underlay, never the tunnel
        // exit, while connected (device 2026-12-21: probe IR
        // beside a proven US exit).
        'scope': connected
            ? 'direct-underlay (app bypasses own TUN); exit proof above is the tunnel'
            : 'direct (not connected)',
        'dnsOk': dnsOk,
        'dnsMs': dnsMs,
        'traceOk': traceOk,
        'traceMs': traceMs,
        'probeIp': probeIp,
        'probeCountry': probeCountry,
        'httpsOk': httpsOk,
        'httpsMs': httpsMs,
        'verdict': verdict,
        'error': probeError,
      },
      configCounts: configCounts,
      lines: logLines,
    );
  }

  Future<void> _copyDiagnostic() async {
    if (diagnosticBusy) return;
    setState(() => diagnosticBusy = true);
    try {
      final text = await _buildDiagnosticReport();
      await Clipboard.setData(ClipboardData(text: text));
      _snack('گزارش تشخیصی برای آنا کپی شد',
          'Diagnostic report for Ana copied');
    } catch (e) {
      _log('diagnostic report failed: $e');
      _snack('ساختن گزارش تشخیصی انجام نشد؛ جزئیات در تب فعالیت',
          'Diagnostic report failed; details in Activity');
    } finally {
      if (mounted) setState(() => diagnosticBusy = false);
    }
  }

  Future<void> _saveDiagnostic() async {
    if (diagnosticBusy) return;
    setState(() => diagnosticBusy = true);
    try {
      final now = DateTime.now();
      final text = await _buildDiagnosticReport();
      final saved = await _logChannel.invokeMethod<String>('shareLog', {
        'filename': diagnosticFileName(now),
        'text': text,
      });
      if (saved != null && saved.isNotEmpty) {
        _snack('گزارش تشخیصی ذخیره شد: $saved',
            'Diagnostic report saved: $saved');
      } else {
        _snack('پنجره اشتراک‌گذاری گزارش تشخیصی باز شد',
            'Diagnostic report share sheet opened');
      }
    } catch (e) {
      _log('diagnostic save failed: $e');
      await Clipboard.setData(
          ClipboardData(text: await _buildDiagnosticReport()));
      _snack('ذخیره انجام نشد؛ گزارش تشخیصی کپی شد',
          'Save failed; diagnostic report copied');
    } finally {
      if (mounted) setState(() => diagnosticBusy = false);
    }
  }

  void _clearLog() {
    // Clearing the log must never reset connection state/status.
    setState(() {
      logLines.clear();
      steps.clear();
    });
  }

  // Real adapters over the 'tipstopnetwork/engine' platform channel.
  // Until the native side is present on a build, every engine reports
  // EngineException(nativeUnavailable) in its step — honestly, with no
  // fake steps.
  final NativeBridge bridge = NativeBridge();
  List<EngineAdapter> adapters = buildAdapters();

  void rebuildAdapters() {
    adapters = buildAdapters(bridge: bridge);
  }

  final SyncedConnectionMemory memory =
      SyncedConnectionMemory(InMemoryMemoryStore());

  String engine = 'Auto';

  /// Engine of the most recent connect attempt. The log header uses
  /// this, not the currently selected tile: tapping another engine
  /// after a test must not rewrite the header (2026-12-19 log said
  /// engine of an earlier attempt over its steps).
  String? lastAttemptEngine;
  bool updateBusy = false;
  double? updateProgress;
  UpdatePhase? updatePhase;

  /// Last update failure in clear Persian/English, kept on the home
  /// banner (with retry) instead of vanishing (Armin, 3.0.10).
  String? updateError;
  String updateStatus = '';

  int get _updatePercent => ((updateProgress ?? 0) * 100).round();

  /// One shared progress line for the home banner AND Settings, so
  /// the download is visible wherever it was started from.
  String get _updateProgressText => updatePhase == UpdatePhase.verifying
      ? t('دانلود تمام شد؛ در حال راستی‌آزمایی فایل…',
          'Download finished; verifying the file…')
      : t('در حال دانلود آپدیت از گوگل درایو… $_updatePercent٪',
          'Downloading update from Google Drive… $_updatePercent%');

  /// Newer build found on Drive, not yet installed. Drives the banner
  /// at the top of home so dismissing the dialog never loses the
  /// update (Armin, 3.0.9: «آپدیت خودکار کار نمی‌کند» — it had run and
  /// found 3.0.8, but nothing stayed visible).
  UpdateInfo? pendingUpdate;

  final UpdateCheckGate _updateGate = UpdateCheckGate();

  /// In-app update via Google Drive only (no other source).
  /// Automatic check on EVERY app open (no time throttle — the old
  /// 6-hour throttle hid fresh builds), once per session, plus the
  /// manual button in Settings which always checks. A newer build
  /// prompts immediately; download shows progress, size+SHA-256 are
  /// verified, then the system installer opens.
  Future<void> _autoCheckUpdate() async {
    if (!_updateGate.claimAutoCheck()) return;
    await _checkUpdate(auto: true);
  }

  Future<void> _checkUpdate({bool auto = false}) async {
    if (updateBusy) return;
    setState(() {
      updateBusy = true;
      updateProgress = null;
      updatePhase = null;
      updateError = null;
      if (!auto) {
        updateStatus = t('در حال بررسی آپدیت از گوگل درایو…',
            'Checking for updates on Google Drive…');
      }
    });
    try {
      final info =
          await (widget.updateCheckerForTest?.call() ?? checkForUpdate());
      _log('update check (Drive${auto ? ', auto' : ''}): '
          'remote=${info.version} code=${info.code} '
          'installed=$currentVersionCode');
      if (!info.isNewer) {
        if (mounted) {
          // Visible result even for the automatic check, so Settings
          // proves the auto-check ran; manual also gets a SnackBar.
          setState(() {
            pendingUpdate = null;
            updateStatus = t('برنامه به‌روز است ($currentVersion)',
                'App is up to date ($currentVersion)');
          });
          if (!auto) {
            _snack('برنامه به‌روز است ($currentVersion)',
                'App is up to date ($currentVersion)');
          }
        }
        return;
      }
      if (!mounted) return;
      // Banner first, dialog second: if the dialog is dismissed the
      // update stays visible at the top of home.
      setState(() {
        pendingUpdate = info;
        updateStatus = t('نسخه تازه ${info.version} آماده است',
            'Version ${info.version} is ready');
      });
      final go = await showDialog<bool>(
        context: context,
        builder: (ctx) => AlertDialog(
          backgroundColor: tk.solid,
          shape:
              RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
          title: Text(t('آپدیت تازه آماده است', 'Update available'),
              style: TextStyle(color: tk.text)),
          content: Text(
              t('نسخه ${info.version} از گوگل درایو دانلود و نصب شود؟',
                  'Download and install version ${info.version} from Google Drive?'),
              style: TextStyle(color: tk.muted)),
          actions: [
            TextButton(
                onPressed: () => Navigator.pop(ctx, false),
                child: Text(t('بعداً', 'Later'))),
            FilledButton(
                onPressed: () => Navigator.pop(ctx, true),
                child: Text(t('آپدیت کن', 'Update'))),
          ],
        ),
      );
      if (go != true || !mounted) {
        if (mounted && !auto) {
          _snack(
              'نسخه تازه ${info.version} آماده است؛ از بنر بالای صفحه اصلی آپدیت کن',
              'Version ${info.version} is ready; update from the banner on home');
        }
        return;
      }
      // Started from the dialog: land on home so the banner's
      // progress bar + percent are right in front of the user and
      // can never be lost behind another tab (Armin, 3.0.10).
      if (mounted) setState(() => tab = 0);
      await _doDownloadUpdate(info);
    } catch (e) {
      _handleUpdateError(e, snack: !auto);
    } finally {
      if (mounted) {
        setState(() {
          updateBusy = false;
          updateProgress = null;
          updatePhase = null;
        });
      }
    }
  }

  /// Log the real reason and show it clearly (banner + Settings +
  /// SnackBar); the pending update stays so retry is one tap.
  void _handleUpdateError(Object e, {bool snack = true}) {
    _log('update failed: $e');
    if (!mounted) return;
    final message = describeUpdateError(e, fa: widget.fa);
    setState(() {
      updateError = message;
      updateStatus = message;
    });
    if (snack) {
      ScaffoldMessenger.of(context)
          .showSnackBar(SnackBar(content: Text(message)));
    }
  }

  /// Download from Drive, verify size+SHA-256 (in updater.dart), open
  /// the system installer. Caller owns updateBusy and error handling.
  /// Progress is visible from the first moment (0%) on the home
  /// banner and in Settings — never an invisible download.
  Future<void> _doDownloadUpdate(UpdateInfo info) async {
    _log('update download requested: version=${info.version} '
        'code=${info.code} size=${info.size}');
    setState(() {
      updateError = null;
      updatePhase = UpdatePhase.downloading;
      updateProgress = 0;
      updateStatus = _updateProgressText;
    });
    var lastPercent = -1;
    void onProgress(double v) {
      if (!mounted) return;
      final percent = (v * 100).round();
      if (percent == lastPercent && v < 1) return;
      lastPercent = percent;
      setState(() {
        updateProgress = v;
        updateStatus = _updateProgressText;
      });
    }

    void onPhase(UpdatePhase phase) {
      _log('update phase: ${phase.name}');
      if (!mounted) return;
      setState(() {
        updatePhase = phase;
        if (phase == UpdatePhase.verifying) updateProgress = 1;
        updateStatus = _updateProgressText;
      });
    }

    if (info.platform == UpdatePlatform.android &&
        widget.updateDownloaderForTest == null) {
      // No REQUEST_INSTALL_PACKAGES / self-install (Play Protect): open
      // the official Drive download in the browser instead.
      _log('update download opened in browser: version=${info.version}');
      final ok = await _logChannel.invokeMethod<bool>(
          'openUpdateDownload', {'url': driveDirectUrl(info.apkFileId)});
      if (mounted) {
        setState(() {
          updatePhase = null;
          updateProgress = 0;
          if (ok == true) pendingUpdate = null;
          updateStatus = ok == true
              ? t('دانلود آپدیت در مرورگر باز شد',
                  'Update download opened in browser')
              : t('بازکردن دانلود آپدیت ممکن نشد',
                  'Could not open update download');
        });
        if (ok != true) {
          _snack('بازکردن دانلود آپدیت ممکن نشد',
              'Could not open update download');
        }
      }
      return;
    }
    String? updateDirPath;
    if (widget.updateDownloaderForTest == null) {
      try {
        updateDirPath = await _logChannel.invokeMethod<String>('updateDir');
      } catch (_) {}
    }
    final path = widget.updateDownloaderForTest != null
        ? await widget.updateDownloaderForTest!(info,
            onProgress: onProgress, onPhase: onPhase, onLog: _log)
        : await downloadUpdate(info,
            onProgress: onProgress,
            onPhase: onPhase,
            onLog: _log,
            updateDirPath: updateDirPath);
    _log('update downloaded+verified sha256=${info.sha256}');
    // Windows only here: Android returned above (browser download, no
    // self-install). Windows Setup.exe is launched by the runner.
    final ok = await _logChannel.invokeMethod<bool>(
        'installUpdate', {'path': path});
    if (mounted) {
      setState(() {
        if (ok == true) pendingUpdate = null;
        updateStatus = ok == true
            ? t('نصب‌کننده باز شد', 'Installer opened')
            : t('بازکردن نصب‌کننده ممکن نشد', 'Could not open installer');
      });
      if (ok != true) {
        _snack('بازکردن نصب‌کننده ممکن نشد', 'Could not open installer');
      }
    }
  }

  /// Banner / Settings «download now» for an already-found update.
  Future<void> _downloadPendingUpdate() async {
    final info = pendingUpdate;
    if (info == null || updateBusy) return;
    setState(() {
      updateBusy = true;
      updateProgress = null;
      updatePhase = null;
      updateError = null;
    });
    try {
      await _doDownloadUpdate(info);
    } catch (e) {
      _handleUpdateError(e);
    } finally {
      if (mounted) {
        setState(() {
          updateBusy = false;
          updateProgress = null;
          updatePhase = null;
        });
      }
    }
  }

  String? lock;

  /// Real operator name (native), shown in the connect checklist.
  String operatorName = '';

  /// Current saved PoW SNI (native truth), shown in Settings.
  String? powSni;

  // Connection-magic card state: result of the REAL probe only.
  bool wizardProbing = false;
  String wizardProbeText = '';
  WizardRecommendation? wizardRec;

  // 3.0.25 extras state (native truth, re-read on open/resume).
  Map<String, dynamic> extras = {};
  bool paused = false;
  int pauseDeadlineMs = 0;
  final List<double> downSamples = [];
  final List<double> upSamples = [];
  double downRate = 0;
  double upRate = 0;
  int? _lastUidRx;
  int? _lastUidTx;
  DateTime? _lastTrafficAt;
  Timer? _trafficTimer;
  bool speedTesting = false;
  String speedResult = '';
  bool killSwitch = false;
  bool killBlocking = false;
  Set<String> splitSelection = {};
  bool busy = false;
  bool connected = false;

  /// Cancel-while-connecting (device 2026-12-19: long-budget engines
  /// connecting trapped the UI — disc and engine tiles were disabled
  /// for the whole 90-180s budget, so Armin could neither disconnect
  /// nor switch engine). The token cancels the orchestrator and the
  /// native phase at once; the generation guard makes a late result
  /// from a cancelled attempt unable to resurrect state.
  CancelToken? _connectToken;
  int _connectGen = 0;
  String status = '';
  int tab = 0;
  int logFilter = 0; // 0 all, 1 errors, 2 warnings/skipped
  bool diagnosticBusy = false;

  // Real result data only — null renders as «—», never invented.
  String? exitCountry;
  String? exitIp;
  String? connectedEngine;
  int? lastPingMs;
  final List<int> pingHistory = [];
  DateTime? connectedAt;
  DateTime? connectStartedAt;
  Duration connectElapsed = Duration.zero;
  Timer? _connectTicker;
  Timer? _ticker;
  Duration elapsed = Duration.zero;

  late final AnimationController _pulse = AnimationController(
      vsync: this, duration: const Duration(milliseconds: 2600))
    ..repeat();
  late final AnimationController _orbit =
      AnimationController(vsync: this, duration: const Duration(seconds: 7))
        ..repeat();
  late final AnimationController _breathe =
      AnimationController(vsync: this, duration: const Duration(seconds: 2))
        ..repeat(reverse: true);

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    if (widget.initialStepsForTest != null) {
      steps.addAll(widget.initialStepsForTest!);
    }
    if (widget.initialLogLinesForTest != null) {
      logLines.addAll(widget.initialLogLinesForTest!);
    }
    connected = widget.initialConnectedForTest;
    busy = widget.initialBusyForTest;
    if (widget.initialWizardProbeTextForTest != null) {
      wizardProbeText = widget.initialWizardProbeTextForTest!;
    }
    wizardRec = widget.initialWizardRecForTest;
    connectedEngine = widget.initialConnectedEngineForTest;
    lastPingMs = widget.initialPingForTest;
    if (widget.initialLockForTest != null) lock = widget.initialLockForTest;
    if (widget.initialEngineForTest != null) {
      engine = migrateEngineSelection(widget.initialEngineForTest);
    }
    // Live native progress (Tor bootstrap % etc.) into the small
    // top live-steps card + Activity log; real facts only.
    bridge.onProgress = (engineId, detail) {
      if (!mounted || detail.isEmpty) return;
      final name = _engineDisplay[engineId] ?? engineId;
      final step = ConnectionStep(name, StepPhase.start, StepState.testing,
          detail: detail);
      logLines.add(stepLogLine(step, DateTime.now()));
      setState(() => steps.add(step));
    };
    bridge.attachProgressHandler();
    bridge.onLaunchAction = _handleLaunchAction;
    // Restore real state from the native VPN service: the widget tree /
    // Activity may be recreated while the tunnel stays up.
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _showLastCrash();
      _loadPowSni();
      unawaited(_operatorName().then((op) {
        if (mounted && op.isNotEmpty) setState(() => operatorName = op);
      }));
      _loadSplitKill();
      _loadExtras();
      _syncNativeState();
      _autoCheckUpdate();
      _consumeLaunchAction();
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _syncNativeState();
      _loadExtras();
    }
  }

  /// Tile/widget/boot asked us to connect (or toggle). Runs the
  /// same real connect path as the disc — never a shortcut.
  Future<void> _consumeLaunchAction() async {
    try {
      final action =
          await _logChannel.invokeMethod<String>('getLaunchAction');
      if (action != null) _handleLaunchAction(action);
    } catch (_) {
      // No native launch actions on this platform.
    }
  }

  void _handleLaunchAction(String action) {
    if (!mounted || busy) return;
    _log('launch action: $action');
    if (action.endsWith('LAUNCH_CONNECT')) {
      if (!connected) connect();
    } else if (action.endsWith('LAUNCH_TOGGLE')) {
      if (connected) {
        disconnect();
      } else {
        connect();
      }
    }
  }

  Future<void> _loadExtras() async {
    try {
      final raw =
          await _logChannel.invokeMethod<Map<dynamic, dynamic>>(
              'getExtrasState');
      if (!mounted || raw == null) return;
      setState(() {
        extras = raw.map((k, v) => MapEntry(k.toString(), v));
        paused = extras['paused'] == true;
        pauseDeadlineMs =
            (extras['pauseDeadlineMs'] as num?)?.toInt() ?? 0;
      });
    } catch (_) {
      // Platform without extras channel; card stays hidden-safe.
    }
  }

  Future<void> _setExtra(String method, bool on) async {
    try {
      final raw = await _logChannel.invokeMethod<Map<dynamic, dynamic>>(
          method, {'on': on});
      if (!mounted) return;
      if (raw != null) {
        setState(() =>
            extras = raw.map((k, v) => MapEntry(k.toString(), v)));
      }
      _log('extra $method -> $on');
    } catch (e) {
      _log('extra $method failed: $e');
      _snack('انجام نشد؛ جزئیات در تب فعالیت',
          'Failed; details in Activity');
    }
  }

  /// Live traffic sampling (1s) while connected: real UID counter
  /// deltas feed the home graph + rate cards and the monthly
  /// ledger. Stops with the tunnel; never fabricates a rate.
  void _startTrafficSampling() {
    _trafficTimer?.cancel();
    _lastUidRx = null;
    _lastUidTx = null;
    _lastTrafficAt = null;
    _trafficTimer = Timer.periodic(const Duration(seconds: 1), (_) async {
      if (!mounted || !connected || paused) return;
      try {
        final raw = await _logChannel
            .invokeMethod<Map<dynamic, dynamic>>('trafficStats');
        if (!mounted || raw == null) return;
        final rx = (raw['uidRx'] as num?)?.toInt() ?? -1;
        final tx = (raw['uidTx'] as num?)?.toInt() ?? -1;
        final now = DateTime.now();
        if (_lastUidRx != null && _lastTrafficAt != null) {
          final seconds =
              now.difference(_lastTrafficAt!).inMilliseconds / 1000;
          if (seconds > 0) {
            final dRx = counterDelta(_lastUidRx!, rx) / seconds;
            final dTx = counterDelta(_lastUidTx!, tx) / seconds;
            setState(() {
              downRate = dRx;
              upRate = dTx;
              downSamples.add(dRx);
              upSamples.add(dTx);
              if (downSamples.length > 90) downSamples.removeAt(0);
              if (upSamples.length > 90) upSamples.removeAt(0);
            });
          }
        }
        _lastUidRx = rx;
        _lastUidTx = tx;
        _lastTrafficAt = now;
      } catch (_) {
        // Counter unavailable; graph simply stays flat.
      }
    });
  }

  void _stopTrafficSampling() {
    _trafficTimer?.cancel();
    _trafficTimer = null;
    downRate = 0;
    upRate = 0;
  }

  static const _engineDisplay = {
    'tip_pow': 'TIP PoW',
    'geph': 'Geph',
    'tor_webtunnel': 'Tor+WebTunnel',
    'tip_direct': 'TIP Direct',
    'clean_ip': 'Clean IP',
    'game_dns': 'GameDNS',
    'xray': 'Xray',
  };

  /// A crash from the previous run is shown, never silent: status on
  /// home + full sanitized diagnostic in the Activity log.
  Future<void> _showLastCrash() async {
    try {
      final crash = await _logChannel.invokeMethod<String>('lastCrash');
      if (!mounted || crash == null || crash.isEmpty) return;
      _log('previous run crash diagnostic:\n$crash');
      setState(() {
        status = t(
            'اجرای قبلی برنامه بسته شد؛ دلیلش در تب فعالیت ثبت شد',
            'The previous run closed unexpectedly; details are in Activity');
      });
    } catch (_) {
      // No native crash store on this platform; nothing to show.
    }
  }

  Future<void> _syncNativeState() async {
    if (busy) return;
    final s = await bridge.connectionStatus();
    if (!mounted || s == null || busy) return;
    final nativeConnected = s['connected'] == true;
    final nativePaused = s['paused'] == true;
    if (mounted && (nativePaused != paused)) {
      setState(() {
        paused = nativePaused;
        pauseDeadlineMs =
            (s['pauseDeadlineMs'] as num?)?.toInt() ?? pauseDeadlineMs;
      });
      if (nativePaused) {
        _stopTrafficSampling();
      } else if (nativeConnected) {
        _startTrafficSampling();
      }
    }
    if (nativeConnected) {
      final atMs = (s['connectedAtMs'] as num?)?.toInt();
      final at = atMs == null || atMs <= 0
          ? DateTime.now()
          : DateTime.fromMillisecondsSinceEpoch(atMs);
      setState(() {
        connected = true;
        connectedEngine =
            _engineDisplay[s['engine']] ?? s['engine']?.toString();
        exitCountry = s['exitCountry']?.toString();
        exitIp = s['exitIp']?.toString();
        final ping = (s['pingMs'] as num?)?.toInt();
        if (ping != null && ping > 0) lastPingMs = ping;
        status = t('متصل — ${exitCountry ?? ''} ${exitIp ?? ''}',
            'Connected — ${exitCountry ?? ''} ${exitIp ?? ''}');
      });
      _startTicker(from: at);
      if (!nativePaused) _startTrafficSampling();
    } else if (connected) {
      // Native truth wins (e.g. VPN revoked while away).
      _stopTicker();
      _stopTrafficSampling();
      _engageKillSwitch('native state lost');
      setState(() {
        connected = false;
        connectedEngine = null;
        exitCountry = null;
        exitIp = null;
        status = t('قطع شد', 'Disconnected');
      });
    }
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _pulse.dispose();
    _orbit.dispose();
    _breathe.dispose();
    _ticker?.cancel();
    _connectTicker?.cancel();
    _trafficTimer?.cancel();
    super.dispose();
  }

  String t(String faText, String enText) => widget.fa ? faText : enText;
  _T get tk => _T(widget.effectiveTheme);

  void _startTicker({DateTime? from}) {
    _ticker?.cancel();
    connectedAt = from ?? DateTime.now();
    elapsed = DateTime.now().difference(connectedAt!);
    _ticker = Timer.periodic(const Duration(seconds: 1), (_) {
      if (mounted && connectedAt != null) {
        setState(() => elapsed = DateTime.now().difference(connectedAt!));
      }
    });
  }

  void _stopTicker() {
    _ticker?.cancel();
    _ticker = null;
    connectedAt = null;
    elapsed = Duration.zero;
  }

  String get _connectElapsedText {
    final sec = connectElapsed.inSeconds;
    String two(int v) => v.toString().padLeft(2, '0');
    return '${two(sec ~/ 60)}:${two(sec % 60)}';
  }

  String get _elapsedText {
    final s = elapsed.inSeconds;
    String two(int v) => v.toString().padLeft(2, '0');
    return '${two(s ~/ 3600)}:${two((s % 3600) ~/ 60)}:${two(s % 60)}';
  }

  Future<void> connect() async {
    final gen = ++_connectGen;
    final token = CancelToken();
    _connectToken = token;
    setState(() {
      busy = true;
      connected = false;
      steps.clear();
      pingHistory.clear();
      lastPingMs = null;
      exitCountry = null;
      exitIp = null;
      connectedEngine = null;
      status = t('در حال اتصال…', 'Connecting…');
    });
    _stopTicker();
    connectStartedAt = DateTime.now();
    connectElapsed = Duration.zero;
    _connectTicker?.cancel();
    _connectTicker = Timer.periodic(const Duration(seconds: 1), (_) {
      if (mounted && connectStartedAt != null) {
        setState(() =>
            connectElapsed = DateTime.now().difference(connectStartedAt!));
      }
    });
    lastAttemptEngine = engine;
    _log('connect requested engine=$engine lock=${lock ?? 'none'}');
    unawaited(_operatorName().then((op) {
      if (op.isNotEmpty) {
        if (mounted) setState(() => operatorName = op);
        _log('connect stage: operator=$op; stages: operator -> '
            'list/scan -> clean IP -> test -> connect');
      }
    }));
    rebuildAdapters();
    final consent = await bridge.requestVpnConsent();
    if (gen != _connectGen) return; // cancelled while consent was up
    if (!consent) {
      if (!mounted) return;
      _log('VPN consent denied');
      _connectTicker?.cancel();
      setState(() {
        busy = false;
        status = t('رضایت VPN داده نشد', 'VPN consent denied');
      });
      return;
    }
    // Kill Switch: seal user traffic BEFORE the engines race.
    // Only our own package (scan/Direct-WARP/Psiphon/Tor/Geph)
    // and split-selected apps bypass the sealed TUN; everyone
    // else stays blocked until the real TUN replaces the seal
    // or the attempt fails/cancels back into the sealed state.
    if (killSwitch) {
      final sealed = await _engageKillConnecting();
      if (gen != _connectGen) return;
      _log('kill switch connecting seal -> $sealed');
    }
    await memory.hydrate('default', lock);
    final orchestrator = Orchestrator(
      adapters,
      memory: memory,
      onStep: (s) {
        if (!mounted) return;
        logLines.add(stepLogLine(s, DateTime.now()));
        setState(() {
          steps.add(s);
          if (s.pingMs != null) {
            lastPingMs = s.pingMs;
            pingHistory.add(s.pingMs!);
          }
        });
      },
    );
    final result = await orchestrator.connect(
        lock: lock,
        manualEngine: engine == 'Auto' ? null : engine,
        cancelToken: token);
    if (!mounted) return;
    if (gen != _connectGen) {
      // Cancelled (or superseded by an engine switch) while this
      // attempt was in flight: its late verdict must not touch UI
      // state, and a late TUN must not stay up behind the cancel.
      if (result.connected) {
        unawaited(Future.wait([for (final a in adapters) a.stop()]));
      }
      return;
    }
    _log(result.connected
        ? 'connected engine=${result.engine} exit=${result.exitCountry} ${result.exitIp}'
        : 'rejected: ${result.reason}');
    _connectTicker?.cancel();
    if (connectStartedAt != null) {
      connectElapsed = DateTime.now().difference(connectStartedAt!);
    }
    setState(() {
      busy = false;
      connected = result.connected;
      if (result.connected) {
        exitCountry = result.exitCountry;
        exitIp = result.exitIp;
        connectedEngine = result.engine;
        status = t('متصل — ${result.exitCountry} ${result.exitIp}',
            'Connected — ${result.exitCountry} ${result.exitIp}');
      } else if (result.reason == 'cancelled') {
        status = t('اتصال لغو شد', 'Connection cancelled');
      } else if (result.reason.startsWith('geph-no-exit')) {
        status = _cleanDetail(ConnectionStep(
            'Geph', StepPhase.start, StepState.skipped,
            detail: result.reason));
      } else if (engine != 'Auto' && result.error != null) {
        // Manual engine: short readable reason on home; the raw
        // EngineException detail stays in Activity/log.
        status =
            '$engine: ${friendlyEngineError(result.error!, fa: widget.fa)}';
      } else {
        // Short summary on home; full reason stays in Activity/log.
        status = t('اتصال برقرار نشد؛ جزئیات در تب فعالیت',
            'Connection failed; details in Activity');
      }
    });
    if (result.connected) {
      setState(() => killBlocking = false);
      _startTicker();
      _startTrafficSampling();
      _loadExtras();
    } else {
      // Failure AND cancel both return to the sealed state when
      // Kill Switch is on: cancelling a connect must not silently
      // unseal user traffic (Armin, 2026-12-20).
      await _engageKillSwitch(
          result.reason == 'cancelled' ? 'connect cancelled' : 'connect failed');
    }
  }

  /// Cancel an in-flight connect NOW: UI frees immediately, the
  /// native phase/retry loop is stopped, and state returns to
  /// disconnected without waiting out the engine budget. With
  /// [thenEngine], the tapped engine is selected and connected once
  /// cleanup settles (bounded), so switching mid-connect works.
  Future<void> cancelConnect({String? thenEngine}) async {
    if (!busy) return;
    final gen = ++_connectGen;
    _connectToken?.cancel();
    _connectToken = null;
    _connectTicker?.cancel();
    _log('connect cancelled by user engine=${lastAttemptEngine ?? engine}'
        '${thenEngine == null ? '' : ' switchTo=$thenEngine'}');
    final stopping = Future.wait([for (final a in adapters) a.stop()]);
    if (!mounted) return;
    setState(() {
      busy = false;
      connected = false;
      exitCountry = null;
      exitIp = null;
      connectedEngine = null;
      if (thenEngine != null) engine = migrateEngineSelection(thenEngine);
      status = t('اتصال لغو شد', 'Connection cancelled');
    });
    if (thenEngine == null) {
      // Seal first, then let engines finish stopping behind it.
      unawaited(() async {
        await _engageKillSwitch('connect cancelled');
        await stopping;
      }());
      return;
    }
    // Let the shared Psiphon service process finish dying before the
    // next engine binds it; bounded so the switch never hangs.
    try {
      await stopping.timeout(const Duration(seconds: 6));
    } catch (_) {
      // Cleanup overran; native bind-retry still guards the rebind.
    }
    if (!mounted || gen != _connectGen || busy || connected) return;
    await connect();
  }

  /// Engine tile tap: plain select when idle; mid-connect it cancels
  /// the current attempt cleanly and connects the tapped engine.
  void _selectEngine(String name) {
    if (busy) {
      if (name != engine) unawaited(cancelConnect(thenEngine: name));
      return;
    }
    setState(() => engine = migrateEngineSelection(name));
  }

  Future<void> disconnect() async {
    _stopTrafficSampling();
    setState(() => busy = true);
    // stop() is idempotent on every adapter; stopping all is safe.
    await Future.wait([for (final a in adapters) a.stop()]);
    if (!mounted) return;
    _stopTicker();
    _log('disconnected');
    await _engageKillSwitch('manual disconnect');
    if (!mounted) return;
    setState(() {
      busy = false;
      connected = false;
      exitCountry = null;
      exitIp = null;
      connectedEngine = null;
      status = t('قطع شد', 'Disconnected');
    });
  }

  void _onDiscTap() {
    // The disc is NEVER dead: while connecting it is the Cancel
    // button (device 2026-12-19 hang: busy disabled it for the
    // whole engine budget with no way out).
    if (busy) {
      unawaited(cancelConnect());
    } else if (connected) {
      disconnect();
    } else {
      connect();
    }
  }

  bool _countryPickerOpen = false;

  Future<void> _pickCountry() async {
    if (_countryPickerOpen || !mounted) return;
    _countryPickerOpen = true;
    var query = '';
    _log('country picker opened');
    final picked = await showModalBottomSheet<String>(
      context: context,
      useRootNavigator: true,
      isScrollControlled: true,
      backgroundColor: tk.solid,
      shape: const RoundedRectangleBorder(
          borderRadius: BorderRadius.vertical(top: Radius.circular(24))),
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setLocal) {
          bool match((String, String, String) c) =>
              query.isEmpty ||
              c.$1.toLowerCase().contains(query) ||
              c.$2.contains(query) ||
              c.$3.toLowerCase().contains(query);
          Widget row((String, String, String) c) => ListTile(
                shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(14),
                    side: BorderSide(
                        color: lock == c.$1
                            ? tk.accent.withValues(alpha: 0.65)
                            : Colors.transparent)),
                tileColor:
                    lock == c.$1 ? tk.accent.withValues(alpha: 0.12) : null,
                leading:
                    Text(_flag(c.$1), style: const TextStyle(fontSize: 22)),
                title: Text(widget.fa ? c.$2 : c.$3,
                    style: TextStyle(color: tk.text)),
                trailing: lock == c.$1
                    ? Icon(Icons.check_circle, color: tk.green)
                    : null,
                onTap: () => Navigator.pop(ctx, c.$1),
              );
          return SafeArea(
            child: SizedBox(
              height: MediaQuery.of(ctx).size.height * 0.78,
              child: Padding(
                padding: const EdgeInsets.fromLTRB(16, 14, 16, 8),
                child: Column(children: [
                  Text(t('انتخاب کشور', 'Choose country'),
                      style: TextStyle(
                          fontSize: 17,
                          fontWeight: FontWeight.w800,
                          color: tk.text)),
                  const SizedBox(height: 10),
                  TextField(
                    onChanged: (v) =>
                        setLocal(() => query = v.trim().toLowerCase()),
                    style: TextStyle(color: tk.text),
                    decoration: InputDecoration(
                      hintText: t('جست‌وجوی کشور', 'Search country'),
                      prefixIcon: const Icon(Icons.search),
                      border: OutlineInputBorder(
                          borderRadius: BorderRadius.circular(14)),
                    ),
                  ),
                  const SizedBox(height: 8),
                  Expanded(
                    child: ListView(children: [
                      ListTile(
                        leading: const Icon(Icons.auto_awesome),
                        title: Text(
                            t('خودکار (بدون قفل)', 'Automatic (no lock)'),
                            style: TextStyle(color: tk.text)),
                        trailing: lock == null
                            ? Icon(Icons.check_circle, color: tk.green)
                            : null,
                        onTap: () => Navigator.pop(ctx, ''),
                      ),
                      if (query.isEmpty) ...[
                        Padding(
                          padding: const EdgeInsets.symmetric(vertical: 6),
                          child: Text(t('پیشنهادی', 'Suggested'),
                              style: TextStyle(
                                  fontWeight: FontWeight.w700,
                                  color: tk.muted)),
                        ),
                        for (final c in _countries
                            .where((c) => _suggestedCountries.contains(c.$1)))
                          row(c),
                        Padding(
                          padding: const EdgeInsets.symmetric(vertical: 6),
                          child: Text(t('همه کشورها', 'All countries'),
                              style: TextStyle(
                                  fontWeight: FontWeight.w700,
                                  color: tk.muted)),
                        ),
                      ],
                      for (final c in _countries.where(match)) row(c),
                    ]),
                  ),
                ]),
              ),
            ),
          );
        },
      ),
    ).whenComplete(() => _countryPickerOpen = false);
    if (picked != null && mounted) {
      setState(() => lock = picked.isEmpty ? null : picked);
      _log('country lock selected: ${lock ?? 'auto'}');
      _snack(
          lock == null
              ? 'کشور: خودکار (بدون قفل)'
              : 'کشور انتخابی: ${_countryName(lock)}',
          lock == null
              ? 'Country: automatic (no lock)'
              : 'Selected country: ${_countryName(lock)}');
    }
  }

  String _countryName(String? code) {
    if (code == null || code.isEmpty) return '—';
    const faNames = {
      'US': 'آمریکا',
      'DE': 'آلمان',
      'NL': 'هلند',
      'GB': 'بریتانیا',
      'FR': 'فرانسه',
      'IR': 'ایران',
      'TR': 'ترکیه',
      'AE': 'امارات',
      'FI': 'فنلاند',
      'SE': 'سوئد',
      'CA': 'کانادا',
      'JP': 'ژاپن',
      'HK': 'هنگ‌کنگ',
    };
    const enNames = {
      'US': 'United States',
      'DE': 'Germany',
      'NL': 'Netherlands',
      'GB': 'United Kingdom',
      'FR': 'France',
      'IR': 'Iran',
      'TR': 'Turkey',
      'AE': 'UAE',
      'FI': 'Finland',
      'SE': 'Sweden',
      'CA': 'Canada',
      'JP': 'Japan',
    };
    final name = (widget.fa ? faNames : enNames)[code.toUpperCase()];
    return name == null ? code : '$name ($code)';
  }

  // ------------------------------------------------------------- build

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: tk.bg,
      body: Stack(
        children: [
          Positioned.fill(child: _background()),
          SafeArea(
            child: Center(
              child: ConstrainedBox(
                constraints: const BoxConstraints(maxWidth: 980),
                child: Column(
                  children: [
                    Padding(
                      padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
                      child: _header(),
                    ),
                    Expanded(
                      child: AnimatedSwitcher(
                        duration: const Duration(milliseconds: 320),
                        switchInCurve: Curves.easeOutCubic,
                        transitionBuilder: (child, anim) => FadeTransition(
                          opacity: anim,
                          child: SlideTransition(
                            position: Tween<Offset>(
                                    begin: const Offset(0, 0.02),
                                    end: Offset.zero)
                                .animate(anim),
                            child: child,
                          ),
                        ),
                        child: KeyedSubtree(
                          key: ValueKey(tab),
                          child: switch (tab) {
                            0 => _connectTab(),
                            1 => _activityTab(),
                            2 => _settingsTab(),
                            _ => _changelogTab(),
                          },
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ),
          PositionedDirectional(
            start: 18,
            end: 18,
            bottom: 16,
            child: SafeArea(
                top: false,
                minimum: const EdgeInsets.only(bottom: 8),
                child: Center(child: _navBar())),
          ),
        ],
      ),
    );
  }

  Widget _background() {
    return AnimatedBuilder(
      animation: _breathe,
      builder: (context, _) {
        final v = 0.65 + 0.35 * _breathe.value;
        return DecoratedBox(
          decoration: BoxDecoration(
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [tk.bg, tk.bgMid, tk.bg2],
              stops: const [0, 0.6, 1],
            ),
          ),
          child: Stack(children: [
            PositionedDirectional(
              top: -60,
              end: -40,
              child: _glow(340, tk.accent.withValues(alpha: (tk.dark ? 0.20 : 0.14) * v)),
            ),
            PositionedDirectional(
              bottom: -70,
              start: -50,
              child: _glow(300, tk.cyan.withValues(alpha: 0.12 * v)),
            ),
          ]),
        );
      },
    );
  }

  Widget _glow(double size, Color color) => Container(
        width: size,
        height: size,
        decoration: BoxDecoration(
          shape: BoxShape.circle,
          gradient: RadialGradient(colors: [color, color.withValues(alpha: 0)]),
        ),
      );

  Widget _header() {
    // Approved preview header (3.0.26): logo + TipsTopNetwork +
    // orange->rose TipFree pill in ONE row, never truncated; the
    // language/theme round buttons and version stay, compact and
    // at the same premium level on the row below.
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Row(
          children: [
            const CustomPaint(
                size: Size(44, 44), painter: DoublePeakPainter()),
            const SizedBox(width: 10),
            Expanded(
              child: FittedBox(
                fit: BoxFit.scaleDown,
                alignment: AlignmentDirectional.centerStart,
                child: Directionality(
                  textDirection: TextDirection.ltr,
                  child: RichText(
                    key: const ValueKey('brand-header'),
                    maxLines: 1,
                    text: TextSpan(
                      style: TextStyle(
                          fontSize: 19,
                          fontWeight: FontWeight.w900,
                          letterSpacing: 0.2,
                          color: tk.text,
                          fontFamily: 'Rubik'),
                      children: [
                        const TextSpan(text: 'TipsTop'),
                        TextSpan(
                          text: 'Network',
                          style: TextStyle(color: tk.accent, shadows: [
                            Shadow(
                                color: tk.accent.withValues(alpha: 0.75),
                                blurRadius: 18),
                          ]),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
            const SizedBox(width: 10),
            Container(
              key: const ValueKey('brand-subheader'),
              padding:
                  const EdgeInsets.symmetric(horizontal: 12, vertical: 5),
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(999),
                gradient: const LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [Color(0xFFFB923C), Color(0xFFF43F5E)],
                ),
                boxShadow: [
                  BoxShadow(
                    color: const Color(0xFFF43F5E).withValues(alpha: 0.35),
                    blurRadius: 18,
                    offset: const Offset(0, 8),
                  ),
                ],
              ),
              child: const Directionality(
                textDirection: TextDirection.ltr,
                child: Text('TipFree',
                    style: TextStyle(
                        fontSize: 12,
                        fontWeight: FontWeight.w800,
                        color: Colors.white,
                        fontFamily: 'Rubik')),
              ),
            ),
          ],
        ),
        const SizedBox(height: 6),
        Row(
          children: [
            Directionality(
              textDirection: TextDirection.ltr,
              child: Text('v$currentVersion',
                  style: TextStyle(
                      fontFamily: 'monospace',
                      fontSize: 11,
                      color: tk.muted)),
            ),
            const Spacer(),
            _circleLabel(widget.fa ? 'EN' : 'فا', widget.onToggleLang),
            const SizedBox(width: 8),
            _circleIcon(
                tk.dark ? Icons.light_mode : Icons.dark_mode,
                () => widget.onThemeModeChanged(
                    tk.dark ? ShellThemeMode.light : ShellThemeMode.dark)),
          ],
        ),
      ],
    );
  }

  BoxDecoration get _roundDeco => BoxDecoration(
        shape: BoxShape.circle,
        gradient: const LinearGradient(
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
            colors: [Color(0xFF2FA5F8), Color(0xFF1773C9)]),
        border: Border.all(color: tk.amber.withValues(alpha: 0.55)),
        boxShadow: [
          BoxShadow(
              color: tk.accent.withValues(alpha: 0.75),
              blurRadius: 24,
              spreadRadius: -9,
              offset: const Offset(0, 12)),
        ],
      );

  Widget _circleLabel(String label, VoidCallback onTap) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: onTap,
        customBorder: const CircleBorder(),
        child: Container(
          width: 38,
          height: 38,
          alignment: Alignment.center,
          decoration: _roundDeco,
          child: Text(label,
              style: const TextStyle(
                  fontSize: 13.5,
                  fontWeight: FontWeight.w700,
                  color: Colors.white)),
        ),
      ),
    );
  }

  Widget _circleIcon(IconData icon, VoidCallback onTap) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: onTap,
        customBorder: const CircleBorder(),
        child: Container(
          width: 38,
          height: 38,
          alignment: Alignment.center,
          decoration: _roundDeco,
          child: Icon(icon, size: 21, color: Colors.white),
        ),
      ),
    );
  }

  // ---------------------------------------------------------- connect tab

  Widget _connectTab() {
    return LayoutBuilder(
      builder: (context, c) {
        final wide = c.maxWidth >= 760;
        return ListView(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 104),
          children: [
            Center(
              child: ConstrainedBox(
                constraints: BoxConstraints(maxWidth: wide ? 560 : 460),
                child: Column(
                  children: [
                    if (pendingUpdate != null) _updateBanner(),
                    _connectMain(),
                  ],
                ),
              ),
            ),
          ],
        );
      },
    );
  }

  /// Persistent update banner at the very top of home: shown whenever
  /// a newer Drive build is known, so dismissing the update dialog
  /// never loses it (Armin, 3.0.9). Since 3.0.10 it also carries the
  /// live download progress bar + percent + phase and, on failure,
  /// the clear reason with a retry button — Armin reported the
  /// download looked like it never started because progress only
  /// existed inside Settings.
  Widget _updateBanner() {
    final info = pendingUpdate;
    if (info == null) return const SizedBox.shrink();
    final downloading = updateProgress != null;
    return Container(
      key: const ValueKey('update-banner'),
      width: double.infinity,
      margin: const EdgeInsets.only(bottom: 12),
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
      decoration:
          _cardDeco(updateError != null ? tk.red : tk.green, radius: 24),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(children: [
            Icon(Icons.system_update_alt,
                size: 22, color: updateError != null ? tk.red : tk.green),
            const SizedBox(width: 10),
            Expanded(
              child: Text(
                downloading
                    ? _updateProgressText
                    : updateError ??
                        t('نسخه تازه ${info.version} آماده است',
                            'Version ${info.version} is ready'),
                key: const ValueKey('update-banner-status'),
                style: TextStyle(
                    fontSize: 14, fontWeight: FontWeight.w800, color: tk.text),
              ),
            ),
            const SizedBox(width: 8),
            FilledButton(
              key: const ValueKey('update-banner-action'),
              onPressed: updateBusy ? null : _downloadPendingUpdate,
              child: Text(downloading
                  ? '$_updatePercent٪'
                  : updateBusy
                      ? t('در حال انجام…', 'Working…')
                      : updateError != null
                          ? t('تلاش دوباره', 'Retry')
                          : t('آپدیت کن', 'Update')),
            ),
          ]),
          if (downloading) ...[
            const SizedBox(height: 10),
            LinearProgressIndicator(
              key: const ValueKey('update-banner-progress'),
              value: updateProgress,
              minHeight: 8,
              borderRadius: BorderRadius.circular(999),
              color: tk.green,
            ),
            const SizedBox(height: 6),
            Text(
              _updateProgressText,
              key: const ValueKey('update-banner-progress-text'),
              style: TextStyle(
                  fontSize: 12.5, fontWeight: FontWeight.w700, color: tk.muted),
            ),
          ],
        ],
      ),
    );
  }

  // State halo law (Armin, 2026-12-20): disconnected = clean calm red
  // halo, connecting = spinning amber, connected = luminous green
  // halo with a slow pulse; visible in light and dark alike.
  Color get _haloColor => connected ? tk.green : (busy ? tk.amber : tk.red);
  Color get _stateColor => _haloColor;

  Widget _connectMain() {
    // Approved preview home (3.0.26): disc card (with the 5-stage
    // checklist while connecting), engine grid card, country-lock
    // chips card, connection-magic card, then real location/traffic
    // and the activity log card once connected.
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _glassCard(
          key: const ValueKey('disc-card'),
          glow: tk.accent,
          padding: const EdgeInsets.fromLTRB(16, 18, 16, 16),
          child: Column(
            children: [
              Center(
                  child: KeyedSubtree(
                      key: const ValueKey('power-disc'),
                      child: _powerDisc(172))),
              if (busy || steps.isNotEmpty) ...[
                const SizedBox(height: 14),
                _connectChecklist(),
              ],
              if (connected || paused) ...[
                const SizedBox(height: 10),
                Text(
                  '${connectedEngine ?? engine} · $_elapsedText',
                  textAlign: TextAlign.center,
                  style: TextStyle(
                      fontSize: 12.5,
                      fontWeight: FontWeight.w700,
                      color: tk.muted),
                ),
                const SizedBox(height: 8),
                Wrap(spacing: 8, alignment: WrapAlignment.center, children: [
                  if (!paused)
                    FilledButton.tonalIcon(
                      key: const ValueKey('pause-vpn'),
                      onPressed: _pauseDialog,
                      icon: const Icon(Icons.pause_circle_outline, size: 18),
                      label: Text(t('مکث', 'Pause')),
                    )
                  else
                    FilledButton.icon(
                      key: const ValueKey('resume-vpn'),
                      onPressed: _resumeVpn,
                      icon: const Icon(Icons.play_circle_outline, size: 18),
                      label: Text(t(
                          'ادامه (${pauseRemaining(pauseDeadlineMs, DateTime.now()).inMinutes + 1} دقیقه مانده)',
                          'Resume (${pauseRemaining(pauseDeadlineMs, DateTime.now()).inMinutes + 1} min left)')),
                    ),
                  FilledButton.tonalIcon(
                    key: const ValueKey('speed-test'),
                    onPressed: speedTesting ? null : _runSpeedTest,
                    icon: const Icon(Icons.speed, size: 18),
                    label: Text(speedTesting
                        ? t('در حال تست سرعت…', 'Testing speed…')
                        : t('تست سرعت مسیر', 'Route speed test')),
                  ),
                ]),
                if (speedResult.isNotEmpty) ...[
                  const SizedBox(height: 6),
                  Text(speedResult,
                      key: const ValueKey('speed-result'),
                      textAlign: TextAlign.center,
                      style: TextStyle(
                          fontSize: 12.5,
                          fontWeight: FontWeight.w700,
                          color: tk.accent)),
                ],
              ],
              if (status.isNotEmpty && !connected && !busy) ...[
                const SizedBox(height: 10),
                Text(status,
                    textAlign: TextAlign.center,
                    style: TextStyle(fontSize: 12, color: tk.red)),
              ],
            ],
          ),
        ),
        const SizedBox(height: 16),
        _enginesCard(),
        const SizedBox(height: 16),
        _countryLockCard(),
        const SizedBox(height: 16),
        _magicCard(),
        _locationCard(),
        _trafficRow(),
        if (connected || paused) ...[
          const SizedBox(height: 16),
          _homeLogCard(),
        ],
      ],
    );
  }

  /// Disc subtitle: engine + lock/exit + ping, real values only.
  String get _discSubtitle {
    if (connected || paused) {
      final exit = exitCountry ?? lock ?? '—';
      final ping = lastPingMs == null ? '—' : '$lastPingMs ms';
      return widget.fa
          ? '${connectedEngine ?? engine} · خروجی $exit · $ping'
          : '${connectedEngine ?? engine} · $exit exit · $ping';
    }
    if (busy) {
      final detail = steps.isEmpty ? '' : _cleanDetail(steps.last);
      return '${connectedEngine ?? engine} · '
          '${detail.isEmpty ? t('اسکن گسترده', 'wide scan') : detail}';
    }
    return '$engine · ${lock == null ? t('بدون قفل', 'no lock') : t('قفل $lock', 'lock $lock')}';
  }

  String get _discTitle => paused
      ? t('مکث', 'Paused')
      : connected
          ? t('متصل', 'Connected')
          : busy
              ? t('در حال اتصال…', 'Connecting…')
              : t('وصل شو', 'Connect');

  Widget _powerDisc(double size) {
    // Fixed blue preview disc in every state (3.0.26): radial
    // #7DD3FC -> #2563EB -> #1E3A8A, status + subtitle inside, and
    // only the halo changes colour: calm red disconnected, spinning
    // amber connecting, soft green pulse connected. No halo labels.
    return SizedBox(
      width: size,
      height: size,
      child: AnimatedBuilder(
        animation: Listenable.merge([_pulse, _orbit, _breathe]),
        builder: (context, _) {
          return Stack(
            alignment: Alignment.center,
            clipBehavior: Clip.none,
            children: [
              Transform.scale(
                scale: connected ? 1 + 0.04 * _breathe.value : 1.0,
                child: Container(
                  key: const ValueKey('state-halo'),
                  width: size + 20,
                  height: size + 20,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    border: Border.all(
                        color: _haloColor.withValues(alpha: 0.32), width: 10),
                    boxShadow: [
                      BoxShadow(
                        color: _haloColor.withValues(alpha: 0.45),
                        blurRadius: 42,
                        spreadRadius: 2,
                      ),
                    ],
                  ),
                ),
              ),
              if (busy)
                CustomPaint(
                  size: Size(size * 1.18, size * 1.18),
                  painter: _HaloPainter(_orbit.value, tk.amber, tk.cyan, 1.0),
                ),
              if (connected)
                for (final phase in [0.0, 0.5])
                  _pulseRing(size, (_pulse.value + phase) % 1.0),
              CustomPaint(
                size: Size(size * 1.06, size * 1.06),
                painter: _OrbitPainter(_orbit.value, _haloColor),
              ),
              Transform.scale(
                scale: 1 + 0.02 * _breathe.value,
                child: Material(
                  color: Colors.transparent,
                  child: InkWell(
                    onTap: _onDiscTap,
                    customBorder: const CircleBorder(),
                    child: Container(
                      width: size,
                      height: size,
                      decoration: BoxDecoration(
                        shape: BoxShape.circle,
                        gradient: const RadialGradient(
                          center: Alignment(-0.36, -0.48),
                          radius: 1.15,
                          colors: [
                            Color(0xFF7DD3FC),
                            Color(0xFF2563EB),
                            Color(0xFF1E3A8A),
                          ],
                          stops: [0, 0.55, 1],
                        ),
                        boxShadow: [
                          BoxShadow(
                              color: const Color(0xFF2563EB)
                                  .withValues(alpha: 0.45),
                              blurRadius: 44,
                              offset: const Offset(0, 24)),
                          const BoxShadow(
                              color: Color(0x59000000),
                              blurRadius: 26,
                              offset: Offset(0, 14)),
                        ],
                      ),
                      child: ClipOval(
                        child: Stack(
                          alignment: Alignment.center,
                          children: [
                            Positioned(
                              top: size * 0.07,
                              left: size * 0.12,
                              right: size * 0.12,
                              height: size * 0.30,
                              child: DecoratedBox(
                                decoration: BoxDecoration(
                                  borderRadius: BorderRadius.circular(999),
                                  gradient: LinearGradient(
                                    begin: Alignment.topCenter,
                                    end: Alignment.bottomCenter,
                                    colors: [
                                      Colors.white.withValues(alpha: 0.55),
                                      Colors.white.withValues(alpha: 0),
                                    ],
                                  ),
                                ),
                              ),
                            ),
                            Positioned.fill(
                              child: CustomPaint(
                                key: const ValueKey('disc-sheen'),
                                painter:
                                    _DiscSheenPainter(_breathe.value, tk.dark),
                              ),
                            ),
                            Padding(
                              padding:
                                  const EdgeInsets.symmetric(horizontal: 14),
                              child: Column(
                                mainAxisAlignment: MainAxisAlignment.center,
                                children: [
                                  Text(
                                    _discTitle,
                                    textAlign: TextAlign.center,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: const TextStyle(
                                        fontSize: 19,
                                        fontWeight: FontWeight.w900,
                                        color: Colors.white),
                                  ),
                                  const SizedBox(height: 3),
                                  Text(
                                    _discSubtitle,
                                    textAlign: TextAlign.center,
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                        fontSize: 12,
                                        fontWeight: FontWeight.w600,
                                        color: Colors.white
                                            .withValues(alpha: 0.90)),
                                  ),
                                ],
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ),
              ),
            ],
          );
        },
      ),
    );
  }

  Widget _pulseRing(double size, double v) {
    final s = size * (0.88 + 0.24 * v);
    return Container(
      width: s,
      height: s,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        border: Border.all(
            color: _stateColor.withValues(alpha: 0.5 * (1 - v)), width: 2),
      ),
    );
  }

  BoxDecoration _cardDeco(Color glow, {double radius = 24}) => BoxDecoration(
        borderRadius: BorderRadius.circular(radius),
        gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [tk.surface, tk.surface]),
        border: Border.all(color: tk.border),
        boxShadow: tk.cardShadow(glow),
      );

  /// Preview glass card: translucent surface, real backdrop blur,
  /// layered shadow, radius 24.
  Widget _glassCard({
    Key? key,
    required Widget child,
    Color? glow,
    double radius = 24,
    EdgeInsetsGeometry padding = const EdgeInsets.all(16),
    EdgeInsetsGeometry? margin,
  }) {
    return Container(
      key: key,
      margin: margin,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(radius),
        boxShadow: tk.cardShadow(glow ?? tk.accent),
      ),
      child: ClipRRect(
        borderRadius: BorderRadius.circular(radius),
        child: BackdropFilter(
          filter: ui.ImageFilter.blur(sigmaX: 10, sigmaY: 10),
          child: Container(
            padding: padding,
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(radius),
              color: tk.surface,
              border: Border.all(color: tk.border),
            ),
            // Transparent Material so ListTiles inside the glass
            // card paint ink on it, not under the decoration.
            child: Material(color: Colors.transparent, child: child),
          ),
        ),
      ),
    );
  }

  /// Preview gradient pill button (blue->violet, or orange->pink).
  Widget _gradPill(
    String label, {
    Key? key,
    VoidCallback? onTap,
    bool alt = false,
    IconData? icon,
    double? height,
    bool expand = false,
  }) {
    final pill = Material(
      color: Colors.transparent,
      child: InkWell(
        key: key,
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        child: Container(
          height: height,
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 9),
          alignment: Alignment.center,
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(999),
            gradient: LinearGradient(
              begin: Alignment.topLeft,
              end: Alignment.bottomRight,
              colors: alt
                  ? const [Color(0xFFF97316), Color(0xFFEC4899)]
                  : const [Color(0xFF2563EB), Color(0xFF7C3AED)],
            ),
            boxShadow: [
              BoxShadow(
                color: (alt ? const Color(0xFFF97316) : const Color(0xFF2563EB))
                    .withValues(alpha: onTap == null ? 0.15 : 0.40),
                blurRadius: 24,
                offset: const Offset(0, 12),
              ),
            ],
          ),
          child: Row(
            mainAxisSize: expand ? MainAxisSize.max : MainAxisSize.min,
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              if (icon != null) ...[
                Icon(icon, size: 18, color: Colors.white),
                const SizedBox(width: 7),
              ],
              Flexible(
                child: Text(label,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(
                        fontSize: 13,
                        fontWeight: FontWeight.w800,
                        color: Colors.white)),
              ),
            ],
          ),
        ),
      ),
    );
    return expand ? SizedBox(width: double.infinity, child: pill) : pill;
  }

  /// Preview card title (h3).
  Widget _cardTitle(String title) => Padding(
        padding: const EdgeInsets.only(bottom: 10),
        child: Text(title,
            style: TextStyle(
                fontSize: 16, fontWeight: FontWeight.w800, color: tk.text)),
      );

  /// Preview settings row: bold title + small subtitle + trailing.
  Widget _previewRow({
    required String title,
    String? subtitle,
    Widget? trailing,
    bool last = false,
  }) {
    return Container(
      padding: const EdgeInsets.symmetric(vertical: 11),
      decoration: BoxDecoration(
        border: last
            ? null
            : Border(
                bottom: BorderSide(
                    color: const Color(0xFF808CB4).withValues(alpha: 0.18))),
      ),
      child: Row(
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(title,
                    style: TextStyle(
                        fontSize: 14,
                        fontWeight: FontWeight.w700,
                        color: tk.text)),
                if (subtitle != null && subtitle.isNotEmpty) ...[
                  const SizedBox(height: 2),
                  Text(subtitle,
                      style: TextStyle(fontSize: 11.5, color: tk.muted)),
                ],
              ],
            ),
          ),
          if (trailing != null) ...[
            const SizedBox(width: 10),
            trailing,
          ],
        ],
      ),
    );
  }

  /// Preview selectable chip (country lock / language / theme).
  Widget _previewChip(String label,
      {Key? key, required bool selected, required VoidCallback onTap}) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        key: key,
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(999),
            gradient: selected
                ? const LinearGradient(
                    begin: Alignment.topLeft,
                    end: Alignment.bottomRight,
                    colors: [Color(0xFF2563EB), Color(0xFF7C3AED)],
                  )
                : null,
            color: selected
                ? null
                : const Color(0xFF2563EB).withValues(alpha: 0.14),
            boxShadow: selected
                ? [
                    BoxShadow(
                        color: const Color(0xFF2563EB).withValues(alpha: 0.35),
                        blurRadius: 16,
                        offset: const Offset(0, 8)),
                  ]
                : null,
          ),
          child: Text(label,
              style: TextStyle(
                  fontSize: 12,
                  fontWeight: FontWeight.w700,
                  color: selected
                      ? Colors.white
                      : (tk.dark
                          ? const Color(0xFF93C5FD)
                          : const Color(0xFF2563EB)))),
        ),
      ),
    );
  }

  String _flag(String? code) {
    if (code == null || code.length != 2) return '';
    final up = code.toUpperCase();
    return String.fromCharCodes(up.codeUnits.map((c) => 0x1F1E6 + c - 0x41));
  }

  /// Preview engines card: 2-column grid, all 8 engines, full
  /// name + subtitle, orange outline on the selected tile.
  Widget _enginesCard() {
    return _glassCard(
      key: const ValueKey('engines-card'),
      glow: tk.accent,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          _cardTitle(t('موتورها', 'Engines')),
          GridView.builder(
            key: const ValueKey('engine-grid'),
            shrinkWrap: true,
            physics: const NeverScrollableScrollPhysics(),
            itemCount: engines.length,
            gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
              crossAxisCount: 2,
              crossAxisSpacing: 10,
              mainAxisSpacing: 10,
              mainAxisExtent: 108,
            ),
            itemBuilder: (context, i) {
              final name = engines[i];
              final meta = _railMeta[name]!;
              final sub = _engineSubtitle[name]!;
              final sel = engine == name;
              return Material(
                color: Colors.transparent,
                child: InkWell(
                  key: ValueKey('engine-tile-$name'),
                  onTap: () => _selectEngine(name),
                  borderRadius: BorderRadius.circular(18),
                  child: Container(
                    padding: const EdgeInsets.all(12),
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(18),
                      color: tk.dark
                          ? Colors.white.withValues(alpha: 0.07)
                          : Colors.white.withValues(alpha: 0.85),
                      border: Border.all(
                        color: sel
                            ? const Color(0xFFF97316)
                            : Colors.transparent,
                        width: 2,
                      ),
                      boxShadow: tk.cardShadow(meta.$3),
                    ),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Container(
                          width: 26,
                          height: 26,
                          alignment: Alignment.center,
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(9),
                            gradient: LinearGradient(
                              begin: Alignment.topLeft,
                              end: Alignment.bottomRight,
                              colors: [meta.$3, meta.$4],
                            ),
                            boxShadow: [
                              BoxShadow(
                                  color: meta.$4.withValues(alpha: 0.45),
                                  blurRadius: 14,
                                  offset: const Offset(0, 6)),
                            ],
                          ),
                          child: Icon(meta.$2, size: 15, color: Colors.white),
                        ),
                        const SizedBox(height: 6),
                        Text(name,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                                fontSize: 14,
                                fontWeight: FontWeight.w800,
                                color: tk.text)),
                        Text(widget.fa ? sub.$1 : sub.$2,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style:
                                TextStyle(fontSize: 11, color: tk.muted)),
                      ],
                    ),
                  ),
                ),
              );
            },
          ),
        ],
      ),
    );
  }

  /// Preview connection-magic card on home: real probe result and
  /// «اتصال با پیشنهاد» (the same probe the wizard dialog uses).
  Widget _magicCard() {
    final rec = wizardRec;
    return _glassCard(
      key: const ValueKey('magic-card'),
      glow: const Color(0xFFF97316),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          _cardTitle(t('جادوی اتصال', 'Connection magic')),
          if (wizardProbing) ...[
            const LinearProgressIndicator(),
            const SizedBox(height: 8),
          ],
          Text(
            wizardProbeText.isEmpty
                ? t('پروب واقعی DNS و trace و HTTPS روی همین شبکه انجام می‌شود و بر اساس نتیجه‌اش پیشنهاد می‌دهد؛ جواب ثابت ندارد.',
                    'Runs a real DNS, trace and HTTPS probe on this network and recommends from the measured result — never a fixed answer.')
                : '\u2068$wizardProbeText\u2069',
            style: TextStyle(fontSize: 13.5, height: 1.8, color: tk.text),
          ),
          if (rec != null) ...[
            const SizedBox(height: 6),
            Text(
              rec.suggestedLock == null
                  ? t('پیشنهاد: Auto بدون قفل', 'Suggestion: Auto, no lock')
                  : t('پیشنهاد: Auto با قفل ${rec.suggestedLock}',
                      'Suggestion: Auto with ${rec.suggestedLock} lock'),
              key: const ValueKey('magic-suggestion'),
              style: TextStyle(
                  fontSize: 13.5,
                  fontWeight: FontWeight.w800,
                  color: tk.text),
            ),
          ],
          const SizedBox(height: 10),
          Wrap(spacing: 8, runSpacing: 8, children: [
            if (rec == null)
              _gradPill(
                wizardProbing
                    ? t('در حال پروب…', 'Probing…')
                    : t('بررسی و پیشنهاد', 'Probe & suggest'),
                key: const ValueKey('magic-probe'),
                alt: true,
                icon: Icons.auto_fix_high_rounded,
                onTap: wizardProbing ? null : _runWizardProbe,
              )
            else ...[
              _gradPill(
                t('اتصال با پیشنهاد', 'Connect with suggestion'),
                key: const ValueKey('magic-connect'),
                alt: true,
                icon: Icons.auto_fix_high_rounded,
                onTap: (busy || connected || !rec.canConnect)
                    ? null
                    : () {
                        setState(() {
                          engine = 'Auto';
                          lock = rec.suggestedLock;
                        });
                        connect();
                      },
              ),
              _gradPill(
                wizardProbing
                    ? t('در حال پروب…', 'Probing…')
                    : t('پروب دوباره', 'Probe again'),
                key: const ValueKey('magic-probe'),
                onTap: wizardProbing ? null : _runWizardProbe,
              ),
            ],
          ]),
        ],
      ),
    );
  }

  /// Preview activity-log card on home (connected state), with
  /// gradient Copy/Save pills; the Activity tab stays as before.
  Widget _homeLogCard() {
    final lines = logLines.length > 14
        ? logLines.sublist(logLines.length - 14)
        : logLines;
    return _glassCard(
      key: const ValueKey('home-log-card'),
      glow: tk.cyan,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          _cardTitle(t('لاگ فعالیت', 'Activity log')),
          Directionality(
            textDirection: TextDirection.ltr,
            child: SelectableText(
              lines.isEmpty
                  ? '—'
                  : lines.map((l) => l.replaceFirst(
                      RegExp(r'^\[[^\]]+\] '), '')).join('\n'),
              style: TextStyle(
                  fontFamily: 'monospace',
                  fontSize: 11,
                  height: 1.75,
                  color: tk.text),
            ),
          ),
          const SizedBox(height: 10),
          Wrap(spacing: 8, runSpacing: 8, children: [
            _gradPill(t('کپی لاگ', 'Copy log'),
                key: const ValueKey('home-log-copy'),
                icon: Icons.copy,
                onTap: logLines.isEmpty ? null : _copyLog),
            _gradPill(t('ذخیره لاگ', 'Save log'),
                key: const ValueKey('home-log-save'),
                alt: true,
                icon: Icons.save_alt_outlined,
                onTap: logLines.isEmpty ? null : _shareLog),
          ]),
        ],
      ),
    );
  }

  Widget _locationCard() {
    return Padding(
      padding: const EdgeInsets.only(top: 16),
      child: _myLocationCard(),
    );
  }

  Widget _infoCardShell(
      {required Widget child,
      VoidCallback? onTap,
      required Color glow,
      Key? key,
      String? semanticsLabel}) {
    final box = Container(
      padding: const EdgeInsets.all(14),
      decoration: _cardDeco(glow),
      child: child,
    );
    if (onTap == null) return box;
    return Semantics(
      button: true,
      label: semanticsLabel,
      child: Material(
        color: Colors.transparent,
        child: InkWell(
          key: key,
          onTap: onTap,
          borderRadius: BorderRadius.circular(24),
          child: box,
        ),
      ),
    );
  }

  Widget _iconWell(IconData icon, Color color, {String? flag}) {
    return Container(
      width: 38,
      height: 38,
      alignment: Alignment.center,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        color: color.withValues(alpha: 0.14),
        border: Border.all(color: color.withValues(alpha: 0.35)),
      ),
      child: flag != null && flag.isNotEmpty
          ? Text(flag, style: const TextStyle(fontSize: 19))
          : Icon(icon, size: 19, color: color),
    );
  }

  Widget _chip(String label, Color color) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 3),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.14),
        border: Border.all(color: color.withValues(alpha: 0.40)),
        borderRadius: BorderRadius.circular(999),
      ),
      child: Text(label,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
          style: TextStyle(
              fontSize: 11, fontWeight: FontWeight.w700, color: color)),
    );
  }

  Widget _myLocationCard() {
    return _infoCardShell(
      key: const ValueKey('my-location-card'),
      semanticsLabel: t('انتخاب کشور از کارت لوکیشن من',
          'Choose country from my location card'),
      onTap: _pickCountry,
      glow: tk.accent,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(children: [
            _iconWell(Icons.public, tk.accent,
                flag: connected ? _flag(exitCountry) : null),
            const SizedBox(width: 9),
            Expanded(
              child: Text(t('لوکیشن من', 'My location'),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                      fontSize: 14,
                      fontWeight: FontWeight.w800,
                      color: tk.text)),
            ),
            Flexible(
              child: FittedBox(
                fit: BoxFit.scaleDown,
                child: _chip(
                    connected ? (exitCountry ?? '—') : (lock ?? 'AUTO'),
                    tk.accent),
              ),
            ),
          ]),
          const SizedBox(height: 10),
          Text(
            connected
                ? _countryName(exitCountry)
                : t('وصل نیست', 'Not connected'),
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(fontSize: 13, color: tk.muted),
          ),
          const SizedBox(height: 6),
          Row(children: [
            Expanded(
              child: Directionality(
                textDirection: TextDirection.ltr,
                child: Text(
                  connected && exitIp != null ? exitIp! : '—',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                      fontFamily: 'monospace', fontSize: 12, color: tk.accent),
                ),
              ),
            ),
            Directionality(
              textDirection: TextDirection.ltr,
              child: Text(
                lastPingMs == null ? '—' : '$lastPingMs ms',
                style: TextStyle(
                  fontFamily: 'monospace',
                  fontSize: 17,
                  fontWeight: FontWeight.w700,
                  color: tk.green,
                  shadows: [
                    Shadow(
                        color: tk.green.withValues(alpha: 0.6), blurRadius: 14)
                  ],
                ),
              ),
            ),
          ]),
          if (pingHistory.length >= 2) ...[
            const SizedBox(height: 6),
            SizedBox(
              height: 24,
              width: double.infinity,
              child: CustomPaint(painter: _SparkPainter(pingHistory, tk.green)),
            ),
          ],
        ],
      ),
    );
  }

  /// Preview country-lock card: inline chips (no lock / DE / US /
  /// NL / FR) plus the full country bottom sheet, preserved.
  Widget _countryLockCard() {
    final chips = <(String?, String)>[
      (null, t('بدون قفل', 'No lock')),
      ('DE', t('DE آلمان', 'DE Germany')),
      ('US', t('US آمریکا', 'US United States')),
      ('NL', t('NL هلند', 'NL Netherlands')),
      ('FR', t('FR فرانسه', 'FR France')),
      // JP/HK (Armin, 2026-12-21): JP is deliverable by TIP PoW
      // (Psiphon egress JP) and Tor; HK has no Psiphon egress
      // region, so under an HK lock PoW is honestly skipped and
      // Tor (ExitNodes {hk} + exit proof) carries it.
      ('JP', t('JP ژاپن', 'JP Japan')),
      ('HK', t('HK هنگ‌کنگ', 'HK Hong Kong')),
    ];
    return _glassCard(
      key: const ValueKey('country-lock-card'),
      glow: tk.cyan,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          _cardTitle(t('قفل کشور', 'Country lock')),
          Wrap(
            spacing: 6,
            runSpacing: 6,
            children: [
              for (final (code, label) in chips)
                _previewChip(
                  label,
                  key: ValueKey('lock-chip-${code ?? 'none'}'),
                  selected: lock == code,
                  onTap: () {
                    setState(() => lock = code);
                    _log('country lock selected: ${code ?? 'auto'}');
                  },
                ),
            ],
          ),
          const SizedBox(height: 10),
          Row(
            children: [
              Expanded(
                child: Text(
                  lock == null
                      ? t('خودکار (بدون قفل)', 'Automatic (no lock)')
                      : _countryName(lock),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                      fontSize: 13,
                      fontWeight: FontWeight.w600,
                      color: tk.muted),
                ),
              ),
              _gradPill(t('بیشتر', 'More'),
                  key: const ValueKey('country-all-button'),
                  icon: Icons.public,
                  onTap: _pickCountry),
            ],
          ),
        ],
      ),
    );
  }

  Widget _trafficRow() {
    // Real UID counter deltas sampled every second while connected
    // (see _startTrafficSampling); «—» until the first real sample.
    return Column(children: [
      Row(
        children: [
          Expanded(
              child: _trafficCard(Icons.arrow_downward, tk.cyan,
                  t('دریافت', 'Download'), downRate)),
          const SizedBox(width: 10),
          Expanded(
              child: _trafficCard(Icons.arrow_upward, tk.amber,
                  t('ارسال', 'Upload'), upRate)),
        ],
      ),
      if (downSamples.length > 1) _liveGraph(),
    ]);
  }

  /// Live traffic graph (گراف زنده): download + upload series from
  /// the same real samples as the rate cards.
  Widget _liveGraph() {
    return Container(
      key: const ValueKey('live-graph'),
      margin: const EdgeInsets.only(top: 10),
      padding: const EdgeInsets.fromLTRB(14, 10, 14, 8),
      decoration: _cardDeco(tk.cyan, radius: 24),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Text(t('گراف زنده ترافیک', 'Live traffic graph'),
            style: TextStyle(fontSize: 11.5, color: tk.muted)),
        const SizedBox(height: 6),
        SizedBox(
          height: 64,
          width: double.infinity,
          child: CustomPaint(
            painter: _TrafficGraphPainter(
              down: graphPoints(downSamples),
              up: graphPoints(upSamples),
              downColor: tk.cyan,
              upColor: tk.amber,
            ),
          ),
        ),
        Row(children: [
          Icon(Icons.arrow_downward, size: 12, color: tk.cyan),
          Text(' ${formatRate(downRate)}  ',
              style: TextStyle(fontSize: 11, color: tk.muted)),
          Icon(Icons.arrow_upward, size: 12, color: tk.amber),
          Text(' ${formatRate(upRate)}',
              style: TextStyle(fontSize: 11, color: tk.muted)),
        ]),
      ]),
    );
  }

  Widget _trafficCard(
      IconData icon, Color color, String label, double rate) {
    return Container(
      margin: const EdgeInsets.only(top: 10),
      padding: const EdgeInsets.all(14),
      decoration: _cardDeco(color, radius: 24),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(children: [
            Icon(icon, size: 14, color: tk.muted),
            const SizedBox(width: 4),
            Flexible(
              child: Text(label,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(fontSize: 11.5, color: tk.muted)),
            ),
          ]),
          const SizedBox(height: 4),
          Directionality(
            textDirection: TextDirection.ltr,
            child: FittedBox(
              fit: BoxFit.scaleDown,
              alignment: AlignmentDirectional.centerStart,
              child: Text(
                  connected && !paused ? formatRate(rate) : '—',
                  style: TextStyle(
                      fontSize: 21,
                      fontWeight: FontWeight.w800,
                      color: color,
                      shadows: [
                        Shadow(
                            color: color.withValues(alpha: 0.65),
                            blurRadius: 16)
                      ])),
            ),
          ),
        ],
      ),
    );
  }

  /// Short clean detail for home; raw errors stay in Activity/log.
  String _cleanDetail(ConnectionStep step) {
    final d = step.detail.trim();
    if (d.isEmpty) return '';
    final friendly = friendlyEngineErrorDetail(d, fa: widget.fa);
    if (friendly != null) return friendly;
    if (d.contains('NOT_IMPLEMENTED')) {
      return t('این موتور هنوز در این نسخه فعال نیست',
          'This engine is not available in this build yet');
    }
    if (d == 'not configured') {
      return t('تنظیم نشده', 'Not configured');
    }
    if (d == 'not available yet') {
      return t('هنوز فعال نیست', 'Not available yet');
    }
    if (d == 'real traffic verified') {
      return t('ترافیک واقعی تأیید شد', 'Real traffic verified');
    }
    if (d.startsWith('geph-no-exit')) {
      final avail = RegExp(r'available=([A-Z,]*)').firstMatch(d)?.group(1) ?? '';
      final lockCode =
          RegExp(r'lock=([A-Z]+)').firstMatch(d)?.group(1) ?? '';
      return t(
          'Geph رایگان خروجی $lockCode ندارد؛ موجود: $avail — قفل یکی از این‌ها یا برای $lockCode موتور Auto/PoW را بزن',
          'Geph Free has no $lockCode exit; available: $avail — lock one of these, or use Auto/PoW for $lockCode');
    }
    if (d == 'no clean candidate') {
      return t('IP تمیز پیدا نشد', 'No clean candidate');
    }
    if (d.startsWith('cannot deliver')) {
      return t('کشور انتخابی را نمی‌دهد', 'Cannot deliver selected country');
    }
    if (d.startsWith('exit country unverifiable')) {
      return t('کشور خروجی هنوز اثبات نشده', 'Exit country not proven yet');
    }
    if (d.startsWith('remembered exit')) {
      return t('خروجی قبلی با قفل کشور نمی‌خواند',
          'Remembered exit does not match lock');
    }
    if (d.startsWith('via ')) {
      return t('برنده: ${d.substring(4)}', 'Winner: ${d.substring(4)}');
    }
    // Keep short factual details (scan counts, selected IP, exit, %).
    return d.length > 90 ? '${d.substring(0, 90)}…' : d;
  }

  /// 5-stage connect checklist from the approved preview, driven
  /// only by real step data: operator -> fetch list -> clean-IP
  /// scan -> real-traffic test -> in-TUN proof.
  Widget _connectChecklist() {
    bool anyPhase(Set<StepPhase> phases, StepState state) =>
        steps.any((e) => phases.contains(e.phase) && e.state == state);
    bool anyLater(Set<StepPhase> phases) => steps.any((e) =>
        phases.contains(e.phase) &&
        (e.state == StepState.testing || e.state == StepState.done));
    String detailFor(Set<StepPhase> phases, String fallback) {
      for (final e in steps.reversed) {
        if (phases.contains(e.phase) && _cleanDetail(e).isNotEmpty) {
          return _cleanDetail(e);
        }
      }
      return fallback;
    }

    // stage state: 0 waiting, 1 in progress, 2 done, 3 failed
    int stageState({
      required bool done,
      required bool testing,
      required bool failed,
    }) =>
        done ? 2 : (testing ? 1 : (failed ? 3 : 0));
    final scanFailed = !busy &&
        !anyLater({StepPhase.start, StepPhase.traffic, StepPhase.exit, StepPhase.tun, StepPhase.connected}) &&
        steps.any((e) =>
            e.phase == StepPhase.scan &&
            (e.state == StepState.rejected || e.state == StepState.skipped));
    final testFailed = !busy &&
        !connected &&
        !anyPhase({StepPhase.exit, StepPhase.tun}, StepState.done) &&
        steps.any((e) =>
            (e.phase == StepPhase.traffic || e.phase == StepPhase.exit) &&
            e.state == StepState.rejected);
    final tunFailed = !busy &&
        !connected &&
        anyPhase({StepPhase.tun}, StepState.rejected);
    final stages = <(String, String, int)>[
      (
        t('اپراتور', 'Operator'),
        operatorName.isNotEmpty
            ? t('$operatorName شناسایی شد', '$operatorName detected')
            : t('شناسایی اپراتور', 'Detecting operator'),
        stageState(
          done: operatorName.isNotEmpty || steps.isNotEmpty,
          testing: busy,
          failed: false,
        ),
      ),
      (
        t('دریافت لیست', 'Fetch list'),
        detailFor({StepPhase.scan}, t('کاندیدهای لبه', 'Edge candidates')),
        stageState(
          done: anyPhase({StepPhase.scan}, StepState.testing) ||
              anyPhase({StepPhase.scan}, StepState.done) ||
              anyLater({StepPhase.start, StepPhase.traffic, StepPhase.exit, StepPhase.tun}),
          testing: anyPhase({StepPhase.scan}, StepState.queued),
          failed: scanFailed,
        ),
      ),
      (
        t('IP تمیز', 'Clean IP'),
        detailFor({StepPhase.scan},
            t('اسکن کاندیدها، رتبه‌بندی RTT', 'Scan candidates, rank by RTT')),
        stageState(
          done: anyPhase({StepPhase.scan}, StepState.done) ||
              anyLater({StepPhase.start, StepPhase.traffic, StepPhase.exit, StepPhase.tun}),
          testing: anyPhase({StepPhase.scan}, StepState.testing),
          failed: scanFailed,
        ),
      ),
      (
        t('تست', 'Test'),
        detailFor({StepPhase.traffic, StepPhase.exit},
            t('ترافیک واقعی و کشور خروجی', 'Real traffic and exit country')),
        stageState(
          done: anyPhase({StepPhase.exit}, StepState.done) ||
              anyLater({StepPhase.tun, StepPhase.connected}) ||
              connected,
          testing: anyPhase({StepPhase.traffic, StepPhase.exit},
              StepState.testing),
          failed: testFailed,
        ),
      ),
      (
        t('اتصال', 'Connect'),
        detailFor({StepPhase.tun, StepPhase.connected},
            t('اثبات دامنه‌ای داخل TUN', 'In-TUN domain proof')),
        stageState(
          done: connected ||
              anyPhase({StepPhase.tun, StepPhase.connected}, StepState.done),
          testing: anyPhase({StepPhase.tun}, StepState.testing) ||
              anyPhase({StepPhase.tun}, StepState.queued),
          failed: tunFailed,
        ),
      ),
    ];
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: () => setState(() => tab = 1),
        borderRadius: BorderRadius.circular(18),
        child: Container(
          key: const ValueKey('connect-checklist'),
          width: double.infinity,
          padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 2),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(children: [
                Expanded(
                  child: Text(
                    busy
                        ? t('در حال اتصال…', 'Connecting…')
                        : connected
                            ? t('اتصال برقرار شد', 'Connected')
                            : t('قدم‌های اتصال', 'Connection steps'),
                    style: TextStyle(
                        fontSize: 13,
                        fontWeight: FontWeight.w800,
                        color: tk.text),
                  ),
                ),
                Directionality(
                  textDirection: TextDirection.ltr,
                  child: Text(_connectElapsedText,
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 13,
                          fontWeight: FontWeight.w700,
                          color: tk.accent)),
                ),
              ]),
              const SizedBox(height: 4),
              for (var i = 0; i < stages.length; i++)
                Padding(
                  key: ValueKey('checklist-stage-$i'),
                  padding: const EdgeInsets.symmetric(vertical: 6),
                  child: Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Container(
                        width: 24,
                        height: 24,
                        alignment: Alignment.center,
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          gradient: LinearGradient(
                            begin: Alignment.topLeft,
                            end: Alignment.bottomRight,
                            colors: switch (stages[i].$3) {
                              2 => const [Color(0xFF22C55E), Color(0xFF0EA5E9)],
                              1 => const [Color(0xFFF59E0B), Color(0xFFF97316)],
                              3 => const [Color(0xFFEF4444), Color(0xFFF43F5E)],
                              _ => const [Color(0xFF94A3B8), Color(0xFF94A3B8)],
                            },
                          ),
                          boxShadow: [
                            BoxShadow(
                                color: (stages[i].$3 == 2
                                        ? const Color(0xFF22C55E)
                                        : stages[i].$3 == 1
                                            ? const Color(0xFFF59E0B)
                                            : Colors.transparent)
                                    .withValues(alpha: 0.40),
                                blurRadius: 14,
                                offset: const Offset(0, 6)),
                          ],
                        ),
                        child: Text(
                          switch (stages[i].$3) {
                            2 => '✓',
                            1 => '…',
                            3 => '×',
                            _ => '${i + 1}',
                          },
                          style: const TextStyle(
                              fontSize: 13,
                              fontWeight: FontWeight.w900,
                              color: Colors.white),
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: RichText(
                          text: TextSpan(
                            style: TextStyle(
                                fontSize: 13.5,
                                color: tk.text,
                                fontFamily: widget.fa ? 'Vazirmatn' : 'Rubik'),
                            children: [
                              TextSpan(
                                  text: stages[i].$1,
                                  style: const TextStyle(
                                      fontWeight: FontWeight.w800)),
                              TextSpan(
                                  // LRI/PDI isolate keeps a Latin real-step
                                  // detail readable inside the RTL line.
                                  text: widget.fa
                                      ? ' · \u2066${stages[i].$2}\u2069'
                                      : ' · ${stages[i].$2}',
                                  style: TextStyle(color: tk.muted)),
                            ],
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _stepsCard() {
    return Container(
      margin: const EdgeInsets.only(top: 12),
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
      decoration: _cardDeco(tk.accent, radius: 24),
      child: Column(
        children: [
          for (var i = 0; i < steps.length; i++)
            _StepTile(
              key: ValueKey('$i-${steps[i].engine}-${steps[i].phase}'),
              step: steps[i],
              index: i,
              tk: tk,
              last: i == steps.length - 1,
            ),
        ],
      ),
    );
  }

  // ------------------------------------------------------------- other tabs

  Widget _page(List<Widget> children) {
    return ListView(
      padding: const EdgeInsets.fromLTRB(20, 14, 20, 104),
      children: children,
    );
  }

  /// Stitch section header card: title + status badge + subtitle.
  Widget _sectionHeader(
      String title, String badge, Color badgeColor, String subtitle) {
    return _glassCard(
      glow: badgeColor,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(children: [
            Expanded(
              child: Text(title,
                  style: TextStyle(
                      fontSize: 20,
                      fontWeight: FontWeight.w800,
                      color: tk.text)),
            ),
            Flexible(
                child: FittedBox(
                    fit: BoxFit.scaleDown, child: _chip(badge, badgeColor))),
          ]),
          const SizedBox(height: 4),
          Text(subtitle, style: TextStyle(fontSize: 12.5, color: tk.muted)),
        ],
      ),
    );
  }

  bool _isErrorLine(String l) =>
      l.contains('rejected') ||
      l.contains('failed') ||
      l.contains('NOT_IMPLEMENTED') ||
      l.contains('EngineException');
  bool _isWarnLine(String l) =>
      l.contains('skipped') ||
      l.contains('not configured') ||
      l.contains('not available');

  Widget _activityTab() {
    final hasLog = logLines.isNotEmpty;
    final errors = logLines.where(_isErrorLine).length;
    final warns = logLines.where(_isWarnLine).length;
    final shownLines = switch (logFilter) {
      1 => logLines.where(_isErrorLine).toList(),
      2 => logLines.where(_isWarnLine).toList(),
      _ => logLines,
    };
    return _page([
      _sectionHeader(
        t('گزارش زنده سیستم', 'Live system log'),
        connected
            ? '${connectedEngine ?? engine} · ${t('متصل', 'Connected')}'
            : t('آماده', 'Ready'),
        connected ? tk.green : tk.accent,
        status.isEmpty
            ? t('رصد لحظه‌ای رویدادهای هسته تونل و بررسی خطاها',
                'Live tunnel-core events and error checks')
            : status,
      ),
      const SizedBox(height: 12),
      Wrap(spacing: 6, runSpacing: 6, children: [
        for (final (i, label) in [
          (0, '${t('همه', 'All')} (${logLines.length})'),
          (1, '${t('خطاها', 'Errors')} ($errors)'),
          (2, '${t('ردشده‌ها', 'Skipped')} ($warns)'),
        ])
          _previewChip(label,
              selected: logFilter == i,
              onTap: () => setState(() => logFilter = i)),
      ]),
      const SizedBox(height: 12),
      Wrap(
        spacing: 8,
        runSpacing: 8,
        children: [
          _gradPill(t('کپی لاگ', 'Copy log'),
              key: const ValueKey('activity-copy-log'),
              icon: Icons.copy,
              onTap: hasLog ? _copyLog : null),
          _gradPill(t('ذخیره لاگ', 'Save log'),
              key: const ValueKey('activity-save-log'),
              alt: true,
              icon: Icons.save_alt_outlined,
              onTap: hasLog ? _shareLog : null),
          _gradPill(
              diagnosticBusy
                  ? t('در حال ساختن گزارش…', 'Building report…')
                  : t('گزارش تشخیصی برای آنا', 'Diagnostic report for Ana'),
              key: const ValueKey('activity-diagnostic-copy'),
              icon: Icons.medical_information_outlined,
              onTap: diagnosticBusy ? null : _copyDiagnostic),
          _gradPill(t('ذخیره گزارش تشخیصی', 'Save diagnostic report'),
              key: const ValueKey('activity-diagnostic-save'),
              alt: true,
              icon: Icons.save_alt_outlined,
              onTap: diagnosticBusy ? null : _saveDiagnostic),
          OutlinedButton.icon(
            onPressed: hasLog ? _clearLog : null,
            icon: const Icon(Icons.delete_outline, size: 18),
            label: Text(t('پاک‌کردن', 'Clear')),
          ),
        ],
      ),
      if (steps.isNotEmpty) _stepsCard(),
      if (hasLog) ...[
        const SizedBox(height: 12),
        _glassCard(
          glow: tk.cyan,
          padding: const EdgeInsets.all(14),
          child: Directionality(
            textDirection: TextDirection.ltr,
            child: SelectableText(
              shownLines.join('\n'),
              style: TextStyle(
                  fontFamily: 'monospace',
                  fontSize: 11.5,
                  height: 1.55,
                  color: tk.text),
            ),
          ),
        ),
      ],
    ]);
  }

  Widget _groupTitle(IconData icon, String title) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 10),
      child: Row(children: [
        _gradIcon(icon, const Color(0xFF2563EB), const Color(0xFF7C3AED), 20),
        const SizedBox(width: 8),
        Expanded(
          child: Text(title,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                  fontSize: 16, fontWeight: FontWeight.w800, color: tk.text)),
        ),
      ]),
    );
  }

  /// Update card at the TOP of Settings: current version, one big
  /// full-width «بررسی آپدیت» button, immediate visible result, and a
  /// download button when a newer Drive build is already known.
  /// Google Drive only.
  Widget _updateCard() {
    final pending = pendingUpdate;
    return _glassCard(
      glow: tk.green,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          _groupTitle(Icons.system_update_alt, t('به‌روزرسانی', 'Update')),
          Text(
            t('نسخه فعلی: $currentVersion · آپدیت فقط از گوگل درایو و بررسی خودکار هنگام بازشدن برنامه',
                'Current version: $currentVersion · Google Drive only, auto-check on app open'),
            style: TextStyle(fontSize: 12.5, color: tk.muted),
          ),
          const SizedBox(height: 12),
          _gradPill(
            updateBusy
                ? t('در حال انجام…', 'Working…')
                : t('بررسی آپدیت', 'Check update'),
            key: const ValueKey('manual-update-check'),
            icon: Icons.system_update_alt,
            height: 54,
            expand: true,
            onTap: updateBusy
                ? null
                : () {
                    // Manual check: always, no time limit.
                    _updateGate.claimManualCheck();
                    _checkUpdate();
                  },
          ),
          if (pending != null) ...[
            const SizedBox(height: 8),
            SizedBox(
              width: double.infinity,
              height: 48,
              child: FilledButton.tonalIcon(
                key: const ValueKey('settings-update-now'),
                onPressed: updateBusy ? null : _downloadPendingUpdate,
                icon: const Icon(Icons.download, size: 20),
                label: Text(updateProgress != null
                    ? _updateProgressText
                    : updateError != null
                        ? t('تلاش دوباره برای نسخه ${pending.version}',
                            'Retry version ${pending.version}')
                        : t('دانلود و نصب نسخه ${pending.version}',
                            'Download and install ${pending.version}')),
              ),
            ),
          ],
          const SizedBox(height: 10),
          Text(
            updateStatus.isEmpty
                ? t('هنوز بررسی نشده؛ دکمه بالا را بزن',
                    'Not checked yet; tap the button above')
                : updateStatus,
            key: const ValueKey('update-status'),
            style: TextStyle(
                fontSize: 13,
                fontWeight: FontWeight.w700,
                color: pending != null ? tk.green : tk.text),
          ),
          if (updateProgress != null) ...[
            const SizedBox(height: 8),
            LinearProgressIndicator(
              key: const ValueKey('settings-update-progress'),
              value: updateProgress,
              minHeight: 8,
              borderRadius: BorderRadius.circular(999),
              color: tk.green,
            ),
            const SizedBox(height: 6),
            Text(
              _updateProgressText,
              key: const ValueKey('settings-update-progress-text'),
              style: TextStyle(
                  fontSize: 12.5, fontWeight: FontWeight.w700, color: tk.muted),
            ),
          ],
        ],
      ),
    );
  }

  String _themeModeLabel(ShellThemeMode mode) => switch (mode) {
        ShellThemeMode.system => t('پیش‌فرض سیستم', 'System default'),
        ShellThemeMode.light => t('حالت روشن', 'Light mode'),
        ShellThemeMode.dark => t('حالت تیره', 'Dark mode'),
        ShellThemeMode.black => t('حالت مشکی', 'Black mode'),
      };

  Future<void> _pickThemeMode() async {
    final chosen = await showDialog<ShellThemeMode>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text(t('حالت پوسته', 'Theme mode')),
        content: RadioGroup<ShellThemeMode>(
          groupValue: widget.themeMode,
          onChanged: (v) => Navigator.pop(context, v),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              for (final mode in ShellThemeMode.values)
                RadioListTile<ShellThemeMode>(
                  key: ValueKey('theme-option-${mode.name}'),
                  value: mode,
                  title: Text(_themeModeLabel(mode)),
                ),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, ShellThemeMode.light),
            child: Text(t('بازنشانی', 'Reset')),
          ),
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: Text(t('لغو', 'Cancel')),
          ),
        ],
      ),
    );
    if (chosen != null) widget.onThemeModeChanged(chosen);
  }

  Future<void> _loadSplitKill() async {
    try {
      final ks = await _logChannel.invokeMethod<bool>('getKillSwitch');
      final split =
          await _logChannel.invokeMethod<List<dynamic>>('getSplitSelection');
      final blocking =
          await _logChannel.invokeMethod<bool>('killSwitchBlocking');
      if (!mounted) return;
      setState(() {
        killSwitch = ks ?? false;
        splitSelection = (split ?? []).map((e) => e.toString()).toSet();
        killBlocking = blocking ?? false;
        if (killBlocking) {
          status = t('Kill Switch فعال است؛ اینترنت بسته است تا اتصال دوباره',
              'Kill Switch is blocking internet until you reconnect');
        }
      });
    } catch (_) {
      // Platform without split/kill channel; settings stay hidden-safe.
    }
  }

  Future<String> _killSwitchState() async {
    try {
      return await _logChannel.invokeMethod<String>('killSwitchState') ??
          'none';
    } catch (_) {
      return 'none';
    }
  }

  /// Engage the sealed connecting TUN and wait (bounded) until
  /// native confirms it, so engines never race unsealed and never
  /// race against a half-established seal.
  Future<bool> _engageKillConnecting() async {
    try {
      final ok =
          await _logChannel.invokeMethod<bool>('killSwitchConnecting');
      if (ok == true) return true;
      for (var i = 0; i < 40; i++) {
        await Future<void>.delayed(const Duration(milliseconds: 100));
        if (await _killSwitchState() == 'connecting') return true;
      }
      return false;
    } catch (e) {
      _log('kill switch connecting failed: $e');
      return false;
    }
  }

  Future<void> _engageKillSwitch(String why) async {
    if (!killSwitch) return;
    try {
      var ok = await _logChannel.invokeMethod<bool>('killSwitchEngage');
      if (ok != true) {
        // Service was still starting; confirm the real state
        // instead of assuming the seal landed.
        for (var i = 0; i < 40 && ok != true; i++) {
          await Future<void>.delayed(const Duration(milliseconds: 100));
          ok = await _killSwitchState() == 'blocking';
        }
      }
      if (!mounted) return;
      setState(() {
        killBlocking = ok ?? false;
        if (killBlocking) {
          status = t('Kill Switch فعال است؛ اینترنت بسته است تا اتصال دوباره',
              'Kill Switch is blocking internet until you reconnect');
        }
      });
      _log('kill switch engage ($why) -> $ok');
    } catch (e) {
      _log('kill switch engage failed: $e');
    }
  }


  /// Quick-start wizard: real direct probes only — DNS lookup,
  /// Cloudflare trace (current IP/country) and a timed foreign
  /// HTTPS check. The recommendation comes from the pure,
  /// unit-tested [wizardRecommend] over those measured facts:
  /// already-connected, fully blocked, DNS-broken, filtered,
  /// already-foreign and healthy networks each get a different,
  /// honest answer (Armin, 2026-12-20: the old wizard always said
  /// "Auto, lock if you want" whatever the probe showed, re-ran
  /// the probe on every rebuild, and could setState after close).
  /// Real connection-magic probe (shared by the home magic card
  /// and the wizard dialog): DNS lookup, Cloudflare trace and a
  /// timed foreign HTTPS check; the recommendation comes from the
  /// pure, unit-tested [wizardRecommend] over those measured facts.
  Future<void> _runWizardProbe() async {
    if (wizardProbing) return;
    setState(() {
      wizardProbing = true;
      wizardProbeText =
          t('در حال تست واقعی اینترنت…', 'Probing your connection…');
    });
    // DNS first: a broken resolver is its own verdict, and the
    // engines that scan IP literals do not depend on it.
    var dnsOk = false;
    var dnsMs = 0;
    try {
      final sw = Stopwatch()..start();
      final addrs = await InternetAddress.lookup('www.cloudflare.com')
          .timeout(const Duration(seconds: 6));
      dnsOk = addrs.isNotEmpty;
      dnsMs = sw.elapsedMilliseconds;
    } catch (_) {}
    String? ip;
    String? loc;
    var traceOk = false;
    var traceMs = 0;
    final client = HttpClient()
      ..connectionTimeout = const Duration(seconds: 8);
    try {
      final sw = Stopwatch()..start();
      final req = await client
          .getUrl(Uri.parse('https://www.cloudflare.com/cdn-cgi/trace'))
          .timeout(const Duration(seconds: 10));
      final resp = await req.close().timeout(const Duration(seconds: 10));
      final body = await resp.transform(utf8.decoder).join();
      traceMs = sw.elapsedMilliseconds;
      if (resp.statusCode == 200) {
        for (final line in body.split('\n')) {
          if (line.startsWith('ip=')) ip = line.substring(3).trim();
          if (line.startsWith('loc=')) loc = line.substring(4).trim();
        }
        traceOk = ip != null && ip.isNotEmpty;
      }
    } catch (_) {}
    var httpsOk = false;
    var httpsMs = 0;
    try {
      final sw = Stopwatch()..start();
      final req = await client
          .getUrl(Uri.parse('https://www.google.com/generate_204'))
          .timeout(const Duration(seconds: 10));
      final resp = await req.close().timeout(const Duration(seconds: 10));
      await resp.drain<void>();
      httpsOk = resp.statusCode == 204 || resp.statusCode == 200;
      httpsMs = sw.elapsedMilliseconds;
    } catch (_) {}
    client.close(force: true);
    final rec = wizardRecommend(WizardProbe(
      dnsOk: dnsOk,
      dnsMs: dnsMs,
      traceOk: traceOk,
      traceMs: traceMs,
      ip: ip,
      loc: loc,
      httpsOk: httpsOk,
      httpsMs: httpsMs,
      vpnConnected: connected,
      killSwitchBlocking: killBlocking,
    ));
    _log('wizard probe dnsOk=$dnsOk dnsMs=$dnsMs ip=${ip ?? '?'} '
        'loc=${loc ?? '?'} traceMs=$traceMs httpsOk=$httpsOk '
        'httpsMs=$httpsMs verdict=${rec.verdict.name} '
        'suggestedLock=${rec.suggestedLock ?? 'none'}');
    if (!mounted) return;
    setState(() {
      wizardProbing = false;
      wizardRec = rec;
      wizardProbeText =
          '${t('پروب واقعی', 'Real probe')}: DNS ${dnsOk ? t('سالم', 'ok') : t('جواب نداد', 'no answer')} · '
          'trace ${loc ?? t('نامشخص', 'unknown')} · '
          'HTTPS ${httpsOk ? '$httpsMs ms' : t('جواب نداد', 'no answer')}\n'
          '${t('آی‌پی فعلی', 'Current IP')}: ${ip ?? t('نامشخص', 'unknown')} · '
          '${t(rec.reasonFa, rec.reasonEn)}';
    });
  }

  Future<void> _openWizard() async {
    var probeStarted = false;
    var userTouchedLock = false;
    String? chosenLock = lock;
    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(builder: (ctx, setLocal) {
        if (!probeStarted) {
          probeStarted = true;
          WidgetsBinding.instance.addPostFrameCallback((_) async {
            await _runWizardProbe();
            if (!ctx.mounted) return;
            setLocal(() {
              if (!userTouchedLock) chosenLock = wizardRec?.suggestedLock;
            });
          });
        }
        return AlertDialog(
          key: const ValueKey('wizard-dialog'),
          title: Text(t('جادوی اتصال', 'Connection magic')),
          content: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (wizardProbing) const LinearProgressIndicator(),
                const SizedBox(height: 8),
                Text(wizardProbeText.isEmpty
                    ? t('در حال تست واقعی اینترنت…',
                        'Probing your connection…')
                    : '\u2068$wizardProbeText\u2069'),
                const SizedBox(height: 12),
                Wrap(spacing: 6, runSpacing: 6, children: [
                  for (final c in <String?>[null, 'US', 'DE', 'FR', 'NL'])
                    _previewChip(
                      c ?? t('بدون قفل', 'No lock'),
                      selected: chosenLock == c,
                      onTap: () => setLocal(() {
                        userTouchedLock = true;
                        chosenLock = c;
                      }),
                    ),
                ]),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(ctx),
              child: Text(t('بستن', 'Close')),
            ),
            FilledButton(
              key: const ValueKey('wizard-connect'),
              onPressed: wizardProbing ||
                      busy ||
                      connected ||
                      wizardRec?.canConnect == false
                  ? null
                  : () {
                      Navigator.pop(ctx);
                      setState(() {
                        engine = 'Auto';
                        lock = chosenLock;
                      });
                      connect();
                    },
              child: Text(t('اتصال با پیشنهاد', 'Connect with suggestion')),
            ),
          ],
        );
      }),
    );
  }

  Future<String> _operatorName() async {
    try {
      return await _logChannel.invokeMethod<String>('getOperator') ?? '';
    } catch (_) {
      return '';
    }
  }

  /// Xray profiles: paste links or a subscription URL, saved
  /// durably and verified by read-back (same contract as split).
  Future<void> _openXrayProfiles() async {
    var current = '';
    try {
      current =
          await _logChannel.invokeMethod<String>('getXrayProfiles') ?? '';
    } catch (_) {}
    if (!mounted) return;
    final controller = TextEditingController(text: current);
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        key: const ValueKey('xray-dialog'),
        title: Text(t('کانفیگ‌های Xray', 'Xray configs')),
        content: SizedBox(
          width: 440,
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            Text(
              t('هر خط یک کانفیگ vless/vmess/trojan/ss یا یک لینک اشتراک https. ذخیره می‌شود و بعد بستن برنامه هم می‌ماند؛ موتور Xray سریع‌ترین سرور پاسخ‌گو را انتخاب می‌کند.',
                  'One vless/vmess/trojan/ss config per line, or one https subscription link. Saved durably; the Xray engine picks the fastest answering server.'),
              style: TextStyle(fontSize: 12.5, color: tk.muted),
            ),
            const SizedBox(height: 8),
            TextField(
              key: const ValueKey('xray-profiles-field'),
              controller: controller,
              minLines: 4,
              maxLines: 8,
              decoration: const InputDecoration(
                hintText: 'vless://…\nhttps://…/subscription',
                border: OutlineInputBorder(),
              ),
            ),
            const SizedBox(height: 10),
            Wrap(spacing: 8, runSpacing: 8, children: [
              FilledButton.tonalIcon(
                key: const ValueKey('xray-scan-qr'),
                onPressed: () async {
                  try {
                    final text = await _logChannel
                        .invokeMethod<String>('scanQr');
                    if (text != null && text.isNotEmpty) {
                      await _importXrayText(text, 'qr');
                      final fresh = await _logChannel
                          .invokeMethod<String>('getXrayProfiles');
                      if (fresh != null) controller.text = fresh;
                    }
                  } catch (e) {
                    _log('qr scan failed: $e');
                    _snack('اسکن QR ناموفق بود', 'QR scan failed');
                  }
                },
                icon: const Icon(Icons.qr_code_scanner, size: 18),
                label: Text(t('اسکن QR', 'Scan QR')),
              ),
              FilledButton.tonalIcon(
                key: const ValueKey('xray-import-file'),
                onPressed: () async {
                  try {
                    final text = await _logChannel
                        .invokeMethod<String>('importProfilesFile');
                    if (text != null && text.isNotEmpty) {
                      await _importXrayText(text, 'file');
                      final fresh = await _logChannel
                          .invokeMethod<String>('getXrayProfiles');
                      if (fresh != null) controller.text = fresh;
                    }
                  } catch (e) {
                    _log('file import failed: $e');
                    _snack('واردکردن فایل ناموفق بود',
                        'File import failed');
                  }
                },
                icon: const Icon(Icons.folder_open_outlined, size: 18),
                label: Text(t('واردکردن فایل', 'Import file')),
              ),
              FilledButton.tonalIcon(
                key: const ValueKey('xray-paste'),
                onPressed: () async {
                  final data =
                      await Clipboard.getData(Clipboard.kTextPlain);
                  final text = data?.text ?? '';
                  if (text.isNotEmpty) {
                    await _importXrayText(text, 'clipboard');
                    final fresh = await _logChannel
                        .invokeMethod<String>('getXrayProfiles');
                    if (fresh != null) controller.text = fresh;
                  } else {
                    _snack('کلیپ‌بورد خالی است', 'Clipboard is empty');
                  }
                },
                icon: const Icon(Icons.content_paste, size: 18),
                label: Text(t('چسباندن', 'Paste')),
              ),
              FilledButton.tonalIcon(
                key: const ValueKey('xray-auto-fetch'),
                onPressed: () async {
                  await _autoFetchConfigs();
                  final fresh = await _logChannel
                      .invokeMethod<String>('getXrayProfiles');
                  if (fresh != null) controller.text = fresh;
                },
                icon: const Icon(Icons.cloud_download_outlined, size: 18),
                label: Text(t('دریافت خودکار', 'Auto-fetch')),
              ),
              FilledButton.tonalIcon(
                key: const ValueKey('xray-builder'),
                onPressed: () async {
                  await _openConfigBuilder();
                  final fresh = await _logChannel
                      .invokeMethod<String>('getXrayProfiles');
                  if (fresh != null) controller.text = fresh;
                },
                icon: const Icon(Icons.construction_outlined, size: 18),
                label: Text(t('سازنده کانفیگ', 'Config builder')),
              ),
              FilledButton.tonalIcon(
                key: const ValueKey('xray-share-qr'),
                onPressed: _shareXrayQr,
                icon: const Icon(Icons.qr_code_2, size: 18),
                label: Text(t('QR اشتراک‌گذاری', 'Share QR')),
              ),
              FilledButton.tonalIcon(
                key: const ValueKey('xray-export-file'),
                onPressed: () async {
                  try {
                    final ok = await _logChannel.invokeMethod<bool>(
                        'exportProfilesFile',
                        {'text': controller.text});
                    _snack(
                        ok == true
                            ? 'فایل کانفیگ ذخیره شد'
                            : 'ذخیره فایل انجام نشد',
                        ok == true
                            ? 'Profile file saved'
                            : 'File export cancelled');
                  } catch (e) {
                    _log('file export failed: $e');
                  }
                },
                icon: const Icon(Icons.save_alt_outlined, size: 18),
                label: Text(t('خروجی فایل', 'Export file')),
              ),
            ]),
          ]),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: Text(t('انصراف', 'Cancel')),
          ),
          FilledButton(
            key: const ValueKey('xray-profiles-save'),
            onPressed: () async {
              final ok = await _logChannel.invokeMethod<bool>(
                  'setXrayProfiles', {'profiles': controller.text});
              if (!mounted) return;
              _log('xray profiles save ok=$ok lines='
                  '${controller.text.split('\n').where((l) => l.trim().isNotEmpty).length}');
              if (ctx.mounted) Navigator.pop(ctx);
              _snack(
                  ok == true
                      ? 'کانفیگ‌های Xray ذخیره شد'
                      : 'ذخیره کانفیگ Xray ناموفق بود',
                  ok == true
                      ? 'Xray configs saved'
                      : 'Saving Xray configs failed');
            },
            child: Text(t('ذخیره', 'Save')),
          ),
        ],
      ),
    );
  }

  // -------------------------------------------------------------------
  // 3.0.25 extras: Xray import/share/auto-fetch/builder, speed test,
  // pause, GPS, LAN/tracker/boot toggles, monthly ledger.
  // -------------------------------------------------------------------

  /// Merge imported config text (QR/file/clipboard/auto-fetch) into
  /// the saved profiles and report how many were genuinely new.
  Future<int> _importXrayText(String text, String source) async {
    final configs = extractXrayConfigs(text);
    if (configs.isEmpty) {
      _log('xray import from $source: no valid config found');
      _snack('کانفیگ معتبری پیدا نشد', 'No valid config found');
      return 0;
    }
    var current = '';
    try {
      current =
          await _logChannel.invokeMethod<String>('getXrayProfiles') ?? '';
    } catch (_) {}
    final merged = mergeXrayProfiles(current, configs);
    final ok = await _logChannel.invokeMethod<bool>(
        'setXrayProfiles', {'profiles': merged.text});
    _log('xray import from $source: found=${configs.length} '
        'added=${merged.added} saved=$ok');
    _snack(
        ok == true
            ? '${merged.added} کانفیگ تازه اضافه شد'
            : 'ذخیره کانفیگ ناموفق بود',
        ok == true
            ? '${merged.added} new configs added'
            : 'Saving configs failed');
    return merged.added;
  }

  /// Automatic config fetch (دریافت خودکار کانفیگ): public list from
  /// GitHub raw, jsDelivr mirror fallback, then ECH keys for TLS
  /// configs resolved via DoH HTTPS records and cached natively.
  Future<void> _autoFetchConfigs() async {
    _snack('در حال دریافت خودکار کانفیگ…', 'Fetching configs…');
    String? body;
    String? usedSource;
    for (final source in autoConfigSources) {
      try {
        final client = HttpClient()
          ..connectionTimeout = const Duration(seconds: 15);
        final request = await client.getUrl(Uri.parse(source));
        request.headers.set('User-Agent', 'TipsTopNetwork');
        final response = await request.close();
        if (response.statusCode == 200) {
          body = await response.transform(utf8.decoder).join();
          usedSource = source;
        }
        client.close();
        if (body != null && body.isNotEmpty) break;
      } catch (e) {
        _log('auto config fetch failed $source: $e');
      }
    }
    if (body == null || body.isEmpty) {
      _log('auto config fetch: all sources failed');
      _snack('دریافت خودکار کانفیگ ناموفق بود؛ اینترنت را چک کن',
          'Automatic config fetch failed; check your connection');
      return;
    }
    final configs = parseAutoConfigBody(body);
    _log('auto config fetch from $usedSource: ${configs.length} configs');
    if (configs.isEmpty) {
      _snack('در لیست دریافتی کانفیگ معتبری نبود',
          'Fetched list had no valid config');
      return;
    }
    await _importXrayText(configs.join('\n'), 'auto-fetch');
    await _resolveEchKeys(configs);
  }

  /// Resolve ECH keys (HTTPS/SVCB records) for TLS config hosts via
  /// Cloudflare DoH JSON, cache them natively for the Xray engine.
  Future<void> _resolveEchKeys(List<String> configs) async {
    final hosts = echHostsNeeded(configs).take(40).toList();
    if (hosts.isEmpty) return;
    final found = <String, String>{};
    for (final host in hosts) {
      try {
        final client = HttpClient()
          ..connectionTimeout = const Duration(seconds: 8);
        final uri = Uri.parse(
            'https://cloudflare-dns.com/dns-query?name=$host&type=HTTPS');
        final request = await client.getUrl(uri);
        request.headers.set('Accept', 'application/dns-json');
        final response = await request.close();
        if (response.statusCode == 200) {
          final text = await response.transform(utf8.decoder).join();
          final ech = echFromDohJson(text);
          if (ech.isNotEmpty) found[host] = ech;
        }
        client.close();
      } catch (e) {
        _log('ech resolve failed $host: $e');
      }
    }
    if (found.isNotEmpty) {
      try {
        await _logChannel
            .invokeMethod<bool>('setEchCache', {'entries': found});
      } catch (_) {}
    }
    _log('ech keys resolved ${found.length}/${hosts.length} hosts');
  }

  /// Config builder (سازنده کانفیگ): form -> validated share link ->
  /// saved profiles.
  Future<void> _openConfigBuilder() async {
    var protocol = 'vless';
    var network = 'ws';
    var security = 'tls';
    final host = TextEditingController();
    final port = TextEditingController(text: '443');
    final credential = TextEditingController();
    final label = TextEditingController(text: 'TipFree');
    final sni = TextEditingController();
    final path = TextEditingController(text: '/');
    final hostHeader = TextEditingController();
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setLocal) => AlertDialog(
          key: const ValueKey('config-builder-dialog'),
          title: Text(t('سازنده کانفیگ', 'Config builder')),
          content: SizedBox(
            width: 440,
            child: SingleChildScrollView(
              child: Column(mainAxisSize: MainAxisSize.min, children: [
                Wrap(spacing: 8, children: [
                  for (final p in ['vless', 'vmess', 'trojan', 'ss'])
                    ChoiceChip(
                      label: Text(p),
                      selected: protocol == p,
                      onSelected: (_) => setLocal(() => protocol = p),
                    ),
                ]),
                const SizedBox(height: 8),
                TextField(
                    key: const ValueKey('builder-host'),
                    controller: host,
                    decoration: InputDecoration(
                        labelText: t('آدرس سرور', 'Server host'))),
                TextField(
                    key: const ValueKey('builder-port'),
                    controller: port,
                    keyboardType: TextInputType.number,
                    decoration:
                        InputDecoration(labelText: t('پورت', 'Port'))),
                TextField(
                    key: const ValueKey('builder-credential'),
                    controller: credential,
                    decoration: InputDecoration(
                        labelText: protocol == 'vless' ||
                                protocol == 'vmess'
                            ? 'UUID'
                            : t('رمز', 'Password'))),
                TextField(
                    controller: label,
                    decoration:
                        InputDecoration(labelText: t('نام', 'Name'))),
                Wrap(spacing: 8, children: [
                  for (final n in ['tcp', 'ws', 'grpc', 'xhttp'])
                    ChoiceChip(
                      label: Text(n),
                      selected: network == n,
                      onSelected: (_) => setLocal(() => network = n),
                    ),
                ]),
                Wrap(spacing: 8, children: [
                  for (final sec in ['tls', 'reality', 'none'])
                    ChoiceChip(
                      label: Text(sec),
                      selected: security == sec,
                      onSelected: (_) => setLocal(() => security = sec),
                    ),
                ]),
                TextField(
                    controller: sni,
                    decoration: const InputDecoration(labelText: 'SNI')),
                TextField(
                    controller: hostHeader,
                    decoration:
                        const InputDecoration(labelText: 'Host')),
                TextField(
                    controller: path,
                    decoration:
                        const InputDecoration(labelText: 'Path')),
              ]),
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(ctx),
              child: Text(t('انصراف', 'Cancel')),
            ),
            FilledButton(
              key: const ValueKey('builder-save'),
              onPressed: () async {
                final link = buildXrayLink(
                  protocol: protocol,
                  host: host.text,
                  port: int.tryParse(port.text.trim()) ?? 0,
                  credential: credential.text,
                  label: label.text,
                  network: network,
                  security: security,
                  sni: sni.text,
                  path: path.text,
                  hostHeader: hostHeader.text,
                );
                if (link == null) {
                  _snack('فیلدها کامل یا درست نیستند',
                      'Fields are incomplete or invalid');
                  return;
                }
                if (ctx.mounted) Navigator.pop(ctx);
                await _importXrayText(link, 'builder');
              },
              child: Text(t('ساختن و ذخیره', 'Build & save')),
            ),
          ],
        ),
      ),
    );
  }

  /// Show the first saved profile as a QR for sharing, plus share
  /// sheet / file export of all profiles.
  Future<void> _shareXrayQr() async {
    var current = '';
    try {
      current =
          await _logChannel.invokeMethod<String>('getXrayProfiles') ?? '';
    } catch (_) {}
    final configs = extractXrayConfigs(current);
    if (configs.isEmpty) {
      _snack('اول یک کانفیگ ذخیره کن', 'Save a config first');
      return;
    }
    String? pngBase64;
    try {
      pngBase64 = await _logChannel
          .invokeMethod<String>('qrBitmap', {'text': configs.first});
    } catch (e) {
      _log('qr render failed: $e');
    }
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        key: const ValueKey('xray-qr-dialog'),
        title: Text(t('اشتراک‌گذاری کانفیگ', 'Share config')),
        content: SizedBox(
          width: 320,
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            if (pngBase64 != null)
              Image.memory(base64Decode(pngBase64),
                  width: 260, height: 260)
            else
              Text(t('ساخت QR ناموفق بود', 'QR rendering failed')),
            const SizedBox(height: 8),
            Text(
              parseXrayLink(configs.first)?.label ?? configs.first,
              textAlign: TextAlign.center,
              style: TextStyle(fontSize: 12.5, color: tk.muted),
            ),
          ]),
        ),
        actions: [
          TextButton(
            onPressed: () async {
              await Clipboard.setData(ClipboardData(text: configs.first));
              _snack('کانفیگ کپی شد', 'Config copied');
            },
            child: Text(t('کپی', 'Copy')),
          ),
          TextButton(
            onPressed: () async {
              try {
                await _logChannel.invokeMethod<bool>(
                    'shareProfiles', {'text': current});
              } catch (e) {
                _log('share profiles failed: $e');
              }
            },
            child: Text(t('اشتراک‌گذاری فایل', 'Share file')),
          ),
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: Text(t('بستن', 'Close')),
          ),
        ],
      ),
    );
  }

  /// Route speed test (تست سرعت مسیر): timed download through the
  /// current route (VPN when connected, direct otherwise — labelled
  /// honestly) plus a latency probe.
  Future<void> _runSpeedTest() async {
    if (speedTesting) return;
    setState(() {
      speedTesting = true;
      speedResult = t('در حال تست سرعت مسیر…', 'Testing route speed…');
    });
    final viaVpn = connected && !paused;
    try {
      final client = HttpClient()
        ..connectionTimeout = const Duration(seconds: 15);
      final pingWatch = Stopwatch()..start();
      final pingReq = await client
          .getUrl(Uri.parse('https://www.cloudflare.com/cdn-cgi/trace'));
      final pingRes = await pingReq.close();
      await pingRes.drain<void>();
      pingWatch.stop();
      const bytes = 10000000;
      final watch = Stopwatch()..start();
      final request = await client.getUrl(Uri.parse(
          'https://speed.cloudflare.com/__down?bytes=$bytes'));
      final response = await request.close();
      var received = 0;
      await for (final chunk in response) {
        received += chunk.length;
        if (watch.elapsed > const Duration(seconds: 20)) break;
      }
      watch.stop();
      client.close(force: true);
      final speed = mbps(received, watch.elapsed);
      final text = t(
          '${viaVpn ? 'از مسیر VPN' : 'مستقیم (VPN وصل نیست)'}: '
              '${speed.toStringAsFixed(1)} Mbps · پینگ ${pingWatch.elapsedMilliseconds}ms · '
              '${formatBytes(received)} در ${(watch.elapsedMilliseconds / 1000).toStringAsFixed(1)} ثانیه',
          '${viaVpn ? 'Via VPN' : 'Direct (VPN off)'}: '
              '${speed.toStringAsFixed(1)} Mbps · ping ${pingWatch.elapsedMilliseconds}ms · '
              '${formatBytes(received)} in ${(watch.elapsedMilliseconds / 1000).toStringAsFixed(1)}s');
      _log('route speed test: $text');
      if (mounted) setState(() => speedResult = text);
    } catch (e) {
      _log('route speed test failed: $e');
      if (mounted) {
        setState(() => speedResult =
            t('تست سرعت ناموفق بود', 'Speed test failed'));
      }
    } finally {
      if (mounted) setState(() => speedTesting = false);
    }
  }

  Future<void> _pauseDialog() async {
    final minutes = await showDialog<int>(
      context: context,
      builder: (ctx) => AlertDialog(
        key: const ValueKey('pause-dialog'),
        title: Text(t('مکث VPN', 'Pause VPN')),
        content: Text(t(
            'در مدت مکث اینترنت مستقیم می‌رود و بعدش VPN خودش ادامه پیدا می‌کند.',
            'During the pause traffic goes direct; the VPN resumes by itself afterwards.')),
        actions: [
          for (final m in pauseMinuteOptions)
            TextButton(
              key: ValueKey('pause-$m'),
              onPressed: () => Navigator.pop(ctx, m),
              child: Text(t('$m دقیقه', '$m min')),
            ),
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: Text(t('انصراف', 'Cancel')),
          ),
        ],
      ),
    );
    if (minutes == null) return;
    try {
      final ok = await _logChannel
          .invokeMethod<bool>('pauseVpn', {'minutes': minutes});
      _log('pause vpn $minutes min -> $ok');
      if (ok == true && mounted) {
        setState(() {
          paused = true;
          pauseDeadlineMs = DateTime.now().millisecondsSinceEpoch +
              minutes * 60000;
        });
        _stopTrafficSampling();
        _snack('VPN برای $minutes دقیقه مکث شد',
            'VPN paused for $minutes minutes');
      } else {
        _snack('مکث ممکن نشد', 'Pause was not possible');
      }
    } catch (e) {
      _log('pause failed: $e');
    }
  }

  Future<void> _resumeVpn() async {
    try {
      final ok = await _logChannel.invokeMethod<bool>('resumeVpn');
      _log('resume vpn -> $ok');
      if (ok == true && mounted) {
        setState(() => paused = false);
        _startTrafficSampling();
        _snack('VPN ادامه پیدا کرد', 'VPN resumed');
      } else {
        _snack('ادامه ممکن نشد؛ دوباره وصل شو',
            'Resume failed; reconnect instead');
        _syncNativeState();
      }
    } catch (e) {
      _log('resume failed: $e');
    }
  }

  /// GPS spoof dialog: presets + manual coordinates, honest
  /// mock-app/permission guidance.
  Future<void> _openGpsDialog() async {
    final gps = (extras['gps'] as Map?) ?? const {};
    final lat = TextEditingController(
        text: (gps['lat'] as num?)?.toDouble().toString() ?? '');
    final lng = TextEditingController(
        text: (gps['lng'] as num?)?.toDouble().toString() ?? '');
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setLocal) => AlertDialog(
          key: const ValueKey('gps-dialog'),
          title: Text(t('جعل GPS', 'GPS spoofing')),
          content: SizedBox(
            width: 440,
            child: SingleChildScrollView(
              child: Column(mainAxisSize: MainAxisSize.min, children: [
                Text(
                  t('برای کارکردن، در گزینه‌های توسعه‌دهنده TipFree را «برنامه مکان ساختگی» انتخاب کن و اجازه مکان بده. بعد بقیه برنامه‌ها همین مختصات را می‌بینند.',
                      'Select TipFree as the mock-location app in Developer options and grant location permission; other apps will then see these coordinates.'),
                  style: TextStyle(fontSize: 12.5, color: tk.muted),
                ),
                const SizedBox(height: 8),
                Wrap(spacing: 8, runSpacing: 8, children: [
                  for (final preset in gpsPresets)
                    ActionChip(
                      label: Text(widget.fa ? preset.nameFa : preset.nameEn),
                      onPressed: () => setLocal(() {
                        lat.text = preset.lat.toString();
                        lng.text = preset.lng.toString();
                      }),
                    ),
                ]),
                TextField(
                    key: const ValueKey('gps-lat'),
                    controller: lat,
                    keyboardType: const TextInputType.numberWithOptions(
                        decimal: true, signed: true),
                    decoration: InputDecoration(
                        labelText: t('عرض جغرافیایی', 'Latitude'))),
                TextField(
                    key: const ValueKey('gps-lng'),
                    controller: lng,
                    keyboardType: const TextInputType.numberWithOptions(
                        decimal: true, signed: true),
                    decoration: InputDecoration(
                        labelText: t('طول جغرافیایی', 'Longitude'))),
              ]),
            ),
          ),
          actions: [
            TextButton(
              onPressed: () async {
                await _logChannel.invokeMethod<bool>(
                    'openDeveloperSettings');
              },
              child: Text(t('تنظیمات توسعه‌دهنده', 'Developer settings')),
            ),
            if (gps['active'] == true)
              TextButton(
                key: const ValueKey('gps-stop'),
                onPressed: () async {
                  await _logChannel
                      .invokeMethod<Map<dynamic, dynamic>>('gpsStop');
                  await _loadExtras();
                  if (ctx.mounted) Navigator.pop(ctx);
                  _snack('جعل GPS خاموش شد', 'GPS spoofing off');
                },
                child: Text(t('خاموش‌کردن', 'Turn off')),
              ),
            FilledButton(
              key: const ValueKey('gps-start'),
              onPressed: () async {
                final la = double.tryParse(lat.text.trim());
                final ln = double.tryParse(lng.text.trim());
                if (!validCoordinates(la, ln)) {
                  _snack('مختصات درست نیست', 'Invalid coordinates');
                  return;
                }
                final raw = await _logChannel
                    .invokeMethod<Map<dynamic, dynamic>>(
                        'gpsStart', {'lat': la, 'lng': ln});
                final ok = raw?['ok'] == true;
                final error = raw?['error']?.toString();
                _log('gps spoof start $la,$ln ok=$ok error=$error');
                await _loadExtras();
                if (!ctx.mounted) return;
                if (ok) {
                  Navigator.pop(ctx);
                  _snack('جعل GPS فعال شد', 'GPS spoofing active');
                } else {
                  _snack(
                      error == 'mock-app-not-selected'
                          ? 'اول TipFree را برنامه مکان ساختگی انتخاب کن'
                          : error == 'permission'
                              ? 'اجازه مکان لازم است'
                              : 'جعل GPS فعال نشد',
                      error == 'mock-app-not-selected'
                          ? 'Select TipFree as mock-location app first'
                          : error == 'permission'
                              ? 'Location permission needed'
                              : 'GPS spoofing failed');
                }
              },
              child: Text(t('فعال‌کردن', 'Activate')),
            ),
          ],
        ),
      ),
    );
  }

  /// Settings extras card: LAN share, tracker blocklist, boot
  /// auto-connect, GPS, speed test, monthly ledger.
  Widget _extrasCard() {
    final lan = (extras['lan'] as Map?) ?? const {};
    final gps = (extras['gps'] as Map?) ?? const {};
    final traffic = (extras['traffic'] as Map?) ?? const {};
    final monthRx = (traffic['monthRx'] as num?)?.toInt() ?? 0;
    final monthTx = (traffic['monthTx'] as num?)?.toInt() ?? 0;
    final months = (traffic['months'] as List?) ?? const [];
    return _glassCard(
      key: const ValueKey('extras-card'),
      glow: tk.accent,
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        _groupTitle(Icons.extension_outlined,
            t('امکانات بیشتر', 'More features')),
        SwitchListTile(
          key: const ValueKey('lan-share-toggle'),
          contentPadding: EdgeInsets.zero,
          title: Text(t('اشتراک LAN', 'LAN sharing'),
              style:
                  TextStyle(fontWeight: FontWeight.w700, color: tk.text)),
          subtitle: Text(
            extras['lanShare'] == true
                ? t('دستگاه‌های همین وای‌فای با پروکسی ${lan['address'] ?? '—'}:${lan['port'] ?? 18080} از VPN تو استفاده می‌کنند (SOCKS5 یا HTTP). هرکس در این شبکه آدرس را بداند می‌تواند وصل شود.',
                    'Devices on this Wi-Fi can use your VPN via proxy ${lan['address'] ?? '—'}:${lan['port'] ?? 18080} (SOCKS5 or HTTP). Anyone on the network who knows the address can connect.')
                : t('VPN را با بقیه دستگاه‌های وای‌فای به اشتراک بگذار.',
                    'Share the VPN with other Wi-Fi devices.'),
            style: TextStyle(fontSize: 12.5, color: tk.muted),
          ),
          value: extras['lanShare'] == true,
          onChanged: (v) => _setExtra('setLanShare', v),
        ),
        SwitchListTile(
          key: const ValueKey('tracker-toggle'),
          contentPadding: EdgeInsets.zero,
          title: Text(t('بلاک‌لیست ردیاب', 'Tracker blocklist'),
              style:
                  TextStyle(fontWeight: FontWeight.w700, color: tk.text)),
          subtitle: Text(
            t('${extras['trackerDomains'] ?? ''} دامنه ردیاب و تبلیغاتی در موتور Xray بسته می‌شود.',
                '${extras['trackerDomains'] ?? ''} tracker/ad domains are blocked on the Xray engine.'),
            style: TextStyle(fontSize: 12.5, color: tk.muted),
          ),
          value: extras['trackerBlock'] == true,
          onChanged: (v) => _setExtra('setTrackerBlock', v),
        ),
        SwitchListTile(
          key: const ValueKey('boot-toggle'),
          contentPadding: EdgeInsets.zero,
          title: Text(t('اتصال خودکار بعد از بوت', 'Auto-connect on boot'),
              style:
                  TextStyle(fontWeight: FontWeight.w700, color: tk.text)),
          subtitle: Text(
            t('بعد از روشن‌شدن گوشی، اتصال خودکار شروع می‌شود یا اعلان اتصال می‌آید.',
                'After the phone boots, connecting starts automatically or a connect notification appears.'),
            style: TextStyle(fontSize: 12.5, color: tk.muted),
          ),
          value: extras['bootConnect'] == true,
          onChanged: (v) => _setExtra('setBootConnect', v),
        ),
        const SizedBox(height: 8),
        Wrap(spacing: 8, runSpacing: 8, children: [
          FilledButton.tonalIcon(
            key: const ValueKey('gps-open'),
            onPressed: _openGpsDialog,
            icon: const Icon(Icons.gps_fixed, size: 18),
            label: Text(gps['active'] == true
                ? t('جعل GPS فعال است', 'GPS spoofing on')
                : t('جعل GPS', 'GPS spoofing')),
          ),
          FilledButton.tonalIcon(
            key: const ValueKey('speed-test-settings'),
            onPressed: speedTesting ? null : _runSpeedTest,
            icon: const Icon(Icons.speed, size: 18),
            label: Text(t('تست سرعت مسیر', 'Route speed test')),
          ),
          FilledButton.tonalIcon(
            key: const ValueKey('auto-config'),
            onPressed: _autoFetchConfigs,
            icon: const Icon(Icons.cloud_download_outlined, size: 18),
            label: Text(t('دریافت خودکار کانفیگ', 'Auto-fetch configs')),
          ),
        ]),
        if (speedResult.isNotEmpty) ...[
          const SizedBox(height: 8),
          Text(speedResult,
              style: TextStyle(
                  fontSize: 12.5,
                  fontWeight: FontWeight.w700,
                  color: tk.accent)),
        ],
        const SizedBox(height: 16),
        _groupTitle(Icons.receipt_long_outlined,
            t('دفتر ترافیک ماهانه', 'Monthly traffic ledger')),
        Text(
          t('این ماه (${traffic['month'] ?? ''}): دریافت ${formatBytes(monthRx)} · ارسال ${formatBytes(monthTx)}',
              'This month (${traffic['month'] ?? ''}): down ${formatBytes(monthRx)} · up ${formatBytes(monthTx)}'),
          key: const ValueKey('traffic-ledger'),
          style: TextStyle(
              fontSize: 13, fontWeight: FontWeight.w700, color: tk.text),
        ),
        for (final m in months.skip(1))
          Text(
            '${(m as Map)['month']}: ↓ ${formatBytes((m['rx'] as num?)?.toInt() ?? 0)} · ↑ ${formatBytes((m['tx'] as num?)?.toInt() ?? 0)}',
            style: TextStyle(fontSize: 12.5, color: tk.muted),
          ),
        Text(
          t('تایل تنظیمات سریع و ویجت صفحه اصلی هم از همین وضعیت واقعی خوانده می‌شوند؛ تایل را از ویرایش تایل‌های اندروید اضافه کن.',
              'The Quick Settings tile and home widget read this same real state; add the tile from Android tile editing.'),
          style: TextStyle(fontSize: 12.5, color: tk.muted),
        ),
      ]),
    );
  }

  /// SNI Scanner: real TLS handshakes ranked by time; tapping a
  /// result saves it as the PoW/Direct MASQUE SNI.
  Future<void> _loadPowSni() async {
    try {
      final sni = await _logChannel.invokeMethod<String>('getPowSni');
      if (mounted && sni != null && sni.isNotEmpty) {
        setState(() => powSni = sni);
      }
    } catch (_) {
      // No native SNI store on this platform.
    }
  }

  /// PoW settings row target: current SNI + country lock, with the
  /// SNI scanner and the full country picker one tap away.
  Future<void> _openPowSettings() async {
    await _loadPowSni();
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        key: const ValueKey('pow-settings-dialog'),
        title: Text(t('تنظیمات PoW', 'PoW settings')),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              '${t('SNI فعلی', 'Current SNI')}: ${powSni ?? '—'}\n'
              '${t('قفل کشور', 'Country lock')}: ${lock ?? t('بدون قفل', 'no lock')}',
              style: TextStyle(fontSize: 13.5, height: 1.8, color: tk.text),
            ),
            const SizedBox(height: 12),
            Wrap(spacing: 8, runSpacing: 8, children: [
              _gradPill(t('اسکنر SNI', 'SNI Scanner'),
                  key: const ValueKey('pow-open-sni-scanner'),
                  icon: Icons.radar,
                  onTap: () {
                    Navigator.pop(ctx);
                    _openSniScanner();
                  }),
              _gradPill(t('انتخاب کشور', 'Choose country'),
                  key: const ValueKey('pow-open-country'),
                  alt: true,
                  icon: Icons.public,
                  onTap: () {
                    Navigator.pop(ctx);
                    _pickCountry();
                  }),
            ]),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: Text(t('بستن', 'Close')),
          ),
        ],
      ),
    );
  }

  Future<void> _openSniScanner() async {
    var scanning = true;
    var started = false;
    List<dynamic> results = [];
    String? currentSni;
    try {
      currentSni = await _logChannel.invokeMethod<String>('getPowSni');
    } catch (_) {}
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(builder: (ctx, setLocal) {
        if (!started) {
          started = true;
          WidgetsBinding.instance.addPostFrameCallback((_) async {
            List<dynamic> r = [];
            try {
              r = await _logChannel
                      .invokeMethod<List<dynamic>>('sniScan') ??
                  [];
            } catch (e) {
              _log('sni scan failed: $e');
            }
            if (!ctx.mounted) return;
            setLocal(() {
              scanning = false;
              results = r;
            });
            _log('sni scan done results=${r.length} '
                'ok=${r.where((e) => (e as Map)['ok'] == true).length}');
          });
        }
        return AlertDialog(
          key: const ValueKey('sni-dialog'),
          title: Text(t('اسکنر SNI', 'SNI Scanner')),
          content: SizedBox(
            width: 420,
            height: 460,
            child: scanning
                ? Column(mainAxisSize: MainAxisSize.min, children: [
                    const LinearProgressIndicator(),
                    const SizedBox(height: 12),
                    Text(t('در حال تست واقعی SNIها…',
                        'Probing SNIs for real…')),
                  ])
                : ListView.builder(
                    itemCount: results.length,
                    itemBuilder: (_, i) {
                      final m = results[i] as Map;
                      final sni = m['sni'].toString();
                      final ok = m['ok'] == true;
                      return ListTile(
                        key: ValueKey('sni-$sni'),
                        leading: Icon(
                            ok ? Icons.check_circle : Icons.cancel,
                            color: ok ? Colors.green : tk.muted),
                        title: Text(sni),
                        subtitle: Text(ok
                            ? '${m['ms']} ms${sni == currentSni ? ' · ${t('فعلی', 'current')}' : ''}'
                            : t('جواب نداد', 'no answer')),
                        onTap: ok
                            ? () async {
                                final saved = await _logChannel
                                    .invokeMethod<bool>(
                                        'setPowSni', {'sni': sni});
                                if (!ctx.mounted) return;
                                setLocal(() => currentSni = sni);
                                if (mounted) setState(() => powSni = sni);
                                _log('pow sni set $sni ok=$saved');
                                _snack('SNI ذخیره شد: $sni',
                                    'SNI saved: $sni');
                              }
                            : null,
                      );
                    },
                  ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(ctx),
              child: Text(t('بستن', 'Close')),
            ),
          ],
        );
      }),
    );
  }

  Future<void> _openSupport() async {
    final operator = await _operatorName();
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) => AlertDialog(
        key: const ValueKey('support-dialog'),
        title: Text(t('پشتیبانی TipsTopNetwork', 'TipsTopNetwork support')),
        content: Text(
          '${t('نسخه', 'Version')}: $currentVersion+$currentVersionCode\n'
          '${t('اپراتور', 'Operator')}: ${operator.isEmpty ? t('نامشخص', 'unknown') : operator}\n\n'
          '${t('اگر اتصال مشکل دارد، از تب فعالیت لاگ کامل را کپی یا ذخیره کن و بفرست؛ لاگ اطلاعات حساس را خودش پاک می‌کند. موتورها: Xray و TIP PoW و TIP Direct و Tor و Geph و Clean IP و GameDNS؛ Auto بر اساس کیفیت واقعی انتخاب می‌کند.',
              'If connecting fails, copy or save the full log from the Activity tab and send it; the log redacts sensitive data itself. Engines: Xray, TIP PoW, TIP Direct, Tor, Geph, Clean IP and GameDNS; Auto picks by real quality.')}',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx),
            child: Text(t('بستن', 'Close')),
          ),
        ],
      ),
    );
  }

  Future<void> _pickSplitApps() async {
    // Always re-read the saved selection from native storage:
    // after closing/reopening the app the picker must show what
    // was actually persisted, not a stale in-memory copy.
    await _loadSplitKill();
    if (!mounted) return;
    List<dynamic> apps = [];
    try {
      apps = await _logChannel
              .invokeMethod<List<dynamic>>('listSplitCandidates') ??
          [];
    } catch (e) {
      _log('split candidates failed: $e');
    }
    if (!mounted) return;
    final selected = {...splitSelection};
    var query = '';
    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setLocal) {
          final filtered = apps.where((a) {
            final m = a as Map;
            return query.isEmpty ||
                m['name'].toString().toLowerCase().contains(query) ||
                m['id'].toString().toLowerCase().contains(query);
          }).toList();
          return AlertDialog(
            title: Text(t('برنامه‌های بیرون از VPN',
                'Apps outside the VPN (split tunneling)')),
            content: SizedBox(
              width: 420,
              height: 480,
              child: Column(
                children: [
                  TextField(
                    key: const ValueKey('split-search'),
                    decoration: InputDecoration(
                      hintText: t('جستجو…', 'Search…'),
                      prefixIcon: const Icon(Icons.search),
                    ),
                    onChanged: (v) =>
                        setLocal(() => query = v.trim().toLowerCase()),
                  ),
                  const SizedBox(height: 8),
                  Expanded(
                    child: ListView.builder(
                      itemCount: filtered.length,
                      itemBuilder: (_, i) {
                        final m = filtered[i] as Map;
                        final id = m['id'].toString();
                        final icon = m['icon']?.toString();
                        return CheckboxListTile(
                          key: ValueKey('split-$id'),
                          value: selected.contains(id),
                          secondary: icon != null && icon.isNotEmpty
                              ? Image.memory(base64Decode(icon),
                                  width: 36, height: 36)
                              : const Icon(Icons.apps),
                          title: Text(m['name'].toString()),
                          subtitle: Text(id,
                              maxLines: 1, overflow: TextOverflow.ellipsis),
                          onChanged: (v) => setLocal(() {
                            if (v == true) {
                              selected.add(id);
                            } else {
                              selected.remove(id);
                            }
                          }),
                        );
                      },
                    ),
                  ),
                ],
              ),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(ctx),
                child: Text(t('انصراف', 'Cancel')),
              ),
              FilledButton(
                key: const ValueKey('split-save'),
                onPressed: () async {
                  final ok = await _logChannel.invokeMethod<bool>(
                      'setSplitSelection',
                      {'packages': selected.toList()});
                  // Read back from durable storage and only claim
                  // saved when it matches exactly (Armin,
                  // 2026-12-20: selection did not persist).
                  final back = await _logChannel
                      .invokeMethod<List<dynamic>>('getSplitSelection');
                  final backSet =
                      (back ?? []).map((e) => e.toString()).toSet();
                  if (!mounted) return;
                  final verified = ok == true &&
                      backSet.length == selected.length &&
                      backSet.containsAll(selected);
                  setState(() => splitSelection = backSet);
                  _log('split selection save ok=$ok verified=$verified '
                      'apps=${backSet.length}');
                  if (ctx.mounted) Navigator.pop(ctx);
                  if (verified) {
                    _snack(
                        'ذخیره شد و روی اتصال فعلی هم اعمال شد؛ بعد بستن و باز کردن برنامه هم می‌ماند',
                        'Saved and applied to the current connection; it survives closing the app');
                  } else {
                    _snack('ذخیره انتخاب برنامه‌ها ناموفق بود؛ دوباره تلاش کن',
                        'Saving the app selection failed; please retry');
                  }
                },
                child: Text(t('ذخیره', 'Save')),
              ),
            ],
          );
        },
      ),
    );
  }

  Widget _settingsTab() {
    // Approved preview settings (3.0.26): three glass cards —
    // امنیت و عبور / موتورها و ابزارها / زبان و ظاهر — with the
    // update card first (never lost) and extras in the same frame.
    final themeChips = <(ShellThemeMode, String)>[
      (ShellThemeMode.light, t('روشن', 'Light')),
      (ShellThemeMode.dark, t('تیره', 'Dark')),
      (ShellThemeMode.system, t('سیستم', 'System')),
      (ShellThemeMode.black, t('مشکی', 'Black')),
    ];
    return _page([
      _updateCard(),
      const SizedBox(height: 16),
      _glassCard(
        key: const ValueKey('settings-security-card'),
        glow: tk.green,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _cardTitle(t('امنیت و عبور', 'Security & bypass')),
            _previewRow(
              title: 'Kill Switch',
              subtitle: t(
                  'موقع اتصال اینترنت بقیه برنامه‌ها بسته؛ فقط موتورها عبور می‌کنند',
                  'While connecting, other apps stay sealed; only the engines pass'),
              trailing: Switch(
                key: const ValueKey('kill-switch-toggle'),
                value: killSwitch,
                activeThumbColor: Colors.white,
                activeTrackColor: const Color(0xFF22C55E),
                onChanged: (v) async {
                  await _logChannel
                      .invokeMethod<void>('setKillSwitch', {'on': v});
                  if (!mounted) return;
                  setState(() {
                    killSwitch = v;
                    if (!v) killBlocking = false;
                  });
                  _log('kill switch ${v ? 'on' : 'off'}');
                },
              ),
            ),
            if (killBlocking)
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Text(
                  t('همین حالا Kill Switch اینترنت را بسته است.',
                      'Kill Switch is blocking internet right now.'),
                  style: TextStyle(
                      fontSize: 12.5,
                      color: tk.accent,
                      fontWeight: FontWeight.w700),
                ),
              ),
            _previewRow(
              title: t('انتخاب برنامه عبور مستقیم', 'Direct-bypass apps'),
              subtitle: t(
                  '${splitSelection.length} برنامه انتخاب شده · ذخیره قطعی و اعمال زنده',
                  '${splitSelection.length} apps selected · saved durably, applied live'),
              trailing: _gradPill(t('انتخاب', 'Choose'),
                  key: const ValueKey('split-pick'),
                  onTap: _pickSplitApps),
            ),
            _previewRow(
              title: t('مدیریت باتری', 'Battery management'),
              subtitle: t('راهنمای MIUI/HyperOS و شروع خودکار',
                  'MIUI/HyperOS guide and autostart'),
              trailing: _gradPill(t('باز کن', 'Open'),
                  key: const ValueKey('battery-settings'),
                  onTap: () async {
                    await _logChannel
                        .invokeMethod<bool>('openBatterySettings');
                    await _logChannel
                        .invokeMethod<bool>('requestNotificationPermission');
                  }),
              last: true,
            ),
            const SizedBox(height: 8),
            Text(
              t('راهنمای باتری MIUI/HyperOS: تنظیمات ← برنامه‌ها ← TipFree ← باتری ← «بدون محدودیت» و روشن‌کردن «شروع خودکار»؛ وگرنه شیائومی ممکن است برنامه را وسط کار ببندد. اجباری نیست، ولی برای وصل‌ماندن VPN پیشنهاد می‌شود.',
                  'MIUI/HyperOS battery guide: Settings → Apps → TipFree → Battery → No restrictions, and enable Autostart; otherwise Xiaomi may kill the app mid-work. Optional, but recommended to stay connected.'),
              style: TextStyle(fontSize: 12.5, color: tk.muted),
            ),
          ],
        ),
      ),
      const SizedBox(height: 16),
      _glassCard(
        key: const ValueKey('settings-engines-card'),
        glow: tk.accent,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _cardTitle(t('موتورها و ابزارها', 'Engines & tools')),
            _previewRow(
              title: t('کانفیگ‌های Xray', 'Xray configs'),
              subtitle: t('vless/vmess/trojan/ss یا لینک اشتراک',
                  'vless/vmess/trojan/ss or a subscription link'),
              trailing: _gradPill(t('ویرایش', 'Edit'),
                  key: const ValueKey('xray-profiles'),
                  onTap: _openXrayProfiles),
            ),
            _previewRow(
              title: t('اسکنر SNI', 'SNI Scanner'),
              subtitle: t('تست TLS واقعی و ذخیره بهترین SNI برای PoW/Direct',
                  'Real TLS probes; saves the best SNI for PoW/Direct'),
              trailing: _gradPill(t('اسکن', 'Scan'),
                  key: const ValueKey('sni-scanner'),
                  onTap: _openSniScanner),
            ),
            _previewRow(
              title: t('تنظیمات PoW', 'PoW settings'),
              subtitle: t(
                  'SNI فعلی: ${powSni ?? '—'} · قفل کشور ${lock ?? 'بدون قفل'}',
                  'Current SNI: ${powSni ?? '—'} · country lock ${lock ?? 'none'}'),
              trailing: _gradPill(t('تنظیم', 'Tune'),
                  key: const ValueKey('pow-settings'),
                  onTap: _openPowSettings),
            ),
            _previewRow(
              title: t('جادوی اتصال', 'Connection magic'),
              subtitle: t('پروب واقعی و پیشنهاد اتصال',
                  'Real probe and a connect suggestion'),
              trailing: _gradPill(t('جادو', 'Magic'),
                  key: const ValueKey('wizard-open'),
                  alt: true,
                  onTap: _openWizard),
            ),
            _previewRow(
              title: t('گزارش تشخیصی برای آنا',
                  'Diagnostic report for Ana'),
              subtitle: t(
                  'نسخه و هسته و دستگاه، آخرین اقدام‌ها و خطا، شبکه و خروجی و پینگ، تنظیمات بی‌راز، خودآزمایی زنده و شمارش کانفیگ‌ها؛ با یک لمس کپی می‌شود',
                  'Version, cores and device, recent actions and error, network, exit and ping, secret-free settings, live self-test and config counts; one tap copies it'),
              trailing: _gradPill(
                  diagnosticBusy
                      ? t('در حال ساختن…', 'Building…')
                      : t('کپی گزارش', 'Copy report'),
                  key: const ValueKey('settings-diagnostic-copy'),
                  icon: Icons.medical_information_outlined,
                  onTap: diagnosticBusy ? null : _copyDiagnostic),
            ),
            _previewRow(
              title: t('ذخیره گزارش تشخیصی', 'Save diagnostic report'),
              subtitle: t('همان گزارش کامل، به‌صورت فایل متنی',
                  'The same full report as a text file'),
              trailing: _gradPill(t('ذخیره گزارش', 'Save report'),
                  key: const ValueKey('settings-diagnostic-save'),
                  alt: true,
                  icon: Icons.save_alt_outlined,
                  onTap: diagnosticBusy ? null : _saveDiagnostic),
            ),
            _previewRow(
              title: t('پشتیبانی', 'Support'),
              subtitle: t('نسخه، اپراتور و راهنمای ارسال لاگ',
                  'Version, operator and how to send the log'),
              trailing: _gradPill(t('پشتیبانی', 'Support'),
                  key: const ValueKey('support-open'),
                  alt: true,
                  onTap: _openSupport),
              last: true,
            ),
          ],
        ),
      ),
      const SizedBox(height: 16),
      _glassCard(
        key: const ValueKey('settings-language-card'),
        glow: const Color(0xFF7C3AED),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _cardTitle(t('زبان و ظاهر', 'Language & appearance')),
            Wrap(spacing: 6, runSpacing: 6, children: [
              _previewChip('فارسی',
                  key: const ValueKey('lang-chip-fa'),
                  selected: widget.fa,
                  onTap: () => widget.onSetLang(true)),
              _previewChip('English',
                  key: const ValueKey('lang-chip-en'),
                  selected: !widget.fa,
                  onTap: () => widget.onSetLang(false)),
              for (final (mode, label) in themeChips)
                _previewChip(label,
                    key: ValueKey('theme-chip-${mode.name}'),
                    selected: widget.themeMode == mode,
                    onTap: () => widget.onThemeModeChanged(mode)),
            ]),
            const SizedBox(height: 6),
            InkWell(
              key: const ValueKey('theme-mode-row'),
              onTap: _pickThemeMode,
              borderRadius: BorderRadius.circular(14),
              child: Padding(
                padding: const EdgeInsets.symmetric(vertical: 10),
                child: Row(
                  children: [
                    Icon(Icons.auto_awesome_outlined,
                        size: 22, color: tk.accent),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(t('حالت پوسته', 'Theme mode'),
                              style: TextStyle(
                                  fontWeight: FontWeight.w700, color: tk.text)),
                          const SizedBox(height: 2),
                          Text(_themeModeLabel(widget.themeMode),
                              key: const ValueKey('theme-mode-value'),
                              style:
                                  TextStyle(fontSize: 12.5, color: tk.muted)),
                        ],
                      ),
                    ),
                    Icon(widget.fa ? Icons.chevron_left : Icons.chevron_right,
                        color: tk.muted),
                  ],
                ),
              ),
            ),
            _previewRow(
              title: t('قفل کشور', 'Country lock'),
              subtitle: lock == null
                  ? t('خودکار (بدون قفل)', 'Automatic (no lock)')
                  : _countryName(lock),
              trailing: _gradPill(t('انتخاب', 'Choose'),
                  key: const ValueKey('settings-country-lock'),
                  icon: Icons.public,
                  onTap: _pickCountry),
              last: true,
            ),
          ],
        ),
      ),
      const SizedBox(height: 16),
      _extrasCard(),
    ]);
  }

  Widget _changelogTab() {
    final items = widget.fa
        ? const [
            'نسخه 3.0.33: اتصال TIP PoW مثل نسخه اصلی سریع شد؛ اسکن دیگه همه ۲۸۸ مسیر رو کامل نمی‌چرخه، اولین مسیر سالم با سه نمونه تأیید می‌شه و همون لحظه اتصال شروع می‌شه، مسیر سالم کش می‌شه و دفعه بعد اول امتحان می‌شه و کش کهنه پاک می‌شه. انتخاب پروتکل Psiphon بومی و یک‌مرحله‌ای شد با رقابت هم‌زمان همه پروتکل‌ها، بدون ری‌استارت استراتژی دوم. اثبات بعد از TUN هم قطع لحظه‌ای تونل رو رد می‌کنه و دوباره امتحان می‌کنه.\nنسخه 3.0.32: هسته Direct/PoW دیگه قبل از آماده‌شدن کشته نمی‌شه؛ شروع اول بودجه واقعی بلوغ می‌گیره و پروب ناموفق تا پایان مهلت روی همان هسته دوباره امتحان می‌شه، کش endpoint مسموم پاک می‌شه و اسکن WARP بین موتورهای Auto مشترک شد. GameDNS با دامنه و از DNS بازی خودش اثبات می‌شه، نه IP مستقیم فیلترشده. خودآزمایی گزارش تشخیصی صادقانه می‌گه پروبش مسیر مستقیم زیر تونله و وضعیت VPN واقعی خوانده می‌شه. Tor کند هم کاربر را معطل PoW مرده نگه نمی‌دارد.\nنسخه 3.0.31: دکمه «گزارش تشخیصی برای آنا» در تب فعالیت و تنظیمات آمد؛ با یک لمس گزارش کامل کپی یا ذخیره می‌شود: نسخه برنامه و هسته‌ها، دستگاه و سیستم‌عامل، آخرین اقدام‌ها و نقطه گیر، کد و متن آخرین خطا، وضعیت شبکه و IP خروجی و پینگ، تنظیمات با راز پوشیده، نتیجه خودآزمایی زنده، تعداد و پروتکل کانفیگ‌ها بدون راز و ساعت دقیق همه اتفاق‌ها.\nنسخه 3.0.30: علت وصل‌نشدن TIP PoW از ریشه درست شد؛ کتابخانه نیتیو Psiphon در بسته‌بندی حذف شده بود و کلاسش بدون ثبت نیتیو می‌مرد، حالا با اسم خودش libgopsi کنار کتابخانه Xray هست و هر پروسس کتابخانه خودش را بار می‌کند، استراتژی دوم Psiphon در پروسس تازه اجرا می‌شود و خطای هر دو استراتژی در لاگ می‌ماند. مسیرهای مرده WARP هم سریع‌تر رها می‌شوند تا PoW در مسابقه Auto شانس واقعی داشته باشد.\nنسخه 3.0.29: سپر ایمنی گوگل هنگام نصب کمتر گیر می‌دهد؛ مجوز نصب پکیج و نصب داخلی آپدیت حذف شد و دانلود آپدیت اندروید از لینک رسمی درایو در مرورگر باز می‌شود، موقعیت تقریبی اضافی حذف شد و پشتیبان‌گیری و ترافیک بدون رمز بسته شد.\nنسخه 3.0.28: قفل کشور Tor از ریشه درست شد؛ کد کشور با حروف کوچک به Tor داده می‌شود، قفل روی دیمن زنده دوباره اعمال و مدارهای از پیش ساخته‌شده بسته می‌شوند تا خروجی واقعاً کشور قفل‌شده باشد. برای همه لوکیشن‌ها مدار تازه اضافه شد: اگه اثبات خروجی کشور اشتباه یا نامشخص بود، Tor مدار تازه می‌سازد و چند بار دوباره امتحان می‌کند تا خروجی واقعی ثابت شود یا صادقانه رد شود. مسیرهای تازه PoW برای همه قفل‌ها: اسکن تازه با endpoint و SNI چرخیده، peer مرده کنار گذاشته می‌شود، مسیر مرده سریع رها و مسیر بعدی امتحان می‌شود و لایه WARP تا سه دور تازه می‌گیرد. گیر bootstrap زودتر رها می‌شود و دسته پل بعدی سریع‌تر شروع می‌شود. پنجره مسابقه Auto هم Tor آماده را وقتی مسیرهای PoW یکی‌یکی می‌میرند بی‌جهت معطل نمی‌کند.\nنسخه 3.0.26: ظاهر برنامه دقیقاً به پیش‌نمایش تأییدشده رسید: کارت موتورها با گرید دو ستونه هر ۸ موتور و حاشیه نارنجی انتخاب، دیسک آبی ثابت با متن وضعیت و موتور و قفل/خروجی و پینگ داخلش و هاله سه‌حالته بدون برچسب، کارت قفل کشور با چیپ‌های درجا، چک‌لیست پنج‌مرحله‌ای اتصال از داده واقعی قدم‌ها، کارت جادوی اتصال روی خانه با پروب واقعی و دکمه اتصال با پیشنهاد، تنظیمات سه‌کارته پیش‌نمایش با ردیف تنظیمات PoW و چیپ زبان/ظاهر و دکمه‌های قرصی گرادیانی، لاگ فعالیت روی خانه در حالت وصل، سربرگ یک‌ردیفه لوگو و TipsTopNetwork و قرص نارنجی TipFree، تیره سرمه‌ای به بنفش و کارت شیشه‌ای بلوردار با شعاع ۲۴، و ذخیره زبان انتخابی بعد بستن برنامه. همه امکانات نسخه قبل سر جایشان ماندند.\nنسخه 3.0.25: همه امکانات باقی‌مانده اضافه شد: واردکردن کانفیگ Xray با QR و فایل و اشتراک‌گذاری، دریافت خودکار کانفیگ با کلید ECH، سازنده کانفیگ، تست سرعت مسیر و گراف زنده ترافیک، جعل GPS، اشتراک LAN، تایل تنظیمات سریع، ویجت، دفتر ترافیک ماهانه، بلاک‌لیست ردیاب، اتصال خودکار بعد از بوت و مکث/ادامه.\nنسخه 3.0.25: نسخه تمیز لغو شد و همه موتورها برگشتند: Xray و TIP Direct و Clean IP و GameDNS کنار TIP PoW و Tor و Geph. اسکن WARP گسترده و چندزیرشبکه شد، اسکنر SNI و کانفیگ Xray و اشتراک و پشتیبانی و تشخیص اپراتور اضافه شد. سه ایراد از ریشه درست شد. Kill Switch روشن دیگر Auto را خراب نمی‌کند: موقع اتصال اینترنت بقیه برنامه‌ها بسته می‌ماند ولی فقط خود برنامه و موتورها (اسکن و WARP زیر PoW و Psiphon و Tor و Geph) عبور می‌کنند، DNS موتورها از DNS واقعی شبکه می‌رود نه آدرس جعلی، و لغو یا شکست اتصال هم اینترنت را بسته نگه می‌دارد تا نشت نشود. انتخاب برنامه‌های عبور مستقیم واقعاً ذخیره می‌شود، بعد بستن و باز کردن برنامه می‌ماند و همان لحظه روی اتصال فعلی اعمال می‌شود. راهنمای جادویی بر اساس تست واقعی DNS و trace و HTTPS پیشنهاد می‌دهد، نه یک جواب ثابت. در Auto دیگر Tor فقط چون زودتر رسید برنده نمی‌شود؛ کیفیت واقعی (پینگ و کلاس سرعت موتور) معیار است و PoW سالم فرصت محدود دارد تا برنده شود. لایه WARP مسیر مرده را سریع رها می‌کند، peer و SNI را متنوع امتحان می‌کند و یک بار با اسکن تازه دوباره تلاش می‌کند؛ اثبات دامنه‌ای بعد TUN هم با چند میزبان و تلاش دوباره انجام می‌شود تا یک خطای گذرا اتصال سالم را رد نکند.\nنسخه 3.0.24: ارور نصب روی نسخه قبلی از ریشه درست شد؛ هر سه فایل نصب (یونیورسال و ۶۴بیتی و ۳۲بیتی) حالا یک کد نسخه یکسان و بالاتر از همه نسخه‌های قبلی دارند و با همان امضای همیشگی روی نسخه نصب‌شده نصب می‌شوند، بدون حذف برنامه.\nنسخه 3.0.23: شماره نسخه لاگ و آپدیت با نسخه واقعی یکی شد. لایه WARP زیر PoW مثل ویندوز شد: لیست لبه‌های تمیز اسکن به هسته داده می‌شود، ابفاسکیشن دوباره تلاش می‌شود و مسیرها روی peerهای متفاوت پخش می‌شوند تا یک peer مرده همه بودجه را نخورد. Tor سریع‌تر بالا می‌آید: دسته اول فقط سریع‌ترین پل‌های زنده و دسته گیرکرده زودتر رها می‌شود.\nنسخه 3.0.22: طراحی پریمیوم تازه با دیسک برآمده و سایه‌دار و کارت‌های شیشه‌ای، روشن و تیره و فارسی و انگلیسی کامل. لغو اتصال وسط وصل‌شدن فوری شد و تعویض موتور وسط اتصال ممکن شد. Auto فقط بعد از اثبات واقعی دامنه‌ای داخل تونل وصل اعلام می‌شود و تا آن لحظه موتور پشتیبان نگه داشته می‌شود؛ اگر اثبات رد شود خودش به پشتیبان برمی‌گردد. نسخه تمیز شد: فقط Auto و TIP PoW و Tor+WebTunnel و Geph ماندند و TIP Direct و Clean IP و GameDNS حذف شدند؛ Auto فقط بین همین سه موتور انتخاب می‌کند.\nنسخه 3.0.21: حلقه آپدیت ویندوز اصلاح شد؛ نسخه هر پلتفرم جدا خوانده می‌شود و Setup ویندوز 3.0.21 هم منتشر شد تا آپدیت از 3.0.20 واقعاً انجام شود و تکرار نشود. کرش بستن سوکت Tor بعد از بالا آمدن TUN از ریشه اصلاح شد؛ نخ relay دیگه با SocketException برنامه رو نمی‌کشه. Clean IP و GameDNS واقعی شدن: Clean IP اسکن تمیز و اتصال از هسته WARP با اثبات ترافیک و کشور از مسیر خودش و TUN؛ GameDNS اسکن واقعی سرورهای DNS بازی، انتخاب سریع‌ترین و TUN با همان DNS، بدون عوض‌کردن کشور خروجی. Geph رایگان هم اگه خروجی کشور قفل‌شده رو نداشته باشه کشورهای موجود رو روشن نشون می‌ده.\nنسخه 3.0.20: اسم نمایشی برنامه TipFree شد (برند TipsTopNetwork و لوگوی واحد سر جاشونن و آپدیت روی نسخه قبلی نصب می‌شه). موتور Geph واقعی شد؛ حساب رایگان خودش ساخته می‌شه، خروجی‌های واقعی اسکن و سبک‌ترین خروجی مجاز انتخاب می‌شه و کشور خروجی از مسیر خودش ثابت می‌شه. Auto دیگه با Tor کند برنده نمی‌شه وقتی PoW سالم سریع‌تر در راهه؛ کم‌پینگ‌ترین اثبات‌شده برنده‌ست. شمارنده اسکن 96/48 درست شد، بسته‌شدن وسط کار Tor با سقف سشن و لاگ کرش قابل‌مشاهده اصلاح شد و آپدیت ویندوز دیگه فایل اندروید رو دانلود نمی‌کنه؛ Setup ویندوز رو از Drive می‌گیره، بررسی می‌کنه و اجرا می‌کنه. Split tunneling آمد: برنامه‌های تیک‌خورده مستقیم می‌روند و بقیه از VPN (ویندوز هم با انتخاب برنامه/پروسس). Kill Switch هم آمد تا قطع VPN نشت مستقیم ندهد و بستن برنامه از اخیرها VPN را قطع نمی‌کند؛ اعلان دائمی با دکمه قطع دارد.\nنسخه 3.0.19: استراتژی اتصال ویندوز به‌روز شد: کانفیگ هسته ویندوز درست شد تا PoW همان اول با فیلد ناشناخته رد نشود، Tor هر دسته پوشه جدا دارد تا پروسس مانده قفلش نکند و تونل کل دستگاه ویندوز با TUN واقعی و DNS و پاک‌سازی بعد قطع فعال شد.\nنسخه 3.0.18: نسخه ویندوز فایل نصبی واقعی گرفت، مثل برنامه قبلی، با میانبر دسکتاپ و استارت و حذف نصب. بسته‌شدن بی‌صدای برنامه ویندوز هنگام اتصال هم از ریشه درست شد و اگه خطای پیش‌بینی‌نشده‌ای پیش بیاد، برنامه دلیلش رو نشون می‌ده و لاگش رو ذخیره می‌کنه.\nنسخه 3.0.17: حالت پوسته مثل TipClient چهارحالته شد و فقط توی تنظیماته: پیش‌فرض سیستم، روشن، تیره سرمه‌ای و مشکی. پیش‌فرض برنامه روشنه و تا خودت از تنظیمات عوضش نکنی همون روشن می‌مونه؛ انتخابت ذخیره می‌شه. دکمه پوسته از کنار زبان توی هدر حذف شد. Tor هم روی دستگاه با خروجی واقعی فرانسه و آمریکا ثابت شد.\nنسخه 3.0.16: اثبات کشور خروجی Tor درست شد؛ کشور از پاسخ واقعی خوانده می‌شه و اگه نامشخص بود منبع دوم هم از مسیر خود Tor چک می‌شه و برای مدار تازه بیشتر صبر می‌کنه. هدر لاگ هم نسخه واقعی نصب‌شده رو نشون می‌ده و دانلود آپدیت Drive مقاوم‌تر شد.\nنسخه 3.0.15: موتور Tor+WebTunnel واقعی شد؛ اسکن پل‌ها، درصد واقعی بوت‌استرپ توی قدم‌های زنده، حافظه پل سالم و برگشت خودکار fragment. Xray و TIP Panel و TIP SSH و اشتراک‌ها از این برنامه حذف شدن و فقط توی TipClient می‌مونن، چون سرور رایگان ندارن و موتور کانفیگ/سرور کاربرن؛ این برنامه فقط موتورهای رایگان خودش رو داره.\nنسخه 3.0.14: کتابخانه هسته PoW با اسم اصلی خودش برگشت، چون تغییر اسمش باعث کرش پروسه و وصل‌نشدن می‌شد. Direct هم حالا فقط وقتی آماده اعلام می‌شه که ترافیک TLS واقعی ازش رد بشه و مسیر مرده سریع می‌ره سراغ مسیر بعدی.\nنسخه 3.0.13: علت وصل‌نشدن PoW پیدا و از ریشه درست شد؛ کلاس‌های لازم هسته Psiphon حالا داخل برنامه هستن و توی CI هم تعریف واقعی کلاس‌ها چک می‌شه، نه فقط اسمشون. Direct هم دیگه با شنیدن پورت آماده اعلام نمی‌شه؛ اول یه اتصال واقعی ازش رد می‌شه و اگه مسیر اول مرده بود خودش مسیر بعدی اسکن رو امتحان می‌کنه. حالت تیره هم سرمه‌ای واقعی شد و دکمه وسط شیشه‌ای و درخشان شد.',
            'نسخه 3.0.12: حالت تیره روشن‌تر و شادتر شد؛ نصب آپدیت درون‌برنامه‌ای درست شد؛ فایل آپدیت حالا در مسیر cache ذخیره می‌شود که نصب‌کننده سیستم به آن دسترسی دارد.',
            'نسخه 3.0.11: زیر قفل کشور خارجی، Direct که خروجی‌اش ایران است از اول رد می‌شود و لایه مشترک را اشغال نمی‌کند؛ Direct و PoW دیگر همزمان شروع نمی‌شوند تا هسته مشترک خفه نشود؛ چرخه عمر Psiphon اصلاح شد تا تلاش دوم با پروسه در حال مرگ رقابت نکند و مهلت سنجش ترافیک واقعی بیشتر شد.',
            'نسخه 3.0.10: پیشرفت دانلود آپدیت روی بنر بالای صفحه اصلی و در تنظیمات با نوار و درصد دیده می‌شود؛ اگر دانلود متوقف یا قطع شود، دلیلش روشن گفته می‌شود و دکمه تلاش دوباره می‌آید و فایل ناقص پاک می‌شود.',
            'نسخه 3.0.9: موتور TIP PoW وصل شد و مهلت شروعش بیشتر شد تا پشت WARP هم فرصت وصل‌شدن داشته باشد؛ خطای موتور وصل‌نشده هم کوتاه و خوانا شد.',
            'دکمه بزرگ «بررسی آپدیت» بالای تنظیمات آمد و وقتی نسخه تازه‌ای باشد، بنر آپدیت بالای صفحه اصلی می‌ماند تا گم نشود؛ آپدیت همچنان فقط از گوگل درایو است.',
            'بررسی آپدیت خودکار هنگام هر بازشدن برنامه از گوگل درایو؛ محدودیت شش‌ساعته حذف شد تا نسخه تازه همان لحظه پیشنهاد شود.',
            'اصلاح بیلد ریلیز: نام‌های JNI (protectSocket و پل‌های Direct/hev) از R8 محافظت شدند تا شروع Direct رد نشود.',
            'کارت لوکیشن من, کارت قفل کشور و دکمه کشور هر سه مستقیم لیست کامل کشورها را باز می‌کنند.',
            'بازگشت به ظاهر نسخه اصلی TipsTopNetwork: هدر متقارن، ریل موتور بالا و وسط‌چین، دیسک قدرت وسط صفحه با سایه‌های رنگی و انیمیشن، موج نقطه‌ای، کارت لوکیشن/ترافیک، چهار کاشی و ناوبری شناور.',
            'همه موتورها پشت قرارداد واحد: اسکن، شروع، ترافیک واقعی، اثبات کشور خروجی، TUN.',
            'کشور/IP/پینگ فقط از نتیجه واقعی اتصال؛ بدون داده ساختگی.',
            'تب فعالیت: کپی، ذخیره/اشتراک‌گذاری و پاک‌کردن لاگ واقعی اتصال.',
          ]
        : const [
            'Version 3.0.33: TIP PoW now connects like the original app; the scan no longer walks all 288 routes, the first healthy route is verified with three samples and connecting starts at once, the healthy route is cached and tried first next time and stale cache is dropped. Psiphon protocol selection is native and single-stage with all protocols racing, no second-strategy restart. The post-TUN proof rides out the brief tunnel re-establish and retries.\nVersion 3.0.32: the Direct/PoW core is no longer killed before it matures; the first start gets a realistic budget, failed probes retry on the same core until the deadline, a poisoned endpoint cache is dropped, and the WARP scan is shared across Auto engines. GameDNS proves itself by domain through its own game DNS, not a filtered direct IP. The diagnostic self-test honestly labels its probe as the direct underlay and VPN state is read for real. Slow Tor no longer holds the user for a dead PoW.\nVersion 3.0.31: one-tap Diagnostic report for Ana in Activity and Settings; copies or saves the full report: app and core versions, device and OS, recent actions and stuck point, last error code and text, network state, exit IP and ping, secret-free settings, live self-test result, config counts by protocol with no secrets, and exact timestamps for every event.\nVersion 3.0.30: TIP PoW root-cause fix — the Psiphon native library was stripped during packaging, so its class died with no native registration; it now ships as libgopsi beside the Xray library and each process loads its own gomobile runtime, the second Psiphon strategy runs in a fresh process, both strategy errors stay in the log, and dead WARP routes are dropped faster so PoW gets a real chance in the Auto race.\nVersion 3.0.29: fewer Google Play Protect install warnings — the install-packages permission and in-app APK self-install are gone, Android updates open the official Drive download in the browser, the redundant coarse-location permission is removed, and backup/cleartext traffic are disabled.\nVersion 3.0.28: Tor country lock fixed at the root — the country code now reaches Tor lowercase, the lock is re-applied on the live daemon and prebuilt circuits are closed so the exit really is the locked country. Fresh circuits for every location: a wrong-country or unverifiable exit proof rebuilds the Tor circuit and retries several times until the real exit is proven or honestly rejected. Fresh PoW routes for every lock: rescans rotate endpoints and SNI, dead peers are excluded, dead routes are dropped fast for the next one, and the WARP leg gets up to three fresh rounds. Stalled bootstrap batches are dropped sooner, and the Auto quality window no longer holds a proven Tor while PoW routes die one by one.\nVersion 3.0.26: the app now matches the approved preview exactly: 2-column engine grid card with all 8 engines and an orange selected outline, fixed blue disc with status, engine, lock/exit and ping inside and the three-state halo with no labels, country-lock card with inline chips, 5-stage connect checklist from real step data, connection-magic card on home with a real probe and Connect with suggestion, three-card preview settings with the PoW settings row, language/appearance chips and gradient pill buttons, activity log on home when connected, one-row header with logo, TipsTopNetwork and the orange TipFree pill, navy-to-purple dark theme, blurred glass cards with radius 24, and the chosen language now persists. Every previous feature stays.\nVersion 3.0.25: every remaining feature added: Xray profile QR/file import and sharing, automatic config fetch with ECH keys, config builder, route speed test and live traffic graph, GPS spoofing, LAN sharing, Quick Settings tile, home widget, monthly traffic ledger, tracker blocklist, boot auto-connect and pause/resume.\nVersion 3.0.25: the clean version is revoked and every engine is back: Xray, TIP Direct, Clean IP and GameDNS alongside TIP PoW, Tor and Geph. Wide multi-subnet WARP scan, SNI Scanner, Xray configs/subscription, support and operator detection added. Three root-cause fixes. Kill Switch on no longer breaks Auto: while connecting, other apps stay sealed but only the app and its engines (scan, WARP under PoW, Psiphon, Tor, Geph) pass, engine DNS uses the real network resolvers instead of the fake address, and cancelling or failing a connect keeps traffic sealed with no leak. Split-tunneling app selection now really persists, survives closing the app, and applies to the live connection immediately. The quick-start wizard recommends from real DNS, trace and HTTPS probes instead of one fixed answer. In Auto, Tor no longer wins just for arriving first; real quality (ping and engine throughput class) decides and a healthy PoW gets a bounded chance to win. The WARP layer drops dead routes fast, diversifies peer and SNI, and retries once with a fresh scan; the post-TUN domain proof retries across hosts so one transient failure cannot reject a healthy connection.\nVersion 3.0.24: fixed the install error over the previous version at the root — all three APKs (universal, 64-bit, 32-bit) now carry one identical version code above every earlier build and the same fixed signature, so they install over the installed app without uninstalling.\nVersion 3.0.23: log/update version now matches the real installed version. The WARP layer under PoW matches Windows: scan-proven clean edges seed the core, obfuscation retries, and routes spread over distinct peers so one dead peer cannot eat the whole budget. Tor bootstraps faster: first batch is only the fastest live bridges and a stalled batch is dropped sooner.\nVersion 3.0.22: new premium design with a raised shadowed disc and glass cards, light and dark, Persian and English complete. Cancelling while connecting is instant and switching engines mid-connect works. Auto declares connected only after a real in-tunnel domain proof and keeps the backup engine until then, falling back to it if the proof fails. Clean release: only Auto, TIP PoW, Tor+WebTunnel and Geph remain; TIP Direct, Clean IP and GameDNS were removed and Auto chooses only among those three.\nVersion 3.0.21: fixed the Windows update loop — each platform now reads its own version, and the Windows 3.0.21 Setup ships so updating from 3.0.20 really completes instead of repeating. Fixed the Tor socket-close crash after TUN came up at the root; the relay thread no longer kills the app with SocketException. Clean IP and GameDNS are real: Clean IP scans clean peers and connects via the WARP core with own-path traffic/country proof and TUN; GameDNS scans real game DNS servers, picks the fastest and TUNs through it without changing exit country. Geph Free now clearly lists available countries when the locked country has no free exit.\nVersion 3.0.20: the app display name is now TipFree (TipsTopNetwork brand and the single logo stay, and it installs over the previous version). Geph is real now — the free account is created automatically, real exits are scanned and the lightest allowed exit is picked, and the exit country is proven through Geph itself. Auto no longer lets slow Tor win while a healthy faster PoW is on its way; the lowest proven ping wins. The 96/48 scan counter is fixed, the Tor mid-work close is bounded with a visible crash log, and Windows update no longer downloads the Android file — it fetches, verifies and launches the Windows Setup from Drive. Split tunneling is here: ticked apps go direct, the rest via VPN (Windows app/process picker too). Kill Switch blocks leaks on disconnect, and swiping the app from Recents no longer drops the VPN; the ongoing notification has a Disconnect button.\nVersion 3.0.19: Windows connection strategy updated: the Windows core config is fixed so PoW no longer dies on an unknown field, Tor batches use isolated data dirs so a stale process cannot lock them, and whole-device Windows TUN with DNS and cleanup is real.\nVersion 3.0.18: Windows now ships a real installer like the previous app, with desktop and Start shortcuts and an uninstaller. The silent Windows close on Connect is fixed at the root, and any unexpected error is now shown and logged instead of vanishing.\nVersion 3.0.17: theme mode is now four-way like TipClient and lives only in Settings: system default, light, navy dark and black. The app defaults to light and stays light until you change it in Settings; your choice is saved. The header theme button beside the language button is gone. Tor is now device-proven with real FR and US exits.\nVersion 3.0.16: Tor exit-country proof is fixed — the country is read from the real response, a second independent source is checked through Tor itself when unclear, and new circuits get more time. The log header shows the real installed version and Drive update downloads are more resilient.\nVersion 3.0.15: the Tor+WebTunnel engine is real now — visible bridge scan, real bootstrap percent in the live steps, healthy-bridge memory and automatic fragment fallback. Xray, TIP Panel, TIP SSH and subscriptions were removed from this app and live only in TipClient, since they have no free server and are config/user-server engines; this app keeps only its own free engines.\nVersion 3.0.14: the PoW core library is back under its original name; renaming it crash-looped the process. Direct now reports ready only after real TLS traffic passes, and a dead route quickly falls through to the next one.\nVersion 3.0.13: the root cause of PoW not connecting is fixed; the Psiphon core classes are now actually inside the app and CI verifies real class definitions, not just names. Direct no longer reports ready just because its port listens; a real connection must pass first, and a dead first route falls through to the next scanned route automatically. Dark mode is now a true deep navy with a bright glassy glowing centre disc.',
            'Version 3.0.12: brighter, cheerier dark mode; in-app update install fixed; the update file now lands in the cache path the system installer can read.',
            'Version 3.0.11: under a foreign country lock, Direct (whose exit is Iran) is rejected up front instead of occupying the shared layer; Direct and PoW no longer start at the same time, so the shared core is not starved; the Psiphon lifecycle was fixed so the second strategy no longer races a dying process, and the real-traffic probe deadline is longer.',
            'Version 3.0.10: update download progress now shows on the home banner and in Settings with a bar and percent; if the download stalls or drops, the clear reason is shown with a retry button and the partial file is deleted.',
            'Version 3.0.9: the TIP PoW engine is connected, with a longer start deadline so it can bootstrap behind WARP; engine failure messages are short and readable now.',
            'A big Check update button now sits at the top of Settings, and when a new version exists an update banner stays at the top of home so it is never lost; updates still come from Google Drive only.',
            'Automatic update check on every app open from Google Drive; the 6-hour throttle is gone so a fresh build is offered immediately.',
            'Release fix: JNI names (protectSocket, Direct/hev bridges) are kept from R8 so Direct start no longer fails.',
            'My location card, country-lock card and Country button all open the full country list directly.',
            'Back to the original TipsTopNetwork look: symmetric header, centred top engine rail, power disc centred with coloured shadows and animation, dotted wave, location/traffic cards, four tiles and floating nav.',
            'Every engine behind one contract: scan, start, real traffic, exit-country proof, TUN.',
            'Country/IP/ping only from the real connection result; no invented data.',
            'Activity tab: copy, save/share and clear the real connection log.',
          ];
    return _page([
      _sectionHeader(
        t('تغییرات', 'Changelog'),
        'v$currentVersion',
        tk.accent,
        t('تازه‌ترین بهبودهای برنامه', 'Latest app improvements'),
      ),
      const SizedBox(height: 12),
      _glassCard(
        glow: tk.accent,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Directionality(
              textDirection: TextDirection.ltr,
              child: Text(currentVersion,
                  style: TextStyle(
                      fontFamily: 'monospace', fontWeight: FontWeight.w700)),
            ),
            const SizedBox(height: 8),
            for (final item in items)
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Icon(Icons.check_circle, size: 16, color: tk.green),
                    const SizedBox(width: 8),
                    Expanded(
                        child: Text(item,
                            style: TextStyle(color: tk.text, height: 1.5))),
                  ],
                ),
              ),
          ],
        ),
      ),
    ]);
  }

  // ------------------------------------------------------------------- nav

  Widget _navBar() {
    final tabs = <(IconData, String, Color, Color)>[
      (
        Icons.shield_outlined,
        t('اتصال', 'Connect'),
        const Color(0xFF0EA5E9),
        const Color(0xFF22C55E)
      ),
      (
        Icons.bar_chart,
        t('فعالیت', 'Activity'),
        const Color(0xFF8B5CF6),
        const Color(0xFFEC4899)
      ),
      (
        Icons.tune,
        t('تنظیمات', 'Settings'),
        const Color(0xFFF97316),
        const Color(0xFF0EA5E9)
      ),
      (
        Icons.history,
        t('تغییرات', 'Changelog'),
        const Color(0xFF22C55E),
        const Color(0xFFF59E0B)
      ),
    ];
    return ConstrainedBox(
      constraints: const BoxConstraints(maxWidth: 640),
      child: Container(
        height: 66,
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(33),
          gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: [tk.surface, tk.surface]),
          border: Border.all(color: tk.border),
          boxShadow: [
            BoxShadow(
                color: Colors.black.withValues(alpha: tk.shadowA * 0.8),
                blurRadius: 44,
                offset: const Offset(0, 22)),
            BoxShadow(color: tk.accent.withValues(alpha: 0.35), blurRadius: 32),
          ],
        ),
        child: LayoutBuilder(
          builder: (context, c) {
            final pillW = (c.maxWidth - 12) / 4;
            return Stack(
              children: [
                AnimatedPositionedDirectional(
                  duration: const Duration(milliseconds: 450),
                  curve: Curves.easeOutBack,
                  top: 6,
                  bottom: 6,
                  start: 6 + tab * pillW,
                  width: pillW,
                  child: Container(
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(27),
                      gradient: const LinearGradient(
                          begin: Alignment.topLeft,
                          end: Alignment.bottomRight,
                          colors: [Color(0xFF2196F3), Color(0xFF1B7FD4)]),
                      border: Border.all(
                          color: Colors.white.withValues(alpha: 0.35)),
                      boxShadow: [
                        BoxShadow(
                            color: tk.accent.withValues(alpha: 0.65),
                            blurRadius: 26,
                            offset: const Offset(0, 10)),
                      ],
                    ),
                  ),
                ),
                Row(
                  children: [
                    for (var i = 0; i < tabs.length; i++)
                      Expanded(
                        child: Material(
                          color: Colors.transparent,
                          child: InkWell(
                            onTap: () => setState(() => tab = i),
                            borderRadius: BorderRadius.circular(27),
                            child: SizedBox(
                              height: 66,
                              child: Column(
                                mainAxisAlignment: MainAxisAlignment.center,
                                children: [
                                  AnimatedScale(
                                    scale: tab == i ? 1.14 : 1,
                                    duration: const Duration(milliseconds: 300),
                                    child: tab == i
                                        ? Icon(tabs[i].$1,
                                            size: 21, color: Colors.white)
                                        : _gradIcon(tabs[i].$1, tabs[i].$3,
                                            tabs[i].$4, 21),
                                  ),
                                  const SizedBox(height: 2),
                                  Flexible(
                                    child: FittedBox(
                                      fit: BoxFit.scaleDown,
                                      child: Text(tabs[i].$2,
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                          style: TextStyle(
                                              fontSize: 10.5,
                                              fontWeight: tab == i
                                                  ? FontWeight.w700
                                                  : FontWeight.normal,
                                              color: tab == i
                                                  ? Colors.white
                                                  : tk.muted)),
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ),
                      ),
                  ],
                ),
              ],
            );
          },
        ),
      ),
    );
  }
}

/// One real connection step, entering with a staggered rise.
/// Colors follow state honestly: done green, testing amber with a
/// pulsing dot, rejected red, queued/skipped muted.
class _TrafficGraphPainter extends CustomPainter {
  const _TrafficGraphPainter({
    required this.down,
    required this.up,
    required this.downColor,
    required this.upColor,
  });
  final List<double> down;
  final List<double> up;
  final Color downColor;
  final Color upColor;

  void _line(Canvas canvas, Size size, List<double> points, Color color) {
    if (points.length < 2) return;
    final path = Path();
    for (var i = 0; i < points.length; i++) {
      final x = size.width * i / (points.length - 1);
      final y = size.height - points[i] * (size.height - 4) - 2;
      if (i == 0) {
        path.moveTo(x, y);
      } else {
        path.lineTo(x, y);
      }
    }
    canvas.drawPath(
      path,
      Paint()
        ..color = color
        ..style = PaintingStyle.stroke
        ..strokeWidth = 2.2
        ..strokeJoin = StrokeJoin.round,
    );
    final fill = Path.from(path)
      ..lineTo(size.width, size.height)
      ..lineTo(0, size.height)
      ..close();
    canvas.drawPath(
        fill, Paint()..color = color.withValues(alpha: 0.14));
  }

  @override
  void paint(Canvas canvas, Size size) {
    _line(canvas, size, down, downColor);
    _line(canvas, size, up, upColor);
  }

  @override
  bool shouldRepaint(_TrafficGraphPainter old) =>
      old.down != down || old.up != up;
}

class _StepTile extends StatefulWidget {
  const _StepTile(
      {super.key,
      required this.step,
      required this.index,
      required this.tk,
      required this.last});
  final ConnectionStep step;
  final int index;
  final _T tk;
  final bool last;
  @override
  State<_StepTile> createState() => _StepTileState();
}

class _StepTileState extends State<_StepTile>
    with SingleTickerProviderStateMixin {
  late final AnimationController _c = AnimationController(
      vsync: this, duration: const Duration(milliseconds: 550));

  @override
  void initState() {
    super.initState();
    final delay = Duration(milliseconds: math.min(widget.index, 6) * 90);
    Future<void>.delayed(delay, () {
      if (mounted) _c.forward();
    });
  }

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = widget.step;
    final tk = widget.tk;
    final (icon, color) = switch (s.state) {
      StepState.done => (Icons.check_circle, tk.green),
      StepState.rejected => (Icons.cancel, tk.red),
      StepState.skipped => (Icons.skip_next, tk.muted),
      StepState.testing => (Icons.hourglass_top, tk.amber),
      StepState.queued => (Icons.schedule, tk.muted),
    };
    final curved = CurvedAnimation(parent: _c, curve: Curves.easeOutCubic);
    return FadeTransition(
      opacity: curved,
      child: SlideTransition(
        position: Tween<Offset>(begin: const Offset(0, 0.35), end: Offset.zero)
            .animate(curved),
        child: Container(
          padding: const EdgeInsets.symmetric(vertical: 8),
          decoration: widget.last
              ? null
              : BoxDecoration(
                  border: Border(bottom: BorderSide(color: tk.border))),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              if (s.state == StepState.testing)
                _PulseDot(color: tk.amber)
              else
                Icon(icon, size: 18, color: color, shadows: [
                  Shadow(color: color.withValues(alpha: 0.7), blurRadius: 10)
                ]),
              const SizedBox(width: 8),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('${s.engine} · ${s.phase.name}',
                        style: TextStyle(fontSize: 13, color: tk.text)),
                    if (s.detail.isNotEmpty)
                      Text(s.detail,
                          style: TextStyle(fontSize: 11.5, color: tk.muted)),
                  ],
                ),
              ),
              if (s.pingMs != null)
                Directionality(
                  textDirection: TextDirection.ltr,
                  child: Text('${s.pingMs} ms',
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 12,
                          color: tk.green)),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

class _PulseDot extends StatefulWidget {
  const _PulseDot({required this.color});
  final Color color;
  @override
  State<_PulseDot> createState() => _PulseDotState();
}

class _PulseDotState extends State<_PulseDot>
    with SingleTickerProviderStateMixin {
  late final AnimationController _c = AnimationController(
      vsync: this, duration: const Duration(milliseconds: 900))
    ..repeat(reverse: true);

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: _c,
      builder: (context, _) => Container(
        width: 18,
        height: 18,
        alignment: Alignment.center,
        child: Container(
          width: 9,
          height: 9,
          decoration: BoxDecoration(
            shape: BoxShape.circle,
            color: widget.color.withValues(alpha: 0.35 + 0.65 * _c.value),
            boxShadow: [
              BoxShadow(
                  color: widget.color.withValues(alpha: 0.95), blurRadius: 12)
            ],
          ),
        ),
      ),
    );
  }
}

/// Rotating conic arc around the power disc.
/// Orbiting blue/gold particle halo around the power disc.
class _HaloPainter extends CustomPainter {
  _HaloPainter(this.progress, this.warm, this.cool, this.strength);
  final double progress;
  final Color warm;
  final Color cool;
  final double strength;

  @override
  void paint(Canvas canvas, Size size) {
    final center = Offset(size.width / 2, size.height / 2);
    final baseR = size.width * 0.36;
    // Soft radial glow.
    final glow = Paint()
      ..shader = RadialGradient(colors: [
        cool.withValues(alpha: 0.20 * strength),
        warm.withValues(alpha: 0.10 * strength),
        Colors.transparent,
      ]).createShader(Rect.fromCircle(center: center, radius: size.width / 2));
    canvas.drawCircle(center, size.width / 2, glow);
    // Two counter-rotating particle rings.
    for (var ring = 0; ring < 2; ring++) {
      final count = ring == 0 ? 42 : 28;
      final dir = ring == 0 ? 1.0 : -0.7;
      final radius = baseR + ring * size.width * 0.055;
      for (var i = 0; i < count; i++) {
        final frac = i / count;
        final angle = (frac + progress * dir) * 2 * math.pi;
        final wobble = math.sin((frac * 6 + progress * 3) * 2 * math.pi) *
            size.width *
            0.012;
        final pos = center +
            Offset(math.cos(angle), math.sin(angle)) * (radius + wobble);
        final twinkle = 0.35 +
            0.65 *
                (0.5 + 0.5 * math.sin((frac * 9 - progress * 4) * 2 * math.pi));
        final color =
            (i % 3 == 0 ? warm : cool).withValues(alpha: twinkle * strength);
        canvas.drawCircle(
            pos,
            (ring == 0 ? 2.6 : 1.9) * twinkle + 0.7,
            Paint()
              ..color = color
              ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 2.2));
        canvas.drawCircle(pos, 1.1, Paint()..color = color);
      }
    }
  }

  @override
  bool shouldRepaint(_HaloPainter old) =>
      old.progress != progress || old.strength != strength;
}

class _OrbitPainter extends CustomPainter {
  const _OrbitPainter(this.progress, this.color);
  final double progress;
  final Color color;

  @override
  void paint(Canvas canvas, Size size) {
    final rect = Offset.zero & size;
    final paint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 3
      ..strokeCap = StrokeCap.round
      ..shader = SweepGradient(
        startAngle: 0,
        endAngle: math.pi * 2,
        colors: [
          Colors.transparent,
          Colors.transparent,
          color,
          Colors.white,
          Colors.transparent,
        ],
        stops: const [0, 0.68, 0.84, 0.92, 1],
        transform: GradientRotation(progress * math.pi * 2),
      ).createShader(rect);
    canvas.drawArc(rect.deflate(2), 0, math.pi * 2, false, paint);
  }

  @override
  bool shouldRepaint(_OrbitPainter old) =>
      old.progress != progress || old.color != color;
}

/// Wavy glass sheen bands across the power disc (approved preview):
/// two soft blue/white waves drifting with the breathe cycle.
class _DiscSheenPainter extends CustomPainter {
  const _DiscSheenPainter(this.phase, this.dark);
  final double phase;
  final bool dark;

  @override
  void paint(Canvas canvas, Size size) {
    final dx = (phase - 0.5) * size.width * 0.10;
    final dy = (phase - 0.5) * size.height * 0.05;
    void band(double y0, double amp, double thick, double alpha) {
      final path = Path()
        ..moveTo(-size.width * 0.1 + dx, size.height * y0 + dy);
      for (var i = 1; i <= 4; i++) {
        final x = -size.width * 0.1 + dx + size.width * 1.2 * i / 4;
        final y = size.height * y0 +
            dy +
            math.sin(i * 1.7 + phase * 2) * size.height * amp;
        path.quadraticBezierTo(
            x - size.width * 0.15, y - size.height * amp, x, y);
      }
      path
        ..lineTo(size.width * 1.1 + dx, size.height * (y0 + thick) + dy)
        ..lineTo(-size.width * 0.1 + dx, size.height * (y0 + thick) + dy)
        ..close();
      final paint = Paint()
        ..shader = LinearGradient(colors: [
          const Color(0xFF38BDF8).withValues(alpha: 0),
          const Color(0xFF7DD3FC).withValues(alpha: alpha),
          Colors.white.withValues(alpha: alpha + 0.25),
          const Color(0xFF38BDF8).withValues(alpha: alpha * 0.6),
          const Color(0xFF38BDF8).withValues(alpha: 0),
        ]).createShader(Offset.zero & size)
        ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 7);
      canvas.drawPath(path, paint);
    }

    band(0.30, 0.055, 0.13, dark ? 0.38 : 0.50);
    band(0.62, 0.065, 0.17, dark ? 0.30 : 0.42);
  }

  @override
  bool shouldRepaint(_DiscSheenPainter old) =>
      old.phase != phase || old.dark != dark;
}

/// Animated dotted wave (pure decoration, carries no data claim).
class _SparkPainter extends CustomPainter {
  const _SparkPainter(this.points, this.color);
  final List<int> points;
  final Color color;

  @override
  void paint(Canvas canvas, Size size) {
    if (points.length < 2) return;
    final maxV = points.reduce(math.max).toDouble();
    final minV = points.reduce(math.min).toDouble();
    final span = (maxV - minV).abs() < 1 ? 1.0 : maxV - minV;
    final path = Path();
    for (var i = 0; i < points.length; i++) {
      final x = size.width * i / (points.length - 1);
      final y =
          size.height - 3 - ((points[i] - minV) / span) * (size.height - 6);
      if (i == 0) {
        path.moveTo(x, y);
      } else {
        path.lineTo(x, y);
      }
    }
    canvas.drawPath(
      path,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 2.5
        ..strokeCap = StrokeCap.round
        ..color = color,
    );
  }

  @override
  bool shouldRepaint(_SparkPainter old) => old.points != points;
}

/// Official logo mark: pale ice-blue double peak with soft glow —
/// the single logo for every app (vector painter, no raster asset).
class DoublePeakPainter extends CustomPainter {
  const DoublePeakPainter();

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final h = size.height;
    // Small cyan peak (left) + big ice peak (right), soft cyan glow:
    // the single TipsTopNetwork logo, filled like the preview.
    final small = Path()
      ..moveTo(w * 0.04, h * 0.88)
      ..lineTo(w * 0.34, h * 0.30)
      ..lineTo(w * 0.52, h * 0.62)
      ..lineTo(w * 0.60, h * 0.88)
      ..close();
    final big = Path()
      ..moveTo(w * 0.38, h * 0.88)
      ..lineTo(w * 0.70, h * 0.12)
      ..lineTo(w * 0.98, h * 0.88)
      ..close();
    canvas.drawPath(
      big,
      Paint()
        ..color = const Color(0xFF38BDF8).withValues(alpha: 0.55)
        ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 5),
    );
    canvas.drawPath(
      small,
      Paint()
        ..shader = const LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [Color(0xFF9BE7FB), Color(0xFF35B6E9)],
        ).createShader(Offset.zero & size),
    );
    canvas.drawPath(
      big,
      Paint()
        ..shader = const LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [Color(0xFFFFFFFF), Color(0xFFC9EFFF)],
        ).createShader(Offset.zero & size),
    );
    canvas.drawPath(
      big,
      Paint()
        ..style = PaintingStyle.stroke
        ..strokeWidth = 1.6
        ..strokeJoin = StrokeJoin.round
        ..color = const Color(0xFF38BDF8).withValues(alpha: 0.65),
    );
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}
