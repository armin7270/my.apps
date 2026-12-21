package ir.tipstopnetwork.app

import android.app.Application
import android.os.Build
import java.io.File

/**
 * Chooses the gomobile native runtime for the current process.
 *
 * Xray (libv2ray) and Psiphon are both gomobile AARs. Each ships a
 * Java `go.*` bridge and a native library whose JNI_OnLoad registers
 * only its own bound package: libv2ray registers `libv2ray.*`, the
 * Psiphon library registers `psi.*`. They cannot share one
 * libgojni.so. The Psiphon copy is therefore packaged as
 * libgopsi.so (scripts/isolate_psiphon_aar.py), libv2ray's go.Seq
 * is patched to call this loader instead of the hardcoded
 * loadLibrary("gojni") (scripts/patch_v2ray_seq.py), and the
 * dedicated ":uacpow" Psiphon process loads libgopsi.so while
 * every other process loads Xray's libgojni.so.
 *
 * Device 2026-12-21 (3.0.29): the Psiphon native library had been
 * stripped instead of renamed, so psi.Psi was defined in dex but
 * its native registration never happened; the first strategy died
 * initializing the class and the second reported
 * NoClassDefFoundError: psi.Psi, so TIP PoW never connected.
 */
object GoJniLoader {
    const val XRAY_LIBRARY = "gojni"
    const val POW_LIBRARY = "gopsi"
    const val POW_PROCESS_SUFFIX = ":uacpow"

    @Volatile
    private var forcedLibrary: String? = null

    /** Called by PowPsiphonService before Psiphon classes load. */
    @JvmStatic
    fun forcePowLibrary() {
        forcedLibrary = POW_LIBRARY
    }

    @JvmStatic
    fun load() {
        System.loadLibrary(
            forcedLibrary ?: if (isPowProcess()) POW_LIBRARY else XRAY_LIBRARY,
        )
    }

    @JvmStatic
    fun isPowProcess(): Boolean = isPowProcessName(processName())

    @JvmStatic
    fun isPowProcessName(name: String): Boolean =
        name.endsWith(POW_PROCESS_SUFFIX)

    private fun processName(): String {
        if (Build.VERSION.SDK_INT >= 28) {
            runCatching { return Application.getProcessName() }
        }
        return runCatching {
            File("/proc/self/cmdline").readText()
                .trim { it <= ' ' || it == '\u0000' }
        }.getOrDefault("").trim { it <= ' ' || it == '\u0000' }
    }
}
