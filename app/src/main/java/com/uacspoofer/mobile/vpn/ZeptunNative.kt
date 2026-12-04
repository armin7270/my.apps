package com.uacspoofer.mobile.vpn

import android.net.VpnService
import androidx.annotation.Keep

/**
 * JNI bridge for the prebuilt libzeptun-jni.so.
 *
 * The library registers its natives from JNI_OnLoad against this exact class name
 * (com/uacspoofer/mobile/vpn/ZeptunNative) — it was built for the upstream UAC Spoofer
 * package and cannot be rebuilt here. This object therefore deliberately keeps the
 * original package so the registration finds it; the rest of the app lives in
 * com.tipstopnetwork.app. Do not move or rename it without rebuilding the native
 * library, or the Zeptun TUN backend fails with UnsatisfiedLinkError on first use.
 */
@Keep
internal object ZeptunNative {
    init {
        System.loadLibrary("zeptun-jni")
    }

    external fun start(service: VpnService, fd: Int, config: String): Long
    external fun status(handle: Long): Int
    external fun stats(handle: Long): LongArray?
    external fun stop(handle: Long)
}
