@echo off
rem Builds dist\StreamBoxAudio.exe (self-contained: runs on any Windows 10/11 PC, no .NET needed)
cd /d "%~dp0windows"
dotnet publish StreamBoxAudio.csproj -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -o "%~dp0dist"
if errorlevel 1 (
  echo.
  echo Build failed. Install the .NET 8 SDK from https://dotnet.microsoft.com/download and try again.
  pause
  exit /b 1
)
echo.
echo Done: %~dp0dist\StreamBoxAudio.exe
pause
