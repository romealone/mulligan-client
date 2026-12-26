package dev.mulligan.spike;

import forge.deck.Deck;
import forge.deck.io.DeckSerializer;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.player.RegisteredPlayer;
import forge.player.GamePlayerUtil;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/** M0 check 1: a full game between Forge AIs, started from our own main. */
public final class AiVsAi {
    public static void main(String[] args) {
        long t0 = System.nanoTime();
        Headless.boot(Path.of(args[0]));
        long bootMs = (System.nanoTime() - t0) / 1_000_000;
        System.out.println("boot: " + bootMs + " ms, heap after boot: " + Headless.usedMb() + " MB");

        GameType type = GameType.valueOf(args[1]);
        int games = Integer.parseInt(args[2]);
        GameRules rules = new GameRules(type);
        rules.setAppliedVariants(EnumSet.of(type));
        List<RegisteredPlayer> players = new ArrayList<>();
        for (int i = 3; i < args.length; i++) {
            Deck d = DeckSerializer.fromFile(new File(args[i]));
            RegisteredPlayer rp = type == GameType.Commander ? RegisteredPlayer.forCommander(d) : new RegisteredPlayer(d);
            rp.setPlayer(GamePlayerUtil.createAiPlayer("AI " + (i - 2) + " (" + d.getName() + ")", i - 3));
            players.add(rp);
        }
        Match match = new Match(rules, players, "spike");
        for (int g = 0; g < games; g++) {
            long t1 = System.nanoTime();
            Game game = match.createGame();
            game.setNoGUIUser();
            match.startGame(game);
            long ms = (System.nanoTime() - t1) / 1_000_000;
            String winner = game.getOutcome().isDraw() ? "draw" : game.getOutcome().getWinningLobbyPlayer().getName();
            System.out.println("game " + (g + 1) + ": " + ms + " ms, " + game.getPhaseHandler().getTurn()
                    + " turns, winner: " + winner + ", heap: " + Headless.usedMb() + " MB");
        }
        System.exit(0);
    }
}
