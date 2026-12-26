#!/bin/sh
# Runs one server table on this machine, again after every game, without Docker.
# Start ./relay.sh first. Usage: ./table.sh [relay address]
cd "$(dirname "$0")"
while java -Xmx1536m -Dtinylog.level=warn -cp "mulligan-app.jar:third_party/forge-app/forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar" dev.mulligan.forge.DedicatedTable third_party/forge-app data/server-table "${1:-127.0.0.1}"; do :; done
