package com.uacspoofer.mobile.engine.tor;

/**
 * JNI bridge for the prebuilt libhev-socks5-tunnel.so
 * (hev-socks5-tunnel by heiher, MIT — https://github.com/heiher/hev-socks5-tunnel;
 * see NOTICE.md).
 *
 * The library registers its natives from JNI_OnLoad against this exact class name
 * (com/uacspoofer/mobile/engine/tor/HevSocks5Tunnel) — it was built for the upstream
 * UAC Spoofer package. This class therefore deliberately keeps the original package
 * so the registration finds it; the rest of the app lives in ir.tipstopnetwork.app.
 * Do not move or rename this class without rebuilding the native library, or every
 * TUN-relay engine fails with UnsatisfiedLinkError when the relay starts.
 *
 * Modified version (2026-12-16, TipsTopNetwork redesign): a missing
 * libhev-socks5-tunnel.so is captured in {@link #loadError()} instead of
 * crashing class initialisation, so startTun can fail honestly with the
 * real reason. Callers MUST check {@link #isLoaded()} before invoking any
 * native method. The binary itself is packaged by CI into
 * android/app/src/main/jniLibs/<abi>/ and is not vendored here.
 */
public final class HevSocks5Tunnel {
    private static final Throwable LOAD_ERROR;

    static {
        Throwable error = null;
        try {
            System.loadLibrary("hev-socks5-tunnel");
        } catch (Throwable t) {
            error = t;
        }
        LOAD_ERROR = error;
    }

    private HevSocks5Tunnel() {}

    public static boolean isLoaded() {
        return LOAD_ERROR == null;
    }

    /** The real load failure, or null when the library loaded. */
    public static Throwable loadError() {
        return LOAD_ERROR;
    }

    public static native boolean TProxyStartService(String configPath, int fd);

    public static native boolean TProxyStopService();

    public static native boolean TProxyIsRunning();

    public static native long[] TProxyGetStats();
}
