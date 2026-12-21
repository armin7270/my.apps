"""3.2.9: PoW behaves like the original (2026-12-21 device logs).

Original: learned endpoint cache with expiry, wide scan over
hundreds of endpoints with classified outcomes, adaptive H2
fragment, and when no MASQUE gateway is usable Psiphon connects
on its own (domain-fronted, region US) instead of erroring.
Ours before: 48 candidates in one /24, accepted=0 -> final error.
"""
import json
import threading
import time
from pathlib import Path

import pytest

from tipfree_windows import coordinators as coord_mod
from tipfree_windows import scan
from tipfree_windows.helpers import EngineError
from tipfree_windows.stores import EngineStore


def test_wide_candidates_cover_original_ranges():
    cands = scan.wide_candidates(288)
    assert len(cands) == 288 and len(set(cands)) == 288
    prefixes = {".".join(ip.split(".")[:3]) for ip in cands}
    # every range visible in the original's log is represented
    for prefix in ("162.159.192", "162.159.198", "162.159.199",
                   "162.159.204", "162.159.36", "162.159.46",
                   "188.114.96", "188.114.99", "172.65.251"):
        assert prefix in prefixes


def test_learned_endpoints_expire_and_order(tmp_path):
    path = tmp_path / "learned.json"
    now = time.time()
    path.write_text(json.dumps({
        "162.159.192.1": {"seen": now - 90000, "ms": 10, "fails": 0},
        "162.159.193.2": {"seen": now, "ms": 300, "fails": 0},
        "188.114.96.3": {"seen": now, "ms": 100, "fails": 0},
    }))
    learned = scan.LearnedEndpoints(path)
    assert learned.expired == 1
    assert learned.ordered() == ["188.114.96.3", "162.159.193.2"]
    learned.record_success("172.65.251.9:443", 50)
    learned.record_failure("188.114.96.3")
    learned.save()
    again = scan.LearnedEndpoints(path)
    assert again.ordered()[0] == "172.65.251.9"


def test_adaptive_fragment_retry_when_plain_killed():
    result = scan.scan_clean_peers(
        prober=lambda ip, sni, t: None,
        candidates=scan.wide_candidates(24),
        adaptive_fragment=True,
        fragment_prober=lambda ip, sni, t: 42.0,
        timeout=30)
    assert result.fragment_tried == 24
    assert result.fragment_effective is True
    assert len(result.accepted) >= 3
    assert "fragment=effective" in result.detail


def test_classify_tls_error_vocabulary():
    import ssl
    assert scan.classify_tls_error(TimeoutError("timed out")) == "timeout"
    assert scan.classify_tls_error(ConnectionResetError("reset")) == "reset"
    assert scan.classify_tls_error(ssl.SSLEOFError("eof")) == "eof"
    assert scan.classify_tls_error(
        ssl.SSLCertVerificationError("certificate verify failed")) \
        == "certificate"


def test_psiphon_config_alone_has_no_upstream(tmp_path):
    strategy = coord_mod.POW_STRATEGIES[1]  # domain-fronted
    alone = coord_mod.psiphon_config(strategy, 0, 19000, tmp_path, "US")
    assert "UpstreamProxyURL" not in alone
    assert alone["EgressRegion"] == "US"
    chained = coord_mod.psiphon_config(strategy, 18000, 19000,
                                       tmp_path, "US")
    assert chained["UpstreamProxyURL"] == "socks5://127.0.0.1:18000"


class _DeadOuter:
    _selected_peer = ""

    def acquire(self, *a, **kw):
        raise EngineError("PoW outer helper did not reach "
                          "connected+SOCKS in time", code="TIMEOUT")

    def release(self, owner):
        pass

    @property
    def running(self):
        return False


def test_pow_falls_back_to_psiphon_alone(tmp_path, monkeypatch):
    logs = []
    coord = coord_mod.PowCoordinator(
        _DeadOuter(), log=logs.append,
        store=EngineStore("pow", tmp_path / "pow.json"))
    monkeypatch.setattr(coord_mod.helpers, "require_helper",
                        lambda *a, **k: Path("uac-psiphon.exe"))
    monkeypatch.setattr(coord_mod.helpers, "find_helper",
                        lambda *a, **k: Path("server_entries.txt"))
    seen = {}

    def fake_start(helper, entries, strategy, outer_port, lock,
                   cancel, budget):
        seen.update(strategy=strategy["label"], outer=outer_port,
                    lock=lock)
        coord._region = lock
        return 19001

    monkeypatch.setattr(coord, "_start_psiphon", fake_start)
    outcome = coord_mod.ScanOutcome(checked=288, total=288, accepted=0,
                                    detail="accepted=0")
    session = coord.start(outcome, "US", threading.Event())
    assert session.socks_port == 19001
    assert seen["outer"] == 0
    assert "domain-fronted" in seen["strategy"]
    assert seen["lock"] == "US"
    assert coord._psiphon_alone is True
    assert any("Psiphon will connect on its own" in line
               for line in logs)
