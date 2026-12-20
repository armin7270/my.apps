"""Unit tests for tipfree_windows.advanced (pure logic, no Qt)."""
import base64
import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from tipfree_windows import advanced as a


def make_client_hello(sni=b"chatgpt.com"):
    name_entry = b"\x00" + len(sni).to_bytes(2, "big") + sni
    server_name = len(name_entry).to_bytes(2, "big") + name_entry
    ext = (0).to_bytes(2, "big") + len(server_name).to_bytes(2, "big") \
        + server_name
    body = (b"\x03\x03" + b"\x11" * 32 + b"\x00"
            + b"\x00\x02\x13\x01" + b"\x01\x00"
            + len(ext).to_bytes(2, "big") + ext)
    handshake = b"\x01" + len(body).to_bytes(3, "big") + body
    return b"\x16\x03\x01" + len(handshake).to_bytes(2, "big") + handshake


def valid_ech():
    payload = b"\x00\x01\x00\x10" + b"\x22" * 16
    return base64.b64encode(
        len(payload).to_bytes(2, "big") + payload).decode()


# ---------------------------------------------------------------- carrier
def test_operator_from_asn():
    assert a.operator_from_asn("Mobile Communication Company of Iran",
                               "AS197207") == "mci"
    assert a.operator_from_asn("همراه اول", "") == "mci"
    assert a.operator_from_asn("MTN Irancell", "44244") == "irancell"
    assert a.operator_from_asn("ایرانسل", "") == "irancell"
    assert a.operator_from_asn("AS44244 something", "") == "irancell"
    assert a.operator_from_asn("Shatel", "AS31549") == "other"
    assert a.operator_from_asn("", "") == "other"
    assert a.operator_from_asn({"org": "Irancell", "asn": "44244"}) \
        == "irancell"


def test_dpi_classify():
    assert a.dpi_classify(True, True, True)["kind"] == "open"
    assert a.dpi_classify(True, False, False)["recommendation"] \
        == "fragment"
    assert a.dpi_classify(False, False, True)["recommendation"] == "ech"
    assert a.dpi_classify(True, False, True)["kind"] == "sni_dpi"
    hard = a.dpi_classify(False, False, False)
    assert hard["kind"] == "hard_block"
    assert hard["recommendation"] == "tunnel"


def test_carrier_profile_overlay_isolated():
    base = {"scan_mode": "deep", "direct": {"fragment_length": 99},
            "custom": [1]}
    mci = a.apply_carrier_profile(base, "mci")
    irancell = a.apply_carrier_profile(base, "irancell")
    assert mci["carrier_profile"] == "mci"
    assert mci["fragment_variant"] != irancell["fragment_variant"]
    assert mci["direct"]["fragment_variant"] == "sni"
    assert base["direct"]["fragment_length"] == 99
    assert "fragment_variant" not in base
    mci["direct"]["fragment_length"] = 12345
    mci["custom"].append(2)
    again = a.apply_carrier_profile(base, "mci")
    assert again["direct"]["fragment_length"] != 12345
    assert again["custom"] == [1]
    assert a.CARRIER_PROFILES["mci"]["settings"]["fragment_length"] != 12345
    assert a.apply_carrier_profile({}, "unknown")["carrier_profile"] \
        == "other"


# ---------------------------------------------------------------- public IP
def test_parse_public_ip_payloads():
    ipwho = a.parse_public_ip_payload("ipwho.is", {
        "ip": "5.1.2.3", "country": "Iran", "city": "Urmia",
        "connection": {"asn": 44244, "org": "MTN Irancell"},
        "timezone": {"id": "Asia/Tehran"}})
    assert ipwho == {"ip": "5.1.2.3", "country": "Iran", "city": "Urmia",
                     "asn": "44244", "org": "MTN Irancell",
                     "timezone": "Asia/Tehran", "source": "ipwho.is"}
    ipapi = a.parse_public_ip_payload("ipapi.co", {
        "ip": "5.1.2.4", "country_name": "Iran", "city": "Tehran",
        "asn": "AS197207", "org": "MCI", "timezone": "Asia/Tehran"})
    assert ipapi["asn"] == "197207" and ipapi["country"] == "Iran"
    free = a.parse_public_ip_payload("freeipapi", {
        "ipAddress": "5.1.2.5", "countryName": "Iran",
        "cityName": "Tabriz", "asnOrganization": "Irancell",
        "timeZone": "Asia/Tehran"})
    assert free["ip"] == "5.1.2.5" and free["city"] == "Tabriz"
    with pytest.raises(ValueError):
        a.parse_public_ip_payload("x", {"ip": "not-an-ip"})
    with pytest.raises(ValueError):
        a.parse_public_ip_payload("ipwho.is", {"success": False})


