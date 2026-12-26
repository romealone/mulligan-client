package dev.mulligan.host;

import dev.mulligan.protocol.ClientMessage;
import dev.mulligan.protocol.HostMessage;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * One client connection as the host sees it. Implementations: in-memory (solo play, tests),
 * direct WebSocket, and relayed WebSocket through the lobby server. The host does not care
 * which one it has.
 */
public interface Transport {

    void send(HostMessage message);

    /** Blocks until the client sends something. Returns null once the connection is closed. */
    ClientMessage receive() throws InterruptedException;

    void close();

    /** Both ends of an in-process connection. Solo play uses this: no sockets, no encoding. */
    final class InMemory implements Transport {
        private static final Object CLOSED = new Object();
        private final BlockingQueue<Object> toHost = new LinkedBlockingQueue<>();
        private final BlockingQueue<Object> toClient = new LinkedBlockingQueue<>();

        @Override public void send(HostMessage message) { toClient.add(message); }

        @Override public ClientMessage receive() throws InterruptedException {
            Object o = toHost.take();
            return o == CLOSED ? null : (ClientMessage) o;
        }

        @Override public void close() {
            toHost.add(CLOSED);
            toClient.add(CLOSED);
        }

        /** Client side: send an intent to the host. */
        public void clientSend(ClientMessage message) { toHost.add(message); }

        /** Client side: next message from the host, or null once closed. */
        public HostMessage clientReceive() throws InterruptedException {
            Object o = toClient.take();
            return o == CLOSED ? null : (HostMessage) o;
        }
    }
}
