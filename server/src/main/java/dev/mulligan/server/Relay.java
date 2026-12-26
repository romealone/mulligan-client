package dev.mulligan.server;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The relay: lets players join a table by a short code when they cannot connect to the
 * host's computer directly. It has no dependencies and knows nothing about the game.
 *
 * <p>Three kinds of connection arrive, told apart by their first frame (four-byte length,
 * then UTF-8 text):
 * <ul>
 *   <li>{@code HOST <protocol> [code]}: a host registering a table, optionally asking for the
 *       code it had before a dropped connection (granted if free). Answer {@code CODE <code>}. The
 *       connection stays open; the relay sends {@code PEER <token>} for every joiner, and the
 *       host sends {@code PING} now and then. When it closes, the code stops working.</li>
 *   <li>{@code FIND}: a player asking for a free server table (a host that registered with
 *       the word {@code DEDICATED}). Answer {@code CODE <code>}; the player then joins it.</li>
 *   <li>{@code JOIN <code>}: a player joining. Waits for the host to pick the token up.</li>
 *   <li>{@code ACCEPT <token>}: the host's new connection for one joiner.</li>
 * </ul>
 * Once a JOIN and its ACCEPT have met, both get {@code OK} and from then on every byte from
 * one is copied to the other untouched.
 *
 * <p>What passes through after pairing is encrypted between the players' computers, so the
 * relay cannot read it. It stores nothing and logs only codes and open, join and close.
 */
public final class Relay implements AutoCloseable {

    /** Ceilings that keep one misbehaving visitor from hurting the box. */
    public record Limits(int maxTables, int maxJoinersPerTable, int maxConnections, int handshakeMillis,
                         int pairMillis, int hostSilenceMillis, int bytesPerSecond, int badCodesPerMinute) {
        public static Limits defaults() { return new Limits(200, 8, 2000, 10_000, 15_000, 90_000, 512 * 1024, 20); }
    }

    private static final String CODE_LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";   // no I, L, O, 0, 1
    public static final int CODE_LENGTH = 6;
    private static final int MAX_HANDSHAKE_BYTES = 256;

    private static final class Table {
        final String code;
        final Socket control;
        final DataOutputStream out;
        final AtomicInteger joiners = new AtomicInteger();
        boolean dedicated;
        long claimedUntil;
        Table(String code, Socket control, DataOutputStream out) { this.code = code; this.control = control; this.out = out; }
    }

