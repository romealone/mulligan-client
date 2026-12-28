package dev.mulligan.app;

import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import dev.mulligan.client.TableApp;
import dev.mulligan.forge.ForgeBoot;
import dev.mulligan.forge.ForgeCatalog;
import dev.mulligan.forge.ForgeTable;
import dev.mulligan.host.LocalServices;
import dev.mulligan.host.SeatLink;
import dev.mulligan.host.net.TableServer;
import dev.mulligan.protocol.Protocol;
import dev.mulligan.protocol.View;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Starts the app: opens the window on the home screen at once and loads the rules engine
 * in the background.
 *
 * <pre>Main [forgeDir] [decksDir] [dataDir]</pre>
 *
 * Defaults: {@code third_party/forge-app}, {@code decks} and {@code data}, relative to where
 * it is run.
 */
public final class Main {

    /** The one place where the window and the engine meet. */
    private static final class Services implements LocalServices {
        private final Path forgeDir, decksDir, dataDir;
        private volatile boolean ready;
        private volatile String status = "Loading cards…";

        Services(Path forgeDir, Path decksDir, Path dataDir) {
            this.forgeDir = forgeDir;
            this.decksDir = decksDir;
            this.dataDir = dataDir;
        }

        void load() {
            try {
                ForgeBoot.boot(forgeDir, dataDir);
                ForgeCatalog.search("a", 1);          // builds the name index now, not on first search
                ready = true;
                status = "Ready";
            } catch (Throwable e) {
                e.printStackTrace();
                status = "Could not load the rules engine. Has setup been run? (" + e + ")";
            }
        }

        @Override public boolean ready() { return ready; }
        @Override public String status() { return status; }
        @Override public Path decksDir() { return decksDir; }
        @Override public java.util.List<Path> stockDeckDirs() {
            Path quest = forgeDir.resolve("res").resolve("quest");
            return java.util.List.of(dataDir.resolve("precons"), quest.resolve("commanderprecons"), quest.resolve("precons"));
        }
        @Override public String colorIdentity(String cardName) { return ready ? ForgeCatalog.identity(cardName) : ""; }
        @Override public List<String> searchCards(String query, int limit) { return ready ? ForgeCatalog.search(query, limit) : List.of(); }
        @Override public View.CardInfo cardInfo(String name) { return ready ? ForgeCatalog.info(name) : null; }
        @Override public boolean knowsCard(String name) { return ready && ForgeCatalog.knows(name); }

        @Override public List<String[]> hordeDecks() {
            List<String[]> out = new ArrayList<>();
            for (dev.mulligan.forge.HordeDecks.List d : dev.mulligan.forge.HordeDecks.ALL) out.add(new String[]{d.name(), d.about()});
            return out;
        }

        @Override public SeatLink startSolo(String format, Path myDeck, List<Path> aiDecks) throws IOException {
            List<TableServer.SeatSpec> specs = new ArrayList<>();
            specs.add(new TableServer.SeatSpec(0, false, "You", name(myDeck), ForgeTable.readDeck(myDeck)));
            for (int i = 0; i < aiDecks.size(); i++) {
                specs.add(new TableServer.SeatSpec(i + 1, true, "AI " + (i + 1), name(aiDecks.get(i)), ForgeTable.readDeck(aiDecks.get(i))));
            }
            ForgeTable.Table t = ForgeTable.start(format, specs);
            t.warnings().forEach(w -> System.out.println("deck warning: " + w));
            return t.humanSeats().get(0);
        }

        @Override public TableServer hostGame(String format, int seats, String hostName, Path myDeck) throws IOException {
            if (!ready) throw new IOException("The rules engine is still loading.");
            TableServer.Starter starter = (fmt, specs) -> {
                ForgeTable.Table t = ForgeTable.start(fmt, specs);
                t.warnings().forEach(w -> System.out.println("deck warning: " + w));
                return new TableServer.Started(t.humanSeats(), t.warnings());
            };
            String deckText = ForgeTable.readDeck(myDeck);
            try {
                return new TableServer(Protocol.DEFAULT_HOST_PORT, format, seats, hostName, name(myDeck), deckText, starter);
            } catch (java.net.BindException e) {
                // The usual port is taken (another copy is hosting). Any free port will do; join codes still work.
                return new TableServer(0, format, seats, hostName, name(myDeck), deckText, starter);
            }
        }

        @Override public Path dataDir() { return dataDir; }
        @Override public void setUndo(boolean allowed) { ForgeTable.allowUndo = allowed; }
        @Override public void setAiProfile(String profile) { ForgeTable.aiProfile = profile; }
        @Override public void setMulligans(String rule) {
            ForgeTable.freeMulligans = "all".equals(rule);
            ForgeTable.noFreeMulligan = "none".equals(rule);
        }
        @Override public void setAiPause(int millis) { ForgeTable.aiPauseMillis = Math.max(0, millis); }

