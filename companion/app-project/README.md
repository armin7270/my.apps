# Nino Phone Companion — app project (v0.1 skeleton)

Single-module Gradle (Kotlin DSL) Android app. Package `ir.nino.phonecompanion`,
minSdk 26, target/compileSdk 35, JDK 17, **no third-party dependencies** — plain
Android framework only, so the skeleton stays small and auditable. Behaviour,
scope and the security model come from `../DESIGN.md` and are implemented
literally: banking/payment blocklist, secure-window refusal, on-device-only
log, STOP kill flag, approval-before-commit (the commit paths are internal
helpers in v0.1 — nothing external can trigger them yet).

## Layout

```
app-project/
  settings.gradle.kts / build.gradle.kts / gradle.properties
  app/
    build.gradle.kts
    src/main/
      AndroidManifest.xml
      java/ir/nino/phonecompanion/
        MainActivity.kt                  status screen: permission states,
                                         pairing code, activity log, STOP
        NinoAccessibilityService.kt      window-event logging + internal
                                         read/tap/swipe/type helpers
        NinoNotificationListener.kt      notification -> activity log
        CompanionForegroundService.kt    persistent notification + Stop
        CompanionLog.kt                  shared capped on-device log store
        ControlState.kt                  pairing code + control-disabled flag
        Blocklist.kt                     banking/payment package blocklist
      res/
        layout/activity_main.xml
        xml/accessibility_service_config.xml
        values/strings.xml               Persian UI (default)
        values-en/strings.xml            English strings
        values/themes.xml, drawable/ic_companion.xml
```

## Build assumptions (for the GitHub Actions workflow)

The workflow file lives **outside** this project at
`../workflow-for-armin/build-companion.yml` on purpose: Armin uploads it
himself (the GitHub connector cannot push `.github/workflows/` files).

In Armin's private repo `armin7270/my.apps` the project is expected at:

```
companion/app-project/        <- this directory
companion/build-companion.yml -> copied to .github/workflows/build-companion.yml
```

The workflow therefore runs Gradle with working-directory
`companion/app-project`. No Gradle wrapper is committed in v0.1; the
workflow provisions Gradle via `gradle/actions/setup-gradle`. To build
locally, run `gradle wrapper` once in this directory, then `./gradlew
assembleDebug`.

The debug APK is uploaded as a short-lived Actions artifact **and**
published to a GitHub Release tagged `companion-latest`, which is where
Armin downloads it to sideload on his Redmi Note 11 Pro+ 5G.

## Stubs / not yet built (v0.1)

- No network or command channel: the pairing code is generated, displayed
  and stored locally only; the accessibility helpers have no external
  caller yet (by design).
- FLAG_SECURE detection is best-effort (password-node scan); a
  screenshot-based check is planned — see `NinoAccessibilityService`.
- The blocklist is a starter list; verify/extend it against the banking
  apps actually installed on Armin's phone.
