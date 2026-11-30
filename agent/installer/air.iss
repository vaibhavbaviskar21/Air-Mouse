#ifndef AgentBinary
  #error AgentBinary must point to the x64 windows-gui build
#endif
#ifndef AppVersion
  #error AppVersion must be defined
#endif

[Setup]
AppId={{F0BAB0A6-A50E-423F-BDA5-53BAD4B82E15}
AppName=air.
AppVersion={#AppVersion}
DefaultDirName={localappdata}\Programs\air
DefaultGroupName=air
DisableProgramGroupPage=yes
AllowNoIcons=yes
PrivilegesRequired=lowest
SetupArchitecture=x64
ArchitecturesAllowed=x64compatible
MinVersion=10.0.15063
UninstallDisplayName=air.
UninstallDisplayIcon={app}\air.exe
OutputBaseFilename=air-windows-x64-{#AppVersion}-setup
WizardStyle=modern
Compression=lzma2
SolidCompression=yes
CloseApplications=yes
RestartApplications=no

[Files]
Source: "{#AgentBinary}"; DestDir: "{app}"; DestName: "air.exe"; Flags: ignoreversion

[Icons]
Name: "{group}\air"; Filename: "{app}\air.exe"; WorkingDir: "{app}"; Comment: "air. Windows companion"

[Run]
Filename: "{app}\air.exe"; Description: "Open air."; Flags: nowait postinstall skipifsilent

[Code]
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  RunKey, Entry, InstalledExe: String;
begin
  if CurUninstallStep = usUninstall then
  begin
    RunKey := 'Software\Microsoft\Windows\CurrentVersion\Run';
    InstalledExe := '"' + ExpandConstant('{app}\air.exe') + '"';
    if RegQueryStringValue(HKCU, RunKey, 'AirMouseCompanion', Entry) and
       (Pos(Lowercase(InstalledExe), Lowercase(Entry)) = 1) then
      RegDeleteValue(HKCU, RunKey, 'AirMouseCompanion');
  end;
end;
