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
//   masque_transport="h2", direct_h2_sni (scan winner, chess.com
//   first — same priority as Android), scan_mode,
//   direct_preferred_peer (scan winner, a preference — the removed
//   forced_peer must never come back), listen="127.0.0.1:<port>",
//   h2_fragmentation, api_camo, log_level.
// Start is only "ready" when the helper reported status=connected AND
// its SOCKS5 greeting answers; probe/prove then run a real HTTP
// request through THAT SOCKS (never another engine's).
//
// SHARED OUTER CORE: TIP PoW chains Psiphon over this same core
// (pow_engine.*). In Auto, Direct and PoW race in parallel, so the
// core is ownership-counted by engine id: AcquireOuter() starts the
// core or reuses the running one and records the claim BEFORE the
// core is up; ReleaseOuter() tears the core (and TUN) down only when
// the last owner leaves. A race loser's stop() therefore never kills
// the winner's core, and the second start never double-starts it.
// Same protocol as Android DirectEngine.acquire/release.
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
#include <set>
#include <string>
#include <thread>
#include <tuple>
#include <vector>

#include "engine_channel_handler.h"
#include "windows_tun.h"

namespace tipstopnetwork {

// Shared Windows plumbing for the helper-process engines (Direct and
// PoW): process spawn with pipes, loopback ports, SOCKS greeting,
// the visible clean IP+SNI scan and the trace fetch through an
// engine's OWN SOCKS. Implemented in direct_engine.cpp; `label` is
// the engine name used in honest error messages ("Direct", "PoW").
namespace detail {

std::string WideToUtf8(const std::wstring& wide);
std::wstring Utf8ToWide(const std::string& utf8);
// Directory of the runner executable (where helpers must live).
std::wstring ExeDir();
bool FileExists(const std::wstring& path);
std::string JsonEscape(const std::string& s);
std::string Trim(const std::string& s);
std::wstring QuoteArg(const std::wstring& arg);

// Minimal JSON field extractors for helper notice lines (flat
// objects; not a general parser). JsonIntField finds "key": <number>.
bool JsonStringField(const std::string& json, const std::string& key,
                     std::string* out);
bool JsonIntField(const std::string& json, const std::string& key,
                  int64_t* out);

struct SpawnedProcess {
  HANDLE process = nullptr;
  HANDLE stdin_write = nullptr;   // parent end; close = stop signal
  HANDLE stdout_read = nullptr;   // parent end; stdout+stderr merged
};

// Spawn `exe` with a stdin pipe and a merged stdout/stderr pipe,
// no console window. Throws EngineError(error_code) on failure.
SpawnedProcess SpawnWithPipes(const std::wstring& exe,
                              const std::wstring& command_line,
                              const char* error_code,
                              const std::string& what);

// %LOCALAPPDATA%\TipsTopNetwork\<subdir>, created if needed.
std::wstring LocalAppDataSubdir(const std::wstring& subdir,
                                const std::string& label);
void WriteFileAtomically(const std::wstring& path,
                         const std::string& content,
                         const std::string& label);

int FreeLoopbackPort();
// True when nothing listens on 127.0.0.1:port right now.
bool PortBindable(int port);
// SOCKS5 no-auth greeting must answer 05 00.
bool SocksGreetingOk(int port);

struct CleanScanResult {
  int checked = 0;
  int total = 0;
  // (peer "ip:443", pingMs, sni) fastest first.
  std::vector<std::tuple<std::string, int64_t, std::string>> accepted;
  std::string selected_peer;  // "ip:443" or empty
  std::string selected_sni;   // winner SNI (chess.com default)
};

// The visible clean scan, identical for Direct and PoW (and Android):
// 48 candidates over 162.159.198.0/24, TLS handshake per candidate
// with SNI priority chess.com -> chatgpt.com (second SNI only for
// candidates the first rejected, and only while fewer than 3 were
// accepted). Throws CANCELLED/TIMEOUT; accepted==0 is a result.
CleanScanResult ScanCleanPeers(int64_t timeout_ms,
                               const std::atomic<bool>& cancelled,
                               const std::string& label);
// EncodableMap shape Dart parses: checked/total/accepted/selected
// (+ selectedSni/acceptedPeers for the steps UI).
flutter::EncodableMap ScanResultMap(const CleanScanResult& scan);

struct TraceResult {
  int64_t ping_ms = 0;
  std::string ip;
  std::string country;  // loc= value; may be "T1" or empty
};

// Real HTTPS through the given engine's OWN SOCKS to
// https://one.one.one.one/cdn-cgi/trace (1.1.1.1:443, Schannel TLS,
// SNI + hostname verification). `fail_code` is TRAFFIC_FAILED for
// probeTraffic and EXIT_UNVERIFIABLE for proveExit; timeout/cancel
// keep their own codes. Ping is measured connect->full response.
TraceResult FetchTraceViaSocks(int socks_port, int64_t timeout_ms,
                               const std::atomic<bool>& cancelled,
                               const char* fail_code,
                               const std::string& label);

// WebTunnel bridge handshake probe (Tor scan): DNS + TCP + Schannel
// TLS (SNI=host, manual cred validation like the clean scan) + HTTP
// WebSocket upgrade to the exact bridge path. Returns measured ms
// when the bridge answers HTTP 101, else -1.
int64_t WebSocketUpgradeProbe(const std::string& host, int port,
                              const std::string& path,
                              int64_t timeout_ms);

}  // namespace detail

class DirectEngine : public NativeEngine {
 public:
  DirectEngine() = default;
  ~DirectEngine() override;
  DirectEngine(const DirectEngine&) = delete;
  DirectEngine& operator=(const DirectEngine&) = delete;

  std::string name() const override { return "tip_direct"; }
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

  // ---- shared outer core (TIP PoW chains over this) ----
  // Start the core or reuse the running one for `owner`; returns the
  // core's SOCKS port. The claim is recorded before the core is up
  // so a concurrent ReleaseOuter from the other engine can never
  // tear down a core that is still starting for this owner. On
  // failure the claim is dropped again. `sni` (scan winner) is used
  // only when this call actually starts the core.
  int AcquireOuter(const std::string& owner, const std::string* selected,
                   const std::string& sni, int64_t timeout_ms,
                   const std::atomic<bool>& cancelled);
  // Drop `owner`'s claim; core+TUN stop only when no owner remains.
  // Idempotent; safe for an owner that never acquired.
  void ReleaseOuter(const std::string& owner);
  bool OuterRunning();
  int OuterSocksPort();

 private:
  // Idempotent full cleanup: TUN helper first, then Direct helper
  // (close stdin -> wait -> TerminateProcess). Serialized by
  // stop_mutex_; safe after any failure, safe twice, safe while a
  // Start wait is in flight on another thread (cancel flag is set by
  // the handler before stop, and Start re-checks it).
  void StopInternal();
  void StopInternalLocked();  // stop_mutex_ already held
  void StopTunInternal();
  void ReaderLoop(HANDLE stdout_read);
  void TunReaderLoop(HANDLE stdout_read);
  void HandleEventLine(const std::string& line);
  void HandleTunLine(const std::string& line);
  bool HelperRunning();

  std::mutex mutex_;       // guards handles/port/selected_*/owners_
  std::mutex stop_mutex_;  // serializes StopInternal
  std::mutex start_mutex_; // serializes outer-core starts
  std::mutex log_mutex_;   // guards last_failure_/tun_response_
  std::set<std::string> owners_;  // engine ids claiming the core
  std::string selected_peer_;
  std::string selected_sni_ = "chess.com";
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
  WindowsTun tun_;
};

}  // namespace tipstopnetwork
