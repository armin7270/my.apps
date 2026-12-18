"""Branch 7: update worker, install types, backup, installer.

Local/virtual proof only — the real silent install / upgrade /
uninstall runs on the Windows CI runner. Nothing here touches the
network: the manifest download is fed by a fake opener.
"""
import hashlib
import io
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from tipfree_windows import install, updater
from tipfree_windows.settings import SettingsStore, contains_secret_keys
from tipfree_windows.version import APP_ID, VERSION_CODE

ROOT = Path(__file__).resolve().parent.parent


def fake_update(blob: bytes, code: int = VERSION_CODE + 1):
    return updater.WindowsUpdate(
        version="3.1.1", code=code, file_id="win-file",
        sha256=hashlib.sha256(blob).hexdigest(), size=len(blob),
        file_name="TipFree-3.1.1-Setup.exe")


class FakeResponse(io.BytesIO):
    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()


def test_download_verifies_sha_and_rejects_wrong(tmp_path):
    blob = b"fake-setup-bytes" * 100
    update = fake_update(blob)
    dest = updater.download_update(
        update, tmp_path, opener=lambda req, timeout=0: FakeResponse(blob))
    assert dest.read_bytes() == blob
    # Wrong bytes (same size, different SHA) are rejected and removed.
    bad = bytes(len(blob))
    try:
        updater.download_update(
            update, tmp_path / "bad",
            opener=lambda req, timeout=0: FakeResponse(bad))
    except ValueError:
        pass
    else:
        raise AssertionError("SHA mismatch accepted")
    assert not list((tmp_path / "bad").glob("*.exe"))
    assert not list((tmp_path / "bad").glob("*.part"))


def test_pending_roundtrip_and_reconcile(tmp_path):
    blob = b"setup" * 50
    update = fake_update(blob)
    setup = tmp_path / update.download_name
    setup.write_bytes(blob)
    data = tmp_path / "data"
    updater.save_pending(update, setup, data_dir=data)
    pending = updater.reconcile_pending(data_dir=data)
    assert pending is not None and pending.version == "3.1.1"
    assert pending.verify()
    # Tampered Setup: pending is dropped, never installed.
    setup.write_bytes(b"x" * len(blob))
    assert updater.reconcile_pending(data_dir=data) is None
    assert updater.load_pending(data_dir=data) is None


def test_pending_not_newer_is_cleared_no_loop(tmp_path):
    blob = b"setup" * 10
    update = fake_update(blob, code=VERSION_CODE)  # already current
    setup = tmp_path / update.download_name
    setup.write_bytes(blob)
    data = tmp_path / "data"
    updater.save_pending(update, setup, data_dir=data)
    assert updater.reconcile_pending(data_dir=data) is None
    assert updater.load_pending(data_dir=data) is None


def test_worker_waits_verifies_installs_relaunches(tmp_path):
    blob = b"setup" * 20
    update = fake_update(blob)
    setup = tmp_path / update.download_name
    setup.write_bytes(blob)
    pending_path = updater.save_pending(update, setup, data_dir=tmp_path)
    events = []
    alive = {"pid": True}

    def waiter(pid):
        events.append(("wait", pid))
        if alive["pid"]:
            alive["pid"] = False
            return True
        return False

    def runner(cmd):
        events.append(("setup", cmd))
        return 0

    def spawner(cmd):
        events.append(("relaunch", cmd))

    code = updater.run_update_worker(
        pending_path, wait_pid=4242, relaunch=str(tmp_path / "TipFree.exe"),
        runner=runner, waiter=waiter, spawner=spawner)
    # relaunch target does not exist here, so no relaunch spawn; the
    # install itself succeeded and the pending record is cleared.
    assert code == 0
    assert events[0] == ("wait", 4242)
    setup_cmd = [e for e in events if e[0] == "setup"][0][1]
    assert setup_cmd[0] == str(setup)
    for flag in ("/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"):
        assert flag in setup_cmd
    assert updater.load_pending(file=pending_path) is None


def test_worker_relaunch_when_target_exists(tmp_path):
    blob = b"setup" * 20
    update = fake_update(blob)
    setup = tmp_path / update.download_name
    setup.write_bytes(blob)
    exe = tmp_path / "TipFree.exe"
    exe.write_bytes(b"exe")
    pending_path = updater.save_pending(update, setup, data_dir=tmp_path)
    spawned = []
    code = updater.run_update_worker(
        pending_path, relaunch=str(exe), runner=lambda cmd: 0,
        spawner=lambda cmd: spawned.append(cmd))
    assert code == 0
    assert spawned == [[str(exe)]]


