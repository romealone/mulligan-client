package dev.mulligan.forge;

import com.google.common.eventbus.Subscribe;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.Card;
import forge.game.event.GameEvent;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.zone.ZoneType;
import forge.player.GamePlayerUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

/**
 * The AI lab: plays games between AI players with no window and writes down what happened,
 * so the AI can be measured before and after any change to it.
 *
 * <p>For every game it records who won, how long it took, and for every card each AI held:
 * whether it was ever played and for how many of its own turns it sat in hand. A card the AI
 * keeps drawing and never playing is a card it does not know how to use.
 *
 * <pre>
 * AiLab play   &lt;forgeDir&gt; &lt;dataDir&gt; &lt;outDir&gt; format=Commander decks=a.dck,b.dck,c.dck games=50
 *              [profiles=Default,Hard] [seats=4] [maxSeconds=600] [maxTurns=40] [worker=1]
 * AiLab report &lt;outDir&gt; [minSeen=5]
 * </pre>
 *
 * <p>{@code play} appends one line per game to {@code games-<worker>.jsonl} in the output
 * folder; several workers may write to the same folder. A game that runs past
 * {@code maxSeconds} is recorded as stuck and the process exits with code 3, because a game
 * cannot be stopped safely from outside; whatever runs the lab starts it again.
 * {@code report} reads every game file in the folder and prints the totals.
 */
public final class AiLab {

    /** One card in one player's hand in one game. */
    private static final class Held {
        final String name;
        final int seat;
        final int firstTurn;
        int ownTurnsInHand;
        int affordableTurns;       // of those, the turns on which the holder had the lands to pay for it
        boolean played;
        Held(String name, int seat, int firstTurn) { this.name = name; this.seat = seat; this.firstTurn = firstTurn; }
    }

    /** Watches one game through the engine's events. */
    private static final class Watcher {
        final Game game;
        final Map<Integer, Held> held = new HashMap<>();          // card id -> what happened to it
        int lastTurn = -1;
        Watcher(Game game) { this.game = game; }

        @Subscribe public void on(GameEvent e) {
            int turn = game.getPhaseHandler().getTurn();
            Player active = game.getPhaseHandler().getPlayerTurn();
            boolean newTurn = turn != lastTurn;
            lastTurn = turn;
            List<Player> players = game.getRegisteredPlayers();
            for (int seat = 0; seat < players.size(); seat++) {
                Player p = players.get(seat);
                int lands = 0;
                if (newTurn && p == active) for (Card c : p.getCardsIn(ZoneType.Battlefield)) if (c.isLand()) lands++;
                for (Card c : p.getCardsIn(ZoneType.Hand)) {
                    Held h = held.get(c.getId());
                    if (h == null) held.put(c.getId(), h = new Held(c.getName(), seat, turn));
                    if (newTurn && p == active) {
                        h.ownTurnsInHand++;
                        if (c.getCMC() <= lands + 1) h.affordableTurns++;       // counting the land they may still play this turn
                    }
                }
            }
            // A card that was in a hand and is now on the stack or the battlefield was played by its holder.
            for (Card c : game.getStackZone().getCards()) mark(c);
            for (Card c : game.getCardsIn(ZoneType.Battlefield)) mark(c);
        }

        private void mark(Card c) {
            Held h = held.get(c.getId());
            if (h != null) h.played = true;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length >= 2 && args[0].equals("report")) { report(Path.of(args[1]), intArg(args, "minSeen", 5)); return; }
        if (args.length < 4 || !args[0].equals("play")) {
            System.out.println("usage: AiLab play <forgeDir> <dataDir> <outDir> format=Commander decks=a.dck,b.dck games=50 [profiles=Default,Hard] [seats=4] [maxSeconds=600] [maxTurns=40] [worker=1]");
            System.out.println("       AiLab report <outDir> [minSeen=5]");
            System.exit(2);
        }
        Path out = Path.of(args[3]);
        Files.createDirectories(out);
        String format = strArg(args, "format", "Constructed");
        String[] deckFiles = strArg(args, "decks", "").split(",");
        String[] profiles = strArg(args, "profiles", "Default").split(",");
        int games = intArg(args, "games", 10), maxSeconds = intArg(args, "maxSeconds", 600), maxTurns = intArg(args, "maxTurns", 40);
        int seats = intArg(args, "seats", format.equals("Commander") ? 4 : 2);
        String worker = strArg(args, "worker", "1");
        if (deckFiles.length < 2 && deckFiles[0].isEmpty()) { System.out.println("decks= is needed"); System.exit(2); }

