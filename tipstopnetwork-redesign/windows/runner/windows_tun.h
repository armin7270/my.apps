#pragma once
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
namespace tipstopnetwork {
// Windows whole-device tunnel, UAC SNI Spoofer strategy: elevated
// helper runs sing-box TUN (Wintun, auto_route, strict_route, DNS
// hijack) forwarding to the winning engine's local SOCKS. System
// proxy is suspended by the helper and restored on cleanup.
class WindowsTun {
 public:
  ~WindowsTun();
  void Start(int socks_port, int64_t mtu, int64_t timeout_ms,
             const std::atomic<bool>& cancelled);
  void Stop();
  bool Running();
  // Kill Switch blocking TUN (sing-box final=block, split processes
  // direct). Shared instance so disconnect paths can engage it.
  static WindowsTun& KillSwitchTun();
  void StartKillSwitch(int64_t timeout_ms);
  bool kill_switch_ = false;
 private:
  std::mutex mutex_;
  HANDLE process_ = nullptr;
  std::wstring status_file_;
  std::wstring stop_file_;
  bool running_ = false;
};
}  // namespace tipstopnetwork
