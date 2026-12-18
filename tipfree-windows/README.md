# TipFree — Windows (native desktop rebuild)

TipFree for Windows, rebuilt as a real Windows desktop app instead of a
Flutter shell shared with Android. PySide6/Qt window with sidebar,
following the UAC-SNI-Spoofer-Windows 1.1.4 desktop architecture
(Floxu1, GPL-3.0 — see `NOTICE.md`), with TipsTopNetwork brand tokens
and only TipFree's own free engines: **Auto, TIP Direct, TIP PoW,
Tor+WebTunnel, Geph, Clean IP, GameDNS**. No Xray, no SNI spoofing, no
configs, no subscriptions, no paid/panel engines.

## Identity (branch 1)

- Version **3.1.0**, code **23** — Windows-only, independent from
  Android (3.0.21+22) and from the manifest top level. The updater
  reads only the Drive manifest `windows` section.
- Data in `%APPDATA%\TipFree` (`settings.json`, log, backups);
  `TIPFREE_DATA_DIR` overrides for tests/portable runs.
- Same Inno Setup AppId as the previous Windows app: in-place upgrade.
- Android (`tipstopnetwork-redesign/android`, shared Flutter lib) and
  sibling projects are untouched by this folder.

## Skeleton (branch 2)

Sidebar (official peak logo, engine switch, 5 pages, light/dark,
FA/EN, data folder) and connect / app-routing / activity-log /
settings / support-update pages with every tile from the approved
preview. Wired to real logic now: settings persistence, routing rules
(all/bypass/only, direct domain/IP validation), theme/language,
session summary + file log, settings backup/restore, Windows-only
update check/download with size+SHA-256 verification, diagnostics,
quick-start wizard, tray + close behavior, start-with-Windows.

## Lifecycle (branch 3)

Native Windows lifecycle on a unified owner record
(`%APPDATA%\TipFree\output-owner.json`: pid + create-time + token,
proxy snapshot/applied values, helpers, TUN, gateway): single instance
(named mutex + local-socket handoff that raises the existing window),
pre-UI recovery that restores only state the record proves is ours
(live owner untouched, pid-reuse/exe mismatch left alone, a proxy the
user changed after us wins), transactional WinINET system proxy with
snapshot-before-mutation and verify/rollback, detached proxy watchdog
for hard kills, kill-on-close Job Object helpers (suspended until
assigned), close dialog while connected, close-to-tray, tray
show/disconnect/quit, and ordered shutdown with per-step time caps and
a shutdown log. A crash therefore leaves no proxy or TUN helper behind:
the job kills helpers, the watchdog restores the proxy, and the next
start recovers anything left.

## Unified output (branch 4)

One sing-box (pinned 1.13.14) process serves TUN (whole device,
auto/strict route, DNS hijack into the tunnel, MTU 1200-1500 and
mixed/gvisor/system stack with the 1400/1280 repair ladder), Windows
system proxy (WinINET pointed at the local mixed inbound, snapshot
restore + watchdog) and local SOCKS/HTTP. Split tunneling is real
`process_name` rules (all/bypass/only), Iran-direct is `.ir` suffix
plus packaged geoip/geosite rule-sets when present (never fake data),
direct domain/IP/CIDR rules, DNS inside the tunnel with local
resolution for direct/Iran names, and IPv6/WebRTC(STUN)/QUIC leak
filters. Phone gateway is an explicit LAN proxy inbound scoped to the
home network; the automatic ARP gateway needs Npcap + administrator +
real-LAN verification and is explicitly not faked. The output manager
writes the owner record before mutating anything, runs sing-box in the
kill-on-close job, verifies the generated config with the real
`sing-box check`, and fails honestly when the helper is not packaged
yet (packaging is branch 6/7).

## Kill Switch (branch 5)

Real WFP egress guard for every free engine: a separate helper
(`native/tipfree-wfp-guard.c`, adapted from UAC 1.1.4 `pow-guard.c`,
Floxu1, GPL-3.0; built by `tools/build-wfp-guard.ps1` into
`bin/tipfree-wfp-guard.exe`) owns a dynamic WFP session at
ALE_AUTH_CONNECT v4+v6. Only loopback, DHCP (svchost), the listed
engine/output helpers and — after the TUN is up — the TUN interface
may egress; everything else is hard-blocked, so an engine/output death
seals the machine instead of leaking. Clean quit (stdin EOF) and app
crash (kill-on-close job) both end the dynamic session, deleting every
filter and restoring the internet. The guard state lives in the unified
owner record; pre-UI recovery stops only a proven-identity stale guard.
Missing helper/admin/WFP errors are shown honestly — the UI claims
"active" only after the helper confirms the policy. It arms in TUN
mode; in proxy/local mode the tile says so instead of faking cover.
CI builds the guard with MSVC and validates the policy in an aborted
WFP transaction (`--check`); it deliberately does not install a live
block on the shared runner. Live leak proof needs Armin's PC.

Not wired yet (honest, never faked): engine coordinators and real
connection (branch 6), installer/update worker polish (branch 7).
Pressing Connect walks the live steps and reports the missing wiring;
"Connected" requires proven in-tunnel traffic and exit.

The healthy native cores of the current Windows build
(`tipstopnetwork-redesign/windows/runner/*_engine.cpp`, TUN helper)
are preserved in place and will be driven through
`tipfree_windows/adapter.py` in branch 6.

## Develop / test

```powershell
pip install -r requirements-dev.txt
python -m pytest tests -q
python tools\render_qa.py qa
python main.py
```

## Build

```powershell
.\build.ps1   # PyInstaller bundle + Inno Setup -> installer\Output\TipFree-3.1.0-Setup.exe
```

CI: `.github/workflows/tipfree-windows-desktop-ci.yml` (Windows only;
tests, offscreen render QA, PyInstaller + Inno Setup, artifact upload;
no release publishing and no manifest/Drive changes).
