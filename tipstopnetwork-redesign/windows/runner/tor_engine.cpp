// Tor+WebTunnel (Windows) — see tor_engine.h.

#include "tor_engine.h"

#include <ws2tcpip.h>
#include <wincrypt.h>

#include <algorithm>
#include <chrono>
#include <cstring>
#include <fstream>
#include <future>
#include <map>
#include <sstream>

#include "direct_engine.h"

#pragma comment(lib, "ws2_32.lib")
#pragma comment(lib, "advapi32.lib")

namespace tipstopnetwork {
namespace {

using Clock = std::chrono::steady_clock;
using flutter::EncodableMap;
using flutter::EncodableValue;

constexpr int kMaxProbe = 48;
constexpr int kScanWorkers = 8;
constexpr int64_t kScanBudgetMs = 6000;
constexpr int64_t kProbeTimeoutMs = 3000;
constexpr size_t kBatch = 8;
constexpr size_t kMaxBatches = 3;
constexpr int64_t kBatchBootstrapMs = 90000;

int64_t NowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             Clock::now().time_since_epoch())
      .count();
}

std::string Lower(std::string s) {
  std::transform(s.begin(), s.end(), s.begin(),
                 [](unsigned char c) {
                   return static_cast<char>(std::tolower(c));
                 });
  return s;
}

bool ReadExactly(SOCKET s, char* buf, size_t len) {
  size_t got = 0;
  while (got < len) {
    int n = ::recv(s, buf + got, static_cast<int>(len - got), 0);
    if (n <= 0) return false;
    got += static_cast<size_t>(n);
  }
  return true;
}

bool SendAll(SOCKET s, const char* data, size_t len) {
  while (len > 0) {
    int n = ::send(s, data, static_cast<int>(len), 0);
    if (n <= 0) return false;
    data += n;
    len -= static_cast<size_t>(n);
  }
  return true;
}

void Relay(SOCKET from, SOCKET to) {
  char buffer[32768];
  for (;;) {
    int n = ::recv(from, buffer, sizeof(buffer), 0);
    if (n <= 0) break;
    if (!SendAll(to, buffer, static_cast<size_t>(n))) break;
  }
  ::shutdown(to, SD_SEND);
}

struct SocksRequest {
  int atyp = 0;
  std::string address_bytes;  // raw, incl. length byte for domains
  std::string host;
  int port = 0;
  std::string port_bytes;
};

// Reads greeting + CONNECT request; answers greeting. False = drop.
bool ReadSocksConnect(SOCKET client, SocksRequest* req) {
  char greeting[2];
  if (!ReadExactly(client, greeting, 2) || greeting[0] != 5) return false;
  std::string methods(static_cast<unsigned char>(greeting[1]), '\0');
  if (!methods.empty() && !ReadExactly(client, methods.data(), methods.size())) {
    return false;
  }
  const char ok[2] = {5, 0};
  if (!SendAll(client, ok, 2)) return false;
  char head[4];
  if (!ReadExactly(client, head, 4) || head[1] != 1) {
    const char refuse[10] = {5, 7, 0, 1, 0, 0, 0, 0, 0, 0};
    SendAll(client, refuse, 10);
    return false;
  }
  req->atyp = static_cast<unsigned char>(head[3]);
  if (req->atyp == 1) {
    char ip[4];
    if (!ReadExactly(client, ip, 4)) return false;
    req->address_bytes.assign(ip, 4);
    req->host = std::to_string(static_cast<unsigned char>(ip[0])) + "." +
                std::to_string(static_cast<unsigned char>(ip[1])) + "." +
                std::to_string(static_cast<unsigned char>(ip[2])) + "." +
                std::to_string(static_cast<unsigned char>(ip[3]));
  } else if (req->atyp == 3) {
    char len = 0;
    if (!ReadExactly(client, &len, 1)) return false;
    std::string name(static_cast<unsigned char>(len), '\0');
    if (!ReadExactly(client, name.data(), name.size())) return false;
    req->address_bytes = std::string(1, len) + name;
    req->host = name;
  } else if (req->atyp == 4) {
    char ip[16];
    if (!ReadExactly(client, ip, 16)) return false;
    req->address_bytes.assign(ip, 16);
    char text[INET6_ADDRSTRLEN] = {};
    ::inet_ntop(AF_INET6, ip, text, sizeof(text));
    req->host = text;
  } else {
    return false;
  }
  char port_bytes[2];
  if (!ReadExactly(client, port_bytes, 2)) return false;
  req->port_bytes.assign(port_bytes, 2);
  req->port = (static_cast<unsigned char>(port_bytes[0]) << 8) |
              static_cast<unsigned char>(port_bytes[1]);
  return true;
}

bool SocksReplyOk(SOCKET client) {
  const char reply[10] = {5, 0, 0, 1, 127, 0, 0, 1, 0, 0};
  return SendAll(client, reply, 10);
}