def test_fetch_public_ip_fallback_and_cache():
    a.clear_public_ip_cache()
    calls = []

    def opener(url, timeout=None):
        calls.append(url)
        if "ipwho" in url:
            raise OSError("down")
        return json.dumps({"ip": "5.9.9.9", "country_name": "Iran",
                           "city": "Urmia", "asn": "AS44244",
                           "org": "Irancell", "timezone": "Asia/Tehran"})

    info = a.fetch_public_ip(opener=opener, clock=lambda: 1000.0)
    assert info["ip"] == "5.9.9.9" and info["source"] == "ipapi.co"
    assert len(calls) == 2
    cached = a.fetch_public_ip(opener=opener, clock=lambda: 1100.0)
    assert cached == info and len(calls) == 2
    cached["ip"] = "mutated"
    assert a.fetch_public_ip(opener=opener,
                             clock=lambda: 1100.0)["ip"] == "5.9.9.9"
    a.clear_public_ip_cache()
    with pytest.raises(RuntimeError):
        a.fetch_public_ip(opener=lambda url, timeout=None: (_ for _ in ())
                          .throw(OSError("no")))


# ---------------------------------------------------------------- ECH
def test_parse_ech_doh():
    ech = valid_ech()
    payload = {"Answer": [{"type": 65, "data":
                           f'1 . alpn="h2" ech="{ech}"'}]}
    assert a.parse_ech_doh(payload) == ech
    assert a.parse_ech_doh({"Answer": [{"type": 1, "data": "1.2.3.4"}]}) \
        == ""
    assert a.parse_ech_doh({"Answer": []}) == ""
    assert a.parse_ech_doh(json.dumps(payload)) == ech


def test_ech_cache_ttl():
    now = [100.0]
    cache = a.EchCache(ttl=60, clock=lambda: now[0])
    cache.put("Example.COM", "cfg")
    assert cache.get("example.com") == "cfg"
    assert "example.com" in cache
    now[0] = 200.0
    assert cache.get("example.com") is None
    cache.put("a.com", "")
    assert cache.get("a.com") == ""
    now[0] = 1000.0
    assert cache.prune() == 1


def test_fetch_ech_config_resolvers_and_cache():
    ech = valid_ech()
    calls = []

    def opener(url, timeout=None):
        calls.append(url)
        if "cloudflare" in url:
            raise OSError("down")
        return {"Answer": [{"type": 65, "data": f'1 . ech="{ech}"'}]}

    cache = a.EchCache()
    assert a.fetch_ech_config("example.com", opener=opener,
                              cache=cache) == ech
    assert "type=65" in calls[0]
    assert a.fetch_ech_config("example.com", opener=opener,
                              cache=cache) == ech
    assert len(calls) == 2
    empty = a.fetch_ech_config(
        "none.example", opener=lambda url, timeout=None: {"Answer": []})
    assert empty == ""
    with pytest.raises(ValueError):
        a.fetch_ech_config("not a domain")


# ---------------------------------------------------------------- SNI
def test_decode_sni_source():
    assert a.decode_sni_source("a.com, b.com\na.com") == ["a.com", "b.com"]
    assert a.decode_sni_source('["x.com", "https://y.com:443/p"]') \
        == ["x.com", "y.com"]
    blob = base64.b64encode(b"one.com\ntwo.com").decode()
    assert a.decode_sni_source(blob) == ["one.com", "two.com"]
    urlsafe = base64.urlsafe_b64encode(b"three.com,four.com").decode()
    assert a.decode_sni_source(urlsafe) == ["three.com", "four.com"]
    assert a.decode_sni_source({"snis": ["z.com"]}) == ["z.com"]
    assert a.decode_sni_source(["*.wild.com", "junk", "ok.com"]) \
        == ["wild.com", "ok.com"]
    assert a.decode_sni_source("") == []


