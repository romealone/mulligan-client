package dev.mulligan.forge;

import dev.mulligan.engineapi.ObjectBudget;
import dev.mulligan.engineapi.TokenReserve;
import forge.card.GamePieceType;
import forge.game.Game;
import forge.game.GameLogEntryType;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.card.CardCopyService;
import forge.game.event.GameEvent;
import forge.game.event.GameEventPlayerPriority;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Keeps a game inside its object limit, however many tokens an effect asks for.
 *
 * <p>The patched Forge class {@code TokenEffectBase} asks {@link #grant} how many tokens it
 * may really create. Whatever does not fit goes into the {@link TokenReserve}: a number, not
 * objects. Each time a player is about to receive priority the gate looks at what happened
 * to the real tokens since last time:
 * <ul>
 *   <li>some were lost, others remain: that many come in from the reserve</li>
 *   <li>all of them went at once: the reserve of that kind goes with them (a board wipe)</li>
 * </ul>
 *
 * <p>All methods run on the game thread.
 */
public final class TokenGate {
    private static final Map<Game, TokenGate> GATES = Collections.synchronizedMap(new WeakHashMap<>());

    private final Game game;
    private final ObjectBudget budget;
    private final TokenReserve reserve = new TokenReserve();
    /** Player id + token name to a card the engine can copy when refilling. */
    private final Map<String, Card> prototypes = new HashMap<>();
    private final Map<String, Integer> lastCount = new HashMap<>();
    private boolean refilling;

    private TokenGate(Game game, ObjectBudget budget) {
        this.game = game;
        this.budget = budget;
    }

    /** Puts a game under an object limit. Call once, before the game starts. */
    public static TokenGate install(Game game, ObjectBudget budget) {
        TokenGate gate = new TokenGate(game, budget);
        GATES.put(game, gate);
        game.subscribeToEvents(gate);
        return gate;
    }

    static TokenGate of(Game game) { return GATES.get(game); }

    ObjectBudget budget() { return budget; }

    /** Everything in reserve; the seat number of each entry is the player's engine id. */
    List<TokenReserve.Entry> reserved() { return reserve.entries(); }

    private static String key(Player p, String tokenName) { return p.getId() + "|" + tokenName; }

    /**
     * Called by the patched Forge token code: how many of {@code requested} tokens may be
     * created for this player right now. The remainder is put in reserve.
     */
    public static int grant(Player controller, Card prototype, int requested) {
        TokenGate gate = controller == null ? null : GATES.get(controller.getGame());
        if (gate == null || requested <= 0 || prototype == null) return requested;
        return gate.grantHere(controller, prototype, requested);
    }

    private int grantHere(Player controller, Card prototype, int requested) {
        int mine = controller.getCardsIn(ZoneType.Battlefield).size();
        int all = game.getCardsIn(ZoneType.Battlefield).size();
        int allowed = budget.grant(requested, mine, all);
        if (allowed < requested) {
            String name = prototype.getName();
            reserve.deposit(controller.getId(), name, (long) requested - allowed);
            prototypes.put(key(controller, name), prototype);
            // Count as if these were already here, so the reserve is not drained again at once.
            lastCount.put(key(controller, name), count(controller, name) + allowed);
            game.getGameLog().add(GameLogEntryType.INFORMATION, "Table limit: " + controller.getName() + " gets " + allowed
                    + " of " + requested + " " + name + " now; " + reserve.held(controller.getId(), name) + " wait in reserve.");
        }
        return allowed;
    }

    private static int count(Player p, String tokenName) {
        int n = 0;
        for (Card c : p.getCardsIn(ZoneType.Battlefield)) if (c.isToken() && tokenName.equals(c.getName())) n++;
        return n;
    }

    @com.google.common.eventbus.Subscribe
    public void on(GameEvent event) {
        if (!(event instanceof GameEventPlayerPriority) || refilling || reserve.entries().isEmpty()) return;
        refilling = true;
        try {
            settle();
        } catch (RuntimeException e) {
            // Never let bookkeeping stop a game; the reserve simply waits for the next chance.
            e.printStackTrace();
        } finally {
            refilling = false;
        }
    }

    private void settle() {
        for (TokenReserve.Entry entry : reserve.entries()) {
            Player p = null;
            for (Player q : game.getRegisteredPlayers()) if (q.getId() == entry.seat()) p = q;
            String name = entry.tokenKey();
            if (p == null || !p.isInGame()) { reserve.clear(entry.seat(), name); continue; }
            String k = key(p, name);
            int now = count(p, name);
            int before = lastCount.getOrDefault(k, now);
            if (now < before) {
                if (now == 0 && before > 1) {
                    long gone = reserve.clear(p.getId(), name);
                    game.getGameLog().add(GameLogEntryType.INFORMATION, p.getName() + " lost every " + name + " at once; the "
                            + gone + " in reserve go with them.");
                    lastCount.remove(k);
                    continue;
                }
                int room = budget.grant(Long.MAX_VALUE, p.getCardsIn(ZoneType.Battlefield).size(), game.getCardsIn(ZoneType.Battlefield).size());
                int add = reserve.withdraw(p.getId(), name, Math.min(before - now, room));
                Card prototype = prototypes.get(k);
                if (add > 0 && prototype != null) {
                    long timestamp = game.getNextTimestamp();
                    for (int i = 0; i < add; i++) {
                        Card tok = new CardCopyService(prototype).copyCard(true);
                        tok.setOwner(p);
                        tok.setGameTimestamp(timestamp);
                        tok.setGamePieceType(GamePieceType.TOKEN);
                        game.getAction().moveToPlay(tok, p, null, AbilityKey.newMap());
                    }
                    game.getGameLog().add(GameLogEntryType.INFORMATION, add + " " + name + " come in from " + p.getName()
                            + "'s reserve; " + reserve.held(p.getId(), name) + " left.");
                    now = count(p, name);
                }
            }
            lastCount.put(k, now);
        }
    }
}