SOCKET ConnectTcp(const std::string& host, int port, int timeout_ms) {
  addrinfo hints{};
  hints.ai_family = AF_UNSPEC;
  hints.ai_socktype = SOCK_STREAM;
  addrinfo* resolved = nullptr;
  if (::getaddrinfo(host.c_str(), std::to_string(port).c_str(), &hints,
                    &resolved) != 0) {
    return INVALID_SOCKET;
  }
  SOCKET sock = INVALID_SOCKET;
  for (addrinfo* ai = resolved; ai != nullptr; ai = ai->ai_next) {
    sock = ::socket(ai->ai_family, SOCK_STREAM, IPPROTO_TCP);
    if (sock == INVALID_SOCKET) continue;
    DWORD timeout = static_cast<DWORD>(timeout_ms);
    ::setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO,
                 reinterpret_cast<const char*>(&timeout), sizeof(timeout));
    ::setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO,
                 reinterpret_cast<const char*>(&timeout), sizeof(timeout));
    if (::connect(sock, ai->ai_addr, static_cast<int>(ai->ai_addrlen)) == 0) {
      break;
    }
    ::closesocket(sock);
    sock = INVALID_SOCKET;
  }
  ::freeaddrinfo(resolved);
  return sock;
}

bool IsDomestic(const std::string& host_in) {
  std::string host = Lower(host_in);
  while (!host.empty() && host.back() == '.') host.pop_back();
  if (host == "ir" ||
      (host.size() > 3 && host.compare(host.size() - 3, 3, ".ir") == 0)) {
    return true;
  }
  static const char* kFallback[] = {
      "digikala.com", "aparat.com", "shaparak.ir", "digipay.com",
      "tara360.ir",   "gov.ir",     "ac.ir",
  };
  for (const char* suffix : kFallback) {
    std::string s = suffix;
    if (host == s ||
        (host.size() > s.size() &&
         host.compare(host.size() - s.size() - 1, s.size() + 1, "." + s) ==
             0)) {
      return true;
    }
  }
  return false;
}

}  // namespace

// One loopback SOCKS5 proxy thread-set: fragment (ClientHello split)
// or domestic split (Iranian hosts direct, rest via Tor daemon).
struct TorEngine::ProxyState {
  SOCKET listener = INVALID_SOCKET;
  std::atomic<bool> running{false};
  std::thread accept_thread;
  bool fragment = false;
  int daemon_port = -1;

  int Start() {
    listener = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (listener == INVALID_SOCKET) return -1;
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    addr.sin_port = 0;
    if (::bind(listener, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) !=
            0 ||
        ::listen(listener, 128) != 0) {
      ::closesocket(listener);
      listener = INVALID_SOCKET;
      return -1;
    }
    int len = sizeof(addr);
    ::getsockname(listener, reinterpret_cast<sockaddr*>(&addr), &len);
    running = true;
    accept_thread = std::thread([this] {
      while (running.load()) {
        SOCKET client = ::accept(listener, nullptr, nullptr);
        if (client == INVALID_SOCKET) break;
        std::thread([this, client] { Handle(client); }).detach();
      }
    });
    return ntohs(addr.sin_port);
  }

  void Stop() {
    running = false;
    if (listener != INVALID_SOCKET) {
      ::closesocket(listener);
      listener = INVALID_SOCKET;
    }
    if (accept_thread.joinable()) accept_thread.join();
  }

  void Handle(SOCKET client) {
    DWORD timeout = 60000;
    ::setsockopt(client, SOL_SOCKET, SO_RCVTIMEO,
                 reinterpret_cast<const char*>(&timeout), sizeof(timeout));
    ::setsockopt(client, SOL_SOCKET, SO_SNDTIMEO,
                 reinterpret_cast<const char*>(&timeout), sizeof(timeout));
    SocksRequest req;
    SOCKET upstream = INVALID_SOCKET;
    if (ReadSocksConnect(client, &req)) {
      if (fragment) {
        upstream = ConnectTcp(req.host, req.port, 15000);
      } else if (IsDomestic(req.host)) {
        upstream = ConnectTcp(req.host, req.port, 15000);
      } else {
        upstream = ConnectTcp("127.0.0.1", daemon_port, 10000);
        if (upstream != INVALID_SOCKET && !ForwardConnect(upstream, req)) {
          ::closesocket(upstream);
          upstream = INVALID_SOCKET;
        }
      }
    }
    if (upstream == INVALID_SOCKET) {
      const char fail[10] = {5, 5, 0, 1, 0, 0, 0, 0, 0, 0};
      SendAll(client, fail, 10);
      ::closesocket(client);
      return;
    }
    if (!SocksReplyOk(client)) {
      ::closesocket(upstream);
      ::closesocket(client);
      return;
    }
    std::thread down([upstream, client] { Relay(upstream, client); });
    if (fragment) {
      // Split only the first record (ClientHello) into small writes.
      char first[16384];
      int n = ::recv(client, first, sizeof(first), 0);
      if (n > 0) {
        BOOL no_delay = TRUE;
        ::setsockopt(upstream, IPPROTO_TCP, TCP_NODELAY,
                     reinterpret_cast<const char*>(&no_delay),
                     sizeof(no_delay));
        int offset = 0;
        int chunk = 1;
        while (offset < n) {
          int take = std::min(chunk, n - offset);
          if (!SendAll(upstream, first + offset, take)) break;
          offset += take;
          chunk = std::min(chunk * 2, 64);
          if (offset < n) ::Sleep(2);
        }
        Relay(client, upstream);
      }
    } else {
      Relay(client, upstream);
    }
    ::closesocket(upstream);
    if (down.joinable()) down.join();
    ::closesocket(client);
  }

