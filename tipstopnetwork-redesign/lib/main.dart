// material.dart is deprecated since Flutter 3.47 in favour of
// package:material_ui, which needs a pubspec dependency first;
// until that lands, keep the SDK import (verified: swapping the
// import + adding material_ui ^1.14.0 analyzes clean).
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
// ignore: deprecated_member_use
import 'package:flutter/material.dart' hide StepState;

import 'dart:async';
import 'dart:io';
import 'dart:math' as math;

import 'core/adapters.dart';
import 'core/engine_contract.dart';
import 'core/log_export.dart';
import 'core/memory_store.dart';
import 'core/native_bridge.dart';
import 'core/orchestrator.dart';
import 'core/updater.dart';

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
  ErrorWidget.builder = (details) => Material(
        color: const Color(0xFF0B1220),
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

/// v3 design tokens (dark/light), straight from the approved preview.
class _T {
  const _T(this.dark);
  final bool dark;
  Color get bg => dark ? const Color(0xFF0B1220) : const Color(0xFFF6F8FB);
  Color get surface => dark ? const Color(0xFF131C2E) : Colors.white;
  // Stitch design-system elevated surface (2026-12-17 reference).
  Color get surfaceElevated =>
      dark ? const Color(0xFF1A253B) : const Color(0xFFEDF0FF);
  Color get outline =>
      dark ? const Color(0xFF29313B) : const Color(0xFFDBE3F0);
  Color get text => dark ? const Color(0xFFE8EEF7) : const Color(0xFF0E1A2B);
  Color get muted => dark ? const Color(0xFF8CA3BF) : const Color(0xFF5B718C);
  Color get accent => const Color(0xFF2196F3);
  Color get cyan => const Color(0xFF22D3EE);
  Color get amber => const Color(0xFFF59E0B);
  Color get green => dark ? const Color(0xFF22C55E) : const Color(0xFF16A34A);
  Color get red => const Color(0xFFFF3344);
  Color get border =>
      dark ? Colors.white.withValues(alpha: 0.10) : const Color(0xFF0E1A2B).withValues(alpha: 0.10);
  Color get disc1 => dark ? const Color(0xFF1B2438) : const Color(0xFFF4F7FA);
  Color get discA1 => dark ? const Color(0xFF26334F) : Colors.white;
  Color get discA2 => dark ? const Color(0xFF4A5F8A) : const Color(0xFFD9E4F2);
  double get shadowA => dark ? 0.55 : 0.22;

  List<BoxShadow> cardShadow(Color glow) => [
        BoxShadow(
            color: Colors.black.withValues(alpha: shadowA * 0.65),
            blurRadius: 34,
            offset: const Offset(0, 16)),
        BoxShadow(
            color: glow.withValues(alpha: 0.30),
            blurRadius: 26,
            offset: const Offset(0, 8)),
      ];
}

class TipsTopApp extends StatefulWidget {
  const TipsTopApp({super.key});
  @override
  State<TipsTopApp> createState() => _TipsTopAppState();
}

class _TipsTopAppState extends State<TipsTopApp> {
  bool fa = true;
  bool dark = true;

  ThemeData _theme(bool isDark) {
    final t = _T(isDark);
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
      // Vazirmatn (OFL, bundled in assets/fonts) for Persian;
      // Rubik for Latin — declared here, but no valid local Rubik
      // file exists in the repo yet, so it falls back until bundled.
      fontFamily: fa ? 'Vazirmatn' : 'Rubik',
      fontFamilyFallback: const ['Vazirmatn', 'Rubik'],
    );
  }

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      debugShowCheckedModeBanner: false,
      themeMode: dark ? ThemeMode.dark : ThemeMode.light,
      theme: _theme(false),
      darkTheme: _theme(true),
      home: Directionality(
        textDirection: fa ? TextDirection.rtl : TextDirection.ltr,
        child: HomePage(
          fa: fa,
          dark: dark,
          onToggleLang: () => setState(() => fa = !fa),
          onToggleTheme: () => setState(() => dark = !dark),
        ),
      ),
    );
  }
}

/// Country catalog for the lock picker (search + suggested + all),
/// modelled on the UAC video Armin sent. Code is the ISO exit country
/// that must be proven through the engine's own path before "connected".
const _countries = <(String, String, String)>[
  ('US', 'ایالات متحده', 'United States'), ('DE', 'آلمان', 'Germany'),
  ('NL', 'هلند', 'Netherlands'), ('GB', 'بریتانیا', 'United Kingdom'),
  ('FR', 'فرانسه', 'France'), ('CH', 'سوئیس', 'Switzerland'),
  ('SE', 'سوئد', 'Sweden'), ('CA', 'کانادا', 'Canada'),
  ('AT', 'اتریش', 'Austria'), ('PL', 'لهستان', 'Poland'),
  ('FI', 'فنلاند', 'Finland'), ('RO', 'رومانی', 'Romania'),
  ('BG', 'بلغارستان', 'Bulgaria'), ('CZ', 'چک', 'Czechia'),
  ('ES', 'اسپانیا', 'Spain'), ('IT', 'ایتالیا', 'Italy'),
  ('UA', 'اوکراین', 'Ukraine'), ('SG', 'سنگاپور', 'Singapore'),
  ('JP', 'ژاپن', 'Japan'), ('AU', 'استرالیا', 'Australia'),
  ('TR', 'ترکیه', 'Turkey'), ('AE', 'امارات', 'UAE'),
  ('IR', 'ایران', 'Iran'), ('NO', 'نروژ', 'Norway'),
  ('DK', 'دانمارک', 'Denmark'), ('IE', 'ایرلند', 'Ireland'),
  ('BE', 'بلژیک', 'Belgium'), ('PT', 'پرتغال', 'Portugal'),
  ('HU', 'مجارستان', 'Hungary'), ('GR', 'یونان', 'Greece'),
  ('KR', 'کره جنوبی', 'South Korea'), ('IN', 'هند', 'India'),
  ('BR', 'برزیل', 'Brazil'), ('MX', 'مکزیک', 'Mexico'),
  ('ZA', 'آفریقای جنوبی', 'South Africa'), ('NZ', 'نیوزیلند', 'New Zealand'),
];
const _suggestedCountries = ['US', 'DE', 'NL', 'GB', 'FR', 'CH', 'SE', 'CA'];

const engines = [
  'Auto', 'TIP PoW', 'TIP Direct', 'Xray', 'Geph', 'Tor+WebTunnel',
  'TIP Panel', 'TIP SSH', 'Clean IP', 'GameDNS',
];

