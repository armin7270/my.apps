"""Branch 1: Windows identity/version/data separation."""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from tipfree_windows import paths
from tipfree_windows.engines import ENGINE_KEYS, FORBIDDEN_ENGINE_KEYS, get_engine
from tipfree_windows.settings import Settings, SettingsStore
from tipfree_windows.version import VERSION, VERSION_CODE


def test_windows_version_is_separate_and_after_branch0():
    assert VERSION == "3.2.10"
    assert VERSION_CODE == 35  # branch 0 shipped 3.0.21 code 22


def test_restored_engines_registered():
    # 3.2.7: clean-version decision cancelled by Armin; Xray,
    # Direct, Clean IP and GameDNS are back.
    assert ENGINE_KEYS == ("auto", "xray", "direct", "pow", "tor",
                           "geph", "clean_ip", "gamedns")
    assert not (set(ENGINE_KEYS) & FORBIDDEN_ENGINE_KEYS)
    for forbidden in ("sni", "pattern", "panel", "ssh",
                      "subscription", "config"):
        try:
            get_engine(forbidden)
        except KeyError:
            pass
        else:
            raise AssertionError(f"forbidden engine {forbidden} registered")


def test_data_dir_is_tipfree_appdata(monkeypatch, tmp_path):
    monkeypatch.delenv("TIPFREE_DATA_DIR", raising=False)
    monkeypatch.setenv("APPDATA", str(tmp_path))
    assert paths.data_dir() == tmp_path / "TipFree"
    assert paths.settings_file().name == "settings.json"
    monkeypatch.setenv("TIPFREE_DATA_DIR", str(tmp_path / "custom"))
    assert paths.data_dir() == tmp_path / "custom"


def test_settings_roundtrip_and_validation(tmp_path):
    store = SettingsStore(tmp_path / "settings.json")
    store.settings.engine = "tor"
    store.settings.proxy_port = 12000
    store.settings.bypass_apps = ["chrome.exe", "chrome.exe", " "]
    store.save()
    again = SettingsStore(tmp_path / "settings.json")
    assert again.settings.engine == "tor"
    assert again.settings.proxy_port == 12000
    assert again.settings.bypass_apps == ["chrome.exe"]
    assert again.settings.app_version == VERSION
    assert again.settings.version_code == VERSION_CODE


def test_restored_engine_setting_kept():
    for restored in ("xray", "direct", "clean_ip", "gamedns"):
        assert Settings.from_dict(
            {"engine": restored}).engine == restored


def test_settings_reject_forbidden_engine_and_bad_port():
    s = Settings.from_dict({"engine": "panel", "proxy_port": 80,
                            "connection_mode": "vpn", "theme": "neon",
                            "unknown_key": 1})
    assert s.engine == "auto"
    assert s.proxy_port == 10808
    assert s.connection_mode == "tun"
    assert s.theme == "light"


def test_corrupt_settings_backed_up_not_crash(tmp_path):
    f = tmp_path / "settings.json"
    f.write_text("{broken", encoding="utf-8")
    store = SettingsStore(f)
    assert store.settings.engine == "auto"
    assert list(tmp_path.glob("settings.corrupt-*.json"))


def test_backup_export_import_roundtrip(tmp_path):
    store = SettingsStore(tmp_path / "settings.json")
    store.settings.engine = "geph"
    store.settings.routing_mode = "only"
    backup = store.export_backup(tmp_path / "backup.json")
    payload = json.loads(backup.read_text(encoding="utf-8"))
    assert payload["platform"] == "windows"
    other = SettingsStore(tmp_path / "other.json")
    other.import_backup(backup)
    assert other.settings.engine == "geph"
    assert other.settings.routing_mode == "only"
    # Android backup must be refused
    payload["platform"] = "android"
    bad = tmp_path / "bad.json"
    bad.write_text(json.dumps(payload), encoding="utf-8")
    try:
        other.import_backup(bad)
    except ValueError:
        pass
    else:
        raise AssertionError("android backup accepted")
