// TipsTopNetwork redesign — Windows engine channel handler (skeleton).
// See engine_channel_handler.h and docs/NATIVE-BRIDGE.md for the contract.
//
// Threading note: phase calls block (scan/start/probe), so each runs on a
// worker thread; the MethodResult is completed via the platform task
// runner pattern of the generated runner. In this skeleton the result is
// completed from the worker thread guarded by a shared_ptr — when the
// real Flutter runner is generated, route completions through the
// platform thread (FlutterDesktopMessenger / task runner) instead.
// NOT built or verified in this environment (no Flutter/Windows SDK).

#include "engine_channel_handler.h"

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>

#include <algorithm>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <chrono>
#include <future>
#include <thread>
#include <shellapi.h>
#include <tlhelp32.h>
#include <set>
#include "windows_tun.h"
#include <utility>

namespace tipstopnetwork {
namespace {

constexpr int64_t kDefaultTimeoutMs = 60000;
constexpr int64_t kMaxTimeoutMs = 300000;
constexpr int64_t kDefaultMtu = 1500;

using flutter::EncodableList;
using flutter::EncodableMap;
using flutter::EncodableValue;

const EncodableValue* FindArg(const EncodableMap& args, const char* key) {
  auto it = args.find(EncodableValue(key));
  return it == args.end() ? nullptr : &it->second;
}

std::string StringArg(const EncodableMap& args, const char* key,
                      const std::string& fallback = "") {
  const EncodableValue* v = FindArg(args, key);
  if (v != nullptr && std::holds_alternative<std::string>(*v)) {
    return std::get<std::string>(*v);
  }
  return fallback;
}

int64_t IntArg(const EncodableMap& args, const char* key, int64_t fallback) {
  const EncodableValue* v = FindArg(args, key);
  if (v != nullptr && std::holds_alternative<int64_t>(*v)) {
    return std::get<int64_t>(*v);
  }
  if (v != nullptr && std::holds_alternative<int32_t>(*v)) {
    return std::get<int32_t>(*v);
  }
  return fallback;
}

std::vector<std::string> StringListArg(const EncodableMap& args,
                                       const char* key) {
  std::vector<std::string> out;
  const EncodableValue* v = FindArg(args, key);
  if (v != nullptr && std::holds_alternative<EncodableList>(*v)) {
    for (const auto& item : std::get<EncodableList>(*v)) {
      if (std::holds_alternative<std::string>(item)) {
        out.push_back(std::get<std::string>(item));
      }
    }
  }
  return out;
}

std::string Join(const std::vector<std::string>& parts) {
  std::string out;
  for (size_t i = 0; i < parts.size(); ++i) {
    if (i != 0) out += ", ";
    out += parts[i];
  }
  return out;
}

}  // namespace

// ---------------------------------------------------------------- registry

EngineRegistry& EngineRegistry::Instance() {
  static EngineRegistry instance;
  return instance;
}

void EngineRegistry::Register(std::shared_ptr<NativeEngine> engine) {
  std::lock_guard<std::mutex> lock(mutex_);
  engines_[engine->name()] = std::move(engine);
}

NativeEngine* EngineRegistry::Get(const std::string& name) {
  std::lock_guard<std::mutex> lock(mutex_);
  auto it = engines_.find(name);
  return it == engines_.end() ? nullptr : it->second.get();
}

void EngineRegistry::StopAll() {
  std::vector<std::shared_ptr<NativeEngine>> engines;
  {
    std::lock_guard<std::mutex> lock(mutex_);
    for (const auto& kv : engines_) engines.push_back(kv.second);
  }
  for (const auto& engine : engines) {
    try { engine->Stop(); } catch (...) {}
  }
}

namespace {
// Live connection truth, shared by connectionStatus and the tray.
// Root cause of a real 3.0.19/3.0.20 bug: connectionStatus always
// answered connected=false on Windows, so Dart's resume sync tore
// down a healthy UI connection and engaged the Kill Switch.
std::mutex g_state_mutex;
std::map<std::string, bool> g_running;
bool g_tun_up = false;
std::string g_tun_engine;
int64_t g_connected_at_ms = 0;
void MarkRunning(const std::string& engine, bool running) {
  std::lock_guard<std::mutex> lock(g_state_mutex);
  g_running[engine] = running;
  if (!running && g_tun_engine == engine) {
    g_tun_up = false;
    g_tun_engine.clear();
    g_connected_at_ms = 0;
  }
}
void MarkTunUp(const std::string& engine) {
  std::lock_guard<std::mutex> lock(g_state_mutex);
  g_tun_up = true;
  g_tun_engine = engine;
  g_connected_at_ms =
      std::chrono::duration_cast<std::chrono::milliseconds>(
          std::chrono::system_clock::now().time_since_epoch())
          .count();
}
}  // namespace

bool AnyEngineRunning() {
  std::lock_guard<std::mutex> lock(g_state_mutex);
  for (const auto& kv : g_running) {
    if (kv.second) return true;
  }
  return false;
}
bool TunIsUp() {
  std::lock_guard<std::mutex> lock(g_state_mutex);
  return g_tun_up;
}

void ShutdownEngines() {
  // Kill Switch TUN first (it owns no engine), then every engine:
  // each Stop tears down its TUN helper (system proxy restored by the
  // helper) and child processes. Idempotent; safe when disconnected.
  // Bounded: a wedged engine/helper must never trap the window close
  // (CI: close hung >30s). 12s is ample for TUN helper stop+proxy
  // restore; after that we proceed and the helper's parent guard
  // cleans up routes/proxy when this process exits.
  auto work = std::async(std::launch::async, []() {
    try { WindowsTun::KillSwitchTun().Stop(); } catch (...) {}
    EngineRegistry::Instance().StopAll();
  });
  work.wait_for(std::chrono::seconds(12));
  std::lock_guard<std::mutex> lock(g_state_mutex);
  g_running.clear();
  g_tun_up = false;
  g_tun_engine.clear();
  g_connected_at_ms = 0;
}

std::vector<std::string> EngineRegistry::RegisteredNames() {
  std::lock_guard<std::mutex> lock(mutex_);
  std::vector<std::string> names;
  for (const auto& kv : engines_) names.push_back(kv.first);
  return names;
}

// ----------------------------------------------------------------- handler

namespace {
// Set by the handler ctor; engines emit from worker threads.
std::mutex g_progress_mutex;
flutter::MethodChannel<EncodableValue>* g_progress_channel = nullptr;

// Platform-thread poster. MethodResult completion and InvokeMethod
// must run on the platform (UI) thread; completing them from engine
// worker threads is undefined behaviour in the Windows embedder and
// can take the whole process down with no error shown. A message-only
// window created on the platform thread (handler ctor) receives the
// work items; every worker-thread completion goes through here.
constexpr UINT kPostToPlatformMessage = WM_APP + 0x54;
HWND g_post_window = nullptr;
bool g_shutting_down = false;
DWORD g_platform_thread_id = 0;

LRESULT CALLBACK PostWindowProc(HWND hwnd, UINT message, WPARAM wparam,
                                LPARAM lparam) {
  if (message == kPostToPlatformMessage) {
    auto* work = reinterpret_cast<std::function<void()>*>(lparam);
    if (work != nullptr) {
      try {
        (*work)();
      } catch (...) {
        // A completion must never kill the message loop.
      }
      delete work;
    }
    return 0;
  }
  return ::DefWindowProcW(hwnd, message, wparam, lparam);
}

void EnsurePostWindow() {
  g_platform_thread_id = ::GetCurrentThreadId();
  if (g_post_window != nullptr) return;
  WNDCLASSW wc{};
  wc.lpfnWndProc = PostWindowProc;
  wc.hInstance = ::GetModuleHandleW(nullptr);
  wc.lpszClassName = L"TipsTopNetworkPlatformPoster";
  ::RegisterClassW(&wc);
  g_post_window = ::CreateWindowExW(0, wc.lpszClassName, L"", 0, 0, 0, 0, 0,
                                    HWND_MESSAGE, nullptr, wc.hInstance,
                                    nullptr);
}

void PostToPlatform(std::function<void()> work) {
  if (g_shutting_down) return;  // window/messenger dying: drop, never run inline
  if (g_post_window == nullptr ||
      ::GetCurrentThreadId() == g_platform_thread_id) {
    work();
    return;
  }
  auto* heap_work = new std::function<void()>(std::move(work));
  if (!::PostMessageW(g_post_window, kPostToPlatformMessage, 0,
                      reinterpret_cast<LPARAM>(heap_work))) {
    // Posting failed (window gone): run inline rather than lose the
    // result and leave Dart waiting forever.
    (*heap_work)();
    delete heap_work;
  }
}
}  // namespace

void EmitEngineProgress(const std::string& engine,
                        const std::string& detail) {
  PostToPlatform([engine, detail]() {
    std::lock_guard<std::mutex> lock(g_progress_mutex);
    if (g_progress_channel == nullptr) return;
    EncodableMap args;
    args[EncodableValue("engine")] = EncodableValue(engine);
    args[EncodableValue("detail")] = EncodableValue(detail);
    g_progress_channel->InvokeMethod(
        "engineProgress", std::make_unique<EncodableValue>(args));
  });
}


namespace {
// Theme mode persistence (Settings only): a small text file under
// %LOCALAPPDATA%\TipsTopNetwork. Missing/invalid = no saved choice,
// and the Dart side then defaults to light, never to system.
std::filesystem::path ThemeModeFile() {
  char* buf = nullptr;
  size_t len = 0;
  _dupenv_s(&buf, &len, "LOCALAPPDATA");
  std::filesystem::path dir =
      buf != nullptr ? std::filesystem::path(buf) / "TipsTopNetwork"
                     : std::filesystem::temp_directory_path() / "TipsTopNetwork";
  std::free(buf);
  return dir / "theme_mode.txt";
}
std::filesystem::path LanguageFile() {
  return ThemeModeFile().parent_path() / "language.txt";
}
std::filesystem::path SplitFile() {
  return ThemeModeFile().parent_path() / "split-processes.txt";
}
std::filesystem::path KillSwitchFile() {
  return ThemeModeFile().parent_path() / "kill_switch.txt";
}
bool ReadKillSwitch() {
  std::ifstream in(KillSwitchFile());
  std::string v;
  return in && std::getline(in, v) && v == "1";
}
bool ValidThemeMode(const std::string& m) {
  return m == "system" || m == "light" || m == "dark" || m == "black";
}
}  // namespace

EngineChannelHandler::EngineChannelHandler(flutter::BinaryMessenger* messenger)
    : channel_(std::make_unique<flutter::MethodChannel<EncodableValue>>(
          messenger, "tipstopnetwork/engine",
          &flutter::StandardMethodCodec::GetInstance())) {
  EnsurePostWindow();
  {
    std::lock_guard<std::mutex> lock(g_progress_mutex);
    g_progress_channel = channel_.get();
  }
  channel_->SetMethodCallHandler(
      [this](const flutter::MethodCall<EncodableValue>& call,
             std::unique_ptr<flutter::MethodResult<EncodableValue>> result) {
        HandleMethodCall(call, std::move(result));
      });
}

EngineChannelHandler::~EngineChannelHandler() {
  g_shutting_down = true;
  if (g_post_window != nullptr) {
    ::DestroyWindow(g_post_window);
    g_post_window = nullptr;
  }
  {
    std::lock_guard<std::mutex> lock(g_progress_mutex);
    if (g_progress_channel == channel_.get()) g_progress_channel = nullptr;
  }
  channel_->SetMethodCallHandler(nullptr);
}

void EngineChannelHandler::HandleMethodCall(
    const flutter::MethodCall<EncodableValue>& call,
    std::unique_ptr<flutter::MethodResult<EncodableValue>> result) {
  const std::string& method = call.method_name();
  const EncodableMap* args =
      std::get_if<EncodableMap>(call.arguments());
  // Dart sends {engine, params:{lock, selected, ...}} — the phase
  // arguments live INSIDE params, not at the top level. Merge params
  // under the top level (top level wins) so lock/selected/timeoutMs/
  // mtu/dns/requestId are found wherever the caller put them. A null
  // params.lock stays null and reads as "no lock" below.
  EncodableMap merged;
  if (args != nullptr) {
    const EncodableValue* params = FindArg(*args, "params");
    if (params != nullptr &&
        std::holds_alternative<EncodableMap>(*params)) {
      merged = std::get<EncodableMap>(*params);
    }
    for (const auto& kv : *args) merged[kv.first] = kv.second;
  }
  const EncodableMap& a = merged;

  const bool is_phase = method == "scan" || method == "start" ||
                        method == "probeTraffic" || method == "proveExit" ||
                        method == "startTun";
  if (method == "shareLog") {
    // Windows: save the (already redacted) log as a .txt file under
    // Documents/TipsTopNetwork and return its path.
    std::string filename = StringArg(a, "filename", "tipstopnetwork-log.txt");
    filename = std::filesystem::path(filename).filename().string();
    if (filename.empty()) filename = "tipstopnetwork-log.txt";
    char* profile_buf = nullptr;
    size_t profile_len = 0;
    _dupenv_s(&profile_buf, &profile_len, "USERPROFILE");
    const std::string profile_str = profile_buf != nullptr ? profile_buf : "";
    std::free(profile_buf);
    const char* profile = profile_str.empty() ? nullptr : profile_str.c_str();
    std::filesystem::path dir =
        (profile != nullptr ? std::filesystem::path(profile) / "Documents"
                            : std::filesystem::temp_directory_path()) /
        "TipsTopNetwork";
    std::error_code ec;
    std::filesystem::create_directories(dir, ec);
    const std::filesystem::path file = dir / filename;
    std::ofstream out(file, std::ios::binary | std::ios::trunc);
    if (!out) {
      result->Error("SHARE_LOG_FAILED", "cannot write " + file.string());
      return;
    }
    out << StringArg(a, "text");
    out.close();
    if (!out) {
      result->Error("SHARE_LOG_FAILED", "cannot write " + file.string());
      return;
    }
    result->Success(EncodableValue(file.string()));
    return;
  }
  if (method == "updateDir") {
    // Windows update downloads land under %LOCALAPPDATA%\TipsTopNetwork\updates.
    std::filesystem::path dir = ThemeModeFile().parent_path() / "updates";
    std::error_code ec;
    std::filesystem::create_directories(dir, ec);
    result->Success(EncodableValue(dir.string()));
    return;
  }
  if (method == "installUpdate") {
    // Launch the verified Windows Setup.exe (size+SHA checked in Dart
    // before this call). Root cause of 3.0.18: Windows downloaded the
    // Android APK and `installApk` did not exist here at all.
    const std::string path = StringArg(a, "path");
    std::error_code ec;
    if (path.empty() || !std::filesystem::is_regular_file(path, ec) ||
        std::filesystem::path(path).extension() != ".exe") {
      result->Error("INSTALL_FAILED",
                    "update Setup.exe missing or not an exe: " + path);
      return;
    }
    std::wstring wide_path = std::filesystem::path(path).wstring();
    HINSTANCE launched = ::ShellExecuteW(nullptr, L"open", wide_path.c_str(),
                                         nullptr, nullptr, SW_SHOWNORMAL);
    if (reinterpret_cast<INT_PTR>(launched) <= 32) {
      result->Error("INSTALL_FAILED",
                    "could not launch update Setup.exe: " + path);
      return;
    }
    result->Success(EncodableValue(true));
    return;
  }
  if (method == "connectionStatus") {
    // Real native truth: connected only when an engine start AND the
    // TUN both succeeded and neither has been stopped since.
    std::lock_guard<std::mutex> lock(g_state_mutex);
    const bool engine_up =
        !g_tun_engine.empty() && g_running[g_tun_engine];
    result->Success(EncodableValue(EncodableMap{
        {EncodableValue("connected"),
         EncodableValue(g_tun_up && engine_up)},
        {EncodableValue("tunUp"), EncodableValue(g_tun_up)},
        {EncodableValue("engine"), EncodableValue(g_tun_engine)},
        {EncodableValue("connectedAtMs"),
         EncodableValue(g_connected_at_ms)},
    }));
    return;
  }
  if (method == "getThemeMode") {
    std::ifstream in(ThemeModeFile());
    std::string mode;
    if (in && std::getline(in, mode) && ValidThemeMode(mode)) {
      result->Success(EncodableValue(mode));
    } else {
      result->Success(EncodableValue());
    }
    return;
  }
  if (method == "setThemeMode") {
    const std::string mode = StringArg(a, "mode");
    if (!ValidThemeMode(mode)) {
      result->Error("INVALID_ARGUMENT", "unknown theme mode");
      return;
    }
    std::error_code ec;
    std::filesystem::create_directories(ThemeModeFile().parent_path(), ec);
    std::ofstream out(ThemeModeFile(), std::ios::binary | std::ios::trunc);
    out << mode;
    out.close();
    if (!out) {
      result->Error("THEME_SAVE_FAILED", "cannot save theme mode");
      return;
    }
    result->Success(EncodableValue(true));
    return;
  }
  if (method == "getLanguage") {
    std::ifstream in(LanguageFile());
    std::string lang;
    if (in && std::getline(in, lang) && (lang == "fa" || lang == "en")) {
      result->Success(EncodableValue(lang));
    } else {
      result->Success(EncodableValue());
    }
    return;
  }
  if (method == "setLanguage") {
    const std::string lang = StringArg(a, "lang");
    if (lang != "fa" && lang != "en") {
      result->Error("INVALID_ARGUMENT", "unknown language");
      return;
    }
    std::error_code ec;
    std::filesystem::create_directories(LanguageFile().parent_path(), ec);
    std::ofstream out(LanguageFile(), std::ios::binary | std::ios::trunc);
    out << lang;
    out.close();
    if (!out) {
      result->Error("LANGUAGE_SAVE_FAILED", "cannot save language");
      return;
    }
    result->Success(EncodableValue(true));
    return;
  }
  if (method == "getSplitSelection") {
    EncodableList out;
    std::ifstream in(SplitFile());
    std::string line;
    while (std::getline(in, line)) {
      if (!line.empty() && line.back() == '\r') line.pop_back();
      if (!line.empty()) out.push_back(EncodableValue(line));
    }
    result->Success(EncodableValue(out));
    return;
  }
  if (method == "setSplitSelection") {
    std::error_code ec;
    std::filesystem::create_directories(SplitFile().parent_path(), ec);
    std::ofstream out(SplitFile(), std::ios::binary | std::ios::trunc);
    for (const auto& name : StringListArg(a, "packages")) {
      if (!name.empty()) out << name << "\n";
    }
    result->Success(EncodableValue(true));
    return;
  }
  if (method == "listSplitCandidates") {
    // Installed apps (Uninstall registry, real display name + exe
    // path) merged with running processes. Selection id is the exe
    // path when known (sing-box process_path) else the exe name
    // (process_name): ticked apps go direct, the rest via VPN —
    // e.g. one browser through VPN, another on Iranian internet.
    std::set<std::string> seen;
    EncodableList out;
    auto add_candidate = [&](const std::string& name, const std::string& id) {
      if (name.empty() || id.empty() || !seen.insert(id).second) return;
      EncodableMap item;
      item[EncodableValue("name")] = EncodableValue(name);
      item[EncodableValue("id")] = EncodableValue(id);
      item[EncodableValue("icon")] = EncodableValue();
      out.push_back(EncodableValue(item));
    };
    auto wide_to_utf8 = [](const std::wstring& wide) {
      int n = ::WideCharToMultiByte(CP_UTF8, 0, wide.data(),
                                    (int)wide.size(), nullptr, 0,
                                    nullptr, nullptr);
      std::string out((size_t)n, '\0');
      ::WideCharToMultiByte(CP_UTF8, 0, wide.data(), (int)wide.size(),
                            out.data(), n, nullptr, nullptr);
      return out;
    };
    const wchar_t* uninstall =
        L"Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall";
    for (HKEY root : {HKEY_LOCAL_MACHINE, HKEY_CURRENT_USER}) {
      for (DWORD view : {KEY_WOW64_64KEY, KEY_WOW64_32KEY}) {
        HKEY key = nullptr;
        if (::RegOpenKeyExW(root, uninstall, 0, KEY_READ | view, &key) !=
            ERROR_SUCCESS) {
          continue;
        }
        wchar_t sub[512];
        for (DWORD i = 0;; ++i) {
          DWORD sub_len = ARRAYSIZE(sub);
          if (::RegEnumKeyExW(key, i, sub, &sub_len, nullptr, nullptr,
                              nullptr, nullptr) != ERROR_SUCCESS) {
            break;
          }
          HKEY app = nullptr;
          if (::RegOpenKeyExW(key, sub, 0, KEY_READ | view, &app) !=
              ERROR_SUCCESS) {
            continue;
          }
          auto read_str = [&](const wchar_t* value) {
            wchar_t buf[1024];
            DWORD size = sizeof(buf);
            DWORD type = 0;
            if (::RegQueryValueExW(app, value, nullptr, &type, (BYTE*)buf,
                                   &size) == ERROR_SUCCESS &&
                (type == REG_SZ || type == REG_EXPAND_SZ)) {
              return std::wstring(buf);
            }
            return std::wstring();
          };
          std::wstring display = read_str(L"DisplayName");
          std::wstring icon = read_str(L"DisplayIcon");
          ::RegCloseKey(app);
          if (display.empty() || icon.empty()) continue;
          // DisplayIcon: "C:\path\app.exe",0 or C:\path\app.exe,0
          std::wstring exe = icon;
          if (!exe.empty() && exe.front() == L'"') {
            size_t end = exe.find(L'"', 1);
            if (end != std::wstring::npos) exe = exe.substr(1, end - 1);
          } else {
            size_t comma = exe.rfind(L",");
            if (comma != std::wstring::npos) exe = exe.substr(0, comma);
          }
          std::wstring lower = exe;
          for (auto& c : lower) c = (wchar_t)::towlower(c);
          if (lower.size() < 4 ||
              lower.compare(lower.size() - 4, 4, L".exe") != 0) {
            continue;
          }
          add_candidate(wide_to_utf8(display), wide_to_utf8(exe));
        }
        ::RegCloseKey(key);
      }
    }
    HANDLE snap = ::CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap != INVALID_HANDLE_VALUE) {
      PROCESSENTRY32W entry{};
      entry.dwSize = sizeof(entry);
      if (::Process32FirstW(snap, &entry)) {
        do {
          std::string name = wide_to_utf8(entry.szExeFile);
          add_candidate(name, name);
        } while (::Process32NextW(snap, &entry));
      }
      ::CloseHandle(snap);
    }
    result->Success(EncodableValue(out));
    return;
  }
  if (method == "getKillSwitch") {
    result->Success(EncodableValue(ReadKillSwitch()));
    return;
  }
  if (method == "setKillSwitch") {
    const EncodableValue* v = FindArg(a, "on");
    bool on = v != nullptr && std::holds_alternative<bool>(*v) &&
              std::get<bool>(*v);
    std::error_code ec;
    std::filesystem::create_directories(KillSwitchFile().parent_path(), ec);
    std::ofstream out(KillSwitchFile(), std::ios::binary | std::ios::trunc);
    out << (on ? "1" : "0");
    if (!on) WindowsTun::KillSwitchTun().Stop();
    result->Success(EncodableValue(true));
    return;
  }
  if (method == "killSwitchEngage") {
    if (!ReadKillSwitch()) {
      result->Success(EncodableValue(false));
      return;
    }
    auto shared = std::shared_ptr<flutter::MethodResult<EncodableValue>>(
        result.release());
    std::thread([shared]() {
      try {
        WindowsTun::KillSwitchTun().StartKillSwitch(30000);
        PostToPlatform([shared]() {
          shared->Success(EncodableValue(true));
        });
      } catch (const EngineError& e) {
        std::string msg = e.message;
        PostToPlatform([shared, msg]() {
          shared->Error("KILL_SWITCH_FAILED", msg);
        });
      }
    }).detach();
    return;
  }
  if (method == "killSwitchBlocking") {
    result->Success(EncodableValue(WindowsTun::KillSwitchTun().Running()));
    return;
  }
  if (method == "openBatterySettings" ||
      method == "requestNotificationPermission") {
    result->Success(EncodableValue(false));
    return;
  }
  if (method == "requestVpnConsent") {
    // Windows has no VPN consent dialog; elevation is the TUN helper's
    // job and surfaces as PERMISSION_DENIED from startTun if missing.
    result->Success(EncodableValue(true));
    return;
  }
  if (!is_phase && method != "stop") {
    result->NotImplemented();
    return;
  }