        private static String name(Path deck) { return deck.getFileName().toString().replaceFirst("\\.[^.]*$", ""); }
    }

    /**
     * Picks a regular and a bold face for the interface: a matched pair of system fonts where
     * one is found, otherwise the bold font that ships with Forge for both.
     *
     * @return regular file, bold file
     */
    private static String[] fonts(Path forgeDir) {
        String roboto = forgeDir.resolve("res").resolve("fonts").resolve("Roboto-Bold.ttf").toAbsolutePath().toString();
        String win = System.getenv().getOrDefault("WINDIR", "C:\\Windows") + "\\Fonts\\";
        String[][] pairs = {
                {win + "segoeui.ttf", win + "segoeuib.ttf"},
                {win + "arial.ttf", win + "arialbd.ttf"},
                {"/System/Library/Fonts/Supplemental/Arial.ttf", "/System/Library/Fonts/Supplemental/Arial Bold.ttf"},
                {"/usr/share/fonts/noto/NotoSans-Regular.ttf", "/usr/share/fonts/noto/NotoSans-Bold.ttf"},
                {"/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf", "/usr/share/fonts/truetype/noto/NotoSans-Bold.ttf"},
                {"/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"},
                {"/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf"},
                {"/usr/share/fonts/truetype/crosextra/Carlito-Regular.ttf", "/usr/share/fonts/truetype/crosextra/Carlito-Bold.ttf"},
        };
        for (String[] p : pairs) {
            if (java.nio.file.Files.isRegularFile(Path.of(p[0])) && java.nio.file.Files.isRegularFile(Path.of(p[1]))) return p;
        }
        return new String[]{roboto, roboto};
    }

