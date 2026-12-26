package dev.mulligan.spike;

import forge.deck.Deck;
import forge.deck.io.DeckSerializer;
import forge.game.GameType;
import forge.game.GameView;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.HostedMatch;
import forge.player.GamePlayerUtil;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * M0 check 2: one human seat against Forge AI, with every decision routed through a
 * {@link Decider}.
 *
 * <pre>Play &lt;forgeDir&gt; &lt;console|auto|autov&gt; &lt;seed&gt; &lt;GameType&gt; &lt;yourDeck.dck&gt; &lt;aiDeck.dck&gt; [more AI decks]</pre>
 */
public final class Play {
    public static void main(String[] args) throws Exception {
        String mode = args[1];
        long seed = Long.parseLong(args[2]);
        ExecutorService ui = Headless.newUiThread();
        System.out.println("Loading cards...");
        long t0 = System.nanoTime();
        Headless.boot(Path.of(args[0]), ui);
        System.out.println("Ready in " + (System.nanoTime() - t0) / 1_000_000 + " ms.");
        GameType type = GameType.valueOf(args[3]);   // after boot: the enum needs Forge's localizer

        Decider decider = mode.equals("console") ? new Decider.Console() : new Decider.Auto(seed, mode.equals("autov"));
        SeatGui gui = new SeatGui(decider, ui, mode.equals("console"));

        List<RegisteredPlayer> players = new ArrayList<>();
        RegisteredPlayer human = null;
        for (int i = 4; i < args.length; i++) {
            Deck d = DeckSerializer.fromFile(new File(args[i]));
            if (d == null) throw new IllegalArgumentException("cannot read deck " + args[i]);
            RegisteredPlayer rp = type == GameType.Commander ? RegisteredPlayer.forCommander(d) : new RegisteredPlayer(d);
            if (i == 4) { rp.setPlayer(GamePlayerUtil.getGuiPlayer()); human = rp; }
            else rp.setPlayer(GamePlayerUtil.createAiPlayer("AI " + (i - 4) + " (" + d.getName() + ")", i - 4));
            players.add(rp);
        }

        HostedMatch match = new HostedMatch();
        long t1 = System.nanoTime();
        match.startMatch(type, EnumSet.of(type), players, human, gui);

        long limitSec = mode.equals("console") ? 24 * 3600 : 300;
        boolean done = gui.finished.await(limitSec, TimeUnit.SECONDS);
        GameView gv = match.getGameView();
        System.out.println(Board.render(gv, null));
        System.out.println(done ? "Game over. Winner: " + gv.getWinningPlayerName() : "TIMED OUT after " + limitSec + " s");
        System.out.println("game time " + (System.nanoTime() - t1) / 1_000_000 + " ms, turns " + gv.getTurn()
                + ", input prompts " + gui.inputPrompts
                + (decider instanceof Decider.Auto a ? ", total decisions " + a.prompts : "")
                + ", heap " + Headless.usedMb() + " MB");
        System.exit(done ? 0 : 2);
    }
}
