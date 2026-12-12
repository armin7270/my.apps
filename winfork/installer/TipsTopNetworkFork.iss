; TipsTopNetwork (Windows fork) — Inno Setup 6 script
; Packages the PyInstaller distributable produced by build.ps1
; (dist\TipsTopNetwork\ — TipsTopNetwork.exe + TipsTopNetwork-Update.exe + _internal\).
;
; Build (from the fork root):
;   ISCC.exe /DDistDir="C:\path\to\dist\TipsTopNetwork" installer\TipsTopNetworkFork.iss
; Output: installer\Output\TipsTopNetwork-2.7.2-Setup.exe

; AppVersion is passed by CI from the single source of truth
; (uac_desktop/__init__.py __version__); the fallback only covers local
; manual ISCC runs.
#ifndef AppVersion
  #define AppVersion "2.7.2"
#endif
#ifndef DistDir
  #define DistDir "..\dist\TipsTopNetwork"
#endif

#define AppName "TipsTopNetwork"
#define AppExe "TipsTopNetwork.exe"
#define AppPublisher "TipsTopNetwork"
#define AppURL "https://github.com/armin7270/my.apps"

[Setup]
; Fresh AppId for the fork — intentionally NOT the old Compose/jpackage identity.
AppId={{7C4D9A21-5E6B-4F03-9D8A-2B1C5E7A9046}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher={#AppPublisher}
AppPublisherURL={#AppURL}
AppSupportURL={#AppURL}
AppUpdatesURL={#AppURL}/releases
DefaultDirName={localappdata}\Programs\TipsTopNetwork
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
; Per-user install: no admin needed to install. The app itself carries a
; requireAdministrator manifest (PyInstaller uac_admin) and elevates at launch,
; which its TUN / WinDivert engines need.
PrivilegesRequired=lowest
MinVersion=10.0
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=Output
OutputBaseFilename=TipsTopNetwork-{#AppVersion}-Setup
SetupIconFile=..\assets\icon.ico
UninstallDisplayName={#AppName}
UninstallDisplayIcon={app}\{#AppExe}
LicenseFile=..\LICENSE
Compression=lzma2/ultra64
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes
CloseApplicationsFilter=*.exe
RestartApplications=no
; In-place upgrade contract: same AppId (above) + previous dir/tasks, so
; the in-app updater's silent /SILENT install lands over the old version
; and %APPDATA%\TipsTopNetwork settings survive.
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

[Files]
Source: "{#DistDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\{#AppName}"; Filename: "{app}\{#AppExe}"; Comment: "TipsTopNetwork"
Name: "{group}\Uninstall {#AppName}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#AppExe}"; Comment: "TipsTopNetwork"; Tasks: desktopicon

[Run]
Filename: "{app}\{#AppExe}"; Description: "Launch {#AppName}"; Flags: nowait postinstall skipifsilent shellexec
