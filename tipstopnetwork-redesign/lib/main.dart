// material.dart is deprecated since Flutter 3.47 in favour of
// package:material_ui, which needs a pubspec dependency first;
// until that lands, keep the SDK import (verified: swapping the
// import + adding material_ui ^1.14.0 analyzes clean).
// ignore: deprecated_member_use
import 'package:flutter/material.dart' hide StepState;

import 'core/adapters.dart';
import 'core/engine_contract.dart';
import 'core/memory_store.dart';
import 'core/native_bridge.dart';
import 'core/orchestrator.dart';

/// TipsTopNetwork redesign shell (vertical slice).
/// Android design language is the master for every platform: vibrant,
/// premium, Liquid Glass, FA/EN, dark/light. Logo law: pale ice-blue
/// double peak beside bold white TipsTopNetwork on dark blue — the single
/// logo for every app. (Asset wired in the full build; text lockup here.)
void main() => runApp(const TipsTopApp());

class TipsTopApp extends StatefulWidget {
  const TipsTopApp({super.key});
  @override
  State<TipsTopApp> createState() => _TipsTopAppState();
}

class _TipsTopAppState extends State<TipsTopApp> {
  bool fa = true;
  bool dark = true;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      debugShowCheckedModeBanner: false,
      themeMode: dark ? ThemeMode.dark : ThemeMode.light,
      theme: ThemeData(
        brightness: Brightness.light,
        scaffoldBackgroundColor: const Color(0xFFF6F8FB),
        colorScheme: const ColorScheme.light(
          surface: Colors.white,
          onSurface: Color(0xFF0E1A2B),
          primary: Color(0xFF2196F3),
        ),
        fontFamily: 'Vazirmatn',
      ),
      darkTheme: ThemeData(
        brightness: Brightness.dark,
        scaffoldBackgroundColor: const Color(0xFF0B1220),
        colorScheme: const ColorScheme.dark(
          surface: Color(0xFF131C2E),
          onSurface: Color(0xFFE8EEF7),
          primary: Color(0xFF2196F3),
        ),
        fontFamily: 'Vazirmatn',
      ),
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

const engines = [
  'Auto', 'TIP PoW', 'TIP Direct', 'Xray', 'Geph', 'Tor+WebTunnel',
  'TIP Panel', 'TIP SSH', 'Clean IP', 'GameDNS',
];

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

class _HomePageState extends State<HomePage> {
  final List<ConnectionStep> steps = [];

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
  String? lock;
  bool busy = false;
  bool connected = false;
  String status = '';

  String t(String faText, String enText) => widget.fa ? faText : enText;

  Future<void> connect() async {
    setState(() {
      busy = true;
      steps.clear();
      status = t('در حال اتصال…', 'Connecting…');
    });
    rebuildAdapters();
    final consent = await bridge.requestVpnConsent();
    if (!consent) {
      if (!mounted) return;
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
        if (mounted) setState(() => steps.add(s));
      },
    );
    final result = await orchestrator.connect(
        lock: lock, manualEngine: engine == 'Auto' ? null : engine);
    if (!mounted) return;
    setState(() {
      busy = false;
      connected = result.connected;
      status = result.connected
          ? t('متصل — ${result.exitCountry} ${result.exitIp}',
              'Connected — ${result.exitCountry} ${result.exitIp}')
          : t('رد شد: ${result.reason}', 'Rejected: ${result.reason}');
    });
  }

