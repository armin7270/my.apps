// Geph (Windows) — see geph_engine.h.

#include "geph_engine.h"

#include <ws2tcpip.h>
#include <wincrypt.h>
#include <dpapi.h>

#include <algorithm>
#include <chrono>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <map>
#include <set>
#include <sstream>

#include "direct_engine.h"

#pragma comment(lib, "ws2_32.lib")
#pragma comment(lib, "crypt32.lib")

namespace tipstopnetwork {
namespace {

using Clock = std::chrono::steady_clock;
using flutter::EncodableMap;
using flutter::EncodableValue;

int64_t NowMs() {
  return std::chrono::duration_cast<std::chrono::milliseconds>(
             Clock::now().time_since_epoch())
      .count();
}

std::string Upper(std::string s) {
  std::transform(s.begin(), s.end(), s.begin(),
                 [](unsigned char c) {
                   return static_cast<char>(std::toupper(c));
                 });
  return s;
}

// Sanitized core line for failure tails: never a secret (long digit
// runs), never a URL path, truncated.
std::string SanitizeLine(std::string line) {
  std::string out;
  size_t i = 0;
  while (i < line.size()) {
    if (std::isdigit(static_cast<unsigned char>(line[i]))) {
      size_t j = i;
      while (j < line.size() &&
             std::isdigit(static_cast<unsigned char>(line[j]))) {
        ++j;
      }
      out += (j - i >= 12) ? "<digits>" : line.substr(i, j - i);
      i = j;
    } else {
      out += line[i++];
    }
  }
  if (out.size() > 240) out.resize(240);
  return out;
}

// ---- minimal JSON parser (net_status / conn_info only) -------------
struct Json {
  enum Type { Null, Bool, Num, Str, Arr, Obj } type = Null;
  bool boolean = false;
  double num = 0;
  std::string str;
  std::vector<Json> arr;
  std::map<std::string, Json> obj;
  const Json* Find(const std::string& key) const {
    if (type != Obj) return nullptr;
    auto it = obj.find(key);
    return it == obj.end() ? nullptr : &it->second;
  }
  std::string StrOr(const std::string& fallback = "") const {
    return type == Str ? str : fallback;
  }
};

struct JsonParser {
  const char* p;
  const char* end;
  void Ws() {
    while (p < end && (*p == ' ' || *p == '\n' || *p == '\r' || *p == '\t')) ++p;
  }
  bool Parse(Json* out) {
    Ws();
    return Value(out);
  }
  bool Value(Json* out) {
    Ws();
    if (p >= end) return false;
    if (*p == '{') {
      ++p;
      out->type = Json::Obj;
      Ws();
      if (p < end && *p == '}') { ++p; return true; }
      for (;;) {
        Json key;
        if (!Value(&key) || key.type != Json::Str) return false;
        Ws();
        if (p >= end || *p != ':') return false;
        ++p;
        Json val;
        if (!Value(&val)) return false;
        out->obj[key.str] = std::move(val);
        Ws();
        if (p < end && *p == ',') { ++p; continue; }
        if (p < end && *p == '}') { ++p; return true; }
        return false;
      }
    }
    if (*p == '[') {
      ++p;
      out->type = Json::Arr;
      Ws();
      if (p < end && *p == ']') { ++p; return true; }
      for (;;) {
        Json val;
        if (!Value(&val)) return false;
        out->arr.push_back(std::move(val));
        Ws();
        if (p < end && *p == ',') { ++p; continue; }
        if (p < end && *p == ']') { ++p; return true; }
        return false;
      }
    }
    if (*p == '"') {
      ++p;
      out->type = Json::Str;
      while (p < end && *p != '"') {
        if (*p == '\\' && p + 1 < end) {
          ++p;
          switch (*p) {
            case 'n': out->str += '\n'; break;
            case 't': out->str += '\t'; break;
            case 'r': out->str += '\r'; break;
            case 'u': {
              if (p + 4 < end) {
                unsigned code = 0;
                for (int k = 1; k <= 4; ++k) {
                  char c = p[k];
                  code <<= 4;
                  code += std::isdigit(static_cast<unsigned char>(c))
                              ? c - '0'
                              : (std::tolower(static_cast<unsigned char>(c)) - 'a' + 10);
                }
                p += 4;
                if (code < 0x80) {
                  out->str += static_cast<char>(code);
                } else if (code < 0x800) {
                  out->str += static_cast<char>(0xC0 | (code >> 6));
                  out->str += static_cast<char>(0x80 | (code & 0x3F));
                } else {
                  out->str += static_cast<char>(0xE0 | (code >> 12));
                  out->str += static_cast<char>(0x80 | ((code >> 6) & 0x3F));
                  out->str += static_cast<char>(0x80 | (code & 0x3F));
                }
              }
              break;
            }
            default: out->str += *p; break;
          }
          ++p;
        } else {
          out->str += *p++;
        }
      }
      if (p < end) ++p;  // closing quote
      return true;
    }
    if (std::strncmp(p, "true", 4) == 0) {
      p += 4; out->type = Json::Bool; out->boolean = true; return true;
    }
    if (std::strncmp(p, "false", 5) == 0) {
      p += 5; out->type = Json::Bool; out->boolean = false; return true;
    }
    if (std::strncmp(p, "null", 4) == 0) {
      p += 4; out->type = Json::Null; return true;
    }
    char* num_end = nullptr;
    out->num = std::strtod(p, &num_end);
    if (num_end == p) return false;
    p = num_end;
    out->type = Json::Num;
    return true;
  }
};

bool ParseJson(const std::string& text, Json* out) {
  JsonParser parser{text.data(), text.data() + text.size()};
  return parser.Parse(out);
}

// Unwrap {"Ok": v} / {"Err": e}; returns false on Err.
bool UnwrapOk(const Json& value, const Json** out) {
  if (value.type == Json::Obj && value.obj.size() == 1) {
    if (const Json* ok = value.Find("Ok")) {
      *out = ok;
      return true;
    }
    if (value.Find("Err") != nullptr) return false;
  }
  *out = &value;
  return true;
}

struct GephExit {
  std::string country;
  std::string city;
  double load = 0;
  std::string category = "core";
  std::set<std::string> levels;
  bool Allows(bool plus) const {
    return levels.empty() || levels.count(plus ? "Plus" : "Free") > 0;
  }
};

// net_status: {exits: {key: [pubkey, ExitDescriptor, ExitMetadata]}}
std::vector<GephExit> ParseExits(const Json& net_status) {
  std::vector<GephExit> out;
  const Json* exits = net_status.Find("exits");
  if (exits == nullptr || exits->type != Json::Obj) return out;
  for (const auto& kv : exits->obj) {
    const Json& tuple = kv.second;
    if (tuple.type != Json::Arr || tuple.arr.size() < 2) continue;
    const Json& desc = tuple.arr[1];
    GephExit exit;
    if (const Json* c = desc.Find("country")) exit.country = Upper(c->StrOr());
    if (const Json* c = desc.Find("city")) exit.city = c->StrOr();
    if (const Json* l = desc.Find("load")) {
      exit.load = l->type == Json::Num ? l->num : 0;
    }
    if (tuple.arr.size() >= 3) {
      const Json& meta = tuple.arr[2];
      if (const Json* cat = meta.Find("category")) {
        exit.category = cat->StrOr("core");
        if (exit.category.empty()) exit.category = "core";
      }
      if (const Json* levels = meta.Find("allowed_levels")) {
        if (levels->type == Json::Arr) {
          for (const Json& level : levels->arr) {
            if (!level.StrOr().empty()) exit.levels.insert(level.StrOr());
          }
        }
      }
    }
    if (exit.country.size() == 2) out.push_back(exit);
  }
  return out;
}

// ---- control protocol (newline JSON-RPC over loopback TCP) ---------
bool SendAllSock(SOCKET s, const std::string& data) {
  size_t sent = 0;
  while (sent < data.size()) {
    int n = ::send(s, data.data() + sent,
                   static_cast<int>(data.size() - sent), 0);
    if (n <= 0) return false;
    sent += static_cast<size_t>(n);
  }
  return true;
}

SOCKET ConnectLoopback(int port, int timeout_ms) {
  SOCKET sock = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  if (sock == INVALID_SOCKET) return INVALID_SOCKET;
  DWORD tv = static_cast<DWORD>(timeout_ms);
  ::setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO,
               reinterpret_cast<const char*>(&tv), sizeof(tv));
  ::setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO,
               reinterpret_cast<const char*>(&tv), sizeof(tv));
  sockaddr_in addr{};
  addr.sin_family = AF_INET;
  addr.sin_port = htons(static_cast<u_short>(port));
  ::inet_pton(AF_INET, "127.0.0.1", &addr.sin_addr);
  if (::connect(sock, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) != 0) {
    ::closesocket(sock);
    return INVALID_SOCKET;
  }
  return sock;
}

