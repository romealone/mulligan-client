#!/bin/sh
# Starts what this container is for, and keeps it running.
#
#   MULLIGAN_MODE=all      the relay and the tables together, in this one container (the default)
#   MULLIGAN_MODE=relay    only the relay
#   MULLIGAN_MODE=tables   only tables; they reach a relay elsewhere, named in MULLIGAN_RELAY
#
#   MULLIGAN_TABLES        how many tables to keep waiting (default 2). Each is its own Java
#                          process that plays one game, exits, and is started again fresh.
#   MULLIGAN_TABLE_MEMORY  the most memory one table may use (default 1536m)
set -u
MODE="${MULLIGAN_MODE:-all}"
TABLES="${MULLIGAN_TABLES:-2}"
TABLE_MEMORY="${MULLIGAN_TABLE_MEMORY:-1536m}"
FORGE="${MULLIGAN_FORGE_DIR:-/forge}"
DATA="${MULLIGAN_DATA_DIR:-/data}"
JAR="${MULLIGAN_JAR:-/mulligan-server.jar}"
ENGINE="$FORGE/forge-gui-mobile-dev-2.0.16-jar-with-dependencies.jar"

case "$MODE" in all|relay|tables) ;; *) echo "MULLIGAN_MODE must be all, relay or tables (it is \"$MODE\")"; exit 2;; esac

# Stop everything started here when the container is asked to stop.
trap 'trap - TERM INT; kill 0 2>/dev/null; exit 0' TERM INT

if [ "$MODE" != tables ]; then
  ( while true; do
      java -Xmx256m -cp "$JAR" dev.mulligan.server.Relay
      echo "relay stopped; starting it again in 2 seconds"; sleep 2
    done ) &
fi

if [ "$MODE" != relay ]; then
  if [ "$MODE" = all ]; then RELAY="127.0.0.1:${MULLIGAN_RELAY_PORT:-47101}"; sleep 2
  else RELAY="${MULLIGAN_RELAY:?MULLIGAN_MODE=tables needs MULLIGAN_RELAY, the address of the relay}"; fi
  n=1
  while [ "$n" -le "$TABLES" ]; do
    # (All tables share one data folder: the engine keeps a single note of where its files are.)
    ( while true; do
        java "-Xmx$TABLE_MEMORY" -Djava.awt.headless=true "-Duser.home=$DATA" -Dtinylog.level=warn \
             -cp "$JAR:$ENGINE" dev.mulligan.forge.DedicatedTable "$FORGE" "$DATA" "$RELAY"
        sleep 2
      done ) &
    n=$((n + 1))
    sleep 3
  done
  echo "Mulligan: $TABLES table(s), relay at $RELAY"
fi

wait
