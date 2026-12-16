#include "direct_engine.h"
#include <winsock2.h>
#include <ws2tcpip.h>
#include <algorithm>
#include <chrono>
#include <future>
#include <utility>
#include <vector>
#pragma comment(lib, "ws2_32.lib")
namespace tipstopnetwork {
namespace {
std::pair<std::string, int64_t> ProbePeer(const std::string& ip) {
  auto t0 = std::chrono::steady_clock::now();
  SOCKET s = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  if (s == INVALID_SOCKET) return {ip, -1};
  DWORD timeout = 2500;
  ::setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, reinterpret_cast<const char*>(&timeout), sizeof(timeout));
  sockaddr_in addr{};
  addr.sin_family = AF_INET;
  addr.sin_port = htons(443);
  ::inet_pton(AF_INET, ip.c_str(), &addr.sin_addr);
  int rc = ::connect(s, reinterpret_cast<sockaddr*>(&addr), sizeof(addr));
  ::closesocket(s);
  if (rc != 0) return {ip, -1};
  auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(
      std::chrono::steady_clock::now() - t0).count();
  return {ip, static_cast<int64_t>(ms)};
}
}  // namespace
flutter::EncodableMap DirectEngine::Scan(const std::string*, int64_t,
                                         const std::atomic<bool>& cancelled) {
  WSADATA wsa{};
  ::WSAStartup(MAKEWORD(2, 2), &wsa);
  std::vector<std::future<std::pair<std::string, int64_t>>> futures;
  for (int i = 0; i < 48; ++i) {
    std::string ip = "162.159.198." + std::to_string(2 + i * 5);
    futures.push_back(std::async(std::launch::async, ProbePeer, ip));
  }
  std::vector<std::pair<std::string, int64_t>> accepted;
  int checked = 0;
  for (auto& f : futures) {
    if (cancelled.load()) throw EngineError{"CANCELLED", "direct scan cancelled"};
    auto r = f.get();
    ++checked;
    if (r.second >= 0) accepted.push_back(r);
  }
  ::WSACleanup();
  std::sort(accepted.begin(), accepted.end(),
            [](const auto& a, const auto& b) { return a.second < b.second; });
  selected_peer_ = accepted.empty() ? "" : accepted.front().first + ":443";
  flutter::EncodableMap out;
  out[flutter::EncodableValue("checked")] = flutter::EncodableValue(checked);
  out[flutter::EncodableValue("total")] = flutter::EncodableValue(48);
  out[flutter::EncodableValue("accepted")] =
      flutter::EncodableValue(static_cast<int64_t>(accepted.size()));
  out[flutter::EncodableValue("selected")] =
      selected_peer_.empty() ? flutter::EncodableValue()
                            : flutter::EncodableValue(selected_peer_);
  return out;
}
[[noreturn]] void DirectEngine::CoreNotLinked(const char* phase) const {
  throw EngineError{"NOT_IMPLEMENTED",
      std::string("TIP Direct MASQUE/WARP core is not linked into the "
                  "redesign yet (phase=") + phase + "); scan is real, tunnel is not faked"};
}
void DirectEngine::Start(const std::string* selected, int64_t,
                         const std::atomic<bool>&) {
  if (selected) selected_peer_ = *selected;
  CoreNotLinked("start");
}
int64_t DirectEngine::ProbeTraffic(int64_t, const std::atomic<bool>&) {
  CoreNotLinked("probeTraffic");
}
flutter::EncodableMap DirectEngine::ProveExit(int64_t,
                                              const std::atomic<bool>&) {
  CoreNotLinked("proveExit");
}
void DirectEngine::StartTun(int64_t, const std::vector<std::string>&, int64_t,
                            const std::atomic<bool>&) {
  CoreNotLinked("startTun");
}
void DirectEngine::Stop() { selected_peer_.clear(); }
}  // namespace tipstopnetwork
