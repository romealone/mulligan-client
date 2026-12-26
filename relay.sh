#!/bin/sh
# Runs the relay server on this machine (port 47101) without Docker.
cd "$(dirname "$0")"
exec java -Xmx256m -cp mulligan-app.jar dev.mulligan.server.Relay "$@"
