package dev.mulligan.forge;

import dev.mulligan.host.SeatLink;
import dev.mulligan.host.SeatLink.TableUpdate;
import dev.mulligan.host.net.RemoteTable;
import dev.mulligan.host.net.TableServer;
import dev.mulligan.protocol.View;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Two human seats on the real engine, one of them joined over a socket: a host and a
 * joining player on this machine, both played by simple autopilots, to the end of a game.
 * Also checks that neither side is ever sent the other's hand.
 *
 * <pre>NetCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;hostDeck&gt; &lt;joinerDeck&gt; [aiDeck]</pre>
 */
public final class NetCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        ForgeTable.allowUndo = System.getenv("MULLIGAN_UNDO") != null;
        TableServer server = new TableServer(0, "Constructed", args.length > 4 ? 3 : 2, "Ann", "host deck", ForgeTable.readDeck(Path.of(args[2])), (fmt, specs) -> {
            ForgeTable.Table t = ForgeTable.start(fmt, specs);
            return new TableServer.Started(t.humanSeats(), t.warnings());
        });
        if (args.length > 4) server.setSeat(2, dev.mulligan.protocol.HostMessage.SeatKind.AI, "ai deck", ForgeTable.readDeck(Path.of(args[4])));
        RemoteTable bob = RemoteTable.connect("127.0.0.1:" + server.port(), "Bob");
        bob.submitDeck("joiner deck", ForgeTable.readDeck(Path.of(args[3])));
        for (int i = 0; i < 200 && !server.canStart(); i++) Thread.sleep(20);
        System.out.println("lobby: " + server.lobby(0).seats());
        SeatLink ann = server.start();
        for (int i = 0; i < 500 && bob.seat() == null; i++) Thread.sleep(20);
        if (bob.seat() == null) { System.out.println("FAILED: the joiner never received the game"); System.exit(1); }
        SeatLink bobSeat = bob.seat();

        long t0 = System.nanoTime();
        int[] answered = new int[2];
        boolean[] leaked = new boolean[1];
        Thread a = autopilot("Ann", ann, 1, answered, 0, leaked);
        Thread b = autopilot("Bob", bobSeat, 2, answered, 1, leaked);
        while ((System.nanoTime() - t0) / 1_000_000_000L < 200 && !(ann.latest().finished() && bobSeat.latest().finished())) Thread.sleep(100);
        TableUpdate ua = ann.latest(), ub = bobSeat.latest();
        System.out.println("finished: host " + ua.finished() + ", joiner " + ub.finished() + " after " + (System.nanoTime() - t0) / 1_000_000_000L + " s");
        System.out.println("result as host sees it: " + ua.result() + "; as joiner sees it: " + ub.result());
        System.out.println("turn " + ua.game().turn() + "; prompts answered: host " + answered[0] + ", joiner " + answered[1]);
        System.out.println("seat names at joiner: " + ub.seatNames() + "; joiner is seat " + ub.game().viewerSeat());
        System.out.println("hidden information leaked: " + leaked[0]);
        a.interrupt(); b.interrupt();
        server.close();
        System.exit(ua.finished() && ub.finished() && !leaked[0] ? 0 : 1);
    }

    private static Thread autopilot(String who, SeatLink seat, long seed, int[] answered, int slot, boolean[] leaked) {
        Thread t = new Thread(() -> {
            Random rnd = new Random(seed);
            long last = -1;
            try {
                while (true) {
                    TableUpdate u = seat.latest();
                    if (u.game() != null) {
                        for (View.Player p : u.game().players()) {
                            if (p.seat() != u.game().viewerSeat() && !p.hand().isEmpty()) leaked[0] = true;
                        }
                    }
                    View.Prompt p = u.prompt();
                    if (u.finished()) return;
                    if (p != null && p.promptId() != last) {
                        last = p.promptId();
                        List<Integer> cards = new ArrayList<>();
                        for (int k = 0; k < p.choices().size(); k++) if (p.choices().get(k).objectId() != null) cards.add(k);
                        List<Integer> answer = new ArrayList<>();
                        if (p.min() == 1 && p.max() == 1) {
                            boolean keep = p.choices().get(0).label().equals("Keep");
                            answer.add(!keep && !cards.isEmpty() && rnd.nextInt(10) < 8 ? cards.get(rnd.nextInt(cards.size())) : 0);
                        } else {
                            for (int k = 0; k < p.min(); k++) answer.add(k);
                        }
                        seat.respond(p.promptId(), answer);
                        answered[slot]++;
                    }
                    Thread.sleep(15);
                }
            } catch (InterruptedException e) {
                // done
            }
        }, "autopilot-" + who);
        t.setDaemon(true);
        t.start();
        return t;
    }
}
