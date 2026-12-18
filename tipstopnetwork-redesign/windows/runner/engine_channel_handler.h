#pragma once

// TipsTopNetwork redesign — Windows engine channel (skeleton).
//
// Same channel name and wire contract as Android:
//   MethodChannel 'tipstopnetwork/engine'
//   methods: scan / start / probeTraffic / proveExit / startTun / stop
// Full contract: docs/NATIVE-BRIDGE.md.
//
// Honesty rules (identical to Android):
//  - An engine core that is not wired yet fails every phase with
//    NOT_IMPLEMENTED + the real reason. Never fake scan/ping/exit/TUN.
//  - stop() is idempotent cleanup: stopping a never-started engine is a
//    truthful no-op success {stopped: true, wasRunning: false}.
//  - Timeout/cancel aborts the phase, cleans up, and surfaces
//    TIMEOUT / CANCELLED — never a late success.
//  - proveExit measures through THIS engine's own path only, never
//    through another engine's SOCKS (2026-12-16 Xray-SOCKS bug).
//
// WHERE THE CURRENT CORES PLUG IN:
//  - TIP Direct (MASQUE/WARP, AGPLv3, no "Aether" name in UI):
//    "tip_direct", wired via the external uac-direct.exe helper
//    process (direct_engine.*). Network-decided exit; visible scan
//    incl. the 198.x pre-scan; forced_peer must NOT come back
//    (Windows 2.8.5 rebuild, see docs).
//  - TIP PoW (Psiphon): "tip_pow" (pow_engine.*). The Direct/WARP
//    core is the shared outer layer, Psiphon (uac-psiphon.exe) the
//    inner hop over its SOCKS. In Auto both race; ownership counting
//    on the outer core keeps the loser's stop() from killing the
//    winner's core, and the second start reuses a running core.
//  - Tor+WebTunnel: "tor_webtunnel" (tor_engine.*; bridges deduped
//    by endpoint, last fingerprint wins; new circuit between
//    proveExit retries). Xray/TIP Panel/TIP SSH/subscriptions were
//    removed 2026-12-18 — config/user-server engines, TipClient only.
//  - Geph: "geph".
// Engine processes and the TUN live in helper processes (see
// tun_helper/) so a core crash cannot take the shell down and cleanup
// is a process-tree kill + route/DNS restore.

#include <atomic>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include <flutter/binary_messenger.h>
#include <flutter/encodable_value.h>
#include <flutter/method_channel.h>
#include <flutter/method_result.h>
#include <flutter/standard_method_codec.h>

namespace tipstopnetwork {

// Failure with a stable machine-readable code and the real reason.
struct EngineError {
  std::string code;
  std::string message;
};

// One native engine core behind the unified contract. Implementations
// throw EngineError on failure; stop() must be idempotent and release
// every resource (child processes, sockets, TUN, routes, temp files)
// even after a failed start, timeout or cancellation.
class NativeEngine {
 public:
  virtual ~NativeEngine() = default;
  virtual std::string name() const = 0;

  // Visible clean IP/config scan. accepted == 0 is a result, not error.
  virtual flutter::EncodableMap Scan(
      const std::string* lock, int64_t timeout_ms,
      const std::atomic<bool>& cancelled) = 0;
  // `lock` is the country lock (params.lock) or nullptr; engines that
  // can honour it natively (TIP PoW -> Psiphon EgressRegion) must, the
  // rest ignore it and proveExit judges the real exit.
  virtual void Start(const std::string* selected, const std::string* lock,
                     int64_t timeout_ms,
                     const std::atomic<bool>& cancelled) = 0;
  // Real request through THIS tunnel; returns measured ping in ms.
  virtual int64_t ProbeTraffic(int64_t timeout_ms,
                               const std::atomic<bool>& cancelled) = 0;
  // {ip, country} through this engine's own path only; country may be
  // null/"T1" (unverifiable) — the orchestrator rejects it under a lock.
  virtual flutter::EncodableMap ProveExit(
      int64_t timeout_ms, const std::atomic<bool>& cancelled) = 0;
  // Attach the TUN helper to this engine's route.
  virtual void StartTun(int64_t mtu, const std::vector<std::string>& dns,
                        int64_t timeout_ms,
                        const std::atomic<bool>& cancelled) = 0;
  // Idempotent cleanup; safe after any failure/cancel, safe twice.
  virtual void Stop() = 0;
};

// Live engine progress (Tor bootstrap %, bridge scan facts) pushed to
// Dart as `engineProgress` on the engine channel. Real facts only.
void ShutdownEngines();
void EmitEngineProgress(const std::string& engine,
                        const std::string& detail);
// Truthful live state for connectionStatus and the tray close path:
// an engine counts only after its start phase succeeded, and the TUN
// only after startTun succeeded. Never invent a connection.
bool AnyEngineRunning();
bool TunIsUp();

class EngineRegistry {
 public:
  // Registration point for real cores; register in main.cpp, e.g.
  //   EngineRegistry::Instance().Register(std::make_shared<DirectEngine>());
  // shared_ptr because TIP PoW holds the shared Direct outer core:
  // the core must outlive the PoW engine regardless of the registry
  // map's destruction order at process exit.
  void Register(std::shared_ptr<NativeEngine> engine);
  // UAC close lifecycle: stop every engine (TUN/helper/proxy restore
  // inside each engine Stop) before the Flutter window/messenger dies.
  void StopAll();
  NativeEngine* Get(const std::string& name);
  std::vector<std::string> RegisteredNames();
  static EngineRegistry& Instance();

 private:
  std::mutex mutex_;
  std::map<std::string, std::shared_ptr<NativeEngine>> engines_;
};

class EngineChannelHandler {
 public:
  explicit EngineChannelHandler(flutter::BinaryMessenger* messenger);
  ~EngineChannelHandler();

  EngineChannelHandler(const EngineChannelHandler&) = delete;
  EngineChannelHandler& operator=(const EngineChannelHandler&) = delete;

 private:
  void HandleMethodCall(
      const flutter::MethodCall<flutter::EncodableValue>& call,
      std::unique_ptr<flutter::MethodResult<flutter::EncodableValue>> result);

  std::unique_ptr<flutter::MethodChannel<flutter::EncodableValue>> channel_;
  std::mutex mutex_;
  // requestId -> cancel flag for in-flight phase calls.
  std::map<std::string, std::shared_ptr<std::atomic<bool>>> in_flight_;
};

}  // namespace tipstopnetwork
