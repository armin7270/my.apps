from pathlib import Path
R=Path(__file__).resolve().parents[1]
def read(p): return (R/p).read_text()
def test_pow_speed_profile():
    svc=read('android/app/src/main/kotlin/ir/tipstopnetwork/app/TipsVpnService.kt')
    pow=read('android/app/src/main/kotlin/ir/tipstopnetwork/app/PowEngine.kt')
    assert 'powThroughput = true' in pow
    assert 'if (powThroughput) 1400' in svc
    for v in ['32768','262144','4096','20000','300000','task-stack-size','keepalive-timeout']:
        assert v in svc, v
    assert 'workerPool = 6' in pow and 'candidateCount = 16' in pow
    assert 'NetworkLatencyMultiplier' in pow
    assert 'version: 3.0.43+2044' in read('pubspec.yaml')