  bool ForwardConnect(SOCKET upstream, const SocksRequest& req) {
    const char greeting[3] = {5, 1, 0};
    char reply[2];
    if (!SendAll(upstream, greeting, 3) ||
        !ReadExactly(upstream, reply, 2) || reply[0] != 5 || reply[1] != 0) {
      return false;
    }
    std::string request;
    request.push_back(5);
    request.push_back(1);
    request.push_back(0);
    request.push_back(static_cast<char>(req.atyp));
    request += req.address_bytes;
    request += req.port_bytes;
    if (!SendAll(upstream, request.data(), request.size())) return false;
    char head[4];
    if (!ReadExactly(upstream, head, 4) || head[1] != 0) return false;
    int atyp = static_cast<unsigned char>(head[3]);
    if (atyp == 1) {
      char skip[4];
      if (!ReadExactly(upstream, skip, 4)) return false;
    } else if (atyp == 3) {
      char len = 0;
      if (!ReadExactly(upstream, &len, 1)) return false;
      std::string skip(static_cast<unsigned char>(len), '\0');
      if (!skip.empty() && !ReadExactly(upstream, skip.data(), skip.size())) {
        return false;
      }
    } else if (atyp == 4) {
      char skip[16];
      if (!ReadExactly(upstream, skip, 16)) return false;
    } else {
      return false;
    }
    char port_bytes[2];
    return ReadExactly(upstream, port_bytes, 2);
  }
};

namespace {

std::string ReadWholeFile(const std::wstring& path) {
  std::ifstream in(path, std::ios::binary);
  if (!in) return "";
  std::ostringstream ss;
  ss << in.rdbuf();
  return ss.str();
}

// Healthy-bridge + PT-proxy memory next to the tor data dir.
std::wstring MemoryPath() {
  return detail::LocalAppDataSubdir(L"tor", "Tor") + L"\\memory.txt";
}

std::map<std::string, std::string> LoadMemory() {
  std::map<std::string, std::string> out;
  std::string text = ReadWholeFile(MemoryPath());
  std::istringstream lines(text);
  std::string line;
  while (std::getline(lines, line)) {
    size_t eq = line.find('=');
    if (eq != std::string::npos) {
      out[line.substr(0, eq)] = detail::Trim(line.substr(eq + 1));
    }
  }
  return out;
}

void SaveMemory(const std::map<std::string, std::string>& memory) {
  std::string text;
  for (const auto& kv : memory) text += kv.first + "=" + kv.second + "\n";
  detail::WriteFileAtomically(MemoryPath(), text, "Tor");
}

std::string RandomHex(size_t bytes) {
  std::string out;
  HCRYPTPROV prov = 0;
  std::vector<unsigned char> buf(bytes);
  if (::CryptAcquireContextW(&prov, nullptr, nullptr, PROV_RSA_FULL,
                             CRYPT_VERIFYCONTEXT) &&
      ::CryptGenRandom(prov, static_cast<DWORD>(bytes), buf.data())) {
    static const char* hex = "0123456789abcdef";
    for (unsigned char b : buf) {
      out += hex[b >> 4];
      out += hex[b & 15];
    }
  }
  if (prov != 0) ::CryptReleaseContext(prov, 0);
  return out;
}

// Tor HashedControlPassword (RFC2440 S2K SHA-1), format
// 16:<salt hex><count byte hex><hash hex>.
std::string HashedControlPassword(const std::string& password) {
  std::string salt_hex = RandomHex(8);
  std::vector<unsigned char> salt(8);
  for (size_t i = 0; i < 8; ++i) {
    salt[i] = static_cast<unsigned char>(
        std::stoi(salt_hex.substr(i * 2, 2), nullptr, 16));
  }
  const int count_byte = 96;
  const int count = (16 + (count_byte & 15)) << ((count_byte >> 4) + 6);
  std::string material(reinterpret_cast<const char*>(salt.data()), 8);
  material += password;
  HCRYPTPROV prov = 0;
  HCRYPTHASH hash = 0;
  std::string result;
  if (::CryptAcquireContextW(&prov, nullptr, nullptr, PROV_RSA_FULL,
                             CRYPT_VERIFYCONTEXT) &&
      ::CryptCreateHash(prov, CALG_SHA1, 0, 0, &hash)) {
    int remaining = count;
    while (remaining > 0) {
      DWORD take = static_cast<DWORD>(
          std::min<int>(remaining, static_cast<int>(material.size())));
      ::CryptHashData(hash,
                      reinterpret_cast<const BYTE*>(material.data()), take,
                      0);
      remaining -= static_cast<int>(take);
    }
    BYTE digest[20];
    DWORD digest_len = sizeof(digest);
    if (::CryptGetHashParam(hash, HP_HASHVAL, digest, &digest_len, 0)) {
      static const char* hex = "0123456789ABCDEF";
      result = "16:";
      for (unsigned char b : salt) {
        result += hex[b >> 4];
        result += hex[b & 15];
      }
      result += hex[count_byte >> 4];
      result += hex[count_byte & 15];
      for (DWORD i = 0; i < digest_len; ++i) {
        result += hex[digest[i] >> 4];
        result += hex[digest[i] & 15];
      }
    }
  }
  if (hash != 0) ::CryptDestroyHash(hash);
  if (prov != 0) ::CryptReleaseContext(prov, 0);
  return result;
}

struct FragmentRefused {
  std::string message;
};

}  // namespace

