@echo off
rem Builds Islet.exe (WPF, .NET Framework 4.8, C# 5 compiler that ships with Windows). No SDK / Visual Studio needed.
rem Usage: build.cmd [output.exe]   default: %USERPROFILE%\OneDrive\Desktop\Islet.exe
setlocal
set ROOT=%~dp0
set FW=%WINDIR%\Microsoft.NET\Framework64\v4.0.30319
set WPF=%FW%\WPF
set FONTS=%ROOT%..\fonts
set BRAND=%ROOT%..\brand
set OUT=%~1
if "%OUT%"=="" set OUT=%USERPROFILE%\OneDrive\Desktop\Islet.exe

rem brand icon is picked up automatically when present
set ICON=
if exist "%BRAND%\icon.ico" set ICON=/win32icon:"%BRAND%\icon.ico" /resource:"%BRAND%\icon.ico",app.ico

rem Google OAuth client for Drive sync (docs/SYNC-DRIVE.md). Missing file = the app shows "Sync not configured".
set OAUTH=
if exist "%ROOT%..\secrets\oauth-client.json" set OAUTH=/resource:"%ROOT%..\secrets\oauth-client.json",oauth-client.json

"%FW%\csc.exe" /nologo /codepage:65001 /target:winexe /platform:anycpu /optimize /out:"%OUT%" ^
  /win32manifest:"%ROOT%app.manifest" %ICON% %OAUTH% ^
  /r:"%WPF%\PresentationFramework.dll" /r:"%WPF%\PresentationCore.dll" /r:"%WPF%\WindowsBase.dll" /r:"%FW%\System.Xaml.dll" ^
  /r:System.Web.Extensions.dll /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Security.dll /r:System.Core.dll ^
  /resource:"%FONTS%\Vazirmatn-Regular.ttf",Vazirmatn-Regular.ttf ^
  /resource:"%FONTS%\Vazirmatn-Medium.ttf",Vazirmatn-Medium.ttf ^
  /resource:"%FONTS%\Vazirmatn-Bold.ttf",Vazirmatn-Bold.ttf ^
  /resource:"%FONTS%\Vazirmatn-Black.ttf",Vazirmatn-Black.ttf ^
  "%ROOT%src\*.cs" || exit /b 1
echo Built %OUT%
