@echo off
rem Unpacks the Forge release into third_party\forge-app. Run once. Needs Java on this PC.
setlocal
cd /d "%~dp0"
if not exist third_party mkdir third_party
cd third_party
if not exist forge-installer-2.0.16.jar (
  echo Downloading Forge 2.0.16 ...
  curl -L -o forge-installer-2.0.16.jar https://github.com/Card-Forge/forge/releases/download/forge-2.0.16/forge-installer-2.0.16.jar
)
echo Unpacking Forge, this takes a minute or two ...
java -Djava.awt.headless=true -DINSTALL_PATH="%cd%\forge-app" -jar forge-installer-2.0.16.jar -options-system
echo Done. Now run play.bat
pause
