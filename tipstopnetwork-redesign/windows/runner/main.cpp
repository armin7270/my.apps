// TipsTopNetwork redesign — Windows runner entry point (skeleton).
//
// Registers the SAME MethodChannel as Android ('tipstopnetwork/engine')
// so one Dart orchestrator drives both platforms. Engine cores and the
// TUN live in helper processes (windows/tun_helper/); this process is
// only the Flutter shell + channel dispatcher.
//
// Skeleton only: the real runner is produced by `flutter create
// --platforms=windows` (window class, DPI, plugin registrant) and this
// registration block is merged into it. NOT built/verified here — no
// Flutter/Windows SDK in this environment.

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <flutter/dart_project.h>
#include <flutter/flutter_view_controller.h>
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>

#include <memory>
#include <string>
#include <vector>

#include "clean_ip_engine.h"
#include "crash_selftest.h"
#include "direct_engine.h"
#include "pow_engine.h"
#include "tor_engine.h"
#include "geph_engine.h"
#include "engine_channel_handler.h"
#include "flutter_window.h"
#include "utils.h"

int APIENTRY wWinMain(_In_ HINSTANCE instance, _In_opt_ HINSTANCE prev,
                      _In_ wchar_t* command_line, _In_ int show_command) {
  tipstopnetwork::InstallCrashLogger();
  if (command_line != nullptr &&
      std::wstring(command_line).find(L"--engine-self-test") !=
          std::wstring::npos) {
    return tipstopnetwork::RunEngineSelfTest();
  }
  // Attach to console when present (e.g. 'flutter run') or create a new
  // one when running with a debugger.
  if (!::AttachConsole(ATTACH_PARENT_PROCESS) && ::IsDebuggerPresent()) {
    CreateAndAttachConsole();
  }

  // Initialize COM so that it is available for use in the library and/or
  // plugins.
  ::CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);

  flutter::DartProject project(L"data");

  std::vector<std::string> command_line_arguments =
      GetCommandLineArguments();

  project.set_dart_entrypoint_arguments(std::move(command_line_arguments));

  FlutterWindow window(project);
  Win32Window::Point origin(10, 10);
  Win32Window::Size size(1280, 720);
  if (!window.Create(L"TipFree", origin, size)) {
    return EXIT_FAILURE;
  }
  window.SetQuitOnClose(true);

  // ---- Engine bridge registration (the point of this skeleton) ----
  // Direct registered: real peer scan + external uac-direct.exe
  // helper process (START_FAILED with the expected path when the
  // binary is not packaged next to the runner).
  auto direct_engine = std::make_shared<tipstopnetwork::DirectEngine>();
  tipstopnetwork::EngineRegistry::Instance().Register(direct_engine);
  // TIP PoW chains Psiphon over the same shared outer core.
  tipstopnetwork::EngineRegistry::Instance().Register(
      std::make_unique<tipstopnetwork::PowEngine>(direct_engine));
  // Tor+WebTunnel: tor.exe + lyrebird.exe next to the runner (CI).
  tipstopnetwork::EngineRegistry::Instance().Register(
      std::make_unique<tipstopnetwork::TorEngine>());
  // Geph: geph5-client.exe next to the runner (CI, pinned upstream).
  tipstopnetwork::EngineRegistry::Instance().Register(
      std::make_unique<tipstopnetwork::GephEngine>());
  // Clean IP: clean-peer scan + shared Direct core, own ownership.
  tipstopnetwork::EngineRegistry::Instance().Register(
      std::make_unique<tipstopnetwork::CleanIpEngine>(direct_engine));
  // The handler must outlive the window; it is destroyed after the
  // message loop exits, and its destructor unregisters the channel.
  std::unique_ptr<tipstopnetwork::EngineChannelHandler> engine_handler;
  if (auto* controller = window.flutter_controller()) {
    engine_handler = std::make_unique<tipstopnetwork::EngineChannelHandler>(
        controller->engine()->messenger());
  }

  window.SetOnClose([]() { tipstopnetwork::ShutdownEngines(); });
  window.SetShouldHideToTray([]() {
    return tipstopnetwork::TunIsUp() ||
           tipstopnetwork::AnyEngineRunning();
  });

  ::MSG msg;
  while (::GetMessage(&msg, nullptr, 0, 0)) {
    ::TranslateMessage(&msg);
    ::DispatchMessage(&msg);
  }

  tipstopnetwork::ShutdownEngines();
  engine_handler.reset();
  ::CoUninitialize();
  return EXIT_SUCCESS;
}
