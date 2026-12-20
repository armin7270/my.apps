"""3.2.7: Kill Switch connecting paths, split-tunnel persistence,
connection-magic wizard probe (Armin, 2026-12-20 22:34)."""
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

import pytest

from tipfree_windows import killswitch as ks
from tipfree_windows import output, routing, scan, wizard_probe
from tipfree_windows.coordinators import TorCoordinator
from tipfree_windows.settings import Settings, SettingsStore
from tipfree_windows.stores import EngineStore

HELPERS = [r"C:\TipFree\_internal\bin\sing-box.exe",
           r"C:\TipFree\_internal\bin\uac-direct.exe",
           r"C:\TipFree\_internal\bin\tor.exe",
           r"C:\TipFree\_internal\bin\lyrebird.exe",
           r"C:\TipFree\_internal\bin\geph5-client.exe"]
APP = r"C:\TipFree\TipFree.exe"
SVC = r"C:\Windows\System32\svchost.exe"
CHROME = r"C:\Program Files\Chrome\chrome.exe"


def policy():
    return ks.Policy(tuple(HELPERS), connect_app_path=APP)


# ---------------------------------------------------------------- KS
def test_ks_connecting_phase_complete_bootstrap_paths():
    p = policy()
    # App + helpers + DNS client + svchost bootstrap extras pass.
    assert ks.decide(p, app_path=APP, connecting=True)[0] == "permit"
    for helper in HELPERS:
        assert ks.decide(p, app_path=helper, connecting=True)[0] == "permit"
    for proto, port in (("udp", 53), ("tcp", 53), ("udp", 5353),
                        ("udp", 5355), ("tcp", 853), ("tcp", 80)):
        assert ks.decide(p, app_path=SVC, protocol=proto,
                         remote_port=port, connecting=True)[0] == "permit", (proto, port)
    # User apps never gain egress in the connecting phase.
    assert ks.decide(p, app_path=CHROME, connecting=True)[0] == "block"
    assert ks.decide(p, app_path=CHROME, protocol="udp",
                     remote_port=53, connecting=True)[0] == "block"


def test_ks_sealed_and_block_phases_no_user_leak():
    p = policy()
    # Sealed (TUN up): TUN traffic + helpers + TUN-routed DNS pass;
    # TipFree direct, svchost extras and physical user egress block.
    assert ks.decide(p, app_path=CHROME, tunnel_allowed=True,
                     interface_alias="TipFree")[0] == "permit"
    assert ks.decide(p, app_path=CHROME, tunnel_allowed=True,
                     interface_alias="Ethernet")[0] == "block"
    assert ks.decide(p, app_path=APP, tunnel_allowed=True,
                     interface_alias="Ethernet")[0] == "block"
    assert ks.decide(p, app_path=SVC, protocol="udp", remote_port=53,
                     tunnel_allowed=True)[0] == "permit"
    for proto, port in (("udp", 5353), ("tcp", 853), ("tcp", 80)):
        assert ks.decide(p, app_path=SVC, protocol=proto,
                         remote_port=port,
                         tunnel_allowed=True)[0] == "block"
    # BLOCK (engine dead, no TUN): DNS permit gone, no name leak.
    assert ks.decide(p, app_path=SVC, protocol="udp",
                     remote_port=53)[0] == "block"
    assert ks.decide(p, app_path=CHROME,
                     interface_alias="TipFree")[0] == "block"
    for helper in HELPERS:
        assert ks.decide(p, app_path=helper)[0] == "permit"
    # NDP base permit; ICMPv6 echo stays blocked.
    for icmp_type in (133, 134, 135, 136):
        assert ks.decide(p, protocol="icmpv6",
                         icmp_type=icmp_type)[0] == "permit"
    assert ks.decide(p, protocol="icmpv6", icmp_type=128)[0] == "block"


def test_ks_policy_rules_and_guard_source_match():
    rules = policy().rules()
    dns = [r for r in rules if r["match"] == "dns-svchost"]
    assert dns and all(r["conditional"] == "connecting-or-tunnel"
                       for r in dns)
    extras = [r for r in rules if r["match"] == "svchost-connecting"]
    assert {(r["protocol"], r["remote_port"]) for r in extras} == {
        ("udp", 5353), ("udp", 5355), ("tcp", 853), ("tcp", 80)}
    assert all(r["conditional"] == "connecting-phase" for r in extras)
    ndp = [r for r in rules if r["match"] == "ndp"]
    assert len(ndp) == 1 and ndp[0]["layer"] == "v6"
    root = Path(__file__).resolve().parent.parent
    guard = (root / "native" / "tipfree-wfp-guard.c").read_text(
        encoding="utf-8")
    for marker in ("add_svchost_bootstrap_permits", "add_ndp_permits",
                   "FWPM_CONDITION_ICMP_TYPE", "5353", "5355", "853",
                   "want_dns", "want_extra"):
        assert marker in guard, marker
    # DNS permits install even without a connect app (3.2.7 bug).
    assert "connect_app && i < ARRAYSIZE(layers)" not in guard


