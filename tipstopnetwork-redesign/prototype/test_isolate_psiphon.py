"""Xray and Psiphon are both gomobile AARs whose native libraries
register different JNI packages (libv2ray.* vs psi.*), so they
cannot share one libgojni.so. The Psiphon AAR strips its go.*
duplicates and renames its runtime to libgopsi.so (loaded only in
":uacpow" via GoJniLoader) while keeping psi.* classes. Stripping
the runtime instead shipped psi.Psi with no native registration
and TIP PoW died with NoClassDefFoundError (device 2026-12-21)."""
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
    def test_strips_go_and_renames_runtime_to_libgopsi(self) -> None:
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
                self.assertNotIn("jni/arm64-v8a/libgojni.so", names)
                self.assertIn("jni/arm64-v8a/libgopsi.so", names)
                jar = zipfile.ZipFile(io.BytesIO(aar.read("classes.jar")))
                self.assertNotIn("go/Seq.class", jar.namelist())
                self.assertIn("psi/Psi.class", jar.namelist())


if __name__ == "__main__":
    unittest.main()
