"""Install/signature contract (2026-12-20 device install error).

Root cause: --split-per-abi added +1000/+2000 to split APK
versionCodes (arm64 2024, armeabi 1024) while the universal APK
served by Drive carried 24, so installing it over an installed
arm64 build was a downgrade and Android refused. All variants must
carry one identical versionCode above every legacy code, signed
with the one fixed key (v1+v2+v3) under the same applicationId.
"""
import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent


class InstallSignatureContract(unittest.TestCase):
    def test_unified_version_code_above_legacy(self):
        pub = (ROOT / "pubspec.yaml").read_text()
        m = re.search(r"version:\s*([0-9.]+)\+(\d+)", pub)
        self.assertIsNotNone(m)
        self.assertGreater(int(m.group(2)), 2024)
        upd = (ROOT / "lib/core/updater.dart").read_text()
        self.assertIn(f"const currentVersion = '{m.group(1)}';", upd)
        self.assertIn(f"const currentVersionCode = {m.group(2)};", upd)

    def test_no_split_per_abi_version_offset(self):
        wf_path = ROOT.parent / ".github/workflows/tipstopnetwork-redesign.yml"
        if not wf_path.exists():
            wf_path = ROOT / ".github/workflows/flutter-ci.yml"
        wf = wf_path.read_text()
        build_lines = [
            ln for ln in wf.splitlines()
            if "flutter build apk" in ln and not ln.strip().startswith("#")
        ]
        self.assertTrue(build_lines)
        for ln in build_lines:
            self.assertNotIn("--split-per-abi", ln)
        self.assertIn("APK versionCodes differ", wf)
        self.assertIn("TIPFREE_ABI_FILTER=arm64-v8a", wf)
        self.assertIn("TIPFREE_ABI_FILTER=armeabi-v7a", wf)

    def test_fixed_signing_and_application_id(self):
        gradle = (ROOT / "android/app/build.gradle.kts").read_text()
        self.assertIn('applicationId = "ir.tipstopnetwork.app"', gradle)
        for scheme in ("enableV1Signing = true", "enableV2Signing = true",
                       "enableV3Signing = true"):
            self.assertIn(scheme, gradle)
        self.assertIn('signingConfigs.findByName("fixed")', gradle)


if __name__ == "__main__":
    unittest.main()