def test_tor_direct_legs_off_under_kill_switch(tmp_path):
    tor = TorCoordinator(store=EngineStore("tor", tmp_path / "tor.json"))
    tor.direct_legs_allowed = False
    tor._daemon_port = 19050
    tor._split = None
    session = tor._finish_start([])
    assert session.socks_port == 19050  # daemon SOCKS, no split relay


def test_singbox_local_dns_via_helper_under_kill_switch():
    req = output.OutputRequest(
        mode="tun", upstream_socks_port=19090, kill_switch=True,
        routing_mode="bypass", bypass_apps=["chrome.exe"])
    cfg = output.build_singbox_config(req)
    local = [s for s in cfg["dns"]["servers"] if s["tag"] == "local-dns"][0]
    assert local["type"] == "udp" and local["detour"] == "direct"
    # Bypass rule really in the generated config.
    assert any(r.get("process_name") == ["chrome.exe"]
               and r.get("outbound") == "direct"
               for r in cfg["route"]["rules"])
    req2 = output.OutputRequest(mode="tun", upstream_socks_port=19090)
    cfg2 = output.build_singbox_config(req2)
    local2 = [s for s in cfg2["dns"]["servers"]
              if s["tag"] == "local-dns"][0]
    assert local2["type"] == "local"


# ------------------------------------------------------------- split
def test_split_selection_persists_close_reopen(tmp_path):
    store = SettingsStore(tmp_path / "settings.json")
    store.settings.routing_mode = "all"
    routing.add_unique(store.settings.bypass_apps, "Chrome.exe")
    routing.add_unique(store.settings.bypass_apps, "chrome.exe")
    routing.add_unique(store.settings.bypass_apps, "My App+.exe")
    store.save()
    reopened = SettingsStore(tmp_path / "settings.json")
    assert reopened.settings.bypass_apps == ["Chrome.exe", "My App+.exe"]
    # Applied at connect: config carries the process rule.
    req = output.OutputRequest.from_settings(reopened.settings, 19090)
    req.routing_mode = "bypass"
    cfg = output.build_singbox_config(req)
    assert any("Chrome.exe" in (r.get("process_name") or [])
               for r in cfg["route"]["rules"])


def test_process_names_real_world():
    assert routing.normalize_process(r"C:\Apps\My App+.exe") == "My App+.exe"
    assert routing.normalize_process("telegram.exe") == "telegram.exe"
    with pytest.raises(ValueError):
        routing.normalize_process("chrome")
    with pytest.raises(ValueError):
        routing.normalize_process(r"..\evil.exe.exe/..")


@pytest.fixture(scope="module")
def qapp():
    from PySide6.QtWidgets import QApplication
    return QApplication.instance() or QApplication([])


def test_split_check_saves_immediately_and_reopens(qapp, tmp_path):
    from PySide6.QtCore import Qt
    from tipfree_windows.ui import MainWindow
    file = tmp_path / "settings.json"
    store = SettingsStore(file)
    store.settings.first_run_done = True
    store.settings.check_updates_on_start = False
    store.settings.routing_mode = "all"  # selection must switch mode
    window = MainWindow(store=store)
    window.show_page("routing")
    window.running_list.addItems(["chrome.exe", "Telegram.exe"])
    # Rebuild checkable items through the real refresh path shape:
    window.refresh_running_apps = window.refresh_running_apps
    from PySide6.QtWidgets import QListWidgetItem
    window.running_list.clear()
    for name in ("chrome.exe", "Telegram.exe"):
        item = QListWidgetItem(name)
        item.setFlags(item.flags() | Qt.ItemFlag.ItemIsUserCheckable)
        item.setCheckState(Qt.CheckState.Unchecked)
        window.running_list.addItem(item)
    window.running_list.item(0).setCheckState(Qt.CheckState.Checked)
    # Saved on disk immediately, routing switched, label updated.
    disk = SettingsStore(file).settings
    assert disk.bypass_apps == ["chrome.exe"]
    assert disk.routing_mode == "bypass"
    assert "1" in window.split_saved_label.text()
    # Close/reopen: a fresh window on the same file sees it checked.
    window2 = MainWindow(store=SettingsStore(file))
    window2.show_page("routing")
    assert window2.store.settings.bypass_apps == ["chrome.exe"]
    assert window2.apps_list.count() == 1
    # Uncheck removes + persists.
    window.running_list.item(0).setCheckState(Qt.CheckState.Unchecked)
    assert SettingsStore(file).settings.bypass_apps == []
    window.close()
    window2.close()


