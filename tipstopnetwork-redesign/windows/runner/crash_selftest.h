#pragma once

namespace tipstopnetwork {

// Installs unhandled-exception / terminate handlers that write
// %LOCALAPPDATA%\TipsTopNetwork\crash.log and tell the user where it
// is. The app must never vanish silently (2026-12-18: pressing
// Connect closed the Windows build with no error shown).
void InstallCrashLogger();

// `TipsTopNetwork.exe --engine-self-test`: regression-tests the exact
// failure above — EngineError thrown inside std::async and caught
// through the future (aborts when STL exceptions are disabled) — plus
// every helper/DLL the engines need beside the exe, resolved from the
// exe directory, never the working directory. Writes
// %LOCALAPPDATA%\TipsTopNetwork\self-test.txt. Returns 0 on pass.
int RunEngineSelfTest();

}  // namespace tipstopnetwork
