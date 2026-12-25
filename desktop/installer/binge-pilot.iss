; The Windows setup wizard. Built by scripts/make-installer.ps1 with Inno Setup 7 (jrsoftware.org), which passes
; AppVersion, Numbers (the version without -beta.N, for Windows), AppDir (the packaged app) and OutputDir.
#define Name "Binge Pilot"

[Setup]
; Never change: it is how an update finds the installed version
AppId={{8C1B0F52-6E0B-4C53-9B8E-2D3A0F7E51C6}
AppName={#Name}
AppVersion={#AppVersion}
AppVerName={#Name} {#AppVersion}
AppPublisher={#Name}
VersionInfoVersion={#Numbers}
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

[CustomMessages]
en.OpenSource=Includes mpv (GPL 3) and other open-source software. After the installation, the licenses are in the app's "licenses" folder.
he.OpenSource=כולל את mpv (ברישיון GPL 3) ותוכנות קוד פתוח נוספות. אחרי ההתקנה, הרישיונות נמצאים בתיקייה "licenses" של האפליקציה.
ar.OpenSource=يتضمن mpv (برخصة GPL 3) وبرامج أخرى مفتوحة المصدر. بعد التثبيت تجد التراخيص في مجلد "licenses" الخاص بالتطبيق.
es.OpenSource=Incluye mpv (GPL 3) y otro software de código abierto. Tras la instalación, las licencias están en la carpeta "licenses" de la aplicación.
fr.OpenSource=Comprend mpv (GPL 3) et d'autres logiciels libres. Après l'installation, les licences se trouvent dans le dossier « licenses » de l'application.
de.OpenSource=Enthält mpv (GPL 3) und weitere Open-Source-Software. Nach der Installation liegen die Lizenzen im Ordner "licenses" der App.
pt.OpenSource=Inclui o mpv (GPL 3) e outros softwares de código aberto. Após a instalação, as licenças ficam na pasta "licenses" do aplicativo.
ru.OpenSource=Включает mpv (GPL 3) и другое ПО с открытым кодом. После установки лицензии находятся в папке «licenses» приложения.

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[InstallDelete]
; The app's jars carry a hash in their names: an update must not leave the old ones
Type: filesandordirs; Name: "{app}\app"
Type: filesandordirs; Name: "{app}\runtime"

[Files]
Source: "{#AppDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "licenses\*"; DestDir: "{app}\licenses"; Flags: ignoreversion
Source: "..\..\NOTICE"; DestDir: "{app}\licenses"; DestName: "Binge Pilot.txt"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\{#Name}"; Filename: "{app}\{#Name}.exe"
Name: "{autodesktop}\{#Name}"; Filename: "{app}\{#Name}.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\{#Name}.exe"; Description: "{cm:LaunchProgram,{#Name}}"; Flags: nowait postinstall skipifsilent
; An update from inside the app (data/Updater.kt) runs silently and asks for the app to open again
Filename: "{app}\{#Name}.exe"; Flags: nowait; Check: Relaunch

; Settings and the sign-in (%APPDATA%\BingePilot) stay after an uninstall, for the next install.

[Code]
function Relaunch: Boolean;
begin
  Result := ExpandConstant('{param:RELAUNCH|0}') = '1';
end;

procedure InitializeWizard;
begin
  WizardForm.WelcomeLabel2.Caption := WizardForm.WelcomeLabel2.Caption + #13#10#13#10 + CustomMessage('OpenSource');
end;
