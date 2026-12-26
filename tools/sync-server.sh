#!/bin/sh
# Copies the code the server shares with the app into a checkout of mulligan-server.
# This project is where that code is edited; the server project holds a copy so that it
# can build its image by itself.   Usage: tools/sync-server.sh ../mulligan-server
set -e
cd "$(dirname "$0")/.."
TO="${1:?where is the mulligan-server checkout?}"
for part in protocol deckio engine-api host server/src engine-forge/src/main engine-forge/src/patched engine-forge/src/check engine-forge/PATCHES.md; do
  rm -rf "$TO/$part"
  mkdir -p "$(dirname "$TO/$part")"
  cp -r "$part" "$TO/$part"
done
find "$TO" -type d -name build -not -path "*/.git/*" -prune -exec rm -rf {} +
git rev-parse HEAD > "$TO/SHARED-CODE-VERSION.txt" 2>/dev/null || true
echo "copied the shared code to $TO"
