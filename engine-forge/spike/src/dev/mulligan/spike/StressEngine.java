package dev.mulligan.spike;

import forge.deck.Deck;
import forge.deck.io.DeckSerializer;
import forge.game.GameType;
import forge.game.GameView;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.HostedMatch;
import forge.gui.interfaces.IGuiGame;
import forge.item.IPaperCard;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.player.LobbyPlayerHuman;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * M0 check 3b: engine cost alone on wide boards, with no AI at the table. Two "human"
 * seats that only ever press the first button, each starting with N vanilla creatures.
 * Also proves two human seats can share one host process.
 *
 * <pre>StressEngine &lt;forgeDir&gt; &lt;N per player&gt; &lt;turns&gt; &lt;timeLimitSec&gt; &lt;deck1&gt; &lt;deck2&gt;</pre>
 */
public final class StressEngine {
    public static void main(String[] args) throws Exception {
        ExecutorService ui = Headless.newUiThread();
        Headless.boot(Path.of(args[0]), ui);
        int n = Integer.parseInt(args[1]);
        int turns = Integer.parseInt(args[2]);
        int limit = Integer.parseInt(args[3]);
        IPaperCard bear = FModel.getMagicDb().getCommonCards().getCard("Grizzly Bears");
        List<IPaperCard> extra = new ArrayList<>();
        for (int i = 0; i < n; i++) extra.add(bear);

        Decider passer = new Decider() {
            @Override public List<Integer> choose(String title, List<String> options, int min, int max) {
                List<Integer> out = new ArrayList<>();
                for (int i = 0; i < Math.max(min, 1) && i < options.size(); i++) out.add(i);
                return out;
            }
            @Override public long number(String title, long min, long max) { return min; }
            @Override public void info(String text) {}
        };

        List<RegisteredPlayer> players = new ArrayList<>();
        Map<RegisteredPlayer, IGuiGame> guis = new LinkedHashMap<>();
        List<SeatGui> seats = new ArrayList<>();
        for (int i = 4; i < args.length; i++) {
            Deck d = DeckSerializer.fromFile(new File(args[i]));
            RegisteredPlayer rp = new RegisteredPlayer(d);
            rp.setPlayer(i == 4 ? GamePlayerUtil.getGuiPlayer() : new LobbyPlayerHuman("Seat " + (i - 3)));
            rp.addExtraCardsOnBattlefield(extra);
            players.add(rp);
            SeatGui g = new SeatGui(passer, ui, false);
            seats.add(g);
            guis.put(rp, g);
        }
        HostedMatch match = new HostedMatch();
        long t0 = System.nanoTime();
        match.startMatch(GameType.Constructed, EnumSet.of(GameType.Constructed), players, guis);

        int seen = 0;
        long last = t0;
        long lastPrompts = 0;
        while (true) {
            Thread.sleep(20);
            GameView gv = match.getGameView();
            if (gv == null) continue;
            int turn = gv.getTurn();
            long now = System.nanoTime();
            long prompts = seats.stream().mapToLong(s -> s.inputPrompts).sum();
            if (turn > seen) {
                if (seen > 0) System.out.println("N=" + n + " turn " + seen + ": " + (now - last) / 1_000_000 + " ms for "
                        + (prompts - lastPrompts) + " priority passes");
                seen = turn; last = now; lastPrompts = prompts;
                if (seen > turns) break;
            }
            if (gv.isGameOver()) { System.out.println("N=" + n + " game over in turn " + seen); break; }
            if ((now - t0) / 1_000_000_000L > limit) {
                System.out.println("N=" + n + " TIME LIMIT in turn " + seen + ", " + (now - last) / 1_000_000 + " ms into it, "
                        + (prompts - lastPrompts) + " passes so far");
                break;
            }
        }
        Runtime rt = Runtime.getRuntime();
        System.out.println("N=" + n + " heap in use (no gc): " + ((rt.totalMemory() - rt.freeMemory()) >> 20) + " MB");
        System.exit(0);
    }
}