def test_sni_maker():
    results = {"slow.com": 500, "fast.com": 50, "dead.com": None,
               "de.com": {"ms": 80, "country": "DE"}}
    healthy = a.sni_maker(list(results), lambda s: results[s])
    assert [h["sni"] for h in healthy] == ["fast.com", "de.com",
                                           "slow.com"]
    assert healthy[0]["score"] > healthy[-1]["score"]
    de_only = a.sni_maker(list(results), lambda s: results[s],
                          country="DE")
    assert "de.com" in [h["sni"] for h in de_only]
    assert "fast.com" in [h["sni"] for h in de_only]  # unknown country kept

    def boom(_sni):
        raise OSError("nope")

    assert a.sni_maker(["a.com"], boom) == []


def test_sni_finder_demote_stale_rank():
    now = [1000.0]
    finder = a.SniFinder(carrier="mci", clock=lambda: now[0])
    finder.record("good.com", 100, tag="fast")
    finder.record("bad.com", 200)
    finder.record("bad.com", None)
    ranked = finder.rank()
    assert ranked[0]["sni"] == "good.com"
    assert ranked[1]["fail_streak"] == 1 and not ranked[1]["demoted"]
    finder.record("bad.com", None)
    ranked = finder.rank()
    assert ranked[-1]["sni"] == "bad.com" and ranked[-1]["demoted"]
    finder.record("bad.com", 90)
    ranked = finder.rank()
    assert not ranked[0]["demoted"] and ranked[0]["fail_streak"] == 0
    assert finder.rank(tag="fast")[0]["sni"] == "good.com"
    finder.set_tag("bad.com", "retry")
    assert finder.rank(tag="retry")[0]["sni"] == "bad.com"
    now[0] += 25 * 3600
    assert finder.rank() == []
    assert len(finder.rank(include_stale=True)) == 2
    restored = a.SniFinder.from_dict(finder.to_dict(),
                                     clock=lambda: now[0])
    assert restored.carrier == "mci"
    assert len(restored.rank(include_stale=True)) == 2


def test_sni_lab_probe():
    ok = a.sni_lab_probe("a.com", lambda s: 120)
    assert ok["ok"] and ok["verdict"] == "healthy" and ok["ms"] == 120
    slow = a.sni_lab_probe("a.com", lambda s: 2000)
    assert slow["verdict"] == "slow"
    blocked = a.sni_lab_probe("a.com", lambda s: None)
    assert not blocked["ok"] and blocked["verdict"] == "blocked"
    error = a.sni_lab_probe("a.com",
                            lambda s: (_ for _ in ()).throw(OSError("x")))
    assert error["verdict"] == "error" and "x" in error["error"]
    assert a.sni_lab_probe("junk", lambda s: 1)["verdict"] == "invalid"


# ---------------------------------------------------------------- Gene
def test_validate_strategies_forms():
    strategies = a.validate_strategies({"strategies": [
        {"name": "s1", "ops": [{"op": "sni_cut", "offset": 3},
                               "delay", {"op": "tcp_frag", "size": 32}],
         "carrier": "mci"}]})
    assert strategies[0]["name"] == "s1"
    assert strategies[0]["ops"][1] == {"op": "delay", "ms": 10}
    by_name = a.validate_strategies({"alpha": [{"op": "record_cut"}]})
    assert by_name[0]["name"] == "alpha"
    with pytest.raises(ValueError):
        a.validate_strategies([{"name": "x", "ops": [{"op": "nope"}]}])
    with pytest.raises(ValueError):
        a.validate_strategies([{"name": "x", "ops": []}])
    with pytest.raises(ValueError):
        a.validate_strategies("junk")


def test_gene_pool_import_learn_record():
    pool = a.GenePool()
    count = pool.import_strategies([
        {"name": "a", "ops": [{"op": "sni_cut"}]},
        {"name": "b", "ops": [{"op": "record_cut"}], "carrier": "mci"}])
    assert count == 2 and len(pool) == 2
    pool.record("a", ok=True, ms=50)
    pool.learn("b", ok=False)
    assert pool.best()["name"] == "a"
    assert pool.best(carrier="irancell")["name"] == "a"
    assert pool.strategies(carrier="mci")[0]["name"] in ("a", "b")
    restored = a.GenePool.from_dict(pool.to_dict())
    assert len(restored) == 2
    with pytest.raises(KeyError):
        pool.record("missing")


