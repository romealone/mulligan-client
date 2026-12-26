#!/bin/sh
# Brings this copy of Mulligan up to date from GitHub: the project files, then the app itself.
# Needs git. The app is rebuilt here if a Java compiler is installed; otherwise the build that
# GitHub made is downloaded (needs the GitHub command line tool "gh", signed in).
set -e
cd "$(dirname "$0")"
git pull --ff-only
if command -v javac >/dev/null 2>&1; then
  ./build-app.sh
elif command -v gh >/dev/null 2>&1; then
  gh release download latest --pattern mulligan-app.jar --clobber
else
  echo "Project files are up to date, but the app was not rebuilt: install a JDK (for javac) or the GitHub CLI (gh)."
  exit 1
fi
echo "Up to date. Start the game with ./play.sh"
