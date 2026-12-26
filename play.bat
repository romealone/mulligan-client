@echo off
rem Opens Mulligan on its home screen. Needs Java 17 or newer on this PC.
rem Decks live in the decks folder next to this file.
setlocal
cd /d "%~dp0"
set FORGE=third_party\forge-app
if not exist "%FORGE%\Uninstaller" (
  echo Forge is not fully unpacked yet. Run setup.bat first.
  pause
  exit /b 1
)
java -Xmx4g -Dtinylog.level=warn -Dfile.encoding=UTF-8 -cp "mulligan-app.jar;%FORGE%\forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar" dev.mulligan.app.Main "%FORGE%" decks
if errorlevel 1 pause