TorEngine::~TorEngine() { StopInternal(); }

std::vector<TorEngine::Bridge> TorEngine::LoadBridges() {
  std::wstring path = detail::ExeDir() + L"\\tor-bridges-webtunnel.txt";
  std::string text = ReadWholeFile(path);
  if (text.empty()) {
    throw EngineError{"START_FAILED",
                      "WebTunnel bridges not packaged next to the runner: " +
                          detail::WideToUtf8(path)};
  }
  std::vector<Bridge> ordered;
  std::map<std::string, size_t> by_endpoint;
  std::istringstream lines(text);
  std::string raw;
  while (std::getline(lines, raw)) {
    std::string line = detail::Trim(raw);
    if (line.rfind("webtunnel ", 0) != 0) continue;
    std::istringstream tokens_stream(line);
    std::vector<std::string> tokens;
    std::string token;
    while (tokens_stream >> token) tokens.push_back(token);
    if (tokens.size() < 3) continue;
    Bridge bridge;
    bridge.line = line;
    bridge.endpoint = tokens[1];
    for (const std::string& t : tokens) {
      if (t.rfind("url=", 0) == 0) bridge.url = t.substr(4);
      if (t.size() == 40 &&
          t.find_first_not_of("0123456789abcdefABCDEF") ==
              std::string::npos) {
        bridge.fingerprint = t;
      }
    }
    if (bridge.url.empty()) continue;
    // Parse host/port/path from the url= value.
    std::string rest = bridge.url;
    size_t scheme = rest.find("://");
    if (scheme != std::string::npos) rest = rest.substr(scheme + 3);
    size_t slash = rest.find('/');
    std::string authority =
        slash == std::string::npos ? rest : rest.substr(0, slash);
    bridge.path = slash == std::string::npos ? "/" : rest.substr(slash);
    size_t colon = authority.rfind(':');
    if (colon != std::string::npos) {
      bridge.host = authority.substr(0, colon);
      bridge.port = std::atoi(authority.substr(colon + 1).c_str());
      if (bridge.port <= 0) bridge.port = 443;
    } else {
      bridge.host = authority;
    }
    if (bridge.host.empty()) continue;
    // OnionHop documentation IPv6 placeholder -> TEST-NET-1 IPv4.
    if (bridge.endpoint.rfind("[2001:db8:", 0) == 0) {
      std::string placeholder =
          "192.0.2." + std::to_string((ordered.size() % 250) + 1) + ":443";
      size_t at = bridge.line.find(bridge.endpoint);
      if (at != std::string::npos) {
        bridge.line.replace(at, bridge.endpoint.size(), placeholder);
      }
      bridge.endpoint = placeholder;
    }
    auto it = by_endpoint.find(bridge.endpoint);
    if (it == by_endpoint.end()) {
      by_endpoint[bridge.endpoint] = ordered.size();
      ordered.push_back(bridge);
    } else {
      ordered[it->second] = bridge;  // last fingerprint wins
    }
  }
  return ordered;
}

