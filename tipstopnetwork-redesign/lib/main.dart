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
import 'dart:io' show HttpClient, HttpException, InternetAddress;
import 'dart:ui' as ui;
import 'dart:math' as math;

import 'core/adapters.dart';
import 'core/country_ping_cache.dart';
import 'core/diagnostic_report.dart';
import 'core/engine_contract.dart';
import 'core/extras.dart';
import 'core/log_export.dart';
import 'core/memory_store.dart';
import 'core/native_bridge.dart';
import 'core/orchestrator.dart';
import 'core/problem_report.dart';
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

/// TipFree design tokens — approved TipPro-language redesign
/// (Armin, 2026-12-26), dark navy + clean light/white, one token
/// source for every screen. Dark: bg #0A1F44 -> #071633, surface
/// #163468, elevated #26508F, brand #2196F3, cyan #22D3EE, ice
/// #C9EFFF, text #E8EEF7, muted #8CA3BF, green #22C55E, amber
/// #F59E0B, red #FF3344, ring orange #FF8A1E. Light mirrors the
/// same geometry on white cards with navy text; state colours
/// deepen only where the dark token would fail contrast on white.
class _D {
  static const double pagePad = 20;
  static const double cardPad = 16;
  static const double cardGap = 12;
  static const double cardRadius = 20;
  static const double innerRadius = 16;
  static const double navRadius = 33;
  static const Color brand = Color(0xFF2196F3);
  static const Color cyan = Color(0xFF22D3EE);
  static const Color ice = Color(0xFFC9EFFF);
  static const Color ringOrange = Color(0xFFFF8A1E);
}

class _T {
  const _T(this.mode);
  final ShellThemeMode mode; // effective: light, dark or black
  bool get dark => mode != ShellThemeMode.light;
  bool get black => mode == ShellThemeMode.black;
  Color get bg => black
      ? Colors.black
      : dark
          ? const Color(0xFF050B1A)
          : const Color(0xFFE8F4FF);
  Color get bgTop => bg;
  Color get bgBottom => black
      ? Colors.black
      : dark
          ? const Color(0xFF0A1E38)
          : const Color(0xFFEEFBF4);
  Color get bgMid => bg;
  Color get bg2 => bgBottom;
  Color get surface => black
      ? const Color(0xFF05080F)
      : dark
          ? const Color(0xFF0C2340)
          : const Color(0xFFF4FFFA);
  Color get solid => surface;
  Color get surfaceElevated => black
      ? const Color(0xFF0B1220)
      : dark
          ? const Color(0xFF123058)
          : const Color(0xFFE9FFF4);
  Color get surfaceVariant => black
      ? const Color(0xFF0B1220)
      : dark
          ? const Color(0xFF163A5E)
          : const Color(0xFFDFF6EC);
  Color get primary => dark ? const Color(0xFF38BDF8) : const Color(0xFF0284C7);
  Color get onPrimary => dark ? const Color(0xFF001D36) : Colors.white;
  Color get primaryContainer =>
      dark ? const Color(0xFF0B2A4A) : const Color(0xFFD9F2E6);
  Color get onPrimaryContainer =>
      dark ? const Color(0xFFD1E4FF) : const Color(0xFF001D36);
  Color get outline => border;
  Color get text => dark ? const Color(0xFFEEF6FF) : const Color(0xFF0B1E3A);
  Color get muted => dark ? const Color(0xFF9DB4D0) : const Color(0xFF5B718C);
  Color get accent => _D.brand;
  Color get cyan => dark ? _D.cyan : const Color(0xFF0891B2);
  Color get ice => _D.ice;
  Color get amber => dark ? const Color(0xFFF59E0B) : const Color(0xFFB45309);
  Color get orange => _D.ringOrange;
  Color get green => dark ? const Color(0xFF2EE6A8) : const Color(0xFF07976A);
  Color get red => dark ? const Color(0xFFFF7A86) : const Color(0xFFC62828);
  Color get border => black
      ? Colors.white.withValues(alpha: 0.14)
      : dark
          ? const Color(0xFF2EE6A8).withValues(alpha: 0.20)
          : const Color(0xFF0A1F44).withValues(alpha: 0.10);
  // Aurora palette (approved preview): emerald, cyan, violet, pink.
  LinearGradient get auroraGradient => const LinearGradient(
        begin: Alignment.topLeft,
        end: Alignment.bottomRight,
        colors: [Color(0xFF2EE6A8), Color(0xFF22D3EE), Color(0xFF8B7CF6)],
      );
  Color get disc1 => const Color(0xFF0B2A4A);
  Color get discA1 => const Color(0xFF22D3EE);
  Color get discA2 => const Color(0xFF2EE6A8);
  Color get discHi => const Color(0xFFA394FF);
  double get shadowA => dark ? 0.40 : 0.10;

  /// One soft layered shadow, straight down — never a coloured
  /// side glow that reads as a bad shadow above the disc/cards.
  List<BoxShadow> cardShadow(Color glow) => [
        BoxShadow(
            color: (dark ? const Color(0xFF020A1C) : const Color(0xFF0A1F44))
                .withValues(alpha: dark ? 0.40 : 0.10),
            blurRadius: dark ? 28 : 24,
            spreadRadius: -8,
            offset: const Offset(0, 12)),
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
      this.initialPingForTest,
      this.initialTabForTest = 0,
      this.initialXrayProfilesForTest,
      this.initialExitCountryForTest,
      this.initialExitIpForTest,
      this.initialElapsedForTest});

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

  /// Test seam: open on a given tab (0 connect, 1 engines,
  /// 2 activity, 3 configs, 4 settings) for render QA.
  @visibleForTesting
  final int initialTabForTest;

  /// Test seam: saved Xray profiles text for the Configs tab.
  @visibleForTesting
  final String? initialXrayProfilesForTest;
  @visibleForTesting
  final String? initialExitCountryForTest;
  @visibleForTesting
  final String? initialExitIpForTest;
  @visibleForTesting
  final Duration? initialElapsedForTest;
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
    _channel.invokeMethod<void>('setLanguage',
        {'lang': persian ? 'fa' : 'en'}).catchError((Object _) {});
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
      fontFamily: 'Vazirmatn',
      fontFamilyFallback: const ['Vazirmatn'],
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
      // Directionality at app level so modal sheets/dialogs
      // inherit RTL too (exact Stitch sheets are RTL in FA).
      builder: (context, child) => Directionality(
        textDirection: fa ? TextDirection.rtl : TextDirection.ltr,
        child: child!,
      ),
      home: HomePage(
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
          initialWizardProbeTextForTest: widget.initialWizardProbeTextForTest,
          initialWizardRecForTest: widget.initialWizardRecForTest,
          initialConnectedEngineForTest: widget.initialConnectedEngineForTest,
          initialPingForTest: widget.initialPingForTest,
          initialTabForTest: widget.initialTabForTest,
          initialXrayProfilesForTest: widget.initialXrayProfilesForTest,
          initialExitCountryForTest: widget.initialExitCountryForTest,
          initialExitIpForTest: widget.initialExitIpForTest,
          initialElapsedForTest: widget.initialElapsedForTest,
      ),
    );
  }
}

/// Country catalog for the lock picker (search + suggested + all),
/// modelled on the reference video Armin sent. Code is the ISO exit country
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
  'US',
  'DE',
  'NL',
  'GB',
  'FR',
  'CH',
  'SE',
  'CA',
  'JP',
  'HK'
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
  'Auto': ('Auto', Icons.auto_awesome, Color(0xFF2196F3), Color(0xFF1565C0)),
  'Xray': ('Xray', Icons.bolt, Color(0xFF7EE4FF), Color(0xFF1565C0)),
  'TIP PoW': (
    'TIP PoW',
    Icons.memory_outlined,
    Color(0xFF4FC3F7),
    Color(0xFF1565C0)
  ),
  'TIP Direct': (
    'TIP Direct',
    Icons.rocket_launch_outlined,
    Color(0xFF64B5F6),
    Color(0xFF1565C0)
  ),
  'Tor+WebTunnel': (
    'Tor+WebTunnel',
    Icons.security,
    Color(0xFF90CAF9),
    Color(0xFF1565C0)
  ),
  'Geph': ('Geph', Icons.layers_outlined, Color(0xFF29B6F6), Color(0xFF1565C0)),
  'Clean IP': ('Clean IP', Icons.radar, Color(0xFF29B6F6), Color(0xFF1565C0)),
  'GameDNS': (
    'GameDNS',
    Icons.sports_esports_outlined,
    Color(0xFFFF8A1E),
    Color(0xFF1565C0)
  ),
};