struct Control {
  int port = -1;
  bool Reachable() const {
    SOCKET s = ConnectLoopback(port, 1000);
    if (s == INVALID_SOCKET) return false;
    ::closesocket(s);
    return true;
  }
  // Returns parsed `result`; throws EngineError on transport/RPC error.
  Json Call(const std::string& method, const std::string& params_json,
            int timeout_ms = 15000) const {
    SOCKET sock = ConnectLoopback(port, timeout_ms);
    if (sock == INVALID_SOCKET) {
      throw EngineError{"START_FAILED", "Geph control port unreachable"};
    }
    struct Guard {
      SOCKET s;
      ~Guard() { ::closesocket(s); }
    } guard{sock};
    std::string request = "{\"jsonrpc\":\"2.0\",\"method\":\"" + method +
                          "\",\"params\":" + params_json + ",\"id\":1}\n";
    if (!SendAllSock(sock, request)) {
      throw EngineError{"START_FAILED", "Geph control write failed"};
    }
    std::string data;
    char buffer[65536];
    while (data.find('\n') == std::string::npos) {
      int n = ::recv(sock, buffer, sizeof(buffer), 0);
      if (n <= 0) {
        throw EngineError{"START_FAILED",
                          "Geph closed the control connection"};
      }
      data.append(buffer, static_cast<size_t>(n));
      if (data.size() > 16 * 1024 * 1024) {
        throw EngineError{"START_FAILED", "Geph control answer too large"};
      }
    }
    Json answer;
    if (!ParseJson(data.substr(0, data.find('\n')), &answer)) {
      throw EngineError{"START_FAILED", "Geph control answer not JSON"};
    }
    if (const Json* error = answer.Find("error")) {
      if (error->type == Json::Obj) {
        std::string msg = "error";
        if (const Json* m = error->Find("message")) msg = m->StrOr(msg);
        throw EngineError{"START_FAILED", "Geph: " + SanitizeLine(msg)};
      }
    }
    const Json* result = answer.Find("result");
    return result != nullptr ? *result : Json{};
  }
  Json CallOk(const std::string& method, const std::string& params_json,
              int timeout_ms = 15000) const {
    Json raw = Call(method, params_json, timeout_ms);
    const Json* unwrapped = nullptr;
    if (!UnwrapOk(raw, &unwrapped)) {
      throw EngineError{"START_FAILED", "Geph broker error"};
    }
    return *unwrapped;
  }
  void Stop() const {
    try {
      Call("stop", "[]", 2000);
    } catch (...) {
    }
  }
};