  const std::string engine_name = StringArg(a, "engine");
  if (engine_name.empty()) {
    result->Error("INVALID_ARGUMENT", "missing 'engine'");
    return;
  }

  // stop: idempotent cleanup, truthful even for unregistered engines.
  if (method == "stop") {
    {
      std::lock_guard<std::mutex> lock(mutex_);
      for (auto& kv : in_flight_) {
        if (kv.first.rfind(engine_name + ":", 0) == 0) kv.second->store(true);
      }
    }
    bool was_running = false;
    {
      std::lock_guard<std::mutex> lock(g_state_mutex);
      was_running = g_running[engine_name];
    }
    MarkRunning(engine_name, false);
    NativeEngine* engine = EngineRegistry::Instance().Get(engine_name);
    if (engine == nullptr) {
      result->Success(EncodableValue(EncodableMap{
          {EncodableValue("stopped"), EncodableValue(true)},
          {EncodableValue("wasRunning"), EncodableValue(false)},
      }));
      return;
    }
    auto shared_result =
        std::shared_ptr<flutter::MethodResult<EncodableValue>>(std::move(result));
    std::thread([engine, engine_name, was_running, shared_result]() {
      auto succeed = [shared_result, was_running]() {
        PostToPlatform([shared_result, was_running]() {
          shared_result->Success(EncodableValue(EncodableMap{
              {EncodableValue("stopped"), EncodableValue(true)},
              {EncodableValue("wasRunning"), EncodableValue(was_running)},
          }));
        });
      };
      auto fail = [shared_result, engine_name](const std::string& message) {
        PostToPlatform([shared_result, message]() {
          shared_result->Error("CLEANUP_FAILED", message);
        });
      };
      try {
        engine->Stop();
        succeed();
      } catch (const EngineError& e) {
        fail("stop '" + engine_name + "': " + e.message);
      } catch (const std::exception& e) {
        fail("stop '" + engine_name + "': " + e.what());
      } catch (...) {
        fail("stop '" + engine_name + "': unknown native error");
      }
    }).detach();
    return;
  }

