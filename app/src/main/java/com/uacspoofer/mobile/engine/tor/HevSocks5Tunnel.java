package com.uacspoofer.mobile.engine.tor;

/**
 * JNI bridge for the prebuilt libhev-socks5-tunnel.so.
 *
 * The library registers its natives from JNI_OnLoad against this exact class name
 * (com/uacspoofer/mobile/engine/tor/HevSocks5Tunnel) — it was built for the upstream
 * UAC Spoofer package and cannot be rebuilt here. This class therefore deliberately
 * keeps the original package so the registration finds it; the rest of the app lives
 * in com.tipstopnetwork.app. Do not move or rename this class without rebuilding the
 * native library, or every TUN-relay engine (WireGuard, Geph, Firefox VPN, Tor, PoW)
 * fails with UnsatisfiedLinkError when the relay starts.
 */
public final class HevSocks5Tunnel {
    static {
        System.loadLibrary("hev-socks5-tunnel");
    }

    private HevSocks5Tunnel() {}

    public static native boolean TProxyStartService(String configPath, int fd);

    public static native boolean TProxyStopService();

    public static native boolean TProxyIsRunning();

    public static native long[] TProxyGetStats();
}
