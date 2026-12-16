#pragma once
// TIP Direct vertical slice (Windows): REAL parallel peer scan over the
// 48-candidate 162.159.198.0/24 pool (Windows 2.8.5 design, no
// forced_peer), honest NOT_IMPLEMENTED for the not-yet-linked
// MASQUE/WARP core. Scan is TCP reachability to :443 here; the core
// plugs into Start/ProbeTraffic/ProveExit/StartTun (AGPLv3 lineage,
// NOTICE.md) and must bypass the TUN for its own sockets.
#include <string>
#include "engine_channel_handler.h"
namespace tipstopnetwork {
class DirectEngine : public NativeEngine {
 public:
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
  std::string selected_peer_;
  [[noreturn]] void CoreNotLinked(const char* phase) const;
};
}  // namespace tipstopnetwork
