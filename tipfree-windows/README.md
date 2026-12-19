# TipFree — Windows (native desktop rebuild)

TipFree for Windows, rebuilt as a real Windows desktop app instead of a
Flutter shell shared with Android. PySide6/Qt window with sidebar,
following the UAC-SNI-Spoofer-Windows 1.1.4 desktop architecture
(Floxu1, GPL-3.0 — see `NOTICE.md`), with TipsTopNetwork brand tokens
and only TipFree's own free engines: **Auto, TIP Direct, TIP PoW,
Tor+WebTunnel, Geph, Clean IP, GameDNS**. No Xray, no SNI spoofing, no
configs, no subscriptions, no paid/panel engines.

## Identity (branch 1)

- Version **3.2.0**, code **25** — Windows-only, independent from
  Android (3.0.21+22) and from the manifest top level. The updater
  reads only the Drive manifest `windows` section.
- Data in `%APPDATA%\TipFree` (`settings.json`, log, backups);
  `TIPFREE_DATA_DIR` overrides for tests/portable runs.
- Same Inno Setup AppId as the previous Windows app: in-place upgrade.
- Android (`tipstopnetwork-redesign/android`, shared Flutter lib) and
  sibling projects are untouched by this folder.

## Premium theme (3.2.0)

Armin-approved light/minimal premium design (2026-12-19 preview):
light is the default hero (a saved user theme still wins), frosted
cards over a fixed gradient/glow backdrop (Qt has no backdrop-filter;
Windows 11 Mica enriches the frame), signature QPainter connect disc
with ring/arc/pulse/orbit/dotted wave, real ping sparkline, premium
pill toggles and segmented controls, bundled Vazirmatn/Rubik fonts
and tintable SVG line icons. Dark and EN are first-class twins; every
tile, engine and 3.1.1 behaviour (incl. the admin/UAC elevation
dialog) is preserved.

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
`sing-box check`, and fails honestly when the helper is missing.
sing-box is packaged by branch 6 staging (below).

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

## Engine coordinators (branch 6)

Every free engine has its own coordinator, status and store
(`%APPDATA%\TipFree\engines\<key>.json`), separate from the shared
connection settings: Auto, TIP Direct, TIP PoW, Tor+WebTunnel, Geph,
Clean IP and GameDNS. The adapter contract is real
(`tipfree_windows/adapter.py` -> `coordinators.EngineCoordinator`):
visible clean scan first, then engine start, real in-tunnel traffic,
exit IP/country proof and country-lock judgement (unknown/T1/wrong
country rejected, Tor retries with NEWNYM), and only then the unified
output and "Connected". Auto races the engines (Direct/PoW/Clean IP
sequential inside the shared WARP outer core, the rest parallel;
GameDNS excluded), picks the lowest proven ping inside its race
window, stops every loser completely and remembers the healthy route
per network fingerprint + lock, re-proving it next time. Switching
engines or disconnecting collects the previous engine, output and
Kill Switch in order; an engine/output death seals the Kill Switch
blocking instead of leaking. GameDNS is DNS-only: it races real UDP
resolvers, requires TUN mode, never changes the exit IP and rejects
any country lock honestly. A missing helper fails that engine
honestly and never breaks the others.

Helpers are staged into `bin/` by `tools/stage-helpers.ps1` with
pinned, verified sources and shipped in the bundle as `_internal/bin`
(licences in `bin/licenses`, inventory in `bin/HELPER-MANIFEST.txt`):
sing-box 1.13.14 (release zip SHA-256 enforced), Tor Expert Bundle
16.0.4 / tor 0.4.9.18 from dist.torproject.org (archive SHA-256
pinned in the staging script and enforced), geph5-client from the pinned
geph-official/geph5 commit, `uac-direct.exe` from this repo's
`winfork/core/direct` (Cargo --locked, contract checked),
`uac-psiphon.exe` from `winfork/pow_helper` (Psiphon revision pin
checked) plus the repo server entries and WebTunnel bridges, and the
branch 5 WFP guard. Sibling sources are read for packaging only and
never modified.

Not done yet (honest, never faked): installer/update worker polish
(branch 7), automatic ARP gateway (Npcap + real-LAN test), and real
connection/leak proof on Armin's PC and Iran network — CI proves
contracts, staging, bundle and silent install/uninstall only. The
CI Setup is a test artifact, not a release.

## Develop / test

```powershell
pip install -r requirements-dev.txt
python -m pytest tests -q
python tools\render_qa.py qa
python main.py
```

## Build

```powershell
.\build.ps1   # stage helpers + PyInstaller + Inno Setup -> installer\Output\TipFree-3.2.0-Setup.exe
.\build.ps1 -SkipHelpers   # dev skeleton only; engines fail honestly
```