// ---- account secret: DPAPI, never plaintext/logged ------------------
std::filesystem::path GephDir() {
  return std::filesystem::path(
      detail::LocalAppDataSubdir(L"geph", "Geph"));
}

std::string ReadSecret() {
  std::ifstream in(GephDir() / "geph-account.bin", std::ios::binary);
  if (!in) return "";
  std::string bytes((std::istreambuf_iterator<char>(in)),
                    std::istreambuf_iterator<char>());
  if (bytes.empty()) return "";
  DATA_BLOB input{static_cast<DWORD>(bytes.size()),
                  reinterpret_cast<BYTE*>(bytes.data())};
  DATA_BLOB output{};
  if (!::CryptUnprotectData(&input, nullptr, nullptr, nullptr, nullptr, 0,
                            &output)) {
    return "";
  }
  std::string secret(reinterpret_cast<char*>(output.pbData), output.cbData);
  ::LocalFree(output.pbData);
  std::string digits;
  for (char c : secret) {
    if (std::isdigit(static_cast<unsigned char>(c))) digits += c;
  }
  return digits.size() >= 16 && digits.size() <= 40 ? digits : "";
}

void SaveSecret(const std::string& secret) {
  DATA_BLOB input{static_cast<DWORD>(secret.size()),
                  reinterpret_cast<BYTE*>(const_cast<char*>(secret.data()))};
  DATA_BLOB output{};
  if (!::CryptProtectData(&input, L"TipsTopNetwork Geph", nullptr, nullptr,
                          nullptr, 0, &output)) {
    throw EngineError{"START_FAILED",
                      "could not encrypt the Geph account (DPAPI)"};
  }
  std::ofstream out(GephDir() / "geph-account.bin",
                    std::ios::binary | std::ios::trunc);
  out.write(reinterpret_cast<char*>(output.pbData), output.cbData);
  ::LocalFree(output.pbData);
  if (!out) {
    throw EngineError{"START_FAILED", "could not save the Geph account"};
  }
}

