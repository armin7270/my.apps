"""Upstream 1.1.4 port (phases 1-4) regression locks."""

from __future__ import annotations

import json

from uac_desktop.direct.store import DirectSettings, DirectStore
from uac_desktop.pow import config as C
from uac_desktop.pow.masque_path import PowMasquePath


def test_budgets_match_upstream():
    assert C.REGION_PHASE_TIMEOUT_SECONDS == 25
    assert C.CHAINED_LIGHT_TIMEOUT_SECONDS == 20
    assert C.STRATEGY_A.timeout_seconds == 40
    assert C.STRATEGY_N.timeout_seconds == 33


def test_native_strategy_first_on_masque_h2_auto():
    ladder = C.strategy_ladder(False, "auto", "masque", "h2")
    assert [s.name for s in ladder] == ["N", "F", "A"]
    assert [s.name for s in C.strategy_ladder(False, "ladder", "masque", "h2")] == ["F", "A"]
    assert [s.name for s in C.strategy_ladder(False, "auto", "wireguard", "")] == ["F", "A"]
    assert [s.name for s in C.strategy_ladder(True, "native")] == ["A", "F"]


def test_native_config_has_no_protocol_limits(tmp_path):
    raw = C.psiphon_config(1080, str(tmp_path), "US", C.STRATEGY_N, upstream_port=1819)
    config = json.loads(raw)
    assert "LimitTunnelProtocols" not in config
    assert "InitialLimitTunnelProtocols" not in config
    assert config["EstablishTunnelTimeoutSeconds"] == 60  # region establish (2.8.2)
    assert config["EgressRegion"] == "US"


def test_fast_direct_candidate_and_pool_budgets(tmp_path):
    light = C.strategy_ladder(False, "ladder", "masque", "h2")[0]
    config = json.loads(C.psiphon_config(1080, str(tmp_path), None, light))
    assert config["InitialLimitTunnelProtocolsCandidateCount"] == 16
    assert config["ConnectionWorkerPoolSize"] == 6


def test_masque_h2_sni_default_and_validation(tmp_path):
    settings = C.PowSettings().validated()
    assert settings.masque_h2_sni == "chatgpt.com"
    assert settings.psiphon_strategy == "auto"
    bad = C.PowSettings(masque_h2_sni="not a host!", psiphon_strategy="bogus").validated()
    assert bad.masque_h2_sni == "chatgpt.com"
    assert bad.psiphon_strategy == "auto"
    payload = json.loads(C.chain_outer_json(tmp_path, "masque", settings, mci=True))
    assert payload["pow_h2_sni"] == "chatgpt.com"


def test_masque_gate():
    gate = PowMasquePath()
    assert gate.require()[0] is True  # not MASQUE yet
    gate.mark_validated("wireguard", "", "", "")
    assert gate.require()[0] is True
    gate.invalidate("probe failed")
    gate.protocol = "masque"
    assert gate.require()[0] is False
    gate.mark_validated("masque", "h2", "1.2.3.4:443", "trace ok")
    assert gate.validated and gate.require()[0] is True
    gate.invalidate("lost")
    assert gate.require()[0] is False


def test_direct_provider_and_sni_defaults():
    settings = DirectSettings.from_dict({})
    assert settings.provider == "automatic"
    assert settings.masque_h2_sni == "chatgpt.com"
    assert DirectSettings.from_dict({"provider": "bogus"}).provider == "automatic"
    assert DirectSettings.from_dict({"provider": "psiphon"}).provider == "psiphon"


def test_direct_resolver_and_route_memory(tmp_path):
    store = DirectStore(tmp_path)
    store.remember_resolver("net1", "https://dns.google/dns-query")
    assert store.remembered_resolver("net1") == "https://dns.google/dns-query"
    assert store.remembered_resolver("other") == ""
    store.pin_learned_route("net1", "162.159.1.1:443", "native")
    assert store.learned_route("net1")["peer"] == "162.159.1.1:443"
    assert store.learned_route("other") == {}
