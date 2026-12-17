// TIP PoW (Windows): Direct/WARP outer + Psiphon inner. See pow_engine.h.

#include "pow_engine.h"

#include <algorithm>
#include <chrono>
#include <utility>

namespace tipstopnetwork {
namespace {

using flutter::EncodableMap;
using flutter::EncodableValue;

constexpr int64_t kOuterBudgetMs = 45000;

struct Strategy {
  const char* label;
  int64_t timeout_ms;
  std::vector<std::string> protocols;
  int worker_pool;
  int candidate_count;
};

// Behind-WARP ladder from the current app: light direct protocols
// first, fronted meek (TCP only, SOCKS-chainable) as fallback.
const std::vector<Strategy>& Strategies() {
  static const std::vector<Strategy> strategies = {
      {"direct through WARP", 25000,
       {"TLS-OSSH", "OSSH", "SSH", "SHADOWSOCKS-OSSH"}, 6, 16},
      {"domain-fronted (CDN)", 45000,
       {"FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH"}, 12, 24},
  };
  return strategies;
}

std::string JsonArray(const std::vector<std::string>& items) {
  std::string out = "[";
  for (size_t i = 0; i < items.size(); ++i) {
    if (i != 0) out += ",";
    out += "\"" + detail::JsonEscape(items[i]) + "\"";
  }
  return out + "]";
}

// Same config keys as PowPsiphonProtocols.buildConfig (chained leg).
std::string BuildConfig(const Strategy& strategy, int outer_port,
                        int socks_port, const std::string& data_dir,
                        const std::string& lock) {
  using detail::JsonEscape;
  std::string c = "{";
  c += "\"PropagationChannelId\":\"FFFFFFFFFFFFFFFF\",";
  c += "\"SponsorId\":\"1111111111111111\",";
  c += "\"EgressRegion\":\"" + JsonEscape(lock) + "\",";
  c += "\"EstablishTunnelTimeoutSeconds\":" +
       std::to_string(strategy.timeout_ms / 1000) + ",";
  c += "\"DataDirectory\":\"" + JsonEscape(data_dir) + "\",";
  c += "\"ClientVersion\":\"1\",\"TunnelProtocol\":\"\",";
  c += "\"RemoteServerListURL\":\"\",";
  c += "\"LocalSocksProxyPort\":" + std::to_string(socks_port) + ",";
  c += "\"RemoteServerListSignaturePublicKey\":\"" +
       std::string(
           "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/"
           "xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/"
           "y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/"
           "lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/"
           "qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/"
           "wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/"
           "6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM=") +
       "\",";
  c += "\"ServerEntrySignaturePublicKey\":"
       "\"sHuUVTWaRyh5pZwy4UguSgkwmBe0EHtJJkoF5WrxmvA=\",";
  c += "\"ExchangeObfuscationKey\":"
       "\"DpXzloJk1Hw6aSzmKKky0xcahsEHubch81Mi6K0XMlU=\",";
  c += "\"EmitBytesTransferred\":true,\"DeviceRegion\":\"IR\",";
  c += "\"ConnectionWorkerPoolSize\":" + std::to_string(strategy.worker_pool) +
       ",";
  c += "\"EmitDiagnosticNotices\":true,";
  c += "\"DNSResolverPreferredAlternateServers\":"
       "[\"208.67.222.222:5353\",\"9.9.9.9:9953\",\"208.67.220.220:5353\"],";
  c += "\"DNSResolverPreferAlternateServerProbability\":1.0,";
  c += "\"DNSResolverAttemptsPerPreferredServer\":2,";
  c += "\"UpstreamProxyURL\":\"socks5://127.0.0.1:" +
       std::to_string(outer_port) + "\",";
  c += "\"InproxyEnabled\":false,\"InproxyAllowClient\":false,";
  c += "\"EstablishTunnelServerAffinityGracePeriodMilliseconds\":1500,";
  c += "\"LimitTunnelProtocols\":" + JsonArray(strategy.protocols) + ",";
  c += "\"InitialLimitTunnelProtocols\":" + JsonArray(strategy.protocols) +
       ",";
  c += "\"InitialLimitTunnelProtocolsCandidateCount\":" +
       std::to_string(strategy.candidate_count);
  c += "}";
  return c;
}

int64_t NowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             std::chrono::steady_clock::now().time_since_epoch())
      .count();
}

}  // namespace

