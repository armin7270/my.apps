# TipsTopNetwork — Brand design (FINAL, Phase 2; updated Phase 3)

## Final icon (confirmed 2026-12-03, Armin)
- **FINAL file: `design/icons/FINAL-icon.webp`** — blue peak ribbons with glowing
  network nodes on deep navy, rounded-square, **no letter T**.
- This is the final icon. It supersedes all earlier variants in `design/icons/`
  (shield+T, globe, violet peak, blue peak with T bar — all kept only as history).
- Note: the final icon is concept art. Before release it must be redrawn / exported
  as Android adaptive icon assets (foreground/background layers, 108dp).

## Final palette — this is the app theme palette
Applied in code as `TipsTopBrandColors` in
`app/src/main/java/com/tipstopnetwork/app/ui/theme/UacTheme.kt`, used by the
default (Classic) palette and the Material 3 dark color scheme
(primary = Blue, secondary = Cyan, tertiary = NodeAccent,
background/surface = navy family).

- Primary electric blue: **#2196F3**
- Gradient / cyan accent: **#22D3EE**
- Deep navy background: **#0A1633**
- Background middle / bottom (theme gradient): #0D1B3E / #081226
- Surface navy: **#101E42**
- Glowing node accent: **#67E8F9**
- Success / connected: **#34D399**
- Text on dark: **#F1F5F9** (secondary text: #9FB3C8)
- Glass surface fill: white at 10% alpha (#1AFFFFFF)

## Liquid Glass design language
The build on Armin's computer must follow this language (inspired by iOS
Liquid Glass — rounded, translucent, glossy, youthful):
- **Rounded everything:** primary controls are pills (50% corner radius) or
  full circles; no sharp-corner primary buttons.
- **Translucent gradient fills:** brand blue → cyan at ~80–90% alpha over the
  deep navy background, so surfaces feel like tinted glass, not flat blocks.
- **Light gradient borders:** 1–1.5dp borders with a linear gradient from
  white 55% alpha (top) through node-accent cyan 35% to white 10% (bottom).
- **Glass surfaces:** cards/panels on deep navy (#101E42) with white/10
  (#1AFFFFFF) translucent overlays and white/12–14% borders.
- **Cyan glow accents:** #67E8F9 node glow for active/connected highlights;
  success state uses #34D399.
- **Soft shadows:** elevated glass controls cast a soft shadow
  (12–18dp elevation in Compose) rather than hard outlines.
- **White content:** text and icons on glass are white / #F1F5F9.
- Reference implementation: `TipsTopGlassButton` in
  `app/src/main/java/com/tipstopnetwork/app/ui/theme/GlassButton.kt`, and the
  inline glass treatment on the home connect disc in
  `app/src/main/java/com/tipstopnetwork/app/ui/HomeComponents.kt`
  (`ConnectButton`). No backdrop-blur dependencies are used.

## Light theme (Phase 3)
The app now has a persisted **ThemeMode** (Dark / Light / System) in
`AppThemeStore` (SharedPreferences `uac_app_theme`, key `theme_mode`, default
Dark), independent of the Classic/Neon/Solaris style. Light mode re-skins
only the default Classic style via `LightPalette` in `UacTheme.kt` and a
Material `lightColorScheme`; Neon/Solaris stay dark in every mode.

Light palette values:
- Background gradient: **#FFFFFF** top → **#EEF4FB** middle → **#E2EBF7** bottom
- Surface: **#FFFFFF** (alternate surface #F4F8FD), settings surface white 95%
- Primary blue: **#2196F3**, cyan accent: **#22D3EE**, node accent #67E8F9
- Success / connected: **#10B981**
- Text primary: **#0A1633** (deep navy), text secondary: **#4A6076**
- Card border: navy 12% alpha, divider: navy 8% alpha
- Glass on light: white 60% translucent fill (#99FFFFFF), blue→cyan gradient
  border, white connect-button center with #E2EBF7 edge

## Toggles (Phase 3)
- **Theme toggle location:** side drawer header (`DrawerHeader` in
  `AppDrawer.kt`), a Liquid Glass circle with a sun/moon icon (moon shown in
  light mode, sun in dark mode). One tap switches Light <-> Dark immediately
  and persists via `AppThemeStore.setMode`. (If the mode was System, the
  toggle jumps to the explicit opposite of the currently effective mode.)
- **Language toggle location:** same drawer header row, a Liquid Glass circle
  labeled **EN** / **FA** (the language you switch to). It calls the existing
  `LanguageStore` flow through the drawer's `onLanguageSelected` callback —
  the same store behind the drawer's bottom language row and the new
  Settings language picker. Switching applies immediately by recomposition
  (Persian <-> English, RTL <-> LTR via `LocalHomePersian`); no restart.
- Settings also gained matching entries in the **Appearance** group:
  Theme mode (Dark / Light / System) and Language (فارسی / English), using
  the same persisted keys.

## History (superseded)
- Icon concepts 1 (shield+T) and 2 (network globe) and palette options A/B/C
  from the first design round were not selected.
- The violet peak (concept 3) was recolored to blue, briefly carried a T bar,
  and the T was then removed entirely at Armin's request — the result is the
  FINAL icon above.
- The final palette keeps the brand distinct from Hiddify (green) and from
  upstream UAC (purple).
