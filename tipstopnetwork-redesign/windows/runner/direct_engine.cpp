#include "direct_engine.h"

#include <ws2tcpip.h>
#include <wincrypt.h>
#define SECURITY_WIN32
#include <security.h>
#include <schannel.h>

#include <algorithm>
#include <chrono>
#include <cctype>
#include <cstdio>
#include <cstring>
#include <future>
#include <utility>

#pragma comment(lib, "ws2_32.lib")
#pragma comment(lib, "secur32.lib")
#pragma comment(lib, "crypt32.lib")

namespace tipstopnetwork {
namespace {

using Clock = std::chrono::steady_clock;

constexpr const char* kHelperExe = "uac-direct.exe";
constexpr const char* kTunHelperExe = "tipstopnetwork_tun_helper.exe";
// Same defaults as the current Windows app (direct/store.py):
// scan_mode "turbo" (visible scan already ran; avoid duplicate internal range scan), DEFAULT_H2_SNI, api_camo "auto".
constexpr const char* kDefaultScanMode = "turbo";
constexpr int64_t kContractTimeoutMs = 4000;
constexpr DWORD kStopWaitMs = 2000;

}  // namespace

namespace detail {

using Clock = std::chrono::steady_clock;

void EnsureWinsock() {
  static std::once_flag once;
  std::call_once(once, [] {
    WSADATA wsa{};
    ::WSAStartup(MAKEWORD(2, 2), &wsa);  // process-lifetime; no cleanup
  });
}

std::string WideToUtf8(const std::wstring& wide) {
  if (wide.empty()) return "";
  int n = ::WideCharToMultiByte(CP_UTF8, 0, wide.data(),
                                static_cast<int>(wide.size()), nullptr, 0,
                                nullptr, nullptr);
  std::string out(static_cast<size_t>(n), '\0');
  ::WideCharToMultiByte(CP_UTF8, 0, wide.data(),
                        static_cast<int>(wide.size()), out.data(), n,
                        nullptr, nullptr);
  return out;
}

std::wstring Utf8ToWide(const std::string& utf8) {
  if (utf8.empty()) return L"";
  int n = ::MultiByteToWideChar(CP_UTF8, 0, utf8.data(),
                                static_cast<int>(utf8.size()), nullptr, 0);
  std::wstring out(static_cast<size_t>(n), L'\0');
  ::MultiByteToWideChar(CP_UTF8, 0, utf8.data(),
                        static_cast<int>(utf8.size()), out.data(), n);
  return out;
}

// Directory of the runner executable (where helpers must live).
std::wstring ExeDir() {
  wchar_t buf[MAX_PATH * 4];
  DWORD n = ::GetModuleFileNameW(nullptr, buf, ARRAYSIZE(buf));
  std::wstring path(buf, n);
  size_t slash = path.find_last_of(L"\\/");
  return slash == std::wstring::npos ? L"." : path.substr(0, slash);
}

bool FileExists(const std::wstring& path) {
  DWORD attrs = ::GetFileAttributesW(path.c_str());
  return attrs != INVALID_FILE_ATTRIBUTES &&
         (attrs & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

std::string JsonEscape(const std::string& s) {
  std::string out;
  for (char c : s) {
    switch (c) {
      case '"': out += "\\\""; break;
      case '\\': out += "\\\\"; break;
      case '\n': out += "\\n"; break;
      case '\r': out += "\\r"; break;
      case '\t': out += "\\t"; break;
      default:
        if (static_cast<unsigned char>(c) < 0x20) {
          char tmp[8];
          std::snprintf(tmp, sizeof(tmp), "\\u%04x", c);
          out += tmp;
        } else {
          out += c;
        }
    }
  }
  return out;
}

// Minimal JSON string-field extractor for helper event lines:
// finds "key" : "..." and unescapes. Enough for the flat event and
// response objects of both helper contracts; not a general parser.
bool JsonStringField(const std::string& json, const std::string& key,
                     std::string* out) {
  std::string needle = "\"" + key + "\"";
  size_t pos = json.find(needle);
  if (pos == std::string::npos) return false;
  pos = json.find(':', pos + needle.size());
  if (pos == std::string::npos) return false;
  ++pos;
  while (pos < json.size() && std::isspace(static_cast<unsigned char>(json[pos]))) ++pos;
  if (pos >= json.size() || json[pos] != '"') return false;
  ++pos;
  std::string value;
  while (pos < json.size()) {
    char c = json[pos++];
    if (c == '"') {
      *out = value;
      return true;
    }
    if (c == '\\' && pos < json.size()) {
      char e = json[pos++];
      switch (e) {
        case 'n': value += '\n'; break;
        case 'r': value += '\r'; break;
        case 't': value += '\t'; break;
        case 'b': value += '\b'; break;
        case 'f': value += '\f'; break;
        case '/': value += '/'; break;
        case '\\': value += '\\'; break;
        case '"': value += '"'; break;
        case 'u': {
          if (pos + 4 > json.size()) return false;
          unsigned cp = 0;
          for (int i = 0; i < 4; ++i) {
            char h = json[pos++];
            cp <<= 4;
            if (h >= '0' && h <= '9') cp += static_cast<unsigned>(h - '0');
            else if (h >= 'a' && h <= 'f') cp += static_cast<unsigned>(h - 'a' + 10);
            else if (h >= 'A' && h <= 'F') cp += static_cast<unsigned>(h - 'A' + 10);
            else return false;
          }
          // BMP -> UTF-8 (surrogate pairs collapse to the raw unit;
          // helper log text does not depend on astral characters).
          if (cp < 0x80) {
            value += static_cast<char>(cp);
          } else if (cp < 0x800) {
            value += static_cast<char>(0xC0 | (cp >> 6));
            value += static_cast<char>(0x80 | (cp & 0x3F));
          } else {
            value += static_cast<char>(0xE0 | (cp >> 12));
            value += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            value += static_cast<char>(0x80 | (cp & 0x3F));
          }
          break;
        }
        default: value += e; break;
      }
    } else {
      value += c;
    }
  }
  return false;
}

bool JsonIntField(const std::string& json, const std::string& key,
                  int64_t* out) {
  std::string needle = "\"" + key + "\"";
  size_t pos = json.find(needle);
  if (pos == std::string::npos) return false;
  pos = json.find(':', pos + needle.size());
  if (pos == std::string::npos) return false;
  ++pos;
  while (pos < json.size() &&
         std::isspace(static_cast<unsigned char>(json[pos]))) {
    ++pos;
  }
  bool negative = false;
  if (pos < json.size() && json[pos] == '-') {
    negative = true;
    ++pos;
  }
  if (pos >= json.size() ||
      !std::isdigit(static_cast<unsigned char>(json[pos]))) {
    return false;
  }
  int64_t value = 0;
  while (pos < json.size() &&
         std::isdigit(static_cast<unsigned char>(json[pos]))) {
    value = value * 10 + (json[pos++] - '0');
  }
  *out = negative ? -value : value;
  return true;
}

std::string Trim(const std::string& s) {
  size_t b = s.find_first_not_of(" \t\r\n");
  if (b == std::string::npos) return "";
  size_t e = s.find_last_not_of(" \t\r\n");
  return s.substr(b, e - b + 1);
}

std::wstring QuoteArg(const std::wstring& arg) {
  return L"\"" + arg + L"\"";
}

// Spawn `exe` with a stdin pipe and a merged stdout/stderr pipe,
// no console window. Throws EngineError(error_code) on failure.
SpawnedProcess SpawnWithPipes(const std::wstring& exe,
                              const std::wstring& command_line,
                              const char* error_code,
                              const std::string& what) {
  SECURITY_ATTRIBUTES sa{};
  sa.nLength = sizeof(sa);
  sa.bInheritHandle = TRUE;
  HANDLE child_stdin_read = nullptr, parent_stdin_write = nullptr;
  HANDLE parent_stdout_read = nullptr, child_stdout_write = nullptr;
  auto fail = [&](const std::string& detail) -> SpawnedProcess {
    DWORD err = ::GetLastError();
    for (HANDLE h : {child_stdin_read, parent_stdin_write,
                     parent_stdout_read, child_stdout_write}) {
      if (h != nullptr) ::CloseHandle(h);
    }
    throw EngineError{error_code,
                      what + ": " + detail + " (Win32 error " +
                          std::to_string(err) + ")"};
  };
  if (!::CreatePipe(&child_stdin_read, &parent_stdin_write, &sa, 0)) {
    return fail("CreatePipe(stdin) failed");
  }
  if (!::CreatePipe(&parent_stdout_read, &child_stdout_write, &sa, 0)) {
    return fail("CreatePipe(stdout) failed");
  }
  // Parent ends must not leak into the child.
  ::SetHandleInformation(parent_stdin_write, HANDLE_FLAG_INHERIT, 0);
  ::SetHandleInformation(parent_stdout_read, HANDLE_FLAG_INHERIT, 0);

  STARTUPINFOW si{};
  si.cb = sizeof(si);
  si.dwFlags = STARTF_USESTDHANDLES;
  si.hStdInput = child_stdin_read;
  si.hStdOutput = child_stdout_write;
  si.hStdError = child_stdout_write;
  PROCESS_INFORMATION pi{};
  std::wstring cmd = command_line;  // CreateProcessW may modify it
  BOOL ok = ::CreateProcessW(exe.c_str(), cmd.data(), nullptr, nullptr,
                             TRUE, CREATE_NO_WINDOW, nullptr, nullptr,
                             &si, &pi);
  ::CloseHandle(child_stdin_read);
  ::CloseHandle(child_stdout_write);
  if (!ok) {
    // Handles already closed above must not be closed twice in fail().
    child_stdin_read = nullptr;
    child_stdout_write = nullptr;
    return fail("CreateProcess failed for " + WideToUtf8(exe));
  }
  ::CloseHandle(pi.hThread);
  return SpawnedProcess{pi.hProcess, parent_stdin_write,
                        parent_stdout_read};
}

}  // namespace detail

namespace {

using namespace detail;

// Read a pipe to EOF with a deadline (contract check). Returns false
// on timeout; the caller terminates the process.
bool ReadPipeToEof(HANDLE pipe, HANDLE process, int64_t timeout_ms,
                   std::string* out) {
  auto deadline = Clock::now() + std::chrono::milliseconds(timeout_ms);
  char buf[4096];
  for (;;) {
    DWORD available = 0;
    if (::PeekNamedPipe(pipe, nullptr, 0, nullptr, &available, nullptr) &&
        available > 0) {
      DWORD read = 0;
      if (::ReadFile(pipe, buf, std::min<DWORD>(available, sizeof(buf)),
                     &read, nullptr) &&
          read > 0) {
        out->append(buf, read);
        continue;
      }
    }
    if (::WaitForSingleObject(process, 0) == WAIT_OBJECT_0) {
      // Drain whatever is left, then done.
      for (;;) {
        DWORD read = 0;
        if (!::ReadFile(pipe, buf, sizeof(buf), &read, nullptr) ||
            read == 0) {
          break;
        }
        out->append(buf, read);
      }
      return true;
    }
    if (Clock::now() >= deadline) return false;
    ::Sleep(20);
  }
}

// `uac-direct.exe --direct-contract` must print exactly
// "direct-config/1 <64 lower-hex>" (carrier.py check_binary).
void VerifyDirectContract(const std::wstring& helper) {
  SpawnedProcess child = SpawnWithPipes(
      helper, QuoteArg(helper) + L" --direct-contract", "START_FAILED",
      "could not launch the Direct native helper for contract check");
  // Contract check takes no stdin input; EOF immediately.
  ::CloseHandle(child.stdin_write);
  std::string output;
  bool finished = ReadPipeToEof(child.stdout_read, child.process,
                                kContractTimeoutMs, &output);
  DWORD exit_code = STILL_ACTIVE;
  if (!finished) {
    ::TerminateProcess(child.process, 1);
  }
  ::WaitForSingleObject(child.process, kStopWaitMs);
  ::GetExitCodeProcess(child.process, &exit_code);
  ::CloseHandle(child.stdout_read);
  ::CloseHandle(child.process);

  std::string contract = Trim(output);
  const std::string prefix = "direct-config/1 ";
  bool shape_ok = contract.size() == prefix.size() + 64 &&
                  contract.compare(0, prefix.size(), prefix) == 0 &&
                  std::all_of(contract.begin() + prefix.size(),
                              contract.end(), [](char c) {
                                return (c >= '0' && c <= '9') ||
                                       (c >= 'a' && c <= 'f');
                              });
  if (!finished || exit_code != 0 || !shape_ok) {
    throw EngineError{
        "START_FAILED",
        "the Direct native helper at " + WideToUtf8(helper) +
            " has an incompatible configuration contract (expected "
            "'direct-config/1 <sha256>', got '" +
            contract.substr(0, 120) + "', exit " +
            std::to_string(exit_code) + ")"};
  }
}

}  // namespace

namespace detail {

// %LOCALAPPDATA%\TipsTopNetwork\<subdir>, created if needed.
std::wstring LocalAppDataSubdir(const std::wstring& subdir,
                                const std::string& label) {
  wchar_t buf[MAX_PATH * 4];
  DWORD n = ::GetEnvironmentVariableW(L"LOCALAPPDATA", buf, ARRAYSIZE(buf));
  if (n == 0 || n >= ARRAYSIZE(buf)) {
    throw EngineError{"START_FAILED",
                      "LOCALAPPDATA is not set; cannot place the " +
                          label + " helper config"};
  }
  std::wstring dir(buf, n);
  dir += L"\\TipsTopNetwork";
  ::CreateDirectoryW(dir.c_str(), nullptr);
  dir += L"\\" + subdir;
  if (!::CreateDirectoryW(dir.c_str(), nullptr) &&
      ::GetLastError() != ERROR_ALREADY_EXISTS) {
    throw EngineError{"START_FAILED",
                      "could not create " + label + " config directory " +
                          WideToUtf8(dir) + " (Win32 error " +
                          std::to_string(::GetLastError()) + ")"};
  }
  return dir;
}

void WriteFileAtomically(const std::wstring& path,
                         const std::string& content,
                         const std::string& label) {
  std::wstring tmp = path + L".tmp";
  HANDLE file = ::CreateFileW(tmp.c_str(), GENERIC_WRITE, 0, nullptr,
                              CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL,
                              nullptr);
  if (file == INVALID_HANDLE_VALUE) {
    throw EngineError{"START_FAILED",
                      "could not write " + label + " config " +
                          WideToUtf8(path) + " (Win32 error " +
                          std::to_string(::GetLastError()) + ")"};
  }
  DWORD written = 0;
  BOOL ok = ::WriteFile(file, content.data(),
                        static_cast<DWORD>(content.size()), &written,
                        nullptr);
  ::CloseHandle(file);
  if (!ok || written != content.size() ||
      !::MoveFileExW(tmp.c_str(), path.c_str(),
                     MOVEFILE_REPLACE_EXISTING)) {
    ::DeleteFileW(tmp.c_str());
    throw EngineError{"START_FAILED",
                      "could not write " + label + " config " +
                          WideToUtf8(path) + " (Win32 error " +
                          std::to_string(::GetLastError()) + ")"};
  }
}

int FreeLoopbackPort() {
  EnsureWinsock();
  SOCKET s = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  if (s == INVALID_SOCKET) return 0;
  sockaddr_in addr{};
  addr.sin_family = AF_INET;
  addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  addr.sin_port = 0;
  int port = 0;
  if (::bind(s, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) == 0) {
    int len = sizeof(addr);
    if (::getsockname(s, reinterpret_cast<sockaddr*>(&addr), &len) == 0) {
      port = ntohs(addr.sin_port);
    }
  }
  ::closesocket(s);
  return port;
}

// True when nothing listens on 127.0.0.1:port right now. Used to
// restart the outer core on its previous SOCKS port so a chained
// Psiphon upstream (socks5://127.0.0.1:<port>) survives the restart.
bool PortBindable(int port) {
  EnsureWinsock();
  SOCKET s = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  if (s == INVALID_SOCKET) return false;
  sockaddr_in addr{};
  addr.sin_family = AF_INET;
  addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  addr.sin_port = htons(static_cast<u_short>(port));
  bool ok = ::bind(s, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) == 0;
  ::closesocket(s);
  return ok;
}

// Connect with a bounded wait (non-blocking + select).
bool ConnectWithTimeout(SOCKET s, const sockaddr_in& addr,
                        int64_t timeout_ms) {
  u_long nonblocking = 1;
  ::ioctlsocket(s, FIONBIO, &nonblocking);
  int rc = ::connect(s, reinterpret_cast<const sockaddr*>(&addr),
                     sizeof(addr));
  bool ok = rc == 0;
  if (!ok && ::WSAGetLastError() == WSAEWOULDBLOCK) {
    fd_set write_set;
    FD_ZERO(&write_set);
    FD_SET(s, &write_set);
    timeval tv{};
    tv.tv_sec = static_cast<long>(timeout_ms / 1000);
    tv.tv_usec = static_cast<long>((timeout_ms % 1000) * 1000);
    if (::select(0, nullptr, &write_set, nullptr, &tv) > 0) {
      int err = 0;
      int len = sizeof(err);
      ok = ::getsockopt(s, SOL_SOCKET, SO_ERROR,
                        reinterpret_cast<char*>(&err), &len) == 0 &&
           err == 0;
    }
  }
  u_long blocking = 0;
  ::ioctlsocket(s, FIONBIO, &blocking);
  return ok;
}

sockaddr_in LoopbackAddr(int port) {
  sockaddr_in addr{};
  addr.sin_family = AF_INET;
  addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  addr.sin_port = htons(static_cast<u_short>(port));
  return addr;
}

// SOCKS5 no-auth greeting must answer 05 00 (carrier.py _socks_ready;
// the listener-PID check there has no cheap equivalent here — the
// port is freshly allocated by us and handed only to this helper).
bool SocksGreetingOk(int port) {
  EnsureWinsock();
  SOCKET s = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  if (s == INVALID_SOCKET) return false;
  bool ok = false;
  if (ConnectWithTimeout(s, LoopbackAddr(port), 250)) {
    DWORD timeout = 250;
    ::setsockopt(s, SOL_SOCKET, SO_RCVTIMEO,
                 reinterpret_cast<const char*>(&timeout), sizeof(timeout));
    ::setsockopt(s, SOL_SOCKET, SO_SNDTIMEO,
                 reinterpret_cast<const char*>(&timeout), sizeof(timeout));
    const char greeting[3] = {0x05, 0x01, 0x00};
    if (::send(s, greeting, sizeof(greeting), 0) == sizeof(greeting)) {
      char reply[2] = {0, 0};
      int got = 0;
      while (got < 2) {
        int n = ::recv(s, reply + got, 2 - got, 0);
        if (n <= 0) break;
        got += n;
      }
      ok = got == 2 && reply[0] == 0x05 && reply[1] == 0x00;
    }
  }
  ::closesocket(s);
  return ok;
}


// Real SOCKS5 CONNECT to 1.1.1.1:443 through the core; returns the
// reply code (0 = ok, -1 = no answer). Ready contract, same as
// Android (2026-12-18 device log): connected+greeting is NOT ready —
// the core can listen while CONNECT gets reply code 1.
int SocksConnectProbe(int port, int64_t budget_ms) {
  EnsureWinsock();
  SOCKET s = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  if (s == INVALID_SOCKET) return -1;
  int reply = -1;
  if (ConnectWithTimeout(s, LoopbackAddr(port), 1000)) {
    DWORD timeout = static_cast<DWORD>(budget_ms > 500 ? budget_ms : 500);
    ::setsockopt(s, SOL_SOCKET, SO_RCVTIMEO,
                 reinterpret_cast<const char*>(&timeout), sizeof(timeout));
    ::setsockopt(s, SOL_SOCKET, SO_SNDTIMEO,
                 reinterpret_cast<const char*>(&timeout), sizeof(timeout));
    auto send_all = [&](const char* buf, int len) {
      int sent = 0;
      while (sent < len) {
        int n = ::send(s, buf + sent, len - sent, 0);
        if (n <= 0) return false;
        sent += n;
      }
      return true;
    };
    auto recv_all = [&](char* buf, int len) {
      int got = 0;
      while (got < len) {
        int n = ::recv(s, buf + got, len - got, 0);
        if (n <= 0) return false;
        got += n;
      }
      return true;
    };
    const char greeting[3] = {0x05, 0x01, 0x00};
    char greet_reply[2] = {0, 0};
    const char connect_req[10] = {0x05, 0x01, 0x00, 0x01, 1, 1, 1, 1,
                                  0x01, static_cast<char>(0xBB)};
    char head[4] = {0, 0, 0, 0};
    if (send_all(greeting, 3) && recv_all(greet_reply, 2) &&
        greet_reply[0] == 0x05 && greet_reply[1] == 0x00 &&
        send_all(connect_req, 10) && recv_all(head, 4)) {
      reply = static_cast<unsigned char>(head[1]);
    }
  }
  ::closesocket(s);
  return reply;
}

// One clean-scan candidate: TCP connect + full TLS handshake with
// the given SNI (Schannel). Returns measured ms or -1. Certificate
// chain/hostname are deliberately NOT verified here: the scan proves
// this IP+SNI pair passes the network filter and answers TLS (same
// acceptance as Android's SSLSocket handshake, which sets SNI but no
// endpoint identification); the core does its own verified TLS when
// it actually connects. A plain TCP probe would accept IPs whose
// ClientHello the filter kills — exactly what the scan must reject.
int64_t TlsProbePeer(const std::string& ip, const std::string& sni,
                     int64_t timeout_ms) {
  auto t0 = Clock::now();
  SOCKET sock = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  if (sock == INVALID_SOCKET) return -1;
  struct SocketGuard {
    SOCKET s;
    ~SocketGuard() { ::closesocket(s); }
  } guard{sock};
  sockaddr_in addr{};
  addr.sin_family = AF_INET;
  addr.sin_port = htons(443);
  ::inet_pton(AF_INET, ip.c_str(), &addr.sin_addr);
  if (!ConnectWithTimeout(sock, addr, timeout_ms)) return -1;
  DWORD timeout = static_cast<DWORD>(timeout_ms > 0 ? timeout_ms : 2500);
  ::setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO,
               reinterpret_cast<const char*>(&timeout), sizeof(timeout));
  ::setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO,
               reinterpret_cast<const char*>(&timeout), sizeof(timeout));

  CredHandle cred{};
  CtxtHandle ctx{};
  bool have_ctx = false;
  struct SspiGuard {
    CredHandle* cred;
    CtxtHandle* ctx;
    bool* have_ctx;
    ~SspiGuard() {
      if (*have_ctx) ::DeleteSecurityContext(ctx);
      ::FreeCredentialsHandle(cred);
    }
  } sspi_guard{&cred, &ctx, &have_ctx};
  {
    SCHANNEL_CRED schannel{};
    schannel.dwVersion = SCHANNEL_CRED_VERSION;
    schannel.dwFlags = SCH_CRED_MANUAL_CRED_VALIDATION |
                       SCH_CRED_NO_DEFAULT_CREDS;
    TimeStamp expiry{};
    if (::AcquireCredentialsHandleW(
            nullptr, const_cast<SEC_WCHAR*>(UNISP_NAME_W),
            SECPKG_CRED_OUTBOUND, nullptr, &schannel, nullptr, nullptr,
            &cred, &expiry) != SEC_E_OK) {
      return -1;
    }
  }
  const DWORD flags = ISC_REQ_SEQUENCE_DETECT | ISC_REQ_REPLAY_DETECT |
                      ISC_REQ_CONFIDENTIALITY | ISC_REQ_ALLOCATE_MEMORY |
                      ISC_REQ_STREAM;
  std::wstring wide_sni = Utf8ToWide(sni);
  std::string cipher;
  bool first = true;
  for (;;) {
    SecBuffer in_bufs[2]{};
    SecBufferDesc in_desc{SECBUFFER_VERSION, 2, in_bufs};
    if (!first) {
      in_bufs[0].BufferType = SECBUFFER_TOKEN;
      in_bufs[0].pvBuffer = cipher.data();
      in_bufs[0].cbBuffer = static_cast<unsigned long>(cipher.size());
      in_bufs[1].BufferType = SECBUFFER_EMPTY;
    }
    SecBuffer out_buf{0, SECBUFFER_TOKEN, nullptr};
    SecBufferDesc out_desc{SECBUFFER_VERSION, 1, &out_buf};
    DWORD attrs = 0;
    SECURITY_STATUS ss = ::InitializeSecurityContextW(
        &cred, first ? nullptr : &ctx,
        const_cast<SEC_WCHAR*>(wide_sni.c_str()), flags, 0,
        SECURITY_NATIVE_DREP, first ? nullptr : &in_desc, 0, &ctx,
        &out_desc, &attrs, nullptr);
    first = false;
    have_ctx = true;
    bool sent = true;
    if (out_buf.pvBuffer != nullptr && out_buf.cbBuffer > 0) {
      const char* data = static_cast<const char*>(out_buf.pvBuffer);
      unsigned long left = out_buf.cbBuffer;
      while (left > 0) {
        int n = ::send(sock, data, static_cast<int>(left), 0);
        if (n <= 0) {
          sent = false;
          break;
        }
        data += n;
        left -= static_cast<unsigned long>(n);
      }
    }
    if (out_buf.pvBuffer != nullptr) ::FreeContextBuffer(out_buf.pvBuffer);
    if (!sent) return -1;
    std::string extra;
    if (in_bufs[1].BufferType == SECBUFFER_EXTRA &&
        in_bufs[1].cbBuffer > 0 && in_bufs[1].cbBuffer <= cipher.size()) {
      extra = cipher.substr(cipher.size() - in_bufs[1].cbBuffer);
    }
    cipher = extra;
    if (ss == SEC_E_OK) {
      return static_cast<int64_t>(
          std::chrono::duration_cast<std::chrono::milliseconds>(
              Clock::now() - t0)
              .count());
    }
    if (ss == SEC_I_CONTINUE_NEEDED || ss == SEC_E_INCOMPLETE_MESSAGE) {
      char chunk[8192];
      int n = ::recv(sock, chunk, sizeof(chunk), 0);
      if (n <= 0) return -1;
      cipher.append(chunk, static_cast<size_t>(n));
      continue;
    }
    return -1;
  }
}

int64_t WebSocketUpgradeProbe(const std::string& host, int port,
                              const std::string& path,
                              int64_t timeout_ms) {
  EnsureWinsock();
  auto t0 = Clock::now();
  addrinfo hints{};
  hints.ai_family = AF_INET;
  hints.ai_socktype = SOCK_STREAM;
  addrinfo* resolved = nullptr;
  if (::getaddrinfo(host.c_str(), std::to_string(port).c_str(), &hints,
                    &resolved) != 0 || resolved == nullptr) {
    return -1;
  }
  SOCKET sock = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  if (sock == INVALID_SOCKET) {
    ::freeaddrinfo(resolved);
    return -1;
  }
  struct Guard {
    SOCKET s;
    addrinfo* a;
    ~Guard() { ::closesocket(s); ::freeaddrinfo(a); }
  } guard{sock, resolved};
  sockaddr_in addr{};
  std::memcpy(&addr, resolved->ai_addr, sizeof(addr));
  if (!ConnectWithTimeout(sock, addr, timeout_ms)) return -1;
  DWORD timeout = static_cast<DWORD>(timeout_ms > 0 ? timeout_ms : 3000);
  ::setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO,
               reinterpret_cast<const char*>(&timeout), sizeof(timeout));
  ::setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO,
               reinterpret_cast<const char*>(&timeout), sizeof(timeout));
  auto send_all = [&](const char* data, size_t len) {
    while (len > 0) {
      int n = ::send(sock, data, static_cast<int>(len), 0);
      if (n <= 0) return false;
      data += n;
      len -= static_cast<size_t>(n);
    }
    return true;
  };
  CredHandle cred{};
  CtxtHandle ctx{};
  bool have_ctx = false;
  struct SspiGuard {
    CredHandle* cred;
    CtxtHandle* ctx;
    bool* have_ctx;
    ~SspiGuard() {
      if (*have_ctx) ::DeleteSecurityContext(ctx);
      ::FreeCredentialsHandle(cred);
    }
  } sspi_guard{&cred, &ctx, &have_ctx};
  {
    SCHANNEL_CRED schannel{};
    schannel.dwVersion = SCHANNEL_CRED_VERSION;
    schannel.dwFlags = SCH_CRED_MANUAL_CRED_VALIDATION |
                       SCH_CRED_NO_DEFAULT_CREDS;
    TimeStamp expiry{};
    if (::AcquireCredentialsHandleW(
            nullptr, const_cast<SEC_WCHAR*>(UNISP_NAME_W),
            SECPKG_CRED_OUTBOUND, nullptr, &schannel, nullptr, nullptr,
            &cred, &expiry) != SEC_E_OK) {
      return -1;
    }
  }
  const DWORD flags = ISC_REQ_SEQUENCE_DETECT | ISC_REQ_REPLAY_DETECT |
                      ISC_REQ_CONFIDENTIALITY | ISC_REQ_ALLOCATE_MEMORY |
                      ISC_REQ_STREAM;
  std::wstring wide_host = Utf8ToWide(host);
  std::string cipher;
  bool first = true;
  for (;;) {
    SecBuffer in_bufs[2]{};
    SecBufferDesc in_desc{SECBUFFER_VERSION, 2, in_bufs};
    if (!first) {
      in_bufs[0].BufferType = SECBUFFER_TOKEN;
      in_bufs[0].pvBuffer = cipher.data();
      in_bufs[0].cbBuffer = static_cast<unsigned long>(cipher.size());
      in_bufs[1].BufferType = SECBUFFER_EMPTY;
    }
    SecBuffer out_buf{0, SECBUFFER_TOKEN, nullptr};
    SecBufferDesc out_desc{SECBUFFER_VERSION, 1, &out_buf};
    DWORD attrs = 0;
    SECURITY_STATUS ss = ::InitializeSecurityContextW(
        &cred, first ? nullptr : &ctx,
        const_cast<SEC_WCHAR*>(wide_host.c_str()), flags, 0,
        SECURITY_NATIVE_DREP, first ? nullptr : &in_desc, 0, &ctx,
        &out_desc, &attrs, nullptr);
    first = false;
    have_ctx = true;
    bool sent = true;
    if (out_buf.pvBuffer != nullptr && out_buf.cbBuffer > 0) {
      sent = send_all(static_cast<const char*>(out_buf.pvBuffer),
                      out_buf.cbBuffer);
    }
    if (out_buf.pvBuffer != nullptr) ::FreeContextBuffer(out_buf.pvBuffer);
    if (!sent) return -1;
    std::string extra;
    if (in_bufs[1].BufferType == SECBUFFER_EXTRA &&
        in_bufs[1].cbBuffer > 0 && in_bufs[1].cbBuffer <= cipher.size()) {
      extra = cipher.substr(cipher.size() - in_bufs[1].cbBuffer);
    }
    cipher = extra;
    if (ss == SEC_E_OK) break;
    if (ss == SEC_I_CONTINUE_NEEDED || ss == SEC_E_INCOMPLETE_MESSAGE) {
      char chunk[8192];
      int n = ::recv(sock, chunk, sizeof(chunk), 0);
      if (n <= 0) return -1;
      cipher.append(chunk, static_cast<size_t>(n));
      continue;
    }
    return -1;
  }
  SecPkgContext_StreamSizes sizes{};
  if (::QueryContextAttributesW(&ctx, SECPKG_ATTR_STREAM_SIZES, &sizes) !=
      SEC_E_OK) {
    return -1;
  }
  const std::string request =
      "GET " + path + " HTTP/1.1\r\nHost: " + host +
      "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
      "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
      "Sec-WebSocket-Version: 13\r\n\r\n";
  {
    std::string packet(sizes.cbHeader + request.size() + sizes.cbTrailer,
                       '\0');
    std::memcpy(packet.data() + sizes.cbHeader, request.data(),
                request.size());
    SecBuffer bufs[4]{
        {sizes.cbHeader, SECBUFFER_STREAM_HEADER, packet.data()},
        {static_cast<unsigned long>(request.size()), SECBUFFER_DATA,
         packet.data() + sizes.cbHeader},
        {sizes.cbTrailer, SECBUFFER_STREAM_TRAILER,
         packet.data() + sizes.cbHeader + request.size()},
        {0, SECBUFFER_EMPTY, nullptr}};
    SecBufferDesc desc{SECBUFFER_VERSION, 4, bufs};
    if (::EncryptMessage(&ctx, 0, &desc, 0) != SEC_E_OK) return -1;
    if (!send_all(packet.data(),
                  bufs[0].cbBuffer + bufs[1].cbBuffer + bufs[2].cbBuffer)) {
      return -1;
    }
  }
  std::string response;
  for (;;) {
    if (cipher.empty()) {
      char chunk[8192];
      int n = ::recv(sock, chunk, sizeof(chunk), 0);
      if (n <= 0) return -1;
      cipher.append(chunk, static_cast<size_t>(n));
    }
    SecBuffer bufs[4]{
        {static_cast<unsigned long>(cipher.size()), SECBUFFER_DATA,
         cipher.data()},
        {0, SECBUFFER_EMPTY, nullptr},
        {0, SECBUFFER_EMPTY, nullptr},
        {0, SECBUFFER_EMPTY, nullptr}};
    SecBufferDesc desc{SECBUFFER_VERSION, 4, bufs};
    SECURITY_STATUS ss = ::DecryptMessage(&ctx, &desc, 0, nullptr);
    if (ss == SEC_E_INCOMPLETE_MESSAGE) {
      char chunk[8192];
      int n = ::recv(sock, chunk, sizeof(chunk), 0);
      if (n <= 0) return -1;
      cipher.append(chunk, static_cast<size_t>(n));
      continue;
    }
    std::string extra;
    for (auto& b : bufs) {
      if (b.BufferType == SECBUFFER_DATA && b.cbBuffer > 0) {
        response.append(static_cast<const char*>(b.pvBuffer), b.cbBuffer);
      } else if (b.BufferType == SECBUFFER_EXTRA && b.cbBuffer > 0 &&
                 b.cbBuffer <= cipher.size()) {
        extra = cipher.substr(cipher.size() - b.cbBuffer);
      }
    }
    cipher = extra;
    if (response.find("\r\n") != std::string::npos) break;
    if (ss != SEC_E_OK) return -1;
    if (response.size() > 65536) return -1;
  }
  if (response.find(" 101") > response.find("\r\n")) return -1;
  return static_cast<int64_t>(
      std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - t0)
          .count());
}