PowEngine::PowEngine(std::shared_ptr<DirectEngine> outer)
    : outer_(std::move(outer)) {}

PowEngine::~PowEngine() { StopInternal(); }

EncodableMap PowEngine::Scan(const std::string* lock, int64_t timeout_ms,
                             const std::atomic<bool>& cancelled) {
  {
    std::lock_guard<std::mutex> guard(mutex_);
    lock_ = lock != nullptr ? *lock : "";
  }
  auto scan = detail::ScanCleanPeers(timeout_ms, cancelled, "PoW");
  {
    std::lock_guard<std::mutex> guard(mutex_);
    selected_peer_ = scan.selected_peer;
    selected_sni_ = scan.selected_sni;
  }
  auto map = detail::ScanResultMap(scan);
  map[EncodableValue("engine")] = EncodableValue(name());
  return map;
}

void PowEngine::Start(const std::string* selected, const std::string* lock,
                      int64_t timeout_ms,
                      const std::atomic<bool>& cancelled) {
  std::lock_guard<std::mutex> start_guard(start_mutex_);
  std::string use_lock;
  std::string sni;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    if (lock != nullptr) lock_ = *lock;
    use_lock = lock_;
    sni = selected_sni_;
    if (selected != nullptr && !selected->empty()) selected_peer_ = *selected;
  }
  if (PsiphonRunning() && connected_.load() &&
      detail::SocksGreetingOk(SocksPort())) {
    std::lock_guard<std::mutex> guard(mutex_);
    if (active_lock_ == use_lock) return;  // already up for this lock
  }
  StopPsiphonInternal();

  const int64_t deadline = NowMs() + timeout_ms;
  auto remaining = [&]() { return deadline - NowMs(); };

  // Outer leg first (shared, ownership-counted).
  const int outer_port = outer_->AcquireOuter(
      name(), selected, sni, std::min(remaining(), kOuterBudgetMs), cancelled);
  {
    std::lock_guard<std::mutex> guard(mutex_);
    outer_claimed_ = true;
  }
  try {
    std::string last_error = "Psiphon did not connect";
    for (const auto& strategy : Strategies()) {
      if (cancelled.load()) throw EngineError{"CANCELLED", "pow start cancelled"};
      if (remaining() <= 5000) break;
      const int64_t budget = std::min(remaining(), strategy.timeout_ms);
      try {
        // --- one Psiphon attempt ---
        const std::wstring exe_dir = detail::ExeDir();
        const std::wstring helper = exe_dir + L"\\uac-psiphon.exe";
        const std::wstring entries = exe_dir + L"\\server_entries.txt";
        if (!detail::FileExists(helper)) {
          throw EngineError{"START_FAILED",
                            "TIP PoW Psiphon helper is not packaged: expected " +
                                detail::WideToUtf8(helper)};
        }
        if (!detail::FileExists(entries)) {
          throw EngineError{"START_FAILED",
                            "TIP PoW server entries are not packaged: expected " +
                                detail::WideToUtf8(entries)};
        }
        const int port = detail::FreeLoopbackPort();
        const std::wstring dir = detail::LocalAppDataSubdir(L"pow", "PoW");
        const std::string data_dir = detail::WideToUtf8(dir + L"\\data");
        const std::wstring config_path = dir + L"\\psiphon.json";
        detail::WriteFileAtomically(
            config_path,
            BuildConfig(strategy, outer_port, port, data_dir, use_lock),
            "PoW");
        {
          std::lock_guard<std::mutex> guard(mutex_);
          psiphon_port_ = port;
          listening_port_ = 0;
        }
        connected_.store(false);
        helper_exited_.store(false);
        {
          std::lock_guard<std::mutex> guard(log_mutex_);
          last_diagnostic_.clear();
          last_failure_.clear();
          server_region_.clear();
        }
        const std::wstring command_line =
            detail::QuoteArg(helper) + L" -config " +
            detail::QuoteArg(config_path) + L" -serverList " +
            detail::QuoteArg(entries);
        auto spawned = detail::SpawnWithPipes(helper, command_line,
                                              "START_FAILED", "uac-psiphon");
        {
          std::lock_guard<std::mutex> guard(mutex_);
          process_ = spawned.process;
          stdin_write_ = spawned.stdin_write;
          stdout_read_ = spawned.stdout_read;
        }
        reader_ = std::thread(&PowEngine::ReaderLoop, this, spawned.stdout_read);

        const int64_t attempt_deadline = NowMs() + budget;
        bool up = false;
        while (NowMs() < attempt_deadline) {
          if (cancelled.load()) {
            throw EngineError{"CANCELLED", "pow start cancelled"};
          }
          if (helper_exited_.load()) break;
          if (connected_.load() && detail::SocksGreetingOk(SocksPort())) {
            up = true;
            break;
          }
          std::this_thread::sleep_for(std::chrono::milliseconds(100));
        }
        if (!up) {
          std::string diag;
          {
            std::lock_guard<std::mutex> guard(log_mutex_);
            diag = !last_failure_.empty() ? last_failure_ : last_diagnostic_;
          }
          throw EngineError{
              helper_exited_.load() ? "START_FAILED" : "TIMEOUT",
              std::string("Psiphon ") + strategy.label +
                  (helper_exited_.load() ? " core exited" : " not connected") +
                  (diag.empty() ? "" : ": " + diag.substr(0, 200))};
        }
        {
          std::lock_guard<std::mutex> guard(mutex_);
          active_lock_ = use_lock;
        }
        return;
      } catch (const EngineError& e) {
        if (e.code == "CANCELLED") throw;
        last_error = e.message;
        StopPsiphonInternal();
      }
    }
    throw EngineError{"START_FAILED",
                      "TIP PoW Psiphon inner hop failed: " + last_error};
  } catch (...) {
    StopPsiphonInternal();
    bool claimed = false;
    {
      std::lock_guard<std::mutex> guard(mutex_);
      claimed = outer_claimed_;
      outer_claimed_ = false;
    }
    if (claimed) outer_->ReleaseOuter(name());
    throw;
  }
}

