#include "flutter_window.h"

#include <optional>

#include <shellapi.h>

#include "flutter/generated_plugin_registrant.h"
#include "resource.h"

namespace {
constexpr UINT kTrayMessage = WM_APP + 0x55;
constexpr UINT kTrayShow = 1;
constexpr UINT kTrayQuit = 2;
}  // namespace

FlutterWindow::FlutterWindow(const flutter::DartProject& project)
    : project_(project) {}

FlutterWindow::~FlutterWindow() {}

bool FlutterWindow::OnCreate() {
  if (!Win32Window::OnCreate()) {
    return false;
  }

  RECT frame = GetClientArea();

  // The size here must match the window dimensions to avoid unnecessary surface
  // creation / destruction in the startup path.
  flutter_controller_ = std::make_unique<flutter::FlutterViewController>(
      frame.right - frame.left, frame.bottom - frame.top, project_);
  // Ensure that basic setup of the controller was successful.
  if (!flutter_controller_->engine() || !flutter_controller_->view()) {
    return false;
  }
  RegisterPlugins(flutter_controller_->engine());
  SetChildContent(flutter_controller_->view()->GetNativeWindow());

  flutter_controller_->engine()->SetNextFrameCallback([&]() {
    this->Show();
  });

  // Flutter can complete the first frame before the "show window" callback is
  // registered. The following call ensures a frame is pending to ensure the
  // window is shown. It is a no-op if the first frame hasn't completed yet.
  flutter_controller_->ForceRedraw();

  return true;
}

void FlutterWindow::AddTrayIcon(HWND window) {
  if (tray_added_) return;
  NOTIFYICONDATAW nid{};
  nid.cbSize = sizeof(nid);
  nid.hWnd = window;
  nid.uID = 1;
  nid.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
  nid.uCallbackMessage = kTrayMessage;
  nid.hIcon = ::LoadIconW(::GetModuleHandleW(nullptr),
                          MAKEINTRESOURCEW(IDI_APP_ICON));
  if (nid.hIcon == nullptr) {
    nid.hIcon = ::LoadIconW(nullptr, IDI_APPLICATION);
  }
  ::lstrcpynW(nid.szTip, L"TipFree", ARRAYSIZE(nid.szTip));
  tray_added_ = ::Shell_NotifyIconW(NIM_ADD, &nid) != FALSE;
}

void FlutterWindow::RemoveTrayIcon(HWND window) {
  if (!tray_added_) return;
  NOTIFYICONDATAW nid{};
  nid.cbSize = sizeof(nid);
  nid.hWnd = window;
  nid.uID = 1;
  ::Shell_NotifyIconW(NIM_DELETE, &nid);
  tray_added_ = false;
}

void FlutterWindow::RestoreFromTray(HWND window) {
  ::ShowWindow(window, SW_SHOW);
  ::SetForegroundWindow(window);
}

void FlutterWindow::OnDestroy() {
  RemoveTrayIcon(GetHandle());
  if (flutter_controller_) {
    flutter_controller_ = nullptr;
  }

  Win32Window::OnDestroy();
}

LRESULT
FlutterWindow::MessageHandler(HWND hwnd, UINT const message,
                              WPARAM const wparam,
                              LPARAM const lparam) noexcept {
  // Give Flutter, including plugins, an opportunity to handle window messages.
  if (flutter_controller_) {
    std::optional<LRESULT> result =
        flutter_controller_->HandleTopLevelWindowProc(hwnd, message, wparam,
                                                      lparam);
    if (result) {
      return *result;
    }
  }

  switch (message) {
    case kTrayMessage:
      if (lparam == WM_LBUTTONDBLCLK || lparam == WM_LBUTTONUP) {
        RestoreFromTray(hwnd);
        return 0;
      }
      if (lparam == WM_RBUTTONUP) {
        POINT pt{};
        ::GetCursorPos(&pt);
        HMENU menu = ::CreatePopupMenu();
        ::AppendMenuW(menu, MF_STRING, kTrayShow, L"Show TipFree");
        ::AppendMenuW(menu, MF_STRING, kTrayQuit, L"Quit");
        ::SetForegroundWindow(hwnd);
        UINT cmd = ::TrackPopupMenu(
            menu, TPM_RIGHTBUTTON | TPM_RETURNCMD, pt.x, pt.y, 0, hwnd,
            nullptr);
        ::DestroyMenu(menu);
        if (cmd == kTrayShow) {
          RestoreFromTray(hwnd);
        } else if (cmd == kTrayQuit) {
          force_quit_ = true;
          ::PostMessageW(hwnd, WM_CLOSE, 0, 0);
        }
        return 0;
      }
      break;
    case WM_CLOSE:
      if (!force_quit_ && should_hide_to_tray_ &&
          should_hide_to_tray_()) {
        // Connected: hide to tray, tunnel keeps running (UAC model).
        AddTrayIcon(hwnd);
        ::ShowWindow(hwnd, SW_HIDE);
        return 0;
      }
      if (!close_handled_) {
        close_handled_ = true;
        if (on_close_) {
          try { on_close_(); } catch (...) {}
        }
      }
      break;
    case WM_FONTCHANGE:
      if (flutter_controller_ && flutter_controller_->engine()) {
        flutter_controller_->engine()->ReloadSystemFonts();
      }
      break;
  }

  return Win32Window::MessageHandler(hwnd, message, wparam, lparam);
}
