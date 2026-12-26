@echo off
rem Builds dist\StreamBoxAudio.apk. Needs JDK 17 and the Android SDK (ANDROID_HOME set,
rem or Android Studio installed once). Easiest alternative: open the "android" folder in Android Studio and press Run.
cd /d "%~dp0android"
call gradlew.bat assembleDebug
if errorlevel 1 (
  echo.
  echo Build failed. Open the android folder in Android Studio instead, it sets everything up for you.
  pause
  exit /b 1
)
if not exist "%~dp0dist" mkdir "%~dp0dist"
copy /y app\build\outputs\apk\debug\app-debug.apk "%~dp0dist\StreamBoxAudio.apk"
echo.
echo Done: %~dp0dist\StreamBoxAudio.apk
pause