CleanScanResult ScanCleanPeers(int64_t timeout_ms,
                               const std::atomic<bool>& cancelled,
                               const std::string& label) {
  EnsureWinsock();
  auto deadline = Clock::now() + std::chrono::milliseconds(
                                     timeout_ms > 0 ? timeout_ms : 45000);
  std::vector<std::string> candidates;
  for (int i = 0; i < 48; ++i) {
    candidates.push_back("162.159.198." + std::to_string(2 + i * 5));
  }
  // SNI priority chatgpt.com -> chess.com (Android DirectEngine.scan).
  const std::vector<std::string> sni_priority = {"chatgpt.com",
                                                 "chess.com"};
  CleanScanResult result;
  result.total = static_cast<int>(candidates.size());
  for (size_t sni_index = 0; sni_index < sni_priority.size();
       ++sni_index) {
    const std::string& sni = sni_priority[sni_index];
    if (sni_index > 0 && result.accepted.size() >= 3) break;
    std::vector<std::string> targets;
    for (const auto& ip : candidates) {
      bool already = false;
      for (const auto& accepted : result.accepted) {
        if (std::get<0>(accepted) == ip + ":443") already = true;
      }
      if (!already) targets.push_back(ip);
    }
    if (targets.empty()) break;
    // Waves of 12 parallel handshakes (Android's fixed pool of 12);
    // 48 at once would churn sockets and skew the timings.
    constexpr size_t kWave = 12;
    for (size_t base = 0; base < targets.size(); base += kWave) {
      if (cancelled.load()) {
        throw EngineError{"CANCELLED", label + " scan cancelled"};
      }
      int64_t remaining = std::chrono::duration_cast<
                              std::chrono::milliseconds>(deadline -
                                                         Clock::now())
                              .count();
      if (remaining <= 0) {
        throw EngineError{"TIMEOUT", label + " scan timed out"};
      }
      const int64_t probe_timeout = std::min<int64_t>(remaining, 2500);
      std::vector<std::future<int64_t>> futures;
      const size_t wave = std::min(kWave, targets.size() - base);
      for (size_t i = 0; i < wave; ++i) {
        const std::string ip = targets[base + i];
        futures.push_back(std::async(std::launch::async, [ip, sni,
                                                          probe_timeout] {
          return TlsProbePeer(ip, sni, probe_timeout);
        }));
      }
      for (size_t i = 0; i < wave; ++i) {
        const int64_t ms = futures[i].get();
        if (sni_index == 0) ++result.checked;
        if (ms >= 0) {
          result.accepted.emplace_back(targets[base + i] + ":443", ms,
                                       sni);
        }
      }
    }
  }
  std::sort(result.accepted.begin(), result.accepted.end(),
            [&sni_priority](const auto& a, const auto& b) {
              if (std::get<1>(a) != std::get<1>(b)) {
                return std::get<1>(a) < std::get<1>(b);
              }
              auto rank = [&sni_priority](const std::string& sni) {
                return std::find(sni_priority.begin(), sni_priority.end(),
                                 sni) -
                       sni_priority.begin();
              };
              return rank(std::get<2>(a)) < rank(std::get<2>(b));
            });
  if (!result.accepted.empty()) {
    result.selected_peer = std::get<0>(result.accepted.front());
    result.selected_sni = std::get<2>(result.accepted.front());
  } else {
    result.selected_sni = "chatgpt.com";
  }
  return result;
}

