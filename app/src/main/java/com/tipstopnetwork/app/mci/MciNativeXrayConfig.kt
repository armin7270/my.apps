package com.tipstopnetwork.app.mci

import com.tipstopnetwork.app.ai.AiRoutePlan
import com.tipstopnetwork.app.engine.bpb.BpbSettings
import com.tipstopnetwork.app.profiles.ProxyProfile
import com.tipstopnetwork.app.settings.AdvancedSettingsData


internal object MciNativeXrayConfig {
    fun build(
        edge: MciEdge = MciConfig.PRIMARY_EDGE,
        settings: AdvancedSettingsData = AdvancedSettingsData.DEFAULT,
        profile: ProxyProfile = ProxyProfile.ADVANCED_SETTINGS_TEMPLATE,
        runtimeOptions: MciXrayRuntimeOptions = MciXrayRuntimeOptions.DEFAULT,
        aiRoute: AiRoutePlan? = null,
        socksTunPort: Int? = null,
        bpbSettings: BpbSettings = BpbSettings.DEFAULT,
    ): String = MciXrayConfigBuilder.build(
        edge,
        settings,
        profile,
        nativeTun = true,
        runtimeOptions = runtimeOptions,
        aiRoute = aiRoute,
        socksTunPort = socksTunPort,
        bpbSettings = bpbSettings,
    )
}