EncodableMap TorEngine::Scan(const std::string* lock, int64_t timeout_ms,
                             const std::atomic<bool>& cancelled) {
  lock_ = lock != nullptr ? *lock : "";
  std::vector<Bridge> bridges = LoadBridges();
  if (bridges.empty()) {
    throw EngineError{"START_FAILED", "no WebTunnel bridges bundled"};
  }
  std::string warm = LoadMemory()["last_good_bridge"];
  std::vector<Bridge> ordered;
  for (const Bridge& b : bridges) {
    if (!warm.empty() && b.line == warm) ordered.insert(ordered.begin(), b);
    else ordered.push_back(b);
  }
  size_t probe_count = std::min<size_t>(ordered.size(), kMaxProbe);
  std::vector<std::pair<Bridge, int64_t>> live;
  if (probe_count >= 4) {
    std::atomic<size_t> next{0};
    std::mutex live_mutex;
    int64_t budget = std::min<int64_t>(kScanBudgetMs,
                                       std::max<int64_t>(timeout_ms, 1000));
    int64_t deadline = NowMs() + budget;
    std::vector<std::thread> workers;
    for (int i = 0; i < kScanWorkers; ++i) {
      workers.emplace_back([&] {
        for (;;) {
          size_t index = next.fetch_add(1);
          if (index >= probe_count || cancelled.load() ||
              NowMs() >= deadline) {
            return;
          }
          const Bridge& b = ordered[index];
          int64_t ms = detail::WebSocketUpgradeProbe(
              b.host, b.port, b.path, kProbeTimeoutMs);
          if (ms >= 0) {
            std::lock_guard<std::mutex> guard(live_mutex);
            live.push_back({b, ms});
          }
        }
      });
    }
    for (auto& w : workers) w.join();
  }
  std::sort(live.begin(), live.end(),
            [](const auto& a, const auto& b) { return a.second < b.second; });
  ranked_.clear();
  std::vector<std::string> live_lines;
  for (const auto& entry : live) {
    ranked_.push_back(entry.first);
    live_lines.push_back(entry.first.line);
  }
  for (const Bridge& b : ordered) {
    if (std::find(live_lines.begin(), live_lines.end(), b.line) ==
        live_lines.end()) {
      ranked_.push_back(b);
    }
  }
  std::string detail = "bridges=" + std::to_string(ordered.size()) +
                       " probed=" + std::to_string(probe_count) +
                       " live=" + std::to_string(live.size());
  if (!warm.empty()) detail += " warm=last-good-first";
  if (live.empty()) {
    detail += " probe found none live; launching unprobed batch";
  }
  EmitEngineProgress(name(), "bridges " + std::to_string(probe_count) +
                                 "/" + std::to_string(ordered.size()) +
                                 " checked, " +
                                 std::to_string(live.size()) + " live");
  EncodableMap map;
  map[EncodableValue("checked")] =
      EncodableValue(static_cast<int64_t>(probe_count));
  map[EncodableValue("total")] =
      EncodableValue(static_cast<int64_t>(ordered.size()));
  map[EncodableValue("accepted")] = EncodableValue(static_cast<int64_t>(
      live.empty() ? std::min<size_t>(ordered.size(), kBatch)
                   : live.size()));
  map[EncodableValue("selected")] =
      EncodableValue(ranked_.empty() ? std::string() : ranked_[0].host);
  map[EncodableValue("detail")] = EncodableValue(detail);
  return map;
}

void TorEngine::Start(const std::string* /*selected*/,
                      const std::string* lock, int64_t timeout_ms,
                      const std::atomic<bool>& cancelled) {
  std::lock_guard<std::mutex> start_guard(start_mutex_);
  if (lock != nullptr && !lock->empty()) lock_ = *lock;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    if (running_ && process_ != nullptr &&
        ::WaitForSingleObject(process_, 0) == WAIT_TIMEOUT) {
      return;
    }
  }
  StopInternal();
  if (ranked_.empty()) ranked_ = LoadBridges();
  int64_t deadline = NowMs() + timeout_ms;
  bool fragment_first = LoadMemory()["pt_proxy_unsupported"] != "1";
  std::string last_error;
  size_t batches = std::min(kMaxBatches,
                            (ranked_.size() + kBatch - 1) / kBatch);
  for (size_t i = 0; i < batches; ++i) {
    if (cancelled.load()) {
      throw EngineError{"CANCELLED", "Tor start cancelled"};
    }
    if (NowMs() >= deadline) break;
    std::vector<Bridge> batch(
        ranked_.begin() + static_cast<long>(i * kBatch),
        ranked_.begin() +
            static_cast<long>(std::min(ranked_.size(), (i + 1) * kBatch)));
    EmitEngineProgress(name(), "transport batch " + std::to_string(i + 1) +
                                   "/" + std::to_string(batches) + " (" +
                                   std::to_string(batch.size()) +
                                   " bridges)");
    try {
      StartBatch(batch, fragment_first, deadline, cancelled);
      std::lock_guard<std::mutex> guard(mutex_);
      running_ = true;
      prove_attempts_ = 0;
      have_trace_ = false;
      used_batch_ = batch;
      return;
    } catch (const FragmentRefused&) {
      auto memory = LoadMemory();
      memory["pt_proxy_unsupported"] = "1";
      SaveMemory(memory);
      EmitEngineProgress(
          name(), "fragment refused by transport; retrying without fragment");
      StopInternal();
      try {
        StartBatch(batch, false, deadline, cancelled);
        std::lock_guard<std::mutex> guard(mutex_);
        running_ = true;
        prove_attempts_ = 0;
        have_trace_ = false;
        used_batch_ = batch;
        return;
      } catch (const EngineError& e) {
        last_error = e.message;
        StopInternal();
      }
    } catch (const EngineError& e) {
      if (e.code == "CANCELLED") {
        StopInternal();
        throw;
      }
      last_error = e.message;
      StopInternal();
    }
  }
  throw EngineError{"START_FAILED",
                    last_error.empty()
                        ? "Tor bootstrap did not finish within " +
                              std::to_string(timeout_ms) + "ms"
                        : last_error};
}