  Future<void> disconnect() async {
    setState(() => busy = true);
    // stop() is idempotent on every adapter; stopping all is safe.
    await Future.wait([for (final a in adapters) a.stop()]);
    if (!mounted) return;
    setState(() {
      busy = false;
      connected = false;
      status = t('قطع شد', 'Disconnected');
    });
  }

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        backgroundColor: const Color(0xFF0B1220),
        title: const Row(children: [
          CustomPaint(size: Size(34, 24), painter: DoublePeakPainter()),
          SizedBox(width: 8),
          Text('TipsTopNetwork',
              style: TextStyle(color: Colors.white, fontWeight: FontWeight.w800)),
        ]),
        actions: [
          TextButton(
              onPressed: widget.onToggleLang,
              child: Text(widget.fa ? 'EN' : 'فا',
                  style: const TextStyle(color: Colors.white))),
          IconButton(
              onPressed: widget.onToggleTheme,
              icon: Icon(widget.dark ? Icons.light_mode : Icons.dark_mode,
                  color: Colors.white)),
        ],
      ),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          Wrap(
            spacing: 8,
            children: [
              for (final e in engines)
                ChoiceChip(
                  label: Text(e),
                  selected: engine == e,
                  onSelected: (_) => setState(() => engine = e),
                ),
            ],
          ),
          const SizedBox(height: 12),
          Row(children: [
            Text(t('قفل کشور', 'Country lock')),
            const SizedBox(width: 12),
            DropdownButton<String?>(
              value: lock,
              items: [
                DropdownMenuItem(value: null, child: Text(t('بدون قفل', 'No lock'))),
                const DropdownMenuItem(value: 'US', child: Text('US')),
                const DropdownMenuItem(value: 'DE', child: Text('DE')),
                const DropdownMenuItem(value: 'NL', child: Text('NL')),
              ],
              onChanged: (v) => setState(() => lock = v),
            ),
          ]),
          const SizedBox(height: 12),
          TextField(
            controller: panelController,
            decoration: InputDecoration(
              labelText: t('آدرس پنل خودت (TIP Panel)', 'Your panel address (TIP Panel)'),
              hintText: 'https://…workers.dev',
              border: const OutlineInputBorder(),
            ),
          ),
          const SizedBox(height: 8),
          Row(children: [
            Expanded(
              child: TextField(
                controller: sshHostController,
                decoration: InputDecoration(
                  labelText: t('هاست SSH', 'SSH host'),
                  border: const OutlineInputBorder(),
                ),
              ),
            ),
            const SizedBox(width: 8),
            Expanded(
              child: TextField(
                controller: sshUserController,
                decoration: InputDecoration(
                  labelText: t('کاربر SSH', 'SSH username'),
                  border: const OutlineInputBorder(),
                ),
              ),
            ),
          ]),
          const SizedBox(height: 16),
          FilledButton(
            onPressed: busy ? null : (connected ? disconnect : connect),
            child: Text(busy
                ? t('در حال اتصال…', 'Connecting…')
                : connected
                    ? t('قطع اتصال', 'Disconnect')
                    : t('اتصال', 'Connect')),
          ),
          if (status.isNotEmpty) ...[
            const SizedBox(height: 12),
            Text(status, style: TextStyle(color: cs.onSurface)),
          ],
          const SizedBox(height: 16),
          // Live, real steps only — queued/testing/done/skipped/rejected
          // with the real reason and ping. No fake steps.
          for (final s in steps)
            ListTile(
              dense: true,
              leading: Icon(
                switch (s.state) {
                  StepState.done => Icons.check_circle,
                  StepState.rejected => Icons.cancel,
                  StepState.skipped => Icons.skip_next,
                  StepState.testing => Icons.hourglass_top,
                  StepState.queued => Icons.schedule,
                },
                color: switch (s.state) {
                  StepState.done => const Color(0xFF22C55E),
                  StepState.rejected => const Color(0xFFFF3344),
                  StepState.testing => const Color(0xFFF59E0B),
                  _ => cs.onSurface.withValues(alpha: 0.6),
                },
              ),
              title: Text('${s.engine} · ${s.phase.name}'),
              subtitle: Text(s.detail),
              trailing: s.pingMs == null ? null : Text('${s.pingMs} ms'),
            ),
        ],
      ),
    );
  }
}


/// Official logo mark: pale ice-blue double peak with soft glow beside
/// bold white TipsTopNetwork on dark blue — the single logo for every
/// app (vector painter, no raster asset needed in the shell).
class DoublePeakPainter extends CustomPainter {
  const DoublePeakPainter();

  @override
  void paint(Canvas canvas, Size size) {
    final glow = Paint()
      ..color = const Color(0xFF7FD4FF).withValues(alpha: 0.35)
      ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 4);
    final peak = Paint()..color = const Color(0xFFBFE9FF);
    final path = Path()
      ..moveTo(0, size.height)
      ..lineTo(size.width * 0.34, size.height * 0.18)
      ..lineTo(size.width * 0.52, size.height * 0.52)
      ..lineTo(size.width * 0.68, size.height * 0.30)
      ..lineTo(size.width, size.height)
      ..close();
    canvas.drawPath(path, glow);
    canvas.drawPath(path, peak);
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}