def test_apply_gene_ops_safe_and_dangerous():
    hello = make_client_hello()
    result = a.apply_gene_ops(hello, [
        {"op": "sni_cut", "offset": 2},
        {"op": "tcp_frag", "size": 16},
        {"op": "delay", "ms": 25}])
    assert b"".join(result["chunks"]) == hello
    assert result["delay_ms"] == 25
    assert result["ops_applied"] == ["sni_cut", "tcp_frag", "delay"]
    cut = a.apply_gene_ops(hello, [{"op": "record_cut", "offset": 5}])
    assert [len(c) for c in cut["chunks"]] == [5, len(hello) - 5]
    with pytest.raises(ValueError):
        a.apply_gene_ops(hello, [{"op": "inject_fake"}])
    strict = a.apply_gene_ops(hello, [{"op": "inject_fake"},
                                      {"op": "record_cut", "offset": 3}],
                              strict=True)
    assert strict["skipped"] == ["inject_fake"]
    assert b"".join(strict["chunks"]) == hello
    with pytest.raises(ValueError):
        a.apply_gene_ops(hello, [{"op": "unknown_op"}], strict=True)


# ---------------------------------------------------------------- Xray
UUID = "11111111-2222-3333-4444-555555555555"
VLESS = (f"vless://{UUID}@example.com:443?security=tls&type=tcp"
         "&sni=example.com#Old%20Name")


def test_spoof_plan_contract():
    plan = a.spoof_plan("combined", "www.google.com", ech=valid_ech())
    assert set(plan) == {"fragment", "ech", "fake_sni", "method"}
    assert plan["method"] == "combined"
    assert plan["fake_sni"] == "www.google.com"
    assert plan["ech"] == valid_ech()
    assert plan["fragment"]["enabled"]
    none = a.spoof_plan("none", "www.google.com", ech=valid_ech())
    assert none["fake_sni"] == "" and none["ech"] == ""
    assert none["fragment"] is None
    frag = a.spoof_plan("fragment", "", fragment={"variant": "tcp",
                                                  "length": 32})
    assert frag["fragment"]["variant"] == "tcp"
    with pytest.raises(ValueError):
        a.spoof_plan("bogus", "")
    with pytest.raises(ValueError):
        a.spoof_plan("combined", "not a domain")
    with pytest.raises(ValueError):
        a.spoof_plan("ech", "", ech="!!!not-base64!!!")


def test_edit_xray_uri_fields_and_repr():
    edited = a.edit_xray_uri(
        VLESS, network="ws", security="reality", flow="xtls-rprx-vision",
        alpn="h2", fp="chrome", pbk="A" * 43, sid="ab12", spx="/x",
        ech=valid_ech(), host="cdn.example.com", path="/ws",
        sni="sni.example.com", name="New Name")
    text = str(edited)
    for needle in ("type=ws", "security=reality",
                   "flow=xtls-rprx-vision", "alpn=h2", "fp=chrome",
                   "pbk=" + "A" * 43, "sid=ab12", "host=cdn.example.com",
                   "path=%2Fws", "sni=sni.example.com", "#New%20Name"):
        assert needle in text
    assert UUID not in repr(edited)
    assert "***@" in repr(edited)
    assert UUID in text  # the real value still works as a URI
    removed = a.edit_xray_uri(text, flow=None, name="")
    assert "flow=" not in str(removed)
    trojan = a.edit_xray_uri("trojan://secretpw@example.com:443#T",
                             sni="a.com")
    assert "secretpw" not in repr(trojan)
    with pytest.raises(ValueError):
        a.edit_xray_uri(VLESS, bogus_field="x")
    with pytest.raises(ValueError):
        a.edit_xray_uri("http://example.com")


def test_edit_vmess_uri():
    payload = {"v": "2", "ps": "old", "add": "example.com", "port": "443",
               "id": UUID, "net": "tcp", "tls": "tls"}
    uri = "vmess://" + base64.b64encode(
        json.dumps(payload).encode()).decode()
    edited = a.edit_xray_uri(uri, network="ws", host="h.com",
                             path="/p", name="new", security="none")
    decoded = json.loads(base64.b64decode(str(edited)[8:]))
    assert decoded["net"] == "ws" and decoded["host"] == "h.com"
    assert decoded["ps"] == "new" and decoded["tls"] == ""
    assert UUID not in repr(edited)


