"""Authenticode signing + metadata contract (3.2.5).

Static checks only: the real signing and signature verification run
on the Windows CI runner. These tests pin the sources so a release
can never silently go back to an unsigned Setup, a wrong signer, or
stale exe metadata. The certificate is self-signed
(CN=TipsTopNetwork): it identifies our builds and keeps the
publisher name consistent, but it does not make SmartScreen trust
the app.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REPO = ROOT.parent
sys.path.insert(0, str(ROOT))

from tipfree_windows.version import VERSION, VERSION_CODE  # noqa: E402


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def test_version_is_325_code_30():
    assert VERSION == "3.2.12"
    assert VERSION_CODE == 37


def test_exe_version_resource_matches_release():
    info = read(ROOT / "version_info.txt")
    parts = tuple(int(p) for p in VERSION.split("."))
    assert f"filevers={parts + (0,)}".replace(" ", "") in info.replace(" ", "")
    assert f"prodvers={parts + (0,)}".replace(" ", "") in info.replace(" ", "")
    for field, value in (
            ("CompanyName", "TipsTopNetwork"),
            ("ProductName", "TipFree"),
            ("FileDescription", "TipFree"),
            ("FileVersion", VERSION),
            ("ProductVersion", VERSION),
            ("LegalCopyright", "TipsTopNetwork"),
            ("OriginalFilename", "TipFree.exe")):
        assert f"StringStruct('{field}', '{value}')" in info, field
    spec = read(ROOT / "TipFree.spec")
    assert 'version=str(ROOT / "version_info.txt")' in spec


def test_installer_metadata_and_signed_uninstaller():
    iss = read(ROOT / "installer" / "TipFree.iss")
    assert f'#define AppVersion "{VERSION}"' in iss
    assert "VersionInfoVersion={#AppVersion}.0" in iss
    assert "VersionInfoProductVersion={#AppVersion}.0" in iss
    assert "VersionInfoCompany={#AppPublisher}" in iss
    assert "VersionInfoProductName={#AppName}" in iss
    assert "VersionInfoDescription={#AppName} Setup" in iss
    assert "VersionInfoCopyright={#AppPublisher}" in iss
    assert '#define AppPublisher "TipsTopNetwork"' in iss
    # Signing is opt-in via /DSignSetup so a plain local build still
    # compiles; CI always passes it (checked below).
    assert "#ifdef SignSetup" in iss
    assert "SignTool=tipfree" in iss
    assert "SignedUninstaller=yes" in iss
    assert "AppId={{7C4D9A21-5E6B-4F03-9D8A-2B1C5E7A9046}" in iss


def test_signing_scripts_gate_on_subject_and_thumbprint():
    signing = read(ROOT / "tools" / "signing.ps1")
    assert 'CN=TipsTopNetwork' in signing
    assert "WINDOWS_SIGNING_SHA1" in signing
    assert "Get-AuthenticodeSignature" in signing
    assert "SignerCertificate" in signing
    assert "HashMismatch" in signing and "NotSigned" in signing
    # Timestamping from public RFC 3161 servers, with fallback.
    assert "timestamp.digicert.com" in signing
    assert "timestamp.sectigo.com" in signing
    assert "/fd SHA256" in signing and "/td SHA256" in signing
    # Metadata gate fields.
    for field in ("CompanyName", "ProductName", "FileDescription",
                  "FileVersion", "ProductVersion", "LegalCopyright"):
        assert field in signing, field
    # Inno pads version-resource strings with spaces; the gate trims.
    assert "([string]$info.$field).Trim()" in signing
    # Secret material never flows through the shared helpers.
    assert "WINDOWS_SIGNING_KEY" not in signing
    assert "WINDOWS_SIGNING_PASSWORD" not in signing

    prepare = read(ROOT / "tools" / "prepare-signing.ps1")
    for secret in ("WINDOWS_SIGNING_KEY", "WINDOWS_SIGNING_PASSWORD",
                   "WINDOWS_SIGNING_SHA1", "WINDOWS_SIGNING_PUBLISHER"):
        assert secret in prepare, secret
    assert "Import-PfxCertificate" in prepare
    assert "Cert:\\CurrentUser\\My" in prepare
    # The decoded PFX is deleted in the same step and secrets are
    # never echoed.
    assert "Remove-Item -LiteralPath $pfxPath" in prepare
    assert not re.search(r"Write-Host[^\n]*WINDOWS_SIGNING", prepare)
    assert not re.search(r"Write-Host[^\n]*WINDOWS_SIGNING", signing)


def test_ci_signs_everything_and_gates_release():
    ci = read(REPO / ".github" / "workflows" /
              "tipfree-windows-desktop-ci.yml")
    assert f'TIPFREE_VERSION: "{VERSION}"' in ci
    assert 'TIPFREE_PREVIOUS_VERSION: "3.2.11"' in ci
    for secret in ("WINDOWS_SIGNING_KEY", "WINDOWS_SIGNING_PASSWORD",
                   "WINDOWS_SIGNING_SHA1", "WINDOWS_SIGNING_PUBLISHER"):
        assert f"secrets.{secret}" in ci, secret
    assert "prepare-signing.ps1" in ci
    # Our own helpers, the main exe, Setup + embedded uninstaller.
    for helper in ("tipfree-wfp-guard.exe", "uac-direct.exe",
                   "uac-psiphon.exe"):
        assert helper in ci, helper
    assert "Invoke-TipFreeSign" in ci
    assert "dist\\TipFree\\TipFree.exe" in ci
    assert "/DSignSetup" in ci and "/Stipfree=" in ci
    # Verification gate on exe, Setup, installed exe and uninstaller.
    assert ci.count("Assert-TipFreeSignedFile") >= 6
    assert "Verify Setup signature and metadata (release gate)" in ci
    assert "unins" in ci
    # Cross-version upgrade over the published 3.2.11 Setup.
    assert "Upgrade from published previous Setup (3.2.11)" in ci
    assert "gh release download" in ci
    assert "gh release upload" not in ci
    # Certificate removed from the runner store afterwards.
    assert "Remove signing certificate from runner store" in ci
    assert f"tipfree-windows-desktop-{VERSION}-test" in ci
    assert f"TipFree-{VERSION}-Setup.exe" in ci


def test_publish_only_from_successful_signing_ci():
    publish = read(REPO / ".github" / "workflows" /
                   "tipfree-windows-publish.yml")
    assert f"default: {VERSION}" in publish
    assert "Verify CI run passed the signing gate" in publish
    assert 'test "$conclusion" = "success"' in publish
    assert "tipfree-windows-desktop-ci.yml" in publish
    # Android assets stay untouched: only stale Windows Setups go.
    assert "TipFree-*-Setup.exe" in publish
    assert "redesign-test-2026-12-16" in publish


def test_local_build_sign_switch():
    build = read(ROOT / "build.ps1")
    assert f'[string]$Version = "{VERSION}"' in build
    assert "[switch]$Sign" in build
    assert "TIPFREE_SIGNING_THUMBPRINT" in build
    assert "/DSignSetup" in build
    assert "Assert-TipFreeSignedFile" in build
