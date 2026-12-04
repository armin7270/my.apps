package com.tipstopnetwork.desktop.proxy

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.win32.StdCallLibrary
import com.tipstopnetwork.desktop.settings.AppSettings

/**
 * Windows system proxy (HKCU\...\Internet Settings) via JNA:
 *  - registry read/write through Advapi32Util,
 *  - InternetSetOption(SETTINGS_CHANGED / REFRESH) through WinINet so
 *    browsers pick the change up immediately without a restart.
 *
 * enable() first snapshots the user's current values into [AppSettings];
 * restore() puts them back exactly (deleting values that did not exist).
 * All calls are no-ops off Windows.
 */
object SystemProxy {

    private const val KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings"
    private const val INTERNET_OPTION_SETTINGS_CHANGED = 39
    private const val INTERNET_OPTION_REFRESH = 37

    val isWindows: Boolean get() = System.getProperty("os.name").orEmpty().lowercase().contains("win")

    /** Point the system proxy at our local SOCKS listener and remember the old state. */
    fun enable(settings: AppSettings, socksAddress: String) {
        if (!isWindows) return
        if (!settings.proxyBackupTaken) {
            settings.prevProxyEnable = intValue("ProxyEnable")?.toString()
            settings.prevProxyServer = stringValue("ProxyServer")
            settings.prevAutoConfigUrl = stringValue("AutoConfigURL")
            settings.proxyBackupTaken = true
            settings.save()
        }
        Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, KEY, "ProxyServer", "socks=$socksAddress")
        Advapi32Util.registrySetIntValue(WinReg.HKEY_CURRENT_USER, KEY, "ProxyEnable", 1)
        notifyChange()
    }

    /** Restore whatever the user had before we connected. */
    fun restore(settings: AppSettings) {
        if (!isWindows) return
        if (!settings.proxyBackupTaken) return
        restoreString("ProxyServer", settings.prevProxyServer)
        restoreString("AutoConfigURL", settings.prevAutoConfigUrl)
        val enable = settings.prevProxyEnable?.toIntOrNull()
        if (enable == null) {
            runCatching { Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, KEY, "ProxyEnable") }
        } else {
            Advapi32Util.registrySetIntValue(WinReg.HKEY_CURRENT_USER, KEY, "ProxyEnable", enable)
        }
        settings.proxyBackupTaken = false
        settings.prevProxyEnable = null
        settings.prevProxyServer = null
        settings.prevAutoConfigUrl = null
        settings.save()
        notifyChange()
    }

    private fun restoreString(name: String, value: String?) {
        if (value == null) {
            runCatching { Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, KEY, name) }
        } else {
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, KEY, name, value)
        }
    }

    private fun stringValue(name: String): String? = runCatching {
        if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, KEY, name)) {
            Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, KEY, name)
        } else {
            null
        }
    }.getOrNull()

    private fun intValue(name: String): Int? = runCatching {
        if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, KEY, name)) {
            Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, KEY, name)
        } else {
            null
        }
    }.getOrNull()

    private fun notifyChange() {
        runCatching {
            WinInet.INSTANCE.InternetSetOption(null, INTERNET_OPTION_SETTINGS_CHANGED, null, 0)
            WinInet.INSTANCE.InternetSetOption(null, INTERNET_OPTION_REFRESH, null, 0)
        }
    }

    /** Minimal self-contained WinINet mapping (only what we need). */
    private interface WinInet : StdCallLibrary {
        fun InternetSetOption(hInternet: Pointer?, dwOption: Int, lpBuffer: Pointer?, dwBufferLength: Int): Boolean

        companion object {
            val INSTANCE: WinInet = Native.load("wininet", WinInet::class.java)
        }
    }
}
