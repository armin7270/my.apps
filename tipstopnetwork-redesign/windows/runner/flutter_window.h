#ifndef RUNNER_FLUTTER_WINDOW_H_
#define RUNNER_FLUTTER_WINDOW_H_

#include <flutter/dart_project.h>
#include <flutter/flutter_view_controller.h>

#include <memory>

#include <functional>

#include "win32_window.h"

// A window that does nothing but host a Flutter view.
class FlutterWindow : public Win32Window {
 public:
  // Creates a new FlutterWindow hosting a Flutter view running |project|.
  explicit FlutterWindow(const flutter::DartProject& project);
  virtual ~FlutterWindow();

  // TipsTopNetwork: engine channel registration needs the controller.
  flutter::FlutterViewController* flutter_controller() {
    return flutter_controller_.get();
  }
  // Invoked once on WM_CLOSE, BEFORE the Flutter controller/messenger
  // is destroyed: stop engines/TUN/helper and restore system proxy
  // (UAC close lifecycle). Root cause of the 3.0.19 close crash: the
  // window/messenger died while engines and the elevated TUN helper
  // were still running and worker completions posted into it.
  void SetOnClose(std::function<void()> on_close) {
    on_close_ = std::move(on_close);
  }
  // UAC tray lifecycle: while a tunnel/engine is up, the close button
  // hides to the system tray instead of killing the connection; the
  // tray menu offers Show and a real Quit (which runs on_close_).
  // When disconnected, close quits normally.
  void SetShouldHideToTray(std::function<bool()> should_hide) {
    should_hide_to_tray_ = std::move(should_hide);
  }

 protected:
  // Win32Window:
  bool OnCreate() override;
  void OnDestroy() override;
  LRESULT MessageHandler(HWND window, UINT const message, WPARAM const wparam,
                         LPARAM const lparam) noexcept override;

 private:
  // The project to run.
  flutter::DartProject project_;

  // The Flutter instance hosted by this window.
  std::unique_ptr<flutter::FlutterViewController> flutter_controller_;
  std::function<void()> on_close_;
  std::function<bool()> should_hide_to_tray_;
  bool close_handled_ = false;
  bool force_quit_ = false;
  bool tray_added_ = false;
  void AddTrayIcon(HWND window);
  void RemoveTrayIcon(HWND window);
  void RestoreFromTray(HWND window);
};

#endif  // RUNNER_FLUTTER_WINDOW_H_
