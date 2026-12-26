package dev.mulligan.host;

import dev.mulligan.engineapi.GameEngine;
import dev.mulligan.protocol.ClientMessage.Hello;
import dev.mulligan.protocol.HostMessage;
import dev.mulligan.protocol.HostMessage.Rejected;
import dev.mulligan.protocol.HostMessage.Rejected.Reason;
import dev.mulligan.protocol.HostMessage.Welcome;
import dev.mulligan.protocol.Protocol;

import java.util.UUID;

/**
 * First exchange on every connection.
 *
 * <p>Clients do not run rules, so in principle only the protocol version has to match. We
 * still require the same engine version and rules data: clients use that data to show card
 * text and to pre-check decks, and a mismatch would show players text that differs from
 * what the host enforces.
 */
public final class Handshake {
    private Handshake() {}

    public static HostMessage answer(Hello hello, GameEngine engine) {
        if (hello.protocolVersion() != Protocol.VERSION) {
            return new Rejected(Reason.PROTOCOL_MISMATCH,
                    "Host speaks protocol " + Protocol.VERSION + ", client speaks " + hello.protocolVersion());
        }
        if (!engine.engineVersion().equals(hello.engineVersion())) {
            return new Rejected(Reason.ENGINE_MISMATCH,
                    "Host runs " + engine.engineVersion() + ", client has " + hello.engineVersion());
        }
        if (!engine.rulesDataHash().equals(hello.rulesDataHash())) {
            return new Rejected(Reason.RULES_DATA_MISMATCH, "Card data differs from the host's. Update both.");
        }
        String token = hello.resumeToken() != null ? hello.resumeToken() : UUID.randomUUID().toString();
        return new Welcome(Protocol.VERSION, engine.engineVersion(), engine.rulesDataHash(), token);
    }
}