flutter::EncodableMap ScanResultMap(const CleanScanResult& scan) {
  flutter::EncodableMap out;
  out[flutter::EncodableValue("checked")] =
      flutter::EncodableValue(scan.checked);
  out[flutter::EncodableValue("total")] =
      flutter::EncodableValue(scan.total);
  out[flutter::EncodableValue("accepted")] =
      flutter::EncodableValue(static_cast<int64_t>(scan.accepted.size()));
  out[flutter::EncodableValue("selected")] =
      scan.selected_peer.empty()
          ? flutter::EncodableValue()
          : flutter::EncodableValue(scan.selected_peer);
  out[flutter::EncodableValue("selectedSni")] =
      flutter::EncodableValue(scan.selected_sni);
  flutter::EncodableList peers;
  for (size_t i = 0; i < scan.accepted.size() && i < 12; ++i) {
    const auto& accepted = scan.accepted[i];
    peers.push_back(flutter::EncodableValue(flutter::EncodableMap{
        {flutter::EncodableValue("peer"),
         flutter::EncodableValue(std::get<0>(accepted))},
        {flutter::EncodableValue("pingMs"),
         flutter::EncodableValue(std::get<1>(accepted))},
        {flutter::EncodableValue("sni"),
         flutter::EncodableValue(std::get<2>(accepted))},
    }));
  }
  out[flutter::EncodableValue("acceptedPeers")] =
      flutter::EncodableValue(peers);
  return out;
}

