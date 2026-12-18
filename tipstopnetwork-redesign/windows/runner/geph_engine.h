#pragma once

// Geph (Windows): official geph5-client.exe built in CI from
// geph-official/geph5 at the pinned tag geph5-client-v0.5.5
// (commit cf2d90fbbd933b145c6fe1e426b4c908cdb9ca35, MPL-2.0 — see
// NOTICE.md), packaged next to the runner. Same behaviour as
// Android GephEngine:
//   scan  — free anonymous account auto-created on first use (the
//           network's proof-of-work registration RPC, progress in
//           the live steps, secret DPAPI-encrypted on disk, never
//           logged), then net_status exits listed visibly and
//           filtered to the account level; lightest allowed exit
//           selected; locked country with no allowed exit rejected
//           before start;
//   start — geph5-client with exit_constraint, own SOCKS5,
//           conn_info must report Connected;
//   probe/prove — real trace through Geph's OWN SOCKS only;
//   startTun — WindowsTun (elevated sing-box/Wintun helper) into
//           Geph's SOCKS, same as Tor/Direct;
//   stop  — control stop, then process kill, idempotent.
// Broker table/keys verbatim from upstream geph5-app
// default-config.yaml at that tag. Missing geph5-client.exe fails
// honestly with START_FAILED naming the expected path.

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
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "engine_channel_handler.h"
#include "windows_tun.h"

namespace tipstopnetwork {

class GephEngine : public NativeEngine {
 public:
  GephEngine() = default;
  ~GephEngine() override;
  GephEngine(const GephEngine&) = delete;
  GephEngine& operator=(const GephEngine&) = delete;

  std::string name() const override { return "geph"; }
  flutter::EncodableMap Scan(const std::string* lock, int64_t timeout_ms,
                             const std::atomic<bool>& cancelled) override;
  void Start(const std::string* selected, const std::string* lock,
             int64_t timeout_ms,
             const std::atomic<bool>& cancelled) override;
  int64_t ProbeTraffic(int64_t timeout_ms,
                       const std::atomic<bool>& cancelled) override;
  flutter::EncodableMap ProveExit(int64_t timeout_ms,
                                  const std::atomic<bool>& cancelled) override;
  void StartTun(int64_t mtu, const std::vector<std::string>& dns,
                int64_t timeout_ms,
                const std::atomic<bool>& cancelled) override;
  void Stop() override;

 public:
  struct ProcessState {
    HANDLE process = nullptr;
    HANDLE stdin_write = nullptr;
    HANDLE stdout_read = nullptr;
    std::thread reader;
    std::atomic<bool> reader_stop{false};
    int control_port = -1;
    std::wstring config_file;  // holds the secret; deleted once up
    std::mutex lines_mutex;
    std::vector<std::string> lines;
    std::string Tail();
  };

 private:
  // Launch geph5-client (dry-run query or tunnel). Throws EngineError.
  std::unique_ptr<ProcessState> Launch(const std::string& secret,
                                       const std::string& exit,
                                       bool dry_run, int socks_port,
                                       const std::string& tag);
  void StopProcess(ProcessState* state);
  void StopInternal();

  std::mutex mutex_;
  std::mutex start_mutex_;
  std::string lock_;
  std::string selected_exit_;  // "CC|City" or "CC"
  bool running_ = false;
  int socks_port_ = -1;
  std::unique_ptr<ProcessState> tunnel_;
  std::string last_ip_;
  std::string last_country_;
  bool have_trace_ = false;
  WindowsTun tun_;
};

}  // namespace tipstopnetwork
