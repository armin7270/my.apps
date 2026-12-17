"""Keep libgojni.so AND gomobile go.* in the Psiphon AAR.

Root cause of the 2026-12-18 device failure ("Failed resolution of:
Lgo/Seq;"): the original app's isolate script strips gomobile go.*
because libv2ray (Xray) provides go.Seq there. The redesign has no
Xray/libv2ray yet, so stripping go.* left psi.Psi referencing a
go.Seq class that does not exist in the APK. Here go.* stays; only
the native library is renamed so it never collides with a future
engine's libgojni.so. 2026-12-18 device log proved renaming breaks
gomobile itself: go.Seq.<clinit> loads "gojni" by name, bypassing
HostService.loadLibrary, so libgopsi.so gave UnsatisfiedLinkError
libgojni.so not found and the :uacpow process crash-looped. The
redesign has no Xray/libv2ray yet, so there is no second libgojni to
collide with; keep the original name. FUTURE: when Xray lands, both
AARs ship libgojni.so — then isolate by keeping ONE gomobile runtime
(like the original app: libv2ray provides go.* + libgojni, Psiphon
stripped) instead of renaming.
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
    with zipfile.ZipFile(DST, "r") as z:
        libs = [n for n in z.namelist() if n.endswith(".so")]
    if not any(n.endswith("libgojni.so") for n in libs):
        raise SystemExit("isolated AAR missing libgojni.so (gomobile loads it by name)")
    if any("libgopsi" in n for n in libs):
        raise SystemExit("isolated AAR must not rename libgojni.so to libgopsi.so")
    print(f"wrote {DST} ({DST.stat().st_size} bytes), go.* + libgojni.so kept")


if __name__ == "__main__":
    main()