std::string CacheTag(const std::string& secret) {
  // FNV-1a hex; only names the per-account cache file.
  uint64_t hash = 1469598103934665603ull;
  for (char c : (secret.empty() ? std::string("anon") : secret)) {
    hash ^= static_cast<unsigned char>(c);
    hash *= 1099511628211ull;
  }
  char buf[32];
  std::snprintf(buf, sizeof(buf), "%016llx",
                static_cast<unsigned long long>(hash));
  return buf;
}

// Config JSON. Broker routes/keys verbatim from geph5-app
// default-config.yaml at geph5-client-v0.5.5; Config is
// deny_unknown_fields upstream, so only its fields are written.
std::string BuildConfig(const std::string& secret, const std::string& exit,
                        bool dry_run, int socks_port, int control_port,
                        const std::string& cache_file) {
  std::string constraint = "\"auto\"";
  if (!exit.empty()) {
    size_t bar = exit.find('|');
    if (bar != std::string::npos) {
      constraint = "{\"country_city\":[\"" +
                   detail::JsonEscape(Upper(exit.substr(0, bar))) + "\",\"" +
                   detail::JsonEscape(exit.substr(bar + 1)) + "\"]}";
    } else {
      constraint =
          "{\"country\":\"" + detail::JsonEscape(Upper(exit)) + "\"}";
    }
  }
  std::ostringstream cfg;
  cfg << "{"
      << "\"socks5_listen\":"
      << (socks_port > 0 ? "\"127.0.0.1:" + std::to_string(socks_port) + "\""
                         : "null")
      << ",\"http_proxy_listen\":null,\"pac_listen\":null"
      << ",\"control_listen\":\"127.0.0.1:" << control_port << "\""
      << ",\"control_listen_unix\":null"
      << ",\"exit_constraint\":" << constraint
      << ",\"allow_direct\":" << (dry_run ? "false" : "true")
      << ",\"cache\":\"" << detail::JsonEscape(cache_file) << "\""
      << ",\"broker\":{\"priority_race\":{"
      << "\"1500\":{\"aws_lambda\":{\"function_name\":\"geph-lambda-bouncer\","
         "\"region\":\"us-east-1\",\"obfs_key\":"
         "\"855MJGAMB58MCPJBB97NADJ36D64WM2T:"
         "C4TN2M1H68VNMRVCCH57GDV2C5VN6V3RB8QMWP235D0P4RT2ACV7GVTRCHX3EC37\"}}"
      << ",\"1000\":{\"fronted\":{\"front\":\"https://gcore.com/\","
         "\"host\":\"broker-gcore.geph.io\"}}"
      << ",\"0\":{\"fronted\":{\"front\":\"https://fonts.bunny.net/\","
         "\"host\":\"geph-broker-d5ff98b7.b-cdn.net\"}}"
      << ",\"500\":{\"fronted\":{\"front\":\"https://www.cdn77.com/\","
         "\"host\":\"1826209743.rsc.cdn77.org\"}}"
      << "}}"
      << ",\"tunneled_broker\":{\"direct\":\"https://broker.geph.io\"}"
      << ",\"broker_keys\":{"
      << "\"master\":\"88c1d2d4197bed815b01a22cadfc6c35aa246dddb553682037a118aebfaa3954\""
      << ",\"mizaru_free\":\"0558216cbab7a9c46f298f4c26e171add9af87d0694988b8a8fe52ee932aa754\""
      << ",\"mizaru_plus\":\"cf6f58868c6d9459b3a63bc2bd86165631b3e916bad7f62b578cd9614e0bcb3b\""
      << ",\"mizaru_bw\":\"3082010a0282010100d0ae53a794ea37bf2e100cb3a872177ec6c11e8375fdcbf92960ce0293465674eb1426a1841b7622a58979a5ff3f8aa2301a621545e9b90bb39d1a6bfda19d6ca1aae74a3192ddfd2b9558eb652c3c2c22f42bdde272852fb67d93cae5846213512c474bf799844aee019bf718f6fa64223be06364459fc8dec66796b141d450d730c4fffe1cac7df8f05591560afa44bcf274f6c0e2303b39c21ab09d19b459ee594512b8341f3d407c026e2509f42c6d89f82f6a3a36fd5c05ad423cd99ad39089403eb9122ea60ef6648afff65438e8e26ce41fa55b9b18741965c77a627bae947bd38fc345e9adab42d6c458f6e194e4232cfd3f04924d5a5e932fe769610203010001\""
      << "}"
      << ",\"port_forward\":[],\"spoof_dns\":false,\"passthrough_china\":false"
      << ",\"allow_lan\":true"
      << ",\"dry_run\":" << (dry_run ? "true" : "false")
      << ",\"credentials\":{\"secret\":\"" << detail::JsonEscape(secret)
      << "\"}"
      << ",\"sess_metadata\":{\"filter\":{\"nsfw\":false,\"ads\":false}}"
      << ",\"task_limit\":null}";
  return cfg.str();
}