// Real HTTPS through THIS engine's SOCKS to
// https://one.one.one.one/cdn-cgi/trace (1.1.1.1:443, Schannel TLS,
// SNI + hostname verification). Plain http://1.1.1.1/cdn-cgi/trace
// answers 301 to that URL (2026-12-16 device test), so go straight
// to the canonical https endpoint instead of chasing redirects.
// manual SOCKS5 CONNECT on Winsock. `fail_code` is TRAFFIC_FAILED for
// probeTraffic and EXIT_UNVERIFIABLE for proveExit; timeout/cancel
// keep their own codes. Ping is measured connect->full response.
TraceResult FetchTraceViaSocks(int socks_port, int64_t timeout_ms,
                               const std::atomic<bool>& cancelled,
                               const char* fail_code,
                               const std::string& label) {
  EnsureWinsock();
  auto deadline = Clock::now() + std::chrono::milliseconds(
                                     timeout_ms > 0 ? timeout_ms : 15000);
  auto remaining_ms = [&]() -> int64_t {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
               deadline - Clock::now())
        .count();
  };
  auto check_alive = [&]() {
    if (cancelled.load()) {
      throw EngineError{"CANCELLED", label + " trace request cancelled"};
    }
    if (remaining_ms() <= 0) {
      throw EngineError{"TIMEOUT",
                        label + " trace request through its own SOCKS "
                        "timed out"};
    }
  };

  auto t0 = Clock::now();
  SOCKET s = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
  if (s == INVALID_SOCKET) {
    throw EngineError{fail_code, "could not create socket for " + label +
                                 " trace request"};
  }
  struct SocketGuard {
    SOCKET s;
    ~SocketGuard() { ::closesocket(s); }
  } guard{s};

  check_alive();
  if (!ConnectWithTimeout(s, LoopbackAddr(socks_port),
                          std::min<int64_t>(remaining_ms(), 5000))) {
    throw EngineError{fail_code,
                      label + " SOCKS 127.0.0.1:" +
                          std::to_string(socks_port) +
                          " did not accept a connection"};
  }
  auto arm_timeouts = [&]() {
    DWORD timeout =
        static_cast<DWORD>(std::max<int64_t>(remaining_ms(), 1));
    ::setsockopt(s, SOL_SOCKET, SO_RCVTIMEO,
                 reinterpret_cast<const char*>(&timeout), sizeof(timeout));
    ::setsockopt(s, SOL_SOCKET, SO_SNDTIMEO,
                 reinterpret_cast<const char*>(&timeout), sizeof(timeout));
  };
  auto send_all = [&](const char* data, size_t len,
                      const char* what) {
    size_t sent = 0;
    while (sent < len) {
      check_alive();
      arm_timeouts();
      int n = ::send(s, data + sent, static_cast<int>(len - sent), 0);
      if (n <= 0) {
        throw EngineError{fail_code, label + " SOCKS " + what +
                                         " send failed (WSA error " +
                                         std::to_string(::WSAGetLastError()) +
                                         ")"};
      }
      sent += static_cast<size_t>(n);
    }
  };
  auto recv_exact = [&](char* data, size_t len, const char* what) {
    size_t got = 0;
    while (got < len) {
      check_alive();
      arm_timeouts();
      int n = ::recv(s, data + got, static_cast<int>(len - got), 0);
      if (n <= 0) {
        throw EngineError{fail_code, label + " SOCKS " + what +
                                         " receive failed (WSA error " +
                                         std::to_string(::WSAGetLastError()) +
                                         ")"};
      }
      got += static_cast<size_t>(n);
    }
  };

  // SOCKS5 greeting: VER=5, one method, no-auth.
  const char greeting[3] = {0x05, 0x01, 0x00};
  send_all(greeting, sizeof(greeting), "greeting");
  char greeting_reply[2];
  recv_exact(greeting_reply, sizeof(greeting_reply), "greeting");
  if (greeting_reply[0] != 0x05 || greeting_reply[1] != 0x00) {
    throw EngineError{fail_code, label + " SOCKS rejected no-auth greeting"};
  }

  // CONNECT 1.1.1.1:443 (IPv4 literal; no DNS involved).
  const unsigned char connect_req[10] = {0x05, 0x01, 0x00, 0x01,
                                         1,    1,    1,    1,
                                         0x01, 0xBB};
  send_all(reinterpret_cast<const char*>(connect_req),
           sizeof(connect_req), "CONNECT");
  unsigned char reply_head[4];
  recv_exact(reinterpret_cast<char*>(reply_head), sizeof(reply_head),
             "CONNECT reply");
  if (reply_head[0] != 0x05 || reply_head[1] != 0x00) {
    throw EngineError{fail_code,
                      label + " SOCKS CONNECT to 1.1.1.1:443 failed with "
                      "reply code " +
                          std::to_string(reply_head[1])};
  }
  // Bound address: atyp-dependent, then 2-byte port.
  size_t bound_len = 0;
  if (reply_head[3] == 0x01) {
    bound_len = 4;
  } else if (reply_head[3] == 0x04) {
    bound_len = 16;
  } else if (reply_head[3] == 0x03) {
    unsigned char len_byte = 0;
    recv_exact(reinterpret_cast<char*>(&len_byte), 1, "CONNECT reply");
    bound_len = len_byte;
  } else {
    throw EngineError{fail_code, label + " SOCKS CONNECT reply has unknown "
                                 "address type " +
                                     std::to_string(reply_head[3])};
  }
  std::vector<char> bound(bound_len + 2);
  recv_exact(bound.data(), bound.size(), "CONNECT reply");

  // ---- Schannel TLS client over the SOCKS tunnel ----
  auto recv_some = [&](std::string& into) -> int {
    char chunk[8192];
    check_alive();
    arm_timeouts();
    int n = ::recv(s, chunk, sizeof(chunk), 0);
    if (n > 0) into.append(chunk, static_cast<size_t>(n));
    return n;
  };
  CredHandle cred{};
  CtxtHandle ctx{};
  bool have_ctx = false;
  struct SspiGuard {
    CredHandle* cred;
    CtxtHandle* ctx;
    bool* have_ctx;
    ~SspiGuard() {
      if (*have_ctx) ::DeleteSecurityContext(ctx);
      ::FreeCredentialsHandle(cred);
    }
  } sspi_guard{&cred, &ctx, &have_ctx};
  {
    SCHANNEL_CRED schannel{};
    schannel.dwVersion = SCHANNEL_CRED_VERSION;
    schannel.dwFlags = SCH_CRED_AUTO_CRED_VALIDATION |
                       SCH_CRED_NO_DEFAULT_CREDS;
    TimeStamp expiry{};
    SECURITY_STATUS ss = ::AcquireCredentialsHandleW(
        nullptr, const_cast<SEC_WCHAR*>(UNISP_NAME_W), SECPKG_CRED_OUTBOUND,
        nullptr, &schannel, nullptr, nullptr, &cred, &expiry);
    if (ss != SEC_E_OK) {
      throw EngineError{fail_code, "Schannel credentials failed (" +
                                       std::to_string(ss) + ")"};
    }
  }
  std::string cipher;
  {
    const DWORD flags = ISC_REQ_SEQUENCE_DETECT | ISC_REQ_REPLAY_DETECT |
                        ISC_REQ_CONFIDENTIALITY | ISC_REQ_ALLOCATE_MEMORY |
                        ISC_REQ_STREAM;
    bool first = true;
    for (;;) {
      SecBuffer in_bufs[2]{};
      SecBufferDesc in_desc{SECBUFFER_VERSION, 2, in_bufs};
      if (!first) {
        in_bufs[0].BufferType = SECBUFFER_TOKEN;
        in_bufs[0].pvBuffer = cipher.data();
        in_bufs[0].cbBuffer = static_cast<unsigned long>(cipher.size());
        in_bufs[1].BufferType = SECBUFFER_EMPTY;
      }
      SecBuffer out_buf{0, SECBUFFER_TOKEN, nullptr};
      SecBufferDesc out_desc{SECBUFFER_VERSION, 1, &out_buf};
      DWORD attrs = 0;
      SECURITY_STATUS ss = ::InitializeSecurityContextW(
          &cred, first ? nullptr : &ctx,
          const_cast<SEC_WCHAR*>(L"one.one.one.one"), flags, 0,
          SECURITY_NATIVE_DREP, first ? nullptr : &in_desc, 0, &ctx,
          &out_desc, &attrs, nullptr);
      first = false;
      have_ctx = true;
      if (out_buf.pvBuffer != nullptr && out_buf.cbBuffer > 0) {
        send_all(static_cast<const char*>(out_buf.pvBuffer),
                 out_buf.cbBuffer, "TLS handshake");
      }
      if (out_buf.pvBuffer != nullptr) ::FreeContextBuffer(out_buf.pvBuffer);
      // Keep any unconsumed bytes for the next round / decrypt.
      std::string extra;
      if (in_bufs[1].BufferType == SECBUFFER_EXTRA &&
          in_bufs[1].cbBuffer > 0 && in_bufs[1].cbBuffer <= cipher.size()) {
        extra = cipher.substr(cipher.size() - in_bufs[1].cbBuffer);
      }
      cipher = extra;
      if (ss == SEC_E_OK) break;
      if (ss == SEC_I_CONTINUE_NEEDED || ss == SEC_E_INCOMPLETE_MESSAGE) {
        if (recv_some(cipher) <= 0) {
          throw EngineError{fail_code,
                            "TLS handshake closed by peer through " + label +
                            " SOCKS"};
        }
        continue;
      }
      throw EngineError{fail_code, "TLS handshake through " + label + " SOCKS "
                                   "failed (" +
                                       std::to_string(ss) + ")"};
    }
    // Hostname verification against one.one.one.one.
    PCCERT_CONTEXT cert = nullptr;
    if (::QueryContextAttributesW(&ctx, SECPKG_ATTR_REMOTE_CERT_CONTEXT,
                                  &cert) == SEC_E_OK &&
        cert != nullptr) {
      SSL_EXTRA_CERT_CHAIN_POLICY_PARA ssl_para{};
      ssl_para.cbSize = sizeof(ssl_para);
      ssl_para.dwAuthType = AUTHTYPE_SERVER;
      ssl_para.pwszServerName = const_cast<wchar_t*>(L"one.one.one.one");
      CERT_CHAIN_POLICY_PARA policy_para{};
      policy_para.cbSize = sizeof(policy_para);
      policy_para.pvExtraPolicyPara = &ssl_para;
      CERT_CHAIN_POLICY_STATUS policy_status{};
      policy_status.cbSize = sizeof(policy_status);
      PCCERT_CHAIN_CONTEXT chain = nullptr;
      CERT_CHAIN_PARA chain_para{};
      chain_para.cbSize = sizeof(chain_para);
      bool ok = ::CertGetCertificateChain(
                    nullptr, cert, nullptr, cert->hCertStore, &chain_para, 0,
                    nullptr, &chain) &&
                ::CertVerifyCertificateChainPolicy(
                    CERT_CHAIN_POLICY_SSL, chain, &policy_para,
                    &policy_status) &&
                policy_status.dwError == 0;
      if (chain != nullptr) ::CertFreeCertificateChain(chain);
      ::CertFreeCertificateContext(cert);
      if (!ok) {
        throw EngineError{fail_code,
                          "TLS certificate for one.one.one.one did not "
                          "verify through " + label + " SOCKS"};
      }
    }
  }
  SecPkgContext_StreamSizes sizes{};
  if (::QueryContextAttributesW(&ctx, SECPKG_ATTR_STREAM_SIZES, &sizes) !=
      SEC_E_OK) {
    throw EngineError{fail_code, "Schannel stream sizes unavailable"};
  }
  {
    const std::string request =
        "GET /cdn-cgi/trace HTTP/1.1\r\n"
        "Host: one.one.one.one\r\n"
        "User-Agent: TipsTopNetwork\r\n"
        "Connection: close\r\n\r\n";
    std::string packet(sizes.cbHeader + request.size() + sizes.cbTrailer,
                       '\0');
    std::memcpy(packet.data() + sizes.cbHeader, request.data(),
                request.size());
    SecBuffer bufs[4]{
        {sizes.cbHeader, SECBUFFER_STREAM_HEADER, packet.data()},
        {static_cast<unsigned long>(request.size()), SECBUFFER_DATA,
         packet.data() + sizes.cbHeader},
        {sizes.cbTrailer, SECBUFFER_STREAM_TRAILER,
         packet.data() + sizes.cbHeader + request.size()},
        {0, SECBUFFER_EMPTY, nullptr}};
    SecBufferDesc desc{SECBUFFER_VERSION, 4, bufs};
    SECURITY_STATUS ss = ::EncryptMessage(&ctx, 0, &desc, 0);
    if (ss != SEC_E_OK) {
      throw EngineError{fail_code,
                        "TLS encrypt failed (" + std::to_string(ss) + ")"};
    }
    send_all(packet.data(),
             bufs[0].cbBuffer + bufs[1].cbBuffer + bufs[2].cbBuffer,
             "HTTPS request");
  }
  std::string response;
  for (;;) {
    if (cipher.empty()) {
      int n = recv_some(cipher);
      if (n == 0) break;
      if (n < 0) {
        if (response.find("\r\n\r\n") != std::string::npos &&
            response.find("ip=") != std::string::npos) {
          break;
        }
        throw EngineError{fail_code,
                          label + " trace response receive failed (WSA "
                          "error " +
                              std::to_string(::WSAGetLastError()) + ")"};
      }
    }
    SecBuffer bufs[4]{
        {static_cast<unsigned long>(cipher.size()), SECBUFFER_DATA,
         cipher.data()},
        {0, SECBUFFER_EMPTY, nullptr},
        {0, SECBUFFER_EMPTY, nullptr},
        {0, SECBUFFER_EMPTY, nullptr}};
    SecBufferDesc desc{SECBUFFER_VERSION, 4, bufs};
    SECURITY_STATUS ss = ::DecryptMessage(&ctx, &desc, 0, nullptr);
    if (ss == SEC_E_INCOMPLETE_MESSAGE) {
      if (recv_some(cipher) <= 0) break;
      continue;
    }
    std::string extra;
    for (auto& b : bufs) {
      if (b.BufferType == SECBUFFER_DATA && b.cbBuffer > 0) {
        response.append(static_cast<const char*>(b.pvBuffer), b.cbBuffer);
      } else if (b.BufferType == SECBUFFER_EXTRA && b.cbBuffer > 0 &&
                 b.cbBuffer <= cipher.size()) {
        extra = cipher.substr(cipher.size() - b.cbBuffer);
      }
    }
    cipher = extra;
    if (response.size() > 65536) {
      throw EngineError{fail_code, label + " trace response too large"};
    }
    if (ss == SEC_I_CONTEXT_EXPIRED) break;
    if (ss != SEC_E_OK && ss != SEC_I_RENEGOTIATE) {
      if (response.find("ip=") != std::string::npos) break;
      throw EngineError{fail_code,
                        "TLS decrypt failed (" + std::to_string(ss) + ")"};
    }
  }
  auto ping_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                     Clock::now() - t0)
                     .count();

  if (response.rfind("HTTP/", 0) != 0 ||
      response.find(" 200") > response.find("\r\n")) {
    throw EngineError{fail_code,
                      label + " trace HTTP status is not 200: " +
                          Trim(response.substr(0, response.find("\r\n")))};
  }
  TraceResult result;
  result.ping_ms = static_cast<int64_t>(ping_ms);
  size_t pos = 0;
  while (pos < response.size()) {
    size_t eol = response.find('\n', pos);
    std::string line = Trim(response.substr(
        pos, eol == std::string::npos ? std::string::npos : eol - pos));
    if (line.rfind("ip=", 0) == 0) result.ip = Trim(line.substr(3));
    if (line.rfind("loc=", 0) == 0) result.country = Trim(line.substr(4));
    if (eol == std::string::npos) break;
    pos = eol + 1;
  }
  if (result.ip.empty()) {
    throw EngineError{fail_code,
                      label + " trace response carried no ip= line; exit "
                      "is not proven"};
  }
  return result;
}

}  // namespace detail

