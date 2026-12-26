package dev.mulligan.host;

import dev.mulligan.deckio.Deck;
import dev.mulligan.engineapi.GameEngine;
import dev.mulligan.protocol.ClientMessage;
import dev.mulligan.protocol.ClientMessage.Hello;
import dev.mulligan.protocol.HostMessage;
import dev.mulligan.protocol.HostMessage.Rejected;
import dev.mulligan.protocol.HostMessage.Welcome;
import dev.mulligan.protocol.Protocol;

import java.util.List;

/** Dependency-free tests. Run with {@code gradle :host:check}. */
public final class SelfTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + what);
    }

    /** Stand-in engine: enough to exercise the handshake without Forge. */
    private static final GameEngine STUB = new GameEngine() {
        @Override public String engineVersion() { return "stub-1"; }
        @Override public String rulesDataHash() { return "abc"; }
        @Override public List<String> unsupportedCards(Deck deck) { return List.of(); }
        @Override public Match start(MatchConfig c, DecisionHandler d, Listener l) {
            throw new UnsupportedOperationException();
        }
    };

    public static void main(String[] args) throws InterruptedException {
        HostMessage ok = Handshake.answer(new Hello(Protocol.VERSION, "stub-1", "abc", "Ann", null), STUB);
        check(ok instanceof Welcome w && w.resumeToken() != null, "matching client is welcomed");

        HostMessage resumed = Handshake.answer(new Hello(Protocol.VERSION, "stub-1", "abc", "Ann", "t1"), STUB);
        check(resumed instanceof Welcome w && w.resumeToken().equals("t1"), "resume token is kept");

        check(reason(new Hello(Protocol.VERSION + 1, "stub-1", "abc", "Ann", null))
                == Rejected.Reason.PROTOCOL_MISMATCH, "protocol mismatch");
        check(reason(new Hello(Protocol.VERSION, "stub-2", "abc", "Ann", null))
                == Rejected.Reason.ENGINE_MISMATCH, "engine mismatch");
        check(reason(new Hello(Protocol.VERSION, "stub-1", "zzz", "Ann", null))
                == Rejected.Reason.RULES_DATA_MISMATCH, "rules data mismatch");

        Transport.InMemory link = new Transport.InMemory();
        link.clientSend(new ClientMessage.Chat("hi"));
        check(link.receive() instanceof ClientMessage.Chat c && c.text().equals("hi"), "client to host");
        link.send(ok);
        check(link.clientReceive() == ok, "host to client");
        link.close();
        check(link.receive() == null && link.clientReceive() == null, "close ends both directions");

        network();
        relay();
        privacy();
        serverTable();
        System.out.println("host: " + checks + " checks passed");
    }

    /** A seat whose state the test sets by hand. */
    private static final class FakeSeat implements dev.mulligan.host.SeatLink {
        volatile TableUpdate update = new TableUpdate(0, null, null, List.of(), false, null, List.of());
        volatile List<Integer> answered;
        volatile boolean conceded;
        @Override public TableUpdate latest() { return update; }
        @Override public boolean respond(long promptId, List<Integer> chosen) { answered = chosen; return true; }
        @Override public dev.mulligan.protocol.View.CardInfo card(String key) {
            return new dev.mulligan.protocol.View.CardInfo(key, key, "R", "Instant", "text", "", "R", false);
        }
        @Override public void concedeGame() { conceded = true; }
    }

    private static void until(java.util.function.BooleanSupplier ok, String what) throws InterruptedException {
        for (int i = 0; i < 300 && !ok.getAsBoolean(); i++) Thread.sleep(10);
        check(ok.getAsBoolean(), what);
    }

    /** A host and a joining player talking over a real socket on this machine, with fake seats. */
    private static void network() throws InterruptedException {
        try {
            FakeSeat hostSeat = new FakeSeat(), remoteSeat = new FakeSeat();
            List<dev.mulligan.host.net.TableServer.SeatSpec> seen = new java.util.ArrayList<>();
            dev.mulligan.host.net.TableServer server = new dev.mulligan.host.net.TableServer(0, "Constructed", 3, "Ann", "Burn", "4 Shock",
                    (format, seats) -> { seen.addAll(seats); return new dev.mulligan.host.net.TableServer.Started(List.of(hostSeat, remoteSeat), List.of()); });
            check(!server.canStart(), "a table of one cannot start");

            dev.mulligan.host.net.RemoteTable bob = dev.mulligan.host.net.RemoteTable.connect("127.0.0.1:" + server.port(), "Bob\u0007");
            until(() -> bob.lobby() != null && bob.lobby().yourSeat() == 1, "the joiner is seated and told which seat");
            check(server.lobby(0).seats().get(1).name().equals("Bob"), "names are cleaned");
            check(!server.canStart(), "cannot start until the joiner has a deck");
            bob.submitDeck("Elves", "4 Llanowar Elves");
            until(server::canStart, "ready once the deck arrives");
            server.setSeat(2, dev.mulligan.protocol.HostMessage.SeatKind.AI, "Goblins", "4 Goblin Guide");
            until(() -> bob.lobby().seats().get(2).kind() == dev.mulligan.protocol.HostMessage.SeatKind.AI, "lobby changes reach the joiner");

            dev.mulligan.host.SeatLink hostLink = server.start();
            hostSeat.update = new dev.mulligan.host.SeatLink.TableUpdate(7, null, null, List.of(), false, null, List.of());
            check(hostLink.latest().revision() == 7, "the host gets their own seat");
            check(seen.size() == 3 && !seen.get(1).ai() && seen.get(1).deckText().equals("4 Llanowar Elves") && seen.get(2).ai(), "seats reach the engine in order");

            dev.mulligan.protocol.View.Player p = new dev.mulligan.protocol.View.Player(1, 20, 1, 50, java.util.Map.of(), java.util.Map.of(),
                    List.of(new dev.mulligan.protocol.View.Card(5, "Shock", "Shock", false)), List.of(), List.of(), List.of(), List.of(), 0, List.of());
            dev.mulligan.protocol.View.Game g = new dev.mulligan.protocol.View.Game(1, 1, 0, -1, "MAIN1", List.of(p), List.of());
            dev.mulligan.protocol.View.Prompt prompt = new dev.mulligan.protocol.View.Prompt(9, 1, dev.mulligan.protocol.View.PromptKind.PRIORITY, "Your move",
                    List.of(new dev.mulligan.protocol.View.Choice("Pass", null, null, null)), 1, 1, 0, 0, 0);
            remoteSeat.update = new dev.mulligan.host.SeatLink.TableUpdate(1, g, prompt, List.of("hello"), false, null, List.of("Ann", "Bob", "AI 2"));
            until(() -> bob.seat() != null && bob.seat().latest().prompt() != null, "the joiner receives their view and prompt");
            check(bob.seat().latest().game().equals(g) && bob.seat().latest().seatNames().get(1).equals("Bob"), "the view arrives intact");
            check(bob.seat().card("Shock") != null && bob.seat().card("Shock").typeLine().equals("Instant"), "card text arrives before the view that needs it");
            bob.seat().respond(9, List.of(0));
            until(() -> remoteSeat.answered != null && remoteSeat.answered.equals(List.of(0)), "the joiner's answer reaches their seat");
            check(hostSeat.answered == null, "and nobody else's");

            bob.close();
            until(() -> remoteSeat.conceded, "leaving mid-game concedes");

            dev.mulligan.host.net.RemoteTable late = dev.mulligan.host.net.RemoteTable.connect("127.0.0.1:" + server.port(), "Cy");
            until(() -> late.ended() != null, "nobody can join a game in progress");
            server.close();
        } catch (java.io.IOException e) {
            throw new AssertionError("network test could not run: " + e);
        }
    }

    /** The same lobby and game, but the joiner arrives through a relay with a join code. */
    private static void relay() throws InterruptedException {
        try {
            dev.mulligan.server.Relay.Limits d = dev.mulligan.server.Relay.Limits.defaults();
            dev.mulligan.server.Relay.Limits tight = new dev.mulligan.server.Relay.Limits(1, 2, d.maxConnections(), 1500, 1500, d.hostSilenceMillis(), d.bytesPerSecond(), 3);
            dev.mulligan.server.Relay relay = new dev.mulligan.server.Relay(0, tight, true);
            String at = "127.0.0.1:" + relay.port();

            FakeSeat hostSeat = new FakeSeat(), remoteSeat = new FakeSeat();
            dev.mulligan.host.net.TableServer server = new dev.mulligan.host.net.TableServer(0, "Constructed", 3, "Ann", "Burn", "4 Shock",
                    (format, seats) -> new dev.mulligan.host.net.TableServer.Started(List.of(hostSeat, remoteSeat), List.of()));
            check(server.joinCode() == null, "no code before the table is registered");
            server.useRelay(at);
            String code = server.joinCode();
            check(code != null && dev.mulligan.host.net.RelayClient.looksLikeCode(code), "registering gives a six-character code");
            check(!dev.mulligan.host.net.RelayClient.looksLikeCode("192.168.1.20") && !dev.mulligan.host.net.RelayClient.looksLikeCode("my-pc"), "addresses are not mistaken for codes");
            check(relay.tables() == 1, "the relay knows one table");

            String wrong = code.charAt(0) == 'A' ? "B" + code.substring(1) : "A" + code.substring(1);
            check(refused(() -> dev.mulligan.host.net.RemoteTable.connectByCode(at, wrong, "Eve")).contains("No open table"), "a wrong code is refused with a reason");

            dev.mulligan.host.net.RemoteTable bob = dev.mulligan.host.net.RemoteTable.connectByCode(at, code.toLowerCase(), "Bob");
            until(() -> bob.lobby() != null && bob.lobby().yourSeat() == 1, "a joiner with the code is seated (any letter case)");
            bob.submitDeck("Elves", "4 Llanowar Elves");
            until(server::canStart, "their deck arrives through the relay");
            dev.mulligan.host.SeatLink hostLink = server.start();
            check(hostLink != null, "the game starts");
            check(server.seatCheck(1) != null && server.seatCheck(1).equals(bob.check()) && bob.check().matches("\\d{3} \\d{3}"), "both ends see the same check number");

            StringBuilder big = new StringBuilder();
            for (int i = 0; i < 20_000; i++) big.append("line ").append(i).append(' ');
            dev.mulligan.protocol.View.Player p = new dev.mulligan.protocol.View.Player(1, 20, 0, 50, java.util.Map.of(), java.util.Map.of(),
                    List.of(), List.of(), List.of(), List.of(), List.of(), 0, List.of());
            dev.mulligan.protocol.View.Game g = new dev.mulligan.protocol.View.Game(1, 1, 0, -1, "MAIN1", List.of(p), List.of());
            dev.mulligan.protocol.View.Prompt prompt = new dev.mulligan.protocol.View.Prompt(4, 1, dev.mulligan.protocol.View.PromptKind.PRIORITY, "Your move",
                    List.of(new dev.mulligan.protocol.View.Choice("Pass", null, null, null)), 1, 1, 0, 0, 0);
            remoteSeat.update = new dev.mulligan.host.SeatLink.TableUpdate(1, g, prompt, List.of(big.toString()), false, null, List.of("Ann", "Bob"));
            until(() -> bob.seat() != null && bob.seat().latest().prompt() != null, "the view crosses the relay");
            check(bob.seat().latest().log().get(0).equals(big.toString()), "a large update arrives byte for byte");
            bob.seat().respond(4, List.of(0));
            until(() -> remoteSeat.answered != null, "the answer crosses back");

            check(refused(() -> dev.mulligan.host.net.RelayClient.host(at, c -> { })).contains("full"), "the relay refuses tables beyond its limit");

            // The line drops: the seat is held, everyone is told, and the joiner gets back in by itself.
            hostSeat.update = new dev.mulligan.host.SeatLink.TableUpdate(1, g, null, List.of("start"), false, null, List.of("Ann", "Bob"));
            String firstCheck = bob.check();
            bob.dropConnection();
            until(() -> !bob.check().equals(firstCheck) && bob.check().equals(server.seatCheck(1)), "the joiner reconnects by itself, with fresh keys");
            until(() -> bob.seat().latest().prompt() != null, "and gets the table again");
            check(!remoteSeat.conceded, "a dropped player is not conceded while the seat is held");
            remoteSeat.answered = null;
            bob.seat().respond(4, List.of(0));
            until(() -> remoteSeat.answered != null, "and can answer again");

            server.reconnectMillis = 800;
            bob.reconnectMillis = 0;
            bob.dropConnection();
            until(() -> hostLink.latest().log().stream().anyMatch(l -> l.startsWith("Bob lost connection")), "the host is told who the table is waiting for");
            check(!remoteSeat.conceded, "and the seat is held meanwhile");
            until(() -> remoteSeat.conceded, "a player who does not come back in time concedes");
            until(() -> bob.ended() != null && bob.seat().latest().finished(), "and their window is told the game is over for them");
            until(() -> hostLink.latest().log().stream().noneMatch(l -> l.startsWith("Bob lost connection")), "the waiting notice goes away");
            for (int i = 0; i < 3; i++) refused(() -> dev.mulligan.host.net.RemoteTable.connectByCode(at, "ZZZZZZ", "Eve"));
            check(refused(() -> dev.mulligan.host.net.RemoteTable.connectByCode(at, "ZZZZZZ", "Eve")).contains("Too many"), "guessing codes is cut off");
            server.close();
            until(() -> relay.tables() == 0, "closing the table retires its code");
            check(refused(() -> dev.mulligan.host.net.RemoteTable.connectByCode(at, code, "Cy")).length() > 0, "a retired code no longer works");
            until(() -> relay.connections() == 0, "the relay holds no connections afterwards");
            relay.close();

            // The relay itself restarts: the host asks for its old code back, so friends can still (re)join with it.
            dev.mulligan.server.Relay first = new dev.mulligan.server.Relay(0, d, true);
            int port = first.port();
            dev.mulligan.host.net.TableServer table = new dev.mulligan.host.net.TableServer(0, "Constructed", 2, "Ann", "Burn", "4 Shock",
                    (format, seats) -> new dev.mulligan.host.net.TableServer.Started(List.of(hostSeat, remoteSeat), List.of()));
            table.useRelay("127.0.0.1:" + port);
            String kept = table.joinCode();
            first.close();
            until(() -> table.joinCode() == null, "the code is shown as gone while the relay is down");
            dev.mulligan.server.Relay second = null;
            for (int i = 0; second == null; i++) {              // the port can take a moment to come free
                try { second = new dev.mulligan.server.Relay(port, d, true); }
                catch (java.net.BindException e) { if (i > 40) throw e; Thread.sleep(100); }
            }
            for (int i = 0; i < 80 && table.joinCode() == null; i++) Thread.sleep(100);
            check(kept.equals(table.joinCode()), "after the relay comes back the host has the same code");
            dev.mulligan.host.net.RemoteTable cy = dev.mulligan.host.net.RemoteTable.connectByCode("127.0.0.1:" + port, kept, "Cy");
            until(() -> cy.lobby() != null, "and it works for joining");
            cy.close();
            table.close();
            second.close();
        } catch (java.io.IOException e) {
            throw new AssertionError("relay test could not run: " + e);
        }
    }

    /** What travels between the two computers must not be readable, and must not survive tampering. */
    private static void privacy() throws InterruptedException {
        try (java.net.ServerSocket listener = new java.net.ServerSocket(0); java.net.ServerSocket wire = new java.net.ServerSocket(0)) {
            java.io.ByteArrayOutputStream seen = new java.io.ByteArrayOutputStream();
            boolean[] tamper = {false};
            Thread tap = new Thread(() -> {                    // sits between the two ends and records every byte
                try (java.net.Socket a = wire.accept(); java.net.Socket b = new java.net.Socket("127.0.0.1", listener.getLocalPort())) {
                    Thread back = new Thread(() -> { try { b.getInputStream().transferTo(a.getOutputStream()); } catch (java.io.IOException e) { /* closed */ } });
                    back.setDaemon(true);
                    back.start();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = a.getInputStream().read(buf)) >= 0) {
                        synchronized (seen) { seen.write(buf, 0, n); }
                        if (tamper[0]) buf[n - 1] ^= 1;
                        b.getOutputStream().write(buf, 0, n);
                        b.getOutputStream().flush();
                    }
                } catch (java.io.IOException e) { /* closed */ }
            });
            tap.setDaemon(true);
            tap.start();
            dev.mulligan.host.net.Connection joiner = new dev.mulligan.host.net.Connection(new java.net.Socket("127.0.0.1", wire.getLocalPort()));
            dev.mulligan.host.net.Connection host = new dev.mulligan.host.net.Connection(listener.accept());
            boolean[] ok = {false};
            Thread h = new Thread(() -> ok[0] = host.secure(true));
            h.start();
            check(joiner.secure(false), "the joiner agrees keys");
            h.join();
            check(ok[0] && host.check().equals(joiner.check()), "the host agrees the same keys");
            joiner.send("my hand is Black Lotus");
            check("my hand is Black Lotus".equals(host.receive(3000)), "an encrypted frame arrives readable at the other end");
            Thread.sleep(100);
            String onTheWire;
            synchronized (seen) { onTheWire = seen.toString(java.nio.charset.StandardCharsets.ISO_8859_1); }
            check(!onTheWire.contains("Black Lotus") && onTheWire.contains("MULLIGAN-KEY"), "but is not readable in between");
            tamper[0] = true;
            joiner.send("second message");
            check(host.receive(3000) == null && !host.open(), "a frame altered on the way is rejected and the connection ends");
            joiner.close();
        } catch (java.io.IOException e) {
            throw new AssertionError("privacy test could not run: " + e);
        }
    }

    /** A table nobody hosts: found through the relay, set up and started by the first player to join. */
    private static void serverTable() throws InterruptedException {
        try {
            dev.mulligan.server.Relay relay = new dev.mulligan.server.Relay(0, dev.mulligan.server.Relay.Limits.defaults(), true);
            String at = "127.0.0.1:" + relay.port();
            check(refused(() -> dev.mulligan.host.net.RelayClient.findServerTable(at)).contains("No free table"), "no server table, no code");

            FakeSeat s0 = new FakeSeat(), s1 = new FakeSeat();
            List<dev.mulligan.host.net.TableServer.SeatSpec> seen = new java.util.ArrayList<>();
            String[] fmt = {null};
            dev.mulligan.host.net.TableServer table = dev.mulligan.host.net.TableServer.dedicated(0,
                    (format, seats) -> { fmt[0] = format; seen.addAll(seats); return new dev.mulligan.host.net.TableServer.Started(List.of(s0, s1), List.of()); });
            table.useRelay(at);
            String code = dev.mulligan.host.net.RelayClient.findServerTable(at);
            check(code.equals(table.joinCode()), "a player asking for a server table gets its code");
            check(refused(() -> dev.mulligan.host.net.RelayClient.findServerTable(at)).contains("No free table"), "the same table is not handed to two people at once");

            dev.mulligan.host.net.RemoteTable ann = dev.mulligan.host.net.RemoteTable.connectByCode(at, code, "Ann");
            until(() -> ann.lobby() != null && ann.owner(), "the first to join owns the table");
            ann.configure("Commander", 3);
            until(() -> ann.lobby().format().equals("Commander") && ann.lobby().seats().size() == 3, "the owner chooses format and seats");
            ann.submitDeck("Elves", "1 Llanowar Elves");
            dev.mulligan.host.net.RemoteTable bob = dev.mulligan.host.net.RemoteTable.connectByCode(at, code, "Bob");
            until(() -> bob.lobby() != null && bob.lobby().yourSeat() == 1 && !bob.owner(), "the second is an ordinary player");
            bob.configure("Constructed", 2);
            bob.setSeat(2, dev.mulligan.protocol.HostMessage.SeatKind.CLOSED, null, null);
            bob.start();
            bob.submitDeck("Goblins", "1 Goblin Guide");
            until(table::canStart, "both have decks");
            Thread.sleep(150);
            check(!table.started() && ann.lobby().format().equals("Commander") && ann.lobby().seats().get(2).kind() == dev.mulligan.protocol.HostMessage.SeatKind.OPEN,
                    "a player who is not the owner cannot set up or start the table");
            ann.setSeat(2, dev.mulligan.protocol.HostMessage.SeatKind.AI, "Robots", "1 Ornithopter");
            until(() -> ann.lobby().seats().get(2).kind() == dev.mulligan.protocol.HostMessage.SeatKind.AI, "the owner adds an AI with a deck from their own computer");
            ann.start();
            until(table::started, "the owner starts the game");
            check("Commander".equals(fmt[0]) && seen.size() == 3 && seen.get(2).ai() && seen.get(2).deckText().equals("1 Ornithopter") && !seen.get(0).ai(), "the engine gets the table as set up");
            check(!table.over(), "the table is busy while people play");
            table.reconnectMillis = 200;
            ann.close();
            bob.close();
            until(table::over, "and is over once every player has left or finished");
            table.close();

            // The owner leaves before starting: the table resets for the next visitor.
            dev.mulligan.host.net.TableServer next = dev.mulligan.host.net.TableServer.dedicated(0,
                    (format, seats) -> new dev.mulligan.host.net.TableServer.Started(List.of(s0, s1), List.of()));
            next.useRelay(at);
            String code2 = next.joinCode();
            dev.mulligan.host.net.RemoteTable cy = dev.mulligan.host.net.RemoteTable.connectByCode(at, code2, "Cy");
            until(() -> cy.owner(), "a new table has a new owner");
            cy.setSeat(1, dev.mulligan.protocol.HostMessage.SeatKind.AI, "Robots", "1 Ornithopter");
            until(() -> next.lobby(0).seats().get(1).kind() == dev.mulligan.protocol.HostMessage.SeatKind.AI, "who sets it up");
            cy.close();
            until(() -> next.connected() == 0 && next.lobby(0).seats().get(1).kind() == dev.mulligan.protocol.HostMessage.SeatKind.OPEN, "and whose leaving clears it");
            next.close();
            relay.close();
        } catch (java.io.IOException e) {
            throw new AssertionError("server table test could not run: " + e);
        }
    }

    private interface Attempt { Object run() throws java.io.IOException; }

    /** The message of the refusal, or "" if the attempt went through. */
    private static String refused(Attempt a) {
        try {
            Object o = a.run();
            if (o instanceof AutoCloseable c) { try { c.close(); } catch (Exception e) { /* test clean-up */ } }
            return "";
        } catch (java.io.IOException e) {
            return String.valueOf(e.getMessage());
        }
    }

    private static Rejected.Reason reason(Hello hello) {
        return ((Rejected) Handshake.answer(hello, STUB)).reason();
    }
}
