"""Reference implementation of the unified TipsTopNetwork connection contract.

Mirrors lib/core/orchestrator.dart. Pure logic, no network: adapters are
injected, so the state machine can be unit-tested without any engine binary.
"""
from __future__ import annotations

import asyncio
from dataclasses import dataclass, field
from enum import Enum


class StepState(Enum):
    QUEUED = "queued"
    TESTING = "testing"
    DONE = "done"
    SKIPPED = "skipped"
    REJECTED = "rejected"


@dataclass
class Step:
    engine: str
    phase: str  # scan|start|traffic|exit|tun|connected
    state: StepState
    detail: str = ""
    ping_ms: int | None = None


@dataclass
class ScanResult:
    checked: int
    total: int
    accepted: int
    selected: str | None


@dataclass
class ExitProof:
    ip: str | None
    country: str | None  # ISO code; None/"T1" means unverifiable


@dataclass
class EngineResult:
    engine: str
    connected: bool
    reason: str = ""
    exit_ip: str | None = None
    exit_country: str | None = None
    steps: list[Step] = field(default_factory=list)


class EngineAdapter:
    """One contract for every engine. No engine may bypass a phase."""

    name = "engine"
    # Countries this engine can honestly deliver; None = unknown/any.
    deliverable_countries: set[str] | None = None
    # True when exit country is decided by the network (e.g. WARP), so a
    # country lock can only be honoured from a remembered proof.
    network_decided_exit = False

    async def scan(self, lock: str | None) -> ScanResult: raise NotImplementedError
    async def start(self, scan: ScanResult) -> None: raise NotImplementedError
    async def probe_traffic(self) -> int: raise NotImplementedError  # ping ms
    async def prove_exit(self) -> ExitProof: raise NotImplementedError
    async def start_tun(self) -> None: raise NotImplementedError
    async def stop(self) -> None: raise NotImplementedError


def dedupe_bridges(bridges: list[str]) -> list[str]:
    """Dedupe WebTunnel bridges by address, keeping the last fingerprint.

    Fixes the duplicate-bridge conflict Tor logged when the same
    192.0.2.82:443 appeared with two fingerprints.
    """
    by_addr: dict[str, str] = {}
    for b in bridges:
        addr = b.split(":")[0] + ":" + b.split(":")[1] if b.count(":") >= 2 else b
        by_addr[addr] = b
    return list(by_addr.values())


