package dev.mulligan.protocol;

import java.util.List;

/** Everything a client may send to a game host. Clients send intents, never state. */
public sealed interface ClientMessage {

    /** First message on a connection. The host answers with Welcome or Rejected. */
    record Hello(int protocolVersion, String engineVersion, String rulesDataHash,
                 String displayName, String resumeToken) implements ClientMessage {}

    /** Take a seat at the table (or spectate when seat is -1). */
    record JoinTable(int seat) implements ClientMessage {}

    /** Submit a deck as plain decklist text; the host parses, validates and resolves it. */
    record SubmitDeck(String formatId, String decklistText) implements ClientMessage {}

    /** Ready or not ready in the pre-game lobby. */
    record SetReady(boolean ready) implements ClientMessage {}

    /** Answer to a {@link View.Prompt}. Indexes refer to the prompt's choice list. */
    record Respond(long promptId, List<Integer> chosen, long number) implements ClientMessage {}

    /** Standing instruction such as "pass priority until end of turn". */
    record SetAutoPass(View.AutoPass mode) implements ClientMessage {}

    /** The steps this player wants to be stopped in, as "seat:STEP" (whose turn, which step). See {@link Stops}. */
    record SetStops(List<String> stops) implements ClientMessage {}

    record Concede() implements ClientMessage {}

    record Chat(String text) implements ClientMessage {}

    /** First message from a thin client: it renders what it is sent and needs no rules data. */
    record Join(int protocolVersion, String displayName) implements ClientMessage {}

    /** The deck this player will play, as decklist text. */
    record Deck(String deckName, String decklistText) implements ClientMessage {}

    /** Table owner on a server table, before the game: choose the format and the number of seats. */
    record Configure(String format, int seats) implements ClientMessage {}

    /** Table owner on a server table, before the game: make a seat OPEN, AI (with a deck) or CLOSED. */
    record SeatChange(int seat, HostMessage.SeatKind kind, String deckName, String decklistText) implements ClientMessage {}

    /** Table owner on a server table: start the game. */
    record Start() implements ClientMessage {}

    /** First message of a player coming back to a game in progress after losing the connection. */
    record Rejoin(int protocolVersion, String ticket) implements ClientMessage {}

    /** Client fell behind or reconnected and needs a full snapshot. */
    record RequestSnapshot() implements ClientMessage {}
}
