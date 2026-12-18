#!/usr/bin/env python3
"""Windows core config must only use fields the Windows core accepts.
Regression: 3.0.18 PoW died instantly with unknown field
direct_preferred_peer (Android-only). Allowlist from the core error
in Armin's Windows log + UAC SNI Spoofer Windows carrier/config."""
import pathlib, re, sys
allowed = {"config_path","protocol","listen","wireguard_config_path",
"masque_config_path","forced_peer","direct_retry_skip_ip","pow_h2_sni",
"direct_h2_sni","scan_mode","ip_scan","obfuscation_profile",
"obfuscation_parameters","retry_obfuscation_profiles","endpoint_cache_path",
"endpoint_discovery","masque_transport","tls_curve_preset",
"wireguard_data_check","log_level","perf_profile","h2_fragmentation",
"dns_servers","route_block","route_direct","routes_file","team",
"access_client_id","access_client_secret","access_token","access_email",
"gateway","upstream_proxy","http_proxy","scan_once","api_camo",
"renew_masque","quic_tuned","h2_large_windows","h2_socket_tuning",
"h2_speed_pick","h2_fingerprint","ip_scan_strict"}
src = pathlib.Path(__file__).resolve().parent.parent / "windows/runner/direct_engine.cpp"
text = src.read_text()
# keys written into config JSON: \"key\":
keys = set(re.findall(r'\\"([a-z_]+)\\":', text))
bad = keys - allowed
if "direct_preferred_peer" in text.split("config +=")[-1]:
    bad.add("direct_preferred_peer")
if bad:
    print("Windows core config uses rejected fields:", sorted(bad)); sys.exit(1)
for needed in ("pow_h2_sni", "direct_h2_sni", "scan_mode"):
    if needed not in text:
        print("missing", needed); sys.exit(1)
print("windows core config fields OK:", sorted(keys & allowed))