class Orchestrator:
    def __init__(self, adapters: list[EngineAdapter], memory: dict | None = None,
                 max_exit_retries: int = 2):
        self.adapters = adapters
        self.memory = memory or {}  # (network_fp, lock) -> {engine, exit_country, exit_ip}
        self.max_exit_retries = max_exit_retries
        self.steps: list[Step] = []

    def _step(self, engine, phase, state, detail="", ping_ms=None):
        s = Step(engine, phase, state, detail, ping_ms)
        self.steps.append(s)
        return s

    async def _run_engine(self, a: EngineAdapter, lock: str | None,
                          network_fp: str) -> EngineResult:
        steps: list[Step] = []
        def st(phase, state, detail="", ping_ms=None):
            s = Step(a.name, phase, state, detail, ping_ms)
            steps.append(s); self.steps.append(s); return s

        # Country-lock prefilter: an engine that cannot honestly deliver the
        # locked country is rejected up front, visibly, before any start.
        if lock and a.deliverable_countries is not None and lock not in a.deliverable_countries:
            st("scan", StepState.SKIPPED, f"cannot deliver {lock}")
            return EngineResult(a.name, False, f"cannot deliver {lock}", steps=steps)
        if lock and a.network_decided_exit:
            remembered = self.memory.get((network_fp, lock), {})
            if remembered.get("engine") == a.name and remembered.get("exit_country") != lock:
                # Known from this network: exit is not the locked country.
                # Still scan visibly (hard rule), but never start/TUN serially.
                scan = await a.scan(lock)
                st("scan", StepState.DONE,
                   f"{scan.checked}/{scan.total} accepted={scan.accepted}")
                st("exit", StepState.REJECTED,
                   f"remembered exit {remembered.get('exit_country')} != {lock}")
                return EngineResult(a.name, False, "remembered exit mismatch", steps=steps)

        phase = "scan"
        try:
            scan = await a.scan(lock)
            st("scan", StepState.DONE,
               f"{scan.checked}/{scan.total} accepted={scan.accepted} selected={scan.selected}")
            if scan.accepted == 0:
                st("start", StepState.REJECTED, "no clean candidate")
                return EngineResult(a.name, False, "scan found nothing", steps=steps)
            phase = "start"
            await a.start(scan)
            st("start", StepState.DONE)
            phase = "traffic"
            ping = await a.probe_traffic()  # real request through the tunnel
            st("traffic", StepState.DONE, "real traffic verified", ping)
            # Exit-country proof through THIS engine's own path only.
            phase = "exit"
            proof = ExitProof(None, None)
            for attempt in range(self.max_exit_retries + 1):
                proof = await a.prove_exit()
                if proof.country and proof.country != "T1":
                    break
                st("exit", StepState.TESTING,
                   f"exit country unverifiable (attempt {attempt + 1}), new circuit")
            if lock:
                if not proof.country or proof.country == "T1":
                    st("exit", StepState.REJECTED, "exit country unverifiable")
                    await a.stop()
                    return EngineResult(a.name, False, "exit unverifiable", steps=steps)
                if proof.country != lock:
                    st("exit", StepState.REJECTED, f"exit {proof.country} != {lock}")
                    self.memory[(network_fp, lock)] = {
                        "engine": a.name, "exit_country": proof.country,
                        "exit_ip": proof.ip}
                    await a.stop()
                    return EngineResult(a.name, False, "exit country mismatch", steps=steps)
            st("exit", StepState.DONE, f"{proof.ip} {proof.country}")
            phase = "tun"
            await a.start_tun()
            st("tun", StepState.DONE)
            st("connected", StepState.DONE, f"via {a.name}")
            self.memory[(network_fp, lock)] = {
                "engine": a.name, "exit_country": proof.country, "exit_ip": proof.ip}
            return EngineResult(a.name, True, "connected", proof.ip, proof.country, steps)
        except asyncio.CancelledError:
            await a.stop()
            raise
        except Exception as e:  # honest rejection with the real reason
            st(phase, StepState.REJECTED, str(e))
            try:
                await a.stop()
            except Exception:
                pass
            return EngineResult(a.name, False, str(e), steps=steps)

    async def connect(self, lock: str | None = None, network_fp: str = "default",
                      manual_engine: str | None = None) -> EngineResult:
        """Race engines concurrently; first fully-verified winner wins.

        No serial fast-path: a network-decided engine (Direct/WARP) never
        blocks lock-capable engines while its exit country is checked.
        """
        pool = [a for a in self.adapters
                if manual_engine is None or a.name == manual_engine]
        # Remembered healthy engine first, but still raced, never trusted blind.
        remembered = self.memory.get((network_fp, lock), {}).get("engine")
        pool.sort(key=lambda a: 0 if a.name == remembered else 1)
        tasks = {asyncio.create_task(self._run_engine(a, lock, network_fp)): a
                 for a in pool}
        failures: list[EngineResult] = []
        try:
            while tasks:
                done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
                for t in done:
                    a = tasks.pop(t)
                    r = t.result()
                    if r.connected:
                        for other, oa in list(tasks.items()):
                            other.cancel()
                        await asyncio.gather(*tasks, return_exceptions=True)
                        return r
                    failures.append(r)
        except asyncio.CancelledError:
            for t in tasks:
                t.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
            raise
        reasons = "; ".join(f"{f.engine}: {f.reason}" for f in failures)
        steps = [s for f in failures for s in f.steps]
        return EngineResult("auto", False, reasons or "no engine available",
                            steps=steps)
