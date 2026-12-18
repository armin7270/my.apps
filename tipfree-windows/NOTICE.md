# TipFree for Windows — notices

TipFree is the free app of **TipsTopNetwork**. It ships only our own
free engines: Auto, TIP Direct, TIP PoW, Tor+WebTunnel, Geph, Clean IP
and GameDNS. There is no Xray, no TIP SNI / Pattern SNI spoofing, no
user config, no subscription and no paid/panel engine in TipFree.

## Upstream credit

The native desktop skeleton of this Windows rebuild follows the desktop
architecture of **UAC-SNI-Spoofer-Windows 1.1.4** by **Floxu1**
(https://github.com/Floxu1/UAC-SNI-Spoofer-Windows), licensed under the
**GNU General Public License v3.0** (see `LICENSE`). The audit that
guided the rebuild is kept with the project records. No Xray/Pattern
engine code from upstream is included in TipFree; the Patterniha
SNI-spoofing method credited by upstream is not part of this app.

## Brand

The TipsTopNetwork double-peak logo (`assets/logo-peak.svg`,
`assets/icon.png`, `assets/icon.ico`) is the single official logo used
across all TipsTopNetwork projects.

## Third-party components

- PySide6 / Qt — LGPL-3.0 (dynamically linked via PyInstaller bundle).
- Vazirmatn / Rubik fonts, when bundled — SIL Open Font License 1.1.
- sing-box (SagerNet, GPL-3.0) is the unified TUN/proxy output core,
  pinned at 1.13.14; its license ships beside the binary before any
  release that contains it. CI downloads the pinned upstream release
  only to validate generated configs and run output integration tests.
- Tor, Geph and Psiphon cores are wired in later branches; their
  licenses will be listed here and shipped beside the binaries before
  any release that contains them.
- The WFP Kill Switch guard (`native/tipfree-wfp-guard.c`, built as
  `bin/tipfree-wfp-guard.exe`) is adapted from UAC-SNI-Spoofer-Windows
  1.1.4 `tools/pow-guard.c` by Floxu1, GPL-3.0 (see `LICENSE`); it is
  generalized from PoW/Direct to all TipFree free engines.
