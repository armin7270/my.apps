"""Stdout for headless modes of the windowed exe.

PyInstaller console=False gives the process no Python stdout, but
the OS standard handles are still inherited when a parent (CI,
PowerShell, the update worker) redirects them. Writing to fd 1
therefore reaches pipes/files; when there is no redirected handle
(double-clicked), fall back to attaching the parent console.
"""

from __future__ import annotations

import os
import sys


def emit_line(text: str = "", out_file: str = "") -> None:
    if out_file:
        try:
            with open(out_file, "a", encoding="utf-8") as fh:
                fh.write(str(text) + "\n")
        except OSError:
            pass
    data = (str(text) + "\n").encode("utf-8", "replace")
    try:
        os.write(1, data)
        return
    except OSError:
        pass
    if sys.platform == "win32":
        try:
            import ctypes
            if ctypes.windll.kernel32.AttachConsole(-1):
                with open("CONOUT$", "wb") as fh:
                    fh.write(data)
                return
        except Exception:
            pass
    try:
        print(text)
    except Exception:
        pass