  NativeEngine* engine = EngineRegistry::Instance().Get(engine_name);
  if (engine == nullptr) {
    // Honest failure: the core is not wired into the redesign yet.
    result->Error("NOT_IMPLEMENTED",
                  "engine '" + engine_name + "' is not wired yet (registered: " +
                      Join(EngineRegistry::Instance().RegisteredNames()) + ")",
                  EncodableValue(EncodableMap{
                      {EncodableValue("engine"), EncodableValue(engine_name)},
                      {EncodableValue("phase"), EncodableValue(method)},
                  }));
    return;
  }

  const int64_t timeout_ms = std::clamp(
      IntArg(a, "timeoutMs", kDefaultTimeoutMs), int64_t{1000}, kMaxTimeoutMs);
  std::string request_id = StringArg(a, "requestId");
  if (request_id.empty()) {
    request_id = engine_name + ":" + method + ":" +
                 std::to_string(std::chrono::steady_clock::now()
                                    .time_since_epoch()
                                    .count());
  }
  auto cancelled = std::make_shared<std::atomic<bool>>(false);
  {
    std::lock_guard<std::mutex> lock(mutex_);
    in_flight_[request_id] = cancelled;
  }

  const std::string lock = StringArg(a, "lock");
  const bool has_lock = FindArg(a, "lock") != nullptr &&
                        std::holds_alternative<std::string>(*FindArg(a, "lock"));
  const std::string selected = StringArg(a, "selected");
  const bool has_selected =
      FindArg(a, "selected") != nullptr &&
      std::holds_alternative<std::string>(*FindArg(a, "selected"));
  const int64_t mtu = IntArg(a, "mtu", kDefaultMtu);
  std::vector<std::string> dns = StringListArg(a, "dns");
  if (dns.empty()) dns = {"1.1.1.1", "8.8.8.8"};

