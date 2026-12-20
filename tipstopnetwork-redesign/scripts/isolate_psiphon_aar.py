"""Strip gomobile go.* + libgojni.so from the Psiphon AAR.

Xray (libv2ray) is back in TipFree Android (Armin, 2026-12-20
22:47), and libv2ray provides the single gomobile runtime
(go.Seq + libgojni.so), exactly like the original app. Keeping a
second copy in the Psiphon AAR would duplicate classes and the
native library. Psiphon's own psi.* / ca.psiphon.* classes stay;
they resolve go.Seq from libv2ray at runtime.
"""
from __future__ import annotations

import io
import os
import zipfile
from pathlib import Path

SRC = Path(os.environ["POW_PSIPHON_SRC"])
DST = Path(os.environ["POW_PSIPHON_DST"])


def main() -> None:
    DST.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(SRC, "r") as zin, zipfile.ZipFile(DST, "w") as zout:
        for info in zin.infolist():
            name = info.filename.replace("\\", "/")
            if name.endswith("libgojni.so"):
                continue  # libv2ray provides the gomobile native lib
            payload = zin.read(info.filename)
            if name == "classes.jar":
                jar_in = zipfile.ZipFile(io.BytesIO(payload))
                buf = io.BytesIO()
                with zipfile.ZipFile(buf, "w") as jar_out:
                    for entry in jar_in.infolist():
                        ename = entry.filename.replace("\\", "/")
                        if ename.startswith("go/"):
                            continue  # libv2ray provides go.*
                        jar_out.writestr(entry, jar_in.read(entry.filename))
                payload = buf.getvalue()
            info.filename = name
            zout.writestr(info, payload)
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
        raise SystemExit("isolated AAR must not duplicate libgojni.so")
    print(f"wrote {DST} ({DST.stat().st_size} bytes), go.* stripped for libv2ray")


if __name__ == "__main__":
    main()
