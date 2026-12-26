@echo off
rem Runs one server table on this PC, again after every game, for trying "Run on: Server"
rem without Docker. Start relay.bat first. Close the window to stop.
cd /d "%~dp0"
set RELAY=%1
if "%RELAY%"=="" set RELAY=127.0.0.1
:again
java -Xmx1536m -Dtinylog.level=warn -cp "mulligan-app.jar;third_party\forge-app\forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar" dev.mulligan.forge.DedicatedTable third_party\forge-app data\server-table %RELAY%
if errorlevel 1 (
  echo The server table stopped with an error.
  pause
  exit /b 1
)
goto again