using namespace detail;

DirectEngine::~DirectEngine() { StopInternal(); }

// ------------------------------------------------------------------ scan

flutter::EncodableMap DirectEngine::Scan(
    const std::string*, int64_t timeout_ms,
    const std::atomic<bool>& cancelled) {
  // Same visible clean IP+SNI scan as PoW/Android (48 candidates,
  // chatgpt.com -> chess.com); winner feeds direct_preferred_peer
  // and direct_h2_sni on start.
  CleanScanResult scan = ScanCleanPeers(timeout_ms, cancelled, "Direct");
  {
    std::lock_guard<std::mutex> lock(mutex_);
    selected_peer_ = scan.selected_peer;
    selected_sni_ = scan.selected_sni;
  }
  return ScanResultMap(scan);
}

// ----------------------------------------------------------------- start

bool DirectEngine::HelperRunning() {
  std::lock_guard<std::mutex> lock(mutex_);
  return process_ != nullptr &&
         ::WaitForSingleObject(process_, 0) != WAIT_OBJECT_0;
}

void DirectEngine::HandleEventLine(const std::string& raw_line) {
  std::string line = Trim(raw_line);
  if (line.empty()) return;
  std::string type;
  if (!JsonStringField(line, "type", &type)) {
    // Non-JSON output is the helper's plain-text failure detail
    // (same rule as carrier.py).
    std::lock_guard<std::mutex> lock(log_mutex_);
    last_failure_ = line;
    return;
  }
  if (type == "status") {
    std::string status;
    if (JsonStringField(line, "status", &status) &&
        status == "connected") {
      connected_.store(true);
    }
  } else if (type == "log") {
    std::string message;
    if (JsonStringField(line, "message", &message)) {
      // "Direct IP <peer> known|range selected [n]" — remember the
      // peer the core actually picked as the preferred peer.
      const std::string prefix = "Direct IP ";
      if (message.rfind(prefix, 0) == 0) {
        size_t end = message.find(' ', prefix.size());
        if (end != std::string::npos &&
            message.find(" selected", end) != std::string::npos) {
          std::lock_guard<std::mutex> lock(mutex_);
          selected_peer_ = message.substr(prefix.size(), end - prefix.size());
        }
      }
    }
  }
}

