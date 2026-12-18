#include "crash_selftest.h"

#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>

#include <cstdio>
#include <cstdlib>
#include <exception>
#include <fstream>
#include <future>
#include <string>

#include "engine_channel_handler.h"

namespace tipstopnetwork {
namespace {

std::wstring LocalAppDataDir() {
  wchar_t buf[MAX_PATH] = {};
  DWORD n = ::GetEnvironmentVariableW(L"LOCALAPPDATA", buf, MAX_PATH);
  std::wstring dir = n > 0 ? std::wstring(buf, n) : std::wstring(L".");
  dir += L"\\TipsTopNetwork";
  ::CreateDirectoryW(dir.c_str(), nullptr);
  return dir;
}

std::wstring CrashLogPath() { return LocalAppDataDir() + L"\\crash.log"; }

void WriteCrashLog(const std::string& what) {
  std::ofstream out(CrashLogPath(), std::ios::app);
  if (out) out << what << "\n";
}

void ShowCrashMessage() {
  ::MessageBoxW(nullptr,
                (L"TipsTopNetwork hit an unexpected error and has to "
                 L"close.\nDetails were written to:\n" +
                 CrashLogPath())
                    .c_str(),
                L"TipsTopNetwork", MB_OK | MB_ICONERROR);
}

LONG WINAPI CrashFilter(EXCEPTION_POINTERS* info) {
  char line[256];
  std::snprintf(line, sizeof(line),
                "unhandled exception code=0x%08lX address=%p",
                info != nullptr && info->ExceptionRecord != nullptr
                    ? info->ExceptionRecord->ExceptionCode
                    : 0UL,
                info != nullptr && info->ExceptionRecord != nullptr
                    ? info->ExceptionRecord->ExceptionAddress
                    : nullptr);
  WriteCrashLog(line);
  ShowCrashMessage();
  return EXCEPTION_EXECUTE_HANDLER;
}

void TerminateHandler() {
  WriteCrashLog("std::terminate called (unhandled C++ exception)");
  ShowCrashMessage();
  ::abort();
}

bool FileBesideExe(const std::wstring& exe_dir, const wchar_t* name) {
  DWORD attrs = ::GetFileAttributesW((exe_dir + L"\\" + name).c_str());
  return attrs != INVALID_FILE_ATTRIBUTES &&
         (attrs & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

}  // namespace

void InstallCrashLogger() {
  ::SetUnhandledExceptionFilter(CrashFilter);
  std::set_terminate(TerminateHandler);
}

int RunEngineSelfTest() {
  wchar_t buf[MAX_PATH * 4] = {};
  DWORD n = ::GetModuleFileNameW(nullptr, buf, ARRAYSIZE(buf));
  std::wstring exe_path(buf, n);
  size_t slash = exe_path.find_last_of(L"\\/");
  std::wstring exe_dir =
      slash == std::wstring::npos ? L"." : exe_path.substr(0, slash);

  std::string report;
  bool ok = true;
  auto check = [&](const std::string& name, bool passed) {
    report += (passed ? "PASS " : "FAIL ") + name + "\n";
    ok = ok && passed;
  };

  const wchar_t* required[] = {
      L"flutter_windows.dll",        L"data\\app.so",
      L"data\\icudtl.dat",           L"uac-direct.exe",
      L"uac-psiphon.exe",            L"tor.exe", L"geph5-client.exe",
      L"lyrebird.exe",               L"geoip",
      L"geoip6",                     L"tor-bridges-webtunnel.txt",
      L"server_entries.txt",         L"tipstopnetwork_tun_helper.exe",
      L"msvcp140.dll",               L"vcruntime140.dll",
      L"vcruntime140_1.dll",
  };
  for (const wchar_t* name : required) {
    std::string narrow;
    for (const wchar_t* c = name; *c != L'\0'; ++c) {
      narrow += static_cast<char>(*c);
    }
    check("beside-exe " + narrow, FileBesideExe(exe_dir, name));
  }

  bool future_throw_caught = false;
  try {
    auto future = std::async(std::launch::async, []() -> int {
      throw EngineError{"SELF_TEST", "probe"};
    });
    (void)future.get();
  } catch (const EngineError& e) {
    future_throw_caught = e.code == "SELF_TEST";
  } catch (...) {
  }
  check("EngineError through std::async future", future_throw_caught);

  bool stl_throw_caught = false;
  try {
    (void)std::stoll("not-a-number");
  } catch (const std::exception&) {
    stl_throw_caught = true;
  } catch (...) {
  }
  check("STL exception catch", stl_throw_caught);

  std::ofstream out(LocalAppDataDir() + L"\\self-test.txt", std::ios::trunc);
  if (out) out << report << (ok ? "SELF-TEST OK\n" : "SELF-TEST FAILED\n");
  return ok ? 0 : 2;
}

}  // namespace tipstopnetwork
