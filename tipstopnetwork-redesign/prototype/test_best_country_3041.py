from pathlib import Path
R = Path(__file__).resolve().parents[1]
def read(p): return (R / p).read_text()

def test_best_country_auto_contract():
    orch = read('lib/core/orchestrator.dart')
    cache = read('lib/core/country_ping_cache.dart')
    main = read('lib/main.dart')
    # Auto no-lock: foreign only, direct/IR excluded, cached target
    assert "bestPing = lock == 'BEST'" in orch
    assert 'autoForeign = auto && bestPing' in orch
    assert 'auto && lock == null' not in orch
    assert "'TIP Direct', 'Clean IP', 'GameDNS'" in orch
    assert 'direct/IR excluded from best-country Auto' in orch
    assert 'foreignOnly: autoForeign' in orch
    # 3.0.43: US + fast Europe pool, 24h freshness, latest wins
    assert "exploreCountries = ['GB', 'FR', 'DE', 'NL', 'US', 'PL', 'LT']" in cache
    assert 'freshFor = Duration(hours: 24)' in cache
    assert 'gephFreeCountries' in cache and 'speedMbps' in cache
    assert 'countryScore' in orch and 'probeSpeed' in orch
    assert 'bestMaxPingMs = 1200' in orch and 'bestMinMbps = 3.0' in orch
    assert 'switchCountry' in orch
    socks = read('android/app/src/main/kotlin/ir/tipstopnetwork/app/SocksTrace.kt')
    assert 'downloadSpeed' in socks and 'speed.cloudflare.com' in socks
    assert "country != 'IR'" in cache and "country != 'T1'" in cache
    # No extra engines/probes: only bounded re-probe + one switch
    assert 'race re-probe ping=' in orch
    assert 'Duration(seconds: 4)' in orch
    assert 'switchedForDegradation' in orch
    assert 'post-TUN ping degraded' in orch
    # Separate chips exactly as preview: No lock beside Best ping
    assert "'BEST'," in main and "t('بدون قفل', 'No lock')" in main
    assert "t('بهترین پینگ', 'Best ping')" in main
    # Persistence wiring
    assert 'getCountryPingCache' in main and 'setCountryPingCache' in main
    assert 'countryPingCache' in read(
        'android/app/src/main/kotlin/ir/tipstopnetwork/app/ExtrasStore.kt')
    # Stale last-error scoped to after latest connect
    diag = read('lib/core/diagnostic_report.dart')
    assert "connected engine=" in diag and 'problemLines' in diag
    assert 'version: 3.0.43+2044' in read('pubspec.yaml')
