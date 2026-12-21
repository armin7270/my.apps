"""libv2ray go.Seq must call GoJniLoader.load() instead of the
hardcoded loadLibrary("gojni"), so the ":uacpow" Psiphon process
loads libgopsi.so (psi.* natives) and other processes load Xray's
libgojni.so. Without the patch TIP PoW dies with
NoClassDefFoundError: psi.Psi (device 2026-12-21, 3.0.29)."""
import io
import os
import pathlib
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts" / "patch_v2ray_seq.py"


def make_seq_class() -> bytes:
    # Minimal class file: constant pool with Utf8 "gojni" (#1) and
    # String #2 -> #1, then ldc #2; invokestatic #3 (placeholder).
    pool = b""
    raw = b"gojni"
    pool += b"\x01" + struct.pack(">H", len(raw)) + raw
    pool += b"\x08" + struct.pack(">H", 1)
    header = b"\xca\xfe\xba\xbe" + struct.pack(">HHH", 0, 52, 3)
    body = bytes((0x12, 2, 0xB8, 0, 3, 0xB1))
    return header + pool + body


def make_aar(path: pathlib.Path) -> None:
    jar_buf = io.BytesIO()
    with zipfile.ZipFile(jar_buf, "w") as jar:
        jar.writestr("go/Seq.class", make_seq_class())
        jar.writestr("libv2ray/Libv2ray.class", b"\xca\xfe\xba\xbe")
    with zipfile.ZipFile(path, "w") as aar:
        aar.writestr("classes.jar", jar_buf.getvalue())
        aar.writestr("jni/arm64-v8a/libgojni.so", b"ELF")


class PatchV2raySeqTest(unittest.TestCase):
    def test_seq_calls_gojni_loader(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            src = pathlib.Path(tmp) / "in.aar"
            dst = pathlib.Path(tmp) / "out.aar"
            make_aar(src)
            env = dict(os.environ, POW_V2RAY_SRC=str(src),
                       POW_V2RAY_DST=str(dst))
            subprocess.run([sys.executable, str(SCRIPT)], env=env,
                           check=True, capture_output=True, text=True)
            with zipfile.ZipFile(dst) as aar:
                self.assertIn("jni/arm64-v8a/libgojni.so", aar.namelist())
                jar = zipfile.ZipFile(io.BytesIO(aar.read("classes.jar")))
                seq = jar.read("go/Seq.class")
                self.assertIn(b"ir/tipstopnetwork/app/GoJniLoader", seq)
                # ldc "gojni" is gone; invokestatic GoJniLoader.load
                # replaced it (0xB8 followed by the appended ref).
                self.assertNotIn(bytes((0x12, 2, 0xB8)), seq)


if __name__ == "__main__":
    unittest.main()
