"""Administrator elevation gate for TUN / Kill Switch (3.1.1 fix).

Device bug (Armin, 2026-12-19): the app was opened normally
(non-admin), Kill Switch was on and mode was TUN, so every connect
died with the raw error "Kill Switch needs administrator access on
Windows (WFP); it is NOT active" — no UAC prompt, no way forward.

Root cause: TUN (sing-box) and the WFP Kill Switch both need
administrator rights, but nothing checked that before connecting or
offered elevation. This module is the pure decision layer plus the
real ``ShellExecuteExW`` "runas" relaunch:

- ``needs_elevation`` decides, before any engine/output starts,
  whether the chosen mode + Kill Switch can work unelevated.
  Proxy/local without Kill Switch never need admin.
- ``relaunch_as_admin`` asks Windows for elevation (real UAC). The
  elevated copy gets ``--elevated-handoff <pid> --connect-after-start``
  so it waits for this instance to release the single-instance lock
  and then continues the very connect the user asked for, with the
  settings already saved by the caller. A declined UAC prompt
  (ERROR_CANCELLED) is reported as ``cancelled`` — the caller shows
  the choice dialog again instead of crashing or looping.
"""

from __future__ import annotations

import os
import sys
from dataclasses import dataclass

# Connect choices offered by the elevation dialog.
CHOICE_ADMIN = "admin"            # relaunch elevated, auto-connect
CHOICE_WITHOUT = "without"        # this session only, no KS / no TUN
CHOICE_CANCEL = "cancel"

CONNECT_AFTER_START = "--connect-after-start"
ELEVATED_HANDOFF = "--elevated-handoff"

ERROR_CANCELLED = 1223  # user pressed No on the UAC prompt


@dataclass(frozen=True)
class ElevationNeed:
    """Why elevation is required for one connect attempt."""

    tun: bool
    kill_switch: bool

    @property
    def required(self) -> bool:
        return self.tun or self.kill_switch


def needs_elevation(mode: str, kill_switch: bool, *,
                    is_admin: bool,
                    platform: str | None = None) -> ElevationNeed:
    """Decide before connecting; never guess mid-connect.

    TUN always needs admin on Windows. Kill Switch (WFP) needs admin
    too, and it only arms in TUN mode, so KS+proxy/local does not
    force elevation. Already-admin and non-Windows never prompt.
    """
    platform = sys.platform if platform is None else platform
    if platform != "win32" or is_admin:
        return ElevationNeed(tun=False, kill_switch=False)
    tun = mode == "tun"
    return ElevationNeed(tun=tun, kill_switch=bool(kill_switch and tun))


def session_fallback(mode: str, kill_switch: bool) -> tuple[str, bool]:
    """The honest unelevated fallback for THIS session only.

    TUN cannot run unelevated at all, so "connect without Kill
    Switch" in TUN mode must also step down to the system proxy for
    this session; otherwise it would hit the same admin wall. The
    saved settings are never changed by the caller.
    """
    if mode == "tun":
        return "proxy", False
    return mode, False


def relaunch_args(pid: int | None = None) -> list[str]:
    return [ELEVATED_HANDOFF, str(pid or os.getpid()),
            CONNECT_AFTER_START]


def parse_handoff(argv: list[str]) -> tuple[bool, bool]:
    """(is_elevated_handoff, connect_after_start) from argv."""
    return (ELEVATED_HANDOFF in argv, CONNECT_AFTER_START in argv)


@dataclass(frozen=True)
class RelaunchResult:
    status: str          # started | cancelled | error
    detail: str = ""


def relaunch_as_admin(executable: str | None = None,
                      args: list[str] | None = None) -> RelaunchResult:
    """Real UAC elevation via ShellExecuteExW verb "runas".

    Returns ``cancelled`` when the user declines the prompt so the
    UI can return to the choice dialog; never raises for that.
    """
    if sys.platform != "win32":
        return RelaunchResult("error", "elevation is Windows-only")
    exe = executable or sys.executable
    params = " ".join(f'"{a}"' if " " in a else a
                      for a in (args if args is not None
                                else relaunch_args()))
    # Dev (unfrozen) runs: sys.executable is python.exe, so the app
    # script must be the first parameter.
    if executable is None and not getattr(sys, "frozen", False) \
            and sys.argv and sys.argv[0].endswith(".py"):
        params = f'"{os.path.abspath(sys.argv[0])}" {params}'
    import ctypes
    from ctypes import wintypes

    class ShellExecuteInfo(ctypes.Structure):
        _fields_ = [
            ("cbSize", wintypes.DWORD),
            ("fMask", ctypes.c_ulong),
            ("hwnd", wintypes.HWND),
            ("lpVerb", wintypes.LPCWSTR),
            ("lpFile", wintypes.LPCWSTR),
            ("lpParameters", wintypes.LPCWSTR),
            ("lpDirectory", wintypes.LPCWSTR),
            ("nShow", ctypes.c_int),
            ("hInstApp", wintypes.HINSTANCE),
            ("lpIDList", ctypes.c_void_p),
            ("lpClass", wintypes.LPCWSTR),
            ("hkeyClass", wintypes.HKEY),
            ("dwHotKey", wintypes.DWORD),
            ("hIcon", wintypes.HANDLE),
            ("hProcess", wintypes.HANDLE),
        ]

    SEE_MASK_NOCLOSEPROCESS = 0x00000040
    info = ShellExecuteInfo()
    info.cbSize = ctypes.sizeof(info)
    info.fMask = SEE_MASK_NOCLOSEPROCESS
    info.lpVerb = "runas"
    info.lpFile = exe
    info.lpParameters = params
    info.lpDirectory = os.path.dirname(os.path.abspath(exe)) or None
    info.nShow = 1  # SW_SHOWNORMAL
    shell32 = ctypes.windll.shell32
    shell32.ShellExecuteExW.argtypes = [ctypes.POINTER(ShellExecuteInfo)]
    shell32.ShellExecuteExW.restype = wintypes.BOOL
    if shell32.ShellExecuteExW(ctypes.byref(info)):
        if info.hProcess:
            ctypes.windll.kernel32.CloseHandle(info.hProcess)
        return RelaunchResult("started")
    error = ctypes.windll.kernel32.GetLastError()
    if error == ERROR_CANCELLED:
        return RelaunchResult("cancelled", "UAC prompt declined")
    return RelaunchResult("error", f"ShellExecuteExW failed ({error})")
