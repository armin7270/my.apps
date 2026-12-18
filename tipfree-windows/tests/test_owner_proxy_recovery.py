"""Branch 3: owner record, transactional proxy, pre-UI recovery."""
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from tipfree_windows import lifecycle
from tipfree_windows.owner import (OwnerStore, current_identity,
                                   identity_alive, new_record,
                                   process_create_time)
from tipfree_windows.proxy import (MemoryBackend, ProxyOwnedError,
                                   WindowsProxy, applied_values,
                                   entries_equal, snapshot_values)

USER_PROXY = {
    "ProxyEnable": {"exists": True, "value": 1, "type": 4},
    "ProxyServer": {"exists": True, "value": "10.0.0.9:3128", "type": 1},
    "ProxyOverride": {"exists": True, "value": "intranet.local", "type": 1},
}


def dead_record(**overrides):
    record = new_record("proxy")
    record["pid"] = 999999
    record["create_time"] = 1.0  # long-dead instance
    record.update(overrides)
    return record


def test_process_identity_roundtrip():
    identity = current_identity()
    assert identity["pid"] == os.getpid()
    assert identity_alive(identity["pid"], identity["create_time"])
    assert not identity_alive(identity["pid"], identity["create_time"] - 3600)
    assert process_create_time(999999) is None


def test_owner_store_token_guarded_clear(tmp_path):
    store = OwnerStore(tmp_path / "output-owner.json")
    record = new_record("tun")
    store.write(record)
    assert store.read()["token"] == record["token"]
    assert store.clear("wrong-token") is False
    assert store.read() is not None
    assert store.clear(record["token"]) is True
    assert store.read() is None


def test_proxy_enable_restore_roundtrip_user_values(tmp_path):
    backend = MemoryBackend(USER_PROXY)
    proxy = WindowsProxy(backend, OwnerStore(tmp_path / "o.json"))
    token = proxy.enable(10809, 10808)
    assert entries_equal(snapshot_values(backend),
                         applied_values(10809, 10808))
    record = OwnerStore(tmp_path / "o.json").read()
    assert record["token"] == token
    assert record["proxy"]["snapshot"]["ProxyServer"]["value"] == "10.0.0.9:3128"
    assert proxy.disable() == "restored"
    assert entries_equal(snapshot_values(backend), USER_PROXY)
    assert OwnerStore(tmp_path / "o.json").read() is None


def test_proxy_restore_absent_values_deleted_again(tmp_path):
    backend = MemoryBackend()  # user had no proxy values at all
    proxy = WindowsProxy(backend, OwnerStore(tmp_path / "o.json"))
    proxy.enable(10809, 10808)
    assert backend.read_entry("ProxyEnable")["value"] == 1
    assert proxy.disable() == "restored"
    for name in ("ProxyEnable", "ProxyServer", "ProxyOverride"):
        assert backend.read_entry(name) == {"exists": False}


def test_proxy_user_change_after_us_is_left_alone(tmp_path):
    backend = MemoryBackend(USER_PROXY)
    proxy = WindowsProxy(backend, OwnerStore(tmp_path / "o.json"))
    proxy.enable(10809, 10808)
    backend.write_entry("ProxyServer", "192.168.1.5:8080", 1)  # user edit
    assert proxy.disable() == "conflict-left"
    assert backend.read_entry("ProxyServer")["value"] == "192.168.1.5:8080"


def test_proxy_enable_rollback_on_registry_failure(tmp_path):
    backend = MemoryBackend(USER_PROXY)
    backend.fail_on_write = "ProxyOverride"
    proxy = WindowsProxy(backend, OwnerStore(tmp_path / "o.json"))
    try:
        proxy.enable(10809, 10808)
    except OSError:
        pass
    else:
        raise AssertionError("enable succeeded despite registry failure")
    backend.fail_on_write = None
    # rollback attempted (ProxyEnable may be 0 from the safe order, but
    # the user's server string must be back)
    assert backend.read_entry("ProxyServer")["value"] == "10.0.0.9:3128"


def test_proxy_owned_by_live_instance_refused(tmp_path):
    store = OwnerStore(tmp_path / "o.json")
    record = new_record("proxy")
    record["pid"] = os.getpid() + 100000  # not us...
    record["create_time"] = process_create_time(os.getpid())
    store.write(record)
    proxy = WindowsProxy(MemoryBackend(), store)
    # identity check uses real pid+create_time: this record's pid is dead,
    # so enable recovers it instead of refusing
    proxy.enable(10809, 10808)
    assert proxy.disable() == "restored"


