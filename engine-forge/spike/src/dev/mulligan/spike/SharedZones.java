package dev.mulligan.spike;

import forge.deck.Deck;
import forge.deck.io.DeckSerializer;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.zone.PlayerZone;
import forge.game.zone.ZoneType;
import forge.player.GamePlayerUtil;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

/**
 * M0 check 4 (Dandan): can two players share one library and one graveyard?
 *
 * <p>Experiment: after the game object exists but before it starts, point player 2's
 * library and graveyard entries at player 1's zone objects. Player 1 brings the whole
 * shared deck, player 2 brings nothing. Then let two AIs play and watch for errors.
 * Uses reflection on a private field, so a real implementation needs a small engine patch.
 *
 * <pre>SharedZones &lt;forgeDir&gt; &lt;games&gt; &lt;sharedDeck.dck&gt; &lt;empty.dck&gt;</pre>
 */
public final class SharedZones {
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        Headless.boot(Path.of(args[0]));
        int games = Integer.parseInt(args[1]);
        GameRules rules = new GameRules(GameType.Constructed);
        rules.setAppliedVariants(EnumSet.of(GameType.Constructed));
        List<RegisteredPlayer> players = new ArrayList<>();
        for (int i = 2; i < 4; i++) {
            Deck d = DeckSerializer.fromFile(new File(args[i]));
            RegisteredPlayer rp = new RegisteredPlayer(d);
            rp.setPlayer(GamePlayerUtil.createAiPlayer("AI " + (i - 1), i - 2));
            players.add(rp);
        }
        Field zonesField = Player.class.getDeclaredField("zones");
        zonesField.setAccessible(true);
        int ok = 0;
        for (int g = 0; g < games; g++) {
            Match match = new Match(rules, players, "dandan");
            Game game = match.createGame();
            game.setNoGUIUser();
            Player p1 = game.getPlayers().get(0), p2 = game.getPlayers().get(1);
            Map<ZoneType, PlayerZone> z1 = (Map<ZoneType, PlayerZone>) zonesField.get(p1);
            Map<ZoneType, PlayerZone> z2 = (Map<ZoneType, PlayerZone>) zonesField.get(p2);
            z2.put(ZoneType.Library, z1.get(ZoneType.Library));
            z2.put(ZoneType.Graveyard, z1.get(ZoneType.Graveyard));
            long t = System.nanoTime();
            try {
                match.startGame(game);
            } catch (Throwable e) {
                System.out.println("game " + (g + 1) + " FAILED: " + e);
                e.printStackTrace(System.out);
                continue;
            }
            boolean sameLib = p1.getZone(ZoneType.Library) == p2.getZone(ZoneType.Library);
            int p2Played = 0;
            for (Card c : game.getCardsInGame()) if (c.getController() == p2 && c.getZone() != null && c.getZone().is(ZoneType.Battlefield)) p2Played++;
            String winner = game.getOutcome() == null ? "?" : game.getOutcome().isDraw() ? "draw" : game.getOutcome().getWinningLobbyPlayer().getName();
            System.out.println("game " + (g + 1) + ": " + (System.nanoTime() - t) / 1_000_000 + " ms, turns " + game.getPhaseHandler().getTurn()
                    + ", winner " + winner + ", shared library " + sameLib + ", library left " + p1.getZone(ZoneType.Library).size()
                    + ", shared graveyard size " + p2.getZone(ZoneType.Graveyard).size()
                    + ", life " + p1.getLife() + "/" + p2.getLife() + ", permanents P2 controls " + p2Played);
            ok++;
        }
        System.out.println(ok + " of " + games + " games completed");
        System.exit(0);
    }
}
