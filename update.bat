@echo off
rem Brings this copy of Mulligan up to date from GitHub: the project files, then the app itself.
rem Needs git. The app is rebuilt here if a Java compiler (a JDK) is installed; otherwise the build
rem that GitHub made is downloaded (needs the GitHub command line tool "gh", signed in).
setlocal
cd /d "%~dp0"
git pull --ff-only
if errorlevel 1 (
  echo Could not update from GitHub. Is git installed, and is this folder a clone of the repository?
  pause
  exit /b 1
)
where javac >nul 2>nul
if not errorlevel 1 (
  call build-app.bat
  goto done
)
where gh >nul 2>nul
if not errorlevel 1 (
  gh release download latest --pattern mulligan-app.jar --clobber
  goto done
)
echo Project files are up to date, but the app was not rebuilt:
echo install a JDK (for javac) or the GitHub CLI (gh), then run update.bat again.
pause
exit /b 1
:done
echo Up to date. Start the game with play.bat
pause