    private final ServerSocket server;
    private final Limits limits;
    private final boolean quiet;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Table> tables = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Socket>> waiting = new ConcurrentHashMap<>();
    private final Map<String, int[]> badCodes = new ConcurrentHashMap<>();      // address -> {minute, count}
    private final AtomicInteger connections = new AtomicInteger();
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "relay");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean closed;

    public Relay(int port, Limits limits, boolean quiet) throws IOException {
        this.server = new ServerSocket(port);
        this.limits = limits;
        this.quiet = quiet;
        Thread t = new Thread(this::accept, "relay-accept");
        t.setDaemon(true);
        t.start();
    }

    public int port() { return server.getLocalPort(); }
    public int tables() { return tables.size(); }
    public int connections() { return connections.get(); }

    private void accept() {
        while (!closed) {
            try {
                Socket s = server.accept();
                if (connections.get() >= limits.maxConnections()) { s.close(); continue; }
                connections.incrementAndGet();
                pool.execute(() -> {
                    boolean keep = false;
                    try { keep = greet(s); }
                    catch (IOException | RuntimeException e) { /* a visitor that hung up or sent rubbish */ }
                    finally { if (!keep) { quietClose(s); connections.decrementAndGet(); } }
                });
            } catch (IOException e) {
                if (closed) return;
            }
        }
    }

    /** @return true if the socket has been handed on and must stay open */
    private boolean greet(Socket s) throws IOException {
        s.setTcpNoDelay(true);
        s.setKeepAlive(true);
        s.setSoTimeout(limits.handshakeMillis());
        DataInputStream in = new DataInputStream(s.getInputStream());
        DataOutputStream out = new DataOutputStream(s.getOutputStream());
        String[] hello = readFrame(in).split(" ", 2);
        String arg = hello.length > 1 ? hello[1].strip() : "";
        switch (hello[0]) {
            case "HOST" -> {
                String wanted = "";
                boolean dedicated = false;
                String[] parts = arg.toUpperCase().split(" +");
                for (int i = 1; i < parts.length; i++) {
                    if (parts[i].equals("DEDICATED")) dedicated = true; else wanted = parts[i];
                }
                host(s, in, out, wanted, dedicated);
                return false;
            }
            case "FIND" -> {
                long now = System.currentTimeMillis();
                String found = null;
                synchronized (this) {
                    for (Table t : tables.values()) {
                        if (t.dedicated && t.joiners.get() == 0 && t.claimedUntil < now) { t.claimedUntil = now + 20_000; found = t.code; break; }
                    }
                }
                writeFrame(out, found != null ? "CODE " + found : "NO No free table on the server right now. Try again in a minute, or host on this computer.");
                return false;
            }
            case "JOIN" -> { return join(s, out, arg.toUpperCase()); }
            case "ACCEPT" -> {
                CompletableFuture<Socket> f = waiting.remove(arg);
                if (f == null) { writeFrame(out, "NO That player is no longer waiting."); return false; }
                f.complete(s);
                return true;                                  // the joiner's thread owns both sockets now
            }
            default -> { return false; }
        }
    }

    private void host(Socket s, DataInputStream in, DataOutputStream out, String wanted, boolean dedicated) throws IOException {
        if (tables.size() >= limits.maxTables()) { writeFrame(out, "NO The server is full. Try again later."); return; }
        Table t = null;
        if (wanted.length() == CODE_LENGTH && wanted.chars().allMatch(ch -> CODE_LETTERS.indexOf(ch) >= 0)) {
            Table again = new Table(wanted, s, out);            // a host returning after a blip keeps its code if nobody has it
            if (tables.putIfAbsent(wanted, again) == null) t = again;
        }
        if (t == null) do { t = new Table(newCode(), s, out); } while (tables.putIfAbsent(t.code, t) != null);
        t.dedicated = dedicated;
        log((dedicated ? "server table " : "table ") + t.code + " opened (" + tables.size() + " open)");
        try {
            synchronized (t) { writeFrame(out, "CODE " + t.code); }
            s.setSoTimeout(limits.hostSilenceMillis());
            while (!closed) {                                // pings; ends when the host goes away or falls silent
                readFrame(in);
                synchronized (t) { writeFrame(out, "PONG"); }
            }
        } catch (IOException e) {
            // host gone
        } finally {
            tables.remove(t.code, t);
            log("table " + t.code + " closed (" + tables.size() + " open)");
        }
    }

    private boolean join(Socket s, DataOutputStream out, String code) throws IOException {
        String who = s.getInetAddress().getHostAddress();
        if (tooManyBadCodes(who, false)) { writeFrame(out, "NO Too many wrong codes. Wait a minute and try again."); return false; }
        Table t = tables.get(code);
        if (t == null) {
            tooManyBadCodes(who, true);
            try { Thread.sleep(400); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            writeFrame(out, "NO No open table has that code. Check it with the host.");
            return false;
        }
        if (t.joiners.incrementAndGet() > limits.maxJoinersPerTable()) {
            t.joiners.decrementAndGet();
            writeFrame(out, "NO That table has too many connections.");
            return false;
        }
        Socket hostSide = null;
        try {
            String token = newToken();
            CompletableFuture<Socket> f = new CompletableFuture<>();
            waiting.put(token, f);
            try {
                synchronized (t) { writeFrame(t.out, "PEER " + token); }
                hostSide = f.get(limits.pairMillis(), TimeUnit.MILLISECONDS);
            } catch (IOException | TimeoutException | ExecutionException e) {
                writeFrame(out, "NO The host did not answer. Ask them to check their table is still open.");
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } finally {
                waiting.remove(token);
            }
            connections.decrementAndGet();                    // the pair counts as one from here on
            writeFrame(new DataOutputStream(hostSide.getOutputStream()), "OK");
            writeFrame(out, "OK");
            s.setSoTimeout(0);
            hostSide.setSoTimeout(0);
            log("table " + t.code + " joined");
            final Socket a = s, b = hostSide;
            pool.execute(() -> copy(b, a));
            copy(a, b);
            return false;                                     // copy() closed both; caller releases the count
        } catch (IOException e) {
            quietClose(hostSide);
            return false;
        } finally {
            t.joiners.decrementAndGet();
        }
    }

    /** Copies one direction until either side ends, then closes both. Slows a flood down. */
    private void copy(Socket from, Socket to) {
        byte[] buf = new byte[16 * 1024];
        long windowStart = System.currentTimeMillis();
        int inWindow = 0;
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
                out.flush();
                inWindow += n;
                long now = System.currentTimeMillis();
                if (now - windowStart >= 1000) { windowStart = now; inWindow = 0; }
                else if (inWindow > limits.bytesPerSecond()) {
                    Thread.sleep(1000 - (now - windowStart));
                    windowStart = System.currentTimeMillis();
                    inWindow = 0;
                }
            }
        } catch (IOException e) {
            // one side went away
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            quietClose(from);
            quietClose(to);
        }
    }

    private boolean tooManyBadCodes(String who, boolean count) {
        int minute = (int) (System.currentTimeMillis() / 60_000);
        int[] entry = badCodes.compute(who, (k, v) -> v == null || v[0] != minute ? new int[]{minute, 0} : v);
        synchronized (entry) {
            if (count) entry[1]++;
            if (badCodes.size() > 10_000) badCodes.clear();
            return entry[1] >= limits.badCodesPerMinute();
        }
    }

    private String newCode() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < CODE_LENGTH; i++) sb.append(CODE_LETTERS.charAt(random.nextInt(CODE_LETTERS.length())));
        return sb.toString();
    }

    private String newToken() {
        byte[] b = new byte[16];
        random.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private static String readFrame(DataInputStream in) throws IOException {
        int len;
        try { len = in.readInt(); } catch (SocketTimeoutException e) { throw new IOException("silent"); }
        if (len < 0 || len > MAX_HANDSHAKE_BYTES) throw new IOException("bad frame");
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeFrame(DataOutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
        out.flush();
    }

    private static void quietClose(Socket s) {
        if (s == null) return;
        try { s.close(); } catch (IOException e) { /* already closed */ }
    }

    private void log(String line) {
        if (!quiet) System.out.println(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")) + "  " + line);
    }

    @Override public void close() {
        closed = true;
        try { server.close(); } catch (IOException e) { /* already closed */ }
        for (Table t : tables.values()) quietClose(t.control);
        pool.shutdownNow();
    }

    /** Runs the relay until the process is stopped. Port from the first argument or MULLIGAN_RELAY_PORT, else 47101. */
    public static void main(String[] args) throws IOException, InterruptedException {
        int port = 47101;
        String env = System.getenv("MULLIGAN_RELAY_PORT");
        if (args.length > 0) port = Integer.parseInt(args[0]);
        else if (env != null && !env.isBlank()) port = Integer.parseInt(env.strip());
        Limits d = Limits.defaults();
        Limits limits = new Limits(intEnv("MULLIGAN_MAX_TABLES", d.maxTables()), d.maxJoinersPerTable(),
                intEnv("MULLIGAN_MAX_CONNECTIONS", d.maxConnections()), d.handshakeMillis(), d.pairMillis(),
                d.hostSilenceMillis(), d.bytesPerSecond(), d.badCodesPerMinute());
        Relay relay = new Relay(port, limits, false);
        relay.log("Mulligan relay listening on port " + relay.port() + " (up to " + limits.maxTables() + " tables)");
        Thread.currentThread().join();
    }

    private static int intEnv(String name, int fallback) {
        String v = System.getenv(name);
        try { return v == null || v.isBlank() ? fallback : Integer.parseInt(v.strip()); } catch (NumberFormatException e) { return fallback; }
    }
}
