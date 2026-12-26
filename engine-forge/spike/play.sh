#!/bin/sh
# Text-mode solo game against the Forge AI (Linux, macOS, Steam Deck). Needs Java 17+.
cd "$(dirname "$0")"
FORGE=../../third_party/forge-app
exec java -Xmx2g -Dtinylog.level=warn -cp "mulligan-spike.jar:$FORGE/forge-gui-desktop-2.0.16-jar-with-dependencies.jar" \
  dev.mulligan.spike.Play "$FORGE" console 1 Constructed "${1:-decks/red.dck}" "${2:-decks/green.dck}"
