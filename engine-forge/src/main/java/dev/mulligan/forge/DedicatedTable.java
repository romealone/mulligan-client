package dev.mulligan.forge;

import dev.mulligan.host.net.TableServer;

import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * A table that runs on a server with no player hosting and no window: the rules engine, one
 * lobby, one game. It registers with the relay as a server table; the first player the relay
 * sends over sets it up and starts it.
 *
 * <p>One process plays one game and then exits, so every game gets a clean engine. Whatever
 * runs it (Docker with a restart policy, or a loop in a script) starts the next one.
 *
 * <p>Usage: {@code DedicatedTable <forge folder> <data folder> <relay address>}, or the same
 * three through MULLIGAN_FORGE_DIR, MULLIGAN_DATA_DIR and MULLIGAN_RELAY.
 */
public final class DedicatedTable {
    public static void main(String[] args) throws Exception {
        if (args.length < 3) {                                   // a container passes these through the environment
            args = new String[]{System.getenv("MULLIGAN_FORGE_DIR"), System.getenv("MULLIGAN_DATA_DIR"), System.getenv("MULLIGAN_RELAY")};
            if (args[0] == null || args[1] == null || args[2] == null) {
                System.out.println("usage: DedicatedTable <forge folder> <data folder> <relay address>");
                System.exit(2);
            }
        }
        say("loading the rules engine");
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        TableServer table = TableServer.dedicated(0, (format, seats) -> {
            ForgeTable.Table t = ForgeTable.start(format, seats);
            say("game started: " + format + ", " + seats.size() + " players");
            return new TableServer.Started(t.humanSeats(), t.warnings());
        });
        while (true) {                                           // the relay may start after us
            try { table.useRelay(args[2]); break; }
            catch (java.io.IOException e) { say("relay not reachable at " + args[2] + " (" + e.getMessage() + "), trying again"); Thread.sleep(5000); }
        }
        say("ready, join code " + table.joinCode());
        long emptySince = 0;
        while (true) {
            Thread.sleep(1000);
            if (table.over()) { say("game over"); break; }
            if (table.started() && table.connected() == 0) {     // everyone dropped; give them time to come back
                if (emptySince == 0) emptySince = System.currentTimeMillis();
                if (System.currentTimeMillis() - emptySince > table.reconnectMillis + 15_000L) { say("everyone left"); break; }
            } else emptySince = 0;
        }
        Thread.sleep(3000);                                       // let the last update reach the players
        table.close();
        System.exit(0);
    }

    private static void say(String line) {
        System.out.println(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + "  " + line);
    }
}