        ForgeBoot.boot(Path.of(args[1]), Path.of(args[2]));
        GameType type = GameType.valueOf(format);
        List<Deck> decks = new ArrayList<>();
        for (String f : deckFiles) {
            List<String> warnings = new ArrayList<>();
            Deck d = ForgeTable.toForgeDeck(Path.of(f).getFileName().toString().replaceFirst("\\.[A-Za-z]+$", ""), ForgeTable.readDeck(Path.of(f)), warnings);
            if (!warnings.isEmpty()) System.out.println("deck " + f + ": " + warnings);
            decks.add(d);
        }
        Path file = out.resolve("games-" + worker + ".jsonl");
        Random random = new Random();
        for (int n = 0; n < games; n++) {
            // Who plays what, in which seat and with which profile, is random, so no deck or profile is favoured by position.
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < decks.size(); i++) order.add(i);
            java.util.Collections.shuffle(order, random);
            List<RegisteredPlayer> players = new ArrayList<>();
            List<String> seatDeck = new ArrayList<>(), seatProfile = new ArrayList<>();
            int profileShift = random.nextInt(profiles.length);
            for (int s = 0; s < seats; s++) {
                Deck d = decks.get(order.get(s % order.size()));
                String profile = profiles[(s + profileShift) % profiles.length];
                RegisteredPlayer rp = type == GameType.Commander ? RegisteredPlayer.forCommander(d) : new RegisteredPlayer(d);
                rp.setPlayer(GamePlayerUtil.createAiPlayer("Seat " + s, s, profile));
                players.add(rp);
                seatDeck.add(d.getName());
                seatProfile.add(profile);
            }
            Match match = new Match(new GameRules(type), players, "lab");
            final Game game = match.createGame();
            final Watcher watcher = new Watcher(game);
            game.subscribeToEvents(watcher);
            long started = System.currentTimeMillis();
            Thread play = new Thread(() -> match.startGame(game), "lab-game");
            play.setDaemon(true);
            play.start();
            String ending = "finished";
            while (play.isAlive()) {
                play.join(500);
                if (game.isGameOver()) continue;
                if (game.getPhaseHandler().getTurn() > maxTurns * seats) { ending = "too long"; break; }
                if (System.currentTimeMillis() - started > maxSeconds * 1000L) { ending = "stuck"; break; }
            }
            long seconds = (System.currentTimeMillis() - started) / 1000;
            int winner = -1;
            if (ending.equals("finished") && game.getOutcome() != null && !game.getOutcome().isDraw() && game.getOutcome().getWinningPlayer() != null) {
                winner = players.indexOf(game.getOutcome().getWinningPlayer());
            }
            StringBuilder line = new StringBuilder("{\"format\":").append(q(format)).append(",\"ending\":").append(q(ending))
                    .append(",\"winner\":").append(winner).append(",\"turns\":").append(game.getPhaseHandler().getTurn())
                    .append(",\"seconds\":").append(seconds).append(",\"decks\":").append(list(seatDeck)).append(",\"profiles\":").append(list(seatProfile))
                    .append(",\"cards\":[");
            boolean first = true;
            for (Held h : new ArrayList<>(watcher.held.values())) {
                if (!first) line.append(',');
                first = false;
                line.append('[').append(h.seat).append(',').append(q(h.name)).append(',').append(h.played ? 1 : 0).append(',').append(h.ownTurnsInHand).append(',').append(h.affordableTurns).append(']');
            }
            line.append("]}\n");
            Files.writeString(file, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            System.out.println("game " + (n + 1) + "/" + games + ": " + ending + (winner >= 0 ? ", won by " + seatDeck.get(winner) + " (" + seatProfile.get(winner) + ")" : "")
                    + ", turn " + game.getPhaseHandler().getTurn() + ", " + seconds + " s");
            if (!ending.equals("finished")) System.exit(3);         // the game thread cannot be stopped; start again clean
        }
        System.exit(0);
    }

    // ---- report ---------------------------------------------------------------------------------

    private static final class CardTotal { int seen, played, skipped, skippedTurns; }

