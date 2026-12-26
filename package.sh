#!/bin/bash
# Makes the download for the computer this runs on: a folder with Mulligan and its own Java
# inside, so the player installs nothing. Needs a JDK 21 (for jpackage) and mulligan-app.jar
# (./build-app.sh). The result is in build/package:
#   Windows  Mulligan-windows.zip   (Mulligan\Mulligan.exe)
#   macOS    Mulligan-mac.zip       (Mulligan.app)
#   Linux    Mulligan-linux.tar.gz  (Mulligan/bin/Mulligan)
# The Forge rules engine is not inside: the app offers to fetch it the first time it starts.
set -e
cd "$(dirname "$0")"
VERSION="${MULLIGAN_VERSION:-1.0.0}"
rm -rf build/package && mkdir -p build/package/in
cp mulligan-app.jar build/package/in/
cp LICENSE NOTICE.md build/package/in/
jpackage --type app-image --name Mulligan --app-version "$VERSION" \
  --input build/package/in --main-jar mulligan-app.jar --main-class dev.mulligan.app.Launcher \
  --dest build/package --java-options "-Xmx256m" \
  --add-modules java.se,jdk.unsupported,jdk.crypto.ec,jdk.zipfs,jdk.charsets,jdk.localedata,jdk.management,jdk.net,jdk.xml.dom,jdk.naming.dns,jdk.httpserver \
  --jlink-options "--strip-debug --no-header-files --no-man-pages" \
  --description "Mulligan: a card table for Magic: the Gathering" --vendor "Mulligan" --copyright "GPL-3.0-or-later"
cd build/package
case "$(uname -s)" in
  Darwin)               ditto -c -k --keepParent Mulligan.app "Mulligan-mac-$(uname -m).zip" ;;
  MINGW*|MSYS*|CYGWIN*) 7z a -bso0 Mulligan-windows.zip Mulligan ;;
  *)                    tar czf Mulligan-linux.tar.gz Mulligan ;;
esac
ls -l Mulligan-*.*
