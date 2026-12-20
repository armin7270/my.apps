"""Branch 6 packaging contract: pinned helpers, bundle, CI.

Static checks only — the real staging/bundle/install proof runs on
the Windows CI runner. These tests pin the sources so a helper can
never silently drop out of the Setup or a forbidden engine sneak in.
"""
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REPO = ROOT.parent


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def test_stage_helpers_pins_every_free_engine():
    script = read(ROOT / "tools" / "stage-helpers.ps1")
    # sing-box pinned + archive SHA enforced
    assert '"1.13.14"' in script
    assert ("f580782c6dd10f7691c66cea1d7c421813c5fbf7e305d1ee7ce0c"
            "3a40d196341") in script
    assert "sing-box archive checksum mismatch" in script
    # Tor expert bundle pinned, daemon version checked
    assert '"16.0.4"' in script and '"0.4.9.18"' in script
    assert "dist.torproject.org" in script
    assert "a604c095282582fb7a466a47c945715f0ea148cbe8bbfe71a070970c702dbbd9" in script
    assert "Tor archive checksum mismatch" in script
    assert "tor-bridges-webtunnel.txt" in script
    # Geph pinned commit
    assert "cf2d90fbbd933b145c6fe1e426b4c908cdb9ca35" in script
    assert "geph-official/geph5" in script
    # Direct + Psiphon from this repo, contracts checked
    assert "winfork\\core\\direct" in script
    assert "direct-config/1" in script
    assert "winfork\\pow_helper" in script
    assert "server_entries.txt" in script
    assert "-revision" in script
    # WFP guard + manifest + licences
    assert "build-wfp-guard.ps1" in script
    assert "HELPER-MANIFEST.txt" in script
    for licence in ("AGPL-3.0-direct.txt", "geph-MPL-2.0.txt",
                    "tor-BSD-3-Clause.txt", "sing-box-LICENSE.txt",
                    "NOTICE.md", "GPL-3.0.txt"):
        assert licence in script, licence
    # required set fails loudly; downloads retry transient refusals
    assert "required helper" in script
    assert "Invoke-Download" in script
    assert "download failed after 4 attempts" in script


def test_restored_xray_helper_in_packaging():
    # 3.2.7: Xray engine restored; helper pinned + required.
    stage = read(ROOT / "tools" / "stage-helpers.ps1")
    assert "xray.exe" in stage and "26.11.9" in stage
    assert "1262522266337b824f07beb8e1375786b437683b3890105469088f8e17e0a69d" in stage
    assert "xray-LICENSE.txt" in stage
    assert "xray.exe" in read(ROOT / "build.ps1")
    ci = read(REPO / ".github" / "workflows" /
              "tipfree-windows-desktop-ci.yml")
    assert "xray.exe" in ci


def test_spec_bundles_bin_helpers():
    spec = read(ROOT / "TipFree.spec")
    assert '(ROOT / "bin").is_dir()' in spec
    assert 'datas.append((str(ROOT / "bin"), "bin"))' in spec
    assert '"NOTICE.md"' in spec and '"LICENSE"' in spec


def test_build_stages_by_default_skip_is_dev_only():
    build = read(ROOT / "build.ps1")
    assert "stage-helpers.ps1" in build
    assert "SkipHelpers" in build
    assert "fail honestly" in build
    assert "_internal\\bin" in build


def test_ci_stages_verifies_and_installs_virtually():
    ci = read(REPO / ".github" / "workflows" /
              "tipfree-windows-desktop-ci.yml")
    assert "windows-latest" in ci
    assert "stage-helpers.ps1" in ci
    assert "dtolnay/rust-toolchain" in ci
    assert "go-version-file: winfork/pow_helper/go.mod" in ci
    assert "HELPER-MANIFEST.txt" in ci
    assert "Silent install" in ci
    assert "/VERYSILENT" in ci
    assert "unins" in ci
    # artifact only: no release publishing, no manifest/Drive writes
    assert "upload-artifact" in ci
    # Downloading the published previous Setup for the cross-version
    # upgrade check is read-only; publishing from CI stays forbidden.
    assert "gh release download" in ci
    for forbidden in ("gh release upload", "softprops",
                      "action-gh-release", "manifest.json", "rclone",
                      "gdrive"):
        assert forbidden not in ci.lower(), forbidden
    # only TipFree Windows paths trigger it
    assert '"tipfree-windows/**"' in ci
