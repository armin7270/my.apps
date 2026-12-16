# jniLibs — native libraries (packaged by CI, never vendored by hand)

This directory is intentionally empty in source control. CI builds /
fetches the libraries below and drops them in per-ABI before the
Android build; without them the app still builds, but Direct start
fails honestly with `START_FAILED` and TUN forwarding with
`TUN_FAILED`, each carrying the real `UnsatisfiedLinkError`.

Expected layout:

```
jniLibs/
  arm64-v8a/
    libDirect.so             TIP Direct core (Rust cdylib, AGPL-3.0-only)
    libdirect_jni.so         JNI bridge from core/direct/android/jni.cpp
    libhev-socks5-tunnel.so  hev-socks5-tunnel (MIT, heiher)
  armeabi-v7a/  (same three)
  x86_64/       (same three)
```

CI packaging steps:

1. Build `libDirect.so` from the current repo's `core/direct`
   (Rust cdylib) per ABI — the existing `core/build-android.sh
   -Abi <abi> -Core Direct` flow — and copy it here.
2. Build `libdirect_jni.so` from `core/direct/android/jni.cpp` with
   the NDK/CMake, linking the `libDirect.so` from step 1 (same shape
   as the current app's `app/src/main/cpp/CMakeLists.txt`, including
   16 KB page-size link options).
3. Build or fetch `libhev-socks5-tunnel.so` from
   https://github.com/heiher/hev-socks5-tunnel per ABI. It registers
   natives against `com.uacspoofer.mobile.engine.tor.HevSocks5Tunnel`
   from JNI_OnLoad — that class name must not change.
4. Ship the licence texts with the APK (AGPL-3.0 for Direct +
   `core/direct/NOTICE.md` attribution for Floxu1; MIT text for
   hev-socks5-tunnel) — see `NOTICE.md` at the redesign root.
5. Verify each `.so` is present for every ABI in `abiFilters`
   before a release build; a missing one must fail the release,
   not silently ship an APK whose Direct/TUN always errors.

Do not commit the `.so` files themselves through the text-only sync
channel, and never copy them from a device or an old APK.
