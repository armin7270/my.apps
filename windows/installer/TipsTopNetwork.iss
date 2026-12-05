; ─────────────────────────────────────────────────────────────────────────────
; TipsTopNetwork — Windows installer (Inno Setup 6)
;
; Replaces the retired jpackage/WiX installer (Compose Desktop Exe/Msi),
; whose per-user installs frequently produced no desktop shortcut and could
; leave a registered-but-incomplete install behind.
;
; This script packages the Compose Desktop APP IMAGE produced by:
;     gradle :desktop:createReleaseDistributable
; which lands in:
;     desktop\build\compose\binaries\main-release\app\TipsTopNetwork\
;         TipsTopNetwork.exe   (launcher)
;         app\                 (app jars — engine binaries ride inside as
;                               classpath resources, see desktop/build.gradle.kts)
;         runtime\             (stripped JRE image)
; Nothing else needs staging: [Files] copies that whole tree verbatim.
;
; Build it (from the windows/ folder of the repo):
;     ISCC.exe /DDistDir=<absolute path to the app-image dir> installer\TipsTopNetwork.iss
; CI (build-windows.yml) passes DistDir as an absolute path. Run locally
; without /D and the default below (relative to this script's folder) is used.
; Output: installer\Output\TipsTopNetwork-2.0.0-Setup.exe
; ─────────────────────────────────────────────────────────────────────────────

#ifndef AppVersion
  #define AppVersion "2.0.0"
#endif
#ifndef DistDir
  #define DistDir "..\desktop\build\compose\binaries\main-release\app\TipsTopNetwork"
#endif
#define AppExeName "TipsTopNetwork.exe"

[Setup]
; Stable identity for THIS installer line — Inno uses it to find the previous
; install (same dir, clean in-place upgrades, single Add/Remove Programs entry).
AppId={{A897C850-ED79-450E-B0A9-C44445A23E9A}
AppName=TipsTopNetwork
AppVersion={#AppVersion}
AppVerName=TipsTopNetwork {#AppVersion}
AppPublisher=TipsTopNetwork (tipstopnetwork.ir)
AppPublisherURL=https://tipstopnetwork.ir
AppSupportURL=https://tipstopnetwork.ir
VersionInfoVersion={#AppVersion}.0
VersionInfoDescription=TipsTopNetwork Setup
; Per-user install under LocalAppData — no admin prompt at install time.
; (TUN mode requests elevation at runtime, when the user enables it.)
DefaultDirName={localappdata}\Programs\TipsTopNetwork
DefaultGroupName=TipsTopNetwork
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
; Windows 10 or newer.
MinVersion=10.0
; The bundled runtime is 64-bit only.
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=Output
OutputBaseFilename=TipsTopNetwork-{#AppVersion}-Setup
Compression=lzma2/ultra64
SolidCompression=yes
WizardStyle=modern
UninstallDisplayName=TipsTopNetwork
UninstallDisplayIcon={app}\{#AppExeName}
; If the app is running during (un)install, offer to close it instead of
; failing on locked files.
CloseApplications=yes
RestartApplications=no
; No SetupIconFile: the repo ships no .ico yet (the Compose iconFile line was
; never enabled). Shortcuts below point at the installed app exe, so they use
; the launcher's own icon. When an icon is added, drop it next to this script
; as icon.ico and uncomment:
;SetupIconFile=icon.ico

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
; Desktop shortcut — CHECKED by default (this is the exact thing the old
; jpackage/WiX installer failed to create).
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
; The complete distributable tree: launcher exe + app\ jars + runtime\.
Source: "{#DistDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
; Start Menu group "TipsTopNetwork": app + uninstaller (always created).
Name: "{group}\TipsTopNetwork"; Filename: "{app}\{#AppExeName}"; IconFilename: "{app}\{#AppExeName}"
Name: "{group}\{cm:UninstallProgram,TipsTopNetwork}"; Filename: "{uninstallexe}"
; Desktop shortcut (created when the user leaves the task checked, which is
; the default).
Name: "{autodesktop}\TipsTopNetwork"; Filename: "{app}\{#AppExeName}"; IconFilename: "{app}\{#AppExeName}"; Tasks: desktopicon

[Run]
; Offer to launch the app right after install (checkbox on the last page,
; skipped in silent installs).
Filename: "{app}\{#AppExeName}"; Description: "{cm:LaunchProgram,TipsTopNetwork}"; Flags: nowait postinstall skipifsilent

; Uninstall behaviour is Inno's standard one: program files, shortcuts and
; the Start-menu group are removed; the app's per-user data (settings,
; extracted engine cores, logs) is deliberately KEPT, so a reinstall or a
; later version picks up right where the user left off.
