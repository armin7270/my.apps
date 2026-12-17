package ir.tipstopnetwork.app

/**
 * IPC contract between PowEngine (main process) and PowPsiphonService
 * (":uacpow" process). The Psiphon core runs in its own process exactly
 * like the current app: its Go runtime (libgopsi.so, isolated from the
 * Xray gojni) never shares a process with the shell, and a core crash
 * cannot take the UI down. Socket protection crosses back over this
 * IPC: the service sends each fd, the main process protect()s it
 * through TipsVpnService so Psiphon dials bypass the TUN.
 */
internal object PowPsiphonIpc {
    const val SERVICE_CLASS = "ir.tipstopnetwork.app.PowPsiphonService"
    const val KEY_CONFIG = "config"
    const val ASSET_SERVER_ENTRIES = "server_entries.txt"
    const val KEY_MESSAGE = "message"
    const val KEY_REGION = "region"
    const val KEY_FD = "fd"
    const val KEY_ERROR = "error"

    const val MSG_START = 1
    const val MSG_STOP = 2
    const val MSG_CONNECTED = 3
    const val MSG_EXITING = 4
    const val MSG_CONNECTING = 5
    const val MSG_SOCKS_PORT = 6
    const val MSG_DIAGNOSTIC = 7
    const val MSG_SERVER_REGION = 10
    const val MSG_PROTECT = 13
    const val MSG_PROTECT_RESULT = 14
    const val MSG_START_FAILED = 15
    const val MSG_STOPPED = 16
}