void Progress(const std::string& detail) {
  EmitEngineProgress("geph", detail);
}

}  // namespace

std::string GephEngine::ProcessState::Tail() {
  std::lock_guard<std::mutex> guard(lines_mutex);
  std::string out;
  size_t start = lines.size() > 3 ? lines.size() - 3 : 0;
  for (size_t i = start; i < lines.size(); ++i) {
    if (!out.empty()) out += " | ";
    out += lines[i];
  }
  return out.substr(0, 300);
}

GephEngine::~GephEngine() { StopInternal(); }

std::unique_ptr<GephEngine::ProcessState> GephEngine::Launch(
    const std::string& secret, const std::string& exit, bool dry_run,
    int socks_port, const std::string& tag) {
  std::filesystem::path exe =
      std::filesystem::path(detail::ExeDir()) / "geph5-client.exe";
  if (!detail::FileExists(exe.wstring())) {
    throw EngineError{"START_FAILED",
                      "geph5-client.exe is not packaged next to the app (" +
                          exe.string() + ")"};
  }
  auto state = std::make_unique<ProcessState>();
  state->control_port = detail::FreeLoopbackPort();
  std::filesystem::path dir = GephDir();
  // Query and tunnel must not share the SQLite cache file.
  std::string cache =
      (dir / (dry_run ? "cache-query" : "cache-" + CacheTag(secret)))
          .string();
  std::replace(cache.begin(), cache.end(), '\\', '/');
  std::string config = BuildConfig(secret, exit, dry_run, socks_port,
                                   state->control_port, cache);
  std::filesystem::path config_file = dir / ("config-" + tag + ".json");
  detail::WriteFileAtomically(config_file.wstring(), config, "Geph");
  state->config_file = config_file.wstring();
  std::wstring command = detail::QuoteArg(exe.wstring()) + L" --config " +
                         detail::QuoteArg(config_file.wstring());
  detail::SpawnedProcess child =
      detail::SpawnWithPipes(exe.wstring(), command, "START_FAILED", "Geph");
  state->process = child.process;
  state->stdin_write = child.stdin_write;
  state->stdout_read = child.stdout_read;
  HANDLE out = child.stdout_read;
  ProcessState* raw = state.get();
  state->reader = std::thread([raw, out, secret]() {
    std::string pending;
    char buffer[4096];
    DWORD read = 0;
    while (!raw->reader_stop.load() &&
           ::ReadFile(out, buffer, sizeof(buffer), &read, nullptr) &&
           read > 0) {
      pending.append(buffer, read);
      size_t pos;
      while ((pos = pending.find('\n')) != std::string::npos) {
        std::string line = detail::Trim(pending.substr(0, pos));
        pending.erase(0, pos + 1);
        if (line.empty()) continue;
        if (!secret.empty() && line.find(secret) != std::string::npos) {
          continue;  // never keep a line carrying the account secret
        }
        std::lock_guard<std::mutex> guard(raw->lines_mutex);
        raw->lines.push_back(SanitizeLine(line));
        if (raw->lines.size() > 40) raw->lines.erase(raw->lines.begin());
      }
    }
  });
  return state;
}

void GephEngine::StopProcess(ProcessState* state) {
  if (state == nullptr) return;
  if (!state->config_file.empty()) {
    ::DeleteFileW(state->config_file.c_str());
    state->config_file.clear();
  }
  Control{state->control_port}.Stop();
  if (state->process != nullptr &&
      ::WaitForSingleObject(state->process, 1500) == WAIT_TIMEOUT) {
    ::TerminateProcess(state->process, 1);
    ::WaitForSingleObject(state->process, 2000);
  }
  state->reader_stop = true;
  if (state->stdout_read != nullptr) ::CloseHandle(state->stdout_read);
  if (state->reader.joinable()) state->reader.join();
  if (state->stdin_write != nullptr) ::CloseHandle(state->stdin_write);
  if (state->process != nullptr) ::CloseHandle(state->process);
  state->process = nullptr;
  state->stdin_write = nullptr;
  state->stdout_read = nullptr;
}

