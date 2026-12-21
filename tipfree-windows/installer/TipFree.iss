; TipFree Windows — Inno Setup 6 script (native desktop rebuild).
; Same AppId as the previous Windows app: in-place upgrade, one
; uninstall entry. Per-user install; user data/settings in
; %APPDATA%\TipFree are never touched by install/uninstall.
;
; Branch 7: before an in-place upgrade and at uninstall, the app's
; own --cleanup-uninstall runs while its files still exist, so no
; system proxy, TUN, WFP Kill Switch or helper is left behind.
; Shortcuts: Start menu always, desktop via task (checked once).
;
; Build (CI): ISCC.exe /DDistDir="dist\TipFree" /DAppVersion=3.2.10 /DSignSetup
;   "/Stipfree=<signtool command with $f>" installer\TipFree.iss
; SignSetup (CI only) Authenticode-signs Setup and the embedded
; uninstaller with the TipsTopNetwork certificate; a plain local
; build without it stays unsigned and must never be published.

#ifndef AppVersion
  #define AppVersion "3.2.10"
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
VersionInfoVersion={#AppVersion}.0
VersionInfoProductVersion={#AppVersion}.0
VersionInfoCompany={#AppPublisher}
VersionInfoProductName={#AppName}
VersionInfoDescription={#AppName} Setup
VersionInfoCopyright={#AppPublisher}
#ifdef SignSetup
SignTool=tipfree
SignedUninstaller=yes
#endif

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
; The PyInstaller bundle is replaced as a unit so a helper removed in
; a newer version can never linger in _internal\bin.
Type: filesandordirs; Name: "{app}\_internal"

[Files]
Source: "{#DistDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\{#AppName}"; Filename: "{app}\{#AppExe}"; Comment: "TipFree"
Name: "{group}\Uninstall {#AppName}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#AppName}"; Filename: "{app}\{#AppExe}"; Comment: "TipFree"; Tasks: desktopicon

[Registry]
; Start-with-Windows Run value belongs to the app; remove it on
; uninstall even if the app cleanup could not run. Never created
; by Setup itself (the in-app toggle owns it).
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueName: "TipFree"; Flags: uninsdeletevalue dontcreatekey

[Run]
Filename: "{app}\{#AppExe}"; Description: "Launch {#AppName}"; Flags: nowait postinstall skipifsilent shellexec

[Code]
{ Run the installed app's own cleanup while its files still exist.
  It restores only system state its owner record proves is ours:
  system proxy snapshot, TUN/helper processes, WFP Kill Switch
  guard, LAN gateway and the start-with-Windows entry. Settings
  and data in %APPDATA%\TipFree are preserved. }
procedure RunAppCleanup(KeepPending: Boolean);
var
  ResultCode: Integer;
  Args: String;
begin
  Args := '--cleanup-uninstall';
  if KeepPending then
    Args := Args + ' --keep-pending';
  if FileExists(ExpandConstant('{app}\{#AppExe}')) and
     DirExists(ExpandConstant('{app}\_internal')) then
  begin
    Exec(ExpandConstant('{app}\{#AppExe}'), Args,
      ExpandConstant('{app}'), SW_HIDE, ewWaitUntilTerminated,
      ResultCode);
  end;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  { In-place upgrade over the native build: collect the old
    instance's tunnel/proxy/Kill Switch before files are replaced.
    The update worker runs from a staged copy, so it is not the
    process being cleaned up here. }
  RunAppCleanup(True);
  Result := '';
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usUninstall then
    RunAppCleanup(False);
end;
