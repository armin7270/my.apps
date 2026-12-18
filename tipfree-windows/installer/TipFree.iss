; TipFree Windows — Inno Setup 6 script (native desktop skeleton).
; Same AppId as the previous Windows app: in-place upgrade, one
; uninstall entry. Per-user install; user data in %APPDATA%\TipFree is
; never touched by install/uninstall.
;
; Build (CI): ISCC.exe /DDistDir="dist\TipFree" /DAppVersion=3.1.0 installer\TipFree.iss

#ifndef AppVersion
  #define AppVersion "3.1.0"
#endif
#ifndef DistDir
  #define DistDir "..\dist\TipFree"
#endif

#define AppName "TipFree"
#define AppExe "TipFree.exe"
#define AppPublisher "TipsTopNetwork"
#define AppURL "https://github.com/armin7270/my.apps"

[Setup]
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
PrivilegesRequired=lowest
MinVersion=10.0
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=Output
OutputBaseFilename=TipFree-{#AppVersion}-Setup
SetupIconFile=..\assets\icon.ico
UninstallDisplayName={#AppName}
UninstallDisplayIcon={app}\{#AppExe}
LicenseFile=..\NOTICE.md
Compression=lzma2/ultra64
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes
CloseApplicationsFilter=*.exe
RestartApplications=no
UsePreviousAppDir=yes
UsePreviousTasks=yes
DisableDirPage=auto
VersionInfoVersion={#AppVersion}
VersionInfoCompany={#AppPublisher}
VersionInfoDescription={#AppName} Setup

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "Create a desktop shortcut"; GroupDescription: "Additional icons:"; Flags: checkedonce

[InstallDelete]
; Leftovers of the Flutter-shell Windows build when upgrading in place;
; the native desktop bundle does not use them. Android is untouched.
Type: filesandordirs; Name: "{app}\data"
Type: files; Name: "{app}\flutter_windows.dll"
Type: files; Name: "{app}\TipsTopNetwork.exe"

[Files]
Source: "{#DistDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\{#AppName}"; Filename: "{app}\{#AppExe}"; Comment: "TipFree"
Name: "{group}\Uninstall {#AppName}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#AppExe}"; Comment: "TipFree"; Tasks: desktopicon

[Run]
Filename: "{app}\{#AppExe}"; Description: "Launch {#AppName}"; Flags: nowait postinstall skipifsilent shellexec
