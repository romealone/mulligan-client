package dev.mulligan.forge;

import dev.mulligan.engineapi.ObjectBudget;
import forge.deck.Deck;
import forge.deck.io.DeckSerializer;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.event.GameEvent;
import forge.game.event.GameEventTurnBegan;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.player.GamePlayerUtil;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Runs the token limit against the real engine: in an AI game, one player's effect asks for
 * a billion tokens on turn 3. Prints how many were created, how long it took, what is in
 * reserve, and how the reserve moves over the following turns.
 *
 * <pre>TokenLimitCheck &lt;forgeDir&gt; &lt;dataDir&gt; &lt;perPlayerLimit&gt; &lt;turns&gt; &lt;deck1&gt; &lt;deck2&gt;</pre>
 */
public final class TokenLimitCheck {
    /**
     * For automated screenshots only: on turn 2 the first player's effect asks for a billion
     * tokens, so the limit and the reserve can be seen in the window.
     */
    static void injectOnTurnTwo(Game game) {
        game.subscribeToEvents(new Object() {
            boolean done;
            @com.google.common.eventbus.Subscribe
            public void on(GameEvent e) {
                if (done || !(e instanceof GameEventTurnBegan t) || t.turnNumber() < 2) return;
                done = true;
                Player p = game.getPlayers().get(0);
                List<Card> any = new ArrayList<>(p.getCardsIn(ZoneType.Battlefield));
                any.addAll(p.getCardsIn(ZoneType.Hand));
                if (any.isEmpty()) return;
                SpellAbility sa = AbilityFactory.getAbility("DB$ Token | TokenAmount$ 1000000000 | TokenScript$ g_1_1_saproling | TokenOwner$ You", any.get(0));
                sa.setActivatingPlayer(p);
                AbilityUtils.resolve(sa);
            }
        });
    }

    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        int limit = Integer.parseInt(args[2]);
        int turns = Integer.parseInt(args[3]);
        GameRules rules = new GameRules(GameType.Constructed);
        rules.setAppliedVariants(EnumSet.of(GameType.Constructed));
        List<RegisteredPlayer> players = new ArrayList<>();
        for (int i = 4; i < args.length; i++) {
            Deck d = DeckSerializer.fromFile(new File(args[i]));
            RegisteredPlayer rp = new RegisteredPlayer(d);
            rp.setPlayer(GamePlayerUtil.createAiPlayer("AI " + (i - 3), i - 4));
            players.add(rp);
        }
        Match match = new Match(rules, players, "token-limit");
        Game game = match.createGame();
        game.setNoGUIUser();
        TokenGate gate = TokenGate.install(game, new ObjectBudget(limit, limit * 4));
        game.subscribeToEvents(new Object() {
            boolean done;
            @com.google.common.eventbus.Subscribe
            public void on(GameEvent e) {
                if (!(e instanceof GameEventTurnBegan t)) return;
                Player p = game.getPlayers().get(0);
                System.out.println("turn " + t.turnNumber() + ": " + p.getName() + " controls "
                        + p.getCardsIn(ZoneType.Battlefield).size() + " permanents, reserve " + gate.reserved());
                if (done && (t.turnNumber() == 4 || t.turnNumber() == 5)) {
                    // Turn 4: ten tokens die one way or another. Turn 5: a board wipe.
                    List<Card> tokens = new ArrayList<>();
                    for (Card c : p.getCardsIn(ZoneType.Battlefield)) if (c.isToken()) tokens.add(c);
                    int kill = t.turnNumber() == 4 ? Math.min(10, tokens.size()) : tokens.size();
                    for (int i = 0; i < kill; i++) game.getAction().exile(tokens.get(i), null, forge.game.ability.AbilityKey.newMap());
                    System.out.println("  removed " + kill + " tokens; now " + p.getCardsIn(ZoneType.Battlefield).size() + " permanents");
                }
                if (done || t.turnNumber() != 3) return;
                done = true;
                for (Player q : game.getPlayers()) q.setLife(1_000_000, null);     // keep the game going so the reserve can be watched
                Card host = p.getCardsIn(ZoneType.Battlefield).isEmpty() ? p.getCardsIn(ZoneType.Hand).get(0) : p.getCardsIn(ZoneType.Battlefield).get(0);
                SpellAbility sa = AbilityFactory.getAbility("DB$ Token | TokenAmount$ 1000000000 | TokenScript$ g_1_1_saproling | TokenOwner$ You", host);
                sa.setActivatingPlayer(p);
                long t0 = System.nanoTime();
                AbilityUtils.resolve(sa);
                System.out.println("asked for 1,000,000,000 tokens: " + (System.nanoTime() - t0) / 1_000_000 + " ms, now "
                        + p.getCardsIn(ZoneType.Battlefield).size() + " permanents, reserve " + gate.reserved());
            }
        });
        long t0 = System.nanoTime();
        Thread t = new Thread(() -> {
            try { match.startGame(game); } catch (Throwable e) { System.out.println("GAME THREAD FAILED: " + e); e.printStackTrace(System.out); }
        }, "token-limit-game");
        t.setDaemon(true);
        t.start();
        while (t.isAlive() && game.getPhaseHandler().getTurn() <= turns && (System.nanoTime() - t0) / 1_000_000_000L < 150) Thread.sleep(200);
        System.out.println("stopped at turn " + game.getPhaseHandler().getTurn() + " after " + (System.nanoTime() - t0) / 1_000_000_000L
                + " s, game over: " + game.isGameOver() + ", reserve " + gate.reserved());
        if (game.isGameOver() && game.getOutcome() != null) System.out.println("outcome: " + (game.getOutcome().isDraw() ? "draw" : game.getOutcome().getWinningLobbyPlayer().getName() + " won"));
        for (forge.game.GameLogEntry e : game.getGameLog().getAllEntries()) {
            String m = e.message();
            if (m.contains("reserve") || m.contains("Table limit")) System.out.println("  log: " + m);
        }
        System.exit(0);
    }
}
