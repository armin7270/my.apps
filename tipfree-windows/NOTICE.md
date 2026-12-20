# TipFree for Windows — notices

TipFree is the free app of **TipsTopNetwork**. Engines: Auto, Xray,
TIP Direct, TIP PoW, Tor+WebTunnel, Geph, Clean IP and GameDNS
(restored in 3.2.7 after the clean-version decision was cancelled).

## Upstream credit

The native desktop skeleton of this Windows rebuild follows the desktop
architecture of **UAC-SNI-Spoofer-Windows 1.1.4** by **Floxu1**
(https://github.com/Floxu1/UAC-SNI-Spoofer-Windows), licensed under the
**GNU General Public License v3.0** (see `LICENSE`). The audit that
guided the rebuild is kept with the project records. Feature design
for the restored engines (Xray auto alive-configs, operator profiles,
SNI scanner, Direct/Clean IP/GameDNS) follows
**UAC-SNI-Spoofer-Windows** (GPL-3.0) and **UAC-SNI-Spoofer-Android**
(AGPL-3.0) by **Floxu1**; the Patterniha free-config lists credited
by upstream are used as a public config source in Xray auto mode.

## Brand

The TipsTopNetwork double-peak logo (`assets/logo-peak.svg`,
`assets/icon.png`, `assets/icon.ico`) is the single official logo used
across all TipsTopNetwork projects.

## Third-party components

- PySide6 / Qt — LGPL-3.0 (dynamically linked via PyInstaller bundle).
- Vazirmatn / Rubik fonts bundled in `assets/fonts` — SIL Open Font License 1.1.
- sing-box (SagerNet, GPL-3.0) is the unified TUN/proxy output core,
  pinned at 1.13.14 with the release-archive SHA-256 enforced in
  `tools/stage-helpers.ps1`; its license ships in `bin/licenses`.
- TIP PoW's internal WARP outer core (`uac-direct.exe`) is built
  from this repository's `winfork/core/direct` (AGPL-3.0-only; licence
  and NOTICE in `bin/licenses`).
- TIP PoW uses Psiphon tunnel-core through this repository's
  `winfork/pow_helper` (`uac-psiphon.exe`, pinned revision checked at
  staging; licence copied from the pinned module when present, with
  the bundled server entries from the repo assets).
- Tor + WebTunnel uses the official Tor Expert Bundle 16.0.4
  (tor 0.4.9.18, lyrebird) from dist.torproject.org, BSD-3-Clause
  (licence in `bin/licenses`), with the repo's bundled WebTunnel
  bridges and geoip data.
- Xray (`xray.exe`) is the official Xray-core v26.11.9 Windows
  release (XTLS/Xray-core, MPL-2.0), pinned by SHA-256 in
  `tools/stage-helpers.ps1`; its licence ships in `bin/licenses`.
- Geph (`geph5-client.exe`) is built from the pinned
  geph-official/geph5 commit (geph5-client-v0.5.5), MPL-2.0
  (licence in `bin/licenses`).
- Every staged helper, source pin and SHA-256 is inventoried in
  `bin/HELPER-MANIFEST.txt` inside the bundle.
- The WFP Kill Switch guard (`native/tipfree-wfp-guard.c`, built as
  `bin/tipfree-wfp-guard.exe`) is adapted from UAC-SNI-Spoofer-Windows
  1.1.4 `tools/pow-guard.c` by Floxu1, GPL-3.0 (see `LICENSE`); it is
  generalized from PoW/Direct to all TipFree free engines.
