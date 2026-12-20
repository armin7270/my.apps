"""3.2.4 regressions from Armin's 3.2.3 device log (2026-12-20).

1. PoW outer: direct carrier reads direct_h2_sni (pow_h2_sni was
   ignored -> www.cloudflare.com -> connect-ip 400 everywhere),
   fragmentation on, scan-proven peers seed the clean-H2 hints.
2. Tor exit proof: one provider's loc=T1 must not kill a healthy
   tunnel; multi-provider proof, wrong country still rejects.
3. Kill Switch: Windows DNS Client (svchost 53) permitted in the
   connecting phase so Geph/Tor can resolve broker/bridge
   hostnames; 3.2.7 keeps it while TUN is up (query routes into
   the TUN and is hijacked) and BLOCK removes it (no name leak).
"""
import json

from tipfree_windows import coordinators, killswitch as ks, proof


# ---- 2. multi-provider exit proof -----------------------------------
def _provider(dest, body, parser):
    return (dest, dest, "/", parser)


def test_t1_from_first_provider_does_not_veto(monkeypatch):
    answers = {
        "one": proof.TraceResult("1.2.3.4", "T1", 900.0),
        "two": proof.TraceResult("1.2.3.4", "US", 950.0),
    }
    def fake_fetch(sock, *, server_hostname, use_tls, timeout,
                   started, path="/", parser=None):
        return answers[server_hostname]
    monkeypatch.setattr(proof, "_fetch_trace", fake_fetch)
    monkeypatch.setattr(proof, "socks_connect",
                        lambda *a, **k: _FakeSock())
    providers = (("one", "one", "/", proof.parse_trace),
                 ("two", "two", "/", proof._parse_json_exit))
    trace = proof.fetch_exit_via_socks(1080, providers=providers)
    assert trace.verifiable and trace.country == "US"
    ok, _ = proof.judge_exit(trace, "US")
    assert ok


def test_all_unverifiable_rejects_honestly(monkeypatch):
    monkeypatch.setattr(
        proof, "_fetch_trace",
        lambda sock, **k: proof.TraceResult("1.2.3.4", "T1", 900.0))
    monkeypatch.setattr(proof, "socks_connect",
                        lambda *a, **k: _FakeSock())
    providers = (("one", "one", "/", proof.parse_trace),)
    trace = proof.fetch_exit_via_socks(1080, providers=providers)
    ok, reason = proof.judge_exit(trace, "US")
    assert not ok and "unverifiable" in reason


def test_wrong_country_still_rejects():
    trace = proof.TraceResult("1.2.3.4", "NL", 900.0)
    ok, reason = proof.judge_exit(trace, "US")
    assert not ok and "NL" in reason


def test_json_exit_parser():
    t = proof._parse_json_exit(
        '{"ip": "5.6.7.8", "country_code": "US"}', 10.0)
    assert t.verifiable and t.country == "US"
    t = proof._parse_json_exit(
        '{"ipAddress": "5.6.7.8", "countryCode": "de"}', 10.0)
    assert t.country == "DE"


class _FakeSock:
    def close(self):
        pass


# ---- 3. Kill Switch DNS connecting phase ----------------------------
def test_dns_permit_connecting_only():
    policy = ks.Policy(
        (r"C:\TipFree\bin\geph5-client.exe",
         r"C:\TipFree\bin\tor.exe"),
        connect_app_path=r"C:\TipFree\TipFree.exe")
    dns_rules = [r for r in policy.rules()
                 if r["match"] == "dns-svchost"]
    assert len(dns_rules) == 4  # v4+v6 x udp+tcp
    assert all(r["conditional"] == "connecting-or-tunnel"
               and r["remote_port"] == 53 for r in dns_rules)
    svc = r"C:\Windows\System32\svchost.exe"
    for proto in ("udp", "tcp"):
        assert ks.decide(policy, app_path=svc, protocol=proto,
                         remote_port=53,
                         connecting=True)[0] == "permit"
        # BLOCK (engine dead): DNS client blocked (no name leak).
        assert ks.decide(policy, app_path=svc, protocol=proto,
                         remote_port=53,
                         connecting=False)[0] == "block"
        # Sealed + TUN-routed: permitted (hijack-dns answers it);
        # sealed + physical egress: blocked.
        assert ks.decide(policy, app_path=svc, protocol=proto,
                         remote_port=53, tunnel_allowed=True,
                         interface_alias="TipFree")[0] == "permit"
        assert ks.decide(policy, app_path=svc, protocol=proto,
                         remote_port=53, tunnel_allowed=True,
                         interface_alias="Ethernet")[0] == "block"
    # Only svchost, only port 53.
    assert ks.decide(policy, app_path=r"C:\x\chrome.exe",
                     protocol="udp", remote_port=53,
                     connecting=True)[0] == "block"
    assert ks.decide(policy, app_path=svc, protocol="udp",
                     remote_port=443, connecting=True)[0] == "block"


def test_guard_c_has_dns_phase_permits():
    from pathlib import Path
    c = (Path(__file__).resolve().parents[1] / "native"
         / "tipfree-wfp-guard.c").read_text(encoding="utf-8")
    assert "add_dns_permits" in c
    assert "dns_ids" in c
    assert "IPPROTO_UDP" in c and "IPPROTO_TCP" in c


# ---- 1. PoW outer config --------------------------------------------
def test_outer_config_direct_sni_and_fragmentation(tmp_path,
                                                   monkeypatch):
    import threading
    from tipfree_windows import helpers, paths
    monkeypatch.setattr(paths, "data_dir", lambda: tmp_path)
    monkeypatch.setattr(coordinators.paths, "data_dir",
                        lambda: tmp_path)
    outer = coordinators.OuterCore()
    monkeypatch.setattr(outer, "helper_path",
                        lambda: tmp_path / "uac-direct.exe")
    monkeypatch.setattr(outer, "_verify_contract",
                        lambda helper: None)
    captured = {}

    class FakeProc:
        running = True
        returncode = None
        def stop(self, timeout=2.0):
            self.running = False

    def fake_managed(cmd, log=None, on_line=None):
        cfg_path = tmp_path / "engines" / "pow-outer" / "config.json"
        captured.update(json.loads(
            cfg_path.read_text(encoding="utf-8")))
        outer._connected.set()
        return FakeProc()

    monkeypatch.setattr(coordinators, "ManagedProcess", fake_managed)
    monkeypatch.setattr(helpers, "socks_greeting_ok",
                        lambda port: True)
    monkeypatch.setattr(coordinators.helpers, "socks_greeting_ok",
                        lambda port: True)
    monkeypatch.setattr(proof, "socks_connect_probe",
                        lambda port, timeout=10.0: True)
    monkeypatch.setattr(coordinators.proof, "socks_connect_probe",
                        lambda port, timeout=10.0: True)
    port = outer.acquire("pow", "chatgpt.com", threading.Event(),
                         timeout=5.0,
                         peers=["162.159.198.87:443",
                                "162.159.198.92:443"])
    assert port > 0
    assert captured["direct_h2_sni"] == "chatgpt.com"
    assert captured["h2_fragmentation"] is True
    hints = json.loads((tmp_path / "engines" / "pow-outer"
                        / "uac-pow-clean-h2.json").read_text())
    assert hints["peers"][:2] == ["162.159.198.87:443",
                                   "162.159.198.92:443"]
    outer.stop()