void TorEngine::StartBatch(const std::vector<Bridge>& batch, bool fragment,
                           int64_t deadline_ms,
                           const std::atomic<bool>& cancelled) {
  std::wstring exe_dir = detail::ExeDir();
  std::wstring tor_exe = exe_dir + L"\\tor.exe";
  std::wstring lyrebird = exe_dir + L"\\lyrebird.exe";
  std::wstring geoip = exe_dir + L"\\geoip";
  std::wstring geoip6 = exe_dir + L"\\geoip6";
  for (const std::wstring& needed : {tor_exe, lyrebird, geoip, geoip6}) {
    if (!detail::FileExists(needed)) {
      throw EngineError{"START_FAILED",
                        "Tor bundle file not packaged next to the runner: " +
                            detail::WideToUtf8(needed)};
    }
  }
  std::wstring dir = detail::LocalAppDataSubdir(L"tor", "Tor");
  // Unique data dir per batch: a stale Tor/lyrebird from an earlier
  // attempt holding the shared dir made every batch wait 5s and exit
  // ("another Tor process is running with the same data directory"),
  // replaying the old notice log. UAC keeps one coordinator-owned
  // session; here isolation per batch is the equivalent guarantee.
  std::wstring stamp = std::to_wstring(::GetCurrentProcessId()) + L"-" +
                       std::to_wstring(::GetTickCount64());
  std::wstring data_dir = dir + L"\\data-" + stamp;
  ::CreateDirectoryW(data_dir.c_str(), nullptr);
  int daemon_port = detail::FreeLoopbackPort();
  int control_port = detail::FreeLoopbackPort();
  std::string password = RandomHex(18);
  int fragment_port = -1;
  ProxyState* fragment_proxy = nullptr;
  if (fragment) {
    fragment_proxy = new ProxyState();
    fragment_proxy->fragment = true;
    fragment_port = fragment_proxy->Start();
    if (fragment_port <= 0) {
      delete fragment_proxy;
      fragment_proxy = nullptr;
      fragment_port = -1;
    }
  }
  std::wstring notice_log = dir + L"\\notice-" + stamp + L".log";
  std::string torrc;
  torrc += "DataDirectory " + detail::WideToUtf8(data_dir) + "\n";
  torrc += "SocksPort 127.0.0.1:" + std::to_string(daemon_port) + "\n";
  torrc += "ControlPort 127.0.0.1:" + std::to_string(control_port) + "\n";
  torrc += "HashedControlPassword " + HashedControlPassword(password) + "\n";
  torrc += "GeoIPFile " + detail::WideToUtf8(geoip) + "\n";
  torrc += "GeoIPv6File " + detail::WideToUtf8(geoip6) + "\n";
  torrc += "UseBridges 1\n";
  torrc += "ClientTransportPlugin webtunnel exec " +
           detail::WideToUtf8(lyrebird);
  if (fragment_port > 0) {
    torrc += " Socks5Proxy=127.0.0.1:" + std::to_string(fragment_port);
  }
  torrc += "\n";
  for (const Bridge& b : batch) torrc += "Bridge " + b.line + "\n";
  if (batch.size() >= 2) torrc += "NumEntryGuards 2\n";
  if (!lock_.empty()) {
    torrc += "ExitNodes {" + lock_ + "}\nStrictNodes 1\n";
  }
  torrc += "ConfluxEnabled 1\nFetchDirInfoEarly 1\nSafeLogging 1\n";
  torrc += "Log notice file " + detail::WideToUtf8(notice_log) + "\n";
  std::wstring torrc_path = dir + L"\\torrc-" + stamp;
  detail::WriteFileAtomically(torrc_path, torrc, "Tor");

  std::wstring command = detail::QuoteArg(tor_exe) + L" -f " +
                         detail::QuoteArg(torrc_path);
  detail::SpawnedProcess spawned;
  try {
    spawned = detail::SpawnWithPipes(tor_exe, command, "START_FAILED",
                                     "Tor daemon");
  } catch (...) {
    if (fragment_proxy != nullptr) {
      fragment_proxy->Stop();
      delete fragment_proxy;
    }
    throw;
  }
  {
    std::lock_guard<std::mutex> guard(mutex_);
    process_ = spawned.process;
    stdin_write_ = spawned.stdin_write;
    stdout_read_ = spawned.stdout_read;
    daemon_port_ = daemon_port;
    control_port_ = control_port;
    control_password_ = password;
    fragment_ = fragment_proxy;
  }
  reader_stop_ = false;
  reader_ = std::thread([this, handle = spawned.stdout_read] {
    char buffer[4096];
    DWORD read = 0;
    while (!reader_stop_.load() &&
           ::ReadFile(handle, buffer, sizeof(buffer), &read, nullptr) &&
           read > 0) {
    }
  });

  // Poll the notice log for real bootstrap percent.
  int64_t batch_deadline =
      std::min(deadline_ms, NowMs() + kBatchBootstrapMs);
  int percent = -1;
  int64_t last_progress = NowMs();
  int pt_crashes = 0;
  std::string last_problem;
  size_t offset = 0;
  for (;;) {
    if (cancelled.load()) {
      throw EngineError{"CANCELLED", "Tor start cancelled"};
    }
    if (::WaitForSingleObject(spawned.process, 0) != WAIT_TIMEOUT) {
      throw EngineError{"START_FAILED",
                        "Tor daemon exited during bootstrap" +
                            (last_problem.empty() ? "" : ": " + last_problem)};
    }
    std::string text = ReadWholeFile(notice_log);
    if (text.size() > offset) {
      std::string chunk = text.substr(offset);
      offset = text.size();
      std::istringstream lines(chunk);
      std::string line;
      while (std::getline(lines, line)) {
        size_t at = line.find("Bootstrapped ");
        if (at != std::string::npos) {
          int p = std::atoi(line.c_str() + at + 13);
          if (p != percent && line.find('%', at) != std::string::npos) {
            percent = p;
            last_progress = NowMs();
            EmitEngineProgress(name(),
                               "bootstrap " + std::to_string(p) + "%");
          }
        }
        std::string lower = Lower(line);
        if (fragment && lower.find("proxy") != std::string::npos &&
            (lower.find("not supported") != std::string::npos ||
             lower.find("could not configure") != std::string::npos ||
             lower.find("refused") != std::string::npos)) {
          throw FragmentRefused{line};
        }
        if (lower.find("managed proxy") != std::string::npos &&
            lower.find("terminated") != std::string::npos) {
          if (fragment && ++pt_crashes >= 3) {
            throw FragmentRefused{
                "WebTunnel transport crash-looped with fragment proxy"};
          }
        }
        if (lower.find("[warn]") != std::string::npos ||
            lower.find("[err]") != std::string::npos) {
          last_problem = detail::Trim(line).substr(0, 240);
        }
      }
    }
    if (percent >= 100) break;
    int64_t now = NowMs();
    if (percent >= 0 && now - last_progress > 25000) {
      throw EngineError{"START_FAILED",
                        "Tor bootstrap stalled at " +
                            std::to_string(percent) + "%" +
                            (last_problem.empty() ? "" : ": " + last_problem)};
    }
    if (now >= batch_deadline) {
      throw EngineError{"START_FAILED",
                        "Tor bootstrap timed out at " +
                            std::to_string(std::max(percent, 0)) + "%" +
                            (last_problem.empty() ? "" : ": " + last_problem)};
    }
    ::Sleep(250);
  }
  if (!detail::SocksGreetingOk(daemon_port)) {
    throw EngineError{"START_FAILED",
                      "Tor bootstrapped but SOCKS 127.0.0.1:" +
                          std::to_string(daemon_port) + " does not answer"};
  }
  ProxyState* split = new ProxyState();
  split->daemon_port = daemon_port;
  int split_port = split->Start();
  if (split_port <= 0) {
    delete split;
    throw EngineError{"START_FAILED",
                      "domestic split proxy could not bind loopback"};
  }
  {
    std::lock_guard<std::mutex> guard(mutex_);
    split_ = split;
    split_port_ = split_port;
  }
  EmitEngineProgress(name(),
                     "directory/circuits ready; tunnel up (domestic split on)");
}

