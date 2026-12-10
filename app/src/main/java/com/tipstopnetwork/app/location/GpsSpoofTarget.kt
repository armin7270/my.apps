package com.tipstopnetwork.app.location

import android.content.Context
import com.tipstopnetwork.app.engine.EngineMode
import com.tipstopnetwork.app.engine.EngineModeStore
import com.tipstopnetwork.app.engine.pow.PowEngineStore
import com.tipstopnetwork.app.engine.tor.TorEngineStore
import com.tipstopnetwork.app.profiles.CountryMetadata
import com.tipstopnetwork.app.profiles.ProfileStore
import com.tipstopnetwork.app.vpn.ExitIpInfoRepository
import java.util.Locale

internal object GpsSpoofTarget {
    fun countryCode(
        engine: EngineMode,
        profileCountry: String?,
        torExit: String?,
        powExit: String?,
        exitIpCountry: String?,
    ): String? {
        val selected = when {
            engine.isTor -> twoLetter(torExit)
            engine.isPow -> twoLetter(powExit)
            // Serverless exits from the user's own IP; never spoof to the
            // Xray profile country. Only a verified exit-IP country may apply.
            engine.isServerless -> null
            // Panel exit country is only known after the verified exit-IP
            // lookup; never spoof to the Xray profile country.
            engine.isPanel -> null
            // SSH exit country is only known after the verified exit-IP
            // lookup; never spoof to the Xray profile country.
            engine.isSsh -> null
            else -> twoLetter(profileCountry)
        }
        return selected ?: twoLetter(exitIpCountry)
    }

    fun fromContext(context: Context): String? {
        val app = context.applicationContext
        val engine = EngineModeStore.get(app).snapshot()
        return countryCode(
            engine = engine,
            profileCountry = ProfileStore(app).selectedProfile().country.countryCode,
            torExit = TorEngineStore.get(app).snapshot().exitCountryCode,
            powExit = PowEngineStore.get(app).snapshot().exitCountryCode,
            exitIpCountry = ExitIpInfoRepository.get(app).state.value.info?.countryCode,
        )
    }

    fun displayName(code: String?, persian: Boolean): String {
        val iso = twoLetter(code) ?: return ""
        val locale = if (persian) Locale("fa") else Locale.ENGLISH
        val localized = Locale("", iso).getDisplayCountry(locale).trim()
        if (localized.isNotEmpty() && !localized.equals(iso, ignoreCase = true)) return localized
        return CountryMetadata.resolve(iso, null).countryName
    }

    private fun twoLetter(raw: String?): String? {
        val value = raw?.trim()?.uppercase(Locale.US).orEmpty()
        return value.takeIf { it.length == 2 && it.all { ch -> ch in 'A'..'Z' } }
    }
}
