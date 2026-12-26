@echo off
rem Text-mode solo game against the Forge AI. Needs Java 17 or newer on this PC.
rem Usage: play.bat [yourDeck.dck] [aiDeck.dck]
setlocal
cd /d "%~dp0"
set FORGE=..\..\third_party\forge-app
set FJAR=%FORGE%\forge-gui-desktop-2.0.16-jar-with-dependencies.jar
rem The installer writes the Uninstaller folder last, so its presence means the unpack finished.
if not exist "%FORGE%\Uninstaller" (
  echo Forge is not fully unpacked yet. Run setup.bat first.
  pause
  exit /b 1
)
set MINE=%~1
set THEIRS=%~2
if "%MINE%"=="" set MINE=decks\red.dck
if "%THEIRS%"=="" set THEIRS=decks\green.dck
java -Xmx2g -Dtinylog.level=warn -Dfile.encoding=UTF-8 -cp "mulligan-spike.jar;%FJAR%" dev.mulligan.spike.Play "%FORGE%" console 1 Constructed "%MINE%" "%THEIRS%"
pause
