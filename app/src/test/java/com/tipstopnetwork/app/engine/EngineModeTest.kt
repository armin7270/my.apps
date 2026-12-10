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
        assertEquals(EngineMode.FALCON, EngineMode.UAC_DIRECT.toggled())
        assertEquals(EngineMode.FOXY_FIREFOX, EngineMode.FALCON.toggled())
        assertEquals(EngineMode.WIREGUARD, EngineMode.FOXY_FIREFOX.toggled())
        assertEquals(EngineMode.GEPH, EngineMode.WIREGUARD.toggled())
        assertEquals(EngineMode.XRAY_CF, EngineMode.GEPH.toggled())
        assertEquals(8, EngineMode.entries.size)
        assertEquals(EngineMode.UAC_DIRECT, EngineMode.fromStored("uac_direct"))
        assertEquals(EngineMode.UAC_DIRECT, EngineMode.fromStored("act_hitch"))
        assertTrue(EngineMode.UAC_DIRECT.isDirect)
        assertFalse(EngineMode.UAC_DIRECT.isXray)
        assertEquals(EngineMode.FALCON, EngineMode.fromStored("falcon"))
        assertEquals(EngineMode.FALCON, EngineMode.fromStored("FALCON"))
        assertTrue(EngineMode.FALCON.isFalcon)
        assertFalse(EngineMode.FALCON.isDirect)
        assertFalse(EngineMode.FALCON.isFoxy)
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
