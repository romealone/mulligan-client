#!/bin/sh
# Unpacks the Forge release into third_party/forge-app. Run once. Needs Java and curl.
set -e
cd "$(dirname "$0")"
mkdir -p third_party && cd third_party
[ -f forge-installer-2.0.16.jar ] || curl -L -o forge-installer-2.0.16.jar https://github.com/Card-Forge/forge/releases/download/forge-2.0.16/forge-installer-2.0.16.jar
java -Djava.awt.headless=true -DINSTALL_PATH="$PWD/forge-app" -jar forge-installer-2.0.16.jar -options-system
echo "Done. Now run ./play.sh"
