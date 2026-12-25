; 晓寒工具箱 PC 版 Inno Setup 安装向导 v1.6.5（2026-12-25 修正）
; 修正点：语言文件改 compiler:Default.isl（ChineseSimplified.isl 下载不可靠，
; 小龙虾构建曾因此连失败3次）；Files 改单文件 exe（与 workflow 的 PyInstaller --onefile 一致）。
#define MyAppName "晓寒工具箱"
#define MyAppVersion "1.6.5"
#define MyAppPublisher "韩晓寒"
#define MyAppExeName "XiaohanGongjuxiang.exe"

[Setup]
AppId={{8F3A2C41-6D5E-4B7A-9C01-202612250001}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={autopf}\XiaohanGongjuxiang
DefaultGroupName={#MyAppName}
DisableProgramGroupPage=yes
OutputDir=dist-installer
OutputBaseFilename=XiaohanGongjuxiang-Setup-v{#MyAppVersion}
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
PrivilegesRequired=lowest
ArchitecturesInstallIn64BitMode=x64compatible

[Languages]
Name: "default"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式"; GroupDescription: "快捷方式："
Name: "contextmenu"; Description: "添加右键菜单（用晓寒工具箱压缩/解压）"; GroupDescription: "集成："

[Files]
Source: "dist\{#MyAppExeName}"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{group}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; Tasks: desktopicon

[Run]
Filename: "{app}\{#MyAppExeName}"; Parameters: "--register-context-menu"; Flags: runhidden waituntilterminated; Tasks: contextmenu
Filename: "{app}\{#MyAppExeName}"; Description: "立即启动{#MyAppName}"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "{app}\{#MyAppExeName}"; Parameters: "--unregister-context-menu"; Flags: runhidden waituntilterminated; RunOnceId: "RemoveContextMenu"