int64_t TorEngine::ProbeTraffic(int64_t timeout_ms,
                                const std::atomic<bool>& cancelled) {
  int port;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    port = daemon_port_;
  }
  auto trace = detail::FetchTraceViaSocks(port, timeout_ms, cancelled,
                                          "START_FAILED", "Tor");
  std::lock_guard<std::mutex> guard(mutex_);
  last_ip_ = trace.ip;
  last_country_ = trace.country;
  have_trace_ = true;
  return trace.ping_ms;
}

EncodableMap TorEngine::ProveExit(int64_t timeout_ms,
                                  const std::atomic<bool>& cancelled) {
  int attempts;
  int port;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    attempts = prove_attempts_++;
    port = daemon_port_;
  }
  if (attempts > 0) {
    EmitEngineProgress(name(),
                       "exit not proven; requesting new Tor circuit");
    try {
      ControlCommand("SIGNAL NEWNYM");
    } catch (...) {
    }
    ::Sleep(1500);
    std::lock_guard<std::mutex> guard(mutex_);
    have_trace_ = false;
  }
  {
    std::lock_guard<std::mutex> guard(mutex_);
    if (have_trace_) {
      EncodableMap map;
      map[EncodableValue("ip")] = EncodableValue(last_ip_);
      map[EncodableValue("country")] = EncodableValue(last_country_);
      return map;
    }
  }
  auto trace = detail::FetchTraceViaSocks(port, timeout_ms, cancelled,
                                          "START_FAILED", "Tor");
  std::lock_guard<std::mutex> guard(mutex_);
  last_ip_ = trace.ip;
  last_country_ = trace.country;
  have_trace_ = true;
  EncodableMap map;
  map[EncodableValue("ip")] = EncodableValue(trace.ip);
  map[EncodableValue("country")] = EncodableValue(trace.country);
  return map;
}