void DirectEngine::ReaderLoop(HANDLE stdout_read) {
  std::string pending;
  char buf[4096];
  for (;;) {
    DWORD read = 0;
    if (!::ReadFile(stdout_read, buf, sizeof(buf), &read, nullptr) ||
        read == 0) {
      break;
    }
    pending.append(buf, read);
    size_t eol;
    while ((eol = pending.find('\n')) != std::string::npos) {
      HandleEventLine(pending.substr(0, eol));
      pending.erase(0, eol + 1);
    }
  }
  if (!Trim(pending).empty()) HandleEventLine(pending);
  helper_exited_.store(true);
}

void DirectEngine::Start(const std::string* selected,
                         const std::string* /*lock: network-decided exit,
                                              proveExit judges it*/,
                         int64_t timeout_ms,
                         const std::atomic<bool>& cancelled) {
  std::string sni;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    sni = selected_sni_;
  }
  AcquireOuter(name(), selected, sni, timeout_ms, cancelled);
}

bool DirectEngine::OuterRunning() {
  return HelperRunning() && connected_.load();
}

int DirectEngine::OuterSocksPort() {
  std::lock_guard<std::mutex> lock(mutex_);
  return socks_port_;
}

int DirectEngine::AcquireOuter(const std::string& owner,
                               const std::string* selected,
                               const std::string& sni, int64_t timeout_ms,
                               const std::atomic<bool>& cancelled) {
  // Serialize outer starts: in Auto the second engine waits here,
  // then reuses the running core instead of double-starting it.
  std::lock_guard<std::mutex> start_lock(start_mutex_);
  if (cancelled.load()) {
    throw EngineError{"CANCELLED", "direct start cancelled"};
  }
  // Claim BEFORE the core is up: a concurrent ReleaseOuter from the
  // other engine then sees this owner and cannot tear the starting
  // core down under us. The claim is dropped again on any failure.
  {
    std::lock_guard<std::mutex> lock(mutex_);
    owners_.insert(owner);
    if (selected != nullptr && !selected->empty()) {
      selected_peer_ = *selected;
    }
    if (!sni.empty()) selected_sni_ = sni;
  }
  try {
    if (HelperRunning() && connected_.load()) {
      return OuterSocksPort();  // Already up; reuse is truthful.
    }
    int previous_port = OuterSocksPort();
    StopInternal();  // Clear any half-dead previous attempt first.

  std::wstring helper = ExeDir() + L"\\" + Utf8ToWide(kHelperExe);
  if (!FileExists(helper)) {
    throw EngineError{
        "START_FAILED",
        std::string("TIP Direct helper ") + kHelperExe +
            " not found; expected next to the runner at " +
            WideToUtf8(helper) +
            " (the MASQUE/WARP core binary is not vendored in this "
            "repo; packaging must place it there)"};
  }
  VerifyDirectContract(helper);

  std::string preferred;
  std::string h2_sni;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    preferred = selected_peer_;
    h2_sni = selected_sni_.empty() ? "chatgpt.com" : selected_sni_;
  }
  // Restart on the previous port when free: a chained Psiphon
  // upstream URL keeps pointing at a live SOCKS.
  int port = (previous_port != 0 && PortBindable(previous_port))
                 ? previous_port
                 : FreeLoopbackPort();
  if (port == 0) {
    throw EngineError{"START_FAILED",
                      "could not allocate a loopback port for the "
                      "Direct SOCKS listener"};
  }
  std::wstring dir = LocalAppDataSubdir(L"direct", "Direct");
  std::wstring config_path = dir + L"\\config.json";

  // Same config shape as Android / carrier.py. direct_preferred_peer
  // is a preference from the visible scan; forced_peer never returns.
  std::string config = "{\n";
  config += "  \"config_path\": \"" +
            JsonEscape(WideToUtf8(dir + L"\\carrier.toml")) + "\",\n";
  config += "  \"wireguard_config_path\": \"" +
            JsonEscape(WideToUtf8(dir + L"\\wireguard.toml")) + "\",\n";
  config += "  \"protocol\": \"masque\",\n";
  config += "  \"masque_transport\": \"h2\",\n";
  config += "  \"direct_h2_sni\": \"" + JsonEscape(h2_sni) + "\",\n";
  config += "  \"scan_mode\": \"" + std::string(kDefaultScanMode) + "\",\n";
  if (!preferred.empty()) {
    config += "  \"direct_preferred_peer\": \"" + JsonEscape(preferred) +
              "\",\n";
  }
  config += "  \"listen\": \"127.0.0.1:" + std::to_string(port) + "\",\n";
  config += "  \"h2_fragmentation\": false,\n";
  config += "  \"api_camo\": \"auto\",\n";
  config += "  \"log_level\": \"info\"\n";
  config += "}\n";
  WriteFileAtomically(config_path, config, "Direct");

  SpawnedProcess child = SpawnWithPipes(
      helper,
      QuoteArg(helper) + L" --config " + QuoteArg(config_path) +
          L" --control-stdin",
      "START_FAILED", "could not start Direct native helper");
  {
    std::lock_guard<std::mutex> lock(mutex_);
    process_ = child.process;
    stdin_write_ = child.stdin_write;
    stdout_read_ = child.stdout_read;
    socks_port_ = port;
  }
  connected_.store(false);
  helper_exited_.store(false);
  {
    std::lock_guard<std::mutex> lock(log_mutex_);
    last_failure_.clear();
  }
  reader_ = std::thread(&DirectEngine::ReaderLoop, this,
                        child.stdout_read);

  auto deadline = Clock::now() + std::chrono::milliseconds(
                                     timeout_ms > 0 ? timeout_ms : 90000);
  for (;;) {
    if (cancelled.load()) {
      StopInternal();
      throw EngineError{"CANCELLED", "direct start cancelled"};
    }
    if (helper_exited_.load() || !HelperRunning()) {
      // Give the reader a moment to surface the failure line.
      for (int i = 0; i < 10 && !helper_exited_.load(); ++i) ::Sleep(50);
      std::string failure_detail;
      {
        std::lock_guard<std::mutex> lock(log_mutex_);
        failure_detail = last_failure_;
      }
      DWORD exit_code = 0;
      {
        std::lock_guard<std::mutex> lock(mutex_);
        if (process_ != nullptr) {
          ::GetExitCodeProcess(process_, &exit_code);
        }
      }
      StopInternal();
      throw EngineError{
          "START_FAILED",
          failure_detail.empty()
              ? "Direct native helper exited before connected (code " +
                    std::to_string(exit_code) + ")"
              : failure_detail};
    }
    if (connected_.load() && SocksGreetingOk(port)) {
      if (cancelled.load()) {
        StopInternal();
        throw EngineError{"CANCELLED", "direct start cancelled"};
      }
      // Ready only after a real CONNECT passes (see probe above).
      auto remaining = std::chrono::duration_cast<std::chrono::milliseconds>(
                           deadline - Clock::now())
                           .count();
      int reply = SocksConnectProbe(
          port, remaining < 10000 ? (remaining > 1000 ? remaining : 1000)
                                  : 10000);
      if (reply != 0) {
        StopInternal();
        throw EngineError{"START_FAILED",
                          "Direct SOCKS CONNECT probe failed (reply code " +
                              std::to_string(reply) +
                              "); core was listening but not passing traffic"};
      }
      return port;  // connected AND real CONNECT passes: ready.
    }
    if (Clock::now() >= deadline) {
      StopInternal();
      throw EngineError{"TIMEOUT",
                        "Direct native helper did not reach "
                        "connected+SOCKS within " +
                            std::to_string(timeout_ms) + "ms"};
    }
    ::Sleep(100);
  }
  } catch (...) {
    std::lock_guard<std::mutex> lock(mutex_);
    owners_.erase(owner);
    throw;
  }
}