def test_validate_reality_and_ech():
    pbk = base64.urlsafe_b64encode(b"\x01" * 32).decode().rstrip("=")
    good = {"security": "reality", "pbk": pbk, "sid": "ab12",
            "sni": "example.com", "flow": "xtls-rprx-vision",
            "type": "tcp", "ech": valid_ech()}
    assert a.validate_reality(good)["ok"]
    bad = a.validate_reality({"security": "reality", "pbk": "short",
                              "sid": "xyz", "sni": ""})
    assert not bad["ok"] and len(bad["errors"]) >= 3
    uri = (f"vless://{UUID}@example.com:443?security=reality"
           f"&pbk={pbk}&sid=ab&sni=example.com")
    assert a.validate_reality(uri)["ok"]
    assert a.validate_ech(valid_ech())["ok"]
    assert not a.validate_ech("AAAA")["ok"]
    assert not a.validate_ech("")["ok"]


def test_xray_profile_store():
    store = a.XrayProfileStore([])
    profiles = store.add(VLESS)
    assert isinstance(profiles, list) and len(profiles) == 1
    assert profiles[0]["name"] == "Old Name"
    assert profiles[0]["protocol"] == "vless"
    assert store.add(VLESS) == profiles  # dedupe
    store.add("trojan://pw@example.org:443#Trojan")
    assert len(store) == 2
    assert UUID not in repr(store)
    profiles = store.bookmark("Trojan")
    assert profiles[1]["bookmarked"]
    assert len(store.list(bookmarked=True)) == 1
    assert store.verified_country("Old Name") == ""
    profiles = store.verified_country("Old Name", "de")
    assert profiles[0]["verified_country"] == "DE"
    assert len(store.list(verified_country="DE")) == 1
    profiles = store.update("Old Name", sni="new.example.com",
                            name="Renamed")
    assert "sni=new.example.com" in profiles[0]["uri"]
    assert profiles[0]["name"] == "Renamed"
    profiles = store.remove("Trojan")
    assert len(profiles) == 1
    restored = a.XrayProfileStore.from_dict(store.to_dict())
    assert len(restored) == 1
    with pytest.raises(ValueError):
        store.add("http://example.com")
    with pytest.raises(KeyError):
        store.remove("missing")


# ---------------------------------------------------------------- Clean IP
def test_clean_ip_cache_contract_and_cooldown():
    now = [1000.0]
    cache = a.CleanIpCache.from_dict({}, clock=lambda: now[0])
    cache.record_success("mci", "1.1.1.1")
    cache.record_success("irancell", "2.2.2.2")
    assert cache.ordered(carrier="mci") == ["1.1.1.1"]
    assert cache.ordered(carrier="irancell") == ["2.2.2.2"]
    for _ in range(3):
        cache.record_failure("mci", "1.1.1.1")
    assert cache.in_cooldown("mci", "1.1.1.1")
    assert cache.ordered(carrier="mci") == []
    now[0] += 31 * 60
    assert cache.ordered(carrier="mci") == ["1.1.1.1"]
    restored = a.CleanIpCache.from_dict(cache.to_dict(),
                                        clock=lambda: now[0])
    assert restored.ordered(carrier="mci") == ["1.1.1.1"]
    with pytest.raises(ValueError):
        cache.record_success("mci", "not-an-ip")


def test_clean_ip_ordered_priority_and_cap():
    cache = a.CleanIpCache(clock=lambda: 0.0)
    cache.add("auto", "9.9.9.9")
    cache.record_success("auto", "9.9.9.9")
    ordered = cache.ordered(session=["1.0.0.1"], gene=["1.0.0.2"],
                            clean=["1.0.0.3"], normal=["1.0.0.4",
                                                        "1.0.0.1"])
    assert ordered == ["1.0.0.1", "1.0.0.2", "1.0.0.3", "9.9.9.9",
                       "1.0.0.4"]
    positional = cache.ordered(["1.0.0.1"], ["1.0.0.2"], [], [])
    assert positional[0] == "1.0.0.1"
    big = a.CleanIpCache(clock=lambda: 0.0)
    for i in range(80):
        big.add("mci", f"10.0.0.{i + 1}")
    assert len(big.ordered(carrier="mci")) == 60
    assert len(big.to_dict()["carriers"]["mci"]) == 60