    /**
     * Copies everything the app and the rules engine print into {@code data/logs/last-run.log}
     * (the run before it is kept as {@code previous-run.log}), and records any crash there with
     * its cause, so a problem can be reported after the window has gone.
     */
    private static void keepLog(Path dataDir) {
        try {
            Path dir = dataDir.resolve("logs");
            java.nio.file.Files.createDirectories(dir);
            Path last = dir.resolve("last-run.log"), previous = dir.resolve("previous-run.log");
            if (java.nio.file.Files.exists(last)) java.nio.file.Files.move(last, previous, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            final java.io.PrintStream file = new java.io.PrintStream(new java.io.FileOutputStream(last.toFile()), true, "UTF-8");
            final java.io.PrintStream out = System.out, err = System.err;
            System.setOut(new java.io.PrintStream(new Tee(out, file), true, "UTF-8"));
            System.setErr(new java.io.PrintStream(new Tee(err, file), true, "UTF-8"));
            System.out.println("Mulligan started " + java.time.LocalDateTime.now() + " on " + System.getProperty("os.name") + ", Java " + System.getProperty("java.version")
                    + ", memory limit " + (Runtime.getRuntime().maxMemory() >> 20) + " MB");
            Thread.setDefaultUncaughtExceptionHandler((thread, problem) -> {
                System.err.println("CRASH in thread \"" + thread.getName() + "\" at " + java.time.LocalDateTime.now()
                        + " (memory in use " + ((Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20) + " MB)");
                problem.printStackTrace();
                dev.mulligan.forge.GameLogFile game = dev.mulligan.forge.GameLogFile.current();
                if (game != null) game.problem(problem);          // the game's own log says what broke, too
            });
        } catch (java.io.IOException e) {
            System.out.println("Could not start the log file: " + e.getMessage());
        }
    }

    /** Writes to two places at once. */
    private static final class Tee extends java.io.OutputStream {
        private final java.io.OutputStream a, b;
        Tee(java.io.OutputStream a, java.io.OutputStream b) { this.a = a; this.b = b; }
        @Override public void write(int c) throws java.io.IOException { a.write(c); b.write(c); }
        @Override public void write(byte[] buf, int off, int len) throws java.io.IOException { a.write(buf, off, len); b.write(buf, off, len); }
        @Override public void flush() throws java.io.IOException { a.flush(); b.flush(); }
    }

    /** The decks that come with the app: one of each colour for 60-card play and for Commander, and the Dandan list. */
    // Only the Dandan shared deck is copied into the decks folder. Decks to play with out of the box
    // are the preconstructed decks that come with the rules engine (see stockDeckDirs).
    private static final String[] BUILT_IN_DECKS = {"dandan.dck"};

    /**
     * Precons that come with the app (see resources/precons/index.txt) are laid out in the data
     * folder's "precons", which is made to match the list exactly each start: an update that adds
     * or drops one is followed at once. Players never edit these; their own decks are elsewhere.
     */
    private static void installAppPrecons(Path dataDir) {
        try {
            java.util.Set<String> listed = new java.util.LinkedHashSet<>();
            try (java.io.InputStream in = Main.class.getResourceAsStream("/precons/index.txt")) {
                if (in != null) for (String l : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                    l = l.strip();
                    if (!l.isEmpty() && !l.startsWith("#") && l.endsWith(".dck") && !l.contains("/") && !l.contains("\\")) listed.add(l);
                }
            }
            Path dir = dataDir.resolve("precons");
            if (java.nio.file.Files.isDirectory(dir)) {
                try (java.util.stream.Stream<Path> old = java.nio.file.Files.list(dir)) {
                    for (Path f : (Iterable<Path>) old::iterator) if (!listed.contains(f.getFileName().toString())) java.nio.file.Files.deleteIfExists(f);
                }
            }
            for (String name : listed) {
                try (java.io.InputStream in = Main.class.getResourceAsStream("/precons/" + name)) {
                    if (in == null) continue;
                    java.nio.file.Files.createDirectories(dir);
                    java.nio.file.Files.copy(in, dir.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            System.out.println("Could not put the app's precons in place: " + e.getMessage());
        }
    }

    /**
     * Puts each built-in deck into the decks folder once. A note in the data folder remembers
     * which have been offered, so a deck the player deletes or edits is never brought back or
     * overwritten.
     */
    private static void installBuiltInDecks(Path decksDir, Path dataDir) {
        try {
            Path note = dataDir.resolve("builtin-decks.txt");
            java.util.Set<String> offered = new java.util.LinkedHashSet<>();
            if (java.nio.file.Files.isRegularFile(note)) offered.addAll(java.nio.file.Files.readAllLines(note));
            boolean changed = false;
            for (String name : BUILT_IN_DECKS) {
                if (!offered.add(name)) continue;
                changed = true;
                Path target = decksDir.resolve(name);
                if (java.nio.file.Files.exists(target)) continue;
                try (java.io.InputStream in = Main.class.getResourceAsStream("/builtin-decks/" + name)) {
                    if (in == null) continue;
                    java.nio.file.Files.createDirectories(decksDir);
                    java.nio.file.Files.copy(in, target);
                }
            }
            if (changed) {
                java.nio.file.Files.createDirectories(dataDir);
                java.nio.file.Files.write(note, offered);
            }
        } catch (java.io.IOException e) {
            System.out.println("Could not put the built-in decks in place: " + e.getMessage());
        }
    }

    public static void main(String[] args) {
        Path forgeDir = Path.of(args.length > 0 ? args[0] : "third_party/forge-app");
        Path decksDir = Path.of(args.length > 1 ? args[1] : "decks");
        Path dataDir = Path.of(args.length > 2 ? args[2] : "data");
        keepLog(dataDir);
        installBuiltInDecks(decksDir, dataDir);
        installAppPrecons(dataDir);
        Services services = new Services(forgeDir, decksDir, dataDir);
        Thread loader = new Thread(services::load, "mulligan-loader");
        loader.setDaemon(true);
        loader.start();

        // Environment switches used by automated checks only.
        String[] fonts = fonts(forgeDir);
        TableApp.Options options = new TableApp.Options(fonts[1], fonts[0],
                Integer.parseInt(System.getenv().getOrDefault("MULLIGAN_AUTOPLAY", "0")),
                System.getenv("MULLIGAN_SHOT"),
                Long.parseLong(System.getenv().getOrDefault("MULLIGAN_SEED", "1")),
                Integer.parseInt(System.getenv().getOrDefault("MULLIGAN_HOVER_X", "-1")),
                Integer.parseInt(System.getenv().getOrDefault("MULLIGAN_HOVER_Y", "-1")),
                !"closed".equals(System.getenv("MULLIGAN_PANEL")),
                System.getenv("MULLIGAN_SCREEN"),
                System.getenv("MULLIGAN_QUICK"));

        Lwjgl3ApplicationConfiguration cfg = new Lwjgl3ApplicationConfiguration();
        cfg.setTitle("Mulligan");
        // The window's own icon (title bar, taskbar) on Windows and Linux. A Mac takes it from the app instead; see MacDock.
        cfg.setWindowIcon(com.badlogic.gdx.Files.FileType.Classpath, "icons/icon-256.png", "icons/icon-128.png", "icons/icon-48.png", "icons/icon-32.png", "icons/icon-16.png");
        cfg.setWindowedMode(1280, 800);
        cfg.setResizable(true);
        cfg.useVsync(true);
        cfg.setForegroundFPS(60);
        cfg.disableAudio(true);
        cfg.setBackBufferConfig(8, 8, 8, 8, 16, 0, 4);          // 4x anti-aliasing for rounded corners
        TableApp table = new TableApp(services, options);
        table.problemSink = text -> {                     // a frozen window is written into the game's own log too
            dev.mulligan.forge.GameLogFile game = dev.mulligan.forge.GameLogFile.current();
            if (game != null) game.note(text);
        };
        new Lwjgl3Application(table, cfg);
        System.exit(0);
    }
}