    static void report(Path dir, int minSeen) throws IOException {
        Map<String, int[]> deckGamesWins = new TreeMap<>(), profileGamesWins = new TreeMap<>();
        Map<String, CardTotal> cards = new HashMap<>();
        int games = 0, finished = 0, stuck = 0, tooLong = 0;
        long seconds = 0, turns = 0;
        List<Path> files = new ArrayList<>();
        try (var stream = Files.list(dir)) { stream.filter(p -> p.getFileName().toString().endsWith(".jsonl")).forEach(files::add); }
        for (Path f : files) {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                games++;
                String ending = field(line, "ending");
                if ("stuck".equals(ending)) stuck++; else if ("too long".equals(ending)) tooLong++; else finished++;
                seconds += Long.parseLong(number(line, "seconds"));
                turns += Long.parseLong(number(line, "turns"));
                int winner = Integer.parseInt(number(line, "winner"));
                List<String> decks = strings(line, "decks"), profiles = strings(line, "profiles");
                if ("finished".equals(ending)) {
                    for (int s = 0; s < decks.size(); s++) {
                        deckGamesWins.computeIfAbsent(decks.get(s), k -> new int[2])[0]++;
                        profileGamesWins.computeIfAbsent(profiles.get(s), k -> new int[2])[0]++;
                        if (s == winner) { deckGamesWins.get(decks.get(s))[1]++; profileGamesWins.get(profiles.get(s))[1]++; }
                    }
                }
                int at = line.indexOf("\"cards\":[");
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\[(\\d+),\"((?:[^\"\\\\]|\\\\.)*)\",([01]),(\\d+),(\\d+)\\]").matcher(line.substring(Math.max(0, at)));
                while (m.find()) {
                    CardTotal t = cards.computeIfAbsent(m.group(2).replace("\\\"", "\"").replace("\\\\", "\\"), k -> new CardTotal());
                    t.seen++;
                    int affordable = Integer.parseInt(m.group(5));
                    if (m.group(3).equals("1")) t.played++;
                    else if (affordable >= 2) { t.skipped++; t.skippedTurns += affordable; }   // had the lands on two or more of their turns and still held it
                }
            }
        }
        System.out.println("AI lab report: " + games + " games (" + finished + " finished, " + tooLong + " went on too long, " + stuck + " stuck)"
                + (games == 0 ? "" : String.format(Locale.US, ", average %.0f turns and %.0f seconds", turns / (double) games, seconds / (double) games)));
        System.out.println();
        System.out.println("Wins by deck (finished games):");
        deckGamesWins.forEach((k, v) -> System.out.println(String.format(Locale.US, "  %-28s %4d games  %5.1f%% won", k, v[0], 100.0 * v[1] / Math.max(1, v[0]))));
        if (profileGamesWins.size() > 1) {
            System.out.println();
            System.out.println("Wins by AI profile (finished games):");
            profileGamesWins.forEach((k, v) -> System.out.println(String.format(Locale.US, "  %-28s %4d seats  %5.1f%% won", k, v[0], 100.0 * v[1] / Math.max(1, v[0]))));
        }
        List<Map.Entry<String, CardTotal>> rows = new ArrayList<>(cards.entrySet());
        rows.removeIf(e -> e.getValue().seen < minSeen);
        rows.sort((x, y) -> Double.compare(y.getValue().skipped / (double) y.getValue().seen, x.getValue().skipped / (double) x.getValue().seen));
        System.out.println();
        System.out.println("Cards the AI held (at least " + minSeen + " times), most often left unplayed first.");
        System.out.println("\"Held back\" = never played although the AI had enough lands for it on two or more of its own turns.");
        System.out.println(String.format("  %-34s %6s %8s %10s %s", "card", "held", "played", "held back", "turns it could have been played"));
        for (Map.Entry<String, CardTotal> e : rows) {
            CardTotal t = e.getValue();
            System.out.println(String.format(Locale.US, "  %-34s %6d %7.0f%% %9.0f%% %s", e.getKey(), t.seen, 100.0 * t.played / t.seen, 100.0 * t.skipped / t.seen,
                    t.skipped == 0 ? "" : String.format(Locale.US, "%.1f", t.skippedTurns / (double) t.skipped)));
        }
    }

    // ---- small helpers: this file must not need a JSON library --------------------------------------

    private static String q(String s) { return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }
    private static String list(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) sb.append(i == 0 ? "" : ",").append(q(items.get(i)));
        return sb.append(']').toString();
    }
    private static String field(String line, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + name + "\":\"([^\"]*)\"").matcher(line);
        return m.find() ? m.group(1) : "";
    }
    private static String number(String line, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + name + "\":(-?\\d+)").matcher(line);
        return m.find() ? m.group(1) : "0";
    }
    private static List<String> strings(String line, String name) {
        List<String> out = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + name + "\":\\[([^\\]]*)\\]").matcher(line);
        if (m.find()) for (String s : m.group(1).split("\",\"")) out.add(s.replace("\"", ""));
        return out;
    }
    private static String strArg(String[] args, String name, String fallback) {
        for (String a : args) if (a.startsWith(name + "=")) return a.substring(name.length() + 1);
        return fallback;
    }
    private static int intArg(String[] args, String name, int fallback) {
        try { return Integer.parseInt(strArg(args, name, String.valueOf(fallback))); } catch (NumberFormatException e) { return fallback; }
    }
}
