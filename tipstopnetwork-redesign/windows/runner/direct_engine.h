#pragma once

// TIP Direct (Windows): real peer scan + real helper-process core.
//
// The MASQUE/WARP core itself is the external helper process
// `uac-direct.exe`, expected NEXT TO the runner executable (same
// contract as the current Windows app, winfork carrier.py):
//   uac-direct.exe --direct-contract
//       -> stdout "direct-config/1 <sha256 hex>", exit 0
//   uac-direct.exe --config <config.json> --control-stdin
//       -> JSON Lines events on stdout: {"type":"log","message":...}
//          and {"type":"status","status":"connected"}; closing stdin
//          is the stop signal. stderr is merged into the event pipe.
// Config JSON (written under %LOCALAPPDATA%\TipsTopNetwork\direct):
//   config_path, wireguard_config_path, protocol="masque",
//   masque_transport="h2", direct_h2_sni, scan_mode,
//   direct_preferred_peer (scan winner, a preference — the removed
//   forced_peer must never come back), listen="127.0.0.1:<port>",
//   h2_fragmentation, api_camo, log_level.
// Start is only "ready" when the helper reported status=connected AND
// its SOCKS5 greeting answers; probe/prove then run a real HTTP
// request through THAT SOCKS (never another engine's).
//
// If uac-direct.exe is absent, Start fails honestly with START_FAILED
// naming the expected path. The binary is not vendored in this repo;
// packaging must place it next to the runner with its license/source
// (see NOTICE.md). AGPLv3 lineage; no "Aether" name in UI.
//
// TUN: StartTun talks to the separate elevated helper
// `tipstopnetwork_tun_helper.exe` (windows/tun_helper/README.md).
// Wintun adapter + packet forwarding are NOT implemented/vendored in
// this repo yet, so StartTun fails with NOT_IMPLEMENTED and the exact
// blocker instead of creating a black-hole adapter/routes.

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <winsock2.h>
#include <windows.h>

#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "engine_channel_handler.h"

namespace tipstopnetwork {

class DirectEngine : public NativeEngine {
 public:
  DirectEngine() = default;
  ~DirectEngine() override;
  DirectEngine(const DirectEngine&) = delete;
  DirectEngine& operator=(const DirectEngine&) = delete;

  std::string name() const override { return "tip_direct"; }
  flutter::EncodableMap Scan(const std::string* lock, int64_t timeout_ms,
                             const std::atomic<bool>& cancelled) override;
  void Start(const std::string* selected, int64_t timeout_ms,
             const std::atomic<bool>& cancelled) override;
  int64_t ProbeTraffic(int64_t timeout_ms,
                       const std::atomic<bool>& cancelled) override;
  flutter::EncodableMap ProveExit(int64_t timeout_ms,
                                  const std::atomic<bool>& cancelled) override;
  void StartTun(int64_t mtu, const std::vector<std::string>& dns,
                int64_t timeout_ms,
                const std::atomic<bool>& cancelled) override;
  void Stop() override;

 private:
  // Idempotent full cleanup: TUN helper first, then Direct helper
  // (close stdin -> wait -> TerminateProcess). Serialized by
  // stop_mutex_; safe after any failure, safe twice, safe while a
  // Start wait is in flight on another thread (cancel flag is set by
  // the handler before stop, and Start re-checks it).
  void StopInternal();
  void StopTunInternal();
  void ReaderLoop(HANDLE stdout_read);
  void TunReaderLoop(HANDLE stdout_read);
  void HandleEventLine(const std::string& line);
  void HandleTunLine(const std::string& line);
  bool HelperRunning();

  std::mutex mutex_;       // guards handles/port/selected_peer_
  std::mutex stop_mutex_;  // serializes StopInternal
  std::mutex log_mutex_;   // guards last_failure_/tun_response_
  std::string selected_peer_;
  int socks_port_ = 0;

  HANDLE process_ = nullptr;
  HANDLE stdin_write_ = nullptr;
  HANDLE stdout_read_ = nullptr;
  std::thread reader_;
  std::atomic<bool> connected_{false};
  std::atomic<bool> helper_exited_{false};
  std::string last_failure_;  // last non-JSON / error line from helper

  HANDLE tun_process_ = nullptr;
  HANDLE tun_stdin_write_ = nullptr;
  HANDLE tun_stdout_read_ = nullptr;
  std::thread tun_reader_;
  std::atomic<bool> tun_running_{false};
  std::atomic<bool> tun_exited_{false};
  std::string tun_response_;  // response line for the pending request
  std::atomic<bool> tun_response_ready_{false};
};

}  // namespace tipstopnetwork