CI: `.github/workflows/tipfree-windows-desktop-ci.yml` (Windows only;
tests, offscreen render QA, pinned helper staging, WFP transaction
check, PyInstaller bundle + helper verification, Inno Setup test
build, silent install/helper-contract/uninstall verification,
artifact upload; no release publishing and no manifest/Drive
changes).

## Update & install (branch 7)

- Update check reads only the Drive manifest `windows` section
  (version/code separate from Android), on start (setting, default
  on) and every 12 hours. Downloads land in
  `%APPDATA%\TipFree\updates\` as `.part`, are verified by size +
  SHA-256, and only then become a pending update record. A wrong
  SHA is refused and deleted; a pending record for the current or
  an older version is cleared so the app never reinstalls itself
  in a loop.
- Install type is detected from evidence: Setup (Inno uninstaller
  beside the exe or the AppId uninstall registry entry), Portable
  (marker file / `TIPFREE_PORTABLE` / frozen bundle with no
  installer evidence), Dev (source run). Only Setup installs update
  in place; Portable downloads are verified and handed over for
  manual install, Dev only reports.
- Installing a pending update uses a separate worker process: the
  bundle is staged to `%TEMP%\TipFreeUpdateWorker-<pid>` so the
  worker never locks the install folder, the UI spawns it only
  after the ordered shutdown reported every step ok, the worker
  waits for the main process to exit, re-verifies size + SHA-256,
  runs Setup silently (`/VERYSILENT /SUPPRESSMSGBOXES /NORESTART
  /CLOSEAPPLICATIONS`, same AppId = in-place upgrade, settings and
  data preserved), clears the pending record and relaunches
  TipFree. Worker outcomes are logged to `update-worker.log`
  (version/size/outcome only, no secrets).
- Installer: Start-menu shortcut always, desktop shortcut via task,
  fixed AppId, previous install dir/tasks reused, the PyInstaller
  `_internal` bundle replaced as a unit (no stale helpers), and
  before an in-place upgrade / at uninstall the installed app's
  `--cleanup-uninstall` restores only owner-record-proven state
  (system proxy, TUN/helpers, WFP Kill Switch guard, gateway,
  start-with-Windows Run value). User data in `%APPDATA%\TipFree`
  is preserved on upgrade and uninstall.
- Settings backup export carries known validated fields only plus
  a SHA-256 checksum; import verifies the checksum, drops unknown
  or secret-like keys and re-validates every value (a forbidden
  engine or out-of-range port can never be restored).
- Headless modes: `--version`, `--install-info`,
  `--cleanup-uninstall [--keep-pending]`,
  `--update-worker <pending.json> [--wait-pid N] [--relaunch exe]
  [--dry-run]`.
- CI (Windows runner) proves silent install, shortcuts, uninstall
  registry entry, install-type detection, silent in-place upgrade
  with settings preserved and stale bundle files removed, update
  worker dry-run with correct/wrong SHA, and silent uninstall with
  no exe/shortcut/Run value left and user data preserved.

## Desktop completeness (branch 8)

Every tile of the approved preview was audited against the
implementation; the gaps found were completed, nothing is faked:

- Quick-start assistant is five real steps (engine, connection
  mode, language/theme, safety/start toggles, finish with a live
  diagnostics count and optional connect-now), shown on first run
  and reopenable from Support.
- Diagnostics produce a copyable safe report: version, install
  type, pending update, helper presence, stale-output state,
  start-with-Windows registry truth, log size and a redacted log
  tail. Tokens/passwords/Bearer values/UUIDs/personal paths are
  redacted; log copy is redacted too.
- Auto-connect on open (after first run) and start-with-Windows
  are real: the Run value is re-applied at startup after an
  upgrade/move, and a failed registry write reverts the toggle
  instead of claiming on.
- DNS choice, TUN IPv6/WebRTC/QUIC filters, MTU/stack, proxy port
  and the data-folder button were already wired to the unified
  output layer (branch 4) and remain so.
- Session summary shows engine, proven exit, ping, real traffic
  totals, connect time, live duration, attempts and last error;
  the finished session persists to `last-session.json`. Traffic
  totals are read from sing-box's loopback clash_api
  (`127.0.0.1`, per-session secret, never in settings/logs);
  unknown totals show a dash, never a fabricated rate.
- File log rotates at 1 MiB keeping one `.1` generation.
- Routing page gained the running-apps picker (Toolhelp snapshot
  on Windows; helpers excluded) and the explicit
  helpers-always-direct tile. Installed-app enumeration is not
  claimed: manual process-name entry plus the running list cover
  split tunneling honestly.
- Settings page gained per-engine settings backed by each
  engine's own store, editing only fields the coordinators
  actually read (Auto fast-ping/race window, Direct scan mode —
  now really passed to the core — Tor batching, Geph exit), with
  the engine's last status shown.
- Phone gateway remains the explicit LAN proxy; the automatic
  ARP gateway still needs Npcap + administrator + real-LAN
  testing and is explicitly not faked in the UI.