namespace {
Control AwaitControl(GephEngine::ProcessState* state, int64_t deadline,
                     const std::atomic<bool>& cancelled) {
  Control control{state->control_port};
  int64_t limit = std::min(deadline, NowMs() + 30000);
  while (NowMs() < limit) {
    if (cancelled.load()) {
      throw EngineError{"CANCELLED", "Geph start cancelled"};
    }
    if (::WaitForSingleObject(state->process, 0) != WAIT_TIMEOUT) {
      throw EngineError{"START_FAILED",
                        "Geph exited during startup: " + state->Tail()};
    }
    if (control.Reachable()) {
      // Core has read its config; the file carries the account
      // secret, so it does not stay on disk while running.
      if (!state->config_file.empty()) {
        ::DeleteFileW(state->config_file.c_str());
        state->config_file.clear();
      }
      return control;
    }
    ::Sleep(250);
  }
  throw EngineError{"START_FAILED",
                    "Geph control port did not come up: " + state->Tail()};
}
}  // namespace

EncodableMap GephEngine::Scan(const std::string* lock, int64_t timeout_ms,
                              const std::atomic<bool>& cancelled) {
  std::lock_guard<std::mutex> start_guard(start_mutex_);
  {
    std::lock_guard<std::mutex> guard(mutex_);
    lock_ = lock != nullptr ? Upper(*lock) : "";
  }
  int64_t deadline = NowMs() + timeout_ms;
  std::string secret = ReadSecret();
  auto query = Launch(secret, "", true, -1, "query");
  struct QueryGuard {
    GephEngine* self;
    ProcessState* state;
    ~QueryGuard() { self->StopProcess(state); }
  } query_guard{this, query.get()};
  Control control = AwaitControl(query.get(), deadline, cancelled);
  if (secret.empty()) {
    Progress("creating free Geph account (first time, proof of work)");
    Json index_json = control.CallOk("start_registration", "[]", 30000);
    int64_t index = index_json.type == Json::Num
                        ? static_cast<int64_t>(index_json.num)
                        : -1;
    if (index < 0) {
      throw EngineError{"START_FAILED",
                        "Geph returned no registration index"};
    }
    int last_percent = -1;
    while (NowMs() < deadline) {
      if (cancelled.load()) {
        throw EngineError{"CANCELLED", "Geph account creation cancelled"};
      }
      Json poll = control.CallOk(
          "poll_registration", "[" + std::to_string(index) + "]", 10000);
      double fraction = 0;
      if (const Json* p = poll.Find("progress")) {
        fraction = p->type == Json::Num ? p->num : 0;
      }
      int percent = static_cast<int>(
          std::clamp(fraction, 0.0, 1.0) * 100);
      if (percent != last_percent) {
        last_percent = percent;
        Progress("free account proof of work " +
                 std::to_string(percent) + "%");
      }
      if (const Json* s = poll.Find("secret")) {
        std::string digits;
        for (char c : s->StrOr()) {
          if (std::isdigit(static_cast<unsigned char>(c))) digits += c;
        }
        if (digits.size() >= 16 && digits.size() <= 40) {
          secret = digits;
          break;
        }
        if (!s->StrOr().empty()) {
          throw EngineError{"START_FAILED",
                            "Geph returned a bad account code"};
        }
      }
      ::Sleep(1500);
    }
    if (secret.empty()) {
      throw EngineError{
          "TIMEOUT",
          "Geph free-account proof of work did not finish in time"};
    }
    SaveSecret(secret);
    Progress("free Geph account ready");
  }
  bool plus = false;
  try {
    Json info = control.CallOk(
        "broker_rpc",
        "[\"get_user_info_by_cred\",[{\"secret\":\"" +
            detail::JsonEscape(secret) + "\"}]]",
        20000);
    if (const Json* expires = info.Find("plus_expires_unix")) {
      plus = expires->type == Json::Num &&
             expires->num > static_cast<double>(std::time(nullptr));
    }
  } catch (...) {
    plus = false;  // unknown level = free (never claim Plus exits)
  }
  Progress(std::string("Geph account level=") + (plus ? "Plus" : "Free") +
           "; scanning exits");
  Json net_status = control.CallOk("net_status", "[]", 20000);
  std::vector<GephExit> exits = ParseExits(net_status);
  if (exits.empty()) {
    throw EngineError{"START_FAILED", "Geph net_status listed no exits"};
  }
  std::vector<GephExit> allowed;
  for (const auto& exit : exits) {
    if (exit.Allows(plus)) allowed.push_back(exit);
  }
  std::vector<GephExit> by_load = allowed;
  std::sort(by_load.begin(), by_load.end(),
            [](const GephExit& a, const GephExit& b) {
              return a.load < b.load;
            });
  for (size_t i = 0; i < by_load.size() && i < 6; ++i) {
    char load[32];
    std::snprintf(load, sizeof(load), "%.2f", by_load[i].load);
    Progress("exit " + by_load[i].country + "/" +
             (by_load[i].city.empty() ? "-" : by_load[i].city) +
             " load=" + load + " category=" + by_load[i].category);
  }
  std::set<std::string> countries;
  for (const auto& exit : allowed) countries.insert(exit.country);
  std::string country_list;
  for (const auto& c : countries) {
    if (!country_list.empty()) country_list += ",";
    country_list += c;
  }
  Progress("exits=" + std::to_string(exits.size()) +
           " allowed=" + std::to_string(allowed.size()) +
           " countries=" + country_list);
  std::string wanted;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    wanted = lock_;
  }
  std::vector<GephExit> pool;
  for (const auto& exit : allowed) {
    if (wanted.empty() || exit.country == wanted) pool.push_back(exit);
  }
  EncodableMap map;
  map[EncodableValue("checked")] =
      EncodableValue(static_cast<int64_t>(exits.size()));
  map[EncodableValue("total")] =
      EncodableValue(static_cast<int64_t>(exits.size()));
  if (pool.empty()) {
    Progress("Geph has no allowed exit in " +
             (wanted.empty() ? std::string("any country") : wanted) +
             " for this account; rejected before start");
    map[EncodableValue("accepted")] = EncodableValue(int64_t{0});
    map[EncodableValue("selected")] = EncodableValue();
    map[EncodableValue("detail")] = EncodableValue(
        "no allowed Geph exit in " +
        (wanted.empty() ? std::string("any country") : wanted));
    return map;
  }
  std::sort(pool.begin(), pool.end(),
            [](const GephExit& a, const GephExit& b) {
              int rank_a = a.category == "core" ? 0 : 1;
              int rank_b = b.category == "core" ? 0 : 1;
              if (rank_a != rank_b) return rank_a < rank_b;
              return a.load < b.load;
            });
  const GephExit& best = pool.front();
  std::string selected =
      best.city.empty() ? best.country : best.country + "|" + best.city;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    selected_exit_ = selected;
  }
  char load[32];
  std::snprintf(load, sizeof(load), "%.2f", best.load);
  Progress("selected exit " + best.country + "/" +
           (best.city.empty() ? "-" : best.city) + " load=" + load);
  map[EncodableValue("accepted")] = EncodableValue(static_cast<int64_t>(
      std::min(pool.size(), exits.size())));
  map[EncodableValue("selected")] = EncodableValue(selected);
  map[EncodableValue("detail")] = EncodableValue(
      "geph exits=" + std::to_string(exits.size()) +
      " allowed=" + std::to_string(allowed.size()) + " selected=" +
      best.country + "/" + best.city + " load=" + load);
  return map;
}

