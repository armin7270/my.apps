import asyncio
import unittest

from orchestrator import (EngineAdapter, ExitProof, Orchestrator, ScanResult,
                          dedupe_bridges)


class Fake(EngineAdapter):
    def __init__(self, name, country, delay=0.0, network_decided=False,
                 deliverable=None, proof_sequence=None):
        self.name = name
        self.country = country
        self.delay = delay
        self.network_decided_exit = network_decided
        self.deliverable_countries = deliverable
        self.proof_sequence = proof_sequence
        self.stopped = False
        self.tun = False

    async def scan(self, lock):
        await asyncio.sleep(self.delay)
        return ScanResult(48, 48, 15, "162.159.198.31:443")

    async def start(self, scan):
        await asyncio.sleep(self.delay)

    async def probe_traffic(self):
        return 42

    async def prove_exit(self):
        if self.proof_sequence:
            return self.proof_sequence.pop(0)
        return ExitProof("203.0.113.7", self.country)

    async def start_tun(self):
        self.tun = True

    async def stop(self):
        self.stopped = True


class ContractTests(unittest.IsolatedAsyncioTestCase):
    async def test_direct_ir_exit_rejected_tor_us_wins_without_serial_block(self):
        direct = Fake("uac_direct", "IR", delay=0.05, network_decided=True)
        tor = Fake("tor_webtunnel", "US", delay=0.01)
        r = await Orchestrator([direct, tor]).connect(lock="US", network_fp="wifi")
        self.assertTrue(r.connected)
        self.assertEqual(r.engine, "tor_webtunnel")
        self.assertEqual(r.exit_country, "US")

    async def test_t1_unknown_never_accepted_as_lock(self):
        tor = Fake("tor_webtunnel", None,
                   proof_sequence=[ExitProof("204.8.96.70", "T1")] * 3)
        r = await Orchestrator([tor]).connect(lock="US")
        self.assertFalse(r.connected)
        self.assertIn("unverifiable", r.reason)
        self.assertTrue(tor.stopped)
        self.assertFalse(tor.tun)

    async def test_t1_then_us_after_new_circuit(self):
        tor = Fake("tor_webtunnel", None, proof_sequence=[
            ExitProof(None, "T1"), ExitProof("204.8.96.70", "US")])
        r = await Orchestrator([tor]).connect(lock="US")
        self.assertTrue(r.connected)
        self.assertEqual(r.exit_country, "US")

    async def test_remembered_warp_mismatch_skips_start_but_scans(self):
        direct = Fake("uac_direct", "IR", network_decided=True)
        mem = {("wifi", "US"): {"engine": "uac_direct", "exit_country": "IR"}}
        r = await Orchestrator([direct], memory=mem).connect(lock="US", network_fp="wifi")
        self.assertFalse(r.connected)
        self.assertFalse(direct.tun)
        phases = [(s.phase, s.state.value) for s in r.steps]
        self.assertIn(("scan", "done"), phases)
        self.assertIn(("exit", "rejected"), phases)

    async def test_undeliverable_country_rejected_up_front(self):
        pow_ = Fake("uac_pow", "NL", deliverable={"NL", "DE"})
        r = await Orchestrator([pow_]).connect(lock="US")
        self.assertFalse(r.connected)
        self.assertIn("cannot deliver US", r.reason)

    async def test_no_lock_connects_after_real_traffic(self):
        direct = Fake("uac_direct", "IR", network_decided=True)
        r = await Orchestrator([direct]).connect(lock=None)
        self.assertTrue(r.connected)
        self.assertEqual(r.exit_country, "IR")

    def test_bridge_dedupe_keeps_last_fingerprint(self):
        bridges = ["192.0.2.82:443:AAA:webtunnel", "192.0.2.81:443:BBB:webtunnel",
                   "192.0.2.82:443:CCC:webtunnel"]
        out = dedupe_bridges(bridges)
        self.assertEqual(len(out), 2)
        self.assertIn("192.0.2.82:443:CCC:webtunnel", out)


if __name__ == "__main__":
    unittest.main()
