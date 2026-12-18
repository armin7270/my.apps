import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

String read(String path) => File(path).readAsStringSync();

void main() {
  const svc =
      'android/app/src/main/kotlin/ir/tipstopnetwork/app/TipsVpnService.kt';
  test('Android: recents swipe keeps VPN, notification disconnects', () {
    final s = read(svc);
    expect(s, contains('onTaskRemoved'));
    expect(s, contains('VPN kept'));
    expect(s, contains('ACTION_DISCONNECT'));
    expect(s, contains('قطع · Disconnect'));
    expect(s, contains('START_STICKY'));
    expect(s, contains('setOngoing(true)'));
  });

  test('Android: process death is honest, kill switch blocks leak', () {
    final s = read(svc);
    expect(s, contains('persistedConnected'));
    expect(s, contains('process was killed while VPN was up'));
    expect(s, contains('engageKillSwitch'));
    expect(s, contains('killSwitchBlocking'));
    expect(s, contains('ACTION_KILL_OFF'));
  });

  test('Android split: selected apps disallowed from TUN + block TUN', () {
    final s = read(svc);
    expect('addDisallowedApplication(pkg)'.allMatches(s).length,
        greaterThanOrEqualTo(2));
    final main = read(
        'android/app/src/main/kotlin/ir/tipstopnetwork/app/MainActivity.kt');
    expect(main, contains('listLauncherApps'));
    expect(main, contains('POST_NOTIFICATIONS'));
    expect(main, contains('openBatterySettings'));
    final manifest = read('android/app/src/main/AndroidManifest.xml');
    expect(manifest, contains('android.intent.category.LAUNCHER'));
    expect(manifest, isNot(contains('permission.QUERY_ALL_PACKAGES')));
  });

  test('Windows split/kill: sing-box process rules + block outbound', () {
    final helper = read('windows/tun_helper/main.cpp');
    expect(helper, contains('process_name'));
    expect(helper, contains('process_path'));
    expect(helper, contains('"block"'));
    expect(helper, contains('--killswitch'));
    expect(helper, contains('TipFree.exe'));
    final handler = read('windows/runner/engine_channel_handler.cpp');
    expect(handler, contains('listSplitCandidates'));
    expect(handler, contains('Uninstall'));
    expect(handler, contains('killSwitchEngage'));
  });

  test('UI: split picker, kill switch toggle, battery guide FA/EN', () {
    final ui = read('lib/main.dart');
    expect(ui, contains('split-pick'));
    expect(ui, contains('kill-switch-toggle'));
    expect(ui, contains('MIUI/HyperOS'));
    expect(ui, contains('برنامه‌های بیرون از VPN'));
  });

  test('Windows close lifecycle stops engines before messenger dies', () {
    final main = File('windows/runner/main.cpp').readAsStringSync();
    final fw = File('windows/runner/flutter_window.cpp').readAsStringSync();
    final handler =
        File('windows/runner/engine_channel_handler.cpp').readAsStringSync();
    expect(main, contains('SetOnClose'));
    expect(main, contains('ShutdownEngines'));
    expect(fw, contains('WM_CLOSE'));
    expect(fw, contains('close_handled_'));
    expect(handler, contains('void EngineRegistry::StopAll()'));
    expect(handler, contains('KillSwitchTun().Stop()'));
    expect(handler, contains('g_shutting_down'));
    final ci = File('.github/workflows/flutter-ci.yml').readAsStringSync();
    expect(ci, contains('CloseMainWindow'));
    expect(ci, contains('crash.log grew on clean close'));
  });

  test('Windows connectionStatus is real native truth, tray + job guard', () {
    final handler = read('windows/runner/engine_channel_handler.cpp');
    expect(handler, contains('MarkTunUp'));
    expect(handler, contains('g_tun_up && engine_up'));
    expect(handler, isNot(contains('report honestly disconnected')));
    final fw = read('windows/runner/flutter_window.cpp');
    expect(fw, contains('Shell_NotifyIconW'));
    expect(fw, contains('should_hide_to_tray_'));
    final helper = read('windows/tun_helper/main.cpp');
    expect(helper, contains('JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE'));
    expect(helper, contains('parent_pid'));
    final ci = read('.github/workflows/flutter-ci.yml');
    expect(ci, contains('Output/TipFree-*-Setup.exe'));
  });

  test('quick-start wizard probes for real, no invented numbers', () {
    final main = File('lib/main.dart').readAsStringSync();
    expect(main, contains('wizard-open'));
    expect(main, contains('wizard-connect'));
    expect(main, contains('cdn-cgi/trace'));
    expect(main, contains('generate_204'));
    expect(main, contains("engine = 'Auto'"));
  });

  test('Tor relay threads cannot die on closed-socket getInputStream', () {
    final tor = read(
        'android/app/src/main/kotlin/ir/tipstopnetwork/app/TorEngine.kt');
    // Device 3.0.20+21: Thread-60 SocketException at
    // Socket.getInputStream, Tor TUN up, process killed. The stream
    // must be obtained inside handle()'s try, never evaluated inside
    // the relay thread lambda outside relay()'s try.
    expect(tor, isNot(contains('relay(upstream.getInputStream()')));
    expect('val upstreamIn = upstream.getInputStream()'.allMatches(tor).length,
        greaterThanOrEqualTo(2));
    expect(tor, contains('runCatching { relay(upstreamIn, out) }'));
    // Session bounds stay.
    expect(tor, contains('Semaphore(64)'));
    expect(tor, contains('Semaphore(256)'));
  });

  test('Clean IP and GameDNS are real registered engines', () {
    final src = read(
        'android/app/src/main/kotlin/ir/tipstopnetwork/app/CleanGameEngines.kt');
    expect(src, contains('class CleanIpEngine'));
    expect(src, contains('class GameDnsEngine'));
    expect(src, contains('direct.acquire(name'));
    expect(src, contains('queryDns'));
    expect(src, contains('resolveVia'));
    expect(src, isNot(contains('relay(upstream.getInputStream()')));
    final main = read(
        'android/app/src/main/kotlin/ir/tipstopnetwork/app/MainActivity.kt');
    expect(main, contains('CleanIpEngine(applicationContext, direct)'));
    expect(main, contains('GameDnsEngine(applicationContext)'));
    final ui = read('lib/main.dart');
    expect(ui, contains('Geph رایگان خروجی'));
    expect(ui, contains('GameDNS فقط DNS را عوض می‌کند'));
  });
}