# ---------------------------------------------------------------- fragment
def test_fragment_plan_from_cfg_dict():
    plan = a.fragment_plan({"fragment_variant": "record",
                            "fragment_length": 24,
                            "fragment_delay_ms": 15,
                            "fragment_max_split": 4})
    assert plan["enabled"] and plan["variant"] == "record"
    assert plan["stages"][0]["length"] == 24
    assert a.fragment_plan({})["variant"] == "sni"
    assert a.fragment_plan(None)["enabled"]
    disabled = a.fragment_plan({"fragment_enabled": False})
    assert not disabled["enabled"] and disabled["stages"] == []
    multi = a.fragment_plan([{"variant": "sni", "length": 4},
                             {"variant": "tcp", "length": 64,
                              "delay_ms": 5, "max_split": 10}])
    assert len(multi["stages"]) == 2
    ranged = a.fragment_plan({"fragment_length": [4, 12]})
    assert ranged["length_range"] == [4, 12]
    for bad in ({"fragment_variant": "bogus"},
                {"fragment_length": 0}, {"fragment_length": 9999},
                {"fragment_delay_ms": 5000},
                {"fragment_max_split": 0},
                {"fragment_max_split": 100}):
        with pytest.raises(ValueError):
            a.fragment_plan(bad)


def test_split_client_hello():
    hello = make_client_hello()
    sni_chunks = a.split_client_hello(
        hello, {"fragment_variant": "sni", "fragment_length": 3})
    assert b"".join(sni_chunks) == hello
    assert len(sni_chunks) == 2
    assert b"chatgpt.com" not in sni_chunks[0]
    tcp = a.split_client_hello(hello, [{"variant": "tcp", "length": 16,
                                        "max_split": 64}])
    assert b"".join(tcp) == hello
    assert all(len(c) <= 16 for c in tcp)
    capped = a.split_client_hello(hello, [{"variant": "tcp", "length": 4,
                                           "max_split": 3}])
    assert len(capped) == 3 and b"".join(capped) == hello
    multi = a.split_client_hello(hello, [
        {"variant": "record", "length": 5},
        {"variant": "random", "length": 20, "max_split": 64}])
    assert b"".join(multi) == hello
    assert a.split_client_hello(b"") == []


def test_parse_and_race_resolvers():
    resolvers = a.parse_resolvers(
        "1.1.1.1, 8.8.8.8:53\nhttps://dns.google/dns-query junk!! 1.1.1.1")
    assert resolvers == ["1.1.1.1", "8.8.8.8:53",
                         "https://dns.google/dns-query"]
    assert a.parse_resolvers(["9.9.9.9", "9.9.9.9"]) == ["9.9.9.9"]
    speeds = {"1.1.1.1": (True, 30), "8.8.8.8": (True, 10),
              "9.9.9.9": (False, 5)}
    race = a.race_resolvers(list(speeds), lambda r: speeds[r])
    assert race["winner"] == "8.8.8.8" and race["ms"] == 10
    dead = a.race_resolvers(["1.1.1.1"],
                            lambda r: (_ for _ in ()).throw(OSError()))
    assert dead["winner"] is None


# ---------------------------------------------------------------- Tor / PoW
def test_torrc_extra_lines_contract():
    lines = a.torrc_extra_lines({
        "transport": "snowflake",
        "custom_bridges": ["snowflake 1.2.3.4:443 fingerprint"],
        "entry_nodes": ["DE", "NL"], "exclude_nodes": "ir,ru",
        "exclude_exit_nodes": ["CN"],
        "upstream_proxy": "socks5://user:pass@127.0.0.1:1080",
        "circuit_build_timeout": 45, "socks_timeout": 20,
        "isolate": True, "only_80_443": True, "ipv6": True,
        "socks_port": 9150, "control_port": 9151, "dns_port": 5353,
    }, lock="NL")
    text = "\n".join(lines)
    for needle in ("UseBridges 1", "ClientTransportPlugin snowflake",
                   "Bridge snowflake 1.2.3.4:443",
                   "EntryNodes {de},{nl}", "ExcludeNodes {ir},{ru}",
                   "ExcludeExitNodes {cn}", "ExitNodes {nl}",
                   "StrictNodes 1", "Socks5Proxy 127.0.0.1:1080",
                   "Socks5ProxyUsername user",
                   "CircuitBuildTimeout 45", "SocksTimeout 20",
                   "SocksPort 127.0.0.1:9150 IsolateDestAddr",
                   "ControlPort 127.0.0.1:9151", "DNSPort 127.0.0.1:5353",
                   "ReachableORAddresses *:80,*:443",
                   "ClientUseIPv6 1"):
        assert needle in text
    assert a.torrc_extra_lines({"transport": "direct"}) == ["UseBridges 0"]
    assert "ClientUseIPv6 0" in a.torrc_extra_lines({"ipv6": False})
    http = a.torrc_extra_lines({"upstream_proxy": "http://127.0.0.1:8080"})
    assert http == ["HTTPSProxy 127.0.0.1:8080"]
    with pytest.raises(ValueError):
        a.torrc_extra_lines({"transport": "bogus"})
    with pytest.raises(ValueError):
        a.torrc_extra_lines({"custom_bridges": ["x\nEvilOption 1"]})


