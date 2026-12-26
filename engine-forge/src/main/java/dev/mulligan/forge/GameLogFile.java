package dev.mulligan.forge;

import forge.game.Game;
import forge.game.GameLogEntry;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * One text file per game, written as the game is played: everything the engine logs (every
 * phase and mana tap included), where each player stands at the start of every turn, every
 * question a human player was asked and what they answered, and how the game ended. It is
 * the file to send when something goes wrong.
 *
 * <p>Files are in {@code <data>/logs/games}; the newest hundred are kept.
 *
 * <p>Also keeps count of rounds: a player's first turn is turn 1, their second is turn 2,
 * whoever else has played in between.
 */
public final class GameLogFile {
    private static final int KEEP = 100;
    private static volatile GameLogFile current;

    /** Engine turn number (1, 2, 3 ... one per player turn) to that player's own turn count. */
    private final Map<Integer, Integer> rounds = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> turnsTaken = new ConcurrentHashMap<>();
    private final Path file;           // null when nothing is written (lab games)
    private final Game game;
    private int written;
    private boolean ended;

    private GameLogFile(Path file, Game game) { this.file = file; this.game = game; }

    /** The game being played in this process, or null. */
    public static GameLogFile current() { return current; }

    /** The turn number to show for an engine turn number: the turn player's own count. */
    public static int round(int engineTurn) {
        GameLogFile f = current;
        if (f == null || engineTurn <= 0) return engineTurn;
        Integer r = f.rounds.get(engineTurn);
        return r == null ? engineTurn : r;
    }

    static GameLogFile open(Path dataDir, boolean write, Game game, List<String> header) {
        Path file = null;
        if (write && dataDir != null) {
            try {
                Path dir = dataDir.resolve("logs").resolve("games");
                Files.createDirectories(dir);
                prune(dir);
                file = dir.resolve("game-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) + ".log");
            } catch (IOException | RuntimeException e) {
                file = null;                       // no log is not a reason not to play
            }
        }
        GameLogFile f = new GameLogFile(file, game);
        current = f;
        f.line("Mulligan game log, started " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        for (String h : header) f.line(h);
        f.line("");
        game.subscribeToEvents(f);
        // If the first turn began before this was listening, count it now.
        int turn = game.getPhaseHandler().getTurn();
        Player first = game.getPhaseHandler().getPlayerTurn();
        if (turn >= 1 && first != null && f.rounds.isEmpty()) {
            f.turnsTaken.putIfAbsent(game.getRegisteredPlayers().indexOf(first), 1);
            f.rounds.putIfAbsent(turn, 1);
        }
        return f;
    }

    private static void prune(Path dir) throws IOException {
        List<Path> old = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.filter(p -> p.getFileName().toString().startsWith("game-") && p.getFileName().toString().endsWith(".log")).sorted().forEach(old::add);
        }
        for (int i = 0; i < old.size() - (KEEP - 1); i++) {
            try { Files.deleteIfExists(old.get(i)); } catch (IOException e) { /* try again next game */ }
        }
    }

    public Path file() { return file; }

    /** The engine's game, for checks that need to look at real cards. */
    Game game() { return game; }

    @com.google.common.eventbus.Subscribe
    public void on(forge.game.event.GameEvent event) {
        try {
            if (event instanceof forge.game.event.GameEventTurnBegan t) {
                int seat = t.turnOwner() == null ? -1 : game.getRegisteredPlayers().indexOf(game.getPlayer(t.turnOwner()));
                int mine = turnsTaken.merge(seat, 1, Integer::sum);
                rounds.put(t.turnNumber(), mine);
                flush();
                line("");
                line("=== Turn " + mine + " for " + t.turnOwner() + " (turn " + t.turnNumber() + " of the game) ===");
                standing();
            } else {
                flush();
            }
            if (event instanceof forge.game.event.GameEventGameOutcome || event instanceof forge.game.event.GameEventGameFinished) ending();
        } catch (RuntimeException e) {
            note("(log writer problem: " + e + ")");
        }
    }

    /** The engine's own log lines that have not been written yet. */
    private synchronized void flush() {
        List<GameLogEntry> all = game.getGameLog().getAllEntries();
        if (all.size() < written) {
            line("    (undo: the last " + (written - all.size()) + " lines above were taken back)");
            written = all.size();
        }
        for (; written < all.size(); written++) {
            GameLogEntry e = all.get(written);
            line(String.format("  %-13s %s", e.type().name().toLowerCase(), String.valueOf(e.message()).replaceAll("\\s+", " ").trim()));
        }
    }

    /** Where every player stands: life, cards, and what they have on the battlefield. */
    private void standing() {
        for (Player p : game.getRegisteredPlayers()) {
            if (p.hasLost()) { line("  " + p.getName() + ": out of the game"); continue; }
            Map<String, Integer> names = new TreeMap<>();
            for (Card c : p.getCardsIn(ZoneType.Battlefield)) names.merge(c.getName() + (c.isToken() ? " (token)" : "") + (c.isTapped() ? " [tapped]" : ""), 1, Integer::sum);
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, Integer> e : names.entrySet()) b.append(b.length() == 0 ? "" : ", ").append(e.getValue() > 1 ? e.getValue() + " " : "").append(e.getKey());
            line("  " + p.getName() + ": life " + p.getLife() + ", hand " + p.getCardsIn(ZoneType.Hand).size() + ", library " + p.getCardsIn(ZoneType.Library).size()
                    + ", graveyard " + p.getCardsIn(ZoneType.Graveyard).size() + ", exile " + p.getCardsIn(ZoneType.Exile).size()
                    + ", battlefield " + p.getCardsIn(ZoneType.Battlefield).size() + (b.length() == 0 ? "" : ": " + b));
        }
    }

