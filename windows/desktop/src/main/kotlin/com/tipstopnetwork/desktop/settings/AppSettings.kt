package com.tipstopnetwork.desktop.settings

import java.io.File
import java.util.Properties

/**
 * Tiny persisted settings store: %APPDATA%/TipsTopNetwork/settings.properties
 * (falls back to ~/.tipstopnetwork when APPDATA is unset).
 *
 * Also owns the data directory (config files, logs, a user-droppable
 * engines/ folder) and the saved pre-connect Windows proxy values, so the
 * system proxy can be restored exactly on disconnect / app exit.
 */
class AppSettings {

    val dataDir: File = run {
        val appData = System.getenv("APPDATA")
        val base = if (!appData.isNullOrBlank()) File(appData) else File(System.getProperty("user.home"), ".tipstopnetwork")
        File(base, "TipsTopNetwork").apply { mkdirs() }
    }

    private val file = File(dataDir, "settings.properties")
    private val props = Properties()

    var darkTheme: Boolean = true
    var selectedEngineId: String = "xray_cf"
    var configInput: String = ""

    // Snapshot of the user's Windows proxy settings taken right before we
    // override them; null = the value did not exist / proxy was off.
    var prevProxyEnable: String? = null
    var prevProxyServer: String? = null
    var prevAutoConfigUrl: String? = null
    var proxyBackupTaken: Boolean = false

    fun load() {
        if (file.isFile) {
            runCatching { file.inputStream().use { props.load(it) } }
            darkTheme = props.getProperty("darkTheme", "true").toBoolean()
            selectedEngineId = props.getProperty("selectedEngineId", selectedEngineId)
            configInput = props.getProperty("configInput", "")
            prevProxyEnable = props.getProperty("prevProxyEnable")
            prevProxyServer = props.getProperty("prevProxyServer")
            prevAutoConfigUrl = props.getProperty("prevAutoConfigUrl")
            proxyBackupTaken = props.getProperty("proxyBackupTaken", "false").toBoolean()
        }
    }

    fun save() {
        props.setProperty("darkTheme", darkTheme.toString())
        props.setProperty("selectedEngineId", selectedEngineId)
        props.setProperty("configInput", configInput)
        setOrRemove("prevProxyEnable", prevProxyEnable)
        setOrRemove("prevProxyServer", prevProxyServer)
        setOrRemove("prevAutoConfigUrl", prevAutoConfigUrl)
        props.setProperty("proxyBackupTaken", proxyBackupTaken.toString())
        runCatching { file.outputStream().use { props.store(it, "TipsTopNetwork Windows settings") } }
    }

    private fun setOrRemove(key: String, value: String?) {
        if (value == null) props.remove(key) else props.setProperty(key, value)
    }
}
