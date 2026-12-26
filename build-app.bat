@echo off
rem Rebuilds mulligan-app.jar from source. Needs a JDK 17+ (not just a runtime).
setlocal
cd /d "%~dp0"
set FJAR=third_party\forge-app\forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar
if exist build\app-classes rmdir /s /q build\app-classes
mkdir build\app-classes
dir /s /b protocol\src\main\*.java deckio\src\main\*.java engine-api\src\main\*.java host\src\main\*.java server\src\main\*.java client-core\src\main\*.java engine-forge\src\main\*.java engine-forge\src\patched\*.java engine-forge\src\check\*.java client-gdx\src\main\*.java app\src\main\*.java > build\sources.txt
javac -nowarn -encoding UTF-8 --release 17 -d build\app-classes -cp "%FJAR%" @build\sources.txt
if errorlevel 1 exit /b 1
xcopy /E /I /Y /Q app\src\main\resources build\app-classes >nul
jar --create --file mulligan-app.jar --main-class dev.mulligan.app.Launcher -C build\app-classes .
echo built mulligan-app.jar
