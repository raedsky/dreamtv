; مثبّت DreamTV لويندوز (Inno Setup 6)
#ifndef AppVersion
  #define AppVersion "1.0.0"
#endif
#ifndef SrcDir
  #define SrcDir "..\out\app"
#endif

[Setup]
AppId={{6B0E3D52-6C1F-4B8E-9C2D-7A1E5D00C0DE}
AppName=DreamTV
AppVersion={#AppVersion}
AppPublisher=DreamTV
DefaultDirName={autopf}\DreamTV
DefaultGroupName=DreamTV
DisableProgramGroupPage=yes
OutputBaseFilename=DreamTV-Setup
SetupIconFile=DreamTV.Win\app.ico
UninstallDisplayIcon={app}\DreamTV.exe
Compression=lzma2/max
SolidCompression=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
WizardStyle=modern

[Languages]
Name: "arabic"; MessagesFile: "compiler:Languages\Arabic.isl"
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
Source: "{#SrcDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\DreamTV"; Filename: "{app}\DreamTV.exe"
Name: "{autodesktop}\DreamTV"; Filename: "{app}\DreamTV.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\DreamTV.exe"; Description: "{cm:LaunchProgram,DreamTV}"; Flags: nowait postinstall skipifsilent
; بعد التحديث الصامت من داخل البرنامج: نفتحه من جديد
Filename: "{app}\DreamTV.exe"; Flags: nowait skipifnotsilent
