#!/bin/sh
# Opens Mulligan on its home screen (Linux, Steam Deck, macOS). Needs Java 17+.
# Decks live in the decks folder next to this file.
cd "$(dirname "$0")"
FORGE=third_party/forge-app
MAC=""
[ "$(uname)" = "Darwin" ] && MAC="-XstartOnFirstThread"
exec java $MAC -Xmx4g -Dtinylog.level=warn -cp "mulligan-app.jar:$FORGE/forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar" \
  dev.mulligan.app.Main "$FORGE" decks
