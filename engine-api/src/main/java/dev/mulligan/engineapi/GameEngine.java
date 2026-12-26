package dev.mulligan.engineapi;

import dev.mulligan.deckio.Deck;
import dev.mulligan.protocol.View;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The only door between this project and a rules engine.
 *
 * <p>The first implementation wraps Forge ({@code engine-forge}). Nothing outside that
 * module may import engine classes, which keeps a future engine swap, or a fork with
 * patches, contained to one module.
 *
 * <p>Threading: an engine runs each match on its own thread. When it needs a decision it
 * calls {@link DecisionHandler#decide} and waits on the returned future. AI seats are
 * decided inside the engine and never reach the handler.
 */
public interface GameEngine {

    /** Engine name and version, for example {@code forge-2.0.x}. Compared in the handshake. */
    String engineVersion();

    /** Hash of card scripts and format data. Players must match to share a table. */
    String rulesDataHash();

    /** Card names in this deck that the engine cannot play. Shown at import time. */
    List<String> unsupportedCards(Deck deck);

    /** Starts a match and returns a handle to it. */
    Match start(MatchConfig config, DecisionHandler decisions, Listener listener);

    record SeatConfig(int seat, String displayName, boolean ai, String aiProfile, Deck deck) {}

    /**
     * @param formatId     for example {@code commander}; selects game rules such as life total
     * @param objectBudget cap on game objects, see {@link ObjectBudget}
     * @param seed         random seed, recorded so a game can be replayed for debugging
     */
    record MatchConfig(String formatId, List<SeatConfig> seats, ObjectBudget objectBudget, long seed) {}

    /** Asks a human seat for a decision. Complete the future with the answer. */
    interface DecisionHandler {
        CompletableFuture<Decision> decide(View.Prompt prompt);
    }

    record Decision(List<Integer> chosen, long number) {}

    /** Engine-to-host notifications. Called on the match thread; must not block. */
    interface Listener {
        /** State changed; the host should pull fresh views when it next flushes. */
        void onStateChanged();
        void onEvent(View.GameEvent event);
        void onGameOver(List<Integer> winningSeats, String reason);
    }

    interface Match {
        /** Current state as one seat may see it. Seat -1 is a spectator. */
        View.Game viewFor(int seat);
        void concede(int seat);
        void abort();
    }
}
