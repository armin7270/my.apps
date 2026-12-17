"""Regression: redesign Psiphon isolate must KEEP gomobile go.*.

2026-12-18 device failure: "Failed resolution of: Lgo/Seq;" — the
original app strips go.* because libv2ray provides it; the redesign
has no libv2ray, so stripping left psi.Psi unloadable.
"""
import io
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "scripts" / "isolate_psiphon_aar.py"


def make_aar(path: pathlib.Path) -> None:
    jar_buf = io.BytesIO()
    with zipfile.ZipFile(jar_buf, "w") as jar:
        jar.writestr("go/Seq.class", b"\xca\xfe\xba\xbe")
        jar.writestr("psi/Psi.class", b"\xca\xfe\xba\xbe")
        jar.writestr("ca/psiphon/PsiphonTunnel.class", b"\xca\xfe\xba\xbe")
    with zipfile.ZipFile(path, "w") as aar:
        aar.writestr("classes.jar", jar_buf.getvalue())
        aar.writestr("jni/arm64-v8a/libgojni.so", b"ELF")


class IsolatePsiphonTest(unittest.TestCase):
    def test_keeps_go_classes_and_renames_lib(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            src = pathlib.Path(tmp) / "in.aar"
            dst = pathlib.Path(tmp) / "out.aar"
            make_aar(src)
            env = dict(os.environ, POW_PSIPHON_SRC=str(src),
                       POW_PSIPHON_DST=str(dst))
            subprocess.run([sys.executable, str(SCRIPT)], env=env,
                           check=True, capture_output=True, text=True)
            with zipfile.ZipFile(dst) as aar:
                names = aar.namelist()
                self.assertIn("jni/arm64-v8a/libgojni.so", names)
                self.assertNotIn("jni/arm64-v8a/libgopsi.so", names)
                jar = zipfile.ZipFile(io.BytesIO(aar.read("classes.jar")))
                self.assertIn("go/Seq.class", jar.namelist())


if __name__ == "__main__":
    unittest.main()
