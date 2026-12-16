// TipsTopNetwork TUN helper (Windows) — protocol skeleton.
//
// Implements the stdin/stdout JSON Lines contract in README.md
// (start/status/stop, {id, ok, result|error}, exit on stdin close)
// but NOT the TUN itself: no Wintun adapter/forwarder is vendored or
// built in this repo yet, so `start` fails honestly with
// NOT_IMPLEMENTED and creates no adapter, routes or DNS changes
// (never a black hole). `status` reports the truthful stopped state
// and `stop` is an idempotent no-op success.
//
// Remaining work to make this real (in order):
//   1. Vendor Wintun (signed driver + wintun.dll) with its
//      license/NOTICE; load it dynamically next to this executable.
//   2. Elevation check -> PERMISSION_DENIED when not elevated.
//   3. Create adapter "TipsTopNetwork", set address/MTU/DNS/routes,
//      exclude the engine helper's own sockets from the TUN.
//   4. Packet forwarding TUN <-> winning engine's local SOCKS
//      (tun2socks-style TCP/UDP), with backpressure and counters.
//   5. Cleanup on stop/stdin-close/SIGTERM in contract order:
//      routes -> DNS restore -> adapter removal -> exit; report
//      CLEANUP_FAILED with the real reason, never swallow it.
// Until then this binary must never claim tunStarted.

#include <cctype>
#include <iostream>
#include <string>

namespace {

// Minimal field extraction for the flat request objects of this
// contract; not a general JSON parser.
bool ExtractId(const std::string& line, long long* id) {
  size_t pos = line.find("\"id\"");
  if (pos == std::string::npos) return false;
  pos = line.find(':', pos);
  if (pos == std::string::npos) return false;
  ++pos;
  while (pos < line.size() &&
         std::isspace(static_cast<unsigned char>(line[pos]))) {
    ++pos;
  }
  size_t end = pos;
  if (end < line.size() && line[end] == '-') ++end;
  while (end < line.size() &&
         std::isdigit(static_cast<unsigned char>(line[end]))) {
    ++end;
  }
  if (end == pos) return false;
  try {
    *id = std::stoll(line.substr(pos, end - pos));
  } catch (...) {
    return false;
  }
  return true;
}

bool ExtractMethod(const std::string& line, std::string* method) {
  size_t pos = line.find("\"method\"");
  if (pos == std::string::npos) return false;
  pos = line.find(':', pos);
  if (pos == std::string::npos) return false;
  pos = line.find('"', pos);
  if (pos == std::string::npos) return false;
  size_t end = line.find('"', pos + 1);
  if (end == std::string::npos) return false;
  *method = line.substr(pos + 1, end - pos - 1);
  return true;
}

void Respond(const std::string& json) {
  std::cout << json << "\n" << std::flush;
}

}  // namespace

int main() {
  std::string line;
  while (std::getline(std::cin, line)) {
    if (line.empty()) continue;
    long long id = 0;
    std::string method;
    if (!ExtractId(line, &id) || !ExtractMethod(line, &method)) {
      Respond("{\"id\":0,\"ok\":false,\"error\":{\"code\":\"INTERNAL\","
              "\"message\":\"malformed TUN helper request\"}}");
      continue;
    }
    const std::string prefix = "{\"id\":" + std::to_string(id);
    if (method == "start") {
      Respond(prefix +
              ",\"ok\":false,\"error\":{\"code\":\"NOT_IMPLEMENTED\","
              "\"message\":\"Windows TUN forwarding is not implemented: "
              "Wintun adapter/routes/DNS and packet forwarding to the "
              "engine SOCKS are not vendored or built in this repo yet; "
              "no adapter, routes or DNS were created\"}}");
    } else if (method == "status") {
      Respond(prefix +
              ",\"ok\":true,\"result\":{\"state\":\"stopped\","
              "\"tunStarted\":false}}");
    } else if (method == "stop") {
      Respond(prefix +
              ",\"ok\":true,\"result\":{\"stopped\":true,"
              "\"wasRunning\":false}}");
    } else {
      Respond(prefix +
              ",\"ok\":false,\"error\":{\"code\":\"INTERNAL\","
              "\"message\":\"unknown TUN helper method\"}}");
    }
  }
  return 0;  // stdin closed: parent gone, nothing was ever created.
}
