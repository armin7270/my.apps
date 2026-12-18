#pragma once

// TIP PoW (Windows): Direct/WARP outer layer + Psiphon inner hop.
//
// Shape (same as Android / winfork pow):
//   scan  — the shared visible clean IP+SNI scan (48 candidates,
//           chess.com -> chatgpt.com), identical to Direct's; the
//           winner is the outer core's preferred peer + H2 SNI.
//   start — first the shared Direct outer core (AcquireOuter on
//           DirectEngine; reused when Auto's Direct leg already
//           raised it), then the Psiphon helper `uac-psiphon.exe`
//           NEXT TO the runner with `server_entries.txt` next to the
//           runner:
//             uac-psiphon.exe -config <config.json>
//                             -serverList <server_entries.txt>
//           stdout notice lines: `PSIPHON <json>` with
//           noticeType/data (Tunnels, ActiveTunnel,
//           ListeningSocksProxyPort, ConnectedServerRegion,
//           Diagnostic, ...). Config (under
//           %LOCALAPPDATA%\TipsTopNetwork\pow) carries
//           UpstreamProxyURL=socks5://127.0.0.1:<directPort>,
//           EgressRegion=<country lock or ""> and a free
//           LocalSocksProxyPort; keys mirror
//           PowPsiphonProtocols.buildConfig (chained/WARP mode).
//           Strategy ladder: F light (TLS-OSSH/OSSH/SSH/
//           SHADOWSOCKS-OSSH, 20s) then A fronted meek (40s),
//           bounded by the phase timeoutMs overall.
//   probe/prove — real trace request through the PSIPHON SOCKS only
//           (never the outer Direct SOCKS); unknown/T1 country is
//           returned as-is for the orchestrator to judge.
//   startTun — Windows TUN forwarding is NOT_IMPLEMENTED (no Wintun
//           vendored), same honest error as Direct; no fake adapter.
//   stop  — kill Psiphon, release the outer-core claim. The core
//           itself stops only when its last owner leaves, so an
//           Auto race loser's stop never kills the winner.
//
// Missing uac-psiphon.exe / server_entries.txt fails start honestly
// with START_FAILED naming the expected path; neither is vendored
// in this repo, packaging must place both next to the runner with
// their license/source (see NOTICE.md).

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

#include "direct_engine.h"
#include "engine_channel_handler.h"
#include "windows_tun.h"

namespace tipstopnetwork {

class PowEngine : public NativeEngine {
 public:
  // `outer` is the shared Direct core (also registered as
  // tip_direct); shared_ptr so it outlives this engine at exit.
  explicit PowEngine(std::shared_ptr<DirectEngine> outer);
  ~PowEngine() override;
  PowEngine(const PowEngine&) = delete;
  PowEngine& operator=(const PowEngine&) = delete;

  std::string name() const override { return "tip_pow"; }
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
  // Idempotent: Psiphon first, then release the outer claim.
  void StopInternal();
  void StopPsiphonInternal();        // takes stop_mutex_
  void StopPsiphonLocked();          // stop_mutex_ already held
  void ReaderLoop(HANDLE stdout_read);
  void HandleNoticeLine(const std::string& line);
  bool PsiphonRunning();
  int SocksPort();  // listening port if reported, else configured

  std::shared_ptr<DirectEngine> outer_;

  std::mutex mutex_;       // guards handles/ports/lock_/claims
  std::mutex stop_mutex_;  // serializes StopInternal
  std::mutex start_mutex_; // serializes Start
  std::mutex log_mutex_;   // guards last_diagnostic_/last_failure_
  std::string selected_peer_;
  std::string selected_sni_ = "chess.com";
  std::string lock_;         // remembered from scan ("" = no lock)
  std::string active_lock_;  // lock the running Psiphon started with
  bool outer_claimed_ = false;
  int psiphon_port_ = 0;     // configured LocalSocksProxyPort
  int listening_port_ = 0;   // ListeningSocksProxyPort notice

  HANDLE process_ = nullptr;
  HANDLE stdin_write_ = nullptr;
  HANDLE stdout_read_ = nullptr;
  std::thread reader_;
  std::atomic<bool> connected_{false};
  std::atomic<bool> helper_exited_{false};
  std::string server_region_;    // ConnectedServerRegion notice
  std::string last_diagnostic_;  // last Diagnostic/ActiveTunnel notice
  std::string last_failure_;     // last non-notice stdout/stderr line
  WindowsTun tun_;
};

}  // namespace tipstopnetwork
