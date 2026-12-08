# TipsTopNetwork — Changelog

Release notes for the TipsTopNetwork Android app. The in-app Changelog tab
loads the live GitHub Releases of `armin7270/my.apps` when it can, and falls
back to this file (bundled with the app) when the release feed is unreachable.

## 2026-12-08 — Floating navigation, engine chips, Activity redesign

- New floating glass bottom bar: Connect / Activity / Settings / Changelog.
- Engine chip row on the Connect screen with a one-line description per
  engine; chips switch the real engine (refused while connected).
- Activity page redesigned: stat cards (engine/state, errors, warnings,
  lines shown), Core / Problems / All filter tabs, log text search, and a
  confirmation toast after copying the log.
- New Changelog tab reading this project's own GitHub Releases, with this
  file as the offline fallback.

## 2026-12-08 — Aurora home dashboard (P0)

- "My Location" card on the home screen: live map of the exit city, country
  flag chip, coordinates, exit IP with copy — shown only after real traffic
  through the tunnel is verified.
- Latency card with live in-tunnel ping (MIN / AVG / JITTER + history),
  session timer and gateway cards.
- Five-step connecting checklist for the generic/Xray routes (identity →
  endpoint → tunnel verification → proxy → device VPN).
- Aurora (Liquid Glass × Material 3) is now the only theme, Dark and Light.

## 2026-12-04 — Seven engines

- Engines: Xray, Tor + WebTunnel, TIP PoW, TIP Direct, Foxy (Mozilla
  Firefox VPN), WireGuard (own configs, Proton, Windscribe) and Geph.
- GameDNS and the Clean IP scanner added.
- Engine fixes: legacy JNI bridges for the new engines, guards and toasts.

## 2026-12-03 — TipsTopNetwork begins

- Rebrand of UAC SNI Spoofer Android (by Floxu1, AGPL-3.0) to
  TipsTopNetwork: new name, blue peak icon, Persian/English interface,
  Cloudflare/GitHub Actions cloud builds publishing the APK to Releases.