// ------------------------------------------------------- probe / prove

int64_t DirectEngine::ProbeTraffic(int64_t timeout_ms,
                                   const std::atomic<bool>& cancelled) {
  int port = 0;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    port = socks_port_;
  }
  if (port == 0 || !HelperRunning()) {
    throw EngineError{"TRAFFIC_FAILED",
                      "Direct helper is not running; there is no "
                      "Direct SOCKS to probe through"};
  }
  return FetchTraceViaSocks(port, timeout_ms, cancelled, "TRAFFIC_FAILED",
                            "Direct")
      .ping_ms;
}

flutter::EncodableMap DirectEngine::ProveExit(
    int64_t timeout_ms, const std::atomic<bool>& cancelled) {
  int port = 0;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    port = socks_port_;
  }
  if (port == 0 || !HelperRunning()) {
    throw EngineError{"EXIT_UNVERIFIABLE",
                      "Direct helper is not running; exit cannot be "
                      "proven through its own SOCKS"};
  }
  TraceResult trace =
      FetchTraceViaSocks(port, timeout_ms, cancelled, "EXIT_UNVERIFIABLE",
                         "Direct");
  flutter::EncodableMap out;
  out[flutter::EncodableValue("ip")] = flutter::EncodableValue(trace.ip);
  // loc= may be "T1"/empty (unverifiable); return it truthfully, the
  // orchestrator rejects it under a country lock.
  out[flutter::EncodableValue("country")] =
      trace.country.empty() ? flutter::EncodableValue()
                            : flutter::EncodableValue(trace.country);
  return out;
}

