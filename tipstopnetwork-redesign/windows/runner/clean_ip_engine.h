#pragma once

// Clean IP (Windows): visible clean Cloudflare peer scan, then the
// shared Direct/MASQUE core connects through the winning clean peer.
// Same honest contract as TIP Direct (real-traffic probe, exit proof
// through its own path, TUN via the elevated helper); ownership on
// the shared core is separate ("clean_ip") so Auto's loser-stop can
// never tear down a Clean IP winner, and vice versa.

#include <atomic>
#include <memory>
#include <string>
#include <vector>

#include "direct_engine.h"
#include "engine_channel_handler.h"

namespace tipstopnetwork {

class CleanIpEngine : public NativeEngine {
 public:
  explicit CleanIpEngine(std::shared_ptr<DirectEngine> core)
      : core_(std::move(core)) {}
  ~CleanIpEngine() override { Stop(); }
  CleanIpEngine(const CleanIpEngine&) = delete;
  CleanIpEngine& operator=(const CleanIpEngine&) = delete;

  std::string name() const override { return "clean_ip"; }
  flutter::EncodableMap Scan(const std::string* lock, int64_t timeout_ms,
                             const std::atomic<bool>& cancelled) override {
    return core_->Scan(lock, timeout_ms, cancelled);
  }
  void Start(const std::string* selected, const std::string* /*lock*/,
             int64_t timeout_ms,
             const std::atomic<bool>& cancelled) override {
    core_->AcquireOuter(name(), selected, "chess.com", timeout_ms,
                        cancelled);
  }
  int64_t ProbeTraffic(int64_t timeout_ms,
                       const std::atomic<bool>& cancelled) override {
    return core_->ProbeTraffic(timeout_ms, cancelled);
  }
  flutter::EncodableMap ProveExit(
      int64_t timeout_ms, const std::atomic<bool>& cancelled) override {
    return core_->ProveExit(timeout_ms, cancelled);
  }
  void StartTun(int64_t mtu, const std::vector<std::string>& dns,
                int64_t timeout_ms,
                const std::atomic<bool>& cancelled) override {
    core_->StartTun(mtu, dns, timeout_ms, cancelled);
  }
  void Stop() override { core_->ReleaseOuter(name()); }

 private:
  std::shared_ptr<DirectEngine> core_;
};

}  // namespace tipstopnetwork
