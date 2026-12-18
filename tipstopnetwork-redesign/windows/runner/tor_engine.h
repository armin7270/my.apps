#pragma once

// Tor+WebTunnel (Windows): tor.exe + lyrebird.exe from the pinned Tor
// Expert Bundle, packaged NEXT TO the runner by CI together with
// geoip/geoip6 and tor-bridges-webtunnel.txt (see NOTICE.md; Tor is
// BSD-3-Clause). Same behaviour as Android TorEngine:
//   scan  — visible WebSocket-upgrade handshake probe of the bundled
//           bridges (deduped by endpoint, healthy bridge first);
//   start — batches of 8 bridges, fragment ClientHello-split proxy
//           for the PT with automatic no-fragment retry when the PT
//           refuses it, real bootstrap % from the notice log,
//           ExitNodes {lock} + StrictNodes under a country lock,
//           DomesticDirect/DomesticSocksSplit in front of the daemon;
//   probe/prove — real trace through Tor's OWN SOCKS only; proveExit
//           retries signal NEWNYM first; T1 never satisfies a lock
//           (orchestrator judges);
//   startTun — NOT_IMPLEMENTED honestly (no Wintun vendored), same as
//           Direct/PoW; no fake adapter or routes;
//   stop  — control SHUTDOWN, then process-tree kill, idempotent.
//
// Missing tor.exe/lyrebird.exe/geoip/bridges fails start honestly
// with START_FAILED naming the expected path.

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
#include "windows_tun.h"

namespace tipstopnetwork {

class TorEngine : public NativeEngine {
 public:
  TorEngine() = default;
  ~TorEngine() override;
  TorEngine(const TorEngine&) = delete;
  TorEngine& operator=(const TorEngine&) = delete;

  std::string name() const override { return "tor_webtunnel"; }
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

 private:
  struct Bridge {
    std::string line;
    std::string endpoint;
    std::string url;
    std::string host;
    int port = 443;
    std::string path = "/";
    std::string fingerprint;
  };

  std::vector<Bridge> LoadBridges();
  void StartBatch(const std::vector<Bridge>& batch, bool fragment,
                  int64_t deadline_ms,
                  const std::atomic<bool>& cancelled);
  void StopInternal();
  std::string ControlCommand(const std::string& command);
  void RememberHealthyBridge();

  std::mutex mutex_;       // guards process/ports/state
  std::mutex start_mutex_; // serializes Start
  std::string lock_;
  std::vector<Bridge> ranked_;
  std::vector<Bridge> used_batch_;
  bool running_ = false;
  int daemon_port_ = -1;
  int split_port_ = -1;
  int control_port_ = -1;
  std::string control_password_;
  int prove_attempts_ = 0;
  std::string last_ip_;
  std::string last_country_;
  bool have_trace_ = false;

  HANDLE process_ = nullptr;
  HANDLE stdin_write_ = nullptr;
  HANDLE stdout_read_ = nullptr;
  std::thread reader_;
  std::atomic<bool> reader_stop_{false};

  // Fragment + domestic-split proxy threads (tor_engine.cpp helpers).
  struct ProxyState;
  ProxyState* fragment_ = nullptr;
  ProxyState* split_ = nullptr;
  WindowsTun tun_;
};

}  // namespace tipstopnetwork