int64_t PowEngine::ProbeTraffic(int64_t timeout_ms,
                                const std::atomic<bool>& cancelled) {
  const int port = SocksPort();
  if (!PsiphonRunning() || port <= 0) {
    throw EngineError{"TRAFFIC_FAILED", "TIP PoW core is not running"};
  }
  auto trace = detail::FetchTraceViaSocks(port, timeout_ms, cancelled,
                                          "TRAFFIC_FAILED", "PoW");
  if (trace.ip.empty()) {
    throw EngineError{"TRAFFIC_FAILED",
                      "trace response through TIP PoW SOCKS carried no ip= line"};
  }
  return trace.ping_ms;
}

EncodableMap PowEngine::ProveExit(int64_t timeout_ms,
                                  const std::atomic<bool>& cancelled) {
  const int port = SocksPort();
  if (!PsiphonRunning() || port <= 0) {
    throw EngineError{"EXIT_UNVERIFIABLE", "TIP PoW core is not running"};
  }
  auto trace = detail::FetchTraceViaSocks(port, timeout_ms, cancelled,
                                          "EXIT_UNVERIFIABLE", "PoW");
  std::string region;
  {
    std::lock_guard<std::mutex> guard(log_mutex_);
    region = server_region_;
  }
  // Unknown/T1 returned exactly as measured; orchestrator judges locks.
  return EncodableMap{
      {EncodableValue("ip"),
       trace.ip.empty() ? EncodableValue() : EncodableValue(trace.ip)},
      {EncodableValue("country"),
       trace.country.empty() ? EncodableValue()
                             : EncodableValue(trace.country)},
      {EncodableValue("engine"), EncodableValue(name())},
      {EncodableValue("serverRegion"),
       region.empty() ? EncodableValue() : EncodableValue(region)},
  };
}

