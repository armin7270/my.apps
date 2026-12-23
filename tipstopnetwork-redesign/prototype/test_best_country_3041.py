from pathlib import Path
R = Path(__file__).resolve().parents[1]
def read(p): return (R / p).read_text()

def test_best_country_auto_contract():
    orch = read('lib/core/orchestrator.dart')
    cache = read('lib/core/country_ping_cache.dart')
    main = read('lib/main.dart')
    # Auto no-lock: foreign only, direct/IR excluded, cached target
    assert 'autoForeign = auto && lock == null' in orch
    assert "'TIP Direct', 'Clean IP', 'GameDNS'" in orch
    assert 'direct/IR excluded from best-country Auto' in orch
    assert 'foreignOnly: autoForeign' in orch
    assert "exploreCountries = ['GB', 'FR', 'DE', 'NL']" in cache
    assert 'freshFor = Duration(hours: 72)' in cache
    assert "country != 'IR'" in cache and "country != 'T1'" in cache
    # No extra engines/probes: only bounded re-probe + one switch
    assert 'race re-probe ping=' in orch
    assert 'Duration(seconds: 4)' in orch
    assert 'switchedForDegradation' in orch
    assert 'post-TUN ping degraded' in orch
    # Persistence wiring
    assert 'getCountryPingCache' in main and 'setCountryPingCache' in main
    assert 'countryPingCache' in read(
        'android/app/src/main/kotlin/ir/tipstopnetwork/app/ExtrasStore.kt')
    # Stale last-error scoped to after latest connect
    diag = read('lib/core/diagnostic_report.dart')
    assert "connected engine=" in diag and 'problemLines' in diag
    assert 'version: 3.0.41+2042' in read('pubspec.yaml')
