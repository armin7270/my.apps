package com.tipstopnetwork.desktop.core

import java.util.concurrent.TimeUnit

/**
 * Windows per-user system proxy (HKCU Internet Settings) — the desktop
 * equivalent of Android's VPN in "system proxy" mode.
 *
 * set():   writes ProxyEnable=1 / ProxyServer=socks=127.0.0.1:<port> and
 *          notifies WinINet so running apps pick it up immediately.
 * clear(): restores the exact previous values (saved on first set).
 *
 * A JVM shutdown hook is installed on first set() so the proxy is restored
 * even if the app is killed; engines also clear() on clean disconnect.
 */
object SystemProxy {
    private const val KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings"

    @Volatile private var savedEnable: String? = null
    @Volatile private var savedServer: String? = null
    @Volatile private var savedOverride: String? = null
    @Volatile private var hookInstalled = false

    private fun regQuery(name: String): String? {
        val p = ProcessBuilder("reg", "query", KEY, "/v", name)
            .redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString()
        p.waitFor(5, TimeUnit.SECONDS)
        val line = out.lineSequence().firstOrNull { it.trimStart().startsWith(name) } ?: return null
        // reg output: "    ProxyEnable    REG_DWORD    0x1" — value is the last token.
        return line.trim().split(Regex("\\s+")).lastOrNull()?.ifBlank { null }
    }

    private fun regSet(name: String, type: String, value: String) {
        val p = ProcessBuilder("reg", "add", KEY, "/v", name, "/t", type, "/d", value, "/f")
            .redirectErrorStream(true).start()
        p.inputStream.readBytes()
        check(p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0) { "reg add $name failed" }
    }

    private fun regDelete(name: String) {
        val p = ProcessBuilder("reg", "delete", KEY, "/v", name, "/f")
            .redirectErrorStream(true).start()
        p.inputStream.readBytes()
        p.waitFor(5, TimeUnit.SECONDS)
    }

    /** WinINet refresh via PowerShell P/Invoke (InternetSetOption 39/37). */
    private fun notifyWinInet() {
        val ps = """
            Add-Type -TypeDefinition @'
            using System; using System.Runtime.InteropServices;
            public class WinInet { [DllImport("wininet.dll", SetLastError=true)]
              public static extern bool InternetSetOption(IntPtr h, int opt, IntPtr buf, int len); }
            '@
            [WinInet]::InternetSetOption([IntPtr]::Zero, 39, [IntPtr]::Zero, 0) | Out-Null
            [WinInet]::InternetSetOption([IntPtr]::Zero, 37, [IntPtr]::Zero, 0) | Out-Null
        """.trimIndent()
        runCatching {
            val p = ProcessBuilder(
                "powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                "-Command", ps,
            ).redirectErrorStream(true).start()
            p.inputStream.readBytes()
            p.waitFor(10, TimeUnit.SECONDS)
        }
    }

    @Synchronized
    fun set(socksPort: Int) {
        if (savedEnable == null) {
            savedEnable = regQuery("ProxyEnable") ?: "0x0"
            savedServer = regQuery("ProxyServer")
            savedOverride = regQuery("ProxyOverride")
        }
        if (!hookInstalled) {
            Runtime.getRuntime().addShutdownHook(Thread { runCatching { clear() } })
            hookInstalled = true
        }
        regSet("ProxyServer", "REG_SZ", "socks=127.0.0.1:$socksPort")
        regSet("ProxyOverride", "REG_SZ", "<local>")
        regSet("ProxyEnable", "REG_DWORD", "1")
        notifyWinInet()
    }

    @Synchronized
    fun clear() {
        val enable = savedEnable ?: return
        if (savedServer != null) regSet("ProxyServer", "REG_SZ", savedServer!!) else regDelete("ProxyServer")
        if (savedOverride != null) regSet("ProxyOverride", "REG_SZ", savedOverride!!) else regDelete("ProxyOverride")
        regSet("ProxyEnable", "REG_DWORD", if (enable == "0x1" || enable == "1") "1" else "0")
        savedEnable = null; savedServer = null; savedOverride = null
        notifyWinInet()
    }
}
