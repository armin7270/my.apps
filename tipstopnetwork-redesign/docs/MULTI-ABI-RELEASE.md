# Android multi-ABI release (Armin, 2026-12-17)

From 3.0.8 on, every Android release build produces three signed
release APKs (same fixed TipsTopNetwork key, v1+v2+v3):

| Variant | File | For |
|---|---|---|
| Universal | `TipsTopNetwork-Android-universal.apk` | every phone; **this is the one Google Drive in-app update serves** |
| 64-bit | `TipsTopNetwork-Android-arm64-v8a.apk` | modern 64-bit phones (smaller) |
| 32-bit | `TipsTopNetwork-Android-armeabi-v7a.apk` | older 32-bit phones (smaller) |

CI: `.github/workflows/flutter-ci.yml` (repo root copy) builds universal
with `flutter build apk --release`, then 64/32-bit with
`--split-per-abi --target-platform android-arm64,android-arm`, renames
to the clear names above, verifies each APK (apksigner, zipalign,
package `ir.tipstopnetwork.app`, non-debuggable, per-ABI native libs,
JNI names kept after R8) and uploads all three as the
`tipstopnetwork-redesign-android` artifact.

Publish (only after Armin approves the UI preview): upload all three
to the `redesign-test-2026-12-16` test release, replace the Drive file
with the **universal** APK only, update the Drive manifest, and report
all three full copyable links:

```
https://github.com/armin7270/my.apps/releases/download/redesign-test-2026-12-16/TipsTopNetwork-Android-universal.apk
https://github.com/armin7270/my.apps/releases/download/redesign-test-2026-12-16/TipsTopNetwork-Android-arm64-v8a.apk
https://github.com/armin7270/my.apps/releases/download/redesign-test-2026-12-16/TipsTopNetwork-Android-armeabi-v7a.apk
```

Note: `--split-per-abi` APKs carry higher versionCodes than the
universal one, so a phone that installed a split APK cannot later
take the universal in-app update as an upgrade; it should keep taking
the same split variant (or uninstall once and install universal).
