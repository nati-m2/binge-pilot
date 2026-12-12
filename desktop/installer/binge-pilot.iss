; The Windows setup wizard. Built by scripts/make-installer.ps1 with Inno Setup 7 (jrsoftware.org), which passes
; AppVersion, AppDir (the packaged app) and OutputDir.
#define Name "Binge Pilot"

[Setup]
; Never change: it is how an update finds the installed version
AppId={{8C1B0F52-6E0B-4C53-9B8E-2D3A0F7E51C6}
AppName={#Name}
AppVersion={#AppVersion}
AppVerName={#Name} {#AppVersion}
AppPublisher={#Name}
VersionInfoVersion={#AppVersion}
SetupArchitecture=x64
MinVersion=10.0.17763
; For this user only: no administrator question, and updates stay easy
PrivilegesRequired=lowest
DefaultDirName={autopf}\{#Name}
DisableProgramGroupPage=yes
DisableDirPage=no
DisableWelcomePage=no
DisableReadyPage=yes
OutputDir={#OutputDir}
OutputBaseFilename=BingePilot-Setup-{#AppVersion}
Compression=lzma2/max
SolidCompression=yes
CloseApplications=yes
SetupIconFile=..\icon.ico
UninstallDisplayIcon={app}\{#Name}.exe
UninstallDisplayName={#Name}
ShowLanguageDialog=yes
; The app's own look: dark, with the same art
WizardStyle=modern dark includetitlebar hidebevels
WizardBackColor=#0f1014
WizardImageBackColor=#0f1014
WizardSmallImageBackColor=#0f1014
WizardImageFile=side.png
WizardSmallImageFile=corner.png

[Languages]
; The app's own languages
Name: "en"; MessagesFile: "compiler:Default.isl"
Name: "he"; MessagesFile: "compiler:Languages\Hebrew.isl"
Name: "ar"; MessagesFile: "compiler:Languages\Arabic.isl"
Name: "es"; MessagesFile: "compiler:Languages\Spanish.isl"
Name: "fr"; MessagesFile: "compiler:Languages\French.isl"
Name: "de"; MessagesFile: "compiler:Languages\German.isl"
Name: "pt"; MessagesFile: "compiler:Languages\BrazilianPortuguese.isl"
Name: "ru"; MessagesFile: "compiler:Languages\Russian.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[InstallDelete]
; The app's jars carry a hash in their names: an update must not leave the old ones
Type: filesandordirs; Name: "{app}\app"
Type: filesandordirs; Name: "{app}\runtime"

[Files]
Source: "{#AppDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\{#Name}"; Filename: "{app}\{#Name}.exe"
Name: "{autodesktop}\{#Name}"; Filename: "{app}\{#Name}.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\{#Name}.exe"; Description: "{cm:LaunchProgram,{#Name}}"; Flags: nowait postinstall skipifsilent

; Settings and the sign-in (%APPDATA%\BingePilot) stay after an uninstall, for the next install.
