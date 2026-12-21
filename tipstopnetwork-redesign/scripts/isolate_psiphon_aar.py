"""Strip gomobile go.* from the Psiphon AAR; rename its native
libgojni.so to libgopsi.so.

Xray (libv2ray) and Psiphon are both gomobile AARs and each native
library registers only its own bound package (libv2ray.* vs psi.*),
so they cannot share one libgojni.so. The Java go.* bridge comes
from libv2ray (patched to pick the library per process, see
patch_v2ray_seq.py + GoJniLoader); Psiphon's psi.* / ca.psiphon.*
classes stay and its native runtime ships as libgopsi.so, loaded
only in the ":uacpow" process.

Device 2026-12-21 (3.0.29): this script stripped the Psiphon
native library entirely, so psi.Psi was defined in dex but never
registered natively and TIP PoW died with
NoClassDefFoundError: psi.Psi on every attempt.
"""
from __future__ import annotations

import io
import os
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SRC = Path(os.environ.get(
    "POW_PSIPHON_SRC", ROOT / "android" / "app" / "libs" / "psiphontunnel-2.0.44.aar"))
DST = Path(os.environ.get(
    "POW_PSIPHON_DST", ROOT / "android" / "app" / "libs" / "psiphontunnel-isolated.aar"))


def rewrite_jar(src: bytes) -> bytes:
    src_buf = io.BytesIO(src)
    dst_buf = io.BytesIO()
    with zipfile.ZipFile(src_buf, "r") as zin, \
            zipfile.ZipFile(dst_buf, "w") as zout:
        for info in zin.infolist():
            name = info.filename.replace("\\", "/")
            if name == "go" or name.startswith("go/"):
                continue  # libv2ray provides the single go.* bridge
            info.filename = name
            zout.writestr(info, zin.read(info.filename))
    return dst_buf.getvalue()


def main() -> None:
    DST.parent.mkdir(parents=True, exist_ok=True)
    dst_buf = io.BytesIO()
    with zipfile.ZipFile(SRC, "r") as zin, \
            zipfile.ZipFile(dst_buf, "w") as zout:
        for info in zin.infolist():
            payload = zin.read(info.filename)
            name = info.filename.replace("\\", "/")
            if name == "classes.jar":
                payload = rewrite_jar(payload)
            elif name.endswith("libgojni.so"):
                # Keep Psiphon's own gomobile runtime under its own
                # name; GoJniLoader loads it in ":uacpow" only.
                name = name.replace("libgojni.so", "libgopsi.so")
            info.filename = name
            zout.writestr(info, payload)
    DST.write_bytes(dst_buf.getvalue())
    with zipfile.ZipFile(DST, "r") as z:
        jar = zipfile.ZipFile(io.BytesIO(z.read("classes.jar")))
        names = set(jar.namelist())
        libs = [n for n in z.namelist() if n.endswith(".so")]
    for required in ("psi/Psi.class", "ca/psiphon/PsiphonTunnel.class"):
        if required not in names:
            raise SystemExit(f"isolated AAR missing {required}")
    if any(n.startswith("go/") for n in names):
        raise SystemExit("isolated AAR must not duplicate go.* (libv2ray provides it)")
    if any(n.endswith("libgojni.so") for n in libs):
        raise SystemExit("isolated AAR must not ship libgojni.so (that is Xray's)")
    if not any(n.endswith("libgopsi.so") for n in libs):
        raise SystemExit("isolated AAR missing libgopsi.so (Psiphon native runtime)")
    print(f"wrote {DST} ({DST.stat().st_size} bytes), "
          "go.* stripped, native runtime renamed to libgopsi.so")


if __name__ == "__main__":
    main()