/// Preview tile subtitles (Persian / English).
const _engineSubtitle = <String, (String, String)>{
  'Auto': ('انتخاب هوشمند مسیر', 'Smart path selection'),
  'Xray': ('هسته VLESS و Reality', 'VLESS & Reality core'),
  'TIP PoW': ('تونل مقاوم اثبات کار', 'Proof-of-work resilient tunnel'),
  'TIP Direct': ('مسیر مستقیم پرسرعت', 'Fast direct path'),
  'Tor+WebTunnel': ('ناشناس‌سازی وب‌تانل', 'WebTunnel anonymity'),
  'Geph': ('دور زدن چندلایه', 'Multi-hop circumvention'),
  'Clean IP': ('اسکنر آی‌پی تمیز', 'Clean-IP scanner'),
  'GameDNS': ('کاهش پینگ بازی', 'Lower gaming ping'),
};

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
      this.initialPingForTest,
      this.initialTabForTest = 0,
      this.initialXrayProfilesForTest,
      this.initialExitCountryForTest,
      this.initialExitIpForTest,
      this.initialElapsedForTest});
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
  @visibleForTesting
  final int initialTabForTest;
  @visibleForTesting
  final String? initialXrayProfilesForTest;
  @visibleForTesting
  final String? initialExitCountryForTest;
  @visibleForTesting
  final String? initialExitIpForTest;
  @visibleForTesting
  final Duration? initialElapsedForTest;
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
    final client = HttpClient()..connectionTimeout = const Duration(seconds: 8);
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
        'pow-sni': powSni ?? 'npmjs.com (default)',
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
      _snack(
          'گزارش تشخیصی برای آنا کپی شد', 'Diagnostic report for Ana copied');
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
        _snack(
            'گزارش تشخیصی ذخیره شد: $saved', 'Diagnostic report saved: $saved');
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

  /// One-tap "Report a problem" (approved 2027-01-01): fixed
  /// masked template, short preview, copy/share only — nothing
  /// is ever sent to a server automatically.
  Future<void> _reportProblem() async {
    Map<String, Object?> native = {};
    try {
      final raw = await _logChannel
          .invokeMethod<Map<dynamic, dynamic>>('diagnosticInfo');
      if (raw != null) {
        native = raw.map((k, v) => MapEntry(k.toString(), v));
      }
    } catch (_) {}
    final networkType = '${native['networkType'] ?? ''}'.toLowerCase();
    final report = buildProblemReport(
      generatedAt: DateTime.now(),
      device: '${native['model'] ?? 'unknown'}',
      os: 'Android ${native['androidRelease'] ?? ''}'.trim(),
      network: networkType.contains('wifi')
          ? 'Wi-Fi'
          : networkType.contains('cell')
              ? t('داده موبایل', 'Mobile data')
              : networkType.contains('ethernet')
                  ? t('اترنت', 'Ethernet')
                  : t('نامشخص', 'Unknown'),
      connected: connected,
      connecting: busy,
      lines: logLines,
    );
    if (!mounted) return;
    final preview = report.split('\n').take(9).join('\n');
    await showDialog<void>(
      context: context,
      builder: (context) => AlertDialog(
        key: const ValueKey('problem-report-dialog'),
        title: Text(t('گزارش مشکل', 'Report a problem')),
        content: SingleChildScrollView(
          child: Text('$preview\n…',
              style: const TextStyle(fontSize: 12.5)),
        ),
        actions: [
          TextButton(
            key: const ValueKey('problem-report-copy'),
            onPressed: () async {
              await Clipboard.setData(ClipboardData(text: report));
              if (context.mounted) Navigator.of(context).pop();
              _snack('گزارش مشکل کپی شد', 'Problem report copied');
            },
            child: Text(t('کپی', 'Copy')),
          ),
          TextButton(
            key: const ValueKey('problem-report-share'),
            onPressed: () async {
              if (context.mounted) Navigator.of(context).pop();
              try {
                await _logChannel.invokeMethod<String>('shareLog', {
                  'filename': 'tipfree-problem-report.txt',
                  'text': report,
                });
              } catch (_) {
                await Clipboard.setData(ClipboardData(text: report));
                _snack('اشتراک‌گذاری انجام نشد؛ گزارش کپی شد',
                    'Share failed; report copied');
              }
            },
            child: Text(t('اشتراک‌گذاری', 'Share')),
          ),
        ],
      ),
    );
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
    adapters = buildAdapters(
        bridge: bridge,
        xrayHasProfile:
            _savedConfigs.isNotEmpty || _subscriptionLines.isNotEmpty);
  }

  final SyncedConnectionMemory memory =
      SyncedConnectionMemory(InMemoryMemoryStore());

  /// Recent country pings for best-country Auto; loaded once
  /// from native prefs, saved back only when a connect measured
  /// something new. No background probing, ever.
  CountryPingCache countryPings = CountryPingCache();
  bool _countryPingsLoaded = false;

  Future<void> _loadCountryPings() async {
    if (_countryPingsLoaded) return;
    _countryPingsLoaded = true;
    try {
      final raw =
          await _logChannel.invokeMethod<String>('getCountryPingCache');
      countryPings = CountryPingCache.decode(raw);
    } catch (_) {}
  }

  Future<void> _saveCountryPings() async {
    if (!countryPings.dirty) return;
    try {
      await _logChannel.invokeMethod<bool>(
          'setCountryPingCache', {'cache': countryPings.encode()});
      countryPings.markSaved();
    } catch (_) {}
  }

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
      // Exact Stitch update sheet: 44 primary circle, title,
      // mono version+size, پیشنهادی pill, glossy به‌روزرسانی /
      // surface بعداً. No changelog bullets in the manifest, so
      // none are faked here.
      final go = await showDialog<bool>(
        context: context,
        builder: (ctx) => Dialog(
          backgroundColor: tk.solid,
          shape: RoundedRectangleBorder(
              borderRadius: BorderRadius.circular(24)),
          insetPadding: const EdgeInsets.all(16),
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Row(children: [
                  Container(
                    width: 44,
                    height: 44,
                    alignment: Alignment.center,
                    decoration: BoxDecoration(
                        shape: BoxShape.circle, color: tk.primary),
                    child: Icon(Icons.system_update,
                        size: 16, color: tk.onPrimary),
                  ),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                            t('نسخه جدید در دسترس است',
                                'A new version is available'),
                            style: TextStyle(
                                fontSize: 16,
                                height: 24 / 16,
                                fontWeight: FontWeight.w600,
                                color: tk.text)),
                        const SizedBox(height: 4),
                        Directionality(
                          textDirection: TextDirection.ltr,
                          child: Align(
                            alignment: widget.fa
                                ? Alignment.centerRight
                                : Alignment.centerLeft,
                            child: Text(
                                'TipFree v${info.version} • ${(info.size / 1048576).toStringAsFixed(1)} MB',
                                style: TextStyle(
                                    fontFamily: 'monospace',
                                    fontSize: 12,
                                    height: 16 / 12,
                                    fontWeight: FontWeight.w500,
                                    color: tk.primary)),
                          ),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(width: 8),
                  Container(
                    padding: const EdgeInsets.symmetric(
                        horizontal: 12, vertical: 4),
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(999),
                      color: tk.primaryContainer,
                    ),
                    child: Text(t('پیشنهادی', 'Recommended'),
                        style: TextStyle(
                            fontSize: 12,
                            height: 16 / 12,
                            fontWeight: FontWeight.w500,
                            color: tk.onPrimaryContainer)),
                  ),
                ]),
                const SizedBox(height: 16),
                Row(children: [
                  Expanded(
                    child: _gradPill(t('به‌روزرسانی', 'Update'),
                        icon: Icons.download,
                        expand: true,
                        onTap: () => Navigator.pop(ctx, true)),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: _surfaceBtn(t('بعداً', 'Later'),
                        onTap: () => Navigator.pop(ctx, false)),
                  ),
                ]),
              ],
            ),
          ),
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
    final ok =
        await _logChannel.invokeMethod<bool>('installUpdate', {'path': path});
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

  /// Real measured speed-test values (download Mbps / ping ms);
  /// null until a real test ran — never fabricated.
  double? speedMbps;
  int? speedPingMs;
  bool speedViaVpn = false;

  /// Saved Xray profiles text (native truth, re-read for the
  /// Configs tab) and its subscription lines.
  String xrayProfilesText = '';
  bool xrayProfilesLoaded = false;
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
  bool autoFetchBusy = false;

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
    tab = widget.initialTabForTest.clamp(0, 4);
    if (widget.initialXrayProfilesForTest != null) {
      xrayProfilesText = widget.initialXrayProfilesForTest!;
      xrayProfilesLoaded = true;
    }
    exitCountry = widget.initialExitCountryForTest;
    exitIp = widget.initialExitIpForTest;
    if (widget.initialElapsedForTest != null) {
      elapsed = widget.initialElapsedForTest!;
    }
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
      _loadXrayProfiles();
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
      final action = await _logChannel.invokeMethod<String>('getLaunchAction');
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
      final raw = await _logChannel
          .invokeMethod<Map<dynamic, dynamic>>('getExtrasState');
      if (!mounted || raw == null) return;
      setState(() {
        extras = raw.map((k, v) => MapEntry(k.toString(), v));
        paused = extras['paused'] == true;
        pauseDeadlineMs = (extras['pauseDeadlineMs'] as num?)?.toInt() ?? 0;
      });
    } catch (_) {
      // Platform without extras channel; card stays hidden-safe.
    }
  }

  Future<void> _setExtra(String method, bool on) async {
    try {
      final raw = await _logChannel
          .invokeMethod<Map<dynamic, dynamic>>(method, {'on': on});
      if (!mounted) return;
      if (raw != null) {
        setState(() => extras = raw.map((k, v) => MapEntry(k.toString(), v)));
      }
      _log('extra $method -> $on');
    } catch (e) {
      _log('extra $method failed: $e');
      _snack('انجام نشد؛ جزئیات در تب فعالیت', 'Failed; details in Activity');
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
          final seconds = now.difference(_lastTrafficAt!).inMilliseconds / 1000;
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
        status = t('اجرای قبلی برنامه بسته شد؛ دلیلش در تب فعالیت ثبت شد',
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
    await _loadCountryPings();
    await memory.hydrate('default', lock);
    if (engine == 'Auto' && lock == 'BEST') {
      for (final c in CountryPingCache.exploreCountries) {
        await memory.hydrate('default', c);
      }
    }
    final orchestrator = Orchestrator(
      adapters,
      memory: memory,
      countryPings: countryPings,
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
    unawaited(_saveCountryPings());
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
      await _engageKillSwitch(result.reason == 'cancelled'
          ? 'connect cancelled'
          : 'connect failed');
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
                      ListTile(
                        leading: const Icon(Icons.speed),
                        title: Text(
                            t('بهترین پینگ (Auto با قفل کشور)',
                                'Best ping (Auto, country lock)'),
                            style: TextStyle(color: tk.text)),
                        trailing: lock == 'BEST'
                            ? Icon(Icons.check_circle, color: tk.green)
                            : null,
                        onTap: () => Navigator.pop(ctx, 'BEST'),
                      ),
                      if (query.isEmpty) ...[
                        Padding(
                          padding: const EdgeInsets.symmetric(vertical: 6),
                          child: Text(t('پیشنهادی', 'Suggested'),
                              style: TextStyle(
                                  fontWeight: FontWeight.w700,
                                  color: const Color(0xFF5F7FA6))),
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
    if (code == 'BEST') {
      return t('بهترین پینگ (Auto با قفل کشور)',
          'Best ping (Auto, country lock)');
    }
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
                      padding: const EdgeInsets.fromLTRB(_D.pagePad, 12, _D.pagePad, 4),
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
                            1 => _enginesTab(),
                            2 => _activityTab(),
                            3 => _configsTab(),
                            _ => _settingsTab(),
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
            start: 12,
            end: 12,
            bottom: 12,
            child: SafeArea(
                top: false, child: Center(child: _navBar())),
          ),
        ],
      ),
    );
  }

  Widget _background() {
    // Aurora design (approved preview 2026-12-30), applied over
    // the WHOLE screen in 3.0.49 (3.0.48 only tinted the top and
    // the device screenshot showed the old navy below): polar-
    // night dark / dawn light base, five soft rotated aurora
    // ribbons (emerald-cyan-violet-pink) from top to bottom and
    // tiny stars in dark mode.
    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [tk.bgTop, tk.bgBottom],
        ),
      ),
      child: LayoutBuilder(
        builder: (context, c) => Stack(children: [
          for (final (top, colors, angle) in [
            (0.00, [Color(0xFF2EE6A8), Color(0xFF22D3EE), Color(0xFF8B7CF6)], -0.05),
            (0.10, [Color(0xFFF472B6), Color(0xFF8B7CF6), Color(0xFF22D3EE)], 0.04),
            (0.24, [Color(0xFF2EE6A8), Color(0xFF38BDF8), Color(0xFFA394FF)], -0.03),
            (0.52, [Color(0xFF22D3EE), Color(0xFF2EE6A8), Color(0xFFF472B6)], 0.05),
            (0.80, [Color(0xFF8B7CF6), Color(0xFF22D3EE), Color(0xFF2EE6A8)], -0.04),
          ])
            Positioned(
              left: -c.maxWidth * 0.25,
              right: -c.maxWidth * 0.25,
              top: c.maxHeight * top,
              child: Transform.rotate(
                angle: angle,
                child: Container(
                  height: 90,
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: [
                        Colors.transparent,
                        colors[0].withValues(alpha: tk.dark ? 0.30 : 0.26),
                        colors[1].withValues(alpha: tk.dark ? 0.26 : 0.22),
                        colors[2].withValues(alpha: tk.dark ? 0.20 : 0.18),
                        Colors.transparent,
                      ],
                    ),
                  ),
                ),
              ),
            ),
          if (tk.dark)
            for (var i = 0; i < 42; i++)
              Positioned(
                left: (i * 97 % 100) / 100 * c.maxWidth,
                top: (i * 57 % 100) / 100 * c.maxHeight,
                child: Container(
                  width: i % 5 == 0 ? 2.4 : 1.4,
                  height: i % 5 == 0 ? 2.4 : 1.4,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: Colors.white
                        .withValues(alpha: i % 3 == 0 ? 0.55 : 0.30),
                  ),
                ),
              ),
        ]),
      ),
    );
  }

  Widget _header() {
    // Approved redesign header, one aligned line: ice double-peak
    // mark in a rounded well, TipsTopNetwork wordmark (Network in
    // brand blue) over «TipFree · version», green Free chip, then
    // language + theme round buttons. The theme button flips
    // light/dark and the choice persists via onThemeModeChanged.
    return Row(
      children: [
        Container(
          key: const ValueKey('brand-header'),
          width: 42,
          height: 42,
          alignment: Alignment.center,
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(14),
            color: tk.accent.withValues(alpha: tk.dark ? 0.16 : 0.10),
            border: Border.all(color: tk.border),
          ),
          child: SizedBox(
            width: 30,
            height: 24,
            child: CustomPaint(painter: DoublePeakPainter(dark: tk.dark)),
          ),
        ),
        const SizedBox(width: 10),
        Expanded(
          child: FittedBox(
            fit: BoxFit.scaleDown,
            alignment: AlignmentDirectional.centerStart,
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Directionality(
                  textDirection: TextDirection.ltr,
                  child: Row(
                    key: const ValueKey('brand-title'),
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text('TipsTop',
                          style: TextStyle(
                              fontSize: 18,
                              height: 1.25,
                              fontWeight: FontWeight.w900,
                              color: tk.text)),
                      Text('Network',
                          style: TextStyle(
                              fontSize: 18,
                              height: 1.25,
                              fontWeight: FontWeight.w900,
                              color: tk.dark
                                  ? const Color(0xFF4DB2FF)
                                  : tk.primary)),
                    ],
                  ),
                ),
                Text.rich(
                  TextSpan(children: [
                    TextSpan(
                        text: t('TipFree · نسخه ', 'TipFree · v')),
                    TextSpan(
                        text: currentVersion,
                        style: const TextStyle(fontFamily: 'monospace')),
                  ]),
                  maxLines: 1,
                  style: TextStyle(
                      fontSize: 11.5,
                      fontWeight: FontWeight.w600,
                      color: tk.muted),
                ),
              ],
            ),
          ),
        ),
        const SizedBox(width: 8),
        Container(
          key: const ValueKey('free-chip'),
          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(999),
            color: tk.green.withValues(alpha: tk.dark ? 0.16 : 0.10),
            border: Border.all(
                color: tk.green.withValues(alpha: tk.dark ? 0.55 : 0.45)),
          ),
          child: Row(mainAxisSize: MainAxisSize.min, children: [
            Container(
              width: 7,
              height: 7,
              decoration:
                  BoxDecoration(shape: BoxShape.circle, color: tk.green),
            ),
            const SizedBox(width: 6),
            Text(t('رایگان', 'Free'),
                style: TextStyle(
                    fontSize: 12,
                    fontWeight: FontWeight.w800,
                    color: tk.green)),
          ]),
        ),
        const SizedBox(width: 8),
        _circleLabel(widget.fa ? 'EN' : 'FA', widget.onToggleLang),
        const SizedBox(width: 8),
        _circleIcon(
            tk.dark ? Icons.light_mode : Icons.dark_mode,
            () => widget.onThemeModeChanged(
                tk.dark ? ShellThemeMode.light : ShellThemeMode.dark)),
      ],
    );
  }

  // .glossy-raised: surface + outline border + soft shadow.
  BoxDecoration get _roundDeco => BoxDecoration(
        color: tk.solid,
        borderRadius: BorderRadius.circular(999),
        border: Border.all(color: tk.border),
        boxShadow: [
          BoxShadow(
              color: (tk.dark
                      ? const Color(0xFF020A1C)
                      : const Color(0xFF0A1F44))
                  .withValues(alpha: tk.dark ? 0.55 : 0.14),
              blurRadius: tk.dark ? 20 : 16,
              spreadRadius: -4,
              offset: Offset(0, tk.dark ? 8 : 6)),
        ],
      );

  Widget _circleLabel(String label, VoidCallback onTap) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        child: Container(
          height: 36,
          padding: const EdgeInsets.symmetric(horizontal: 12),
          alignment: Alignment.center,
          decoration: _roundDeco,
          child: Text(label,
              style: TextStyle(
                  fontSize: 12,
                  height: 16 / 12,
                  fontWeight: FontWeight.w500,
                  color: tk.text)),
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
          width: 36,
          height: 36,
          alignment: Alignment.center,
          decoration: _roundDeco,
          child: Icon(icon, size: 16, color: tk.text),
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
          padding: const EdgeInsets.fromLTRB(_D.pagePad, 8, _D.pagePad, 140),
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
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
      decoration: _cardDeco(updateError != null ? tk.red : tk.green),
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

  // State ring law (approved redesign): disconnected = orange
  // ring, connecting = spinning amber, connected = green,
  // paused = amber. Same in light and dark.
  Color get _haloColor => connected
      ? const Color(0xFF22C55E)
      : (busy || paused)
          ? const Color(0xFFF59E0B)
          : _D.ringOrange;

  /// Three-state pill (قطع / در حال اتصال / متصل): the real state
  /// is tinted in its ring colour with a dot; the others stay
  /// muted. Display only — tapping the disc drives the state.
  Widget _statePills() {
    final states = <(String, bool, Color)>[
      (t('قطع', 'Disconnected'), !busy && !connected && !paused, _D.ringOrange),
      (t('در حال اتصال', 'Connecting'), busy, tk.amber),
      (t('متصل', 'Connected'), connected || paused, tk.green),
    ];
    return Container(
      key: const ValueKey('state-pills'),
      padding: const EdgeInsets.all(4),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(999),
        color: tk.surfaceVariant,
        border: Border.all(color: tk.border),
      ),
      child: Row(children: [
        for (final (label, active, color) in states)
          Expanded(
            flex: label.length > 8 ? 13 : 10,
            child: Container(
              height: 38,
              alignment: Alignment.center,
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(999),
                color: active
                    ? color.withValues(alpha: tk.dark ? 0.20 : 0.14)
                    : null,
              ),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Container(
                    width: 8,
                    height: 8,
                    decoration: BoxDecoration(
                        shape: BoxShape.circle,
                        color: active ? color : tk.muted.withValues(alpha: 0.5)),
                  ),
                  const SizedBox(width: 6),
                  Flexible(
                    child: Text(label,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                            fontSize: 12.5,
                            fontWeight: FontWeight.w800,
                            color: active
                                ? (tk.dark
                                    ? color
                                    : (color == _D.ringOrange
                                        ? const Color(0xFFC2410C)
                                        : color))
                                : tk.muted)),
                  ),
                ],
              ),
            ),
          ),
      ]),
    );
  }

  /// Compact live-step box — the ONLY live-step surface on home,
  /// pinned at the top (Armin's law). Shows the current real
  /// step (clean-IP scan included) + progress; tap opens the
  /// full Activity log. No big steps panel on home.
  Widget _liveStepBox() {
    final active = steps.lastWhere(
      (e) => e.state == StepState.testing || e.state == StepState.queued,
      orElse: () => steps.last,
    );
    final done = steps.where((e) => e.state == StepState.done).length;
    final detail = _cleanDetail(active);
    return Material(
      color: Colors.transparent,
      child: InkWell(
        key: const ValueKey('connect-checklist'),
        onTap: () => setState(() => tab = 2),
        borderRadius: BorderRadius.circular(_D.innerRadius),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 12),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(_D.innerRadius),
            color: tk.surface.withValues(alpha: 0.96),
            border: Border.all(
                color: tk.amber.withValues(alpha: tk.dark ? 0.45 : 0.55)),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Row(children: [
                _PulseDot(color: tk.amber),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    '\u2066${active.engine}\u2069 · ${switch (active.phase) {
                      StepPhase.scan => t('اسکن IP تمیز', 'clean-IP scan'),
                      StepPhase.start => t('شروع موتور', 'engine start'),
                      StepPhase.traffic => t('تست ترافیک واقعی', 'real-traffic test'),
                      StepPhase.exit => t('اثبات کشور خروجی', 'exit proof'),
                      StepPhase.tun => t('برقراری TUN', 'TUN up'),
                      StepPhase.connected => t('متصل', 'connected'),
                    }}'
                    '${detail.isEmpty ? '' : ' · \u2066$detail\u2069'}',
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                        fontSize: 12.5,
                        fontWeight: FontWeight.w700,
                        color: tk.text),
                  ),
                ),
                const SizedBox(width: 8),
                Directionality(
                  textDirection: TextDirection.ltr,
                  child: Text('$done/${steps.length}',
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 12,
                          fontWeight: FontWeight.w700,
                          color: tk.amber)),
                ),
              ]),
              const SizedBox(height: 10),
              LinearProgressIndicator(
                value: steps.isEmpty ? null : done / steps.length,
                minHeight: 6,
                borderRadius: BorderRadius.circular(999),
                color: tk.amber,
                backgroundColor: tk.amber.withValues(alpha: 0.22),
              ),
            ],
          ),
        ),
      ),
    );
  }

  /// Four aligned home tiles (preview): engines / countries /
  /// clean scan / security. Real destinations only.
  Widget _homeTiles() {
    Widget tile(String key, IconData icon, String title, String sub,
        VoidCallback onTap) {
      return Expanded(
        child: Material(
          color: Colors.transparent,
          child: InkWell(
            key: ValueKey(key),
            onTap: onTap,
            borderRadius: BorderRadius.circular(_D.cardRadius),
            child: Container(
              height: 90,
              padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 8),
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(_D.cardRadius),
                color: tk.surface,
                border: Border.all(color: tk.border),
                boxShadow: tk.cardShadow(tk.accent),
              ),
              child: Column(
                mainAxisAlignment: MainAxisAlignment.center,
                children: [
                  Icon(icon, size: 22, color: tk.cyan),
                  const SizedBox(height: 6),
                  Text(title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                          fontSize: 12.5,
                          fontWeight: FontWeight.w800,
                          color: tk.text)),
                  const SizedBox(height: 2),
                  FittedBox(
                    fit: BoxFit.scaleDown,
                    child: Text(sub,
                      maxLines: 1,
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 10.5,
                          fontWeight: FontWeight.w600,
                          color: tk.muted)),
                  ),
                ],
              ),
            ),
          ),
        ),
      );
    }

    return Row(
      key: const ValueKey('home-tiles'),
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        tile('home-tile-engines', Icons.hub_outlined, t('موتورها', 'Engines'),
            t('۸ موتور', '8 engines'), () => setState(() => tab = 1)),
        const SizedBox(width: 10),
        tile('home-tile-countries', Icons.public, t('کشورها', 'Countries'),
            t('قفل کشور', 'Country lock'), _pickCountry),
        const SizedBox(width: 10),
        tile('home-tile-clean', Icons.radar, t('اسکن تمیز', 'Clean scan'),
            'Clean IP', () => setState(() => tab = 1)),
        const SizedBox(width: 10),
        tile('home-tile-security', Icons.shield_outlined,
            t('امنیت', 'Security'), 'Kill Switch',
            () => setState(() => tab = 4)),
      ],
    );
  }

  /// «چرا این انتخاب شد؟» — factual only: the winning engine and
  /// proven exit that real traffic already passed through.
  Widget _whyCard() {
    final engineName = connectedEngine ?? engine;
    final country = _countryNameOnly(exitCountry);
    final ping = lastPingMs == null ? '' : ' · $lastPingMs ms';
    return Container(
      key: const ValueKey('why-card'),
      padding: const EdgeInsets.all(_D.cardPad),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(_D.cardRadius),
        color: tk.cyan.withValues(alpha: tk.dark ? 0.08 : 0.07),
        border: Border.all(
            color: tk.cyan.withValues(alpha: tk.dark ? 0.30 : 0.40)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(children: [
            Icon(Icons.lightbulb_outline, size: 18, color: tk.cyan),
            const SizedBox(width: 8),
            Text(t('چرا این انتخاب شد؟', 'Why this route?'),
                style: TextStyle(
                    fontSize: 14,
                    fontWeight: FontWeight.w900,
                    color: tk.dark ? tk.ice : tk.text)),
          ]),
          const SizedBox(height: 6),
          Text(
            t('$engineName با خروجی $country ترافیک واقعی رو رد کرد$ping؛ برای همین «متصل» اعلام شد.',
                '$engineName passed real traffic via $country$ping — that is why it shows connected.'),
            style: TextStyle(fontSize: 12.5, height: 1.8, color: tk.muted),
          ),
        ],
      ),
    );
  }

  Widget _connectMain() {
    // Approved redesign home: status headline, centred disc with
    // symmetric halo, three-state pill, location card with ping
    // chip + three real stats, why-card when connected, four
    // tiles, then the existing country lock / traffic / pause /
    // speed / magic surfaces. Live steps only in the small top
    // box while connecting. «Connected» still only after real
    // traffic (logic untouched).
    final statusText = paused
        ? t('مکث — اینترنت مستقیم می‌رود', 'Paused — traffic goes direct')
        : connected
            ? t('متصل — ترافیک شما محافظت می‌شود',
                'Connected — your traffic is protected')
            : busy
                ? t('برقراری تونل امن در ۵ مرحله...',
                    'Establishing the secure tunnel in 5 steps...')
                : t('قطع — آماده برای اتصال امن',
                    'Disconnected — ready for a secure connection');
    final headline = paused
        ? t('اتصال در مکثه', 'Connection paused')
        : connected
            ? t('اتصال امن برقراره', 'Secure connection is on')
            : busy
                ? t('در حال برقراری اتصال امن', 'Building your secure route')
                : t('آماده‌ی اتصال امن', 'Ready for a secure connection');
    final headlineColor = connected
        ? tk.green
        : busy
            ? tk.amber
            : tk.text;
    final showLiveBox = busy || (steps.isNotEmpty && !connected && !paused);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        if (showLiveBox) ...[
          _liveStepBox(),
          const SizedBox(height: _D.cardGap),
        ],
        Text(headline,
            textAlign: TextAlign.center,
            style: TextStyle(
                fontSize: 22,
                fontWeight: FontWeight.w900,
                color: headlineColor)),
        const SizedBox(height: 6),
        Row(mainAxisAlignment: MainAxisAlignment.center, children: [
          Container(
            width: 10,
            height: 10,
            decoration:
                BoxDecoration(shape: BoxShape.circle, color: _haloColor),
          ),
          const SizedBox(width: 8),
          Flexible(
            child: Text(statusText,
                key: const ValueKey('connect-status'),
                textAlign: TextAlign.center,
                style: TextStyle(fontSize: 13.5, color: tk.muted)),
          ),
        ]),
        Center(
            child: KeyedSubtree(
                key: const ValueKey('power-disc'), child: _powerDisc(176))),
        _statePills(),
        const SizedBox(height: _D.cardGap),
        _myLocationCard(),
        if (connected) ...[
          const SizedBox(height: _D.cardGap),
          _whyCard(),
        ],
        const SizedBox(height: _D.cardGap),
        _homeTiles(),
        const SizedBox(height: _D.cardGap),
        _countryLockCard(),
        const SizedBox(height: _D.cardGap),
        _trafficRow(),
        if (connected || paused) ...[
          const SizedBox(height: _D.cardGap),
          Row(children: [
            Expanded(
              child: !paused
                  ? _gradPill(t('مکث', 'Pause'),
                      key: const ValueKey('pause-vpn'),
                      icon: Icons.pause_circle_outline,
                      expand: true,
                      onTap: _pauseDialog)
                  : _gradPill(
                      t('ادامه (${pauseRemaining(pauseDeadlineMs, DateTime.now()).inMinutes + 1} دقیقه مانده)',
                          'Resume (${pauseRemaining(pauseDeadlineMs, DateTime.now()).inMinutes + 1} min left)'),
                      key: const ValueKey('resume-vpn'),
                      icon: Icons.play_circle_outline,
                      expand: true,
                      onTap: _resumeVpn),
            ),
            const SizedBox(width: 8),
            Expanded(
              child: _surfaceBtn(
                  speedTesting
                      ? t('در حال تست سرعت…', 'Testing speed…')
                      : t('تست سرعت مسیر', 'Route speed test'),
                  key: const ValueKey('speed-test'),
                  icon: Icons.speed,
                  onTap: speedTesting ? null : _runSpeedTest),
            ),
          ]),
          if (speedResult.isNotEmpty) ...[
            const SizedBox(height: _D.cardGap),
            _speedResultCard(),
          ],
        ],
        if (status.isNotEmpty && !connected) ...[
          const SizedBox(height: _D.cardGap),
          Text(status,
              textAlign: TextAlign.center,
              style: TextStyle(fontSize: 12, color: tk.red)),
        ],
        const SizedBox(height: _D.cardGap),
        _magicCard(),
      ],
    );
  }

  String get _connectElapsedHms {
    final sec = connectElapsed.inSeconds;
    String two(int v) => v.toString().padLeft(2, '0');
    return '${two(sec ~/ 3600)}:${two((sec % 3600) ~/ 60)}:${two(sec % 60)}';
  }

  /// Preview speed-result card with real measured values only:
  /// measured download + ping from the route test, current real
  /// upload rate; jitter/loss are not measured, so they are not
  /// shown (never fabricated).
  /// Exact Stitch speed-test result + live-traffic detail
  /// cards (speed frame): سنجش کیفیت تونل, download/upload
  /// boxes, ping/jitter/loss row, retest pill; traffic graph
  /// card with legend, -60s/-30s/NOW, peak + session volume.
  /// Jitter/loss/session are not measured -> —, never faked.
  Widget _speedResultCard() {
    final failed = speedMbps == null;
    final grade = (speedMbps ?? 0) >= 30
        ? t('عالی', 'Excellent')
        : (speedMbps ?? 0) >= 10
            ? t('خوب', 'Good')
            : t('متوسط', 'Fair');
    String mbps(double v) => v > 0 ? v.toStringAsFixed(1) : '—';
    Widget box(String label, IconData icon, Color iconColor, double value,
            Color fill, Color fg) =>
        Container(
          padding: const EdgeInsets.all(12),
          decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(20), color: fill),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(children: [
                Icon(icon, size: 16, color: iconColor),
                const SizedBox(width: 4),
                Text(label,
                    style: TextStyle(
                        fontSize: 12,
                        height: 16 / 12,
                        fontWeight: FontWeight.w500,
                        color: fg)),
              ]),
              const SizedBox(height: 4),
              Directionality(
                textDirection: TextDirection.ltr,
                child: Text(value > 0 ? '${mbps(value)} Mbps' : '—',
                    style: TextStyle(
                        fontFamily: 'monospace',
                        fontSize: 24,
                        height: 32 / 24,
                        fontWeight: FontWeight.w700,
                        color: fg)),
              ),
            ],
          ),
        );
    Widget metric(String label, String value, Color color) => Column(
          children: [
            Text(label,
                style: TextStyle(
                    fontSize: 12,
                    height: 16 / 12,
                    fontWeight: FontWeight.w500,
                    color: tk.muted)),
            const SizedBox(height: 4),
            Directionality(
              textDirection: TextDirection.ltr,
              child: Text(value,
                  style: TextStyle(
                      fontFamily: 'monospace',
                      fontSize: 13,
                      height: 20 / 13,
                      color: color)),
            ),
          ],
        );
    final peak = downSamples.isEmpty
        ? 0.0
        : downSamples.reduce((a, b) => a > b ? a : b) * 8 / 1000000;
    return Column(
      key: const ValueKey('speed-result-card'),
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _glassCard(child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(children: [
              Icon(Icons.speed, size: 16, color: tk.primary),
              const SizedBox(width: 8),
              Expanded(
                  child: Text(t('سنجش کیفیت تونل', 'Tunnel quality'),
                      style: TextStyle(fontSize: 16, height: 24 / 16, fontWeight: FontWeight.w600, color: tk.text))),
              if (!failed)
                Container(
                  padding:
                      const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(999),
                    color: tk.green.withValues(alpha: .15),
                  ),
                  child: Text(grade,
                      style: TextStyle(
                          fontSize: 12,
                          height: 16 / 12,
                          fontWeight: FontWeight.w500,
                          color: tk.green)),
                ),
            ]),
            const SizedBox(height: 12),
            if (failed)
              Text(
                  t('تست سرعت ناموفق بود؛ اتصال را بررسی کن',
                          'Speed test failed; check the connection'),
                  style: TextStyle(
                      fontSize: 14, height: 22 / 14, color: tk.muted))
            else ...[
              Row(children: [
                Expanded(
                    child: box(t('دانلود', 'Download'), Icons.arrow_downward,
                        tk.primary, speedMbps ?? 0, tk.primaryContainer,
                        tk.onPrimaryContainer)),
                const SizedBox(width: 8),
                Expanded(
                    child: box(t('آپلود', 'Upload'), Icons.arrow_upward,
                        tk.orange, 0, tk.surfaceVariant, tk.text)),
              ]),
              const SizedBox(height: 12),
              Divider(height: 1, color: tk.border),
              const SizedBox(height: 12),
              Row(children: [
                Expanded(
                    child: metric(
                        t('پینگ', 'Ping'),
                        speedPingMs != null ? '$speedPingMs ms' : '—',
                        tk.green)),
                Expanded(child: metric(t('جیتر', 'Jitter'), '—', tk.text)),
                Expanded(
                    child: metric(t('اتلاف بسته', 'Packet loss'), '—', tk.text)),
              ]),
            ],
            const SizedBox(height: 12),
            _gradPill(t('تست مجدد سرعت', 'Retest speed'),
                key: const ValueKey('speed-result-retest'),
                icon: Icons.refresh,
                expand: true,
                onTap: speedTesting ? null : _runSpeedTest),
          ],
        )),
        const SizedBox(height: 16),
        _glassCard(child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(children: [
              Expanded(
                  child: Text(t('نمودار ترافیک زنده', 'Live traffic chart'),
                      style: TextStyle(fontSize: 16, height: 24 / 16, fontWeight: FontWeight.w600, color: tk.text))),
              Container(
                  width: 8,
                  height: 8,
                  decoration: BoxDecoration(
                      shape: BoxShape.circle, color: tk.accent)),
              const SizedBox(width: 4),
              Text(t('دانلود', 'Download'),
                  style: TextStyle(
                      fontSize: 12,
                      height: 16 / 12,
                      fontWeight: FontWeight.w500,
                      color: tk.muted)),
              const SizedBox(width: 8),
              Container(
                  width: 8,
                  height: 8,
                  decoration: BoxDecoration(
                      shape: BoxShape.circle, color: tk.orange)),
              const SizedBox(width: 4),
              Text(t('آپلود', 'Upload'),
                  style: TextStyle(
                      fontSize: 12,
                      height: 16 / 12,
                      fontWeight: FontWeight.w500,
                      color: tk.muted)),
            ]),
            const SizedBox(height: 12),
            Container(
              height: 144,
              padding: const EdgeInsets.all(8),
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(20),
                color: tk.surfaceVariant,
              ),
              child: CustomPaint(
                painter: _TrafficGraphPainter(
                    down: graphPoints(downSamples),
                    up: graphPoints(upSamples),
                    downColor: tk.accent,
                    upColor: tk.orange),
                size: Size.infinite,
              ),
            ),
            const SizedBox(height: 4),
            const Directionality(
              textDirection: TextDirection.ltr,
              child: Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                children: [
                  Text('-60s',
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 12,
                          height: 16 / 12,
                          fontWeight: FontWeight.w500)),
                  Text('-30s',
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 12,
                          height: 16 / 12,
                          fontWeight: FontWeight.w500)),
                  Text('NOW',
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 12,
                          height: 16 / 12,
                          fontWeight: FontWeight.w500)),
                ],
              ),
            ),
            const SizedBox(height: 12),
            Row(children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(t('بیشینه سرعت', 'Peak speed'),
                        style: TextStyle(
                            fontSize: 12,
                            height: 16 / 12,
                            fontWeight: FontWeight.w500,
                            color: tk.muted)),
                    const SizedBox(height: 4),
                    Directionality(
                      textDirection: TextDirection.ltr,
                      child: Text(peak > 0 ? '${peak.toStringAsFixed(1)} Mbps' : '—',
                          style: TextStyle(
                              fontFamily: 'monospace',
                              fontSize: 13,
                              height: 20 / 13,
                              color: tk.text)),
                    ),
                  ],
                ),
              ),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(t('حجم مصرفی نشست', 'Session volume'),
                        style: TextStyle(
                            fontSize: 12,
                            height: 16 / 12,
                            fontWeight: FontWeight.w500,
                            color: tk.muted)),
                    const SizedBox(height: 4),
                    Text('—',
                        style: TextStyle(
                            fontFamily: 'monospace',
                            fontSize: 13,
                            height: 20 / 13,
                            color: tk.text)),
                  ],
                ),
              ),
            ]),
          ],
        )),
      ],
    );
  }

  String get _discTitle => paused
      ? t('مکث', 'Paused')
      : connected
          ? t('متصل', 'Connected')
          : busy
              ? t('در حال اتصال', 'Connecting')
              : t('اتصال', 'Connect');

  String get _discSubtitle => paused
      ? t('مکث — برای ادامه بزن', 'Paused — tap to resume')
      : connected
          ? t('متصل — برای قطع بزن', 'Connected — tap to disconnect')
          : busy
              ? t('در حال اتصال — برای لغو بزن', 'Connecting — tap to cancel')
              : t('قطع — برای اتصال بزن', 'Disconnected — tap to connect');

  Widget _powerDisc(double size) {
    // Approved redesign disc: ONE symmetric radial halo centred
    // behind the disc (never clipped — the wrap reserves halo
    // room on every side), a state-colour ring inside the disc
    // edge (orange / amber / green), spinning amber arc while
    // connecting, and a single soft shadow straight below.
    // No offset coloured shadows, no bad top shadow.
    final wrap = size + 56;
    final timerText = (connected || paused)
        ? _elapsedText
        : busy
            ? _connectElapsedHms
            : '00:00:00';
    return Semantics(
      button: true,
      label: _discSubtitle,
      child: SizedBox(
        width: wrap,
        height: wrap,
        child: AnimatedBuilder(
          animation: Listenable.merge([_pulse, _orbit, _breathe]),
          builder: (context, _) {
            return Stack(
              alignment: Alignment.center,
              clipBehavior: Clip.none,
              children: [
                Transform.scale(
                  scale: connected ? 1 + 0.03 * _breathe.value : 1.0,
                  child: Container(
                    key: const ValueKey('state-halo'),
                    width: wrap,
                    height: wrap,
                    decoration: BoxDecoration(
                      shape: BoxShape.circle,
                      gradient: RadialGradient(
                        colors: [
                          _haloColor.withValues(
                              alpha: tk.dark ? 0.30 : 0.22),
                          const Color(0xFF8B7CF6)
                              .withValues(alpha: tk.dark ? 0.18 : 0.12),
                          _haloColor.withValues(alpha: 0),
                        ],
                        stops: const [0, 0.55, 0.72],
                      ),
                    ),
                  ),
                ),
                if (busy)
                  CustomPaint(
                    size: Size(size + 28, size + 28),
                    painter: _OrbitPainter(_orbit.value, const Color(0xFFF59E0B),
                        thick: true),
                  ),
                Material(
                  color: Colors.transparent,
                  child: InkWell(
                    onTap: _onDiscTap,
                    customBorder: const CircleBorder(),
                    child: Container(
                      width: size,
                      height: size,
                      decoration: BoxDecoration(
                        shape: BoxShape.circle,
                        gradient: const LinearGradient(
                          begin: Alignment.topLeft,
                          end: Alignment.bottomRight,
                          colors: [
                            Color(0xFF2EE6A8),
                            Color(0xFF22D3EE),
                            Color(0xFF2F7FE0),
                            Color(0xFF8B7CF6),
                          ],
                          stops: [0, 0.38, 0.72, 1],
                        ),
                        boxShadow: [
                          BoxShadow(
                              color: const Color(0xFF0A3D7A)
                                  .withValues(alpha: tk.dark ? 0.55 : 0.35),
                              blurRadius: 36,
                              spreadRadius: -12,
                              offset: const Offset(0, 18)),
                        ],
                      ),
                      child: Container(
                        margin: const EdgeInsets.all(9),
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          border: Border.all(color: Colors.white.withValues(alpha: 0.85), width: 2.5),
                        ),
                        child: Column(
                          mainAxisAlignment: MainAxisAlignment.center,
                          children: [
                            const Icon(Icons.power_settings_new,
                                size: 42, color: Colors.white),
                            const SizedBox(height: 6),
                            Text(
                              _discTitle,
                              textAlign: TextAlign.center,
                              maxLines: 1,
                              style: const TextStyle(
                                  fontSize: 18,
                                  fontWeight: FontWeight.w900,
                                  color: Colors.white),
                            ),
                            const SizedBox(height: 4),
                            Directionality(
                              textDirection: TextDirection.ltr,
                              child: Text(timerText,
                                  key: const ValueKey('connect-timer'),
                                  style: TextStyle(
                                      fontFamily: 'monospace',
                                      fontSize: 12,
                                      fontWeight: FontWeight.w600,
                                      color: Colors.white
                                          .withValues(alpha: 0.9))),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ),
              ],
            );
          },
        ),
      ),
    );
  }

  BoxDecoration _cardDeco(Color glow, {double radius = _D.cardRadius}) =>
      BoxDecoration(
        borderRadius: BorderRadius.circular(radius),
        color: tk.surface,
        border: Border.all(color: tk.border),
        boxShadow: tk.cardShadow(glow),
      );

  /// Approved redesign card: radius 20, solid surface (white in
  /// light, #163468 in dark), hairline border, one soft shadow,
  /// 16 padding. Same geometry in both themes.
  Widget _glassCard({
    Key? key,
    required Widget child,
    Color? glow,
    double radius = _D.cardRadius,
    EdgeInsetsGeometry padding = const EdgeInsets.all(_D.cardPad),
    EdgeInsetsGeometry? margin,
    Color? fill,
    Color? borderColor,
    double borderWidth = 1,
  }) {
    return Container(
      key: key,
      margin: margin,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(radius),
        color: fill ?? tk.surface,
        border: Border.all(
            color: borderColor ?? tk.border, width: borderWidth),
        boxShadow: tk.cardShadow(glow ?? tk.accent),
      ),
      child: Padding(
        padding: padding,
        child: Material(color: Colors.transparent, child: child),
      ),
    );
  }

  /// Stitch glossy-primary pill: linear #1668C4 -> #0D47A1,
  /// rounded-full, label text. (alt = orange, superset extras.)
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
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
          alignment: Alignment.center,
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(999),
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: alt
                  ? const [Color(0xFFFFA040), Color(0xFFF57C00)]
                  : const [Color(0xFF07976A), Color(0xFF0891B2), Color(0xFF6D5DF0)],
            ),
            boxShadow: [
              BoxShadow(
                color: (alt
                        ? const Color(0xFFFF8A1E)
                        : const Color(0xFF1565C0))
                    .withValues(alpha: onTap == null ? 0.15 : 0.45),
                blurRadius: 20,
                spreadRadius: -4,
                offset: const Offset(0, 8),
              ),
            ],
          ),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              if (icon != null) ...[
                Icon(icon, size: 16, color: Colors.white),
                const SizedBox(width: 4),
              ],
              Flexible(
                child: Text(label,
                    maxLines: 1,
                    textAlign: TextAlign.center,
                    overflow: TextOverflow.ellipsis,
                    style: const TextStyle(
                        fontSize: 12,
                        height: 16 / 12,
                        fontWeight: FontWeight.w500,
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
        padding: const EdgeInsets.only(bottom: 12),
        child: Text(title,
            style: TextStyle(
                fontSize: 16,
                height: 24 / 16,
                fontWeight: FontWeight.w600,
                color: tk.text)),
      );

  /// Preview settings row: bold title + small subtitle + trailing.
  Widget _previewRow({
    required String title,
    String? subtitle,
    Widget? trailing,
    bool last = false,
  }) {
    return Container(
      padding: const EdgeInsets.symmetric(vertical: 12),
      decoration: BoxDecoration(
        border: last ? null : Border(bottom: BorderSide(color: tk.border)),
      ),
      child: Row(
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(title,
                    style: TextStyle(
                        fontSize: 16,
                        height: 24 / 16,
                        fontWeight: FontWeight.w600,
                        color: tk.text)),
                if (subtitle != null && subtitle.isNotEmpty) ...[
                  const SizedBox(height: 4),
                  Text(subtitle,
                      style: TextStyle(
                          fontSize: 14, height: 22 / 14, color: tk.muted)),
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

  /// Stitch chip: px-12 py-4 rounded-full surface + outline;
  /// selected glossy-primary.
  Widget _previewChip(String label,
      {Key? key, required bool selected, required VoidCallback onTap}) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        key: key,
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(999),
            gradient: selected
                ? const LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [Color(0xFF2196F3), Color(0xFF1565C0)],
                  )
                : null,
            color: selected ? null : tk.solid,
            border: selected ? null : Border.all(color: tk.border),
            boxShadow: [
              BoxShadow(
                  color: (tk.dark
                          ? const Color(0xFF020A1C)
                          : const Color(0xFF0A1F44))
                      .withValues(
                          alpha: selected ? 0.45 : (tk.dark ? 0.55 : 0.14)),
                  blurRadius: selected ? 20 : 16,
                  spreadRadius: -4,
                  offset: Offset(0, selected ? 8 : 6)),
            ],
          ),
          child: Text(label,
              style: TextStyle(
                  fontSize: 12,
                  height: 16 / 12,
                  fontWeight: FontWeight.w500,
                  color: selected ? Colors.white : tk.text)),
        ),
      ),
    );
  }

  /// Stitch page title headline-lg 24/32 w700 + body-md subtitle.
  Widget _screenTitle(String title, [String? subtitle]) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(title,
            style: TextStyle(
                fontSize: 21,
                height: 1.4,
                fontWeight: FontWeight.w900,
                color: tk.text)),
        if (subtitle != null) ...[
          const SizedBox(height: 4),
          Text(subtitle,
              style:
                  TextStyle(fontSize: 14, height: 22 / 14, color: tk.muted)),
        ],
      ],
    );
  }

  /// Stitch glass shell rounded-xl (24); selected = primary
  /// container fill + 2px accent-blue border.
  Widget _previewShell({
    Key? key,
    required Widget child,
    bool selected = false,
    VoidCallback? onTap,
    EdgeInsetsGeometry padding = const EdgeInsets.all(16),
    double radius = _D.cardRadius,
  }) {
    final box = Container(
      key: key,
      padding: padding,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(radius),
        color: selected
            ? tk.primaryContainer.withValues(alpha: tk.dark ? 0.8 : 0.9)
            : tk.surface,
        border: Border.all(
            color: selected ? tk.accent : tk.border,
            width: selected ? 2 : 1),
        boxShadow: tk.cardShadow(tk.accent),
      ),
      child: child,
    );
    if (onTap == null) return box;
    return Material(
      color: Colors.transparent,
      child: InkWell(
          onTap: onTap,
          borderRadius: BorderRadius.circular(radius),
          child: box),
    );
  }

  /// Stitch round icon: 36px surface-variant circle, primary icon.
  Widget _miniBtn(String label,
      {Key? key, IconData? icon, VoidCallback? onTap}) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        key: key,
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(999),
            color: tk.surfaceVariant,
          ),
          child: FittedBox(
            fit: BoxFit.scaleDown,
            child: Row(mainAxisSize: MainAxisSize.min, children: [
              if (icon != null) ...[
                Icon(icon, size: 16, color: tk.primary),
                const SizedBox(width: 4),
              ],
              Text(label,
                  style: TextStyle(
                      fontSize: 12,
                      height: 16 / 12,
                      fontWeight: FontWeight.w500,
                      color: tk.text)),
            ]),
          ),
        ),
      ),
    );
  }

  /// Preview segmented control (language / theme).
  Widget _segmented(List<(String, bool, VoidCallback, Key?)> options,
      {bool amberSelected = false, bool expand = false}) {
    return Container(
      padding: const EdgeInsets.all(4),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(999),
        color: tk.surfaceVariant,
      ),
      child: Row(
          mainAxisSize: expand ? MainAxisSize.max : MainAxisSize.min,
          children: [
            for (final (label, selected, onTap, key) in options)
              if (expand)
                Expanded(
                    child: _segmentedOption(
                        label, selected, onTap, key, amberSelected))
              else
                _segmentedOption(label, selected, onTap, key, amberSelected),
          ]),
    );
  }

  Widget _segmentedOption(String label, bool selected, VoidCallback onTap,
      Key? key, bool amberSelected) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        key: key,
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(999),
            gradient: selected
                ? LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: amberSelected
                        ? const [Color(0xFFFFB74D), Color(0xFFF59E0B)]
                        : const [Color(0xFF2196F3), Color(0xFF1565C0)],
                  )
                : null,
          ),
          child: Text(label,
              maxLines: 1,
              style: TextStyle(
                  fontSize: 12,
                  height: 16 / 12,
                  fontWeight: FontWeight.w500,
                  color: selected ? Colors.white : tk.text)),
        ),
      ),
    );
  }

  String _flag(String? code) {
    if (code == null || code.length != 2) return '';
    final up = code.toUpperCase();
    return String.fromCharCodes(up.codeUnits.map((c) => 0x1F1E6 + c - 0x41));
  }

  /// Approved redesign Engines + Countries page: aligned engine
  /// rows in one card (icon well, name + subtitle on one line,
  /// radio/check), Auto marked «پیشنهادی», Geph free countries
  /// in green, then the country-lock card. Selection behaviour
  /// (_selectEngine) unchanged.
  Widget _enginesTab() {
    Widget row(String name, bool last) {
      final selected = engine == name;
      return Material(
        color: Colors.transparent,
        child: InkWell(
          key: ValueKey('engine-tile-$name'),
          onTap: () => _selectEngine(name),
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 9),
            decoration: BoxDecoration(
              color: selected
                  ? tk.green.withValues(alpha: tk.dark ? 0.10 : 0.08)
                  : null,
              border: last
                  ? null
                  : Border(bottom: BorderSide(color: tk.border)),
            ),
            child: Row(children: [
              Container(
                width: 36,
                height: 36,
                alignment: Alignment.center,
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(12),
                  color: tk.surfaceVariant,
                  border: Border.all(color: tk.border),
                ),
                child: Icon(_railMeta[name]!.$2, size: 18, color: tk.cyan),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(children: [
                      Directionality(
                        textDirection: TextDirection.ltr,
                        child: Text(name,
                            maxLines: 1,
                            style: TextStyle(
                                fontSize: 14.5,
                                fontWeight: FontWeight.w900,
                                color: tk.text)),
                      ),
                      if (name == 'Auto') ...[
                        const SizedBox(width: 8),
                        Container(
                          padding: const EdgeInsets.symmetric(
                              horizontal: 8, vertical: 2),
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(999),
                            color: tk.green
                                .withValues(alpha: tk.dark ? 0.15 : 0.10),
                            border: Border.all(
                                color: tk.green.withValues(alpha: 0.45)),
                          ),
                          child: Text(t('پیشنهادی', 'Recommended'),
                              style: TextStyle(
                                  fontSize: 10,
                                  fontWeight: FontWeight.w800,
                                  color: tk.green)),
                        ),
                      ],
                    ]),
                    const SizedBox(height: 2),
                    Text(
                      name == 'Geph'
                          ? t('رایگان: هلند، لهستان، لیتوانی، کانادا',
                              'Free: Netherlands, Poland, Lithuania, Canada')
                          : widget.fa
                              ? _engineSubtitle[name]!.$1
                              : _engineSubtitle[name]!.$2,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                          fontSize: 11.5,
                          fontWeight: FontWeight.w600,
                          color: name == 'Geph' ? tk.green : tk.muted),
                    ),
                  ],
                ),
              ),
              const SizedBox(width: 10),
              Container(
                width: 24,
                height: 24,
                alignment: Alignment.center,
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  color: selected ? tk.green : null,
                  border: Border.all(
                      color: selected
                          ? tk.green
                          : tk.muted.withValues(alpha: 0.55),
                      width: 2),
                ),
                child: selected
                    ? const Icon(Icons.check, size: 14, color: Colors.white)
                    : null,
              ),
            ]),
          ),
        ),
      );
    }

    return _page([
      Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Expanded(
            child: _screenTitle(
                t('موتورها و کشورها', 'Engines & countries'),
                t('Auto خودش بهترین موتور و کشور رو پیدا می‌کنه',
                    'Auto finds the best engine and country itself')),
          ),
          const SizedBox(width: 8),
          Container(
            key: const ValueKey('selected-engine-badge'),
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 5),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(999),
              color: tk.accent.withValues(alpha: tk.dark ? 0.18 : 0.10),
              border: Border.all(color: tk.accent.withValues(alpha: 0.45)),
            ),
            child: Text(t('۸ موتور', '8 engines'),
                style: TextStyle(
                    fontSize: 11.5,
                    fontWeight: FontWeight.w800,
                    color: tk.dark ? tk.ice : tk.primary)),
          ),
        ],
      ),
      const SizedBox(height: _D.cardGap),
      _glassCard(
        key: const ValueKey('engine-list-card'),
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
        child: Column(children: [
          for (var i = 0; i < engines.length; i++)
            row(engines[i], i == engines.length - 1),
        ]),
      ),
      const SizedBox(height: _D.cardGap),
      _countryLockCard(keyPrefix: 'engines-lock-chip'),
    ]);
  }

  /// Preview connection-magic card on home: real probe result and
  /// «اتصال با پیشنهاد» (the same probe the wizard dialog uses).
  Widget _magicCard() {
    final rec = wizardRec;
    return _glassCard(
      key: const ValueKey('magic-card'),
      glow: tk.orange,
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
                  fontSize: 13.5, fontWeight: FontWeight.w800, color: tk.text),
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

  String _countryNameOnly(String? code) {
    if (code == null || code.isEmpty) return '—';
    if (code == 'BEST') return t('بهترین پینگ', 'Best ping');
    for (final c in _countries) {
      if (c.$1 == code.toUpperCase()) return widget.fa ? c.$2 : c.$3;
    }
    return code;
  }

  /// Approved redesign location card: pin well, country title,
  /// exit IP / route subtitle, green ping chip, and three real
  /// stats (duration / winning engine / download rate).
  /// Real values only: country/IP/ping/rate or —, never invented.
  /// Tap opens the full country list (unchanged behaviour).
  Widget _myLocationCard() {
    final live = connected && !paused;
    final title = connected
        ? _countryNameOnly(exitCountry)
        : lock == 'BEST'
            ? t('بهترین کشور (BEST)', 'Best country (BEST)')
            : lock != null
                ? _countryNameOnly(lock)
                : t('خودکار — بهترین مسیر', 'Auto — best route');
    final subtitle = connected && exitIp != null
        ? null
        : busy
            ? t('در حال ساخت مسیر امن…', 'Building the secure route…')
            : '${t('موتور', 'Engine')} ${connectedEngine ?? engine} · ${t('انتخاب خودکار سریع‌ترین مسیر', 'fastest route picked automatically')}';
    Widget stat(String label, String value) => Expanded(
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 9),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(_D.innerRadius),
              color: tk.surfaceVariant,
              border: Border.all(color: tk.border),
            ),
            child: Column(children: [
              Directionality(
                textDirection: TextDirection.ltr,
                child: Text(value,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                        fontFamily: 'monospace',
                        fontSize: 14,
                        fontWeight: FontWeight.w900,
                        color: tk.text)),
              ),
              const SizedBox(height: 3),
              Text(label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                      fontSize: 10.5,
                      fontWeight: FontWeight.w700,
                      color: tk.muted)),
            ]),
          ),
        );
    return _glassCard(
      key: const ValueKey('my-location-card'),
      child: Semantics(
        button: true,
        label: t('انتخاب کشور از کارت لوکیشن من',
            'Choose country from my location card'),
        child: Material(
          color: Colors.transparent,
          child: InkWell(
            onTap: _pickCountry,
            borderRadius: BorderRadius.circular(_D.cardRadius),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Row(children: [
                  Container(
                    width: 44,
                    height: 44,
                    alignment: Alignment.center,
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(15),
                      color: tk.cyan.withValues(alpha: tk.dark ? 0.14 : 0.10),
                      border: Border.all(
                          color: tk.cyan
                              .withValues(alpha: tk.dark ? 0.30 : 0.40)),
                    ),
                    child: Icon(Icons.location_on_outlined,
                        size: 23, color: tk.cyan),
                  ),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(title,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                                fontSize: 16.5,
                                fontWeight: FontWeight.w900,
                                color: tk.text)),
                        const SizedBox(height: 2),
                        Directionality(
                          textDirection:
                              widget.fa ? TextDirection.rtl : TextDirection.ltr,
                          child: subtitle != null
                              ? Text(subtitle,
                                  maxLines: 2,
                                  style: TextStyle(
                                      fontSize: 12,
                                      fontWeight: FontWeight.w600,
                                      color: tk.muted))
                              : Text.rich(
                                  TextSpan(children: [
                                    TextSpan(
                                        text:
                                            '${t('IP خروجی', 'Exit IP')} '),
                                    TextSpan(
                                        text: '\u2066${exitIp ?? ''}\u2069',
                                        style: const TextStyle(
                                            fontFamily: 'monospace')),
                                  ]),
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                      fontSize: 12,
                                      fontWeight: FontWeight.w600,
                                      color: tk.muted)),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(width: 10),
                  Container(
                    key: const ValueKey('ping-chip'),
                    padding: const EdgeInsets.symmetric(
                        horizontal: 11, vertical: 6),
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(999),
                      color: tk.green
                          .withValues(alpha: tk.dark ? 0.14 : 0.10),
                      border: Border.all(
                          color: tk.green
                              .withValues(alpha: tk.dark ? 0.45 : 0.50)),
                    ),
                    child: Directionality(
                      textDirection: TextDirection.ltr,
                      child: Text(
                          lastPingMs == null ? '— ms' : '$lastPingMs ms',
                          style: TextStyle(
                              fontFamily: 'monospace',
                              fontSize: 12.5,
                              fontWeight: FontWeight.w800,
                              color: tk.green)),
                    ),
                  ),
                ]),
                const SizedBox(height: 12),
                Row(children: [
                  stat(t('سرعت دانلود', 'Download'),
                      live ? '${(downRate * 8 / 1000000).toStringAsFixed(1)} Mbps' : '—'),
                  const SizedBox(width: 8),
                  stat(t('موتور برنده', 'Winning engine'),
                      connectedEngine ?? engine),
                  const SizedBox(width: 8),
                  stat(t('مدت اتصال', 'Duration'),
                      (connected || paused) ? _elapsedText : '—'),
                ]),
              ],
            ),
          ),
        ),
      ),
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

  /// Approved redesign country-lock card: BEST chip, aligned
  /// country chips, Geph-free countries (NL/PL/LT/CA) marked
  /// with a green chip label. Lock behaviour unchanged.
  Widget _countryLockCard({String keyPrefix = 'lock-chip'}) {
    const codes = <String?>[
      null,
      'BEST',
      'NL',
      'PL',
      'LT',
      'CA',
      'DE',
      'GB',
      'FR',
      'US',
      'JP',
      'SG',
      'HK',
      'AE',
      'IR'
    ];
    const gephFree = {'NL', 'PL', 'LT', 'CA'};
    return _glassCard(
      key: ValueKey('country-lock-card-$keyPrefix'),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(children: [
            Icon(Icons.lock_outline, size: 18, color: tk.cyan),
            const SizedBox(width: 8),
            Expanded(
              child: Text(t('قفل کشور', 'Country lock'),
                  style: TextStyle(
                      fontSize: 15,
                      fontWeight: FontWeight.w900,
                      color: tk.text)),
            ),
            Flexible(
              child: Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 9, vertical: 3),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(999),
                  color: tk.green.withValues(alpha: tk.dark ? 0.14 : 0.10),
                  border: Border.all(
                      color: tk.green.withValues(alpha: 0.45)),
                ),
                child: FittedBox(
                  fit: BoxFit.scaleDown,
                  child: Text(
                      t('کشورهای رایگان Geph: NL، PL، LT، CA',
                          'Geph free countries: NL, PL, LT, CA'),
                      maxLines: 1,
                      style: TextStyle(
                          fontSize: 10.5,
                          fontWeight: FontWeight.w800,
                          color: tk.green)),
                ),
              ),
            ),
          ]),
          const SizedBox(height: 4),
          Text(
            t('این فقط راهنمای کشورهای رایگان Geph است، نه وضعیت اتصال؛ موتور وصل‌شده روی کارت لوکیشن مشخص است.',
                'This only marks Geph free countries, not the connection state; the connected engine is shown on the location card.'),
            style: TextStyle(fontSize: 12, height: 1.7, color: tk.muted),
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              for (final code in codes)
                _lockChip(
                  code == null
                      ? t('بدون قفل', 'No lock')
                      : code == 'BEST'
                          ? t('بهترین BEST', 'Best (BEST)')
                          : '${_countryNameOnly(code)} $code',
                  key: ValueKey('$keyPrefix-${code ?? 'none'}'),
                  selected: lock == code,
                  free: gephFree.contains(code),
                  onTap: () {
                    setState(() => lock = code);
                    _log('country lock selected: ${code ?? 'auto'}');
                  },
                ),
            ],
          ),
          const SizedBox(height: 10),
          Directionality(
            textDirection: widget.fa ? TextDirection.rtl : TextDirection.ltr,
            child: Text(
                connected
                    ? '${t('موتور وصل‌شده:', 'Connected engine:')} ${connectedEngine ?? engine}'
                    : '${t('موتور انتخابی:', 'Selected engine:')} $engine',
                style: TextStyle(
                    fontSize: 12,
                    fontWeight: FontWeight.w700,
                    color: tk.primary)),
          ),
        ],
      ),
    );
  }

  Widget _lockChip(String label,
      {Key? key,
      required bool selected,
      required bool free,
      required VoidCallback onTap}) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        key: key,
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 7),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(999),
            gradient: selected
                ? const LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [Color(0xFF2196F3), Color(0xFF1565C0)],
                  )
                : null,
            color: selected ? null : tk.surfaceVariant,
            border: Border.all(
                color: selected
                    ? Colors.transparent
                    : free
                        ? tk.green.withValues(alpha: 0.55)
                        : tk.border),
          ),
          child: Row(mainAxisSize: MainAxisSize.min, children: [
            if (free) ...[
              Container(
                  width: 7,
                  height: 7,
                  decoration: BoxDecoration(
                      shape: BoxShape.circle,
                      color: selected ? Colors.white : tk.green)),
              const SizedBox(width: 6),
            ],
            Text(label,
                style: TextStyle(
                    fontSize: 12.5,
                    fontWeight: FontWeight.w800,
                    color: selected ? Colors.white : tk.text)),
          ]),
        ),
      ),
    );
  }

  Widget _trafficRow() {
    // Exact Stitch live-traffic card: title + down/up mono rates
    // in the header row, h-64 graph in surface-variant/60 box.
    // Rates/graph are the real sampled values (flat/zero while
    // disconnected, never invented).
    final live = connected && !paused;
    return _glassCard(
      key: const ValueKey('traffic-card'),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Text(t('ترافیک زنده', 'Live traffic'),
                  style: TextStyle(
                      fontSize: 16,
                      height: 24 / 16,
                      fontWeight: FontWeight.w600,
                      color: tk.text)),
              Flexible(
                child: FittedBox(
                  fit: BoxFit.scaleDown,
                  child: Row(children: [
                Icon(Icons.arrow_downward, size: 16, color: tk.green),
                const SizedBox(width: 4),
                Directionality(
                  textDirection: TextDirection.ltr,
                  child: Text(live ? '${(downRate * 8 / 1000000).toStringAsFixed(1)} Mbps' : '—',
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 13,
                          height: 20 / 13,
                          fontWeight: FontWeight.w500,
                          color: tk.text)),
                ),
                const SizedBox(width: 16),
                Icon(Icons.arrow_upward, size: 16, color: tk.orange),
                const SizedBox(width: 4),
                Directionality(
                  textDirection: TextDirection.ltr,
                  child: Text(live ? '${(upRate * 8 / 1000000).toStringAsFixed(1)} Mbps' : '—',
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 13,
                          height: 20 / 13,
                          fontWeight: FontWeight.w500,
                          color: tk.text)),
                ),
                  ]),
                ),
              ),
            ],
          ),
          const SizedBox(height: 12),
          Container(
            key: const ValueKey('live-graph'),
            height: 64,
            width: double.infinity,
            padding: const EdgeInsets.all(4),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(16),
              color: tk.surfaceVariant.withValues(alpha: tk.dark ? 0.5 : 0.6),
            ),
            child: CustomPaint(
              painter: _TrafficGraphPainter(
                down: graphPoints(downSamples),
                up: graphPoints(upSamples),
                downColor: tk.accent,
                upColor: tk.orange,
              ),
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
      final avail =
          RegExp(r'available=([A-Z,]*)').firstMatch(d)?.group(1) ?? '';
      final lockCode = RegExp(r'lock=([A-Z]+)').firstMatch(d)?.group(1) ?? '';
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

  Widget _stepsCard() {
    return Container(
      margin: const EdgeInsets.only(top: 12),
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
      decoration: _cardDeco(tk.accent),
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
      padding: const EdgeInsets.fromLTRB(_D.pagePad, 8, _D.pagePad, 140),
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
                      fontSize: 19,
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
    // Exact Stitch Activity: title + copy-log pill, diagnostic
    // primary-container card, live log card (xray-core.log /
    // LIVE). Filters, steps, save/clear are superset extras
    // below the Stitch frame.
    final hasLog = logLines.isNotEmpty;
    final errors = logLines.where(_isErrorLine).length;
    final warns = logLines.where(_isWarnLine).length;
    final shownLines = switch (logFilter) {
      1 => logLines.where(_isErrorLine).toList(),
      2 => logLines.where(_isWarnLine).toList(),
      _ => logLines,
    };
    Color lineColor(String l) {
      if (l.contains('[WARN]') || _isWarnLine(l)) {
        return const Color(0xFFFCD34D);
      }
      if (l.contains('[OK]')) return const Color(0xFF4ADE80);
      if (_isErrorLine(l)) return const Color(0xFFFF8A94);
      return const Color(0xFFA9C6E8);
    }

    return _page([
      Row(
        mainAxisAlignment: MainAxisAlignment.spaceBetween,
        children: [
          Expanded(child: _screenTitle(t('گزارش فعالیت', 'Activity log'))),
          const SizedBox(width: 8),
          _surfaceBtn(t('کپی لاگ', 'Copy log'),
              key: const ValueKey('activity-copy-log'),
              icon: Icons.content_copy,
              onTap: hasLog ? _copyLog : null),
        ],
      ),
      const SizedBox(height: _D.cardGap),
      _glassCard(
        key: const ValueKey('diagnostic-status-card'),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(children: [
              Container(
                width: 40,
                height: 40,
                alignment: Alignment.center,
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(14),
                  color: tk.cyan.withValues(alpha: tk.dark ? 0.14 : 0.10),
                  border: Border.all(
                      color: tk.cyan.withValues(alpha: tk.dark ? 0.30 : 0.40)),
                ),
                child: Icon(Icons.monitor_heart_outlined,
                    size: 20, color: tk.cyan),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      connected
                          ? t('متصل · ${connectedEngine ?? engine} · ${_countryNameOnly(exitCountry)}',
                              'Connected · ${connectedEngine ?? engine} · ${_countryNameOnly(exitCountry)}')
                          : busy
                              ? t('در حال اتصال · $engine',
                                  'Connecting · $engine')
                              : t('قطع · موتور $engine',
                                  'Disconnected · $engine'),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                          fontSize: 15,
                          fontWeight: FontWeight.w900,
                          color: tk.text),
                    ),
                    const SizedBox(height: 2),
                    Directionality(
                      textDirection:
                          widget.fa ? TextDirection.rtl : TextDirection.ltr,
                      child: Text(
                        connected && exitIp != null
                            ? '${t('IP خروجی', 'Exit IP')} \u2066${exitIp!}\u2069${lastPingMs == null ? '' : ' · $lastPingMs ms'}'
                            : t('وضعیت زنده و گزارش آماده‌ی ارسال',
                                'Live status, report ready to send'),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                            fontSize: 12,
                            fontWeight: FontWeight.w600,
                            color: tk.muted),
                      ),
                    ),
                  ],
                ),
              ),
              const SizedBox(width: 10),
              _chip(
                  connected
                      ? 'OK'
                      : busy
                          ? t('در حال اتصال', 'Connecting')
                          : t('قطع', 'Off'),
                  connected ? tk.green : busy ? tk.amber : tk.muted),
            ]),
            const SizedBox(height: 12),
            Row(children: [
              for (final (label, value) in [
                (t('شبکه', 'Network'),
                    operatorName.isEmpty ? '—' : operatorName),
                (t('خطای آخر', 'Errors'), '$errors'),
                (t('نسخه', 'Version'), currentVersion),
              ]) ...[
                Expanded(
                  child: Container(
                    padding: const EdgeInsets.symmetric(
                        horizontal: 6, vertical: 9),
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(_D.innerRadius),
                      color: tk.surfaceVariant,
                      border: Border.all(color: tk.border),
                    ),
                    child: Column(children: [
                      Text(value,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                              fontFamily: 'monospace',
                              fontSize: 13.5,
                              fontWeight: FontWeight.w900,
                              color: tk.text)),
                      const SizedBox(height: 3),
                      Text(label,
                          maxLines: 1,
                          style: TextStyle(
                              fontSize: 10.5,
                              fontWeight: FontWeight.w700,
                              color: tk.muted)),
                    ]),
                  ),
                ),
                const SizedBox(width: 8),
              ],
            ]),
          ],
        ),
      ),
      const SizedBox(height: _D.cardGap),
      _glassCard(
        key: const ValueKey('diagnostic-card'),
        fill: tk.primaryContainer,
        borderColor: tk.accent,
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                          t('گزارش تشخیصی برای آنا',
                              'Diagnostic report for Ana'),
                          style: TextStyle(
                              fontSize: 16,
                              height: 24 / 16,
                              fontWeight: FontWeight.w600,
                              color: tk.onPrimaryContainer)),
                      const SizedBox(height: 4),
                      Text(
                          t('بسته کامل وضعیت اتصال، پینگ و خطاهای Xray آماده ارسال است.',
                              'Full connection, ping & Xray error bundle, ready to send.'),
                          style: TextStyle(
                              fontSize: 14,
                              height: 22 / 14,
                              color: tk.onPrimaryContainer)),
                    ],
                  ),
                ),
                const SizedBox(width: 8),
                Container(
                  width: 40,
                  height: 40,
                  alignment: Alignment.center,
                  decoration: BoxDecoration(
                      shape: BoxShape.circle, color: tk.primary),
                  child: Icon(Icons.health_and_safety,
                      size: 16, color: tk.onPrimary),
                ),
              ],
            ),
            const SizedBox(height: 12),
            Row(children: [
              Expanded(
                child: _gradPill(
                    diagnosticBusy
                        ? t('در حال ساختن گزارش…', 'Building report…')
                        : t('کپی یک‌ضرب', 'One-tap copy'),
                    key: const ValueKey('activity-diagnostic-copy'),
                    icon: Icons.content_copy,
                    expand: true,
                    onTap: diagnosticBusy ? null : _copyDiagnostic),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: _surfaceBtn(t('ذخیره / اشتراک', 'Save / Share'),
                    key: const ValueKey('activity-diagnostic-save'),
                    icon: Icons.share,
                    onTap: diagnosticBusy ? null : _saveDiagnostic),
              ),
            ]),
            const SizedBox(height: 8),
            _surfaceBtn(t('کپی گزارش', 'Copy report'),
                key: const ValueKey('activity-problem-report'),
                icon: Icons.report_problem_outlined,
                onTap: _reportProblem),
          ],
        ),
      ),
      const SizedBox(height: 16),
      _glassCard(
        key: const ValueKey('live-log-card'),
        fill: const Color(0xFF050F24),
        borderColor: const Color(0xFFC9EFFF).withValues(alpha: 0.16),
        child: Directionality(
          textDirection: TextDirection.ltr,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                children: [
                  Text('xray-core.log',
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 12,
                          height: 16 / 12,
                          fontWeight: FontWeight.w500,
                          color: const Color(0xFF5F7FA6))),
                  Row(children: [
                    Container(
                      width: 8,
                      height: 8,
                      decoration: const BoxDecoration(
                          shape: BoxShape.circle,
                          color: Color(0xFF22C55E)),
                    ),
                    const SizedBox(width: 4),
                    Text('LIVE',
                        style: TextStyle(
                            fontFamily: 'monospace',
                            fontSize: 12,
                            height: 16 / 12,
                            fontWeight: FontWeight.w500,
                            color: const Color(0xFF4ADE80))),
                  ]),
                ],
              ),
              const SizedBox(height: 8),
              Divider(
                  height: 1,
                  color: const Color(0xFFC9EFFF).withValues(alpha: 0.14)),
              const SizedBox(height: 8),
              SizedBox(
                height: 220,
                child: SingleChildScrollView(
                  child: SelectableText.rich(
                    TextSpan(children: [
                      if (shownLines.isEmpty)
                        TextSpan(
                            text: '—',
                            style: TextStyle(
                                fontFamily: 'monospace',
                                fontSize: 12,
                                height: 16 / 12,
                                color: tk.muted))
                      else
                        for (var i = 0; i < shownLines.length; i++)
                          TextSpan(
                              text:
                                  '${shownLines[i]}${i == shownLines.length - 1 ? '' : '\n'}',
                              style: TextStyle(
                                  fontFamily: 'monospace',
                                  fontSize: 12,
                                  height: 1.6,
                                  fontWeight: FontWeight.w500,
                                  color: lineColor(shownLines[i]))),
                    ]),
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
      const SizedBox(height: 16),
      Wrap(spacing: 8, runSpacing: 8, children: [
        for (final (i, label) in [
          (0, '${t('همه', 'All')} (${logLines.length})'),
          (1, '${t('خطاها', 'Errors')} ($errors)'),
          (2, '${t('ردشده‌ها', 'Skipped')} ($warns)'),
        ])
          _previewChip(label,
              selected: logFilter == i,
              onTap: () => setState(() => logFilter = i)),
        _surfaceBtn(t('ذخیره لاگ', 'Save log'),
            key: const ValueKey('activity-save-log'),
            icon: Icons.save_alt,
            onTap: hasLog ? _shareLog : null),
        _surfaceBtn(t('اشتراک لاگ', 'Share log'),
            key: const ValueKey('activity-share-log'),
            icon: Icons.share,
            onTap: hasLog ? _shareLog : null),
        _surfaceBtn(t('پاک‌کردن', 'Clear'),
            icon: Icons.delete_outline, onTap: hasLog ? _clearLog : null),
      ]),
      if (steps.isNotEmpty) _stepsCard(),
      if (status.isNotEmpty) ...[
        const SizedBox(height: 12),
        Text(status, style: TextStyle(fontSize: 14, color: tk.muted)),
      ],
    ]);
  }

  /// Stitch glossy-raised secondary pill.
  Widget _surfaceBtn(String label,
      {Key? key, IconData? icon, VoidCallback? onTap}) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        key: key,
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(999),
            color: tk.solid,
            border: Border.all(color: tk.border),
            boxShadow: [
              BoxShadow(
                  color: (tk.dark
                          ? const Color(0xFF020A1C)
                          : const Color(0xFF0A1F44))
                      .withValues(alpha: tk.dark ? 0.55 : 0.14),
                  blurRadius: tk.dark ? 20 : 16,
                  spreadRadius: -4,
                  offset: Offset(0, tk.dark ? 8 : 6)),
            ],
          ),
          child: FittedBox(
            fit: BoxFit.scaleDown,
            child: Row(
              mainAxisSize: MainAxisSize.min,
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                if (icon != null) ...[
                  Icon(icon, size: 16, color: tk.primary),
                  const SizedBox(width: 4),
                ],
                Text(label,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                        fontSize: 12,
                        height: 16 / 12,
                        fontWeight: FontWeight.w500,
                        color: tk.text)),
              ],
            ),
          ),
        ),
      ),
    );
  }

  /// Stitch update group: «بررسی به‌روزرسانی» + TipFree vX mono
  /// + بررسی glossy pill. Pending/progress stay visible below.
  Widget _updateCard() {
    final pending = pendingUpdate;
    return _glassCard(
      key: const ValueKey('update-row'),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(t('بررسی به‌روزرسانی', 'Check for updates'),
                      style: TextStyle(
                          fontSize: 16,
                          height: 24 / 16,
                          fontWeight: FontWeight.w600,
                          color: tk.text)),
                  const SizedBox(height: 4),
                  Directionality(
                    textDirection: TextDirection.ltr,
                    child: Align(
                      alignment: widget.fa
                                ? Alignment.centerRight
                                : Alignment.centerLeft,
                      child: Text('TipFree v$currentVersion',
                          style: TextStyle(
                              fontFamily: 'monospace',
                              fontSize: 12,
                              height: 16 / 12,
                              fontWeight: FontWeight.w500,
                              color: tk.muted)),
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(width: 12),
            _gradPill(
              updateBusy ? t('در حال انجام…', 'Working…') : t('بررسی', 'Check'),
              key: const ValueKey('manual-update-check'),
              onTap: updateBusy
                  ? null
                  : () {
                      _updateGate.claimManualCheck();
                      _checkUpdate();
                    },
            ),
          ]),
          if (updateStatus.isNotEmpty) ...[
            const SizedBox(height: 12),
            Text(
              updateStatus,
              key: const ValueKey('update-status'),
              style: TextStyle(
                  fontSize: 14,
                  height: 22 / 14,
                  color: pending != null ? tk.green : tk.muted),
            ),
          ],
          if (pending != null) ...[
            const SizedBox(height: 12),
            _gradPill(
              updateProgress != null
                  ? _updateProgressText
                  : updateError != null
                      ? t('تلاش دوباره برای نسخه ${pending.version}',
                          'Retry version ${pending.version}')
                      : t('به‌روزرسانی به نسخه ${pending.version}',
                          'Update to ${pending.version}'),
              key: const ValueKey('settings-update-now'),
              icon: Icons.download,
              expand: true,
              onTap: updateBusy ? null : _downloadPendingUpdate,
            ),
          ],
          if (updateProgress != null) ...[
            const SizedBox(height: 12),
            LinearProgressIndicator(
              key: const ValueKey('settings-update-progress'),
              value: updateProgress,
              minHeight: 8,
              borderRadius: BorderRadius.circular(999),
              color: tk.green,
            ),
            const SizedBox(height: 8),
            Text(
              _updateProgressText,
              key: const ValueKey('settings-update-progress-text'),
              style: TextStyle(fontSize: 14, color: tk.muted),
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
      final ok = await _logChannel.invokeMethod<bool>('killSwitchConnecting');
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
    final client = HttpClient()..connectionTimeout = const Duration(seconds: 8);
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
                    ? t('در حال تست واقعی اینترنت…', 'Probing your connection…')
                    : '\u2068$wizardProbeText\u2069'),
                const SizedBox(height: 12),
                Wrap(spacing: 6, runSpacing: 6, children: [
                  for (final c in <String?>[null, 'BEST', 'US', 'DE', 'FR', 'NL'])
                    _previewChip(
                      c == null ? t('بدون قفل', 'No lock') : c == 'BEST' ? t('بهترین پینگ', 'Best ping') : c,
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

  // ---------------------------------------------------------- configs tab

  Future<void> _loadXrayProfiles() async {
    try {
      final raw = await _logChannel.invokeMethod<String>('getXrayProfiles');
      if (!mounted || raw == null) return;
      setState(() {
        xrayProfilesText = raw;
        xrayProfilesLoaded = true;
      });
    } catch (_) {
      // No native store (tests/desktop): keep what we have.
    }
  }

  List<String> get _savedConfigs => extractXrayConfigs(xrayProfilesText);
  List<String> get _subscriptionLines => xrayProfilesText
      .split('\n')
      .map((l) => l.trim())
      .where((l) => l.startsWith('https://') || l.startsWith('http://'))
      .toList();

  Widget _configTileBtn(
      String label, IconData icon, Key key, VoidCallback onTap) {
    // Stitch add tile: rounded-lg 20, surface, outline, py-8
    // px-4, icon 16 primary, label-sm.
    return Material(
      color: Colors.transparent,
      child: InkWell(
        key: key,
        onTap: onTap,
        borderRadius: BorderRadius.circular(20),
        child: Container(
          padding: const EdgeInsets.symmetric(vertical: 8, horizontal: 4),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(20),
            color: tk.solid,
            border: Border.all(color: tk.border),
            boxShadow: [
              BoxShadow(
                  color: (tk.dark
                          ? const Color(0xFF020A1C)
                          : const Color(0xFF0A1F44))
                      .withValues(alpha: tk.dark ? 0.55 : 0.14),
                  blurRadius: tk.dark ? 20 : 16,
                  spreadRadius: -4,
                  offset: Offset(0, tk.dark ? 8 : 6)),
            ],
          ),
          child: Column(children: [
            Icon(icon, size: 16, color: tk.primary),
            const SizedBox(height: 4),
            Text(label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(
                    fontSize: 12,
                    height: 16 / 12,
                    fontWeight: FontWeight.w500,
                    color: tk.text)),
          ]),
        ),
      ),
    );
  }

  /// Exact Stitch Configs tab: title + saved count, 4 add
  /// tiles, subscription card with sync circle, saved config
  /// cards (active = primary-container + 2px accent + فعال
  /// pill; real ping/speed only when measured, else —).
  Widget _configsTab() {
    final configs = _savedConfigs;
    final subs = _subscriptionLines;
    return _page([
      Row(
        mainAxisAlignment: MainAxisAlignment.spaceBetween,
        children: [
          Expanded(
              child: _screenTitle(t('کانفیگ‌های Xray', 'Xray configs'))),
          const SizedBox(width: 8),
          Text(
              t('${configs.length} سرور ذخیره شده',
                  '${configs.length} saved servers'),
              style: TextStyle(
                  fontSize: 12,
                  height: 16 / 12,
                  fontWeight: FontWeight.w500,
                  color: tk.muted)),
        ],
      ),
      const SizedBox(height: 16),
      Row(children: [
        Expanded(
            child: _configTileBtn('QR', Icons.qr_code_scanner,
                const ValueKey('config-add-qr'), _openQrScanner)),
        const SizedBox(width: 8),
        Expanded(
            child: _configTileBtn(
                t('کلیپ‌بورد', 'Clipboard'),
                Icons.content_paste,
                const ValueKey('config-add-clipboard'),
                _configFromClipboard)),
        const SizedBox(width: 8),
        Expanded(
            child: _configTileBtn(t('فایل', 'File'), Icons.upload_file,
                const ValueKey('config-add-file'), _configFromFile)),
        const SizedBox(width: 8),
        Expanded(
            child: _configTileBtn(t('دستی', 'Manual'), Icons.edit_note,
                const ValueKey('config-add-manual'), _openXrayProfiles)),
      ]),
      const SizedBox(height: 16),
      _glassCard(
        key: const ValueKey('subscription-card'),
        padding: const EdgeInsets.all(12),
        child: Row(children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(t('اشتراک TipsTopNetwork', 'TipsTopNetwork subscription'),
                    style: TextStyle(
                        fontSize: 16,
                        height: 24 / 16,
                        fontWeight: FontWeight.w600,
                        color: tk.text)),
                const SizedBox(height: 4),
                Directionality(
                  textDirection: TextDirection.ltr,
                  child: Align(
                    alignment: widget.fa
                                ? Alignment.centerRight
                                : Alignment.centerLeft,
                    child: Text(
                      subs.isEmpty ? '—' : subs.first,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                          fontFamily: 'monospace',
                          fontSize: 12,
                          height: 16 / 12,
                          fontWeight: FontWeight.w500,
                          color: tk.muted),
                    ),
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(width: 8),
          Material(
            color: Colors.transparent,
            child: InkWell(
              key: const ValueKey('config-auto-fetch'),
              onTap: () async {
                await _autoFetchConfigs();
                await _loadXrayProfiles();
              },
              customBorder: const CircleBorder(),
              child: Container(
                width: 40,
                height: 40,
                alignment: Alignment.center,
                decoration: BoxDecoration(
                    shape: BoxShape.circle, color: tk.surfaceVariant),
                child: Icon(Icons.sync, size: 16, color: tk.primary),
              ),
            ),
          ),
        ]),
      ),
      const SizedBox(height: 16),
      if (configs.isEmpty)
        _glassCard(
          child: Text(t('هنوز کانفیگی ذخیره نشده است.', 'No config saved yet.'),
              style: TextStyle(fontSize: 14, color: tk.muted)),
        )
      else
        for (var i = 0; i < configs.length; i++) ...[
          if (i > 0) const SizedBox(height: 12),
          _previewShell(
            key: ValueKey('config-row-$i'),
            selected: i == 0,
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(children: [
                  Expanded(
                    child: Directionality(
                      textDirection: TextDirection.ltr,
                      child: Align(
                        alignment: widget.fa
                                ? Alignment.centerRight
                                : Alignment.centerLeft,
                        child: Text(
                            parseXrayLink(configs[i])?.label ?? configs[i],
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                                fontSize: 16,
                                height: 24 / 16,
                                fontWeight: FontWeight.w600,
                                color: i == 0
                                    ? tk.onPrimaryContainer
                                    : tk.text)),
                      ),
                    ),
                  ),
                  const SizedBox(width: 8),
                  if (i == 0)
                    Container(
                      padding: const EdgeInsets.symmetric(
                          horizontal: 8, vertical: 4),
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(999),
                        color: tk.solid,
                        border: Border.all(color: tk.accent),
                      ),
                      child: Text(t('فعال', 'Active'),
                          style: TextStyle(
                              fontSize: 12,
                              height: 16 / 12,
                              fontWeight: FontWeight.w500,
                              color: tk.primary)),
                    )
                  else
                    Directionality(
                      textDirection: TextDirection.ltr,
                      child: Text(
                          speedPingMs == null ? '—' : '$speedPingMs ms',
                          style: TextStyle(
                              fontFamily: 'monospace',
                              fontSize: 12,
                              height: 16 / 12,
                              fontWeight: FontWeight.w500,
                              color: tk.green)),
                    ),
                ]),
                const SizedBox(height: 8),
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: [
                    Directionality(
                      textDirection: TextDirection.ltr,
                      child: Text(
                          i == 0
                              ? '${speedPingMs == null ? '—' : '$speedPingMs ms'} · ${speedMbps == null ? '—' : '${speedMbps!.toStringAsFixed(1)} Mbps'}'
                              : (speedMbps == null
                                  ? '—'
                                  : '${speedMbps!.toStringAsFixed(1)} Mbps'),
                          style: TextStyle(
                              fontFamily: 'monospace',
                              fontSize: 12,
                              height: 16 / 12,
                              fontWeight: FontWeight.w500,
                              color: i == 0
                                  ? tk.onPrimaryContainer
                                  : tk.muted)),
                    ),
                    _miniBtn(t('تست سرعت', 'Speed test'),
                        key: ValueKey('config-speed-$i'),
                        onTap: speedTesting ? null : _runSpeedTest),
                  ],
                ),
              ],
            ),
          ),
        ],
      if (speedResult.isNotEmpty) ...[
        const SizedBox(height: 16),
        _speedResultCard(),
      ],
    ]);
  }

  Future<void> _configFromClipboard() async {
    final data = await Clipboard.getData(Clipboard.kTextPlain);
    final text = data?.text ?? '';
    if (text.isNotEmpty) {
      await _importXrayText(text, 'clipboard');
      await _loadXrayProfiles();
    } else {
      _snack('کلیپ‌بورد خالی است', 'Clipboard is empty');
    }
  }

  Future<void> _configFromFile() async {
    try {
      final text = await _logChannel.invokeMethod<String>('importProfilesFile');
      if (text != null && text.isNotEmpty) {
        await _importXrayText(text, 'file');
        await _loadXrayProfiles();
      }
    } catch (e) {
      _log('file import failed: $e');
      _snack('واردکردن فایل ناموفق بود', 'File import failed');
    }
  }

  /// Exact Stitch QR scanner sheet: title + close circle,
  /// square navy viewfinder with blue/orange corners, scan
  /// beam, flash pill, gallery/clipboard pills. Tapping the
  /// viewfinder (or flash pill) starts the real native scanner;
  /// gallery = real file import, clipboard = real paste import.
  Future<void> _openQrScanner() async {
    Future<void> startScan(BuildContext ctx) async {
      Navigator.pop(ctx);
      try {
        final text = await _logChannel.invokeMethod<String>('scanQr');
        if (text != null && text.isNotEmpty) {
          await _importXrayText(text, 'qr');
          await _loadXrayProfiles();
        }
      } catch (e) {
        _log('qr scan failed: $e');
        _snack('اسکن QR ناموفق بود', 'QR scan failed');
      }
    }

    Widget corner(bool top, bool left) => Positioned(
          top: top ? 24 : null,
          bottom: top ? null : 24,
          left: left ? 24 : null,
          right: left ? null : 24,
          child: Container(
            width: 32,
            height: 32,
            decoration: BoxDecoration(
              border: Border(
                top: top
                    ? BorderSide(
                        color: top ? tk.accent : tk.orange, width: 4)
                    : BorderSide.none,
                bottom: top
                    ? BorderSide.none
                    : BorderSide(color: tk.orange, width: 4),
                left: left
                    ? BorderSide(
                        color: top ? tk.accent : tk.orange, width: 4)
                    : BorderSide.none,
                right: left
                    ? BorderSide.none
                    : BorderSide(
                        color: top ? tk.accent : tk.orange, width: 4),
              ),
              borderRadius: BorderRadius.only(
                topLeft:
                    top && left ? const Radius.circular(12) : Radius.zero,
                topRight:
                    top && !left ? const Radius.circular(12) : Radius.zero,
                bottomLeft:
                    !top && left ? const Radius.circular(12) : Radius.zero,
                bottomRight:
                    !top && !left ? const Radius.circular(12) : Radius.zero,
              ),
            ),
          ),
        );

    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: tk.solid,
      shape: const RoundedRectangleBorder(
          borderRadius: BorderRadius.vertical(top: Radius.circular(24))),
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Expanded(
                  child: _screenTitle(
                      t('اسکن کد QR', 'Scan QR code'),
                      t('کد کانفیگ Xray را درون کادر قرار دهید',
                          'Place the Xray config code inside the frame')),
                ),
                const SizedBox(width: 8),
                Material(
                  color: Colors.transparent,
                  child: InkWell(
                    onTap: () => Navigator.pop(ctx),
                    customBorder: const CircleBorder(),
                    child: Container(
                      width: 40,
                      height: 40,
                      alignment: Alignment.center,
                      decoration: BoxDecoration(
                        shape: BoxShape.circle,
                        color: tk.surfaceVariant,
                        border: Border.all(color: tk.border),
                      ),
                      child: Icon(Icons.close, size: 16, color: tk.text),
                    ),
                  ),
                ),
              ],
            ),
            const SizedBox(height: 16),
            Material(
              color: Colors.transparent,
              child: InkWell(
                key: const ValueKey('qr-start-scan'),
                onTap: () => startScan(ctx),
                borderRadius: BorderRadius.circular(24),
                child: AspectRatio(
                  aspectRatio: 1,
                  child: Container(
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(24),
                      color: const Color(0xFF0A1F44),
                      border: Border.all(color: const Color(0xFF2C5496)),
                    ),
                    child: Stack(alignment: Alignment.center, children: [
                      corner(true, true),
                      corner(true, false),
                      corner(false, true),
                      corner(false, false),
                      Positioned(
                        left: 36,
                        right: 36,
                        bottom: 64,
                        child: Container(height: 2, color: tk.accent),
                      ),
                      Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          const Icon(Icons.qr_code_2,
                              size: 36, color: Color(0xFF7FC4FF)),
                          const SizedBox(height: 8),
                          const Directionality(
                            textDirection: TextDirection.ltr,
                            child: Text('vless:// • vmess://',
                                style: TextStyle(
                                    fontFamily: 'monospace',
                                    fontSize: 12,
                                    height: 16 / 12,
                                    fontWeight: FontWeight.w500,
                                    color: Color(0xFFB8CCE8))),
                          ),
                        ],
                      ),
                      Positioned(
                        bottom: 12,
                        child: Container(
                          padding: const EdgeInsets.symmetric(
                              horizontal: 12, vertical: 4),
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(999),
                            color: const Color(0xFF163468),
                            border:
                                Border.all(color: const Color(0xFF2C5496)),
                          ),
                          child: Row(mainAxisSize: MainAxisSize.min, children: [
                            Icon(Icons.flashlight_off,
                                size: 16, color: tk.orange),
                            const SizedBox(width: 4),
                            Text(t('چراغ قوه: خاموش', 'Flashlight: off'),
                                style: const TextStyle(
                                    fontSize: 12,
                                    height: 16 / 12,
                                    fontWeight: FontWeight.w500,
                                    color: Color(0xFFF0F6FF))),
                          ]),
                        ),
                      ),
                    ]),
                  ),
                ),
              ),
            ),
            const SizedBox(height: 16),
            Row(children: [
              Expanded(
                child: _surfaceBtn(t('از گالری', 'From gallery'),
                    key: const ValueKey('qr-from-gallery'),
                    icon: Icons.photo_library, onTap: () {
                  Navigator.pop(ctx);
                  _configFromFile();
                }),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: _gradPill(t('از کلیپ‌بورد', 'From clipboard'),
                    key: const ValueKey('qr-from-clipboard'),
                    icon: Icons.content_paste,
                    expand: true, onTap: () {
                  Navigator.pop(ctx);
                  _configFromClipboard();
                }),
              ),
            ]),
          ]),
        ),
      ),
    );
  }

  /// Exact Stitch add-config sheet: title + close, 2x2 method
  /// tiles, manual URI field, subscription URL field, glossy
  /// «افزودن به فهرست». Every tile is an existing import flow;
  /// saving persists durably and reads back, exactly as before.
  /// Auto-fetch/share/export stay below (superset).
  Future<void> _openXrayProfiles() async {
    if (!mounted) return;
    List<String> splitLines(String raw) =>
        raw.split('\n').map((l) => l.trim()).where((l) => l.isNotEmpty).toList();
    bool isSub(String l) => l.startsWith('https://') || l.startsWith('http://');
    final manual = TextEditingController(
        text: splitLines(xrayProfilesText).where((l) => !isSub(l)).join('\n'));
    final sub = TextEditingController(
        text: splitLines(xrayProfilesText).where(isSub).join('\n'));
    String combined() => [
          ...splitLines(manual.text),
          ...splitLines(sub.text),
        ].join('\n');
    // Visible in-sheet status for auto-fetch: a SnackBar renders on
    // the root Scaffold, i.e. UNDER this modal sheet, so the user
    // never saw progress/result and the button looked dead (3.0.47).
    final autoFetchStatus = ValueNotifier<String>('');
    Future<void> refreshField() async {
      try {
        final fresh = await _logChannel.invokeMethod<String>('getXrayProfiles');
        if (fresh != null) {
          manual.text = splitLines(fresh).where((l) => !isSub(l)).join('\n');
          sub.text = splitLines(fresh).where(isSub).join('\n');
        }
      } catch (_) {}
      await _loadXrayProfiles();
    }

    Widget addTile(String title, String subtitle, IconData icon, Key key,
        VoidCallback onTap,
        {bool selected = false, bool primaryIcon = false}) {
      return Material(
        color: Colors.transparent,
        child: InkWell(
          key: key,
          onTap: onTap,
          borderRadius: BorderRadius.circular(24),
          child: Container(
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(24),
              color: selected ? tk.primaryContainer : tk.surfaceVariant,
              border: Border.all(
                  color: selected ? tk.accent : tk.border),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Container(
                  width: 40,
                  height: 40,
                  alignment: Alignment.center,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: primaryIcon ? tk.primary : tk.primaryContainer,
                  ),
                  child: Icon(icon,
                      size: 16,
                      color: primaryIcon
                          ? tk.onPrimary
                          : tk.onPrimaryContainer),
                ),
                const SizedBox(height: 8),
                Text(title,
                    style: TextStyle(
                        fontSize: 16,
                        height: 24 / 16,
                        fontWeight: FontWeight.w600,
                        color: selected ? tk.onPrimaryContainer : tk.text)),
                const SizedBox(height: 4),
                Text(subtitle,
                    style: TextStyle(
                        fontSize: 14,
                        height: 22 / 14,
                        color: selected ? tk.onPrimaryContainer : tk.muted)),
              ],
            ),
          ),
        ),
      );
    }

    InputDecoration fieldDeco(String hint, {IconData? icon}) =>
        InputDecoration(
          hintText: hint,
          hintStyle: TextStyle(
              fontFamily: 'monospace',
              fontSize: 12,
              height: 16 / 12,
              color: tk.muted),
          prefixIcon:
              icon == null ? null : Icon(icon, size: 16, color: tk.primary),
          filled: true,
          fillColor: tk.surfaceVariant,
          border: OutlineInputBorder(
              borderRadius: BorderRadius.circular(24),
              borderSide: BorderSide(color: tk.border)),
          enabledBorder: OutlineInputBorder(
              borderRadius: BorderRadius.circular(24),
              borderSide: BorderSide(color: tk.border)),
          focusedBorder: OutlineInputBorder(
              borderRadius: BorderRadius.circular(24),
              borderSide: BorderSide(color: tk.accent, width: 2)),
          contentPadding: const EdgeInsets.all(12),
        );

    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: tk.solid,
      shape: const RoundedRectangleBorder(
          borderRadius: BorderRadius.vertical(top: Radius.circular(24))),
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: EdgeInsets.fromLTRB(
              16, 16, 16, 16 + MediaQuery.of(ctx).viewInsets.bottom),
          child: SingleChildScrollView(
            key: const ValueKey('xray-dialog'),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Expanded(
                      child: _screenTitle(
                          t('افزودن کانفیگ', 'Add config'),
                          t('روش ورود کانفیگ یا لینک اشتراک را انتخاب کنید',
                              'Choose how to add a config or subscription link')),
                    ),
                    const SizedBox(width: 8),
                    Material(
                      color: Colors.transparent,
                      child: InkWell(
                        onTap: () => Navigator.pop(ctx),
                        customBorder: const CircleBorder(),
                        child: Container(
                          width: 40,
                          height: 40,
                          alignment: Alignment.center,
                          decoration: BoxDecoration(
                            shape: BoxShape.circle,
                            color: tk.surfaceVariant,
                            border: Border.all(color: tk.border),
                          ),
                          child: Icon(Icons.close, size: 16, color: tk.text),
                        ),
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 16),
                Row(children: [
                  Expanded(
                      child: addTile(
                          t('اسکن QR', 'Scan QR'),
                          t('دوربین یا گالری', 'Camera or gallery'),
                          Icons.qr_code_scanner,
                          const ValueKey('xray-scan-qr'), () async {
                    try {
                      final text =
                          await _logChannel.invokeMethod<String>('scanQr');
                      if (text != null && text.isNotEmpty) {
                        await _importXrayText(text, 'qr');
                        await refreshField();
                      }
                    } catch (e) {
                      _log('qr scan failed: $e');
                      _snack('اسکن QR ناموفق بود', 'QR scan failed');
                    }
                  }, primaryIcon: true)),
                  const SizedBox(width: 8),
                  Expanded(
                      child: addTile(
                          t('کلیپ‌بورد', 'Clipboard'),
                          t('چسباندن خودکار', 'Auto paste'),
                          Icons.content_paste,
                          const ValueKey('xray-paste'), () async {
                    final data = await Clipboard.getData(Clipboard.kTextPlain);
                    final text = data?.text ?? '';
                    if (text.isNotEmpty) {
                      await _importXrayText(text, 'clipboard');
                      await refreshField();
                    } else {
                      _snack('کلیپ‌بورد خالی است', 'Clipboard is empty');
                    }
                  })),
                ]),
                const SizedBox(height: 8),
                Row(children: [
                  Expanded(
                      child: addTile(
                          t('ورود فایل', 'Import file'),
                          t('فایل JSON / YAML', 'JSON / YAML file'),
                          Icons.upload_file,
                          const ValueKey('xray-import-file'), () async {
                    try {
                      final text = await _logChannel
                          .invokeMethod<String>('importProfilesFile');
                      if (text != null && text.isNotEmpty) {
                        await _importXrayText(text, 'file');
                        await refreshField();
                      }
                    } catch (e) {
                      _log('file import failed: $e');
                      _snack('واردکردن فایل ناموفق بود', 'File import failed');
                    }
                  })),
                  const SizedBox(width: 8),
                  Expanded(
                      child: addTile(
                          t('ورود دستی', 'Manual entry'),
                          'VLESS / VMess',
                          Icons.edit_note,
                          const ValueKey('xray-builder'), () async {
                    await _openConfigBuilder();
                    await refreshField();
                  }, selected: true, primaryIcon: true)),
                ]),
                const SizedBox(height: 16),
                Text(t('لینک یا پیکربندی Xray', 'Xray link or config'),
                    style: TextStyle(
                        fontSize: 12,
                        height: 16 / 12,
                        fontWeight: FontWeight.w500,
                        color: tk.text)),
                const SizedBox(height: 4),
                Directionality(
                  textDirection: TextDirection.ltr,
                  child: TextField(
                    key: const ValueKey('xray-profiles-field'),
                    controller: manual,
                    minLines: 2,
                    maxLines: 5,
                    style: TextStyle(
                        fontFamily: 'monospace',
                        fontSize: 12,
                        height: 16 / 12,
                        color: tk.text),
                    decoration: fieldDeco(
                        'vless://uuid@edge.tipstopnetwork.net:443?security=tls...'),
                  ),
                ),
                const SizedBox(height: 16),
                Text(t('نشانی اشتراک (Subscription URL)', 'Subscription URL'),
                    style: TextStyle(
                        fontSize: 12,
                        height: 16 / 12,
                        fontWeight: FontWeight.w500,
                        color: tk.text)),
                const SizedBox(height: 4),
                Directionality(
                  textDirection: TextDirection.ltr,
                  child: TextField(
                    key: const ValueKey('xray-subscription-field'),
                    controller: sub,
                    style: TextStyle(
                        fontFamily: 'monospace',
                        fontSize: 12,
                        height: 16 / 12,
                        color: tk.text),
                    decoration: fieldDeco(
                        'https://sub.tipstopnetwork.net/v2/pro',
                        icon: Icons.rss_feed),
                  ),
                ),
                const SizedBox(height: 16),
                _gradPill(t('افزودن به فهرست', 'Add to list'),
                    key: const ValueKey('xray-profiles-save'),
                    icon: Icons.add_circle,
                    expand: true, onTap: () async {
                  final text = combined();
                  final ok = await _logChannel.invokeMethod<bool>(
                      'setXrayProfiles', {'profiles': text});
                  if (!mounted) return;
                  _log('xray profiles save ok=$ok lines='
                      '${text.split('\n').where((l) => l.trim().isNotEmpty).length}');
                  await _loadXrayProfiles();
                  if (ctx.mounted) Navigator.pop(ctx);
                  _snack(
                      ok == true
                          ? 'کانفیگ‌های Xray ذخیره شد'
                          : 'ذخیره کانفیگ Xray ناموفق بود',
                      ok == true
                          ? 'Xray configs saved'
                          : 'Saving Xray configs failed');
                }),
                ValueListenableBuilder<String>(
                  valueListenable: autoFetchStatus,
                  builder: (_, status, __) => status.isEmpty
                      ? const SizedBox.shrink()
                      : Padding(
                          padding: const EdgeInsets.only(top: 12),
                          child: Text(status,
                              key: const ValueKey('xray-auto-fetch-status'),
                              style: TextStyle(
                                  fontSize: 13,
                                  height: 18 / 13,
                                  color: tk.text)),
                        ),
                ),
                const SizedBox(height: 12),
                Wrap(spacing: 8, runSpacing: 8, children: [
                  _surfaceBtn(t('دریافت خودکار', 'Auto-fetch'),
                      key: const ValueKey('xray-auto-fetch'),
                      icon: Icons.cloud_download_outlined, onTap: () async {
                    await _autoFetchConfigs(
                        onStatus: (fa, en) =>
                            autoFetchStatus.value = t(fa, en));
                    await refreshField();
                  }),
                  _surfaceBtn(t('QR اشتراک‌گذاری', 'Share QR'),
                      key: const ValueKey('xray-share-qr'),
                      icon: Icons.qr_code_2,
                      onTap: _shareXrayQr),
                  _surfaceBtn(t('خروجی فایل', 'Export file'),
                      key: const ValueKey('xray-export-file'),
                      icon: Icons.save_alt, onTap: () async {
                    try {
                      final ok = await _logChannel.invokeMethod<bool>(
                          'exportProfilesFile', {'text': combined()});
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
                  }),
                ]),
              ],
            ),
          ),
        ),
      ),
    );
  }

  // -------------------------------------------------------------------
  // 3.0.25 extras: Xray import/share/auto-fetch/builder, speed test,
  // pause, GPS, LAN/tracker/boot toggles, monthly ledger.
  // -------------------------------------------------------------------

  /// Merge imported config text (QR/file/clipboard/auto-fetch) into
  /// the saved profiles and report how many were genuinely new.
  Future<int> _importXrayText(String text, String source,
      {void Function(String fa, String en)? onStatus}) async {
    final configs = extractXrayConfigs(text);
    if (configs.isEmpty) {
      _log('xray import from $source: no valid config found');
      _snack('کانفیگ معتبری پیدا نشد', 'No valid config found');
      onStatus?.call('کانفیگ معتبری پیدا نشد', 'No valid config found');
      return 0;
    }
    var current = '';
    try {
      current = await _logChannel.invokeMethod<String>('getXrayProfiles') ?? '';
    } catch (_) {}
    final merged = mergeXrayProfiles(current, configs);
    final ok = await _logChannel
        .invokeMethod<bool>('setXrayProfiles', {'profiles': merged.text});
    _log('xray import from $source: found=${configs.length} '
        'added=${merged.added} saved=$ok');
    final faMsg = ok != true
        ? 'ذخیره کانفیگ ناموفق بود'
        : merged.added == 0
            ? 'همه کانفیگ‌های دریافتی از قبل در فهرست بودند'
            : '${merged.added} کانفیگ تازه اضافه شد';
    final enMsg = ok != true
        ? 'Saving configs failed'
        : merged.added == 0
            ? 'All fetched configs were already in the list'
            : '${merged.added} new configs added';
    _snack(faMsg, enMsg);
    onStatus?.call(faMsg, enMsg);
    return merged.added;
  }

  /// Automatic config fetch (دریافت خودکار کانفیگ): public list from
  /// GitHub raw, jsDelivr mirror fallback, then ECH keys for TLS
  /// configs resolved via DoH HTTPS records and cached natively.
  Future<void> _autoFetchConfigs(
      {void Function(String fa, String en)? onStatus}) async {
    if (autoFetchBusy) {
      onStatus?.call('دریافت خودکار در حال انجام است…',
          'Automatic fetch already running…');
      return;
    }
    autoFetchBusy = true;
    void report(String fa, String en) {
      _snack(fa, en);
      onStatus?.call(fa, en);
    }

    report('در حال دریافت خودکار کانفیگ…', 'Fetching configs…');
    try {
      final result = await fetchAutoConfigs(fetchBody: (source) async {
        final client = HttpClient()
          ..connectionTimeout = autoConfigSourceTimeout;
        try {
          final request = await client
              .getUrl(Uri.parse(source))
              .timeout(autoConfigSourceTimeout);
          request.headers.set('User-Agent', 'TipsTopNetwork');
          final response =
              await request.close().timeout(autoConfigSourceTimeout);
          if (response.statusCode != 200) {
            await response.drain<void>().timeout(autoConfigSourceTimeout);
            throw HttpException('HTTP ${response.statusCode}');
          }
          return await response
              .transform(utf8.decoder)
              .join()
              .timeout(autoConfigSourceTimeout);
        } finally {
          client.close(force: true);
        }
      });
      for (final failure in result.failures) {
        _log('auto config fetch failed $failure');
      }
      if (!result.ok) {
        _log('auto config fetch: all sources failed');
        report(
            'دریافت خودکار کانفیگ ناموفق بود؛ اینترنت را چک کن و دوباره بزن',
            'Automatic config fetch failed; check your connection and retry');
        return;
      }
      _log('auto config fetch from ${result.source}: '
          '${result.configs.length} configs');
      await _importXrayText(result.configs.join('\n'), 'auto-fetch',
          onStatus: onStatus);
      // ECH keys are a background nicety: never block the button or
      // the field refresh behind up to 40 sequential DoH lookups.
      unawaited(_resolveEchKeys(result.configs));
    } catch (e) {
      _log('auto config fetch error: $e');
      report('دریافت خودکار کانفیگ ناموفق بود؛ دوباره بزن',
          'Automatic config fetch failed; please retry');
    } finally {
      autoFetchBusy = false;
    }
  }

  /// Resolve ECH keys (HTTPS/SVCB records) for TLS config hosts via
  /// Cloudflare DoH JSON, cache them natively for the Xray engine.
  Future<void> _resolveEchKeys(List<String> configs) async {
    final hosts = echHostsNeeded(configs).take(40).toList();
    if (hosts.isEmpty) return;
    final found = <String, String>{};
    final deadline = DateTime.now().add(const Duration(seconds: 20));
    for (final host in hosts) {
      if (DateTime.now().isAfter(deadline)) break;
      final client = HttpClient()
        ..connectionTimeout = const Duration(seconds: 4);
      try {
        final uri = Uri.parse(
            'https://cloudflare-dns.com/dns-query?name=$host&type=HTTPS');
        final request = await client
            .getUrl(uri)
            .timeout(const Duration(seconds: 4));
        request.headers.set('Accept', 'application/dns-json');
        final response =
            await request.close().timeout(const Duration(seconds: 4));
        if (response.statusCode == 200) {
          final text = await response
              .transform(utf8.decoder)
              .join()
              .timeout(const Duration(seconds: 4));
          final ech = echFromDohJson(text);
          if (ech.isNotEmpty) found[host] = ech;
        }
      } catch (e) {
        _log('ech resolve failed $host: $e');
      } finally {
        client.close(force: true);
      }
    }
    if (found.isNotEmpty) {
      try {
        await _logChannel.invokeMethod<bool>('setEchCache', {'entries': found});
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
                    decoration: InputDecoration(labelText: t('پورت', 'Port'))),
                TextField(
                    key: const ValueKey('builder-credential'),
                    controller: credential,
                    decoration: InputDecoration(
                        labelText: protocol == 'vless' || protocol == 'vmess'
                            ? 'UUID'
                            : t('رمز', 'Password'))),
                TextField(
                    controller: label,
                    decoration: InputDecoration(labelText: t('نام', 'Name'))),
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
                    decoration: const InputDecoration(labelText: 'Host')),
                TextField(
                    controller: path,
                    decoration: const InputDecoration(labelText: 'Path')),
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
      current = await _logChannel.invokeMethod<String>('getXrayProfiles') ?? '';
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
              Image.memory(base64Decode(pngBase64), width: 260, height: 260)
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
                await _logChannel
                    .invokeMethod<bool>('shareProfiles', {'text': current});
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
      final request = await client.getUrl(
          Uri.parse('https://speed.cloudflare.com/__down?bytes=$bytes'));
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
              '${speed.toStringAsFixed(1)} Mbps · پینگ تست سرعت ${pingWatch.elapsedMilliseconds}ms · '
              '${formatBytes(received)} در ${(watch.elapsedMilliseconds / 1000).toStringAsFixed(1)} ثانیه',
          '${viaVpn ? 'Via VPN' : 'Direct (VPN off)'}: '
              '${speed.toStringAsFixed(1)} Mbps · speed-test ping ${pingWatch.elapsedMilliseconds}ms · '
              '${formatBytes(received)} in ${(watch.elapsedMilliseconds / 1000).toStringAsFixed(1)}s');
      _log('route speed test: $text');
      if (mounted) {
        setState(() {
          speedResult = text;
          speedMbps = speed;
          speedPingMs = pingWatch.elapsedMilliseconds;
          speedViaVpn = viaVpn;
        });
      }
    } catch (e) {
      _log('route speed test failed: $e');
      if (mounted) {
        setState(
            () => speedResult = t('تست سرعت ناموفق بود', 'Speed test failed'));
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
          pauseDeadlineMs =
              DateTime.now().millisecondsSinceEpoch + minutes * 60000;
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
                await _logChannel.invokeMethod<bool>('openDeveloperSettings');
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

  /// Settings extras card: speed test, auto-config fetch and the
  /// monthly traffic ledger (LAN/tracker/boot/GPS live in the
  /// preview settings rows above).
  Widget _extrasCard() {
    final traffic = (extras['traffic'] as Map?) ?? const {};
    final monthRx = (traffic['monthRx'] as num?)?.toInt() ?? 0;
    final monthTx = (traffic['monthTx'] as num?)?.toInt() ?? 0;
    final months = (traffic['months'] as List?) ?? const [];
    return _glassCard(
      key: const ValueKey('extras-card'),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        _cardTitle(t('امکانات بیشتر', 'More features')),
        Wrap(spacing: 8, runSpacing: 8, children: [
          _surfaceBtn(t('تست سرعت مسیر', 'Route speed test'),
              key: const ValueKey('speed-test-settings'),
              icon: Icons.speed,
              onTap: speedTesting ? null : _runSpeedTest),
          _surfaceBtn(t('دریافت خودکار کانفیگ', 'Auto-fetch configs'),
              key: const ValueKey('auto-config'),
              icon: Icons.cloud_download_outlined,
              onTap: _autoFetchConfigs),
        ]),
        if (speedResult.isNotEmpty) ...[
          const SizedBox(height: 12),
          _speedResultCard(),
        ],
        const SizedBox(height: 16),
        _cardTitle(t('دفتر ترافیک ماهانه', 'Monthly traffic ledger')),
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
        const SizedBox(height: 6),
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
              '${t('قفل کشور', 'Country lock')}: ${lock == null ? t('بدون قفل', 'no lock') : _countryNameOnly(lock)}',
              style: TextStyle(fontSize: 13.5, height: 1.8, color: tk.text),
            ),
            const SizedBox(height: 12),
            Wrap(spacing: 8, runSpacing: 8, children: [
              _gradPill(t('اسکنر SNI', 'SNI Scanner'),
                  key: const ValueKey('pow-open-sni-scanner'),
                  icon: Icons.radar, onTap: () {
                Navigator.pop(ctx);
                _openSniScanner();
              }),
              _gradPill(t('انتخاب کشور', 'Choose country'),
                  key: const ValueKey('pow-open-country'),
                  alt: true,
                  icon: Icons.public, onTap: () {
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
              r = await _logChannel.invokeMethod<List<dynamic>>('sniScan') ??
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
                    Text(
                        t('در حال تست واقعی SNIها…', 'Probing SNIs for real…')),
                  ])
                : ListView.builder(
                    itemCount: results.length,
                    itemBuilder: (_, i) {
                      final m = results[i] as Map;
                      final sni = m['sni'].toString();
                      final ok = m['ok'] == true;
                      return ListTile(
                        key: ValueKey('sni-$sni'),
                        leading: Icon(ok ? Icons.check_circle : Icons.cancel,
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
                                _snack('SNI ذخیره شد: $sni', 'SNI saved: $sni');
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
          '${t('اگر اتصال مشکل دارد، از تب فعالیت لاگ کامل را کپی یا ذخیره کن و بفرست؛ لاگ اطلاعات حساس را خودش پاک می‌کند. موتورها: Xray و TIP PoW و TIP Direct و Tor و Geph و Clean IP و GameDNS؛ Auto بر اساس کیفیت واقعی انتخاب می‌کند.', 'If connecting fails, copy or save the full log from the Activity tab and send it; the log redacts sensitive data itself. Engines: Xray, TIP PoW, TIP Direct, Tor, Geph, Clean IP and GameDNS; Auto picks by real quality.')}',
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
    // Exact Stitch bypass-apps frame: back circle + title +
    // selected badge, search pill, select/clear pills, one
    // divided glass list card, glossy save pill. Persistence +
    // read-back verification unchanged.
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: tk.bg,
      shape: const RoundedRectangleBorder(
          borderRadius: BorderRadius.vertical(top: Radius.circular(24))),
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setLocal) {
          final filtered = apps.where((a) {
            final m = a as Map;
            return query.isEmpty ||
                m['name'].toString().toLowerCase().contains(query) ||
                m['id'].toString().toLowerCase().contains(query);
          }).toList();
          String faDigits(int n) => widget.fa
              ? n.toString().replaceAllMapped(
                  RegExp(r'\d'), (m) => '۰۱۲۳۴۵۶۷۸۹'[int.parse(m[0]!)])
              : '$n';
          return SafeArea(
            child: SizedBox(
              height: MediaQuery.of(ctx).size.height * 0.92,
              child: Padding(
                padding: const EdgeInsets.fromLTRB(16, 16, 16, 16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Material(
                          color: Colors.transparent,
                          child: InkWell(
                            onTap: () => Navigator.pop(ctx),
                            customBorder: const CircleBorder(),
                            child: Container(
                              width: 40,
                              height: 40,
                              alignment: Alignment.center,
                              decoration: BoxDecoration(
                                shape: BoxShape.circle,
                                color: tk.solid,
                                border: Border.all(color: tk.border),
                              ),
                              child: Directionality(
                                textDirection: TextDirection.ltr,
                                child: Icon(
                                    widget.fa
                                        ? Icons.arrow_forward
                                        : Icons.arrow_back,
                                    size: 16,
                                    color: tk.text),
                              ),
                            ),
                          ),
                        ),
                        const SizedBox(width: 8),
                        Expanded(
                          child: _screenTitle(
                              t('برنامه‌های دور زدن', 'Direct-Bypass Apps'),
                              t('عبور مستقیم بدون تونل وی‌پی‌ان',
                                  'Route selected apps outside VPN tunnel')),
                        ),
                        const SizedBox(width: 8),
                        Container(
                          padding: const EdgeInsets.symmetric(
                              horizontal: 12, vertical: 4),
                          decoration: BoxDecoration(
                            borderRadius: BorderRadius.circular(999),
                            color: tk.primaryContainer,
                          ),
                          child: Text(
                              t('${faDigits(selected.length)} انتخاب',
                                  '${selected.length} selected'),
                              style: TextStyle(
                                  fontSize: 12,
                                  height: 16 / 12,
                                  fontWeight: FontWeight.w500,
                                  color: tk.onPrimaryContainer)),
                        ),
                      ],
                    ),
                    const SizedBox(height: 16),
                    TextField(
                      key: const ValueKey('split-search'),
                      style: TextStyle(
                          fontSize: 14, height: 22 / 14, color: tk.text),
                      decoration: InputDecoration(
                        hintText: t('جستجوی نام برنامه یا بسته...',
                            'Search app name or package...'),
                        hintStyle: TextStyle(
                            fontSize: 14, height: 22 / 14, color: tk.muted),
                        prefixIcon: Icon(Icons.search, size: 16, color: tk.muted),
                        filled: true,
                        fillColor: tk.solid,
                        border: OutlineInputBorder(
                            borderRadius: BorderRadius.circular(999),
                            borderSide: BorderSide(color: tk.border)),
                        enabledBorder: OutlineInputBorder(
                            borderRadius: BorderRadius.circular(999),
                            borderSide: BorderSide(color: tk.border)),
                        focusedBorder: OutlineInputBorder(
                            borderRadius: BorderRadius.circular(999),
                            borderSide:
                                BorderSide(color: tk.accent, width: 2)),
                        contentPadding: const EdgeInsets.symmetric(
                            horizontal: 12, vertical: 8),
                      ),
                      onChanged: (v) =>
                          setLocal(() => query = v.trim().toLowerCase()),
                    ),
                    const SizedBox(height: 8),
                    Row(children: [
                      Expanded(
                        child: _surfaceBtn(t('انتخاب همه', 'Select All'),
                            key: const ValueKey('split-select-all'),
                            icon: Icons.done_all,
                            onTap: () => setLocal(() {
                                  for (final a in filtered) {
                                    selected.add((a as Map)['id'].toString());
                                  }
                                })),
                      ),
                      const SizedBox(width: 8),
                      Expanded(
                        child: _surfaceBtn(t('پاک کردن همه', 'Clear All'),
                            key: const ValueKey('split-clear-all'),
                            icon: Icons.clear_all,
                            onTap: () => setLocal(selected.clear)),
                      ),
                    ]),
                    const SizedBox(height: 16),
                    Expanded(
                      child: Container(
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(24),
                          color: tk.solid,
                          border: Border.all(color: tk.border),
                          boxShadow: tk.cardShadow(tk.accent),
                        ),
                        child: ClipRRect(
                          borderRadius: BorderRadius.circular(24),
                          child: ListView.separated(
                            itemCount: filtered.length,
                            separatorBuilder: (_, __) =>
                                Divider(height: 1, color: tk.border),
                            itemBuilder: (_, i) {
                              final m = filtered[i] as Map;
                              final id = m['id'].toString();
                              final icon = m['icon']?.toString();
                              final name = m['name'].toString();
                              return Material(
                                color: Colors.transparent,
                                child: InkWell(
                                  key: ValueKey('split-$id'),
                                  onTap: () => setLocal(() {
                                    if (selected.contains(id)) {
                                      selected.remove(id);
                                    } else {
                                      selected.add(id);
                                    }
                                  }),
                                  child: Padding(
                                    padding: const EdgeInsets.all(12),
                                    child: Row(children: [
                                      if (icon != null && icon.isNotEmpty)
                                        ClipRRect(
                                          borderRadius:
                                              BorderRadius.circular(16),
                                          child: Image.memory(
                                              base64Decode(icon),
                                              width: 40,
                                              height: 40),
                                        )
                                      else
                                        Container(
                                          width: 40,
                                          height: 40,
                                          alignment: Alignment.center,
                                          decoration: BoxDecoration(
                                            borderRadius:
                                                BorderRadius.circular(16),
                                            color: tk.primaryContainer,
                                          ),
                                          child: Text(
                                              name.isEmpty
                                                  ? '?'
                                                  : name.characters.first
                                                      .toUpperCase(),
                                              style: TextStyle(
                                                  fontSize: 16,
                                                  fontWeight: FontWeight.w600,
                                                  color:
                                                      tk.onPrimaryContainer)),
                                        ),
                                      const SizedBox(width: 12),
                                      Expanded(
                                        child: Column(
                                          crossAxisAlignment:
                                              CrossAxisAlignment.start,
                                          children: [
                                            Text(name,
                                                maxLines: 1,
                                                overflow: TextOverflow.ellipsis,
                                                style: TextStyle(
                                                    fontSize: 16,
                                                    height: 24 / 16,
                                                    fontWeight: FontWeight.w600,
                                                    color: tk.text)),
                                            const SizedBox(height: 4),
                                            Directionality(
                                              textDirection: TextDirection.ltr,
                                              child: Align(
                                                alignment: widget.fa
                                                    ? Alignment.centerRight
                                                    : Alignment.centerLeft,
                                                child: Text(id,
                                                    maxLines: 1,
                                                    overflow:
                                                        TextOverflow.ellipsis,
                                                    style: TextStyle(
                                                        fontFamily: 'monospace',
                                                        fontSize: 12,
                                                        height: 16 / 12,
                                                        fontWeight:
                                                            FontWeight.w500,
                                                        color: tk.muted)),
                                              ),
                                            ),
                                          ],
                                        ),
                                      ),
                                      const SizedBox(width: 12),
                                      _previewSwitch(
                                          ValueKey('split-switch-$id'),
                                          selected.contains(id),
                                          (v) => setLocal(() {
                                                if (v) {
                                                  selected.add(id);
                                                } else {
                                                  selected.remove(id);
                                                }
                                              })),
                                    ]),
                                  ),
                                ),
                              );
                            },
                          ),
                        ),
                      ),
                    ),
                    const SizedBox(height: 16),
                    _gradPill(t('ذخیره تغییرات', 'Save Changes'),
                        key: const ValueKey('split-save'),
                        icon: Icons.check_circle,
                        expand: true, onTap: () async {
                      final ok = await _logChannel.invokeMethod<bool>(
                          'setSplitSelection', {'packages': selected.toList()});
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
                        _snack(
                            'ذخیره انتخاب برنامه‌ها ناموفق بود؛ دوباره تلاش کن',
                            'Saving the app selection failed; please retry');
                      }
                    }),
                  ],
                ),
              ),
            ),
          );
        },
      ),
    );
  }

  // Stitch switch: h-7 w-12, primary track on, surface-variant
  // track + outline off, white 20px thumb. Flutter Switch is
  // scaled to the same footprint.
  Widget _previewSwitch(Key key, bool value, ValueChanged<bool> onChanged) {
    return SizedBox(
      width: 48,
      height: 28,
      child: FittedBox(
        fit: BoxFit.fill,
        child: Switch(
          key: key,
          value: value,
          activeThumbColor: Colors.white,
          activeTrackColor: const Color(0xFF22C55E),
          inactiveThumbColor: Colors.white,
          inactiveTrackColor: tk.dark
              ? Colors.white.withValues(alpha: 0.20)
              : const Color(0xFFC3D2E4),
          trackOutlineColor: WidgetStatePropertyAll(tk.border),
          onChanged: onChanged,
        ),
      ),
    );
  }

  void _openChangelog() {
    Navigator.of(context).push(MaterialPageRoute<void>(
      builder: (ctx) => Scaffold(
        backgroundColor: tk.bg,
        body: SafeArea(
          child: Column(children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(8, 8, 16, 4),
              child: Row(children: [
                IconButton(
                  key: const ValueKey('changelog-back'),
                  onPressed: () => Navigator.pop(ctx),
                  icon: Icon(widget.fa ? Icons.arrow_forward : Icons.arrow_back,
                      color: tk.text),
                ),
                Text(t('تغییرات', 'Changelog'),
                    style: TextStyle(
                        fontSize: 19,
                        fontWeight: FontWeight.w800,
                        color: tk.text)),
              ]),
            ),
            Expanded(child: _changelogTab()),
          ]),
        ),
      ),
    ));
  }

  Widget _settingsTab() {
    // Approved redesign Settings: aligned rows in radius-20
    // cards, green switches, light/dark segmented control wired
    // to the persisted theme choice. Every existing feature
    // stays reachable below (superset).
    final lan = (extras['lan'] as Map?) ?? const {};
    final gps = (extras['gps'] as Map?) ?? const {};
    Widget title16(String text) => Text(text,
        style: TextStyle(
            fontSize: 16,
            height: 24 / 16,
            fontWeight: FontWeight.w600,
            color: tk.text));
    Widget sub14(String text) => Text(text,
        style: TextStyle(fontSize: 14, height: 22 / 14, color: tk.muted));
    Widget divider() => Padding(
          padding: const EdgeInsets.symmetric(vertical: 12),
          child: Divider(height: 1, color: tk.border),
        );
    Widget toggleRow({
      Key? key,
      required String title,
      String? subtitle,
      required Widget trailing,
      VoidCallback? onTap,
    }) {
      final row = Row(children: [
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              title16(title),
              if (subtitle != null) ...[
                const SizedBox(height: 4),
                sub14(subtitle),
              ],
            ],
          ),
        ),
        const SizedBox(width: 12),
        trailing,
      ]);
      if (onTap == null) return KeyedSubtree(key: key, child: row);
      return Material(
        color: Colors.transparent,
        child: InkWell(
            key: key,
            onTap: onTap,
            borderRadius: BorderRadius.circular(16),
            child: row),
      );
    }

    return _page([
      _screenTitle(
          t('تنظیمات', 'Settings'),
          t('ظاهر، امنیت و رفتار اتصال رو از اینجا تنظیم کن',
              'Appearance, security and connection behaviour')),
      const SizedBox(height: _D.cardGap),
      _glassCard(
        key: const ValueKey('settings-language-card'),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(children: [
              Expanded(child: title16(t('زبان برنامه', 'App language'))),
              const SizedBox(width: 8),
              _segmented([
                (
                  'فارسی',
                  widget.fa,
                  () => widget.onSetLang(true),
                  const ValueKey('lang-chip-fa')
                ),
                (
                  'English',
                  !widget.fa,
                  () => widget.onSetLang(false),
                  const ValueKey('lang-chip-en')
                ),
              ]),
            ]),
            divider(),
            Row(children: [
              Expanded(child: title16(t('پوسته نمایش', 'Appearance'))),
              const SizedBox(width: 8),
              _segmented([
                (
                  t('روشن', 'Light'),
                  widget.themeMode == ShellThemeMode.light,
                  () => widget.onThemeModeChanged(ShellThemeMode.light),
                  const ValueKey('theme-chip-light')
                ),
                (
                  t('تیره', 'Dark'),
                  widget.themeMode == ShellThemeMode.dark,
                  () => widget.onThemeModeChanged(ShellThemeMode.dark),
                  const ValueKey('theme-chip-dark')
                ),
              ]),
            ]),
          ],
        ),
      ),
      const SizedBox(height: 16),
      _glassCard(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            toggleRow(
              title: t('کلید قطع اضطراری (Kill Switch)', 'Kill Switch'),
              subtitle: t('مسدودسازی اینترنت در صورت قطع ناگهانی',
                  'Block internet if the tunnel drops'),
              trailing: _previewSwitch(
                  const ValueKey('kill-switch-toggle'), killSwitch, (v) async {
                await _logChannel
                    .invokeMethod<void>('setKillSwitch', {'on': v});
                if (!mounted) return;
                setState(() {
                  killSwitch = v;
                  if (!v) killBlocking = false;
                });
                _log('kill switch ${v ? 'on' : 'off'}');
              }),
            ),
            if (killBlocking) ...[
              const SizedBox(height: 8),
              Text(
                t('همین حالا Kill Switch اینترنت را بسته است.',
                    'Kill Switch is blocking internet right now.'),
                style: TextStyle(fontSize: 14, color: tk.primary),
              ),
            ],
            divider(),
            toggleRow(
              title: t('مسدودسازی ردیاب‌ها', 'Block trackers'),
              subtitle: t('فیلتر تبلیغات و ردیاب‌ها در سطح DNS',
                  'Filter ads & trackers at DNS level'),
              trailing: _previewSwitch(const ValueKey('tracker-toggle'),
                  extras['trackerBlock'] == true,
                  (v) => _setExtra('setTrackerBlock', v)),
            ),
            divider(),
            toggleRow(
              title: t('اتصال خودکار هنگام روشن شدن', 'Auto-connect on boot'),
              trailing: _previewSwitch(const ValueKey('boot-toggle'),
                  extras['bootConnect'] == true,
                  (v) => _setExtra('setBootConnect', v)),
            ),
          ],
        ),
      ),
      const SizedBox(height: 16),
      _glassCard(
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            toggleRow(
              key: const ValueKey('split-pick'),
              title: t('برنامه‌های عبور مستقیم', 'Direct-bypass apps'),
              subtitle: splitSelection.isEmpty
                  ? t('اسنپ، همراه بانک، دیجی‌کالا', 'Snapp, bank, Digikala')
                  : t('${splitSelection.length} برنامه انتخاب شده',
                      '${splitSelection.length} apps selected'),
              trailing: Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 12, vertical: 4),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(999),
                  color: tk.surfaceVariant,
                ),
                child: Text(
                    t('${splitSelection.length} برنامه',
                        '${splitSelection.length} apps'),
                    style: TextStyle(
                        fontSize: 12,
                        height: 16 / 12,
                        fontWeight: FontWeight.w500,
                        color: tk.text)),
              ),
              onTap: _pickSplitApps,
            ),
            divider(),
            toggleRow(
              title: t('اشتراک‌گذاری در شبکه محلی (LAN)', 'LAN sharing'),
              subtitle: extras['lanShare'] == true
                  ? t('پروکسی ${lan['address'] ?? '—'}:${lan['port'] ?? 18080} (SOCKS5 یا HTTP)',
                      'Proxy ${lan['address'] ?? '—'}:${lan['port'] ?? 18080} (SOCKS5 or HTTP)')
                  : null,
              trailing: _previewSwitch(const ValueKey('lan-share-toggle'),
                  extras['lanShare'] == true,
                  (v) => _setExtra('setLanShare', v)),
            ),
            divider(),
            toggleRow(
              key: const ValueKey('gps-open'),
              title: t('جعل موقعیت مکانی (GPS Spoof)', 'GPS spoofing'),
              subtitle: gps['active'] == true
                  ? t('جعل GPS فعال است', 'GPS spoofing on')
                  : null,
              trailing: _previewSwitch(
                  const ValueKey('gps-toggle'), gps['active'] == true,
                  (v) => _openGpsDialog()),
              onTap: _openGpsDialog,
            ),
          ],
        ),
      ),
      const SizedBox(height: 16),
      _updateCard(),
      const SizedBox(height: 16),
      _glassCard(
        key: const ValueKey('settings-engines-card'),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _cardTitle(t('موتورها و ابزارها', 'Engines & tools')),
            _previewRow(
              title: t('حالت پوسته', 'Theme mode'),
              subtitle: _themeModeLabel(widget.themeMode),
              trailing: _miniBtn(t('انتخاب', 'Choose'),
                  key: const ValueKey('theme-mode-row'),
                  onTap: _pickThemeMode),
            ),
            _previewRow(
              title: t('کانفیگ‌های Xray', 'Xray configs'),
              subtitle: t('vless/vmess/trojan/ss یا لینک اشتراک',
                  'vless/vmess/trojan/ss or a subscription link'),
              trailing: _miniBtn(t('ویرایش', 'Edit'),
                  key: const ValueKey('xray-profiles'),
                  onTap: _openXrayProfiles),
            ),
            _previewRow(
              title: t('اسکنر SNI', 'SNI Scanner'),
              subtitle: t('تست TLS واقعی و ذخیره بهترین SNI برای PoW/Direct',
                  'Real TLS probes; saves the best SNI for PoW/Direct'),
              trailing: _miniBtn(t('اسکن', 'Scan'),
                  key: const ValueKey('sni-scanner'), onTap: _openSniScanner),
            ),
            _previewRow(
              title: t('تنظیمات PoW', 'PoW settings'),
              subtitle: t(
                  'SNI فعلی: ${powSni ?? '—'} · قفل کشور ${lock == null ? 'بدون قفل' : _countryNameOnly(lock)}',
                  'Current SNI: ${powSni ?? '—'} · country lock ${lock == null ? 'none' : _countryNameOnly(lock)}'),
              trailing: _miniBtn(t('تنظیم', 'Tune'),
                  key: const ValueKey('pow-settings'), onTap: _openPowSettings),
            ),
            _previewRow(
              title: t('جادوی اتصال', 'Connection magic'),
              subtitle: t('پروب واقعی و پیشنهاد اتصال',
                  'Real probe and a connect suggestion'),
              trailing: _miniBtn(t('جادو', 'Magic'),
                  key: const ValueKey('wizard-open'), onTap: _openWizard),
            ),
            _previewRow(
              title: t('قفل کشور', 'Country lock'),
              subtitle: lock == null
                  ? t('خودکار (بدون قفل)', 'Automatic (no lock)')
                  : _countryName(lock),
              trailing: _miniBtn(t('انتخاب', 'Choose'),
                  key: const ValueKey('settings-country-lock'),
                  icon: Icons.public,
                  onTap: _pickCountry),
            ),
            _previewRow(
              title: t('مدیریت باتری', 'Battery management'),
              subtitle: t('راهنمای MIUI/HyperOS و شروع خودکار',
                  'MIUI/HyperOS guide and autostart'),
              trailing: _miniBtn(t('باز کن', 'Open'),
                  key: const ValueKey('battery-settings'), onTap: () async {
                await _logChannel.invokeMethod<bool>('openBatterySettings');
                await _logChannel
                    .invokeMethod<bool>('requestNotificationPermission');
              }),
            ),
            _previewRow(
              title: t('گزارش مشکل', 'Report a problem'),
              subtitle: t(
                  'گزارش آماده کپی/اشتراک با لاگ ماسک‌شده؛ رمز و توکن و لینک اشتراک و آی‌پی عمومی داخلش نیست و جایی خودکار ارسال نمی‌شود',
                  'Copy/share-ready report with masked log; no passwords, tokens, subscription links or public IP, never sent automatically'),
              trailing: _miniBtn(t('گزارش مشکل', 'Report a problem'),
                  key: const ValueKey('settings-problem-report'),
                  icon: Icons.report_problem_outlined,
                  onTap: _reportProblem),
            ),
            _previewRow(
              title: t('گزارش تشخیصی برای آنا', 'Diagnostic report for Ana'),
              subtitle: t(
                  'نسخه و هسته و دستگاه، آخرین اقدام‌ها و خطا، شبکه و خروجی و پینگ، تنظیمات بی‌راز، خودآزمایی زنده و شمارش کانفیگ‌ها؛ با یک لمس کپی می‌شود',
                  'Version, cores and device, recent actions and error, network, exit and ping, secret-free settings, live self-test and config counts; one tap copies it'),
              trailing: _miniBtn(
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
              trailing: _miniBtn(t('ذخیره گزارش', 'Save report'),
                  key: const ValueKey('settings-diagnostic-save'),
                  icon: Icons.save_alt_outlined,
                  onTap: diagnosticBusy ? null : _saveDiagnostic),
            ),
            _previewRow(
              title: t('پشتیبانی', 'Support'),
              subtitle: t('نسخه، اپراتور و راهنمای ارسال لاگ',
                  'Version, operator and how to send the log'),
              trailing: _miniBtn(t('پشتیبانی', 'Support'),
                  key: const ValueKey('support-open'), onTap: _openSupport),
            ),
            _previewRow(
              title: t('تغییرات', 'Changelog'),
              subtitle:
                  t('تازه‌ترین بهبودهای برنامه', 'Latest app improvements'),
              trailing: _miniBtn(t('مشاهده', 'View'),
                  key: const ValueKey('changelog-open'),
                  icon: Icons.history,
                  onTap: _openChangelog),
              last: true,
            ),
            const SizedBox(height: 8),
            Text(
              t('راهنمای باتری MIUI/HyperOS: تنظیمات ← برنامه‌ها ← TipFree ← باتری ← «بدون محدودیت» و روشن‌کردن «شروع خودکار»؛ وگرنه شیائومی ممکن است برنامه را وسط کار ببندد. اجباری نیست، ولی برای وصل‌ماندن VPN پیشنهاد می‌شود.',
                  'MIUI/HyperOS battery guide: Settings → Apps → TipFree → Battery → No restrictions, and enable Autostart; otherwise Xiaomi may kill the app mid-work. Optional, but recommended to stay connected.'),
              style: TextStyle(fontSize: 12.5, color: tk.muted),
            ),
            const SizedBox(height: 8),
            Directionality(
              textDirection: TextDirection.ltr,
              child: Text('TipFree v$currentVersion+$currentVersionCode',
                  style: TextStyle(
                      fontFamily: 'monospace',
                      fontSize: 11.5,
                      color: tk.muted)),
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
            'نسخه 3.0.50: دکمه «گزارش مشکل» یک‌تپ در تنظیمات و «کپی گزارش» در فعالیت آمد — گزارش آماده با قالب ثابت و حداکثر ۳۰۰ خط آخر لاگ، همه سکرت‌ها ماسک‌شده (رمز، توکن، کلید، لینک اشتراک، کانفیگ کامل، UUID، ایمیل، موبایل و آی‌پی عمومی)، پیش‌نمایش کوتاه و دکمه کپی و اشتراک‌گذاری؛ هیچ ارسال خودکاری به سرور نیست.\nنسخه 3.0.49: تم شفق قطبی این بار واقعاً روی کل برنامه اعمال شد — نوارهای سبز و فیروزه‌ای و بنفش و صورتی در تمام صفحه، دیسک اتصال با گرادیان شفق و حلقه نورانی، کارت‌ها و نوار پایین هماهنگ، در هر دو حالت شب قطبی و سپیده‌دم شفق. هسته Xray از ریشه درست شد: کلید xudp باید بعد از دیکد دقیقاً ۳۲ بایت باشد و حالا واقعاً بالا می‌آید. GameDNS با خروجی ایران دیگر وارد صف برنده مسابقه نمی‌شود، لغو اتصال تمیز شد و اسکن Tor بدون پل زنده کوتاه‌تر و کش منفی‌اش طولانی‌تر شد تا ۵ ثانیه وقت نگیرد. کادر قدم زنده خوانا شد، نوار پایین روی متن نمی‌افتد و برچسب‌ها بریده نمی‌شوند.\nنسخه 3.0.48: موتور Xray از ریشه درست شد — هسته به‌خاطر کلید xudp کوتاه اصلاً بالا نمی‌آمد و حالا با کلید ۳۲ بایتی واقعاً شروع می‌شود؛ اسکن کانفیگ‌ها هم قفل کشور را رعایت می‌کند، کانفیگ کشور دیگر انتخاب نمی‌شود و پروب‌ها موازی‌اند تا ۶۳ کانفیگ مسابقه Auto را معطل نکنند. هر پنج ایراد لاگ آمریکا همزمان حل شد: PoW کند دیگر فوری برنده نمی‌شود و موتور سریع‌تر فرصت دارد، Tor بدون پل زنده سریع کنار می‌رود و bootstrap بیهوده نمی‌گیرد، نمونه سرعت در قفل کشور و حالت دستی هم گرفته و در لاگ ثبت می‌شود و fallback کشور دوم با تست سناریوی شکست کامل ثابت شد. طراحی شفق قطبی تأییدشده هم اعمال شد: شب قطبی در حالت تیره و سپیده‌دم شفق در حالت روشن، فقط لایه ظاهری.\nنسخه 3.0.47: دکمه دریافت خودکار کانفیگ Xray از ریشه درست شد — پیام پیشرفت و نتیجه حالا داخل خود صفحه افزودن کانفیگ دیده می‌شود (قبلاً پشت صفحه پنهان می‌شد)، منبع آینه‌ای اول امتحان می‌شود، هر منبع سقف زمانی کامل دارد و منبع خراب یا خالی خودش می‌رود سراغ منبع بعدی، و حل کلید ECH دیگر دکمه را معطل نمی‌کند.\nنسخه 3.0.46: رفتار وصل‌شدن برنامه اصلی تک‌به‌تک برای TipFree پیاده شد — بعد شکست کامل BEST کشور دوم امتحان می‌شود و کشور مرده در کش تنزل می‌گیرد، لایه بیرونی WARP در مسابقه حداکثر ۳ مسیر و حدود ۴۵ ثانیه می‌گیرد، تست ترافیک Auto از ۳۵ به ۱۲ ثانیه رسید، Geph بعد شکست یک خروجی دیگر را امتحان می‌کند، بودجه کلی مسابقه ۶۶ ثانیه است، مسیر اثبات‌شده learned و در لاگ مرحله‌ای route/data/DNS/TUN شفاف ثبت می‌شود.\nنسخه 3.0.45: اصلاح BEST از روی لاگ ۲۶ دسامبر روی ایرانسل — کشور خوبِ شناخته‌شده (مثل آلمان ۴۰۹ میلی‌ثانیه) دیگر پشت کاوش کشور دور مثل کانادا نمی‌ماند، Geph با پینگ روشن‌بهتر (۶۶۰ در برابر ۹۹۱) مسابقه را می‌برد و Geph آماده با پینگ خوب فقط ۴ ثانیه منتظر موتور دیگر می‌ماند، نه ۸ ثانیه. طراحی و موتورها دست‌نخورده.\nنسخه 3.0.44: طراحی تازه نزدیک TipPro در هر دو حالت تیره‌ی سرمه‌ای و روشن/سفید — دیسک اتصال با هاله‌ی واحد متقارن و حلقه‌ی وضعیت نارنجی/کهربایی/سبز، هدر مرتب با چیپ سبز رایگان، کارت‌های یکدست و ناوبری قرصی شناور؛ کارکرد و موتورها دست‌نخورده. اصلاح سرعت BEST از روی لاگ ۲۵ دسامبر — اتصال قابل‌استفاده فقط به‌خاطر سرعت زیر ۳ مگابیت قطع نمی‌شود؛ هلند و لهستان زودتر بررسی می‌شوند، کانادا به رقابت آمد، Geph برای کشوری که خروجی ندارد قبل از ساخت حساب رد می‌شود، اتصال بلافاصله بعد از اثبات TUN اعلام می‌شود و لایه WARP برای تعویض کشور گرم می‌ماند.\nنسخه 3.0.43: بهترین پینگ از ریشه درست شد؛ آمریکا و اروپای سریع (GB/FR/DE/NL/US/PL/LT) وارد رقابت شدن، انتخاب با پینگ و سرعت واقعی دانلود از داخل تونل است، کش با آخرین اندازه‌گیری واقعی به‌روز می‌شود نه بهترین پینگ قدیمی، و اگه کشور برنده پینگ بالای ۱۲۰۰ یا سرعت زیر ۳ مگ داشت همان اتصال یک بار خودکار می‌رود کشور بعدی.\nنسخه 3.0.42: Auto معمولی بدون قفل برگشت تا خروجی ایران هم ممکن باشد؛ بهترین پینگ حالا چیپ جدا کنار بدون قفل است و فقط وقتی خودت انتخابش کنی بهترین کشور خارجی بر اساس پینگ با قفل کشور گرفته می‌شود و مسیر مستقیم کنار می‌ماند.\nنسخه 3.0.41: Auto بدون قفل بهترین کشور خارجی را بر اساس پینگ انتخاب می‌کرد و مسیر مستقیم و خروجی ایران را کنار می‌گذاشت؛ پینگ واقعی کشورها سبک کش می‌شود، هر اتصال حداکثر یک کشور نزدیکِ اندازه‌گیری‌نشده را امتحان می‌کند و بعد بهترینِ کش‌شده را می‌گیرد، بدون موتور یا پروب اضافه. افت پینگ بعد از TUN هم با پروب دوم محدود و تعویض یک‌باره به پشتیبان بهتر گرفته می‌شود و خطای قدیمی تلاش قبلی دیگر «آخرین خطا» نیست.\nنسخه 3.0.40: سرعت TIP PoW مثل نسخه اصلی تنظیم شد؛ MTU زنجیره ۱۴۰۰، بافر TCP ‏۲۵۶ کیلوبایت، سقف جلسه ۴۰۹۶، کش DNS بزرگ‌تر و UDP از مسیر TCP، و رقابت Psiphon با ۱۶ کاندید و ۶ کارگر تا جلسه MASQUE شلوغ نشود.\nنسخه 3.0.39: علت واقعی قطع و وصل دوباره تونل TIP PoW بعد از بالا آمدن TUN پیدا و درست شد؛ هسته Psiphon باید بداند در حالت VPN هستیم، وگرنه TUN خودمان را تغییر شبکه حساب می‌کرد و تونل را از نو می‌زد. اثبات بعد از TUN سریع‌تر شد و پینگ نمایشی همان پینگ اثبات داخل تونل است و پینگ تست سرعت جدا برچسب خورد. پنجره مسابقه Auto از ۴۰ به ۱۲ ثانیه رسید تا Tor آماده معطل نماند، لغو Tor دیگر «آخرین خطا» نیست، اسکن پل‌های Tor روی همان شبکه کش می‌شود، اثبات T1 روشن و بدون تکرار شد، برچسب مسیر WARP واضح شد، روی وای‌فای اپراتور سیم‌کارت نشان داده نمی‌شود و لاگ تلاش پروتکل‌ها خلاصه شد.\nنسخه 3.0.36: علت برنده‌نشدن TIP PoW در Auto آمریکا از ریشه درست شد؛ هسته بیرونی با اسکن thorough خودش قبل از شنیدن پورت، کل رنج را می‌چرخید و با بودجه مسیر ما وسط اسکن کشته می‌شد و اصلاً به Psiphon نمی‌رسید. حالا مسیر اول با peerهای اثبات‌شده اسکن خودمان و حالت turbo شروع می‌شود، اسکن چند مسیر پشتیبان نگه می‌دارد، اثبات GameDNS کند رد می‌شود و Tor بدون قفل برای کشور نامشخص مدار اضافه نمی‌سازد.\nنسخه 3.0.35: طراحی عین خروجی استیچ تأییدشده پیاده شد، بدون هیچ تغییر رنگ و چیدمان و متن: سربرگ لوگو و TipFree، دیسک اتصال با تایمر و هاله سه‌حالته، کارت لوکیشن و قفل کشور و ترافیک زنده، موتورها، فعالیت و گزارش تشخیصی برای آنا، کانفیگ‌ها، تنظیمات، برنامه‌های دور زدن، اسکن QR، افزودن کانفیگ، چک‌لیست مراحل اتصال، تست سرعت و آپدیت؛ روشن و تیره و فارسی و انگلیسی. با شماره نسخه بالاتر از 3.0.34 منتشر شد تا روی گوشی‌هایی که 3.0.34 رو داشتن حتماً آپدیت بشه؛ رفتار موتورها عوض نشده.\nنسخه 3.0.34: طراحی تازه بر پایه پیش‌نمایش تأییدشده استیچ پیاده شد؛ ناوبری پنج‌تبه اتصال/موتورها/فعالیت/کانفیگ/تنظیمات، دیسک برآمده با هاله سه‌حالته، کارت‌های شیشه‌ای مات و سربرگ یک‌ردیفه، روشن و تیره و فارسی و انگلیسی کامل. همه موتورها و امکانات و گزارش تشخیصی سر جایشان ماندند و رفتار موتورها عوض نشد.\nنسخه 3.0.33: اتصال TIP PoW مثل نسخه اصلی سریع شد؛ اسکن دیگه همه ۲۸۸ مسیر رو کامل نمی‌چرخه، اولین مسیر سالم با سه نمونه تأیید می‌شه و همون لحظه اتصال شروع می‌شه، مسیر سالم کش می‌شه و دفعه بعد اول امتحان می‌شه و کش کهنه پاک می‌شه. انتخاب پروتکل Psiphon بومی و یک‌مرحله‌ای شد با رقابت هم‌زمان همه پروتکل‌ها، بدون ری‌استارت استراتژی دوم. اثبات بعد از TUN هم قطع لحظه‌ای تونل رو رد می‌کنه و دوباره امتحان می‌کنه.\nنسخه 3.0.32: هسته Direct/PoW دیگه قبل از آماده‌شدن کشته نمی‌شه؛ شروع اول بودجه واقعی بلوغ می‌گیره و پروب ناموفق تا پایان مهلت روی همان هسته دوباره امتحان می‌شه، کش endpoint مسموم پاک می‌شه و اسکن WARP بین موتورهای Auto مشترک شد. GameDNS با دامنه و از DNS بازی خودش اثبات می‌شه، نه IP مستقیم فیلترشده. خودآزمایی گزارش تشخیصی صادقانه می‌گه پروبش مسیر مستقیم زیر تونله و وضعیت VPN واقعی خوانده می‌شه. Tor کند هم کاربر را معطل PoW مرده نگه نمی‌دارد.\nنسخه 3.0.31: دکمه «گزارش تشخیصی برای آنا» در تب فعالیت و تنظیمات آمد؛ با یک لمس گزارش کامل کپی یا ذخیره می‌شود: نسخه برنامه و هسته‌ها، دستگاه و سیستم‌عامل، آخرین اقدام‌ها و نقطه گیر، کد و متن آخرین خطا، وضعیت شبکه و IP خروجی و پینگ، تنظیمات با راز پوشیده، نتیجه خودآزمایی زنده، تعداد و پروتکل کانفیگ‌ها بدون راز و ساعت دقیق همه اتفاق‌ها.\nنسخه 3.0.30: علت وصل‌نشدن TIP PoW از ریشه درست شد؛ کتابخانه نیتیو Psiphon در بسته‌بندی حذف شده بود و کلاسش بدون ثبت نیتیو می‌مرد، حالا با اسم خودش libgopsi کنار کتابخانه Xray هست و هر پروسس کتابخانه خودش را بار می‌کند، استراتژی دوم Psiphon در پروسس تازه اجرا می‌شود و خطای هر دو استراتژی در لاگ می‌ماند. مسیرهای مرده WARP هم سریع‌تر رها می‌شوند تا PoW در مسابقه Auto شانس واقعی داشته باشد.\nنسخه 3.0.29: سپر ایمنی گوگل هنگام نصب کمتر گیر می‌دهد؛ مجوز نصب پکیج و نصب داخلی آپدیت حذف شد و دانلود آپدیت اندروید از لینک رسمی درایو در مرورگر باز می‌شود، موقعیت تقریبی اضافی حذف شد و پشتیبان‌گیری و ترافیک بدون رمز بسته شد.\nنسخه 3.0.28: قفل کشور Tor از ریشه درست شد؛ کد کشور با حروف کوچک به Tor داده می‌شود، قفل روی دیمن زنده دوباره اعمال و مدارهای از پیش ساخته‌شده بسته می‌شوند تا خروجی واقعاً کشور قفل‌شده باشد. برای همه لوکیشن‌ها مدار تازه اضافه شد: اگه اثبات خروجی کشور اشتباه یا نامشخص بود، Tor مدار تازه می‌سازد و چند بار دوباره امتحان می‌کند تا خروجی واقعی ثابت شود یا صادقانه رد شود. مسیرهای تازه PoW برای همه قفل‌ها: اسکن تازه با endpoint و SNI چرخیده، peer مرده کنار گذاشته می‌شود، مسیر مرده سریع رها و مسیر بعدی امتحان می‌شود و لایه WARP تا سه دور تازه می‌گیرد. گیر bootstrap زودتر رها می‌شود و دسته پل بعدی سریع‌تر شروع می‌شود. پنجره مسابقه Auto هم Tor آماده را وقتی مسیرهای PoW یکی‌یکی می‌میرند بی‌جهت معطل نمی‌کند.\nنسخه 3.0.26: ظاهر برنامه دقیقاً به پیش‌نمایش تأییدشده رسید: کارت موتورها با گرید دو ستونه هر ۸ موتور و حاشیه نارنجی انتخاب، دیسک آبی ثابت با متن وضعیت و موتور و قفل/خروجی و پینگ داخلش و هاله سه‌حالته بدون برچسب، کارت قفل کشور با چیپ‌های درجا، چک‌لیست پنج‌مرحله‌ای اتصال از داده واقعی قدم‌ها، کارت جادوی اتصال روی خانه با پروب واقعی و دکمه اتصال با پیشنهاد، تنظیمات سه‌کارته پیش‌نمایش با ردیف تنظیمات PoW و چیپ زبان/ظاهر و دکمه‌های قرصی گرادیانی، لاگ فعالیت روی خانه در حالت وصل، سربرگ یک‌ردیفه لوگو و TipsTopNetwork و قرص نارنجی TipFree، تیره سرمه‌ای به بنفش و کارت شیشه‌ای بلوردار با شعاع ۲۴، و ذخیره زبان انتخابی بعد بستن برنامه. همه امکانات نسخه قبل سر جایشان ماندند.\nنسخه 3.0.25: همه امکانات باقی‌مانده اضافه شد: واردکردن کانفیگ Xray با QR و فایل و اشتراک‌گذاری، دریافت خودکار کانفیگ با کلید ECH، سازنده کانفیگ، تست سرعت مسیر و گراف زنده ترافیک، جعل GPS، اشتراک LAN، تایل تنظیمات سریع، ویجت، دفتر ترافیک ماهانه، بلاک‌لیست ردیاب، اتصال خودکار بعد از بوت و مکث/ادامه.\nنسخه 3.0.25: نسخه تمیز لغو شد و همه موتورها برگشتند: Xray و TIP Direct و Clean IP و GameDNS کنار TIP PoW و Tor و Geph. اسکن WARP گسترده و چندزیرشبکه شد، اسکنر SNI و کانفیگ Xray و اشتراک و پشتیبانی و تشخیص اپراتور اضافه شد. سه ایراد از ریشه درست شد. Kill Switch روشن دیگر Auto را خراب نمی‌کند: موقع اتصال اینترنت بقیه برنامه‌ها بسته می‌ماند ولی فقط خود برنامه و موتورها (اسکن و WARP زیر PoW و Psiphon و Tor و Geph) عبور می‌کنند، DNS موتورها از DNS واقعی شبکه می‌رود نه آدرس جعلی، و لغو یا شکست اتصال هم اینترنت را بسته نگه می‌دارد تا نشت نشود. انتخاب برنامه‌های عبور مستقیم واقعاً ذخیره می‌شود، بعد بستن و باز کردن برنامه می‌ماند و همان لحظه روی اتصال فعلی اعمال می‌شود. راهنمای جادویی بر اساس تست واقعی DNS و trace و HTTPS پیشنهاد می‌دهد، نه یک جواب ثابت. در Auto دیگر Tor فقط چون زودتر رسید برنده نمی‌شود؛ کیفیت واقعی (پینگ و کلاس سرعت موتور) معیار است و PoW سالم فرصت محدود دارد تا برنده شود. لایه WARP مسیر مرده را سریع رها می‌کند، peer و SNI را متنوع امتحان می‌کند و یک بار با اسکن تازه دوباره تلاش می‌کند؛ اثبات دامنه‌ای بعد TUN هم با چند میزبان و تلاش دوباره انجام می‌شود تا یک خطای گذرا اتصال سالم را رد نکند.\nنسخه 3.0.24: ارور نصب روی نسخه قبلی از ریشه درست شد؛ هر سه فایل نصب (یونیورسال و ۶۴بیتی و ۳۲بیتی) حالا یک کد نسخه یکسان و بالاتر از همه نسخه‌های قبلی دارند و با همان امضای همیشگی روی نسخه نصب‌شده نصب می‌شوند، بدون حذف برنامه.\nنسخه 3.0.23: شماره نسخه لاگ و آپدیت با نسخه واقعی یکی شد. لایه WARP زیر PoW مثل ویندوز شد: لیست لبه‌های تمیز اسکن به هسته داده می‌شود، ابفاسکیشن دوباره تلاش می‌شود و مسیرها روی peerهای متفاوت پخش می‌شوند تا یک peer مرده همه بودجه را نخورد. Tor سریع‌تر بالا می‌آید: دسته اول فقط سریع‌ترین پل‌های زنده و دسته گیرکرده زودتر رها می‌شود.\nنسخه 3.0.22: طراحی پریمیوم تازه با دیسک برآمده و سایه‌دار و کارت‌های شیشه‌ای، روشن و تیره و فارسی و انگلیسی کامل. لغو اتصال وسط وصل‌شدن فوری شد و تعویض موتور وسط اتصال ممکن شد. Auto فقط بعد از اثبات واقعی دامنه‌ای داخل تونل وصل اعلام می‌شود و تا آن لحظه موتور پشتیبان نگه داشته می‌شود؛ اگر اثبات رد شود خودش به پشتیبان برمی‌گردد. نسخه تمیز شد: فقط Auto و TIP PoW و Tor+WebTunnel و Geph ماندند و TIP Direct و Clean IP و GameDNS حذف شدند؛ Auto فقط بین همین سه موتور انتخاب می‌کند.\nنسخه 3.0.21: حلقه آپدیت ویندوز اصلاح شد؛ نسخه هر پلتفرم جدا خوانده می‌شود و Setup ویندوز 3.0.21 هم منتشر شد تا آپدیت از 3.0.20 واقعاً انجام شود و تکرار نشود. کرش بستن سوکت Tor بعد از بالا آمدن TUN از ریشه اصلاح شد؛ نخ relay دیگه با SocketException برنامه رو نمی‌کشه. Clean IP و GameDNS واقعی شدن: Clean IP اسکن تمیز و اتصال از هسته WARP با اثبات ترافیک و کشور از مسیر خودش و TUN؛ GameDNS اسکن واقعی سرورهای DNS بازی، انتخاب سریع‌ترین و TUN با همان DNS، بدون عوض‌کردن کشور خروجی. Geph رایگان هم اگه خروجی کشور قفل‌شده رو نداشته باشه کشورهای موجود رو روشن نشون می‌ده.\nنسخه 3.0.20: اسم نمایشی برنامه TipFree شد (برند TipsTopNetwork و لوگوی واحد سر جاشونن و آپدیت روی نسخه قبلی نصب می‌شه). موتور Geph واقعی شد؛ حساب رایگان خودش ساخته می‌شه، خروجی‌های واقعی اسکن و سبک‌ترین خروجی مجاز انتخاب می‌شه و کشور خروجی از مسیر خودش ثابت می‌شه. Auto دیگه با Tor کند برنده نمی‌شه وقتی PoW سالم سریع‌تر در راهه؛ کم‌پینگ‌ترین اثبات‌شده برنده‌ست. شمارنده اسکن 96/48 درست شد، بسته‌شدن وسط کار Tor با سقف سشن و لاگ کرش قابل‌مشاهده اصلاح شد و آپدیت ویندوز دیگه فایل اندروید رو دانلود نمی‌کنه؛ Setup ویندوز رو از Drive می‌گیره، بررسی می‌کنه و اجرا می‌کنه. Split tunneling آمد: برنامه‌های تیک‌خورده مستقیم می‌روند و بقیه از VPN (ویندوز هم با انتخاب برنامه/پروسس). Kill Switch هم آمد تا قطع VPN نشت مستقیم ندهد و بستن برنامه از اخیرها VPN را قطع نمی‌کند؛ اعلان دائمی با دکمه قطع دارد.\nنسخه 3.0.19: استراتژی اتصال ویندوز به‌روز شد: کانفیگ هسته ویندوز درست شد تا PoW همان اول با فیلد ناشناخته رد نشود، Tor هر دسته پوشه جدا دارد تا پروسس مانده قفلش نکند و تونل کل دستگاه ویندوز با TUN واقعی و DNS و پاک‌سازی بعد قطع فعال شد.\nنسخه 3.0.18: نسخه ویندوز فایل نصبی واقعی گرفت، مثل برنامه قبلی، با میانبر دسکتاپ و استارت و حذف نصب. بسته‌شدن بی‌صدای برنامه ویندوز هنگام اتصال هم از ریشه درست شد و اگه خطای پیش‌بینی‌نشده‌ای پیش بیاد، برنامه دلیلش رو نشون می‌ده و لاگش رو ذخیره می‌کنه.\nنسخه 3.0.17: حالت پوسته مثل TipClient چهارحالته شد و فقط توی تنظیماته: پیش‌فرض سیستم، روشن، تیره سرمه‌ای و مشکی. پیش‌فرض برنامه روشنه و تا خودت از تنظیمات عوضش نکنی همون روشن می‌مونه؛ انتخابت ذخیره می‌شه. دکمه پوسته از کنار زبان توی هدر حذف شد. Tor هم روی دستگاه با خروجی واقعی فرانسه و آمریکا ثابت شد.\nنسخه 3.0.16: اثبات کشور خروجی Tor درست شد؛ کشور از پاسخ واقعی خوانده می‌شه و اگه نامشخص بود منبع دوم هم از مسیر خود Tor چک می‌شه و برای مدار تازه بیشتر صبر می‌کنه. هدر لاگ هم نسخه واقعی نصب‌شده رو نشون می‌ده و دانلود آپدیت Drive مقاوم‌تر شد.\nنسخه 3.0.15: موتور Tor+WebTunnel واقعی شد؛ اسکن پل‌ها، درصد واقعی بوت‌استرپ توی قدم‌های زنده، حافظه پل سالم و برگشت خودکار fragment. Xray و TIP Panel و TIP SSH و اشتراک‌ها از این برنامه حذف شدن و فقط توی TipClient می‌مونن، چون سرور رایگان ندارن و موتور کانفیگ/سرور کاربرن؛ این برنامه فقط موتورهای رایگان خودش رو داره.\nنسخه 3.0.14: کتابخانه هسته PoW با اسم اصلی خودش برگشت، چون تغییر اسمش باعث کرش پروسه و وصل‌نشدن می‌شد. Direct هم حالا فقط وقتی آماده اعلام می‌شه که ترافیک TLS واقعی ازش رد بشه و مسیر مرده سریع می‌ره سراغ مسیر بعدی.\nنسخه 3.0.13: علت وصل‌نشدن PoW پیدا و از ریشه درست شد؛ کلاس‌های لازم هسته Psiphon حالا داخل برنامه هستن و توی CI هم تعریف واقعی کلاس‌ها چک می‌شه، نه فقط اسمشون. Direct هم دیگه با شنیدن پورت آماده اعلام نمی‌شه؛ اول یه اتصال واقعی ازش رد می‌شه و اگه مسیر اول مرده بود خودش مسیر بعدی اسکن رو امتحان می‌کنه. حالت تیره هم سرمه‌ای واقعی شد و دکمه وسط شیشه‌ای و درخشان شد.',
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
            'Version 3.0.50: one-tap Report a problem in Settings and Copy report in Activity — fixed-template report with the last 300 log lines, every secret masked (passwords, tokens, keys, subscription links, full configs, UUIDs, emails, mobile numbers, public IP), short preview with Copy and Share; never sent to a server automatically.\nVersion 3.0.49: Aurora theme really applied across the whole app — emerald/cyan/violet/pink ribbons over the full screen, aurora-gradient connect disc with glowing ring, matching cards and bottom nav, in both polar-night dark and aurora-dawn light. Xray core fixed at the root: the xudp base key must decode to exactly 32 bytes and the core now really starts. GameDNS with an IR exit no longer enters the winner queue, cancelling a connect is clean, and the zero-live Tor scan is shorter with a longer negative cache. Live-step box is readable, the bottom nav no longer covers text and labels are not truncated.\nVersion 3.0.48: Xray engine fixed at the root — the core never started because its xudp base key was too short and now starts with a valid 32-byte key; config scanning honours the country lock, never selects a known other-country profile, and probes in parallel so 63 configs no longer park the Auto race. All five US-log issues fixed together: a slow PoW proof no longer wins instantly, Tor with zero live bridges leaves at once with no pointless bootstrap, the speed sample is taken under country lock and manual too, and second-country fallback is proven by a complete-failure scenario test. Approved aurora design applied: polar-night dark and aurora-dawn light, visual layer only.\nVersion 3.0.47: Xray auto-fetch button fixed at the root — progress and result now show inside the add-config sheet itself (they used to hide behind it), the mirror source is tried first, every source has a full time budget and a broken or empty source falls through to the next, and ECH key resolution no longer blocks the button.\nVersion 3.0.46: Original-app connect behaviour implemented step by step — a completely failed BEST race now tries the next country once and demotes the dead country in cache, the WARP outer leg in a race is capped at 3 routes/~45s, the Auto traffic probe drops from 35s to 12s, Geph retries one alternate exit after a probe failure, the whole race budget is 66s, proven routes are learned and stage logs (route/data/DNS/TUN) are transparent.\nVersion 3.0.45: BEST fix from the 2026-12-26 Irancell device log — a known good country (DE cached 409ms/3.8Mbps) is no longer preempted by distant CA exploration, Geph with a clearly better proven ping (660ms vs PoW 991ms) now wins the race, and a ready Geph with an acceptable ping waits 4s instead of 8s for a faster-class engine. Design and engines unchanged.\nVersion 3.0.44: new TipPro-like design in both deep-navy dark and clean light/white — centred connect disc with one symmetric halo and orange/amber/green state ring, tidy header with green Free chip, uniform cards and floating pill nav; behaviour and engines unchanged. BEST speed fix from the 2026-12-25 device log — a usable winner is no longer torn down just for measuring under 3Mbps (GB 623ms/2.0Mbps was killed and the re-race landed on worse FR after 50s); only unusable ping/dead speed or a clearly better cached alternative switches once. NL and PL (Geph-deliverable) explore earlier, CA joins the pool, Geph skips countries it cannot deliver before account proof-of-work, connected is announced right after the post-TUN proof, the speed sample is shorter, and the WARP outer leg stays warm briefly so a country switch reuses it instead of rebuilding.\nVersion 3.0.43: Best ping fixed at the root; US and fast Europe (GB/FR/DE/NL/US/PL/LT) now compete, selection uses ping plus real in-tunnel download speed, the cache keeps the latest real measurement instead of the best old ping, and a winner above 1200ms ping or below 3Mbps switches once to the next country inside the same connect.\nVersion 3.0.42: plain Auto with no lock is back, so an Iran exit is possible again; Best ping is now a separate chip beside No lock and only when you pick it does Auto lock to the best foreign country by ping, excluding direct routes.\nVersion 3.0.41: Auto with no lock picked the best foreign country by ping and excluded direct/IR exits; real country pings are cached lightly, each connect explores at most one unmeasured near country and then targets the best cached one, with no extra engines or probes. Post-TUN ping degradation is caught by one bounded re-probe and a one-time switch to a better proven backup, and a stale error from an earlier attempt is no longer the diagnostic last-error.\nVersion 3.0.40: TIP PoW throughput now mirrors the original chain — MTU 1400, 256KiB TCP buffers, 4096 sessions, larger DNS cache, UDP-over-TCP, and a 16-candidate/6-worker Psiphon race so the MASQUE session is not contended.\nVersion 3.0.39: the real root of the TIP PoW tunnel drop/re-dial after TUN up is fixed — Psiphon is now told it is in VPN mode, so its network monitor no longer treats our own TUN as a network change and re-dials. Post-TUN proof is faster, the displayed ping is the in-TUN proof ping and speed-test ping is labelled separately. The Auto quality window drops from 40s to 12s so a ready Tor is not parked, cancelled Tor is no longer the diagnostic last-error, Tor bridge scans are cached per network, T1 exit proof is single-source-labelled and honest, the WARP fallback-route label is clear, Wi-Fi no longer reports the SIM operator, and protocol-attempt logs are summarized.\nVersion 3.0.38: PoW TUN disallowed our own package (necessary, but the device log proved it was not sufficient on its own — see 3.0.39); fast stage disables tactics so no meek dials, fewer concurrent candidates for lower ping, Geph skips unsupported locks from cache, Xray without a profile stays out of Auto, Tor stops once the winner TUN is up, diagnostic last-error and self-test error are honest, post-TUN ping is the successful attempt latency.\nVersion 3.0.37: diagnostic report no longer calls a healthy connection stuck; the benign LocalProxyError notices Psiphon emits while its tunnel re-establishes after TUN up, and normal Auto eligibility skips, are not reported as stuck-point or last-error when connected. TIP PoW ping: low-latency protocols (SSH/OSSH/TLS-OSSH/Shadowsocks-OSSH) race first and slow meek polling only enters the fallback stage, so a slow meek server cannot win and the post-TUN tunnel re-establish re-dials only fast protocols.\nVersion 3.0.36: TIP PoW not winning Auto US fixed at the root; the outer core in thorough mode swept its whole range before listening and our route budget killed it mid-scan, so it never reached Psiphon. The first route now starts turbo over scan-proven peers, the scan keeps fallback routes, slow GameDNS proof is rejected, and Tor builds no extra circuit for an unverifiable country with no lock.\nVersion 3.0.35: the approved Stitch design implemented exactly, with no color, layout or text changes: logo + TipFree header, connect disc with timer and three-state halo, location, country lock and live traffic cards, engines, activity with the Diagnostic report for Ana, configs, settings, direct-bypass apps, QR scanner, add-config sheet, connect checklist, speed test and update sheet; light/dark and Persian/English. Released above 3.0.34 so phones already on 3.0.34 update for sure; engine behavior is unchanged.\nVersion 3.0.34: the approved Stitch-based design is implemented: five-tab navigation (Connect/Engines/Activity/Configs/Settings), raised disc with three-state halo, frosted glass cards and a clean single-row header, complete light/dark and Persian/English. All engines, features and the diagnostic report stay; engine behavior is unchanged.\nVersion 3.0.33: TIP PoW now connects like the original app; the scan no longer walks all 288 routes, the first healthy route is verified with three samples and connecting starts at once, the healthy route is cached and tried first next time and stale cache is dropped. Psiphon protocol selection is native and single-stage with all protocols racing, no second-strategy restart. The post-TUN proof rides out the brief tunnel re-establish and retries.\nVersion 3.0.32: the Direct/PoW core is no longer killed before it matures; the first start gets a realistic budget, failed probes retry on the same core until the deadline, a poisoned endpoint cache is dropped, and the WARP scan is shared across Auto engines. GameDNS proves itself by domain through its own game DNS, not a filtered direct IP. The diagnostic self-test honestly labels its probe as the direct underlay and VPN state is read for real. Slow Tor no longer holds the user for a dead PoW.\nVersion 3.0.31: one-tap Diagnostic report for Ana in Activity and Settings; copies or saves the full report: app and core versions, device and OS, recent actions and stuck point, last error code and text, network state, exit IP and ping, secret-free settings, live self-test result, config counts by protocol with no secrets, and exact timestamps for every event.\nVersion 3.0.30: TIP PoW root-cause fix — the Psiphon native library was stripped during packaging, so its class died with no native registration; it now ships as libgopsi beside the Xray library and each process loads its own gomobile runtime, the second Psiphon strategy runs in a fresh process, both strategy errors stay in the log, and dead WARP routes are dropped faster so PoW gets a real chance in the Auto race.\nVersion 3.0.29: fewer Google Play Protect install warnings — the install-packages permission and in-app APK self-install are gone, Android updates open the official Drive download in the browser, the redundant coarse-location permission is removed, and backup/cleartext traffic are disabled.\nVersion 3.0.28: Tor country lock fixed at the root — the country code now reaches Tor lowercase, the lock is re-applied on the live daemon and prebuilt circuits are closed so the exit really is the locked country. Fresh circuits for every location: a wrong-country or unverifiable exit proof rebuilds the Tor circuit and retries several times until the real exit is proven or honestly rejected. Fresh PoW routes for every lock: rescans rotate endpoints and SNI, dead peers are excluded, dead routes are dropped fast for the next one, and the WARP leg gets up to three fresh rounds. Stalled bootstrap batches are dropped sooner, and the Auto quality window no longer holds a proven Tor while PoW routes die one by one.\nVersion 3.0.26: the app now matches the approved preview exactly: 2-column engine grid card with all 8 engines and an orange selected outline, fixed blue disc with status, engine, lock/exit and ping inside and the three-state halo with no labels, country-lock card with inline chips, 5-stage connect checklist from real step data, connection-magic card on home with a real probe and Connect with suggestion, three-card preview settings with the PoW settings row, language/appearance chips and gradient pill buttons, activity log on home when connected, one-row header with logo, TipsTopNetwork and the orange TipFree pill, navy-to-purple dark theme, blurred glass cards with radius 24, and the chosen language now persists. Every previous feature stays.\nVersion 3.0.25: every remaining feature added: Xray profile QR/file import and sharing, automatic config fetch with ECH keys, config builder, route speed test and live traffic graph, GPS spoofing, LAN sharing, Quick Settings tile, home widget, monthly traffic ledger, tracker blocklist, boot auto-connect and pause/resume.\nVersion 3.0.25: the clean version is revoked and every engine is back: Xray, TIP Direct, Clean IP and GameDNS alongside TIP PoW, Tor and Geph. Wide multi-subnet WARP scan, SNI Scanner, Xray configs/subscription, support and operator detection added. Three root-cause fixes. Kill Switch on no longer breaks Auto: while connecting, other apps stay sealed but only the app and its engines (scan, WARP under PoW, Psiphon, Tor, Geph) pass, engine DNS uses the real network resolvers instead of the fake address, and cancelling or failing a connect keeps traffic sealed with no leak. Split-tunneling app selection now really persists, survives closing the app, and applies to the live connection immediately. The quick-start wizard recommends from real DNS, trace and HTTPS probes instead of one fixed answer. In Auto, Tor no longer wins just for arriving first; real quality (ping and engine throughput class) decides and a healthy PoW gets a bounded chance to win. The WARP layer drops dead routes fast, diversifies peer and SNI, and retries once with a fresh scan; the post-TUN domain proof retries across hosts so one transient failure cannot reject a healthy connection.\nVersion 3.0.24: fixed the install error over the previous version at the root — all three APKs (universal, 64-bit, 32-bit) now carry one identical version code above every earlier build and the same fixed signature, so they install over the installed app without uninstalling.\nVersion 3.0.23: log/update version now matches the real installed version. The WARP layer under PoW matches Windows: scan-proven clean edges seed the core, obfuscation retries, and routes spread over distinct peers so one dead peer cannot eat the whole budget. Tor bootstraps faster: first batch is only the fastest live bridges and a stalled batch is dropped sooner.\nVersion 3.0.22: new premium design with a raised shadowed disc and glass cards, light and dark, Persian and English complete. Cancelling while connecting is instant and switching engines mid-connect works. Auto declares connected only after a real in-tunnel domain proof and keeps the backup engine until then, falling back to it if the proof fails. Clean release: only Auto, TIP PoW, Tor+WebTunnel and Geph remain; TIP Direct, Clean IP and GameDNS were removed and Auto chooses only among those three.\nVersion 3.0.21: fixed the Windows update loop — each platform now reads its own version, and the Windows 3.0.21 Setup ships so updating from 3.0.20 really completes instead of repeating. Fixed the Tor socket-close crash after TUN came up at the root; the relay thread no longer kills the app with SocketException. Clean IP and GameDNS are real: Clean IP scans clean peers and connects via the WARP core with own-path traffic/country proof and TUN; GameDNS scans real game DNS servers, picks the fastest and TUNs through it without changing exit country. Geph Free now clearly lists available countries when the locked country has no free exit.\nVersion 3.0.20: the app display name is now TipFree (TipsTopNetwork brand and the single logo stay, and it installs over the previous version). Geph is real now — the free account is created automatically, real exits are scanned and the lightest allowed exit is picked, and the exit country is proven through Geph itself. Auto no longer lets slow Tor win while a healthy faster PoW is on its way; the lowest proven ping wins. The 96/48 scan counter is fixed, the Tor mid-work close is bounded with a visible crash log, and Windows update no longer downloads the Android file — it fetches, verifies and launches the Windows Setup from Drive. Split tunneling is here: ticked apps go direct, the rest via VPN (Windows app/process picker too). Kill Switch blocks leaks on disconnect, and swiping the app from Recents no longer drops the VPN; the ongoing notification has a Disconnect button.\nVersion 3.0.19: Windows connection strategy updated: the Windows core config is fixed so PoW no longer dies on an unknown field, Tor batches use isolated data dirs so a stale process cannot lock them, and whole-device Windows TUN with DNS and cleanup is real.\nVersion 3.0.18: Windows now ships a real installer like the previous app, with desktop and Start shortcuts and an uninstaller. The silent Windows close on Connect is fixed at the root, and any unexpected error is now shown and logged instead of vanishing.\nVersion 3.0.17: theme mode is now four-way like TipClient and lives only in Settings: system default, light, navy dark and black. The app defaults to light and stays light until you change it in Settings; your choice is saved. The header theme button beside the language button is gone. Tor is now device-proven with real FR and US exits.\nVersion 3.0.16: Tor exit-country proof is fixed — the country is read from the real response, a second independent source is checked through Tor itself when unclear, and new circuits get more time. The log header shows the real installed version and Drive update downloads are more resilient.\nVersion 3.0.15: the Tor+WebTunnel engine is real now — visible bridge scan, real bootstrap percent in the live steps, healthy-bridge memory and automatic fragment fallback. Xray, TIP Panel, TIP SSH and subscriptions were removed from this app and live only in TipClient, since they have no free server and are config/user-server engines; this app keeps only its own free engines.\nVersion 3.0.14: the PoW core library is back under its original name; renaming it crash-looped the process. Direct now reports ready only after real TLS traffic passes, and a dead route quickly falls through to the next one.\nVersion 3.0.13: the root cause of PoW not connecting is fixed; the Psiphon core classes are now actually inside the app and CI verifies real class definitions, not just names. Direct no longer reports ready just because its port listens; a real connection must pass first, and a dead first route falls through to the next scanned route automatically. Dark mode is now a true deep navy with a bright glassy glowing centre disc.',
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
    // Approved redesign bottom nav: floating pill, radius 33,
    // selected tab filled brand blue, icon over label, aligned
    // in both themes. All five existing tabs stay.
    final tabs = <(IconData, String)>[
      (Icons.power_settings_new, t('اتصال', 'Connect')),
      (Icons.hub_outlined, t('موتورها', 'Engines')),
      (Icons.monitor_heart_outlined, t('فعالیت', 'Activity')),
      (Icons.dns_outlined, t('کانفیگ', 'Configs')),
      (Icons.settings_outlined, t('تنظیمات', 'Settings')),
    ];
    return ConstrainedBox(
      constraints: const BoxConstraints(maxWidth: 640),
      child: Container(
        key: const ValueKey('bottom-nav'),
        padding: const EdgeInsets.all(6),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(_D.navRadius),
          color: tk.dark
              ? const Color(0xFF0A2138).withValues(alpha: 0.96)
              : const Color(0xFFF4FFFA).withValues(alpha: 0.97),
          border: Border.all(color: tk.border),
          boxShadow: [
            BoxShadow(
                color: const Color(0xFF020A1C)
                    .withValues(alpha: tk.dark ? 0.50 : 0.18),
                blurRadius: 32,
                spreadRadius: -10,
                offset: const Offset(0, 14)),
          ],
        ),
        child: Row(
          children: [
            for (var i = 0; i < tabs.length; i++)
              Expanded(
                child: Material(
                  color: Colors.transparent,
                  child: InkWell(
                    key: ValueKey('nav-tab-$i'),
                    onTap: () => setState(() => tab = i),
                    borderRadius: BorderRadius.circular(999),
                    child: Container(
                      height: 54,
                      alignment: Alignment.center,
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(999),
                        gradient: tab == i ? tk.auroraGradient : null,
                        boxShadow: tab == i
                            ? [
                                BoxShadow(
                                    color: tk.accent
                                        .withValues(alpha: 0.45),
                                    blurRadius: 18,
                                    spreadRadius: -6,
                                    offset: const Offset(0, 8)),
                              ]
                            : null,
                      ),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Icon(tabs[i].$1,
                              size: 20,
                              color: tab == i ? Colors.white : tk.muted),
                          const SizedBox(height: 3),
                          FittedBox(
                            fit: BoxFit.scaleDown,
                            child: Text(tabs[i].$2,
                                maxLines: 1,
                                style: TextStyle(
                                    fontSize: 11,
                                    fontWeight: FontWeight.w800,
                                    color:
                                        tab == i ? Colors.white : tk.muted)),
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
              ),
          ],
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

  Path _path(Size size, List<double> points) {
    final path = Path();
    if (points.length < 2) {
      path.moveTo(0, size.height - 2);
      path.lineTo(size.width, size.height - 2);
      return path;
    }
    for (var i = 0; i < points.length; i++) {
      final x = size.width * i / (points.length - 1);
      final y = size.height - points[i] * (size.height - 4) - 2;
      if (i == 0) {
        path.moveTo(x, y);
      } else {
        path.lineTo(x, y);
      }
    }
    return path;
  }

  @override
  void paint(Canvas canvas, Size size) {
    // Stitch graph: download area fill #2196F3 .38 -> 0, solid
    // 2.2 line; upload #FF8A1E 1.6 dashed (3 3) line.
    final downPath = _path(size, down);
    final fill = Path.from(downPath)
      ..lineTo(size.width, size.height)
      ..lineTo(0, size.height)
      ..close();
    canvas.drawPath(
        fill,
        Paint()
          ..shader = LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [
              downColor.withValues(alpha: 0.38),
              downColor.withValues(alpha: 0),
            ],
          ).createShader(Offset.zero & size));
    canvas.drawPath(
        downPath,
        Paint()
          ..color = downColor
          ..style = PaintingStyle.stroke
          ..strokeWidth = 2.2
          ..strokeCap = StrokeCap.round
          ..strokeJoin = StrokeJoin.round);
    final upPath = _path(size, up);
    final dashPaint = Paint()
      ..color = upColor
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1.6
      ..strokeCap = StrokeCap.round;
    for (final metric in upPath.computeMetrics()) {
      var d = 0.0;
      while (d < metric.length) {
        canvas.drawPath(
            metric.extractPath(d, math.min(d + 3, metric.length)),
            dashPaint);
        d += 6;
      }
    }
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

class _OrbitPainter extends CustomPainter {
  const _OrbitPainter(this.progress, this.color, {this.thick = false});
  final double progress;
  final Color color;
  final bool thick;

  @override
  void paint(Canvas canvas, Size size) {
    // Stitch .halo-connecting: conic-gradient(from 0deg,
    // rgba(255,138,30,.9), rgba(255,138,30,.15) 45%,
    // rgba(255,138,30,.9)) rotating 1.4s linear, masked to the
    // band between inset-1 and inset-3 of the 192 wrap.
    final rect = (Offset.zero & size).deflate(4);
    final paint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = thick ? 5 : 3
      ..strokeCap = StrokeCap.round
      ..shader = SweepGradient(
        startAngle: -math.pi / 2,
        endAngle: math.pi * 1.5,
        colors: [
          color.withValues(alpha: 0.9),
          color.withValues(alpha: 0.15),
          color.withValues(alpha: 0.9),
        ],
        stops: const [0, 0.45, 1],
        transform: GradientRotation(progress * math.pi * 2),
      ).createShader(rect);
    canvas.drawArc(rect, 0, math.pi * 2, false, paint);
  }

  @override
  bool shouldRepaint(_OrbitPainter old) =>
      old.progress != progress || old.color != color || old.thick != thick;
}

class DoublePeakPainter extends CustomPainter {
  const DoublePeakPainter({this.dark = false});
  final bool dark;

  @override
  void paint(Canvas canvas, Size size) {
    // The single TipsTopNetwork logo: pale ice-blue double peak
    // with a soft cyan glow (brand law — never another logo).
    // On the light/white theme the same peaks deepen to brand
    // blue so the mark stays readable; shape never changes.
    final w = size.width;
    final h = size.height;
    Offset pt(double x, double y) => Offset(w * x, h * y);
    // Soft glow behind the peaks.
    canvas.drawCircle(
      Offset(w * 0.5, h * 0.58),
      w * 0.42,
      Paint()
        ..shader = RadialGradient(colors: [
          const Color(0xFF38BDF8).withValues(alpha: dark ? 0.35 : 0.22),
          const Color(0xFF38BDF8).withValues(alpha: 0),
        ]).createShader(Rect.fromCircle(
            center: Offset(w * 0.5, h * 0.58), radius: w * 0.42)),
    );
    // Small peak (left), cyan gradient.
    final small = Path()
      ..moveTo(pt(0.04, 0.92).dx, pt(0.04, 0.92).dy)
      ..lineTo(pt(0.36, 0.22).dx, pt(0.36, 0.22).dy)
      ..lineTo(pt(0.56, 0.62).dx, pt(0.56, 0.62).dy)
      ..lineTo(pt(0.62, 0.92).dx, pt(0.62, 0.92).dy)
      ..close();
    canvas.drawPath(
      small,
      Paint()
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: dark
              ? const [Color(0xFF9BE7FB), Color(0xFF35B6E9)]
              : const [Color(0xFF35B6E9), Color(0xFF1565C0)],
        ).createShader(Offset.zero & size),
    );
    // Big peak (right), ice-white gradient (deepens on light).
    final big = Path()
      ..moveTo(pt(0.42, 0.92).dx, pt(0.42, 0.92).dy)
      ..lineTo(pt(0.68, 0.08).dx, pt(0.68, 0.08).dy)
      ..lineTo(pt(0.96, 0.92).dx, pt(0.96, 0.92).dy)
      ..close();
    canvas.drawPath(
      big,
      Paint()
        ..shader = LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: dark
              ? const [Color(0xFFFFFFFF), Color(0xFFC9EFFF)]
              : const [Color(0xFF7FC4FF), Color(0xFF2196F3)],
        ).createShader(Offset.zero & size),
    );
    // Snow cap on the big peak.
    final cap = Path()
      ..moveTo(pt(0.60, 0.34).dx, pt(0.60, 0.34).dy)
      ..lineTo(pt(0.68, 0.08).dx, pt(0.68, 0.08).dy)
      ..lineTo(pt(0.76, 0.34).dx, pt(0.76, 0.34).dy)
      ..lineTo(pt(0.68, 0.27).dx, pt(0.68, 0.27).dy)
      ..close();
    canvas.drawPath(cap, Paint()..color = Colors.white);
  }

  @override
  bool shouldRepaint(covariant DoublePeakPainter oldDelegate) =>
      oldDelegate.dark != dark;
}
