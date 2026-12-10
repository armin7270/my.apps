package com.tipstopnetwork.app.engine.wireguard

import java.net.InetAddress
import java.net.ServerSocket

/**
 * Shared probe helpers kept after the WireGuard engine was removed: Geph's probe and
 * connection coordinator still allocate their local ports through [freePort].
 */
object WgProbe {
    internal fun freePort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
}
