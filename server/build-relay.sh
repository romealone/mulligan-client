#!/bin/sh
# Builds mulligan-relay.jar (no dependencies). Needs a JDK 17 or newer.
set -e
cd "$(dirname "$0")"
rm -rf build/relay-classes && mkdir -p build/relay-classes
javac -encoding UTF-8 --release 17 -d build/relay-classes $(find src/main -name "*.java")
jar --create --file mulligan-relay.jar --main-class dev.mulligan.server.Relay -C build/relay-classes .
echo "built server/mulligan-relay.jar  (run: java -jar mulligan-relay.jar)"
