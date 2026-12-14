// UAC Direct Core
// Copyright (c) 2026 Floxu1 (behroozuac) - UAC-authored contributions only.
// SPDX-License-Identifier: AGPL-3.0-only

package com.tipstopnetwork.app.engine.direct

import com.tipstopnetwork.app.engine.scanner.EngineScanReport
import com.tipstopnetwork.app.ui.ConnectProgressModel
import com.tipstopnetwork.app.ui.MiniStep
import com.tipstopnetwork.app.ui.MiniStepState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectPeerScanTest {
    @Test fun `verified PoW peer and cache lead, excluded dead peer never probed`() {
        val candidates = DirectPeerScan.candidates(
            verifiedPeer = "162.159.198.226:443",
            cachedPeers = listOf("162.159.198.32", "162.159.198.226"),
            excludedIp = "162.159.198.32",
        )
        assertEquals("162.159.198.226", candidates.first())
        assertFalse("162.159.198.32" in candidates)
        assertEquals(candidates.size, candidates.distinct().size)
        assertTrue(candidates.all { it.startsWith("162.159.198.") || it == "162.159.199.2" })
    }

    @Test fun `scan spread covers the 198 range without clustering`() {
        val candidates = DirectPeerScan.candidates(null, emptyList(), null, max = 48)
        assertEquals(48, candidates.size)
        val hosts = candidates.mapNotNull { it.substringAfterLast('.').toIntOrNull() }
        assertTrue(hosts.max() - hosts.min() > 200)
    }

    @Test fun `scan step carries honest counts and cache skip is skipped`() {
        val report = EngineScanReport("panel", 4, 2, 1, selected = "cfg", source = "panel-configs")
        val steps = ConnectProgressModel.withScanStep(
            listOf(MiniStep("core", "Start core", "شروع هسته", MiniStepState.RUNNING)),
            report,
        )
        assertEquals("scan", steps.first().key)
        assertEquals(MiniStepState.DONE, steps.first().state)
        assertTrue(steps.first().detail.contains("2/4"))
        val skipped = ConnectProgressModel.scanStep(
            EngineScanReport("tor_webtunnel", 12, 0, 0, source = "cache"),
        )
        assertEquals(MiniStepState.SKIPPED, skipped.state)
    }
}
