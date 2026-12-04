# TipsTopNetwork — Project Status

Fork of UAC SNI Spoofer Android v2.1.4 (Floxu1, AGPLv3). All phases below were
done without a build toolchain (no JDK/SDK on the preparation machine) — code
was verified by reading it back, **not** by compiling. First compile happens
on Armin's PC (see BUILD-ON-PC.md).

## Phases done

- **Phase 1 — Rebrand:** name TipsTopNetwork, `applicationId`/`namespace`
  `com.tipstopnetwork.app`, version 1.0.0 (code 1), package refactor across
  337 text files including JNI symbols, APK names `TipsTopNetwork-<ver>-<abi>.apk`,
  support links → `t.me/TipsTopNetwork` / `t.me/TipsTopNetworkGroup`.
  LICENSE / THIRD_PARTY_NOTICES.md byte-identical to upstream (md5-verified).
- **Phase 2 — Icon + brand theme:** final icon = blue "peak ribbons" with
  glowing nodes on deep navy, no letter (`design/icons/FINAL-icon.webp`);
  blue palette in `ui/theme/UacTheme.kt` (`TipsTopBrandColors`), Liquid Glass
  connect button, `TipsTopGlassButton` composable.
- **Phase 3 — Light theme + toggles:** `ThemeMode` (Dark/Light/System) in
  `AppThemeStore`, light palette, glass theme (sun/moon) and FA/EN language
  toggle circles in the drawer header + Settings rows, instant apply with
  RTL/LTR + Vazirmatn switching.
- **Final preparation (this pass):**
  1. Launcher icons regenerated from the final icon into all existing
     mipmap densities (mdpi–xxxhdpi, normal + round), root `icon.png` updated.
  2. Home glass redesign: `UacColors.GlassFill` token; FeatureCard,
     TrafficStatCard, TrafficPeriodPanel and the engine selector rail now use
     palette-driven translucent glass fills, 24–28dp corners and light
     gradient borders (Neon/Solaris token paths untouched).
  3. Subscription summary card (original implementation) at the top of the
     Configs screen: selected profile name, protocol, live status, profile
     count. Name + status only — the model has no expiry/traffic fields.
  4. Updater: check disabled (`UPDATE_CHECK_ENABLED = false`), placeholder
     repo `TipsTopNetwork/TipsTopNetwork`; upstream repo kept only as
     attribution links (Support screen / GitHub project card).
  5. Status bar style now follows the effective palette (`MainActivity.applySystemBarStyle`).
  6. `theme_mode` added to SettingsBackup export/import following the existing pattern.
  7. README.md rewritten for TipsTopNetwork (FA first, then EN) with AGPLv3
     attribution to Floxu1; note prepended to README.en.md.
  8. BUILD-ON-PC.md (Persian build handover) + this file.
  9. Final sweep: `uacspoofer` = 0 matches in the tree. Remaining "UAC SNI"
     strings are only: log-tag constants (`TAG = "UAC-SNI"`, 5 files —
     internal), User-Agents rebranded to `TipsTopNetwork/…`, the Support
     screen upstream-attribution label, and upstream APK names used as test
     fixtures in `AppUpdateManagerTest`. Engine names "UAC PoW" / "UAC Direct"
     intentionally kept.

## Remaining build-phase checklist (on Armin's PC)

- [ ] Install JDK 17, Android Studio, SDK 35, NDK 26.3.11579264, Rust (BUILD-ON-PC.md steps 1–3)
- [ ] First `./gradlew :app:assembleDebug` and fix any compile issues from the no-toolchain edits
- [ ] Create keystore + `signing.properties` for release builds
- [ ] Rebuild `libhev-socks5-tunnel.so` and `libzeptun-jni.so` (still embed the
      old package path in JNI names) via `scripts/vendor-hev-socks5-tunnel.ps1`
      and `core/zeptun/README.md` — Tor/PoW relay and Zeptun fail at runtime until then
- [ ] Verify status-bar icon contrast in light mode on a real device
- [ ] Create the `TipsTopNetwork/TipsTopNetwork` GitHub repo, then set
      `UPDATE_CHECK_ENABLED = true` in AppUpdateManager
- [ ] Roadmap: subscription expiry + traffic quota — add `subscription-userinfo`
      parsing/storage to `ProxyProfile`, then extend the summary card with
      remaining-days and a usage progress bar
- [ ] Confirm ownership of the Telegram handles `t.me/TipsTopNetwork` and
      `t.me/TipsTopNetworkGroup` used in the support links
