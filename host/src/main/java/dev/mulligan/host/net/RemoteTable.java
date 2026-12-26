package dev.mulligan.host.net;

import dev.mulligan.host.SeatLink;
import dev.mulligan.protocol.ClientMessage;
import dev.mulligan.protocol.HostMessage;
import dev.mulligan.protocol.Protocol;
import dev.mulligan.protocol.View;
import dev.mulligan.protocol.Wire;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A table on someone else's computer, as seen by a player who joined it. Before the game it
 * offers the lobby; once the host starts, {@link #seat()} is this player's seat, used by the
 * window exactly like a local one.
 *
 * <p>If the connection drops during a game, this class keeps trying to get back in with the
 * ticket the host handed out, for as long as the host holds the seat.
 */
public final class RemoteTable implements AutoCloseable {

    /** How to reach the host again: directly, or through the relay with the join code. */
    private interface Dialer { Connection dial() throws IOException; }

    private final Dialer dialer;
    private final Map<String, View.CardInfo> cards = new ConcurrentHashMap<>();
    private volatile Connection connection;
    private volatile HostMessage.Lobby lobby;
    private volatile SeatLink.TableUpdate latest = new SeatLink.TableUpdate(0, null, null, List.of(), false, null, List.of());
    private volatile boolean inGame;
    private volatile boolean closedByUs;
    private volatile String ticket;
    private volatile String ended;
    private volatile long localBumps;
    private volatile boolean owner;
    private volatile boolean serverTable;

    /** How long to keep trying to get back into a game after the connection drops. */
    public volatile int reconnectMillis = 120_000;

    private RemoteTable(Dialer dialer, Connection connection) {
        this.dialer = dialer;
        this.connection = connection;
    }

    /** @param address {@code host} or {@code host:port} */
    public static RemoteTable connect(String address, String displayName) throws IOException {
        RelayClient.Address a = RelayClient.Address.parse(address, Protocol.DEFAULT_HOST_PORT);
        return greet(a::open, displayName);
    }

    /** Joins through the relay server with the host's join code. */
    public static RemoteTable connectByCode(String relayAddress, String code, String displayName) throws IOException {
        RelayClient.Address.parse(relayAddress, Protocol.DEFAULT_RELAY_PORT);        // complain about a bad address now
        return greet(() -> RelayClient.join(relayAddress, code), displayName);
    }

    private static RemoteTable greet(Dialer dialer, String displayName) throws IOException {
        Connection c = dialer.dial();
        if (!c.secure(false)) throw new IOException("The host did not answer properly. They may be running a different version of the app.");
        RemoteTable t = new RemoteTable(dialer, c);
        c.send(Wire.encode(new ClientMessage.Join(Protocol.VERSION, displayName)));
        Thread reader = new Thread(t::run, "mulligan-remote-table");
        reader.setDaemon(true);
        reader.start();
        return t;
    }

    private void run() {
        while (true) {
            read(connection);
            if (ended != null || closedByUs || !inGame || ticket == null || latest.finished()) break;
            if (!reconnect()) break;
        }
        if (ended == null) ended = "The connection to the host was lost.";
        connection.close();
        // Let the window show the end instead of waiting for ever on a dead prompt.
        SeatLink.TableUpdate u = latest;
        if (u.game() != null && !u.finished()) say(u, null, true);
    }

    private void read(Connection c) {
        try {
            String frame;
            while ((frame = c.receive()) != null) {
                HostMessage m = Wire.decode(frame, HostMessage.class);
                if (m instanceof HostMessage.Lobby l) lobby = l;
                else if (m instanceof HostMessage.Ticket k) ticket = k.ticket();
                else if (m instanceof HostMessage.Role r) { owner = r.owner(); serverTable = true; }
                else if (m instanceof HostMessage.Cards cs) { for (View.CardInfo ci : cs.cards()) cards.put(ci.cardKey(), ci); }
                else if (m instanceof HostMessage.Table t) {
                    latest = new SeatLink.TableUpdate(t.revision() + localBumps, t.game(), t.prompt(), t.log(), t.finished(), t.result(), t.seatNames());
                    inGame = true;
                } else if (m instanceof HostMessage.Goodbye g) { ended = g.reason(); break; }
            }
        } catch (RuntimeException e) {
            ended = "The host sent something this version does not understand.";
        } finally {
            c.close();
        }
    }

    /** Tries to take the seat back until it works, the host says no, or time runs out. */
    private boolean reconnect() {
        long until = System.currentTimeMillis() + reconnectMillis;
        say(latest, "Connection lost. Trying to reconnect\u2026", false);
        while (!closedByUs && System.currentTimeMillis() < until) {
            try {
                Connection c = dialer.dial();
                if (c.secure(false)) {
                    c.send(Wire.encode(new ClientMessage.Rejoin(Protocol.VERSION, ticket)));
                    connection = c;
                    if (closedByUs) { c.close(); return false; }
                    return true;                              // the host now sends the cards and the table again
                }
            } catch (IOException e) {
                // not reachable yet
            }
            try { Thread.sleep(2000); } catch (InterruptedException e) { return false; }
        }
        return false;
    }

    /** Shows a line in the log and takes the prompt away, since nobody is there to answer to. */
    private void say(SeatLink.TableUpdate u, String line, boolean finished) {
        if (u.game() == null) return;
        List<String> log = u.log();
        if (line != null) { log = new ArrayList<>(u.log()); log.add(line); }
        localBumps += 1_000_000_000_000L;
        latest = new SeatLink.TableUpdate(u.revision() + 1_000_000_000_000L, u.game(), null, log, finished || u.finished(), u.result(), u.seatNames());
    }

    public HostMessage.Lobby lobby() { return lobby; }

    /** Why the connection ended, or null while it is alive. */
    public String ended() { return ended; }

    /** Six digits that match the number the host sees next to this player if the connection is private. */
    public String check() { return connection.check(); }

    /** True on a server table if this player is the one who sets it up and starts the game. */
    public boolean owner() { return owner; }

    /** True if the table runs on a server with no player hosting. */
    public boolean serverTable() { return serverTable; }

    public void configure(String format, int seats) { connection.send(Wire.encode(new ClientMessage.Configure(format, seats))); }

    public void setSeat(int seat, HostMessage.SeatKind kind, String deckName, String decklistText) {
        connection.send(Wire.encode(new ClientMessage.SeatChange(seat, kind, deckName, decklistText)));
    }

    public void start() { connection.send(Wire.encode(new ClientMessage.Start())); }

    public void submitDeck(String deckName, String decklistText) {
        connection.send(Wire.encode(new ClientMessage.Deck(deckName, decklistText)));
    }

    /** This player's seat once the host has started the game; null before that. */
    public SeatLink seat() {
        if (!inGame) return null;
        return new SeatLink() {
            @Override public TableUpdate latest() { return latest; }
            @Override public boolean respond(long promptId, List<Integer> chosen) {
                return connection.send(Wire.encode(new ClientMessage.Respond(promptId, chosen, 0)));
            }
            @Override public View.CardInfo card(String cardKey) { return cardKey == null ? null : cards.get(cardKey); }
            @Override public void concedeGame() { connection.send(Wire.encode(new ClientMessage.Concede())); }
            @Override public void setAutoPass(View.AutoPass mode) { connection.send(Wire.encode(new ClientMessage.SetAutoPass(mode))); }
            @Override public void setStops(List<String> stops) { connection.send(Wire.encode(new ClientMessage.SetStops(List.copyOf(stops)))); }
        };
    }

    /** Leaves on purpose. In a game that is still going this concedes; the seat is not held. */
    @Override public void close() {
        closedByUs = true;
        Connection c = connection;
        if (inGame && !latest.finished()) c.send(Wire.encode(new ClientMessage.Concede()));
        c.close();
    }

    /** Cuts the line as a network failure would, without telling the host. For tests. */
    public void dropConnection() { connection.close(); }
}
