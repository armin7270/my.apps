// UAC Direct Core
// Copyright (c) 2026 Floxu1 (behroozuac) - UAC-authored contributions only.
// SPDX-License-Identifier: AGPL-3.0-only
// Additional terms: core/direct/NOTICE.md in the original repository
// (AGPL-3.0 sections 7(b), 7(c)); see NOTICE.md in this repository.
// Third-party rights and attributions are preserved.
//
// Modified version (2026-12-16, TipsTopNetwork redesign): same FQCN and
// JNI surface as the original
// com.tipstopnetwork.app.engine.direct.DirectNative, adapted so a missing
// native library is reported honestly (loadError) instead of crashing
// cleanup paths. This is not an unmodified original release.

package com.tipstopnetwork.app.engine.direct

import android.net.VpnService
import android.util.Log

/**
 * JNI bridge to the TIP Direct (MASQUE/WARP) native core.
 *
 * The FQCN is load-bearing: libdirect_jni.so (built from
 * core/direct/android/jni.cpp) resolves its natives by the name
 * Java_com_tipstopnetwork_app_engine_direct_DirectNative_*, so this class
 * must never move or rename without rebuilding that library.
 *
 * Load order matters: libDirect.so (Rust cdylib) first, then
 * libdirect_jni.so which links against it. Both live in
 * android/app/src/main/jniLibs/<abi>/ and are packaged by CI — they are
 * NOT vendored in this source tree. When they are absent, [loadError]
 * carries the real UnsatisfiedLinkError and every entry point fails
 * honestly instead of faking a tunnel.
 */
internal object DirectNative {
    val loadError: Throwable? = runCatching {
        System.loadLibrary("Direct")
        System.loadLibrary("direct_jni")
    }.exceptionOrNull()

    val isLoaded: Boolean get() = loadError == null

    private var idle = false

    @Synchronized
    fun attach(service: VpnService) {
        check(loadError == null) {
            "TIP Direct native core failed to load: ${loadError?.message}"
        }
        // JNI self-check: resolves every native symbol class-side before
        // attach, so a package/symbol mismatch fails loudly here, not
        // mid-connect. nativeAttach also looks up protectSocket(I)Z on
        // the service — TipsVpnService must keep that exact method.
        try {
            val running = nativeIsRunning()
            val ready = nativeIsReady()
            nativeLastError(); nativeLastLog()
            Log.i("DirectNative", "JNI self-check ok running=$running ready=$ready")
        } catch (e: UnsatisfiedLinkError) {
            throw IllegalStateException("TIP Direct JNI symbols unresolved: ${e.message}", e)
        }
        nativeAttach(service)
        nativeSetIdle(false)
        idle = false
    }

    @Synchronized
    fun setIdle(value: Boolean) {
        if (!isLoaded) return
        if (idle != value) {
            nativeSetIdle(value)
            idle = value
        }
    }

    @JvmStatic external fun nativeGateStack(fd: Int, address: Int, mtu: Int, port: Int): Int
    @JvmStatic private external fun nativeSetIdle(idle: Boolean)

    // Cleanup/query entry points are load-guarded: stop() must stay a
    // safe no-op when the .so files were never packaged.
    fun detach() { if (isLoaded) nativeDetach() }
    fun startProxy(config: String): Int {
        check(loadError == null) {
            "TIP Direct native core failed to load: ${loadError?.message}"
        }
        return nativeStart(config)
    }
    fun stop(): Int = if (isLoaded) nativeStop() else 0
    fun isRunning(): Boolean = isLoaded && nativeIsRunning()
    fun isReady(): Boolean = isLoaded && nativeIsReady()
    fun lastError(): String = if (isLoaded) nativeLastError() else ""
    fun lastLog(): String = if (isLoaded) nativeLastLog() else ""

    @JvmStatic private external fun nativeAttach(service: VpnService)
    @JvmStatic private external fun nativeDetach()
    @JvmStatic private external fun nativeStart(config: String): Int
    @JvmStatic private external fun nativeStop(): Int
    @JvmStatic private external fun nativeIsRunning(): Boolean
    @JvmStatic private external fun nativeIsReady(): Boolean
    @JvmStatic private external fun nativeLastError(): String
    @JvmStatic private external fun nativeLastLog(): String
}
