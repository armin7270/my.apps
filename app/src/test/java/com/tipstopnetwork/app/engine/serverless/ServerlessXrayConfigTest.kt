package com.tipstopnetwork.app.engine.serverless

import com.tipstopnetwork.app.settings.AdvancedSettingsData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerlessXrayConfigTest {
    private fun build(
        paused: Boolean = false,
        iranDirect: Boolean = true,
        settings: ServerlessSettings = ServerlessSettings.DEFAULT,
    ): String = ServerlessXrayConfig.build(
        serverless = settings,
        advanced = AdvancedSettingsData.DEFAULT,
        iranDirect = iranDirect,
        paused = paused,
        whitelistHosts = listOf("example.ir"),
    )

    @Test
    fun proxyOutboundIsFreedomWithOneCombinedFinalmask() {
        val json = build()
        assertTrue(json.contains("\"tag\":\"proxy\",\"protocol\":\"freedom\""))
        // Exactly one finalmask key in the whole config (TCP fragment + UDP
        // noise combined), never two colliding keys.
        assertEquals(1, Regex("\"finalmask\"").findAll(json).count())
        assertTrue(json.contains("\"type\":\"fragment\""))
        assertTrue(json.contains("\"packets\":\"tlshello\""))
        assertTrue(json.contains("\"lengths\":[\"100-200\"]"))
        assertTrue(json.contains("\"delays\":[\"10-20\"]"))
        assertTrue(json.contains("\"type\":\"noise\""))
        // maxSplit 0 = omitted, mirroring BPB's default shape.
        assertFalse(json.contains("\"maxSplit\""))
        // No server/account fields anywhere: exit IP stays the user's own.
        assertFalse(json.contains("\"vnext\""))
        assertFalse(json.contains("\"servers\""))
    }

    @Test
    fun routingHonorsIranDirectWhitelistAndPause() {
        val json = build()
        assertTrue(json.contains("geosite:category-ir"))
        assertTrue(json.contains("example.ir"))
        assertTrue(json.contains("\"port\":\"53\",\"outboundTag\":\"dns-out\""))

        val paused = build(paused = true)
        assertTrue(paused.contains("\"inboundTag\":[\"socks-in\"],\"network\":\"tcp,udp\",\"outboundTag\":\"direct\""))
        assertFalse(paused.contains("geosite:category-ir"))
    }

    @Test
    fun noiseOffKeepsFragmentOnly() {
        val json = build(settings = ServerlessSettings.DEFAULT.copy(udpNoiseEnabled = false))
        assertEquals(1, Regex("\"finalmask\"").findAll(json).count())
        assertTrue(json.contains("\"type\":\"fragment\""))
        assertFalse(json.contains("\"type\":\"noise\""))
    }

    @Test
    fun defaultsValidateAndForceFragmentOn() {
        val effective = ServerlessSettings.DEFAULT.validated().toBpbSettings()
        assertTrue(effective.fragmentEnabled)
        assertEquals("100-200", effective.fragmentLength.toString())
        assertEquals("10-20", effective.fragmentDelay.toString())
    }
}
