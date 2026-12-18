; TipsTopNetwork (redesign, Windows) — Inno Setup 6 script.
; Same installer shape as the previous Windows app (winfork): per-user
; install, desktop + Start shortcuts, uninstaller, in-place upgrade.
; Packages the Flutter release bundle (TipsTopNetwork.exe + data\ +
; engine helpers beside the exe). Armin asked for a real Setup instead
; of a ZIP on 2026-12-18.
;
; Build (CI):
;   ISCC.exe /DDistDir="C:\path\to\Release" /DAppVersion=3.0.19 ^
;     windows\installer\TipsTopNetwork.iss
; Output: windows\installer\Output\TipsTopNetwork-<version>-Setup.exe

#ifndef AppVersion
  #define AppVersion "3.0.19"
#endif
#ifndef DistDir
  #define DistDir "..\build\windows\x64\runner\Release"
#endif

#define AppName "TipFree"
#define AppExe "TipFree.exe"
#define AppPublisher "TipsTopNetwork"
#define AppURL "https://github.com/armin7270/my.apps"

[Setup]
; Same AppId as the previous Windows app on purpose: installing this
; over it upgrades in place (same folder, one uninstall entry) instead
; of leaving two TipsTopNetwork installs side by side.
AppId={{7C4D9A21-5E6B-4F03-9D8A-2B1C5E7A9046}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher={#AppPublisher}
AppPublisherURL={#AppURL}
AppSupportURL={#AppURL}
AppUpdatesURL={#AppURL}/releases
DefaultDirName={localappdata}\Programs\TipFree
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
; Per-user install: no admin needed to install.
PrivilegesRequired=lowest
MinVersion=10.0
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=Output
OutputBaseFilename=TipFree-{#AppVersion}-Setup
SetupIconFile=..\runner\resources\app_icon.ico
UninstallDisplayName={#AppName}
UninstallDisplayIcon={app}\{#AppExe}
LicenseFile=..\..\NOTICE.md
Compression=lzma2/ultra64
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes
CloseApplicationsFilter=*.exe
RestartApplications=no
UsePreviousAppDir=yes
UsePreviousTasks=yes
UsePreviousLanguage=yes
DisableDirPage=auto
VersionInfoVersion={#AppVersion}
VersionInfoCompany={#AppPublisher}
VersionInfoDescription={#AppName} Setup

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "Create a desktop shortcut"; GroupDescription: "Additional icons:"; Flags: checkedonce

[InstallDelete]
; Leftovers of the previous (PyInstaller) Windows app when upgrading
; in place; the redesign bundle does not use them.
Type: filesandordirs; Name: "{app}\_internal"
Type: files; Name: "{app}\TipsTopNetwork-Update.exe"
Type: files; Name: "{app}\tipstopnetwork.exe"
; 3.0.20 rename to TipFree: old exe and old shortcuts go away, AppId
; and package identity stay so this upgrades in place.
Type: files; Name: "{app}\TipsTopNetwork.exe"
Type: files; Name: "{group}\TipsTopNetwork.lnk"
Type: files; Name: "{autodesktop}\TipsTopNetwork.lnk"

[Files]
Source: "{#DistDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\{#AppName}"; Filename: "{app}\{#AppExe}"; Comment: "TipFree"
Name: "{group}\Uninstall {#AppName}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#AppExe}"; Comment: "TipFree"; Tasks: desktopicon

[Run]
Filename: "{app}\{#AppExe}"; Description: "Launch {#AppName}"; Flags: nowait postinstall skipifsilent shellexec
