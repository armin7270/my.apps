"""Branch 5: WFP Kill Switch policy, lifecycle, recovery, leak matrix."""
import json
import os
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import pytest

from tipfree_windows import killswitch as ks
from tipfree_windows import lifecycle
from tipfree_windows.owner import OwnerStore, new_record

FAKE_GUARD = '''
import sys
mode = sys.argv[1] if len(sys.argv) > 1 else "ok"
if mode == "error":
    print("ERROR 00000005", flush=True)
    raise SystemExit(1)
print("OK", flush=True)
for line in sys.stdin:
    cmd = line.strip()
    if cmd in ("TUN", "BLOCK", "PING"):
        print("OK", flush=True)
    else:
        print("ERROR 00000057", flush=True)
'''

HELPERS = [r"C:\TipFree\bin\sing-box.exe", r"C:\TipFree\bin\uac-direct.exe",
           r"C:\TipFree\bin\tor.exe", r"C:\TipFree\bin\geph5-client.exe"]


def manager(tmp_path, mode="ok", **kw):
    script = tmp_path / "fake_guard.py"
    script.write_text(FAKE_GUARD, encoding="utf-8")
    store = OwnerStore(tmp_path / "output-owner.json")
    return ks.KillSwitchManager(
        owner_store=store,
        command_prefix=[sys.executable, str(script), mode], **kw), store


def test_policy_rules_both_layers_block_last():
    policy = ks.Policy(tuple(HELPERS))
    rules = policy.rules()
    for layer in ("v4", "v6"):
        layer_rules = [r for r in rules if r["layer"] == layer]
        assert layer_rules[-1]["action"] == "block"
        assert layer_rules[-1]["hard"] is True
        matches = [r["match"] for r in layer_rules]
        assert matches.count("app") == len(HELPERS)
        assert "loopback" in matches and "dhcp-svchost" in matches
        assert "tun-interface" in matches
    assert ks.validate_policy(policy, check_exists=False) == []


def test_policy_rejects_forbidden_and_unknown_helpers():
    for bad in (r"C:\x\xray.exe", r"C:\x\chrome.exe",
                r"C:\x\tipfree-wfp-guard.exe"):
        errors = ks.validate_policy(ks.Policy((bad,)), check_exists=False)
        assert errors, bad
    assert ks.validate_policy(ks.Policy(()), check_exists=False)
    assert ks.validate_policy(
        ks.Policy((HELPERS[0], HELPERS[0])), check_exists=False)
    assert ks.validate_policy(
        ks.Policy(tuple(HELPERS), tun_alias="bad;alias"),
        check_exists=False)


def test_leak_matrix_no_direct_egress_when_engine_dead():
    policy = ks.Policy(tuple(HELPERS))
    # Engine dead -> BLOCK state (tunnel not allowed): only helpers,
    # loopback and DHCP may pass; browsers/apps/DNS are sealed.
    cases = [
        (dict(app_path=r"C:\Program Files\Chrome\chrome.exe"), "block"),
        (dict(app_path=r"C:\Windows\System32\svchost.exe",
              protocol="udp", local_port=53, remote_port=53), "block"),
        (dict(app_path=r"C:\Windows\System32\svchost.exe",
              protocol="udp", local_port=68, remote_port=67), "permit"),
        (dict(app_path=r"C:\Windows\System32\svchost.exe",
              protocol="udp", local_port=546, remote_port=547), "permit"),
        (dict(loopback=True, app_path=r"C:\TipFree\TipFree.exe"), "permit"),
        (dict(app_path=HELPERS[0]), "permit"),
        (dict(app_path=HELPERS[1]), "permit"),
        (dict(app_path=r"C:\TipFree\TipFree.exe"), "block"),
        (dict(interface_alias="TipFree",
              app_path=r"C:\Program Files\Chrome\chrome.exe"), "block"),
        (dict(interface_alias="Ethernet",
              app_path=r"C:\Program Files\Chrome\chrome.exe"), "block"),
    ]
    for kwargs, expected in cases:
        verdict, _reason = ks.decide(policy, tunnel_allowed=False, **kwargs)
        assert verdict == expected, kwargs
    # Connected: TUN-interface traffic passes, physical egress still not.
    assert ks.decide(policy, tunnel_allowed=True, interface_alias="TipFree",
                     app_path=r"C:\x\chrome.exe")[0] == "permit"
    assert ks.decide(policy, tunnel_allowed=True, interface_alias="Ethernet",
                     app_path=r"C:\x\chrome.exe")[0] == "block"