void GephEngine::Start(const std::string* selected, const std::string* lock,
                       int64_t timeout_ms,
                       const std::atomic<bool>& cancelled) {
  std::lock_guard<std::mutex> start_guard(start_mutex_);
  {
    std::lock_guard<std::mutex> guard(mutex_);
    if (running_ && tunnel_ != nullptr &&
        ::WaitForSingleObject(tunnel_->process, 0) == WAIT_TIMEOUT) {
      return;
    }
    if (lock != nullptr) lock_ = Upper(*lock);
  }
  StopInternal();
  std::string secret = ReadSecret();
  if (secret.empty()) {
    throw EngineError{
        "START_FAILED",
        "no Geph account yet; scan must run first (it creates the free "
        "account)"};
  }
  std::string exit;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    exit = selected != nullptr && !selected->empty() ? *selected
                                                      : selected_exit_;
    socks_port_ = detail::FreeLoopbackPort();
  }
  int socks_port;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    socks_port = socks_port_;
  }
  Progress("starting Geph exit=" + (exit.empty() ? "auto" : exit));
  auto tunnel = Launch(secret, exit, false, socks_port, "tunnel");
  int64_t deadline = NowMs() + timeout_ms;
  try {
    Control control = AwaitControl(tunnel.get(), deadline, cancelled);
    std::string last_state;
    bool connected = false;
    while (NowMs() < deadline) {
      if (cancelled.load()) {
        throw EngineError{"CANCELLED", "Geph start cancelled"};
      }
      if (::WaitForSingleObject(tunnel->process, 0) != WAIT_TIMEOUT) {
        throw EngineError{"START_FAILED",
                          "Geph exited during start: " + tunnel->Tail()};
      }
      try {
        Json info = control.CallOk("conn_info", "[]", 4000);
        std::string state;
        if (const Json* s = info.Find("state")) state = s->StrOr();
        if (!state.empty() && state != last_state) {
          last_state = state;
          Progress("Geph session state=" + state);
        }
        const Json* sessions = info.Find("sessions");
        if (state == "Connected" && sessions != nullptr &&
            sessions->type == Json::Arr && !sessions->arr.empty()) {
          const Json& session = sessions->arr.front();
          std::string country, city, protocol;
          double load = 0;
          if (const Json* e = session.Find("exit")) {
            if (const Json* c = e->Find("country")) country = Upper(c->StrOr());
            if (const Json* c = e->Find("city")) city = c->StrOr();
            if (const Json* l = e->Find("load")) {
              load = l->type == Json::Num ? l->num : 0;
            }
          }
          if (const Json* p = session.Find("protocol")) {
            protocol = p->StrOr();
          }
          char load_text[32];
          std::snprintf(load_text, sizeof(load_text), "%.2f", load);
          Progress("Geph session connected exit=" + country + "/" + city +
                   " protocol=" + protocol + " load=" + load_text);
          connected = true;
          break;
        }
      } catch (const EngineError&) {
        // conn_info may not answer until the session machinery is up.
      }
      ::Sleep(500);
    }
    if (!connected) {
      throw EngineError{"START_FAILED",
                        "Geph did not open a session in time (state=" +
                            last_state + ")"};
    }
    if (!detail::SocksGreetingOk(socks_port)) {
      throw EngineError{"START_FAILED",
                        "Geph session up but SOCKS 127.0.0.1:" +
                            std::to_string(socks_port) + " does not answer"};
    }
  } catch (...) {
    StopProcess(tunnel.get());
    throw;
  }
  std::lock_guard<std::mutex> guard(mutex_);
  tunnel_ = std::move(tunnel);
  running_ = true;
  have_trace_ = false;
}

