"""Rename libgojni.so to libgopsi.so in the Psiphon AAR — and KEEP go.*.

Root cause of the 2026-12-18 device failure ("Failed resolution of:
Lgo/Seq;"): the original app's isolate script strips gomobile go.*
because libv2ray (Xray) provides go.Seq there. The redesign has no
Xray/libv2ray yet, so stripping go.* left psi.Psi referencing a
go.Seq class that does not exist in the APK. Here go.* stays; only
the native library is renamed so it never collides with a future
engine's libgojni.so. PowPsiphonService.loadLibrary loads "gopsi".
"""
from __future__ import annotations

import os
import zipfile
from pathlib import Path

SRC = Path(os.environ["POW_PSIPHON_SRC"])
DST = Path(os.environ["POW_PSIPHON_DST"])


def main() -> None:
    DST.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(SRC, "r") as zin, zipfile.ZipFile(DST, "w") as zout:
        for info in zin.infolist():
            payload = zin.read(info.filename)
            name = info.filename.replace("\\", "/")
            if name.endswith("libgojni.so"):
                name = name.replace("libgojni.so", "libgopsi.so")
            info.filename = name
            zout.writestr(info, payload)
    # Fail loudly if the gomobile runtime classes are not in the AAR:
    # psi.Psi cannot load without go.Seq (see module docstring).
    with zipfile.ZipFile(DST, "r") as z:
        import io
        jar = zipfile.ZipFile(io.BytesIO(z.read("classes.jar")))
        names = set(jar.namelist())
    for required in ("go/Seq.class", "psi/Psi.class",
                     "ca/psiphon/PsiphonTunnel.class"):
        if required not in names:
            raise SystemExit(f"isolated AAR missing {required}")
    print(f"wrote {DST} ({DST.stat().st_size} bytes), go.* kept")


if __name__ == "__main__":
    main()
