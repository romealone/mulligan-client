#!/bin/sh
# Builds mulligan-app.jar from all modules with plain javac. Needs a JDK 17+ and Forge
# unpacked in third_party/forge-app. (Gradle builds the dependency-free modules; the modules
# that need Forge and libGDX are built here until Maven Central is reachable.)
set -e
cd "$(dirname "$0")"
FJAR=third_party/forge-app/forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar
rm -rf build/app-classes && mkdir -p build/app-classes
javac -nowarn -encoding UTF-8 --release 17 -d build/app-classes -cp "$FJAR" $(find protocol/src/main deckio/src/main engine-api/src/main host/src/main server/src/main client-core/src/main engine-forge/src/main engine-forge/src/patched engine-forge/src/check client-gdx/src/main app/src/main -name "*.java")
# Which build this is, for the app's own "Check for updates".
printf 'commit=%s\nbuilt=%s\n' "${GITHUB_SHA:-$(git rev-parse HEAD 2>/dev/null || echo unknown)}" "$(date +%s)" > build/app-classes/mulligan-version.txt
cp -r app/src/main/resources/. build/app-classes/        # the decks that come with the app
jar --create --file mulligan-app.jar --main-class dev.mulligan.app.Launcher -C build/app-classes .
echo "built mulligan-app.jar"
