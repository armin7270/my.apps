# Nino Phone Companion — app project (v0.2)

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
                                         read/tap/swipe/type helpers,
                                         approval Send/Discard actions
        NinoNotificationListener.kt      notification -> activity log
        CompanionForegroundService.kt    persistent notification + Stop,
                                         hosts the Telegram relay
        CompanionLog.kt                  shared capped on-device log store
        ControlState.kt                  pairing code + control-disabled flag
                                         + relay settings (token, chat id)
        Blocklist.kt                     banking/payment package blocklist
        WhatsAppFlow.kt                  (v0.2) the WhatsApp test flow
        NodeSearch.kt                    (v0.2) accessibility tree helpers
        ApprovalNotifier.kt              (v0.2) Send/Discard approval
                                         notification
        CommandActionReceiver.kt         (v0.2) approval action receiver
        RelayClient.kt                   (v0.2) dormant Telegram relay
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

## What v0.2 adds

**WhatsApp test flow (the decisive test).** MainActivity has a test panel:
contact name + message text + "Run WhatsApp test". The flow
(`WhatsAppFlow`, running inside the accessibility service) launches
WhatsApp, opens Search, types the contact name, opens the matching
conversation and types the message — then **stops**. It never taps Send.
Instead it posts a high-priority approval notification titled with the
contact name and showing the exact message, with **Send** and **Discard**
actions:

- **Send** clicks WhatsApp's Send button in the open chat. This is the
  only send path in the app, and it re-runs the full guard chain first.
- **Discard** clears the typed text and presses Back.

Every step is guarded in order — STOP flag, banking/payment blocklist,
secure-window (password-field) check — and every step and refusal is in
the on-device log.

**Telegram relay (dormant until configured).** Save a bot token and chat
id in MainActivity and the foreground service starts polling the Telegram
Bot API. A command is a message **from that chat id only** in the format:

```
<pairing code> WA <contact>|<message>
```

for example `187898 WA Ali|سلام، رسیدی؟`. A valid command runs the same
WhatsApp flow and reports back to the chat (`typing…`, `ready — waiting
for your approval on the phone`, then the final result after the
on-phone approval or discard). Wrong chat, wrong code or malformed text
is ignored and logged once. With no token/chat id saved, the relay does
nothing and the app has no network activity.

## Stubs / not yet built

- The WhatsApp flow is **not yet verified on a real phone**; node matching
  (Search control, conversation rows, Send button) is best-effort and may
  need adjusting for the installed WhatsApp version.
- No Telegram-side flow yet (the relay only drives WhatsApp), no
  read-back of conversations, no MediaProjection screenshots.
- FLAG_SECURE detection is best-effort (password-node scan); a
  screenshot-based check is planned — see `NinoAccessibilityService`.
- The blocklist is a starter list; verify/extend it against the banking
  apps actually installed on Armin's phone.
