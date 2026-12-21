# JNI name contracts — R8 must never rename these.
# Device log 3.0.6+7: Direct scan passed, then start failed with
# NoSuchMethodError TipsVpnService.protectSocket(I)Z because release
# obfuscation renamed the method libdirect_jni.so looks up by name
# (core/direct/android/jni.cpp GetMethodID "protectSocket" "(I)Z").

# Callback looked up by exact name/signature from native code.
-keep class ir.tipstopnetwork.app.TipsVpnService {
    public boolean protectSocket(int);
}
-keepclassmembers class ir.tipstopnetwork.app.TipsVpnService {
    public boolean protectSocket(int);
}

# Direct JNI bridge: natives resolved as
# Java_com_tipstopnetwork_app_engine_direct_DirectNative_*.
-keep class com.tipstopnetwork.app.engine.direct.DirectNative {
    *;
}

# hev-socks5-tunnel registers natives from JNI_OnLoad against this
# exact class and method names.
-keep class com.uacspoofer.mobile.engine.tor.HevSocks5Tunnel {
    *;
}

# Any present/future native method keeps its declaring class name.
-keepclasseswithmembernames class * {
    native <methods>;
}

# Android-instantiated components keep their names.
-keep public class * extends android.app.Service
-keep public class * extends android.net.VpnService
-keep public class * extends android.app.Activity

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Psiphon tunnel core (TIP PoW): JNI/gomobile entry points by name.
-keep class ca.psiphon.** { *; }
# Referenced by name from the patched libv2ray go.Seq constant pool
# (scripts/patch_v2ray_seq.py); R8 must never rename it.
-keep class ir.tipstopnetwork.app.GoJniLoader { *; }
-keep class ir.tipstopnetwork.app.PowPsiphonService { *; }
-keep class go.** { *; }
-keep class psi.** { *; }
-dontwarn go.**
-dontwarn psi.**

# Tor engine: no JNI (child process), kept so CI can verify the real
# class definition in the release dex.
-keep class ir.tipstopnetwork.app.TorEngine { *; }

# Geph engine + crash/lifecycle helpers: kept so CI can verify the real
# class definitions in the release dex (same pattern as TorEngine).
-keep class ir.tipstopnetwork.app.GephEngine { *; }
-keep class ir.tipstopnetwork.app.CrashLog { *; }
-keep class ir.tipstopnetwork.app.SplitKill { *; }
-keep class ir.tipstopnetwork.app.CleanIpEngine { *; }
-keep class ir.tipstopnetwork.app.GameDnsEngine { *; }
-keep class ir.tipstopnetwork.app.XrayEngine { *; }
-keep class ir.tipstopnetwork.app.SniScanner { *; }
-keep class ir.tipstopnetwork.app.EngineSettings { *; }
-keep class ir.tipstopnetwork.app.DirectEngine { *; }
-keep class libv2ray.** { *; }

# 3.0.25 extras: system-instantiated components + CI dex checks.
-keep class ir.tipstopnetwork.app.TipFreeTileService { *; }
-keep class ir.tipstopnetwork.app.TipFreeWidgetProvider { *; }
-keep class ir.tipstopnetwork.app.BootConnectReceiver { *; }
-keep class ir.tipstopnetwork.app.QrScanActivity { *; }
-keep class ir.tipstopnetwork.app.LanShare { *; }
-keep class ir.tipstopnetwork.app.GpsSpoof { *; }
-keep class ir.tipstopnetwork.app.ExtrasStore { *; }
-keep class ir.tipstopnetwork.app.TrafficLedger { *; }
-keep class ir.tipstopnetwork.app.TrackerBlocklist { *; }
