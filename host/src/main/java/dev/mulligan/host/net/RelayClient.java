package dev.mulligan.host.net;

import dev.mulligan.protocol.Protocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.function.Consumer;

/**
 * The player's side of the relay: a host registers a table and gets a join code, a joiner
 * turns a code into a connection. After the short greeting the connection carries exactly
 * what a direct one would, so the rest of the code cannot tell the difference.
 */
public final class RelayClient {
    private RelayClient() {}

    /** {@code host} or {@code host:port}. */
    public record Address(String host, int port) {
        public static Address parse(String text, int defaultPort) throws IOException {
            String host = text == null ? "" : text.strip();
            int port = defaultPort;
            int colon = host.lastIndexOf(':');
            if (colon > 0 && host.indexOf(':') == colon) {
                try { port = Integer.parseInt(host.substring(colon + 1).strip()); }
                catch (NumberFormatException e) { throw new IOException("That port is not a number."); }
                host = host.substring(0, colon).strip();
            }
            if (host.isEmpty()) throw new IOException("Type an address first.");
            return new Address(host, port);
        }

        Connection open() throws IOException {
            Socket socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), 6000);
            return new Connection(socket);
        }
    }

    /** True if the text has the shape of a join code and not of an address. */
    public static boolean looksLikeCode(String text) {
        String t = text == null ? "" : text.strip();
        return t.length() == 6 && t.chars().allMatch(Character::isLetterOrDigit);
    }

    /** Joins the table with this code. The returned connection is ready for the normal greeting. */
    public static Connection join(String relayAddress, String code) throws IOException {
        Connection c = Address.parse(relayAddress, Protocol.DEFAULT_RELAY_PORT).open();
        c.send("JOIN " + code.strip().toUpperCase());
        String answer = c.receive(25_000);
        if ("OK".equals(answer)) return c;
        c.close();
        throw new IOException(answer != null && answer.startsWith("NO ") ? answer.substring(3) : "The server did not answer.");
    }

    /**
     * A table registered with the relay. Open for as long as the code should work. If the
     * line to the relay drops, it registers again by itself and asks for the same code.
     */
    public static final class Hosting implements AutoCloseable {
        private final Address relay;
        private final Consumer<Connection> onPeer;
        private volatile Connection control;
        private volatile String code;
        private volatile boolean closed;
        private final boolean dedicated;

        private Hosting(Address relay, Consumer<Connection> onPeer, boolean dedicated) {
            this.relay = relay;
            this.onPeer = onPeer;
            this.dedicated = dedicated;
        }

        public String code() { return code; }

        /** False while the relay cannot be reached; the code does not work then. */
        public boolean alive() { return !closed && control.open(); }

        private void register() throws IOException {
            Connection c = relay.open();
            c.send("HOST " + Protocol.VERSION + (code == null ? "" : " " + code) + (dedicated ? " DEDICATED" : ""));
            String answer = c.receive(10_000);
            if (answer == null || !answer.startsWith("CODE ")) {
                c.close();
                throw new IOException(answer != null && answer.startsWith("NO ") ? answer.substring(3) : "The server did not answer.");
            }
            code = answer.substring(5).strip();
            control = c;
        }

        private void run() {
            while (!closed) {
                listen(control);
                while (!closed) {                             // the relay went away: keep asking for the code back
                    try { Thread.sleep(3000); } catch (InterruptedException e) { return; }
                    try { register(); break; } catch (IOException e) { /* still away */ }
                }
            }
            control.close();
        }

        private void listen(Connection c) {
            String frame;
            while ((frame = c.receive(45_000)) != null) {      // the relay answers pings, so silence means the line is dead
                if (!frame.startsWith("PEER ")) continue;
                final String token = frame.substring(5);
                Thread t = new Thread(() -> {
                    try {
                        Connection peer = relay.open();
                        peer.send("ACCEPT " + token);
                        if ("OK".equals(peer.receive(25_000))) onPeer.accept(peer);
                        else peer.close();
                    } catch (IOException e) {
                        // that joiner will be told the host did not answer
                    }
                }, "mulligan-relay-peer");
                t.setDaemon(true);
                t.start();
            }
        }

        private void ping() {
            while (!closed) {
                try { Thread.sleep(15_000); } catch (InterruptedException e) { return; }
                control.send("PING");
            }
        }

        @Override public void close() {
            closed = true;
            control.close();
        }
    }

    /** Registers a table. {@code onPeer} is called with a ready connection for every joiner. */
    public static Hosting host(String relayAddress, Consumer<Connection> onPeer) throws IOException {
        return host(relayAddress, onPeer, false);
    }

    /** Asks the relay for the join code of a free server table. */
    public static String findServerTable(String relayAddress) throws IOException {
        Connection c = Address.parse(relayAddress, Protocol.DEFAULT_RELAY_PORT).open();
        c.send("FIND");
        String answer = c.receive(10_000);
        c.close();
        if (answer != null && answer.startsWith("CODE ")) return answer.substring(5).strip();
        throw new IOException(answer != null && answer.startsWith("NO ") ? answer.substring(3) : "The server did not answer.");
    }

    /** @param dedicated true for a table that runs on the server with no player hosting */
    public static Hosting host(String relayAddress, Consumer<Connection> onPeer, boolean dedicated) throws IOException {
        Hosting h = new Hosting(Address.parse(relayAddress, Protocol.DEFAULT_RELAY_PORT), onPeer, dedicated);
        h.register();
        Thread l = new Thread(h::run, "mulligan-relay-control");
        l.setDaemon(true);
        l.start();
        Thread p = new Thread(h::ping, "mulligan-relay-ping");
        p.setDaemon(true);
        p.start();
        return h;
    }
}