  auto shared_result =
      std::shared_ptr<flutter::MethodResult<EncodableValue>>(std::move(result));

  std::thread([this, engine, engine_name, method, timeout_ms, request_id,
               cancelled, lock, has_lock, selected, has_selected, mtu, dns,
               shared_result]() {
    auto finish = [this, request_id]() {
      std::lock_guard<std::mutex> lock(mutex_);
      in_flight_.erase(request_id);
    };
    auto cleanup = [this, engine, engine_name]() {
      MarkRunning(engine_name, false);
      try {
        engine->Stop();
      } catch (...) {
        // Phase already failed with its real reason; don't mask it.
      }
    };

    auto future = std::async(std::launch::async, [&]() -> EncodableValue {
      if (method == "scan") {
        return EncodableValue(engine->Scan(
            has_lock ? &lock : nullptr, timeout_ms, *cancelled));
      }
      if (method == "start") {
        engine->Start(has_selected ? &selected : nullptr,
                      has_lock ? &lock : nullptr, timeout_ms, *cancelled);
        if (cancelled->load()) {
          // Timed out / stopped while start was finishing: the
          // cleanup path already ran (or is running); do not mark
          // the engine running on a late success.
          throw EngineError{"CANCELLED", "phase 'start' cancelled"};
        }
        MarkRunning(engine_name, true);
        return EncodableValue(EncodableMap{
            {EncodableValue("started"), EncodableValue(true)}});
      }
      if (method == "probeTraffic") {
        return EncodableValue(EncodableMap{
            {EncodableValue("pingMs"),
             EncodableValue(engine->ProbeTraffic(timeout_ms, *cancelled))}});
      }
      if (method == "proveExit") {
        return EncodableValue(engine->ProveExit(timeout_ms, *cancelled));
      }
      // startTun
      engine->StartTun(mtu, dns, timeout_ms, *cancelled);
      if (cancelled->load()) {
        throw EngineError{"CANCELLED", "phase 'startTun' cancelled"};
      }
      MarkTunUp(engine_name);
      return EncodableValue(EncodableMap{
          {EncodableValue("tunStarted"), EncodableValue(true)}});
    });

    auto succeed = [shared_result](EncodableValue value) {
      PostToPlatform([shared_result, value]() mutable {
        shared_result->Success(value);
      });
    };
    auto fail = [shared_result](const std::string& code,
                                const std::string& message) {
      PostToPlatform([shared_result, code, message]() {
        shared_result->Error(code, message);
      });
    };
    if (future.wait_for(std::chrono::milliseconds(timeout_ms)) ==
        std::future_status::timeout) {
      cancelled->store(true);
      cleanup();
      fail("TIMEOUT", "phase '" + method + "' for '" + engine_name +
                          "' exceeded " + std::to_string(timeout_ms) +
                          "ms");
      finish();
      return;
    }
    try {
      EncodableValue value = future.get();
      if (cancelled->load()) {
        cleanup();
        fail("CANCELLED", "phase '" + method + "' cancelled");
      } else {
        succeed(value);
      }
    } catch (const EngineError& e) {
      if (cancelled->load()) {
        cleanup();
        fail("CANCELLED", "phase '" + method + "' cancelled");
      } else {
        fail(e.code, e.message);
      }
    } catch (const std::exception& e) {
      fail("INTERNAL", e.what());
    } catch (...) {
      // Never let an unknown native throw escape the worker thread:
      // that is std::terminate and the app vanishes with no error.
      fail("INTERNAL", "unknown native error in phase '" + method +
                           "' for '" + engine_name + "'");
    }
    finish();
  }).detach();
}

}  // namespace tipstopnetwork