/// Short rail labels + icons + tint per engine (Auto always on top).
const _railMeta = <String, (String, IconData, Color)>{
  'Auto': ('Auto', Icons.radar, Color(0xFF2196F3)),
  'TIP PoW': ('PoW', Icons.shield_outlined, Color(0xFF4FC3F7)),
  'TIP Direct': ('Direct', Icons.bolt, Color(0xFF64B5F6)),
  'Xray': ('Xray', Icons.flash_on_outlined, Color(0xFF7EE4FF)),
  'Geph': ('Geph', Icons.public, Color(0xFF29B6F6)),
  'Tor+WebTunnel': ('Tor', Icons.language, Color(0xFF90CAF9)),
  'TIP Panel': ('Panel', Icons.list_alt, Color(0xFF1E88E5)),
  'TIP SSH': ('SSH', Icons.terminal, Color(0xFF42A5F5)),
  'Clean IP': ('Clean', Icons.cleaning_services_outlined, Color(0xFF26C6DA)),
  'GameDNS': ('DNS', Icons.sports_esports_outlined, Color(0xFF5C6BC0)),
};

class HomePage extends StatefulWidget {
  const HomePage(
      {super.key,
      required this.fa,
      required this.dark,
      required this.onToggleLang,
      required this.onToggleTheme});
  final bool fa;
  final bool dark;
  final VoidCallback onToggleLang;
  final VoidCallback onToggleTheme;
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

  void _log(String line) =>
      logLines.add('[${logTimestamp(DateTime.now())}] ${sanitizeLogLine(line)}');

  String get _logText => buildLogText(
        lines: logLines,
        generatedAt: DateTime.now(),
        platform: defaultTargetPlatform.name,
        engine: engine,
        lock: lock,
        status: status,
      );