// ------------------------------------------------------------------- TUN

void DirectEngine::HandleTunLine(const std::string& raw_line) {
  std::string line = Trim(raw_line);
  if (line.empty()) return;
  if (line.find("\"id\"") != std::string::npos) {
    std::lock_guard<std::mutex> lock(log_mutex_);
    tun_response_ = line;
    tun_response_ready_.store(true);
    return;
  }
  std::string event;
  if (JsonStringField(line, "event", &event) && event == "stateChanged") {
    std::string state;
    if (JsonStringField(line, "state", &state) && state == "failed") {
      tun_running_.store(false);
    }
  }
}

void DirectEngine::TunReaderLoop(HANDLE stdout_read) {
  std::string pending;
  char buf[4096];
  for (;;) {
    DWORD read = 0;
    if (!::ReadFile(stdout_read, buf, sizeof(buf), &read, nullptr) ||
        read == 0) {
      break;
    }
    pending.append(buf, read);
    size_t eol;
    while ((eol = pending.find('\n')) != std::string::npos) {
      HandleTunLine(pending.substr(0, eol));
      pending.erase(0, eol + 1);
    }
  }
  if (!Trim(pending).empty()) HandleTunLine(pending);
  tun_exited_.store(true);
  tun_running_.store(false);
}

void DirectEngine::StartTun(int64_t mtu,
                            const std::vector<std::string>& dns,
                            int64_t timeout_ms,
                            const std::atomic<bool>& cancelled) {
  if (tun_running_.load()) return;
  int port = 0;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    port = socks_port_;
  }
  if (port == 0 || !HelperRunning() || !connected_.load()) {
    throw EngineError{"TUN_FAILED",
                      "Direct SOCKS is not connected; refusing to "
                      "attach TUN before scan+start+probe+prove"};
  }
  std::wstring helper = ExeDir() + L"\\" + Utf8ToWide(kTunHelperExe);
  if (!FileExists(helper)) {
    throw EngineError{
        "NOT_IMPLEMENTED",
        std::string("Windows TUN forwarding is not implemented: no "
                    "Wintun adapter/forwarder is vendored or built in "
                    "this repo and the TUN helper binary was not found "
                    "at ") +
            WideToUtf8(helper) +
            ". No adapter, routes or DNS were created (no black "
            "hole). Remaining: vendor Wintun (signed driver + "
            "wintun.dll, with its license/NOTICE), implement "
            "adapter/address/MTU/DNS/routes plus packet forwarding "
            "to the Direct SOCKS in windows/tun_helper, elevation, "
            "and cleanup restore (routes -> DNS -> adapter)."};
  }

  SpawnedProcess child = SpawnWithPipes(helper, QuoteArg(helper),
                                        "TUN_FAILED",
                                        "could not start TUN helper");
  {
    std::lock_guard<std::mutex> lock(mutex_);
    tun_process_ = child.process;
    tun_stdin_write_ = child.stdin_write;
    tun_stdout_read_ = child.stdout_read;
  }
  tun_exited_.store(false);
  tun_response_ready_.store(false);
  {
    std::lock_guard<std::mutex> lock(log_mutex_);
    tun_response_.clear();
  }
  tun_reader_ = std::thread(&DirectEngine::TunReaderLoop, this,
                            child.stdout_read);

  std::string dns_json;
  for (size_t i = 0; i < dns.size(); ++i) {
    if (i != 0) dns_json += ",";
    dns_json += "\"" + JsonEscape(dns[i]) + "\"";
  }
  std::string request =
      "{\"id\":1,\"method\":\"start\",\"params\":{\"engine\":"
      "\"tip_direct\",\"mtu\":" +
      std::to_string(mtu > 0 ? mtu : 1500) + ",\"dns\":[" + dns_json +
      "],\"address\":\"10.10.10.2/32\",\"routes\":[\"0.0.0.0/0\","
      "\"::/0\"],\"socks\":\"127.0.0.1:" +
      std::to_string(port) + "\"}}\n";
  DWORD written = 0;
  if (!::WriteFile(child.stdin_write, request.data(),
                   static_cast<DWORD>(request.size()), &written,
                   nullptr) ||
      written != request.size()) {
    StopTunInternal();
    throw EngineError{"TUN_FAILED",
                      "could not send start request to TUN helper"};
  }

  auto deadline = Clock::now() + std::chrono::milliseconds(
                                     timeout_ms > 0 ? timeout_ms : 15000);
  for (;;) {
    if (cancelled.load()) {
      StopTunInternal();
      throw EngineError{"CANCELLED", "direct startTun cancelled"};
    }
    if (tun_response_ready_.load()) {
      std::string response;
      {
        std::lock_guard<std::mutex> lock(log_mutex_);
        response = tun_response_;
      }
      if (response.find("\"ok\":true") != std::string::npos ||
          response.find("\"ok\": true") != std::string::npos) {
        tun_running_.store(true);
        return;
      }
      std::string code = "TUN_FAILED";
      std::string message = "TUN helper refused start: " + response;
      JsonStringField(response, "code", &code);
      JsonStringField(response, "message", &message);
      StopTunInternal();
      // Preserve the helper's honest code (e.g. NOT_IMPLEMENTED from
      // the skeleton helper) instead of masking it as TUN_FAILED.
      throw EngineError{code, message};
    }
    if (tun_exited_.load()) {
      StopTunInternal();
      throw EngineError{"TUN_FAILED",
                        "TUN helper exited before answering start"};
    }
    if (Clock::now() >= deadline) {
      StopTunInternal();
      throw EngineError{"TIMEOUT", "TUN helper did not answer start "
                                   "within " +
                                       std::to_string(timeout_ms) + "ms"};
    }
    ::Sleep(50);
  }
}

// ------------------------------------------------------------------ stop

void DirectEngine::StopTunInternal() {
  HANDLE process = nullptr, stdin_write = nullptr, stdout_read = nullptr;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    process = tun_process_;
    stdin_write = tun_stdin_write_;
    stdout_read = tun_stdout_read_;
    tun_process_ = nullptr;
    tun_stdin_write_ = nullptr;
    tun_stdout_read_ = nullptr;
  }
  tun_running_.store(false);
  if (process == nullptr) return;
  if (stdin_write != nullptr) {
    const char* stop_line = "{\"id\":3,\"method\":\"stop\"}\n";
    DWORD written = 0;
    ::WriteFile(stdin_write, stop_line,
                static_cast<DWORD>(std::strlen(stop_line)), &written,
                nullptr);
    ::CloseHandle(stdin_write);  // stdin close = cleanup + exit
  }
  if (::WaitForSingleObject(process, kStopWaitMs) != WAIT_OBJECT_0) {
    ::TerminateProcess(process, 1);
    ::WaitForSingleObject(process, kStopWaitMs);
  }
  if (stdout_read != nullptr) ::CloseHandle(stdout_read);
  if (tun_reader_.joinable()) {
    ::CancelSynchronousIo(tun_reader_.native_handle());
    tun_reader_.join();
  }
  ::CloseHandle(process);
}

void DirectEngine::StopInternal() {
  std::lock_guard<std::mutex> stop_lock(stop_mutex_);
  StopInternalLocked();
}

void DirectEngine::StopInternalLocked() {
  StopTunInternal();
  HANDLE process = nullptr, stdin_write = nullptr, stdout_read = nullptr;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    process = process_;
    stdin_write = stdin_write_;
    stdout_read = stdout_read_;
    process_ = nullptr;
    stdin_write_ = nullptr;
    stdout_read_ = nullptr;
    socks_port_ = 0;
  }
  connected_.store(false);
  if (process == nullptr) return;
  if (stdin_write != nullptr) {
    ::CloseHandle(stdin_write);  // closing stdin is the stop signal
  }
  if (::WaitForSingleObject(process, kStopWaitMs) != WAIT_OBJECT_0) {
    ::TerminateProcess(process, 1);
    ::WaitForSingleObject(process, kStopWaitMs);
  }
  if (stdout_read != nullptr) ::CloseHandle(stdout_read);
  if (reader_.joinable()) {
    ::CancelSynchronousIo(reader_.native_handle());
    reader_.join();
  }
  ::CloseHandle(process);
  helper_exited_.store(true);
}

void DirectEngine::ReleaseOuter(const std::string& owner) {
  // Decision and teardown under stop_mutex_: an AcquireOuter that
  // claimed (owners_ non-empty) before spawning can never be killed
  // by a release that checked the owner set earlier, and a release
  // that runs first only clears the old remnant before the claim.
  std::lock_guard<std::mutex> stop_lock(stop_mutex_);
  {
    std::lock_guard<std::mutex> lock(mutex_);
    owners_.erase(owner);
    if (!owners_.empty()) return;  // Winner still needs the core.
  }
  StopInternalLocked();
}

void DirectEngine::Stop() { ReleaseOuter(name()); }

}  // namespace tipstopnetwork
