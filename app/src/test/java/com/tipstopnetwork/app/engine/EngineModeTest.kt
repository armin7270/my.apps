package com.tipstopnetwork.app.engine

import com.tipstopnetwork.app.core.ConnectionState
import com.tipstopnetwork.app.vpn.ExitIpInfoRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineModeTest {
    @Test
    fun unknownStoredValueFallsBackToXray() {
        assertEquals(EngineMode.XRAY_CF, EngineMode.fromStored(null))
        assertEquals(EngineMode.XRAY_CF, EngineMode.fromStored(""))
        assertEquals(EngineMode.XRAY_CF, EngineMode.fromStored("cloudflare"))
        assertEquals(EngineMode.XRAY_CF, EngineMode.fromStored("xray_cf"))
        assertEquals(EngineMode.TOR_WEBTUNNEL, EngineMode.fromStored("tor_webtunnel"))
        assertEquals(EngineMode.TOR_WEBTUNNEL, EngineMode.fromStored("TOR_WEBTUNNEL"))
        assertEquals(EngineMode.UAC_POW, EngineMode.fromStored("uac_pow"))
        assertEquals(EngineMode.UAC_POW, EngineMode.fromStored("UAC_POW"))
        assertEquals(EngineMode.SNI_SPOOF, EngineMode.fromStored("sni_spoof"))
        assertEquals(EngineMode.SNI_SPOOF, EngineMode.fromStored("SNI_SPOOF"))
    }

    @Test
    fun engineFlagsAreExclusive() {
        assertTrue(EngineMode.XRAY_CF.isXray)
        assertFalse(EngineMode.XRAY_CF.isTor)
        assertFalse(EngineMode.XRAY_CF.isPow)
        assertTrue(EngineMode.TOR_WEBTUNNEL.isTor)
        assertFalse(EngineMode.TOR_WEBTUNNEL.isXray)
        assertFalse(EngineMode.TOR_WEBTUNNEL.isPow)
        assertTrue(EngineMode.UAC_POW.isPow)
        assertFalse(EngineMode.UAC_POW.isXray)
        assertFalse(EngineMode.UAC_POW.isTor)
        assertTrue(EngineMode.SNI_SPOOF.isSni)
        assertFalse(EngineMode.SNI_SPOOF.isXray)
        assertFalse(EngineMode.SNI_SPOOF.isTor)
        assertFalse(EngineMode.SNI_SPOOF.isPow)
        assertFalse(EngineMode.SNI_SPOOF.isDirect)
        assertFalse(EngineMode.SNI_SPOOF.isGeph)
        assertFalse(EngineMode.XRAY_CF.isSni)
    }

    @Test
    fun engineCanChangeOnlyWhenIdle() {
        assertTrue(canChangeEngineMode(ConnectionState.DISCONNECTED))
        assertTrue(canChangeEngineMode(ConnectionState.ERROR))
        assertFalse(canChangeEngineMode(ConnectionState.CONNECTING))
        assertFalse(canChangeEngineMode(ConnectionState.CONNECTED))
        assertFalse(canChangeEngineMode(ConnectionState.DISCONNECTING))
    }

    @Test
    fun toggledCyclesAllEngines() {
        assertEquals(EngineMode.TOR_WEBTUNNEL, EngineMode.XRAY_CF.toggled())
        assertEquals(EngineMode.UAC_POW, EngineMode.TOR_WEBTUNNEL.toggled())
        assertEquals(EngineMode.UAC_DIRECT, EngineMode.UAC_POW.toggled())
        assertEquals(EngineMode.GEPH, EngineMode.UAC_DIRECT.toggled())
        assertEquals(EngineMode.SNI_SPOOF, EngineMode.GEPH.toggled())
        assertEquals(EngineMode.XRAY_CF, EngineMode.SNI_SPOOF.toggled())
        assertEquals(6, EngineMode.entries.size)
        assertEquals(EngineMode.UAC_DIRECT, EngineMode.fromStored("uac_direct"))
        assertEquals(EngineMode.UAC_DIRECT, EngineMode.fromStored("act_hitch"))
        assertTrue(EngineMode.UAC_DIRECT.isDirect)
        assertFalse(EngineMode.UAC_DIRECT.isXray)
        // Removed engines' stored ids fall back safely to XRAY_CF.
        assertEquals(EngineMode.XRAY_CF, EngineMode.fromStored("falcon"))
        assertEquals(EngineMode.XRAY_CF, EngineMode.fromStored("foxy_firefox"))
        assertEquals(EngineMode.XRAY_CF, EngineMode.fromStored("wireguard"))
    }

    @Test
    fun torExitLookupDoesNotReuseXrayProfileCache() {
        assertEquals(
            "${ExitIpInfoRepository.TOR_LOOKUP_ID}:auto",
            ExitIpInfoRepository.lookupId("builtin:mci", torEngine = true),
        )
        assertEquals(
            "${ExitIpInfoRepository.TOR_LOOKUP_ID}:de",
            ExitIpInfoRepository.lookupId("builtin:mci", torEngine = true, "DE"),
        )
        assertEquals("builtin:mci", ExitIpInfoRepository.lookupId("builtin:mci", torEngine = false))
        assertEquals(
            "${ExitIpInfoRepository.POW_LOOKUP_ID}:auto",
            ExitIpInfoRepository.lookupId("builtin:mci", torEngine = false, powEngine = true),
        )
    }
}