def test_manager_lifecycle_and_owner_record(tmp_path):
    mgr, store = manager(tmp_path)
    info = mgr.start(HELPERS)
    assert mgr.status == ks.STATUS_BLOCKING and mgr.blocking
    assert info["pid"] and mgr.ping()
    record = store.read()
    assert record["kill_switch"]["state"] == "blocking"
    assert record["kill_switch"]["helper"]["exe"] == "tipfree-wfp-guard.exe"
    assert "sing-box.exe" in record["kill_switch"]["allowed"]
    mgr.set_tunnel(True)
    assert mgr.status == ks.STATUS_TUNNEL and mgr.running
    assert store.read()["kill_switch"]["state"] == "tunnel"
    mgr.set_tunnel(False)  # engine died: seal again, do not release
    assert mgr.status == ks.STATUS_BLOCKING
    mgr.stop()
    assert mgr.status == ks.STATUS_OFF and not mgr.running
    assert store.read_or_none() is None  # nothing else owned: cleared
    mgr.stop()  # idempotent


def test_manager_error_is_honest_never_active(tmp_path):
    mgr, store = manager(tmp_path, mode="error")
    with pytest.raises(ks.KillSwitchError) as exc:
        mgr.start(HELPERS)
    assert exc.value.code == "WFP_ERROR"
    assert "administrator" in str(exc.value)
    assert mgr.status == ks.STATUS_ERROR and not mgr.running
    assert not mgr.blocking


def test_manager_missing_helper_and_admin(tmp_path):
    store = OwnerStore(tmp_path / "output-owner.json")
    mgr = ks.KillSwitchManager(owner_store=store,
                               guard_path=tmp_path / "nope.exe")
    with pytest.raises(ks.KillSwitchError) as exc:
        mgr.start([str(tmp_path / "sing-box.exe")])
    assert exc.value.code in ("POLICY_INVALID", "HELPER_MISSING")
    assert not mgr.running


def test_recovery_stops_proven_stale_guard_only(tmp_path):
    store = OwnerStore(tmp_path / "output-owner.json")
    record = new_record("tun")
    record["pid"] = 999999
    record["create_time"] = time.time() - 100
    record["kill_switch"] = {
        "state": "blocking", "tun_alias": "TipFree",
        "allowed": ["sing-box.exe"],
        "helper": {"pid": 4242, "create_time": 111.0,
                   "exe": "tipfree-wfp-guard.exe"},
    }
    store.write(record)
    killed = []
    report = lifecycle.recover_stale_output(
        owner_store=store,
        alive_check=lambda pid, created: pid == 4242,
        exe_name=lambda pid: "tipfree-wfp-guard.exe",
        killer=lambda pid: killed.append(pid) or True)
    assert killed == [4242]
    assert any("kill switch guard" in a for a in report.actions)
    assert store.read_or_none() is None

    # Exe mismatch: never kill a stranger reusing the pid.
    store.write(record)
    killed.clear()
    report = lifecycle.recover_stale_output(
        owner_store=store,
        alive_check=lambda pid, created: pid == 4242,
        exe_name=lambda pid: "chrome.exe",
        killer=lambda pid: killed.append(pid) or True)
    assert killed == [] and not report.ok
    assert store.read_or_none() is not None  # debt kept for retry


def test_guard_source_is_dynamic_session_and_credited():
    root = Path(__file__).resolve().parent.parent
    source = (root / "native" / "tipfree-wfp-guard.c").read_text(
        encoding="utf-8")
    assert "FWPM_SESSION_FLAG_DYNAMIC" in source
    assert "FWPM_LAYER_ALE_AUTH_CONNECT_V4" in source
    assert "FWPM_LAYER_ALE_AUTH_CONNECT_V6" in source
    assert "FWP_CONDITION_FLAG_IS_LOOPBACK" in source
    assert "FWPM_CONDITION_IP_NEXTHOP_INTERFACE" in source
    assert "Floxu1" in source and "General Public License" in source
    assert "xray" not in source.lower().replace("no xray", "")
    build = (root / "tools" / "build-wfp-guard.ps1").read_text(
        encoding="utf-8")
    assert "tipfree-wfp/1" in build and "fwpuclnt.lib" in build