def test_build_torrc():
    torrc = a.build_torrc(
        {"transport": "obfs4", "data_directory": "/tmp/tor",
         "socks_port": 9050},
        bridges=["obfs4 1.2.3.4:443 cert=abc"], lock="DE")
    assert "DataDirectory /tmp/tor" in torrc
    assert torrc.count("SocksPort 127.0.0.1:9050") == 1
    assert "Bridge obfs4 1.2.3.4:443" in torrc
    assert "ExitNodes {de}" in torrc
    assert torrc.endswith("\n")


def test_pow_outer_config():
    cfg = a.pow_outer_config({}, "chatgpt.com")
    assert cfg["recipe"] == "balanced"
    assert cfg["direct_h2_sni"] == "chatgpt.com"
    assert cfg["key_fetch"] in a.KEY_FETCH_METHODS
    fast = a.pow_outer_config(
        {"pow_recipe": "fast", "speed_mode": "fast", "parallel": 20,
         "lowest_rtt": True, "direct_first": True,
         "h2_fragmentation": False, "ip_version": "ipv4",
         "pow_key_fetch": "doh", "firewall_profile": "mci"},
        "example.com")
    assert fast["parallel"] == 20 and fast["lowest_rtt"]
    assert fast["direct_first"] and not fast["h2_fragmentation"]
    assert fast["ip_version"] == "4" and fast["key_fetch"] == "doh"
    assert fast["firewall_profile"] == "mci"
    fallback = a.pow_outer_config({"recipe": "bogus",
                                   "key_fetch": "bogus"}, "")
    assert fallback["recipe"] == "balanced"
    assert fallback["sni"] == "chatgpt.com"
    assert set(a.POW_RECIPES) >= {"balanced", "fast", "stealth"}


# ---------------------------------------------------------------- gateway
ARP_WINDOWS = """
Interface: 192.168.1.10 --- 0x6
  Internet Address      Physical Address      Type
  192.168.1.1           aa-bb-cc-dd-ee-ff     dynamic
  192.168.1.20          11-22-33-44-55-66     dynamic
  10.0.0.5              22-33-44-55-66-77     static
"""


def test_parse_arp_table():
    devices = a.parse_arp_table(ARP_WINDOWS, "192.168.1.0/24")
    assert [d["ip"] for d in devices] == ["192.168.1.1", "192.168.1.20"]
    assert devices[0]["mac"] == "aa:bb:cc:dd:ee:ff"
    assert len(a.parse_arp_table(ARP_WINDOWS)) == 3
    linux = a.parse_arp_table(
        "router (192.168.1.1) at aa:bb:cc:dd:ee:ff [ether] on eth0")
    assert linux[0]["hostname"] == "router"


def test_lan_share_plan_and_source_allowed():
    plan = a.lan_share_plan("ps5", "192.168.1.10", 10810,
                            "192.168.1.0/24")
    assert plan["protocol"] == "http" and plan["ready"]
    assert plan["listen"] == "192.168.1.10" and plan["port"] == 10810
    socks = a.lan_share_plan("socks5", "192.168.1.10", 1080,
                             "192.168.1.0/24")
    assert socks["protocol"] == "socks5"
    with pytest.raises(ValueError):
        a.lan_share_plan("socks5", "10.0.0.5", 1080, "192.168.1.0/24")
    with pytest.raises(ValueError):
        a.lan_share_plan("socks5", "8.8.8.8", 1080)
    with pytest.raises(ValueError):
        a.lan_share_plan("bogus", "192.168.1.10", 1080)
    assert a.source_allowed("192.168.1.20", "192.168.1.0/24")
    assert not a.source_allowed("10.0.0.1", "192.168.1.0/24")
    assert a.source_allowed("192.168.1.20")
    assert not a.source_allowed("8.8.8.8")
    assert not a.source_allowed("junk", "192.168.1.0/24")


