@echo off
rem Runs the relay server on this PC (port 47101) for trying join codes without Docker.
rem Needs the app to have been built (mulligan-app.jar). Close the window to stop it.
cd /d "%~dp0"
java -Xmx256m -cp mulligan-app.jar dev.mulligan.server.Relay %*
pause
