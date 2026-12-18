// TipsTopNetwork TUN helper (Windows), elevated.
// Strategy extracted from UAC SNI Spoofer Windows (GPL-3.0, Floxu1):
// sing-box TUN inbound (Wintun) with auto_route + strict_route,
// DNS hijack to remote DNS through the proxy, helper/app processes
// bypass direct (no loop), private addresses direct, final outbound
// = winning engine SOCKS. Windows system proxy is suspended while
// TUN is up and restored on cleanup. No fake adapter: ready is
// written only after sing-box stayed alive with the config checked.
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <shellapi.h>
#include <shlobj.h>
#include <wininet.h>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>
#pragma comment(lib, "shell32.lib")
#pragma comment(lib, "wininet.lib")
#pragma comment(lib, "advapi32.lib")
namespace {
std::wstring ExeDir() {
  wchar_t buf[MAX_PATH * 4];
  DWORD n = ::GetModuleFileNameW(nullptr, buf, ARRAYSIZE(buf));
  std::wstring p(buf, n);
  size_t s = p.find_last_of(L"\\/");
  return s == std::wstring::npos ? L"." : p.substr(0, s);
}
std::string WideToUtf8(const std::wstring& w) {
  int n = ::WideCharToMultiByte(CP_UTF8, 0, w.data(), (int)w.size(), nullptr, 0, nullptr, nullptr);
  std::string o((size_t)n, '\0');
  ::WideCharToMultiByte(CP_UTF8, 0, w.data(), (int)w.size(), o.data(), n, nullptr, nullptr);
  return o;
}
void WriteText(const std::wstring& p, const std::string& t) {
  std::ofstream o(p, std::ios::binary | std::ios::trunc); o << t;
}
bool Exists(const std::wstring& p) { return ::GetFileAttributesW(p.c_str()) != INVALID_FILE_ATTRIBUTES; }
std::string JsonEscape(const std::string& v) {
  std::string o;
  for (char c : v) {
    if (c == '"' || c == '\\') o += '\\';
    if ((unsigned char)c >= 0x20) o += c;
  }
  return o;
}
std::vector<std::string> ReadSplitFile(const std::wstring& path) {
  std::vector<std::string> names;
  if (path.empty()) return names;
  std::ifstream in(path);
  std::string line;
  while (std::getline(in, line)) {
    while (!line.empty() && (line.back()=='\r' || line.back()==' ')) line.pop_back();
    if (!line.empty()) names.push_back(line);
  }
  return names;
}
std::string ConfigJson(int socks_port, int mtu,
                       const std::vector<std::string>& split = {},
                       bool kill_switch = false) {
  std::string direct_processes =
      "\"TipFree.exe\",\"TipsTopNetwork.exe\",\"uac-direct.exe\","
      "\"uac-psiphon.exe\",\"tor.exe\",\"lyrebird.exe\",\"geph5-client.exe\","
      "\"sing-box.exe\",\"tipstopnetwork_tun_helper.exe\"";
  std::string direct_paths;
  for (const auto& n : split) {
    if (n.find('\\') != std::string::npos || n.find('/') != std::string::npos) {
      if (!direct_paths.empty()) direct_paths += ",";
      direct_paths += "\"" + JsonEscape(n) + "\"";
    } else {
      direct_processes += ",\"" + JsonEscape(n) + "\"";
    }
  }
  std::string path_rule;
  if (!direct_paths.empty()) {
    path_rule = "{\"process_path\":[" + direct_paths +
                "],\"action\":\"route\",\"outbound\":\"direct\"},";
  }
  std::ostringstream c;
  c << "{\"log\":{\"level\":\"warn\",\"timestamp\":true},"
    << "\"dns\":{\"servers\":[{\"type\":\"tcp\",\"tag\":\"remote-dns\",\"server\":\"1.1.1.1\",\"server_port\":53,\"detour\":\"proxy\"}],\"final\":\"remote-dns\",\"strategy\":\"ipv4_only\"},"
    << "\"inbounds\":[{\"type\":\"tun\",\"tag\":\"tun-in\",\"interface_name\":\"TipFree\","
    << "\"address\":[\"172.19.0.1/30\",\"fdfe:dcba:9876::1/126\"],\"mtu\":" << mtu
    << ",\"auto_route\":true,\"strict_route\":true,\"stack\":\"mixed\"}],"
    << "\"outbounds\":[{\"type\":\"socks\",\"tag\":\"proxy\",\"server\":\"127.0.0.1\",\"server_port\":"
    << socks_port << ",\"version\":\"5\"},{\"type\":\"direct\",\"tag\":\"direct\"},{\"type\":\"block\",\"tag\":\"block\"}],"
    << "\"route\":{\"auto_detect_interface\":true,\"rules\":["
    << path_rule
    << "{\"process_name\":[" << direct_processes
    << "],\"action\":\"route\",\"outbound\":\"direct\"},"
    << "{\"port\":53,\"action\":\"hijack-dns\"},"
    << "{\"ip_is_private\":true,\"action\":\"route\",\"outbound\":\"direct\"}],\"final\":\""
    << (kill_switch ? "block" : "proxy") << "\"}}";
  return c.str();
}
struct ProxyBackup { bool present=false; DWORD enable=0; std::wstring server, override_; bool has_server=false, has_override=false; };
const wchar_t* kProxyKey = L"Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings";
ProxyBackup SuspendSystemProxy() {
  ProxyBackup b; HKEY key=nullptr;
  if (::RegOpenKeyExW(HKEY_CURRENT_USER, kProxyKey, 0, KEY_READ|KEY_WRITE, &key)!=ERROR_SUCCESS) return b;
  DWORD type=0, size=sizeof(b.enable);
  if (::RegQueryValueExW(key,L"ProxyEnable",nullptr,&type,(BYTE*)&b.enable,&size)==ERROR_SUCCESS) b.present=true;
  wchar_t buf[1024]; size=sizeof(buf);
  if (::RegQueryValueExW(key,L"ProxyServer",nullptr,&type,(BYTE*)buf,&size)==ERROR_SUCCESS){b.has_server=true;b.server=buf;}
  size=sizeof(buf);
  if (::RegQueryValueExW(key,L"ProxyOverride",nullptr,&type,(BYTE*)buf,&size)==ERROR_SUCCESS){b.has_override=true;b.override_=buf;}
  DWORD off=0;
  ::RegSetValueExW(key,L"ProxyEnable",0,REG_DWORD,(BYTE*)&off,sizeof(off));
  ::RegCloseKey(key);
  ::InternetSetOptionW(nullptr, INTERNET_OPTION_SETTINGS_CHANGED, nullptr, 0);
  ::InternetSetOptionW(nullptr, INTERNET_OPTION_REFRESH, nullptr, 0);
  return b;
}
void RestoreSystemProxy(const ProxyBackup& b) {
  HKEY key=nullptr;
  if (::RegOpenKeyExW(HKEY_CURRENT_USER, kProxyKey, 0, KEY_WRITE, &key)!=ERROR_SUCCESS) return;
  if (b.present) ::RegSetValueExW(key,L"ProxyEnable",0,REG_DWORD,(BYTE*)&b.enable,sizeof(b.enable));
  else ::RegDeleteValueW(key,L"ProxyEnable");
  if (b.has_server) ::RegSetValueExW(key,L"ProxyServer",0,REG_SZ,(BYTE*)b.server.c_str(),(DWORD)((b.server.size()+1)*sizeof(wchar_t)));
  if (b.has_override) ::RegSetValueExW(key,L"ProxyOverride",0,REG_SZ,(BYTE*)b.override_.c_str(),(DWORD)((b.override_.size()+1)*sizeof(wchar_t)));
  ::RegCloseKey(key);
  ::InternetSetOptionW(nullptr, INTERNET_OPTION_SETTINGS_CHANGED, nullptr, 0);
  ::InternetSetOptionW(nullptr, INTERNET_OPTION_REFRESH, nullptr, 0);
}
HANDLE Spawn(const std::wstring& exe, std::wstring cmd, const std::wstring& dir) {
  STARTUPINFOW si{}; si.cb=sizeof(si); si.dwFlags=STARTF_USESHOWWINDOW; si.wShowWindow=SW_HIDE;
  PROCESS_INFORMATION pi{};
  if (!::CreateProcessW(exe.c_str(), cmd.data(), nullptr, nullptr, FALSE,
                        CREATE_NO_WINDOW, nullptr, dir.c_str(), &si, &pi)) return nullptr;
  ::CloseHandle(pi.hThread);
  return pi.hProcess;
}
int RunCheck(int socks_port) {
  std::wstring dir = ExeDir();
  std::wstring cfg = dir + L"\\tun-check-config.json";
  // Validate split + kill-switch shapes too (sample process name).
  WriteText(cfg, ConfigJson(socks_port, 1400, {"chrome.exe"}, true));
  HANDLE p = Spawn(dir+L"\\sing-box.exe",
                   L"\""+dir+L"\\sing-box.exe\" check -c \""+cfg+L"\"", dir);
  if (!p) return 2;
  ::WaitForSingleObject(p, 30000);
  DWORD code=1; ::GetExitCodeProcess(p,&code); ::CloseHandle(p);
  ::DeleteFileW(cfg.c_str());
  return (int)code;
}
}  // namespace
int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR, int) {
  int argc=0; LPWSTR* argv=::CommandLineToArgvW(::GetCommandLineW(), &argc);
  if (argc>=3 && std::wstring(argv[1])==L"--check") return RunCheck(_wtoi(argv[2]));
  bool kill_switch = std::wstring(argv[1])==L"--killswitch";
  if (argc<6 || (std::wstring(argv[1])!=L"--run" && !kill_switch)) return 2;
  int socks_port=_wtoi(argv[2]); int mtu=_wtoi(argv[3]);
  std::wstring status=argv[4], stop=argv[5];
  std::wstring split_file = argc>=7 ? argv[6] : L"";
  // Parent (TipFree.exe) pid: if the app dies without a stop file
  // (crash/kill), the helper must not leave TUN routes behind.
  DWORD parent_pid = argc>=8 ? (DWORD)_wtoi(argv[7]) : 0;
  HANDLE parent = parent_pid
      ? ::OpenProcess(SYNCHRONIZE, FALSE, parent_pid) : nullptr;
  if (!::IsUserAnAdmin()) { WriteText(status,"error Windows TUN requires administrator access"); return 3; }
  std::wstring dir=ExeDir();
  std::wstring singbox=dir+L"\\sing-box.exe";
  if (!Exists(singbox)) { WriteText(status,"error sing-box.exe not packaged next to the app"); return 4; }
  std::wstring cfg=status+L".singbox.json";
  WriteText(cfg, ConfigJson(socks_port, mtu>0?mtu:1400, ReadSplitFile(split_file), kill_switch));
  HANDLE check=Spawn(singbox, L"\""+singbox+L"\" check -c \""+cfg+L"\"", dir);
  if (!check) { WriteText(status,"error could not run sing-box config check"); return 5; }
  ::WaitForSingleObject(check,30000); DWORD code=1; ::GetExitCodeProcess(check,&code); ::CloseHandle(check);
  if (code!=0) { WriteText(status,"error sing-box TUN config check failed"); return 6; }
  ProxyBackup backup=SuspendSystemProxy();
  HANDLE proc=Spawn(singbox, L"\""+singbox+L"\" run -c \""+cfg+L"\"", dir);
  // UAC tun_guard KillOnCloseJob: sing-box dies with this helper, so
  // routes/adapter are removed even on a helper crash.
  HANDLE job = ::CreateJobObjectW(nullptr, nullptr);
  if (job && proc) {
    JOBOBJECT_EXTENDED_LIMIT_INFORMATION lim{};
    lim.BasicLimitInformation.LimitFlags =
        JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
    ::SetInformationJobObject(job, JobObjectExtendedLimitInformation,
                              &lim, sizeof(lim));
    ::AssignProcessToJobObject(job, proc);
  }
  if (!proc) { RestoreSystemProxy(backup); WriteText(status,"error could not start sing-box TUN"); return 7; }
  // Ready only if sing-box (adapter+routes) stays alive.
  if (::WaitForSingleObject(proc,3000)!=WAIT_TIMEOUT) {
    RestoreSystemProxy(backup);
    WriteText(status,"error sing-box TUN exited during startup (adapter/routes failed)");
    ::CloseHandle(proc); return 8;
  }
  WriteText(status,"ready");
  for (;;) {
    if (Exists(stop)) break;
    if (parent && ::WaitForSingleObject(parent,0)!=WAIT_TIMEOUT) break;
    if (::WaitForSingleObject(proc,500)!=WAIT_TIMEOUT) break;
  }
  if (parent) ::CloseHandle(parent);
  if (::WaitForSingleObject(proc,0)==WAIT_TIMEOUT) {
    ::TerminateProcess(proc,1);
    ::WaitForSingleObject(proc,5000);
  }
  ::CloseHandle(proc);
  RestoreSystemProxy(backup);
  ::DeleteFileW(cfg.c_str());
  WriteText(status,"stopped");
  return 0;
}
