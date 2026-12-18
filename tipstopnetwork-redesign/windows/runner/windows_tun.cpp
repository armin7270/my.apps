#include "windows_tun.h"
#include <shellapi.h>
#include <chrono>
#include <fstream>
#include <sstream>
#include "direct_engine.h"
#pragma comment(lib, "shell32.lib")
namespace tipstopnetwork {
namespace {
std::string ReadFile(const std::wstring& p) {
  std::ifstream in(p, std::ios::binary);
  std::ostringstream ss; ss << in.rdbuf(); return ss.str();
}
}  // namespace
WindowsTun::~WindowsTun() { Stop(); }
bool WindowsTun::Running() {
  std::lock_guard<std::mutex> g(mutex_);
  return running_ && process_ != nullptr &&
         ::WaitForSingleObject(process_, 0) == WAIT_TIMEOUT;
}
void WindowsTun::Start(int socks_port, int64_t mtu, int64_t timeout_ms,
                       const std::atomic<bool>& cancelled) {
  if (Running()) return;
  Stop();
  std::wstring helper = detail::ExeDir() + L"\\tipstopnetwork_tun_helper.exe";
  std::wstring singbox = detail::ExeDir() + L"\\sing-box.exe";
  if (!detail::FileExists(helper) || !detail::FileExists(singbox)) {
    throw EngineError{"TUN_FAILED",
                      "Windows TUN helper/sing-box not packaged next to the app: " +
                          detail::WideToUtf8(helper)};
  }
  std::wstring dir = detail::LocalAppDataSubdir(L"tun", "TUN");
  std::wstring stamp = std::to_wstring(::GetCurrentProcessId()) + L"-" +
                       std::to_wstring(::GetTickCount64());
  status_file_ = dir + L"\\status-" + stamp + L".txt";
  stop_file_ = dir + L"\\stop-" + stamp + L".txt";
  ::DeleteFileW(status_file_.c_str());
  ::DeleteFileW(stop_file_.c_str());
  std::wstring split_file =
      detail::LocalAppDataSubdir(L"", "TUN") + L"\\split-processes.txt";
  std::wstring params =
      (kill_switch_ ? L"--killswitch " : L"--run ") +
      std::to_wstring(socks_port) + L" " +
      std::to_wstring(mtu > 0 ? mtu : 1400) + L" " +
      detail::QuoteArg(status_file_) + L" " +
      detail::QuoteArg(stop_file_) + L" " + detail::QuoteArg(split_file) +
      L" " + std::to_wstring(::GetCurrentProcessId());
  SHELLEXECUTEINFOW sei{};
  sei.cbSize = sizeof(sei);
  sei.fMask = SEE_MASK_NOCLOSEPROCESS;
  sei.lpVerb = L"runas";  // TUN/Wintun + routes need administrator (UAC strategy)
  sei.lpFile = helper.c_str();
  sei.lpParameters = params.c_str();
  sei.lpDirectory = detail::ExeDir().c_str();
  sei.nShow = SW_HIDE;
  if (!::ShellExecuteExW(&sei)) {
    DWORD err = ::GetLastError();
    throw EngineError{"PERMISSION_DENIED",
                      err == ERROR_CANCELLED
                          ? "Windows TUN needs administrator approval; the UAC prompt was declined"
                          : "could not start elevated TUN helper, error " +
                                std::to_string(err)};
  }
  {
    std::lock_guard<std::mutex> g(mutex_);
    process_ = sei.hProcess;
  }
  auto deadline = std::chrono::steady_clock::now() +
                  std::chrono::milliseconds(timeout_ms > 0 ? timeout_ms : 30000);
  for (;;) {
    if (cancelled.load()) { Stop(); throw EngineError{"CANCELLED", "TUN start cancelled"}; }
    std::string status = ReadFile(status_file_);
    if (status.rfind("ready", 0) == 0) {
      std::lock_guard<std::mutex> g(mutex_); running_ = true; return;
    }
    if (status.rfind("error", 0) == 0) {
      std::string msg = detail::Trim(status.substr(5));
      Stop();
      throw EngineError{"TUN_FAILED", msg.empty() ? "TUN helper failed" : msg};
    }
    if (sei.hProcess != nullptr &&
        ::WaitForSingleObject(sei.hProcess, 0) != WAIT_TIMEOUT) {
      Stop();
      throw EngineError{"TUN_FAILED", "TUN helper exited before the adapter was ready"};
    }
    if (std::chrono::steady_clock::now() >= deadline) {
      Stop();
      throw EngineError{"TIMEOUT", "Windows TUN adapter did not become ready in time"};
    }
    ::Sleep(200);
  }
}
WindowsTun& WindowsTun::KillSwitchTun() {
  static WindowsTun tun;
  return tun;
}
void WindowsTun::StartKillSwitch(int64_t timeout_ms) {
  kill_switch_ = true;
  std::atomic<bool> never{false};
  Start(1080, 1400, timeout_ms, never);
}
void WindowsTun::Stop() {
  HANDLE process = nullptr;
  std::wstring stop_file;
  {
    std::lock_guard<std::mutex> g(mutex_);
    process = process_; process_ = nullptr; running_ = false;
    stop_file = stop_file_;
  }
  if (process == nullptr) return;
  if (!stop_file.empty()) {
    std::ofstream out(stop_file, std::ios::binary); out << "stop";
  }
  if (::WaitForSingleObject(process, 8000) != WAIT_OBJECT_0) {
    ::TerminateProcess(process, 1);
    ::WaitForSingleObject(process, 3000);
  }
  ::CloseHandle(process);
}
}  // namespace tipstopnetwork