  void _snack(String faText, String enText) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(t(faText, enText))));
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
          engine: engine,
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
  // fake steps. Panel/SSH likewise report "not configured" until filled.
  final NativeBridge bridge = NativeBridge();
  List<EngineAdapter> adapters = buildAdapters();
  final panelController = TextEditingController();
  final sshHostController = TextEditingController();
  final sshUserController = TextEditingController();

  void rebuildAdapters() {
    adapters = buildAdapters(
      bridge: bridge,
      panelUrl: panelController.text.trim().isEmpty
          ? null
          : panelController.text.trim(),
      sshHost: sshHostController.text.trim().isEmpty
          ? null
          : sshHostController.text.trim(),
      sshUsername: sshUserController.text.trim().isEmpty
          ? null
          : sshUserController.text.trim(),
    );
  }

  final SyncedConnectionMemory memory =
      SyncedConnectionMemory(InMemoryMemoryStore());

  String engine = 'Auto';
  bool updateBusy = false;
  double? updateProgress;
  String updateStatus = '';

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
      if (!auto) {
        updateStatus = t('در حال بررسی آپدیت از گوگل درایو…',
            'Checking for updates on Google Drive…');
      }
    });
    try {
      final info = await checkForUpdate();
      _log('update check (Drive${auto ? ', auto' : ''}): '
          'remote=${info.version} code=${info.code} '
          'installed=$currentVersionCode');
      if (!info.isNewer) {
        if (mounted && !auto) {
          setState(() => updateStatus = t(
              'برنامه به‌روز است ($currentVersion)',
              'App is up to date ($currentVersion)'));
        }
        return;
      }
      if (!mounted) return;
      final go = await showDialog<bool>(
        context: context,
        builder: (ctx) => AlertDialog(
          backgroundColor: tk.surface,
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
        if (mounted) {
          setState(() => updateStatus = t(
              'نسخه تازه ${info.version} آماده است؛ از تنظیمات آپدیت کن',
              'Version ${info.version} is ready; update from Settings'));
        }
        return;
      }
      setState(() => updateStatus = t(
          'نسخه تازه ${info.version} در حال دانلود از گوگل درایو…',
          'Downloading ${info.version} from Google Drive…'));
      final path = await downloadUpdate(info, onProgress: (v) {
        if (mounted) setState(() => updateProgress = v);
      });
      _log('update downloaded+verified sha256=${info.sha256}');
      final ok = await _logChannel
          .invokeMethod<bool>('installApk', {'path': path});
      if (mounted) {
        setState(() => updateStatus = ok == true
            ? t('نصب‌کننده باز شد', 'Installer opened')
            : t('بازکردن نصب‌کننده ممکن نشد', 'Could not open installer'));
      }
    } catch (e) {
      _log('update failed: $e');
      if (mounted && !auto) {
        setState(() => updateStatus =
            t('آپدیت ناموفق بود؛ جزئیات در لاگ', 'Update failed; see log'));
      }
    } finally {
      if (mounted) {
        setState(() {
          updateBusy = false;
          updateProgress = null;
        });
      }
    }
  }

  String? lock;
  bool busy = false;
  bool connected = false;
  String status = '';
  int tab = 0;
  int logFilter = 0; // 0 all, 1 errors, 2 warnings/skipped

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
  late final AnimationController _orbit = AnimationController(
      vsync: this, duration: const Duration(seconds: 7))
    ..repeat();
  late final AnimationController _breathe = AnimationController(
      vsync: this, duration: const Duration(seconds: 2))
    ..repeat(reverse: true);

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    // Restore real state from the native VPN service: the widget tree /
    // Activity may be recreated while the tunnel stays up.
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _syncNativeState();
      _autoCheckUpdate();
    });
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _syncNativeState();
  }

  static const _engineDisplay = {
    'tip_direct': 'TIP Direct',
    'tip_pow': 'TIP PoW',
    'xray': 'Xray',
    'geph': 'Geph',
    'tor_webtunnel': 'Tor+WebTunnel',
    'tip_panel': 'TIP Panel',
    'tip_ssh': 'TIP SSH',
    'clean_ip': 'Clean IP',
    'game_dns': 'GameDNS',
  };

  Future<void> _syncNativeState() async {
    if (busy) return;
    final s = await bridge.connectionStatus();
    if (!mounted || s == null || busy) return;
    final nativeConnected = s['connected'] == true;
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
    } else if (connected) {
      // Native truth wins (e.g. VPN revoked while away).
      _stopTicker();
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
    panelController.dispose();
    sshHostController.dispose();
    sshUserController.dispose();
    super.dispose();
  }

  String t(String faText, String enText) => widget.fa ? faText : enText;
  _T get tk => _T(widget.dark);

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
    _log('connect requested engine=$engine lock=${lock ?? 'none'}');
    rebuildAdapters();
    final consent = await bridge.requestVpnConsent();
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
        lock: lock, manualEngine: engine == 'Auto' ? null : engine);
    if (!mounted) return;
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
      } else {
        // Short summary on home; full reason stays in Activity/log.
        status = t('اتصال برقرار نشد؛ جزئیات در تب فعالیت',
            'Connection failed; details in Activity');
      }
    });
    if (result.connected) _startTicker();
  }

  Future<void> disconnect() async {
    setState(() => busy = true);
    // stop() is idempotent on every adapter; stopping all is safe.
    await Future.wait([for (final a in adapters) a.stop()]);
    if (!mounted) return;
    _stopTicker();
    _log('disconnected');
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
    if (busy) return;
    if (connected) {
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
      backgroundColor: tk.surface,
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
                tileColor: lock == c.$1
                    ? tk.accent.withValues(alpha: 0.12)
                    : null,
                leading: Text(_flag(c.$1),
                    style: const TextStyle(fontSize: 22)),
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
                      title: Text(t('خودکار (بدون قفل)', 'Automatic (no lock)'),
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
                                fontWeight: FontWeight.w700, color: tk.muted)),
                      ),
                      for (final c in _countries
                          .where((c) => _suggestedCountries.contains(c.$1)))
                        row(c),
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 6),
                        child: Text(t('همه کشورها', 'All countries'),
                            style: TextStyle(
                                fontWeight: FontWeight.w700, color: tk.muted)),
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
      'US': 'آمریکا', 'DE': 'آلمان', 'NL': 'هلند', 'GB': 'بریتانیا',
      'FR': 'فرانسه', 'IR': 'ایران', 'TR': 'ترکیه', 'AE': 'امارات',
      'FI': 'فنلاند', 'SE': 'سوئد', 'CA': 'کانادا', 'JP': 'ژاپن',
    };
    const enNames = {
      'US': 'United States', 'DE': 'Germany', 'NL': 'Netherlands',
      'GB': 'United Kingdom', 'FR': 'France', 'IR': 'Iran',
      'TR': 'Turkey', 'AE': 'UAE', 'FI': 'Finland', 'SE': 'Sweden',
      'CA': 'Canada', 'JP': 'Japan',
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
            gradient: RadialGradient(
              center: const Alignment(0, -0.25),
              radius: 1.15,
              colors: [
                tk.accent.withValues(alpha: 0.20 * v),
                tk.cyan.withValues(alpha: 0.07 * v),
                tk.bg,
              ],
              stops: const [0, 0.45, 0.75],
            ),
          ),
          child: Stack(children: [
            PositionedDirectional(
              top: -60,
              end: -40,
              child: _glow(220, tk.cyan.withValues(alpha: 0.16 * v)),
            ),
            PositionedDirectional(
              bottom: -70,
              start: -50,
              child: _glow(240, tk.green.withValues(alpha: 0.12 * v)),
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
    // Stitch reference: brand lockup centred, version at the start
    // edge, round language/theme buttons at the end edge. A Row with
    // fixed-width edges + fitted centre: never overlaps the wordmark
    // on narrow phones (3.0.4 device screenshot).
    return Row(
      children: [
        SizedBox(
          width: 56,
          child: Directionality(
            textDirection: TextDirection.ltr,
            child: Text('v$currentVersion',
                style: TextStyle(
                    fontFamily: 'monospace', fontSize: 11, color: tk.muted)),
          ),
        ),
        Expanded(
          child: FittedBox(
            fit: BoxFit.scaleDown,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    const CustomPaint(
                        size: Size(30, 21), painter: DoublePeakPainter()),
                    const SizedBox(width: 8),
                    Directionality(
                      textDirection: TextDirection.ltr,
                      child: RichText(
                        text: TextSpan(
                          style: TextStyle(
                              fontSize: 21,
                              fontWeight: FontWeight.w800,
                              letterSpacing: -0.3,
                              color: tk.text,
                              fontFamily: widget.fa ? 'Vazirmatn' : 'Rubik'),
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
                  ],
                ),
                const SizedBox(height: 2),
                Text('AUTO ENGINE',
                    style: TextStyle(
                        fontSize: 10,
                        color: tk.muted,
                        letterSpacing: 2.2,
                        fontWeight: FontWeight.w600)),
                const SizedBox(height: 5),
                _shimmerLine(),
              ],
            ),
          ),
        ),
        SizedBox(
          width: 92,
          child: Row(
            mainAxisAlignment: MainAxisAlignment.end,
            children: [
              _circleLabel(widget.fa ? 'EN' : 'فا', widget.onToggleLang),
              const SizedBox(width: 8),
              _iconButton(widget.dark ? Icons.light_mode : Icons.dark_mode,
                  widget.onToggleTheme),
            ],
          ),
        ),
      ],
    );
  }

  Widget _circleLabel(String label, VoidCallback onTap) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: onTap,
        customBorder: const CircleBorder(),
        child: Container(
          width: 42,
          height: 42,
          alignment: Alignment.center,
          decoration: BoxDecoration(
            shape: BoxShape.circle,
            gradient: LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: [tk.surfaceElevated, tk.surface]),
            border: Border.all(color: tk.outline),
            boxShadow: [
              BoxShadow(
                  color: tk.accent.withValues(alpha: 0.25),
                  blurRadius: 18,
                  offset: const Offset(0, 6)),
            ],
          ),
          child: Text(label,
              style: TextStyle(
                  fontSize: 13,
                  fontWeight: FontWeight.w800,
                  color: tk.accent)),
        ),
      ),
    );
  }

  Widget _shimmerLine() {
    return AnimatedBuilder(
      animation: _orbit,
      builder: (context, _) {
        final x = -1 + 2 * _orbit.value;
        return Container(
          width: 154,
          height: 2,
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(2),
            gradient: LinearGradient(
              begin: Alignment(x - 1, 0),
              end: Alignment(x + 1, 0),
              colors: [
                Colors.transparent,
                tk.accent,
                Colors.white,
                tk.cyan,
                Colors.transparent,
              ],
            ),
            boxShadow: [
              BoxShadow(color: tk.cyan.withValues(alpha: 0.8), blurRadius: 12)
            ],
          ),
        );
      },
    );
  }

  Widget _iconButton(IconData icon, VoidCallback onTap) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: onTap,
        customBorder: const CircleBorder(),
        child: Container(
          width: 42,
          height: 42,
          decoration: BoxDecoration(
            shape: BoxShape.circle,
            gradient: LinearGradient(
                begin: Alignment.topLeft,
                end: Alignment.bottomRight,
                colors: [tk.surface, tk.bg]),
            border: Border.all(color: tk.border),
            boxShadow: [
              BoxShadow(
                  color: tk.accent.withValues(alpha: 0.35),
                  blurRadius: 20,
                  offset: const Offset(0, 8)),
            ],
          ),
          child: Icon(icon, size: 20, color: tk.text),
        ),
      ),
    );
  }

  Widget _pillButton(String label, VoidCallback onTap, {Key? key}) {
    return Material(
      key: key,
      color: Colors.transparent,
      child: InkWell(
        onTap: onTap,
        borderRadius: BorderRadius.circular(999),
        child: Container(
          padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 9),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(999),
            gradient: LinearGradient(colors: [
              tk.accent,
              tk.accent.withValues(alpha: 0.7),
            ]),
            border: Border.all(color: tk.amber.withValues(alpha: 0.55)),
            boxShadow: [
              BoxShadow(
                  color: tk.accent.withValues(alpha: 0.45),
                  blurRadius: 22,
                  offset: const Offset(0, 8)),
            ],
          ),
          child: Text(label,
              style: const TextStyle(
                  color: Colors.white, fontWeight: FontWeight.w700)),
        ),
      ),
    );
  }

  // ---------------------------------------------------------- connect tab

  Widget _connectTab() {
    return LayoutBuilder(
      builder: (context, c) {
        final narrow = c.maxWidth < 400;
        final wide = c.maxWidth >= 760;
        return ListView(
          padding: const EdgeInsets.fromLTRB(16, 12, 16, 104),
          children: [
            Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (wide) _engineSidebar() else _engineRail(narrow: narrow),
                const SizedBox(width: 12),
                Expanded(child: _connectMain(narrow: narrow)),
              ],
            ),
          ],
        );
      },
    );
  }

  /// Stitch desktop reference: persistent engine sidebar panel with
  /// full engine names and icon wells (Windows / wide windows).
  Widget _engineSidebar() {
    return Container(
      width: 208,
      padding: const EdgeInsets.fromLTRB(10, 14, 10, 10),
      decoration: _cardDeco(tk.accent),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Row(children: [
            Container(
              width: 8,
              height: 8,
              decoration: BoxDecoration(
                  shape: BoxShape.circle, color: tk.accent),
            ),
            const SizedBox(width: 8),
            Text(t('موتور اتصال', 'Connection engine'),
                style: TextStyle(
                    fontSize: 12,
                    fontWeight: FontWeight.w700,
                    color: tk.muted)),
          ]),
          const SizedBox(height: 10),
          for (final name in engines) _sidebarItem(name),
        ],
      ),
    );
  }

  Widget _sidebarItem(String name) {
    final meta = _railMeta[name]!;
    final sel = engine == name;
    return Padding(
      padding: const EdgeInsets.only(bottom: 4),
      child: Material(
        color: Colors.transparent,
        child: InkWell(
          onTap: busy ? null : () => setState(() => engine = name),
          borderRadius: BorderRadius.circular(14),
          child: AnimatedContainer(
            duration: const Duration(milliseconds: 200),
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 9),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(14),
              gradient: sel
                  ? LinearGradient(colors: [
                      tk.accent.withValues(alpha: 0.32),
                      tk.cyan.withValues(alpha: 0.10),
                    ])
                  : null,
              border: Border.all(
                  color: sel
                      ? tk.accent.withValues(alpha: 0.55)
                      : Colors.transparent),
            ),
            child: Row(children: [
              Container(
                width: 30,
                height: 30,
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  color: meta.$3.withValues(alpha: sel ? 0.30 : 0.13),
                  border:
                      Border.all(color: meta.$3.withValues(alpha: 0.35)),
                ),
                child: Icon(meta.$2, size: 16, color: meta.$3),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Text(name,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(
                        fontSize: 13.5,
                        fontWeight: sel ? FontWeight.w800 : FontWeight.w600,
                        color: sel ? tk.text : tk.muted)),
              ),
              if (sel)
                Container(
                  width: 4,
                  height: 22,
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(999),
                    color: tk.accent,
                    boxShadow: [
                      BoxShadow(
                          color: tk.accent.withValues(alpha: 0.7),
                          blurRadius: 10)
                    ],
                  ),
                ),
            ]),
          ),
        ),
      ),
    );
  }

  Widget _engineRail({required bool narrow}) {
    final selIndex = engines.indexOf(engine);
    double top = 4;
    for (var i = 0; i < selIndex; i++) {
      top += 38 + 4;
    }
    // +2 for the 1px border top/bottom, else Column overflows by 2.0.
    final railH = 8 + 56 + (engines.length - 1) * (38 + 4) + 2;
    return Container(
      width: narrow ? 50 : 56,
      height: railH.toDouble(),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(999),
        gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [tk.surface, tk.bg]),
        border: Border.all(color: tk.border),
        boxShadow: [
          BoxShadow(
              color: Colors.black.withValues(alpha: tk.shadowA * 0.7),
              blurRadius: 34,
              offset: const Offset(0, 16)),
          BoxShadow(
              color: tk.accent.withValues(alpha: 0.28),
              blurRadius: 26,
              offset: const Offset(0, 6)),
        ],
      ),
      child: Stack(
        children: [
          AnimatedPositioned(
            duration: const Duration(milliseconds: 450),
            curve: Curves.easeOutBack,
            top: top,
            left: 4,
            right: 4,
            height: 56,
            child: Container(
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(999),
                gradient: LinearGradient(colors: [
                  tk.accent.withValues(alpha: 0.38),
                  tk.cyan.withValues(alpha: 0.14),
                ]),
                border: Border.all(color: tk.accent.withValues(alpha: 0.65)),
                boxShadow: [
                  BoxShadow(
                      color: tk.accent.withValues(alpha: 0.5),
                      blurRadius: 22,
                      offset: const Offset(0, 8)),
                ],
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.all(4),
            child: Column(
              children: [
                for (var i = 0; i < engines.length; i++) ...[
                  if (i > 0) const SizedBox(height: 4),
                  _railItem(engines[i]),
                ],
              ],
            ),
          ),
        ],
      ),
    );
  }

  Widget _railItem(String name) {
    final meta = _railMeta[name]!;
    final sel = engine == name;
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: busy ? null : () => setState(() => engine = name),
        borderRadius: BorderRadius.circular(999),
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 350),
          curve: Curves.easeOutCubic,
          height: sel ? 56 : 38,
          width: double.infinity,
          child: Column(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              Icon(meta.$2,
                  size: 21,
                  color: sel ? tk.text : meta.$3,
                  shadows: [
                    Shadow(
                        color: meta.$3.withValues(alpha: 0.8), blurRadius: 8)
                  ]),
              if (sel)
                FittedBox(
                  fit: BoxFit.scaleDown,
                  child: Text(meta.$1,
                      style: TextStyle(
                          fontSize: 9.5,
                          fontWeight: FontWeight.w700,
                          color: tk.text)),
                ),
            ],
          ),
        ),
      ),
    );
  }

  Color get _stateColor =>
      connected ? tk.green : (busy ? tk.amber : tk.accent);

  Widget _connectMain({required bool narrow}) {
    final avail = MediaQuery.of(context).size.width;
    final disc = (avail * 0.52).clamp(160.0, 216.0);
    return Column(
      children: [
        if (busy || steps.isNotEmpty) _liveStepsCard(),
        // Disc centred in the content column; cards below share the
        // exact same column width, so everything aligns on one grid.
        Center(child: _powerDisc(disc)),
        const SizedBox(height: 8),
        Text(
          connected
              ? t('VPN متصل است', 'VPN is connected')
              : busy
                  ? t('در حال اتصال…', 'Connecting…')
                  : t('وصل نیست', 'Not connected'),
          style: TextStyle(
            fontSize: 28,
            fontWeight: FontWeight.w600,
            color: _stateColor,
            shadows: [
              Shadow(color: _stateColor.withValues(alpha: 0.65), blurRadius: 22)
            ],
          ),
        ),
        const SizedBox(height: 2),
        Text(
          connected
              ? '${connectedEngine ?? engine} · $_elapsedText'
              : busy
                  ? t('اسکن تمیز و تست ترافیک واقعی در جریان است',
                      'Clean scan and real-traffic test in progress')
                  : t('برای وصل‌شدن، دکمه رو بزن', 'Tap the button to connect'),
          textAlign: TextAlign.center,
          style: TextStyle(fontSize: 12.5, color: tk.muted),
        ),
        const SizedBox(height: 6),
        Row(mainAxisSize: MainAxisSize.min, children: [
          Container(
            width: 7,
            height: 7,
            decoration:
                BoxDecoration(shape: BoxShape.circle, color: tk.accent),
          ),
          const SizedBox(width: 6),
          Flexible(
            child: Text(
              '${t('انتخاب‌شده', 'Selected')} ${connectedEngine ?? engine} · ${lock == null ? t('خودکار', 'Automatic') : _countryName(lock)}',
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: TextStyle(
                  fontSize: 12,
                  fontWeight: FontWeight.w700,
                  color: tk.accent),
            ),
          ),
        ]),
        if (status.isNotEmpty && !connected && !busy) ...[
          const SizedBox(height: 6),
          Text(status,
              textAlign: TextAlign.center,
              style: TextStyle(fontSize: 12, color: tk.red)),
        ],
        _wave(),
        _locationCard(),
        _trafficRow(),
        _tiles(),
      ],
    );
  }

  Widget _powerDisc(double size) {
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
              // Blue/gold particle halo while connecting (inspired by,
              // not copied from, Hiddify's connecting glow).
              if (busy || connected)
                CustomPaint(
                  size: Size(size * 1.18, size * 1.18),
                  painter: _HaloPainter(
                    _orbit.value,
                    busy ? tk.amber : tk.green,
                    tk.cyan,
                    busy ? 1.0 : 0.55,
                  ),
                ),
              for (final phase in [0.0, 0.5])
                _pulseRing(size, (_pulse.value + phase) % 1.0),
              CustomPaint(
                size: Size(size, size),
                painter: _OrbitPainter(_orbit.value, tk.cyan),
              ),
              Transform.scale(
                scale: 1 + 0.03 * _breathe.value,
                child: Material(
                  color: Colors.transparent,
                  child: InkWell(
                    onTap: busy ? null : _onDiscTap,
                    customBorder: const CircleBorder(),
                    child: Container(
                      width: size - 32,
                      height: size - 32,
                      decoration: BoxDecoration(
                        shape: BoxShape.circle,
                        gradient: RadialGradient(
                          center: const Alignment(-0.3, -0.45),
                          radius: 1.1,
                          colors: [tk.discA2, tk.discA1, tk.disc1],
                          stops: const [0, 0.62, 1],
                        ),
                        border: Border.all(
                            color: Colors.white.withValues(alpha: 0.4),
                            width: 1.5),
                        boxShadow: [
                          BoxShadow(
                              color: Colors.black
                                  .withValues(alpha: tk.shadowA * 0.85),
                              blurRadius: 56,
                              offset: const Offset(0, 30)),
                          BoxShadow(
                              color: _stateColor.withValues(alpha: 0.55),
                              blurRadius: 46),
                          BoxShadow(
                              color: tk.cyan.withValues(alpha: 0.35),
                              blurRadius: 34,
                              offset: const Offset(0, 14)),
                        ],
                      ),
                      child: ClipOval(
                        child: Stack(
                          alignment: Alignment.center,
                          children: [
                            // Scan sheen sweeping the disc.
                            Positioned(
                              top: -size * 0.4 + _pulse.value * size * 1.5,
                              left: -size * 0.3,
                              right: -size * 0.3,
                              height: size * 0.34,
                              child: Transform.rotate(
                                angle: 0.31,
                                child: DecoratedBox(
                                  decoration: BoxDecoration(
                                    gradient: LinearGradient(
                                      begin: Alignment.topCenter,
                                      end: Alignment.bottomCenter,
                                      colors: [
                                        Colors.transparent,
                                        tk.cyan.withValues(alpha: 0.35),
                                        Colors.transparent,
                                      ],
                                    ),
                                  ),
                                ),
                              ),
                            ),
                            Column(
                              mainAxisAlignment: MainAxisAlignment.center,
                              children: [
                                Icon(Icons.power_settings_new,
                                    size: 58,
                                    color: _stateColor,
                                    shadows: [
                                      Shadow(
                                          color: _stateColor.withValues(
                                              alpha: 0.95),
                                          blurRadius: 14)
                                    ]),
                                const SizedBox(height: 4),
                                Text(
                                  connected
                                      ? t('قطع اتصال', 'Disconnect')
                                      : busy
                                          ? t('در حال اتصال…', 'Connecting…')
                                          : t('اتصال', 'Connect'),
                                  style: TextStyle(
                                      fontSize: 18,
                                      fontWeight: FontWeight.w800,
                                      color: tk.text),
                                ),
                              ],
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

  Widget _wave() {
    return SizedBox(
      height: 32,
      child: AnimatedBuilder(
        animation: _orbit,
        builder: (context, _) => CustomPaint(
          size: const Size(double.infinity, 32),
          painter: _WavePainter(_orbit.value, tk.accent),
        ),
      ),
    );
  }

  BoxDecoration _cardDeco(Color glow, {double radius = 20}) =>
      BoxDecoration(
        borderRadius: BorderRadius.circular(radius),
        gradient: LinearGradient(
            begin: Alignment.topCenter,
            end: Alignment.bottomCenter,
            colors: [tk.surfaceElevated, tk.surface]),
        border: Border.all(color: tk.outline),
        boxShadow: tk.cardShadow(glow),
      );

  String _flag(String? code) {
    if (code == null || code.length != 2) return '';
    final up = code.toUpperCase();
    return String.fromCharCodes(
        up.codeUnits.map((c) => 0x1F1E6 + c - 0x41));
  }

  /// Stitch home: two side-by-side cards — «لوکیشن من» (real exit
  /// only) and «قفل کشور» (tap opens the full country list).
  Widget _locationCard() {
    return Padding(
      padding: const EdgeInsets.only(top: 10),
      // IntrinsicHeight bounds the row height: stretch inside the
      // scrolling column otherwise gets unbounded height and the
      // first frame fails (blank screen, 3.0.4 device report).
      child: IntrinsicHeight(
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Expanded(child: _myLocationCard()),
            const SizedBox(width: 10),
            Expanded(child: _countryLockCard()),
          ],
        ),
      ),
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
          borderRadius: BorderRadius.circular(20),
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
                      fontFamily: 'monospace',
                      fontSize: 12,
                      color: tk.accent),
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
                        color: tk.green.withValues(alpha: 0.6),
                        blurRadius: 14)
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
              child: CustomPaint(
                  painter: _SparkPainter(pingHistory, tk.green)),
            ),
          ],
        ],
      ),
    );
  }

  Widget _countryLockCard() {
    return _infoCardShell(
      key: const ValueKey('country-lock-card'),
      semanticsLabel:
          t('انتخاب کشور از کارت قفل کشور', 'Choose country from country lock card'),
      glow: tk.cyan,
      onTap: _pickCountry,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(children: [
            _iconWell(Icons.lock_outline, tk.cyan, flag: _flag(lock)),
            const SizedBox(width: 9),
            Expanded(
              child: Text(t('قفل کشور', 'Country lock'),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                      fontSize: 14,
                      fontWeight: FontWeight.w800,
                      color: tk.text)),
            ),
            Icon(Icons.expand_more, size: 18, color: tk.muted),
          ]),
          const SizedBox(height: 10),
          Text(
            lock == null
                ? t('خودکار (بدون قفل)', 'Automatic (no lock)')
                : _countryName(lock),
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(
                fontSize: 13,
                fontWeight: FontWeight.w600,
                color: tk.text),
          ),
          const SizedBox(height: 6),
          Text(
            t('برای انتخاب کشور بزن', 'Tap to choose country'),
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(fontSize: 11.5, color: tk.muted),
          ),
        ],
      ),
    );
  }

  Widget _trafficRow() {
    // No real traffic counters are wired yet — show «—», never a
    // fabricated speed. Wired counters will fill these in.
    return Row(
      children: [
        Expanded(child: _trafficCard(Icons.arrow_downward, tk.cyan,
            t('دریافت', 'Download'))),
        const SizedBox(width: 10),
        Expanded(child: _trafficCard(Icons.arrow_upward, tk.amber,
            t('ارسال', 'Upload'))),
      ],
    );
  }

  Widget _trafficCard(IconData icon, Color color, String label) {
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
              child: Text('—',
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

  Widget _tiles() {
    final tiles = <(IconData, String, VoidCallback)>[
      (Icons.public, t('کشور', 'Country'), _pickCountry),
      (Icons.terminal, t('گزارش زنده', 'Live log'), () => setState(() => tab = 1)),
      (Icons.list_alt, t('پنل/SSH', 'Panel/SSH'),
          () => setState(() => tab = 2)),
      (Icons.settings_outlined, t('تنظیمات سریع', 'Quick settings'),
          () => setState(() => tab = 2)),
    ];
    return Padding(
      padding: const EdgeInsets.only(top: 10),
      child: Row(
        children: [
          for (var i = 0; i < tiles.length; i++) ...[
            if (i > 0) const SizedBox(width: 10),
            Expanded(
              child: Material(
                color: Colors.transparent,
                child: InkWell(
                  key: i == 0 ? const ValueKey('country-tile') : null,
                  onTap: tiles[i].$3,
                  borderRadius: BorderRadius.circular(16),
                  child: Container(
                    padding:
                        const EdgeInsets.symmetric(vertical: 11, horizontal: 4),
                    decoration: _cardDeco(tk.accent, radius: 16),
                    child: Column(
                      children: [
                        Icon(tiles[i].$1,
                            size: 21,
                            color: tk.accent,
                            shadows: [
                              Shadow(
                                  color: tk.accent.withValues(alpha: 0.8),
                                  blurRadius: 7)
                            ]),
                        const SizedBox(height: 5),
                        Text(tiles[i].$2,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                                fontSize: 10.5,
                                fontWeight: FontWeight.w600,
                                color: tk.text)),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }


  String _phaseLabel(ConnectionStep step) {
    final tor = step.engine.contains('Tor');
    return switch (step.phase) {
      StepPhase.scan => tor
          ? t('پل‌های WebTunnel', 'WebTunnel bridges')
          : t('اسکن IP/کانفیگ تمیز', 'Clean IP/config scan'),
      StepPhase.start => tor
          ? t('انتقال و راه‌اندازی Tor', 'Tor transport/start')
          : t('شروع موتور', 'Engine start'),
      StepPhase.traffic => tor
          ? t('دایرکتوری و مدارها', 'Directory & circuits')
          : t('ترافیک واقعی', 'Real traffic'),
      StepPhase.exit => t('اثبات کشور خروجی', 'Exit-country proof'),
      StepPhase.tun => t('تونل TUN', 'TUN tunnel'),
      StepPhase.connected => t('متصل', 'Connected'),
    };
  }

  String _stateLabel(StepState state) => switch (state) {
        StepState.queued => t('در صف', 'Queued'),
        StepState.testing => t('در حال تست', 'Testing'),
        StepState.done => t('انجام شد', 'Done'),
        StepState.skipped => t('رد شد', 'Skipped'),
        StepState.rejected => t('ناموفق', 'Failed'),
      };

  /// Short clean detail for home; raw errors stay in Activity/log.
  String _cleanDetail(ConnectionStep step) {
    final d = step.detail.trim();
    if (d.isEmpty) return '';
    if (d.contains('EngineException') || d.contains('NOT_IMPLEMENTED')) {
      return t('جزئیات در تب فعالیت', 'Details in Activity');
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

  /// Compact live-steps strip at the TOP of home, like the original
  /// UAC video Armin sent: one small clean card, NOT a full page.
  /// Shows the real timer, the step happening right now, a thin
  /// progress line and the last finished facts (scan count, ping,
  /// exit). Full step list stays in Activity/log. Tapping the strip
  /// opens Activity. The power disc stays visible below it.
  Widget _liveStepsCard() {
    final latest = <String, ConnectionStep>{};
    for (final step in steps) {
      latest['${step.engine}|${step.phase.name}'] = step;
    }
    final shown = latest.values.toList();
    final testing = shown.where((e) => e.state == StepState.testing).toList();
    final doneCount = shown.where((e) => e.state == StepState.done).length;
    final current = testing.isNotEmpty
        ? testing.last
        : (shown.isEmpty ? null : shown.last);
    final facts = <String>[
      for (final e in shown)
        if (e.state == StepState.done && _cleanDetail(e).isNotEmpty)
          _cleanDetail(e),
    ];
    final headline = busy
        ? (current == null
            ? t('در حال آماده‌سازی…', 'Preparing…')
            : '${current.engine} · ${_phaseLabel(current)}')
        : connected
            ? t('اتصال برقرار شد', 'Connected')
            : t('قدم‌های اتصال', 'Connection steps');
    final sub = busy
        ? [
            if (current != null) _stateLabel(current.state),
            if (current != null && _cleanDetail(current).isNotEmpty)
              _cleanDetail(current),
            if (facts.isNotEmpty) facts.last,
          ].join(' · ')
        : facts.isEmpty
            ? ''
            : facts.last;
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: () => setState(() => tab = 1),
        borderRadius: BorderRadius.circular(16),
        child: Container(
          width: double.infinity,
          margin: const EdgeInsets.only(bottom: 8),
          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
          decoration: _cardDeco(busy ? tk.amber : tk.green, radius: 16),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(children: [
                Icon(busy ? Icons.hourglass_top : Icons.check_circle,
                    size: 16, color: busy ? tk.amber : tk.green),
                const SizedBox(width: 7),
                Expanded(
                  child: Text(headline,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                          fontSize: 13,
                          fontWeight: FontWeight.w800,
                          color: tk.text)),
                ),
                if (lastPingMs != null) ...[
                  Directionality(
                    textDirection: TextDirection.ltr,
                    child: Text('$lastPingMs ms',
                        style: TextStyle(
                            fontFamily: 'monospace',
                            fontSize: 12,
                            fontWeight: FontWeight.w700,
                            color: tk.green)),
                  ),
                  const SizedBox(width: 8),
                ],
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
              if (sub.isNotEmpty) ...[
                const SizedBox(height: 3),
                Text(sub,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(fontSize: 11.5, color: tk.muted)),
              ],
              const SizedBox(height: 6),
              ClipRRect(
                borderRadius: BorderRadius.circular(999),
                child: LinearProgressIndicator(
                  value: shown.isEmpty
                      ? null
                      : (doneCount / shown.length).clamp(0.05, 1.0),
                  minHeight: 4,
                  backgroundColor: tk.border,
                  color: busy ? tk.amber : tk.green,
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
      decoration: _cardDeco(tk.accent, radius: 18),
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
  Widget _sectionHeader(String title, String badge, Color badgeColor,
      String subtitle) {
    return Container(
      width: double.infinity,
      padding: const EdgeInsets.all(16),
      decoration: _cardDeco(badgeColor),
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
            _chip(badge, badgeColor),
          ]),
          const SizedBox(height: 4),
          Text(subtitle,
              style: TextStyle(fontSize: 12.5, color: tk.muted)),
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
      Wrap(spacing: 8, runSpacing: 8, children: [
        for (final (i, label) in [
          (0, '${t('همه', 'All')} (${logLines.length})'),
          (1, '${t('خطاها', 'Errors')} ($errors)'),
          (2, '${t('ردشده‌ها', 'Skipped')} ($warns)'),
        ])
          ChoiceChip(
            label: Text(label),
            selected: logFilter == i,
            onSelected: (_) => setState(() => logFilter = i),
          ),
      ]),
      const SizedBox(height: 12),
      Wrap(
        spacing: 8,
        runSpacing: 8,
        children: [
          FilledButton.icon(
            onPressed: hasLog ? _copyLog : null,
            icon: const Icon(Icons.copy, size: 18),
            label: Text(t('کپی همه', 'Copy all')),
          ),
          FilledButton.tonalIcon(
            onPressed: hasLog ? _shareLog : null,
            icon: const Icon(Icons.share_outlined, size: 18),
            label: Text(t('ذخیره فایل', 'Save file')),
          ),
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
        Container(
          width: double.infinity,
          padding: const EdgeInsets.all(14),
          decoration: _cardDeco(tk.cyan, radius: 18),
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
      padding: const EdgeInsets.only(bottom: 12),
      child: Row(children: [
        _iconWell(icon, tk.accent),
        const SizedBox(width: 10),
        Text(title,
            style: TextStyle(
                fontSize: 15,
                fontWeight: FontWeight.w800,
                color: tk.text)),
      ]),
    );
  }

  Widget _settingsTab() {
    return _page([
      _sectionHeader(
        t('تنظیمات برنامه', 'App settings'),
        lock == null
            ? t('حالت خودکار فعال', 'Auto mode on')
            : _countryName(lock),
        tk.accent,
        t('پیکربندی حالت خودکار، قفل کشور خروجی، زبان و پوسته ظاهری',
            'Auto mode, exit country lock, language and theme'),
      ),
      const SizedBox(height: 12),
      Container(
        padding: const EdgeInsets.all(16),
        decoration: _cardDeco(tk.accent),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _groupTitle(Icons.tune, t('زبان، ظاهر و هسته', 'Language, theme & core')),
            _settingRow(
              t('زبان رابط کاربری', 'UI language'),
              SegmentedButton<bool>(
                segments: const [
                  ButtonSegment(value: true, label: Text('فارسی')),
                  ButtonSegment(value: false, label: Text('English')),
                ],
                selected: {widget.fa},
                onSelectionChanged: (v) {
                  if (v.first != widget.fa) widget.onToggleLang();
                },
              ),
            ),
            const SizedBox(height: 12),
            _settingRow(
              t('پوسته ظاهری (Theme)', 'Theme'),
              SegmentedButton<bool>(
                segments: [
                  ButtonSegment(
                      value: true, label: Text(t('تیره', 'Dark'))),
                  ButtonSegment(
                      value: false, label: Text(t('روشن', 'Light'))),
                ],
                selected: {widget.dark},
                onSelectionChanged: (v) {
                  if (v.first != widget.dark) widget.onToggleTheme();
                },
              ),
            ),
            const SizedBox(height: 16),
            Text(t('قفل کشور', 'Country lock'),
                style: TextStyle(
                    fontWeight: FontWeight.w700, color: tk.text)),
            const SizedBox(height: 8),
            FilledButton.tonalIcon(
              onPressed: _pickCountry,
              icon: const Icon(Icons.public, size: 18),
              label: Text(lock == null
                  ? t('خودکار (بدون قفل)', 'Automatic (no lock)')
                  : _countryName(lock)),
            ),
          ],
        ),
      ),
      const SizedBox(height: 12),
      Container(
        padding: const EdgeInsets.all(16),
        decoration: _cardDeco(tk.green),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _groupTitle(Icons.system_update_alt,
                t('به‌روزرسانی', 'Update')),
            _settingRow(
              t('آپدیت برنامه (گوگل درایو)', 'App update (Google Drive)'),
              _pillButton(
                  updateBusy
                      ? t('در حال انجام…', 'Working…')
                      : t('بررسی آپدیت', 'Check update'),
                  updateBusy
                      ? () {}
                      : () {
                          // Manual check: always, no time limit.
                          _updateGate.claimManualCheck();
                          _checkUpdate();
                        },
                  key: const ValueKey('manual-update-check')),
            ),
            const SizedBox(height: 8),
            Text(
              updateStatus.isEmpty
                  ? t('نسخه فعلی: $currentVersion · بررسی خودکار هنگام بازشدن برنامه (فقط گوگل درایو)',
                      'Current version: $currentVersion · auto-check on open (Google Drive only)')
                  : updateStatus,
              key: const ValueKey('update-status'),
              style: TextStyle(fontSize: 12.5, color: tk.muted),
            ),
            if (updateProgress != null) ...[
              const SizedBox(height: 8),
              LinearProgressIndicator(
                  value: updateProgress, color: tk.green),
            ],
          ],
        ),
      ),
      const SizedBox(height: 12),
      Container(
        padding: const EdgeInsets.all(16),
        decoration: _cardDeco(tk.cyan),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _groupTitle(Icons.dns_outlined,
                t('حالت خودکار و شبکه', 'Auto mode & network')),
            Text('TIP Panel',
                style: TextStyle(
                    fontWeight: FontWeight.w700, color: tk.text)),
            const SizedBox(height: 8),
            _field(panelController,
                t('آدرس پنل خودت (TIP Panel)', 'Your panel address (TIP Panel)'),
                hint: 'https://…workers.dev'),
            const SizedBox(height: 16),
            Text('TIP SSH',
                style: TextStyle(
                    fontWeight: FontWeight.w700, color: tk.text)),
            const SizedBox(height: 8),
            LayoutBuilder(builder: (context, c) {
              final host = _field(sshHostController, t('هاست SSH', 'SSH host'));
              final user =
                  _field(sshUserController, t('کاربر SSH', 'SSH username'));
              if (c.maxWidth < 420) {
                return Column(children: [
                  host,
                  const SizedBox(height: 8),
                  user,
                ]);
              }
              return Row(children: [
                Expanded(child: host),
                const SizedBox(width: 8),
                Expanded(child: user),
              ]);
            }),
          ],
        ),
      ),
    ]);
  }

  Widget _settingRow(String label, Widget action) {
    return Row(
      children: [
        Expanded(
          child: Text(label,
              style:
                  TextStyle(fontWeight: FontWeight.w700, color: tk.text)),
        ),
        action,
      ],
    );
  }

  Widget _field(TextEditingController controller, String label,
      {String? hint}) {
    return TextField(
      controller: controller,
      style: TextStyle(color: tk.text),
      decoration: InputDecoration(
        labelText: label,
        labelStyle: TextStyle(color: tk.muted),
        hintText: hint,
        hintStyle: TextStyle(color: tk.muted),
        filled: true,
        fillColor: tk.surface,
        border: OutlineInputBorder(
          borderRadius: BorderRadius.circular(14),
          borderSide: BorderSide(color: tk.border),
        ),
        enabledBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(14),
          borderSide: BorderSide(color: tk.border),
        ),
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(14),
          borderSide: BorderSide(color: tk.accent),
        ),
      ),
    );
  }

  Widget _changelogTab() {
    final items = widget.fa
        ? const [
            'بررسی آپدیت خودکار هنگام هر بازشدن برنامه از گوگل درایو؛ محدودیت شش‌ساعته حذف شد تا نسخه تازه همان لحظه پیشنهاد شود.',
            'اصلاح بیلد ریلیز: نام‌های JNI (protectSocket و پل‌های Direct/hev) از R8 محافظت شدند تا شروع Direct رد نشود.',
            'کارت لوکیشن من, کارت قفل کشور و دکمه کشور هر سه مستقیم لیست کامل کشورها را باز می‌کنند.',
            'طراحی حرفه‌ای‌تر بر پایه مرجع Google Stitch: هدر مرکزی، سایدبار موتورها در نمای پهن، کارت‌های لوکیشن و قفل کشور و گزارش زنده با فیلتر.',
            'همه موتورها پشت قرارداد واحد: اسکن، شروع، ترافیک واقعی، اثبات کشور خروجی، TUN.',
            'کشور/IP/پینگ فقط از نتیجه واقعی اتصال؛ بدون داده ساختگی.',
            'تب فعالیت: کپی، ذخیره/اشتراک‌گذاری و پاک‌کردن لاگ واقعی اتصال.',
          ]
        : const [
            'Automatic update check on every app open from Google Drive; the 6-hour throttle is gone so a fresh build is offered immediately.',
            'Release fix: JNI names (protectSocket, Direct/hev bridges) are kept from R8 so Direct start no longer fails.',
            'My location card, country-lock card and Country button all open the full country list directly.',
            'More polished UI from the Google Stitch reference: centred header, engine sidebar on wide windows, location/country-lock cards, filtered live log.',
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
      Container(
        padding: const EdgeInsets.all(16),
        decoration: _cardDeco(tk.accent),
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
    final tabs = <(IconData, String)>[
      (Icons.shield_outlined, t('اتصال', 'Connect')),
      (Icons.list_alt, t('فعالیت', 'Activity')),
      (Icons.settings_outlined, t('تنظیمات', 'Settings')),
      (Icons.history, t('تغییرات', 'Changelog')),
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
              colors: [tk.surface, tk.bg]),
          border: Border.all(color: tk.border),
          boxShadow: [
            BoxShadow(
                color: Colors.black.withValues(alpha: tk.shadowA * 0.8),
                blurRadius: 44,
                offset: const Offset(0, 22)),
            BoxShadow(
                color: tk.accent.withValues(alpha: 0.35), blurRadius: 32),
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
                      gradient: LinearGradient(colors: [
                        tk.accent,
                        tk.cyan.withValues(alpha: 0.85),
                      ]),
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
                                    duration:
                                        const Duration(milliseconds: 300),
                                    child: Icon(tabs[i].$1,
                                        size: 21,
                                        color: tab == i
                                            ? Colors.white
                                            : tk.muted),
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
    final curved =
        CurvedAnimation(parent: _c, curve: Curves.easeOutCubic);
    return FadeTransition(
      opacity: curved,
      child: SlideTransition(
        position: Tween<Offset>(
                begin: const Offset(0, 0.35), end: Offset.zero)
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
                Icon(icon,
                    size: 18,
                    color: color,
                    shadows: [
                      Shadow(
                          color: color.withValues(alpha: 0.7), blurRadius: 10)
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
        final twinkle =
            0.35 + 0.65 * (0.5 + 0.5 * math.sin((frac * 9 - progress * 4) * 2 * math.pi));
        final color = (i % 3 == 0 ? warm : cool)
            .withValues(alpha: twinkle * strength);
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

/// Animated dotted wave (pure decoration, carries no data claim).
class _WavePainter extends CustomPainter {
  const _WavePainter(this.phase, this.color);
  final double phase;
  final Color color;

  @override
  void paint(Canvas canvas, Size size) {
    final paint = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 3
      ..strokeCap = StrokeCap.round
      ..color = color;
    final mid = size.height / 2;
    final amp = size.height * 0.34;
    final offset = phase * 32;
    for (double x = -32; x < size.width + 32; x += 8) {
      final px = x + offset % 8;
      final y = mid + math.sin((px / size.width) * math.pi * 6) * amp;
      canvas.drawCircle(Offset(px, y), 1.6, paint);
    }
  }

  @override
  bool shouldRepaint(_WavePainter old) =>
      old.phase != phase || old.color != color;
}

/// Sparkline of real measured pings only (drawn when ≥2 samples exist).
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
      final y = size.height -
          3 -
          ((points[i] - minV) / span) * (size.height - 6);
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
    final path = Path()
      ..moveTo(size.width * 0.09, size.height * 0.87)
      ..lineTo(size.width * 0.36, size.height * 0.20)
      ..lineTo(size.width * 0.52, size.height * 0.57)
      ..lineTo(size.width * 0.66, size.height * 0.30)
      ..lineTo(size.width * 0.91, size.height * 0.87)
      ..close();
    canvas.drawPath(
      path,
      Paint()
        ..color = const Color(0xFF22D3EE).withValues(alpha: 0.18)
        ..style = PaintingStyle.fill,
    );
    final stroke = Paint()
      ..style = PaintingStyle.stroke
      ..strokeWidth = 3
      ..strokeJoin = StrokeJoin.round
      ..shader = const LinearGradient(
        begin: Alignment.bottomCenter,
        end: Alignment.topCenter,
        colors: [Color(0xFF2196F3), Color(0xFFBFE9FF)],
      ).createShader(Offset.zero & size);
    canvas.drawPath(
      path,
      Paint()
        ..color = const Color(0xFF22D3EE).withValues(alpha: 0.55)
        ..style = PaintingStyle.stroke
        ..strokeWidth = 5
        ..strokeJoin = StrokeJoin.round
        ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 4),
    );
    canvas.drawPath(path, stroke);
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}
