package com.tipstopnetwork.app.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoLockScanTest {
    private fun uri(name: String, sni: String = "node.example.com") =
        "vless://e6df2095-a73c-4043-8693-8d5a03686870@104.26.13.100:443" +
            "?encryption=none&security=tls&type=ws&host=$sni&sni=$sni&path=%2F#$name"

    @Test
    fun `ranking cache is per network and per location`() {
        assertEquals("net1", AutoLockScan.rankingKey("net1", ""))
        assertEquals("net1|lock:DE", AutoLockScan.rankingKey("net1", "de"))
        assertEquals("net1|lock:NL", AutoLockScan.rankingKey("net1", "NL"))
    }

    @Test
    fun `country hint works for any lock, not one country`() {
        assertTrue(AutoLockScan.countryHint(uri("DE%20%7C%20node"), "DE"))
        assertTrue(AutoLockScan.countryHint(uri("Netherlands%20node"), "NL"))
        assertTrue(AutoLockScan.countryHint(uri("node", sni = "fr.example.com"), "FR"))
        assertFalse(AutoLockScan.countryHint(uri("DE%20%7C%20node"), "NL"))
        // ISO code inside a longer word is not a hint.
        assertFalse(AutoLockScan.countryHint(uri("DENVER%20node"), "DE"))
        assertFalse(AutoLockScan.countryHint(uri("node"), ""))
    }

    @Test
    fun `operator seeds differ by carrier and stay distinct`() {
        val irancell = AutoLockScan.operatorSeeds("irancell")
        val mci = AutoLockScan.operatorSeeds("mci")
        assertEquals("104.26.14.40", irancell.first())
        assertEquals("104.26.13.100", mci.first())
        assertEquals(irancell.size, irancell.distinct().size)
        assertTrue(AutoLockScan.operatorSeeds("shatel").isNotEmpty())
        assertTrue(AutoLockScan.operatorSeeds("unknown").isNotEmpty())
    }

    @Test
    fun `colo country prioritisation is location-general`() {
        assertEquals("DE", AutoLockScan.coloCountry("FRA"))
        assertEquals("NL", AutoLockScan.coloCountry("ams"))
        assertEquals("US", AutoLockScan.coloCountry("IAD"))
        assertNull(AutoLockScan.coloCountry("XXX"))
        assertNull(AutoLockScan.coloCountry(null))
    }

    @Test
    fun `locked order puts location-capable engines first`() {
        assertEquals(
            listOf("uac_pow", "xray_cf", "tor_webtunnel", "panel", "ssh", "geph", "uac_direct"),
            AutoLockScan.LOCKED_ENGINE_IDS,
        )
    }
}