def test_worker_refuses_bad_sha_and_keeps_pending_on_setup_fail(tmp_path):
    blob = b"setup" * 20
    update = fake_update(blob)
    setup = tmp_path / update.download_name
    setup.write_bytes(blob)
    pending_path = updater.save_pending(update, setup, data_dir=tmp_path)
    # Setup failure: pending kept for retry.
    assert updater.run_update_worker(
        pending_path, runner=lambda cmd: 5) == 5
    assert updater.load_pending(file=pending_path) is not None
    # Corrupted after download: verification refuses, nothing runs.
    setup.write_bytes(b"y" * len(blob))
    ran = []
    assert updater.run_update_worker(
        pending_path, runner=lambda cmd: ran.append(cmd) or 0) == 3
    assert ran == []


def test_worker_dry_run_plan(tmp_path, capsys):
    blob = b"setup" * 20
    update = fake_update(blob)
    setup = tmp_path / update.download_name
    setup.write_bytes(blob)
    pending_path = updater.save_pending(update, setup, data_dir=tmp_path)
    assert updater.run_update_worker(pending_path, dry_run=True) == 0
    plan = json.loads(capsys.readouterr().out)
    assert plan["version"] == "3.1.1" and plan["size"] == len(blob)
    assert "/VERYSILENT" in plan["args"]


def test_install_type_detection(tmp_path):
    app = tmp_path / "TipFree"
    app.mkdir()
    assert install.detect_install_type(app, frozen=False) == "dev"
    # Frozen bundle, no installer evidence: portable.
    assert install.detect_install_type(
        app, frozen=True, registry_location="") == "portable"
    # Inno uninstaller beside the exe: setup.
    (app / "unins000.exe").write_bytes(b"x")
    assert install.detect_install_type(
        app, frozen=True, registry_location="") == "setup"
    (app / "unins000.exe").unlink()
    # Registry InstallLocation matching the folder: setup.
    assert install.detect_install_type(
        app, frozen=True, registry_location=str(app)) == "setup"
    # Portable marker wins over everything frozen.
    (app / install.PORTABLE_MARKER).write_text("{}", encoding="utf-8")
    assert install.detect_install_type(
        app, frozen=True, registry_location=str(app)) == "portable"


def test_backup_roundtrip_checksum_and_no_secrets(tmp_path):
    store = SettingsStore(tmp_path / "settings.json")
    store.settings.engine = "tor"
    store.settings.bypass_apps = ["chrome.exe"]
    store.settings.proxy_port = 12000
    store.save()
    backup = tmp_path / "backup.json"
    store.export_backup(backup)
    payload = json.loads(backup.read_text(encoding="utf-8"))
    assert payload["platform"] == "windows"
    assert payload["settings_sha256"]
    assert not contains_secret_keys(payload)

    other = SettingsStore(tmp_path / "other.json")
    restored = other.import_backup(backup)
    assert restored.engine == "tor"
    assert restored.bypass_apps == ["chrome.exe"]
    assert restored.proxy_port == 12000

    # Tampered backup: checksum mismatch is refused.
    payload["settings"]["proxy_port"] = 13000
    backup.write_text(json.dumps(payload), encoding="utf-8")
    try:
        other.import_backup(backup)
    except ValueError:
        pass
    else:
        raise AssertionError("tampered backup restored")

    # Hand-edited backup with secret-like + forbidden fields: dropped.
    evil = {"platform": "windows", "settings": {
        "engine": "xray", "proxy_port": 99999,
        "api_token": "should-not-survive", "password": "nope"}}
    evil_path = tmp_path / "evil.json"
    evil_path.write_text(json.dumps(evil), encoding="utf-8")
    restored = other.import_backup(evil_path)
    assert restored.engine == "auto"          # forbidden engine dropped
    assert restored.proxy_port == 10808       # out of range -> default
    saved = (tmp_path / "other.json").read_text(encoding="utf-8")
    assert "should-not-survive" not in saved and "password" not in saved


def test_installer_contract():
    iss = (ROOT / "installer" / "TipFree.iss").read_text(encoding="utf-8")
    assert APP_ID.strip("{}") in iss                      # fixed AppId
    assert "UsePreviousAppDir=yes" in iss                 # in-place upgrade
    assert "{autodesktop}" in iss and "{group}" in iss    # shortcuts
    assert "desktopicon" in iss
    assert "--cleanup-uninstall" in iss                   # clean uninstall
    assert "CurUninstallStepChanged" in iss
    assert "PrepareToInstall" in iss
    assert "uninsdeletevalue" in iss                      # Run key removed
    assert r"{app}\_internal" in iss                      # bundle replaced
    # User data is never deleted by the installer.
    assert "APPDATA" not in iss.split("[InstallDelete]")[1].split("[")[0]
    assert "TipFree-{#AppVersion}-Setup" in iss


def test_main_headless_modes():
    main_py = (ROOT / "main.py").read_text(encoding="utf-8")
    for mode in ("--update-worker", "--cleanup-uninstall",
                 "--install-info", "--version"):
        assert mode in main_py, mode
    # Headless modes run before QApplication construction.
    assert main_py.index("--update-worker") < main_py.index("QApplication(")