# ------------------------------------------------------------ wizard
def test_wizard_recommend_fastest_proven_with_penalty():
    probes = [wizard_probe.EngineProbe("pow", True, 300, "peers"),
              wizard_probe.EngineProbe("tor", True, 100, "bridges"),
              wizard_probe.EngineProbe("geph", True, 200, "fronts")]
    # Tor raw 100ms x2 penalty = 200; Geph 200x1.2=240; PoW 300.
    assert wizard_probe.recommend(probes) == "tor"
    probes[1] = wizard_probe.EngineProbe("tor", False, detail="0 live")
    assert wizard_probe.recommend(probes) == "geph"
    assert wizard_probe.recommend(
        [wizard_probe.EngineProbe("pow", False)]) == "auto"


def test_wizard_probes_use_real_paths_with_injected_probers():
    def fake_pow(progress, cancel, **kw):
        return scan.CleanScan(checked=12, total=12,
                              accepted=[("162.159.198.2:443", 120.0,
                                         "chatgpt.com")])

    def fake_tor_scanner(bridges, progress=None, cancel=None, **kw):
        bridge = bridges[0]
        return scan.BridgeScan(checked=12, total=len(bridges),
                               live=[(bridge, 450.0)], ranked=bridges)

    bridges = scan.parse_bridges(
        "webtunnel 192.0.2.1:443 url=https://bridge.example.com/x "
        + "a" * 40)
    assert bridges
    pow_probe = wizard_probe.probe_pow(scanner=fake_pow)
    tor_probe = wizard_probe.probe_tor(
        bridges_loader=lambda: bridges, scanner=fake_tor_scanner)
    geph_probe = wizard_probe.probe_geph(
        prober=lambda host, sni, timeout: 180.0
        if host == "gcore.com" else None)
    assert pow_probe.ok and pow_probe.ms == 120.0
    assert tor_probe.ok and tor_probe.ms == 450.0
    assert geph_probe.ok and geph_probe.ms == 180.0
    assert wizard_probe.recommend(
        [pow_probe, tor_probe, geph_probe]) == "pow"
    # All-dead network: honest Auto, never a fabricated winner.
    dead = wizard_probe.probe_all(probers={
        "pow": lambda p, c: wizard_probe.EngineProbe("pow", False),
        "tor": lambda p, c: wizard_probe.EngineProbe("tor", False),
        "geph": lambda p, c: wizard_probe.EngineProbe("geph", False)})
    assert wizard_probe.recommend(dead) == "auto"


def test_wizard_probe_recommends_and_finish_persists(qapp, tmp_path,
                                                     monkeypatch):
    from PySide6.QtCore import QTimer
    from PySide6.QtWidgets import QApplication, QPushButton
    from tipfree_windows import ui as ui_mod
    from tipfree_windows.ui import MainWindow
    monkeypatch.setattr(
        ui_mod.wizard_probe, "probe_all",
        lambda progress=None, cancel=None: [
            wizard_probe.EngineProbe("pow", True, 100.0, "peers 3/12"),
            wizard_probe.EngineProbe("tor", False, detail="bridges 0/12"),
            wizard_probe.EngineProbe("geph", True, 500.0, "fronts 1/3")])
    file = tmp_path / "settings.json"
    store = SettingsStore(file)
    store.settings.first_run_done = True
    store.settings.check_updates_on_start = False
    store.settings.engine = "tor"
    window = MainWindow(store=store)

    def finish_wizard():
        dlg = QApplication.activeModalWidget()
        assert dlg is not None
        # Checked rows are visibly distinct (objectName + stylesheet).
        checks = [b for b in dlg.findChildren(QPushButton)
                  if b.objectName() == "wizardCheck"]
        assert checks and all(b.isCheckable() for b in checks)
        for _ in range(5):
            buttons = [b for b in dlg.findChildren(QPushButton)
                       if b.text() in (window.t("next"),
                                       window.t("finish"))]
            assert buttons
            buttons[0].click()
            QApplication.processEvents()

    QTimer.singleShot(900, finish_wizard)
    window.open_wizard()
    # Recommendation applied + persisted + verified on disk.
    assert window.store.settings.engine == "pow"
    assert SettingsStore(file).settings.engine == "pow"
    assert "wizard probe" in window.log.text()
    assert "recommend pow" in window.log.text()
    window.close()