void PowEngine::StartTun(int64_t /*mtu*/,
                         const std::vector<std::string>& /*dns*/,
                         int64_t /*timeout_ms*/,
                         const std::atomic<bool>& /*cancelled*/) {
  // Same honest blocker as Direct: Wintun forwarding is not vendored
  // yet (windows/tun_helper/README.md). No fake adapter/routes.
  throw EngineError{
      "NOT_IMPLEMENTED",
      "Windows TUN forwarding is not implemented yet (Wintun not "
      "vendored); TIP PoW tunnel is up but no adapter was created"};
}

void PowEngine::Stop() { StopInternal(); }

void PowEngine::StopInternal() {
  StopPsiphonInternal();
  bool claimed = false;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    claimed = outer_claimed_;
    outer_claimed_ = false;
    active_lock_.clear();
  }
  if (claimed) outer_->ReleaseOuter(name());
}

void PowEngine::StopPsiphonInternal() {
  std::lock_guard<std::mutex> guard(stop_mutex_);
  StopPsiphonLocked();
}

void PowEngine::StopPsiphonLocked() {
  HANDLE process = nullptr;
  HANDLE stdin_write = nullptr;
  HANDLE stdout_read = nullptr;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    process = process_;
    stdin_write = stdin_write_;
    stdout_read = stdout_read_;
    process_ = nullptr;
    stdin_write_ = nullptr;
    stdout_read_ = nullptr;
    psiphon_port_ = 0;
    listening_port_ = 0;
  }
  connected_.store(false);
  if (stdin_write != nullptr) CloseHandle(stdin_write);
  if (process != nullptr) {
    if (WaitForSingleObject(process, 3000) == WAIT_TIMEOUT) {
      TerminateProcess(process, 1);
      WaitForSingleObject(process, 3000);
    }
    CloseHandle(process);
  }
  if (reader_.joinable()) reader_.join();
  if (stdout_read != nullptr) CloseHandle(stdout_read);
}

bool PowEngine::PsiphonRunning() {
  std::lock_guard<std::mutex> guard(mutex_);
  return process_ != nullptr && !helper_exited_.load();
}

int PowEngine::SocksPort() {
  std::lock_guard<std::mutex> guard(mutex_);
  return listening_port_ > 0 ? listening_port_ : psiphon_port_;
}

void PowEngine::ReaderLoop(HANDLE stdout_read) {
  std::string buffer;
  char chunk[4096];
  DWORD read = 0;
  while (ReadFile(stdout_read, chunk, sizeof(chunk), &read, nullptr) &&
         read > 0) {
    buffer.append(chunk, read);
    size_t pos = 0;
    while ((pos = buffer.find('\n')) != std::string::npos) {
      std::string line = detail::Trim(buffer.substr(0, pos));
      buffer.erase(0, pos + 1);
      if (!line.empty()) HandleNoticeLine(line);
    }
  }
  helper_exited_.store(true);
  connected_.store(false);
}

void PowEngine::HandleNoticeLine(const std::string& line) {
  const std::string prefix = "PSIPHON ";
  if (line.rfind(prefix, 0) != 0) {
    std::lock_guard<std::mutex> guard(log_mutex_);
    last_failure_ = line.substr(0, 300);
    return;
  }
  const std::string json = line.substr(prefix.size());
  std::string kind;
  if (!detail::JsonStringField(json, "noticeType", &kind)) return;
  if (kind == "Tunnels") {
    int64_t count = 0;
    if (detail::JsonIntField(json, "count", &count)) {
      connected_.store(count >= 1);
    }
  } else if (kind == "ListeningSocksProxyPort") {
    int64_t port = 0;
    if (detail::JsonIntField(json, "port", &port) && port > 0) {
      std::lock_guard<std::mutex> guard(mutex_);
      listening_port_ = static_cast<int>(port);
    }
  } else if (kind == "ConnectedServerRegion") {
    std::string region;
    if (detail::JsonStringField(json, "region", &region)) {
      std::lock_guard<std::mutex> guard(log_mutex_);
      server_region_ = region;
    }
  } else if (kind == "Diagnostic" || kind == "ActiveTunnel") {
    std::lock_guard<std::mutex> guard(log_mutex_);
    last_diagnostic_ = kind;
  }
}

}  // namespace tipstopnetwork
