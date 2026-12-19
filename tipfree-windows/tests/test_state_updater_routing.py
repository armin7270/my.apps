"""Branch 1-2: honest state machine, windows-only updater, routing."""
import hashlib
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from tipfree_windows import routing, updater
from tipfree_windows.state import ConnectionState, LogBuffer, Phase
from tipfree_windows.version import VERSION_CODE


def test_connected_requires_proven_exit():
    state = ConnectionState()
    state.begin_connect("pow")
    for bad in ({"exit_country": "", "exit_ip": "1.2.3.4"},
                {"exit_country": "DE", "exit_ip": ""}):
        try:
            state.mark_connected(**bad)
        except ValueError:
            pass
        else:
            raise AssertionError("connected without proof accepted")
    assert state.phase is Phase.CONNECTING
    state.mark_connected(exit_country="DE", exit_ip="185.220.1.1", ping_ms=142)
    assert state.phase is Phase.CONNECTED
    assert state.summary.exit_country == "DE"


def test_steps_and_error_summary():
    state = ConnectionState()
    state.begin_connect("auto")
    state.advance("engine")
    assert state.done_steps == ["scan"]
    state.mark_error("not wired")
    assert state.phase is Phase.ERROR
    assert state.summary.attempts == 1
    assert state.summary.last_error == "not wired"


def test_log_buffer_file_and_ring(tmp_path):
    log = LogBuffer(tmp_path / "app.log", capacity=3)
    for i in range(5):
        log.add(f"line {i}")
    assert len(log.lines) == 3
    assert "line 4" in (tmp_path / "app.log").read_text(encoding="utf-8")


MANIFEST = {
    "version": "3.0.21", "code": 22,
    "apkFileId": "android-file", "sha256": "a" * 64, "size": 111,
    "android": {"version": "3.0.21", "code": 22, "fileId": "android-file",
                "sha256": "a" * 64, "size": 111, "fileName": "TipFree-3.0.21.apk"},
    "windows": {"version": "3.0.21", "code": 22, "fileId": "win-file",
                "sha256": "b" * 64, "size": 222,
                "fileName": "TipFree-3.0.21-Setup.exe"},
}


def test_updater_reads_windows_section_only():
    update = updater.parse_manifest(MANIFEST)
    assert update is not None
    assert update.file_id == "win-file"
    assert update.download_name.endswith("Setup.exe")
    # 3.2.0 code 25 is newer than manifest windows 3.0.21 code 22:
    # no update loop, Android fields never consulted.
    assert VERSION_CODE == 25
    assert not update.is_newer
    newer = dict(MANIFEST, windows=dict(MANIFEST["windows"], version="3.2.1",
                                        code=26))
    assert updater.parse_manifest(newer).is_newer


def test_updater_without_windows_section_is_incomplete_not_apk():
    legacy = {k: v for k, v in MANIFEST.items() if k != "windows"}
    assert updater.parse_manifest(legacy) is None
    assert updater.parse_manifest("junk") is None


def test_verify_file_size_and_sha(tmp_path):
    blob = b"setup-bytes"
    f = tmp_path / "TipFree-9.9.9-Setup.exe"
    f.write_bytes(blob)
    update = updater.WindowsUpdate(
        version="9.9.9", code=99, file_id="x",
        sha256=hashlib.sha256(blob).hexdigest(), size=len(blob),
        file_name=f.name)
    assert updater.verify_file(f, update)
    bad = updater.WindowsUpdate(**{**update.__dict__, "sha256": "0" * 64})
    assert not updater.verify_file(f, bad)


def test_routing_normalizers():
    assert routing.normalize_domain("https://Example.COM/path") == "example.com"
    assert routing.normalize_domain("*.sub.example.ir") == "sub.example.ir"
    assert routing.normalize_ip_or_cidr("10.0.0.5/24") == "10.0.0.0/24"
    assert routing.normalize_ip_or_cidr("1.1.1.1") == "1.1.1.1"
    assert routing.normalize_process(r"C:\Program Files\Chrome\chrome.exe") == "chrome.exe"
    for fn, bad in ((routing.normalize_domain, "not a domain"),
                    (routing.normalize_ip_or_cidr, "999.1.1.1"),
                    (routing.normalize_process, "chrome")):
        try:
            fn(bad)
        except ValueError:
            pass
        else:
            raise AssertionError(f"{fn.__name__} accepted {bad!r}")