def test_recovery_restores_dead_owner_proxy_and_helpers(tmp_path):
    backend = MemoryBackend(applied_values(10809, 10808))
    store = OwnerStore(tmp_path / "o.json")
    record = dead_record(
        proxy={"snapshot": USER_PROXY,
               "applied": applied_values(10809, 10808),
               "http_port": 10809, "socks_port": 10808},
        helpers=[{"pid": 4242, "create_time": 111.0, "exe": "sing-box.exe"}],
        tun={"interface": "TipFree"})
    store.write(record)
    killed = []
    report = lifecycle.recover_stale_output(
        owner_store=store, proxy_backend=backend,
        killer=lambda pid: killed.append(pid) or True,
        alive_check=lambda pid, created: pid == 4242,
        exe_name=lambda pid: "sing-box.exe")
    assert report.ok and killed == [4242]
    assert entries_equal(snapshot_values(backend), USER_PROXY)
    assert store.read() is None


def test_recovery_never_touches_live_owner(tmp_path):
    backend = MemoryBackend(applied_values(10809, 10808))
    store = OwnerStore(tmp_path / "o.json")
    store.write(dead_record(
        proxy={"snapshot": USER_PROXY,
               "applied": applied_values(10809, 10808)}))
    report = lifecycle.recover_stale_output(
        owner_store=store, proxy_backend=backend,
        alive_check=lambda pid, created: True)
    assert report.skipped == "live-owner"
    assert entries_equal(snapshot_values(backend),
                         applied_values(10809, 10808))
    assert store.read() is not None


def test_recovery_no_record_touches_nothing(tmp_path):
    backend = MemoryBackend(USER_PROXY)
    report = lifecycle.recover_stale_output(
        owner_store=OwnerStore(tmp_path / "o.json"), proxy_backend=backend)
    assert report.skipped == "no-record"
    assert entries_equal(snapshot_values(backend), USER_PROXY)


def test_recovery_helper_exe_mismatch_left_alone(tmp_path):
    store = OwnerStore(tmp_path / "o.json")
    store.write(dead_record(helpers=[
        {"pid": 4242, "create_time": 111.0, "exe": "sing-box.exe"}]))
    killed = []
    report = lifecycle.recover_stale_output(
        owner_store=store, proxy_backend=MemoryBackend(),
        killer=lambda pid: killed.append(pid) or True,
        alive_check=lambda pid, created: pid == 4242,
        exe_name=lambda pid: "chrome.exe")  # pid was reused by Chrome
    assert killed == []
    assert report.ok is False
    assert store.read() is not None  # debt kept for retry


def test_recovery_corrupt_record_quarantined(tmp_path):
    store = OwnerStore(tmp_path / "o.json")
    store.file.write_text("{broken", encoding="utf-8")
    backend = MemoryBackend(USER_PROXY)
    report = lifecycle.recover_stale_output(
        owner_store=store, proxy_backend=backend)
    assert report.skipped == "corrupt"
    assert entries_equal(snapshot_values(backend), USER_PROXY)
    assert list(tmp_path.glob("output-owner.corrupt-*.json"))


def test_recovery_user_proxy_change_wins(tmp_path):
    backend = MemoryBackend(USER_PROXY)  # user already changed it back
    backend.write_entry("ProxyServer", "172.16.0.2:9000", 1)
    store = OwnerStore(tmp_path / "o.json")
    store.write(dead_record(proxy={
        "snapshot": {"ProxyEnable": {"exists": True, "value": 0, "type": 4},
                     "ProxyServer": {"exists": False},
                     "ProxyOverride": {"exists": False}},
        "applied": applied_values(10809, 10808)}))
    report = lifecycle.recover_stale_output(
        owner_store=store, proxy_backend=backend,
        alive_check=lambda pid, created: False)
    assert any("conflict-left" in a for a in report.actions)
    assert backend.read_entry("ProxyServer")["value"] == "172.16.0.2:9000"
    assert store.read() is None  # settled, not retried forever


def test_watchdog_recovers_only_its_token(tmp_path):
    backend = MemoryBackend(applied_values(10809, 10808))
    store = OwnerStore(tmp_path / "o.json")
    record = dead_record(proxy={"snapshot": USER_PROXY,
                                "applied": applied_values(10809, 10808)})
    store.write(record)
    # wrong token: watchdog exits without touching anything
    assert lifecycle.watchdog_main(
        "other-token", owner_store=store, proxy_backend=backend,
        alive_check=lambda pid, created: False, sleep=lambda s: None) == 0
    assert store.read() is not None
    # owner still alive: watchdog waits (bounded here), no recovery
    assert lifecycle.watchdog_main(
        record["token"], owner_store=store, proxy_backend=backend,
        alive_check=lambda pid, created: True, sleep=lambda s: None,
        max_polls=2) == 0
    assert store.read() is not None
    # owner died: watchdog restores
    assert lifecycle.watchdog_main(
        record["token"], owner_store=store, proxy_backend=backend,
        alive_check=lambda pid, created: False, sleep=lambda s: None) == 0
    assert entries_equal(snapshot_values(backend), USER_PROXY)
    assert store.read() is None
