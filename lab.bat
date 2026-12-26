@echo off
rem The AI lab on Windows: one worker. For many workers use lab.sh on the server.
rem   lab.bat play results format=Commander decks=decks\a.dck,decks\b.dck games=50
rem   lab.bat report results
cd /d "%~dp0"
set CP=mulligan-app.jar;third_party\forge-app\forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar
if "%1"=="report" (
  java -cp "%CP%" dev.mulligan.forge.AiLab report %2 %3
  goto :eof
)
java -Xmx1536m -Dtinylog.level=warn -cp "%CP%" dev.mulligan.forge.AiLab play third_party\forge-app data\lab-1 %2 %3 %4 %5 %6 %7 %8 %9
java -cp "%CP%" dev.mulligan.forge.AiLab report %2
