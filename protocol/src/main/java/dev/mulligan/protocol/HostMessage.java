package dev.mulligan.protocol;

import java.util.List;

/** Everything a game host may send to a client. All views are already redacted per seat. */
public sealed interface HostMessage {

    record Welcome(int protocolVersion, String engineVersion, String rulesDataHash,
                   String resumeToken) implements HostMessage {}

    record Rejected(Reason reason, String detail) implements HostMessage {
        public enum Reason { PROTOCOL_MISMATCH, ENGINE_MISMATCH, RULES_DATA_MISMATCH, TABLE_FULL, BANNED }
    }

    /** Pre-game lobby state: seats, who is human or AI, format, readiness. */
    record TableState(String formatId, List<View.Seat> seats, boolean started) implements HostMessage {}

    /** Result of a deck submission, including cards the engine cannot play yet. */
    record DeckResult(boolean accepted, List<String> problems, List<String> unsupportedCards)
            implements HostMessage {}

    /** Full state for one viewer. Sent at game start, on reconnect and on request. */
    record Snapshot(long revision, View.Game game) implements HostMessage {}

    /**
     * Incremental update. {@code baseRevision} must equal the client's current revision,
     * otherwise the client asks for a snapshot.
     */
    record Delta(long baseRevision, long revision, List<View.Change> changes) implements HostMessage {}

    /** The engine needs a decision from this client. */
    record PromptMsg(View.Prompt prompt) implements HostMessage {}

    /** Prompt was answered, timed out or became irrelevant. */
    record PromptClosed(long promptId) implements HostMessage {}

    /** Things worth animating or logging. Purely cosmetic; state arrives via Snapshot and Delta. */
    record Event(View.GameEvent event) implements HostMessage {}

    record ChatMsg(int seat, String text) implements HostMessage {}

    record GameOver(List<Integer> winningSeats, String reason) implements HostMessage {}

    // ---- the messages the first online version actually sends --------------------------------

    /** One seat at a table that has not started yet. */
    record LobbySeat(int seat, String name, SeatKind kind, String deckName, boolean ready) {}

    enum SeatKind { HOST, REMOTE, OPEN, AI, CLOSED }

    /** The table before the game: who sits where and whether they have a deck. */
    record Lobby(String format, List<LobbySeat> seats, int yourSeat, String notice) implements HostMessage {}

    /**
     * Everything one seat needs to draw the table, sent whenever it changes.
     *
     * @param prompt the decision this seat owes, or null
     * @param log    most recent game log lines, oldest first
     */
    record Table(long revision, View.Game game, View.Prompt prompt, List<String> log, boolean finished,
                 String result, List<String> seatNames) implements HostMessage {}

    /** Text-rendering data for card keys this client has not been sent before. */
    record Cards(List<View.CardInfo> cards) implements HostMessage {}

    /** The host is closing the table, or this client was turned away. */
    record Goodbye(String reason) implements HostMessage {}

    /** On a server table: whether this player is the one who sets the table up and starts the game. */
    record Role(boolean owner) implements HostMessage {}

    /** Sent once on being seated: the secret that lets this player take the seat back after a dropped connection. */
    record Ticket(String ticket) implements HostMessage {}
}
