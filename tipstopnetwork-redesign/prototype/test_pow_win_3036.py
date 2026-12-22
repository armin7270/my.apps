import pathlib
ROOT=pathlib.Path(__file__).resolve().parents[1]
def read(p): return (ROOT/p).read_text()
def test_thorough_budget_mismatch_removed():
    d=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/DirectEngine.kt")
    assert '"scan_mode", scanMode' in d
    assert 'if (index == 1) "balanced" else "turbo"' in d
    assert '"thorough"' not in d.split("scan_mode")[1][:200]
def test_scan_keeps_fallbacks():
    d=read("android/app/src/main/kotlin/ir/tipstopnetwork/app/DirectEngine.kt")
    assert "accepted.size < 6 && checked < 96" in d
def test_other_log_fixes():
    assert "minOf(timeoutMs, 8_000L)" in read("android/app/src/main/kotlin/ir/tipstopnetwork/app/CleanGameEngines.kt")
    assert "lock == null && !proof.verifiable" in read("lib/core/orchestrator.dart")
    assert "npmjs.com (default)" in read("lib/main.dart")
def test_version():
    assert "3.0.36+2037" in read("pubspec.yaml")
