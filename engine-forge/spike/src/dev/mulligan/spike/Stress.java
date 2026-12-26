package dev.mulligan.spike;

import forge.deck.Deck;
import forge.deck.io.DeckSerializer;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.player.RegisteredPlayer;
import forge.item.IPaperCard;
import forge.model.FModel;
import forge.player.GamePlayerUtil;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * M0 check 3: how the engine and its AI cope with very wide boards.
 *
 * <p>Each AI starts with N vanilla 2/2 creatures on the battlefield. For engine cost a
 * vanilla creature is the same load as a token. Prints how long each of the first turns
 * takes and how much heap is in use.
 *
 * <pre>Stress &lt;forgeDir&gt; &lt;N per player&gt; &lt;turns&gt; &lt;timeLimitSec&gt; &lt;deck1&gt; &lt;deck2&gt;</pre>
 */
public final class Stress {
    public static void main(String[] args) throws Exception {
        Headless.boot(Path.of(args[0]));
        int n = Integer.parseInt(args[1]);
        int turns = Integer.parseInt(args[2]);
        int limit = Integer.parseInt(args[3]);
        IPaperCard bear = FModel.getMagicDb().getCommonCards().getCard("Grizzly Bears");
        List<IPaperCard> extra = new ArrayList<>();
        for (int i = 0; i < n; i++) extra.add(bear);

        GameRules rules = new GameRules(GameType.Constructed);
        rules.setAppliedVariants(EnumSet.of(GameType.Constructed));
        List<RegisteredPlayer> players = new ArrayList<>();
        for (int i = 4; i < args.length; i++) {
            Deck d = DeckSerializer.fromFile(new File(args[i]));
            RegisteredPlayer rp = new RegisteredPlayer(d);
            rp.setPlayer(GamePlayerUtil.createAiPlayer("AI " + (i - 3), i - 4));
            rp.addExtraCardsOnBattlefield(extra);
            players.add(rp);
        }
        Match match = new Match(rules, players, "stress");
        Game game = match.createGame();
        game.setNoGUIUser();
        long t0 = System.nanoTime();
        Thread t = new Thread(() -> match.startGame(game), "stress-game");
        t.setDaemon(true);
        t.start();

        int seen = 0;
        long last = t0;
        while (t.isAlive()) {
            Thread.sleep(50);
            int turn = game.getPhaseHandler().getTurn();
            long now = System.nanoTime();
            if (turn > seen) {
                if (seen > 0) System.out.println("N=" + n + " turn " + seen + ": " + (now - last) / 1_000_000 + " ms");
                seen = turn;
                last = now;
                if (seen > turns) break;
            }
            if ((now - t0) / 1_000_000_000L > limit) {
                System.out.println("N=" + n + " TIME LIMIT in turn " + seen + " after " + (now - last) / 1_000_000 + " ms in this turn");
                break;
            }
        }
        Runtime rt = Runtime.getRuntime();
        System.out.println("N=" + n + " permanents on battlefield: " + game.getCardsIn(forge.game.zone.ZoneType.Battlefield).size()
                + ", heap in use (no gc): " + ((rt.totalMemory() - rt.freeMemory()) >> 20) + " MB, game over: " + game.isGameOver());
        System.exit(0);
    }
}