int64_t GephEngine::ProbeTraffic(int64_t timeout_ms,
                                 const std::atomic<bool>& cancelled) {
  int port;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    port = socks_port_;
  }
  auto trace = detail::FetchTraceViaSocks(port, timeout_ms, cancelled,
                                          "START_FAILED", "Geph");
  std::lock_guard<std::mutex> guard(mutex_);
  last_ip_ = trace.ip;
  last_country_ = trace.country;
  have_trace_ = true;
  return trace.ping_ms;
}

EncodableMap GephEngine::ProveExit(int64_t timeout_ms,
                                   const std::atomic<bool>& cancelled) {
  {
    std::lock_guard<std::mutex> guard(mutex_);
    if (have_trace_ && !last_country_.empty() && last_country_ != "T1") {
      EncodableMap map;
      map[EncodableValue("ip")] = EncodableValue(last_ip_);
      map[EncodableValue("country")] = EncodableValue(last_country_);
      return map;
    }
  }
  int port;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    port = socks_port_;
  }
  auto trace = detail::FetchTraceViaSocks(port, timeout_ms, cancelled,
                                          "START_FAILED", "Geph");
  Progress("exit proof through Geph SOCKS loc=" +
           (trace.country.empty() ? "missing" : trace.country));
  std::lock_guard<std::mutex> guard(mutex_);
  last_ip_ = trace.ip;
  last_country_ = trace.country;
  have_trace_ = true;
  EncodableMap map;
  map[EncodableValue("ip")] = EncodableValue(trace.ip);
  map[EncodableValue("country")] = EncodableValue(trace.country);
  return map;
}

void GephEngine::StartTun(int64_t mtu, const std::vector<std::string>&,
                          int64_t timeout_ms,
                          const std::atomic<bool>& cancelled) {
  int port;
  bool running;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    port = socks_port_;
    running = running_;
  }
  if (!running || port <= 0) {
    throw EngineError{"TUN_FAILED",
                      "Geph core is not running; TUN has nowhere to forward"};
  }
  tun_.Start(port, mtu, timeout_ms, cancelled);
}

void GephEngine::Stop() { StopInternal(); }

void GephEngine::StopInternal() {
  tun_.Stop();
  std::unique_ptr<ProcessState> tunnel;
  {
    std::lock_guard<std::mutex> guard(mutex_);
    tunnel = std::move(tunnel_);
    running_ = false;
    socks_port_ = -1;
    have_trace_ = false;
  }
  if (tunnel != nullptr) StopProcess(tunnel.get());
}

}  // namespace tipstopnetwork
