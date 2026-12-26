#!/bin/sh
# The AI lab: AI players play each other with no window, and every game is written down.
#   ./lab.sh play  <results folder> <workers> format=Commander decks=decks/a.dck,decks/b.dck games=200 [profiles=Default,Hardest]
#   ./lab.sh report <results folder> [minSeen=20]
# Each worker is its own process using up to about 1.5 GB of memory. A worker that meets a
# stuck game stops; run the same command again to carry on (results are added, not replaced).
cd "$(dirname "$0")"
CP="mulligan-app.jar:third_party/forge-app/forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar"
if [ "$1" = "report" ]; then shift; exec java -cp "$CP" dev.mulligan.forge.AiLab report "$@"; fi
if [ "$1" != "play" ] || [ -z "$3" ]; then sed -n 2,6p "$0"; exit 2; fi
OUT="$2"; WORKERS="$3"; shift 3
mkdir -p "$OUT"
STAMP=$(date +%s)
i=1
while [ "$i" -le "$WORKERS" ]; do
  java -Xmx1536m -Dtinylog.level=warn -cp "$CP" dev.mulligan.forge.AiLab play third_party/forge-app "data/lab-$i" "$OUT" "$@" "worker=$STAMP-$i" > "$OUT/worker-$i.log" 2>&1 &
  i=$((i + 1))
done
wait
java -cp "$CP" dev.mulligan.forge.AiLab report "$OUT"