    private synchronized void ending() {
        if (ended || game.getOutcome() == null) return;
        ended = true;
        flush();
        line("");
        line("=== Game over ===");
        line("  Reason: " + endReason(game));
        for (String s : game.getOutcome().getOutcomeStrings()) line("  " + s);
        int onStack = game.getStack().size();
        if (onStack > 0) {
            Map<String, Integer> waiting = new TreeMap<>();
            game.getStack().forEach(si -> waiting.merge(String.valueOf(si.getSourceCard()), 1, Integer::sum));
            line("  Still on the stack when it ended (" + onStack + "): " + waiting);
        }
        standing();
    }

    /** Why the game ended, in plain words. */
    public static String endReason(Game game) {
        if (game.getOutcome() == null) return "unknown";
        String why = String.valueOf(game.getOutcome().getWinCondition());
        switch (why) {
            case "Draw": return game.getStack().size() > 0
                    ? "a draw. The engine stopped the game because the same triggered ability kept going on the stack (its guard against endless loops), or every player lost at once."
                    : "a draw: every remaining player lost at the same time, or an effect ended the game in a draw.";
            case "AllOpponentsLost": case "AllOpposingTeamsLost": return "every opponent of the winner is out of the game.";
            case "WinsGameSpellEffect": return "a card said its controller wins the game (" + game.getOutcome().getWinSpellEffect() + ").";
            default: return why;
        }
    }

    /** A question put to a human player. */
    public void asked(String who, String kind, String text, List<String> buttons, int cards) {
        flush();
        line("  ASK " + who + " [" + kind.toLowerCase() + "] " + text + (buttons.isEmpty() ? "" : "  buttons: " + buttons) + (cards > 0 ? "  (+" + cards + " cards or players to click)" : ""));
    }

    public void answered(String who, List<String> picked) {
        line("  ANSWER " + who + ": " + (picked.isEmpty() ? "(nothing picked)" : String.join(" + ", picked)));
    }

    public void note(String text) { line("  NOTE " + text); }

    public void problem(Throwable t) {
        StringWriter w = new StringWriter();
        t.printStackTrace(new PrintWriter(w));
        line("  ERROR " + w.toString().trim());
    }

    private synchronized void line(String s) {
        if (file == null) return;
        try {
            Files.writeString(file, s + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            // a full disk must not stop the game
        }
    }
}