void TorEngine::StartTun(int64_t mtu, const std::vector<std::string>&,
                         int64_t timeout_ms,
                         const std::atomic<bool>& cancelled) {
  RememberHealthyBridge();
  int port;
  { std::lock_guard<std::mutex> guard(mutex_); port = split_port_; }
  if (port <= 0) throw EngineError{"TUN_FAILED", "Tor SOCKS is not connected; refusing TUN"};
  tun_.Start(port, mtu, timeout_ms, cancelled);
}

void TorEngine::Stop() { StopInternal(); }

void TorEngine::StopInternal() {
  tun_.Stop();
  HANDLE process = nullptr;
  HANDLE stdin_write = nullptr;
  HANDLE stdout_read = nullptr;
  ProxyState* fragment = nullptr;
  ProxyState* split = nullptr;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    process = process_;
    stdin_write = stdin_write_;
    stdout_read = stdout_read_;
    fragment = fragment_;
    split = split_;
    process_ = nullptr;
    stdin_write_ = nullptr;
    stdout_read_ = nullptr;
    fragment_ = nullptr;
    split_ = nullptr;
    daemon_port_ = -1;
    split_port_ = -1;
    running_ = false;
    have_trace_ = false;
  }
  if (split != nullptr) {
    split->Stop();
    delete split;
  }
  if (process != nullptr &&
      ::WaitForSingleObject(process, 0) == WAIT_TIMEOUT) {
    try {
      ControlCommand("SIGNAL SHUTDOWN");
    } catch (...) {
    }
    if (::WaitForSingleObject(process, 2000) == WAIT_TIMEOUT) {
      ::TerminateProcess(process, 1);
      ::WaitForSingleObject(process, 2000);
    }
  }
  reader_stop_ = true;
  if (stdout_read != nullptr) ::CloseHandle(stdout_read);
  if (reader_.joinable()) reader_.join();
  if (stdin_write != nullptr) ::CloseHandle(stdin_write);
  if (process != nullptr) ::CloseHandle(process);
  if (fragment != nullptr) {
    fragment->Stop();
    delete fragment;
  }
  std::lock_guard<std::mutex> guard(mutex_);
  control_port_ = -1;
}

std::string TorEngine::ControlCommand(const std::string& command) {
  int port;
  std::string password;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    port = control_port_;
    password = control_password_;
  }
  if (port <= 0) throw EngineError{"START_FAILED", "Tor control unknown"};
  SOCKET sock = ConnectTcp("127.0.0.1", port, 3000);
  if (sock == INVALID_SOCKET) {
    throw EngineError{"START_FAILED", "Tor control port unreachable"};
  }
  struct Guard {
    SOCKET s;
    ~Guard() { ::closesocket(s); }
  } guard{sock};
  auto send_line = [&](const std::string& line) {
    std::string wire = line + "\r\n";
    if (!SendAll(sock, wire.data(), wire.size())) {
      throw EngineError{"START_FAILED", "Tor control write failed"};
    }
    std::string reply;
    char buffer[4096];
    for (;;) {
      int n = ::recv(sock, buffer, sizeof(buffer), 0);
      if (n <= 0) break;
      reply.append(buffer, static_cast<size_t>(n));
      // Final line starts "250 " at a line boundary.
      if (reply.find("\n250 ") != std::string::npos ||
          reply.rfind("250 ", 0) == 0) {
        break;
      }
      if (reply.find("\n5") != std::string::npos) break;
    }
    return reply;
  };
  std::string auth = send_line("AUTHENTICATE \"" + password + "\"");
  if (auth.rfind("250", 0) != 0) {
    throw EngineError{"START_FAILED", "Tor control auth failed"};
  }
  return send_line(command);
}

void TorEngine::RememberHealthyBridge() {
  std::string guard_line;
  try {
    std::string reply = ControlCommand("GETINFO entry-guards");
    std::istringstream lines(reply);
    std::string line;
    while (std::getline(lines, line)) {
      if (Lower(line).find("webtunnel") != std::string::npos) {
        guard_line = line;
        break;
      }
    }
  } catch (...) {
  }
  const Bridge* used = nullptr;
  for (const Bridge& b : used_batch_) {
    if (!b.fingerprint.empty() &&
        Lower(guard_line).find(Lower(b.fingerprint)) !=
            std::string::npos) {
      used = &b;
      break;
    }
  }
  if (used == nullptr && !used_batch_.empty()) used = &used_batch_[0];
  if (used != nullptr) {
    auto memory = LoadMemory();
    memory["last_good_bridge"] = used->line;
    SaveMemory(memory);
  }
}

}  // namespace tipstopnetwork