# ---------------------------------------------------------------- reconnect
def test_reconnect_watcher_backoff_and_manual_stop():
    reachable = [True]
    reconnects = []
    watcher = a.ReconnectWatcher(lambda: reachable[0],
                                 on_reconnect=lambda: reconnects.append(1),
                                 base_delay=2, max_delay=10,
                                 clock=lambda: 0.0)
    assert watcher.start() == "watching"
    assert watcher.tick(now=0)["state"] == "connected"
    reachable[0] = False
    snap = watcher.tick(now=1)
    assert snap["state"] == "waiting" and snap["next_attempt_at"] == 3
    assert watcher.tick(now=2)["action"] == "none"
    snap = watcher.tick(now=3)
    assert snap["attempts"] == 1 and snap["state"] == "waiting"
    assert snap["next_attempt_at"] == 7  # backoff doubled to 4
    reachable[0] = True
    snap = watcher.tick(now=7)
    assert snap["state"] == "connected" and reconnects == [1]
    assert snap["attempts"] == 0
    watcher.manual_stop()
    reachable[0] = False
    assert watcher.notify_disconnected(now=8) == "manual_stop"
    assert watcher.tick(now=100)["state"] == "manual_stop"
    watcher.start()
    assert watcher.tick(now=101)["state"] == "waiting"


def test_reconnect_watcher_max_attempts():
    watcher = a.ReconnectWatcher(lambda: False, base_delay=1,
                                 max_attempts=2, clock=lambda: 0.0)
    watcher.start()
    watcher.tick(now=0)
    watcher.tick(now=1)
    snap = watcher.tick(now=3)
    assert snap["state"] == "failed"


# ---------------------------------------------------------------- guide
def test_guide_steps_and_coach():
    for lang in ("fa", "en"):
        steps = a.GUIDE_STEPS[lang]
        assert len(steps) >= 5
        assert all(set(s) == {"title", "body"} and s["title"]
                   and s["body"] for s in steps)
    coach = a.CoachState()
    assert coach.next_step("en")["index"] == 0
    coach.mark_seen(0)
    coach.mark_seen(1)
    assert coach.is_seen(0)
    assert coach.next_step("en")["index"] == 2
    assert coach.progress("en")["seen"] == 2
    restored = a.CoachState.from_dict(coach.to_dict())
    assert restored.is_seen(1)
    coach.reset()
    assert coach.progress("fa")["seen"] == 0
    for i in range(len(a.GUIDE_STEPS["fa"])):
        coach.mark_seen(i)
    assert coach.next_step("fa") is None
    assert coach.progress("fa")["complete"]


# ---------------------------------------------------------------- sanitize
def test_sanitize_engine_settings():
    data = {
        "xray": {
            "config_link": VLESS, "subscription_url": "https://x/sub",
            "spoof_method": "combined", "mux": True,
            "profiles": [{"name": "P1", "uri": VLESS,
                          "bookmarked": True, "verified_country": "DE",
                          "credential": UUID}],
            "bookmarks": [VLESS, "keep-me"],
        },
        "pow": {"recipe": "fast", "password": "pw", "token": "tok",
                "sni_priority": ["a.com"]},
        "tor": {"transport": "snowflake", "nested": {"api_token": "x",
                                                     "ipv6": True}},
        "geph": {"exit": "DE"},
    }
    clean = a.sanitize_engine_settings(data)
    assert clean["xray"]["spoof_method"] == "combined"
    assert clean["xray"]["mux"] is True
    assert "config_link" not in clean["xray"]
    assert "subscription_url" not in clean["xray"]
    profile = clean["xray"]["profiles"][0]
    assert profile == {"name": "P1", "bookmarked": True,
                       "verified_country": "DE"}
    assert clean["xray"]["bookmarks"] == ["keep-me"]
    assert clean["pow"] == {"recipe": "fast", "sni_priority": ["a.com"]}
    assert clean["tor"] == {"transport": "snowflake",
                            "nested": {"ipv6": True}}
    assert clean["geph"] == {"exit": "DE"}
    assert UUID not in json.dumps(clean)
    assert data["xray"]["config_link"] == VLESS  # input untouched
