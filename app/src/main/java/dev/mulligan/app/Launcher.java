package dev.mulligan.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * What the downloaded app starts. It looks whether everything Mulligan needs is on this
 * computer; if something is missing it says what, asks, downloads it and sets it up, and
 * then starts the game itself.
 *
 * <p>The one thing that does not come inside the download is the Forge rules engine: it is
 * large and is somebody else's program. It is fetched once from Forge's own release page and
 * kept in the Mulligan folder in the user's home folder, next to the decks and saved settings.
 *
 * <p>Uses nothing but Java itself, so it can run before the engine is there.
 */
public final class Launcher {
    static final String FORGE_VERSION = "2.0.16";
    static final String ENGINE_JAR = "forge-gui-mobile-dev-" + FORGE_VERSION + "-jar-with-dependencies.jar";
    static final String ENGINE_URL = "https://github.com/Card-Forge/forge/releases/download/forge-" + FORGE_VERSION + "/forge-installer-" + FORGE_VERSION + ".jar";
    /** SHA-256 of that file, so a damaged or swapped download is never run. */
    static final String ENGINE_SHA256 = "8731e0ffee35ea93c6c8dbfabce8a651bdeeb49021da9362e5c1434126d65bd6";
    static final long ENGINE_BYTES = 313659309L;

    private Launcher() { }

    static Path home() {
        String set = System.getProperty("mulligan.home", System.getenv("MULLIGAN_HOME"));
        return set != null && !set.isBlank() ? Path.of(set) : Path.of(System.getProperty("user.home"), "Mulligan");
    }

    /** When a build was made, read from the note inside a program file; 0 if it has none. */
    static long builtAt(Path jar) {
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(jar.toFile())) {
            java.util.zip.ZipEntry note = zip.getEntry("mulligan-version.txt");
            if (note == null) return 0;
            java.util.Properties p = new java.util.Properties();
            try (InputStream in = zip.getInputStream(note)) { p.load(in); }
            return Long.parseLong(p.getProperty("built", "0").trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * The app can update itself: the newer program file is kept in the Mulligan folder, in
     * "update". If one is there and is newer than the file this was started from, it takes
     * over from here (its own launcher runs, so it can also fetch a newer rules engine).
     * An older one, left behind after a fresh download, is removed.
     */
    static boolean handOver(Path home, String[] args) throws Exception {
        Path dir = home.resolve("update");
        if (!Files.isDirectory(dir)) return false;
        Path self = Path.of(Launcher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        long mine = builtAt(self);
        boolean packaged = !dir.toAbsolutePath().normalize().equals(self.toAbsolutePath().normalize().getParent());
        // Updates are saved under a name of their own each ("mulligan-app-<when built>.jar"), because
        // a file the game is running from cannot be replaced on Windows. "mulligan-app.jar" is the
        // name older copies of the app saved every update under, and the only one they look for.
        Path update = null;
        long newest = mine;
        List<Path> all = new ArrayList<>();
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                String name = f.getFileName().toString();
                if (!name.startsWith("mulligan-app") || !name.endsWith(".jar") || !Files.isRegularFile(f)) continue;
                if (Files.isSameFile(self, f)) continue;
                all.add(f);
                long built = builtAt(f);
                if (built > newest) { update = f; newest = built; }
            }
        }
        // Every other file is cleared away where that is possible; one still in use is left for next
        // time. A copy started from an update keeps "mulligan-app.jar": an older app outside this
        // folder may still start through it.
        for (Path f : all) {
            if (f.equals(update) || (!packaged && f.getFileName().toString().equals("mulligan-app.jar"))) continue;
            try { Files.deleteIfExists(f); } catch (IOException e) { /* in use */ }
        }
        if (update == null) return false;
        List<String> command = new ArrayList<>(List.of(java(false), "-Xmx256m", "-Dmulligan.home=" + home, "-cp", update.toString(), "dev.mulligan.app.Launcher"));
        command.addAll(List.of(args));
        System.out.println("Using the newer program file " + update);
        Process next = new ProcessBuilder(command).inheritIO().start();
        if (System.getenv("MULLIGAN_SETUP_YES") != null) System.exit(next.waitFor());    // automated checks wait for the result
        // Give it a moment: if the newer file cannot even start, fall back to this one.
        if (next.waitFor(3, java.util.concurrent.TimeUnit.SECONDS) && next.exitValue() != 0) { Files.deleteIfExists(update); return false; }
        return true;
    }

    static boolean engineReady(Path engine) {
        return Files.isRegularFile(engine.resolve(ENGINE_JAR)) && Files.isDirectory(engine.resolve("res").resolve("cardsfolder"))
                && Files.isRegularFile(engine.resolve("mulligan-installed.txt"));
    }

    public static void main(String[] args) throws Exception {
        Path home = home();
        if (handOver(home, args)) return;
        Path engine = home.resolve("engine");
        Files.createDirectories(home.resolve("data").resolve("logs"));
        boolean window = !java.awt.GraphicsEnvironment.isHeadless() && System.getenv("MULLIGAN_SETUP_YES") == null;

        if (!engineReady(engine)) {
            String what = "Mulligan needs one more thing before the first game:\n\n"
                    + "  •  The Forge rules engine, version " + FORGE_VERSION + "\n"
                    + "      It knows the rules of every card. It is a free, open program made by the Forge team.\n"
                    + "      Download: about " + (ENGINE_BYTES / 1_000_000) + " MB, from github.com/Card-Forge/forge\n"
                    + "      On disk: about 250 MB, in " + engine + "\n\n"
                    + "Java is already inside this app; nothing else has to be installed.\n"
                    + "Card pictures are fetched from Scryfall as you play.\n\n"
                    + "Download and set it up now? It takes a few minutes and happens only once.";
            if (window) {
                try { javax.swing.UIManager.setLookAndFeel(javax.swing.UIManager.getSystemLookAndFeelClassName()); } catch (Exception ignored) { }
                int answer = javax.swing.JOptionPane.showConfirmDialog(null, what, "Mulligan: first-time set-up",
                        javax.swing.JOptionPane.YES_NO_OPTION, javax.swing.JOptionPane.QUESTION_MESSAGE);
                if (answer != javax.swing.JOptionPane.YES_OPTION) return;
            } else {
                System.out.println(what + "\n(yes: started without a window)");
            }
            Progress progress = window ? new WindowProgress() : new PrintProgress();
            try {
                install(home, engine, progress);
            } catch (Exception e) {
                progress.close();
                String message = "The set-up did not finish:\n\n" + e.getMessage()
                        + "\n\nNothing is broken. Check the internet connection and start Mulligan again to retry.";
                Files.writeString(home.resolve("data").resolve("logs").resolve("setup-problem.txt"), stackOf(e));
                if (window) javax.swing.JOptionPane.showMessageDialog(null, message, "Mulligan", javax.swing.JOptionPane.ERROR_MESSAGE);
                else System.out.println(message);
                System.exit(1);
            }
            progress.close();
        }
        start(home, engine, args);
        System.exit(0);
    }

    private static String stackOf(Throwable e) {
        java.io.StringWriter w = new java.io.StringWriter();
        e.printStackTrace(new java.io.PrintWriter(w));
        return w.toString();
    }

    // ---- set-up ------------------------------------------------------------------------

    interface Progress {
        void step(String words);
        /** done and total in bytes; total 0 when unknown */
        void bytes(long done, long total);
        void close();
    }

    static void install(Path home, Path engine, Progress progress) throws Exception {
        Path work = home.resolve("setup");
        Files.createDirectories(work);
        Path installer = work.resolve("forge-installer-" + FORGE_VERSION + ".jar");

        if (!Files.isRegularFile(installer) || !sha256(installer).equals(ENGINE_SHA256)) {
            progress.step("Downloading the Forge rules engine");
            Path part = work.resolve("download.part");
            download(System.getProperty("mulligan.engineUrl", ENGINE_URL), part, progress);
            progress.step("Checking the download");
            String got = sha256(part);
            if (!got.equals(ENGINE_SHA256)) {
                Files.deleteIfExists(part);
                throw new IOException("The downloaded file is not the one expected (it may have been cut off).");
            }
            Files.move(part, installer, StandardCopyOption.REPLACE_EXISTING);
        }

        progress.step("Unpacking (a minute or two)");
        progress.bytes(0, 0);
        Path fresh = work.resolve("engine-new");
        deleteTree(fresh);
        Path log = home.resolve("data").resolve("logs").resolve("setup.log");
        List<String> command = List.of(java(false), "-Djava.awt.headless=true", "-DINSTALL_PATH=" + fresh.toAbsolutePath(),
                "-jar", installer.toAbsolutePath().toString(), "-options-system");
        Process unpack = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        int code = unpack.waitFor();
        if (code != 0 || !Files.isRegularFile(fresh.resolve(ENGINE_JAR)))
            throw new IOException("Forge's installer stopped with an error (details in " + log + ").");

        progress.step("Tidying up");
        // Parts of Forge that Mulligan never uses: its own adventure mode, music, sounds, other programs.
        for (String unused : List.of("res/adventure", "res/music", "res/sound", "docs", "Uninstaller",
                "adventure-editor-jar-with-dependencies.jar", "forge-gui-desktop-" + FORGE_VERSION + "-jar-with-dependencies.jar", "gdx-particle-editor.jar"))
            deleteTree(fresh.resolve(unused));
        Files.writeString(fresh.resolve("mulligan-installed.txt"), "Forge " + FORGE_VERSION + ", set up by Mulligan on " + java.time.LocalDate.now() + "\n");
        deleteTree(engine);
        Files.move(fresh, engine);
        Files.deleteIfExists(installer);
        deleteTree(work);
    }

    static void download(String from, Path to, Progress progress) throws IOException {
        java.net.URL url = URI.create(from).toURL();
        java.net.URLConnection connection = url.openConnection();
        if (connection instanceof HttpURLConnection http) {
            http.setInstanceFollowRedirects(true);
            http.setConnectTimeout(20_000);
            http.setReadTimeout(60_000);
            http.setRequestProperty("User-Agent", "Mulligan");
            if (http.getResponseCode() != 200) throw new IOException("The download site answered " + http.getResponseCode() + ".");
        }
        long total = connection.getContentLengthLong();
        if (total <= 0) total = ENGINE_BYTES;
        try (InputStream in = connection.getInputStream(); OutputStream out = Files.newOutputStream(to)) {
            byte[] buffer = new byte[1 << 16];
            long done = 0, shown = 0;
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
                done += n;
                if (done - shown > 500_000) { progress.bytes(done, total); shown = done; }
            }
            progress.bytes(done, total);
        }
    }

    static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (Stream<Path> all = Files.walk(root)) {
            for (Path p : all.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    // ---- starting the game --------------------------------------------------------------

    /** The Java this app came with. windowed: on Windows, the one that opens no black console window. */
    static String java(boolean windowed) {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        return bin.resolve(windows ? (windowed ? "javaw.exe" : "java.exe") : "java").toString();
    }

    static void start(Path home, Path engine, String[] args) throws Exception {
        Path self = Path.of(Launcher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        boolean mac = System.getProperty("os.name", "").toLowerCase().contains("mac");
        List<String> command = new ArrayList<>();
        command.add(java(true));
        if (mac) command.add("-XstartOnFirstThread");
        command.add("-Xmx" + System.getProperty("mulligan.memory", "4g"));
        command.add("-Dtinylog.level=warn");
        command.add("-Dfile.encoding=UTF-8");
        command.add("-Dmulligan.launcher=1");          // tells the app it can update itself
        command.add("-Dmulligan.home=" + home);
        command.add("-cp");
        // Mulligan's own classes first: its corrected copies of a few engine classes must win.
        command.add(self + java.io.File.pathSeparator + engine.resolve(ENGINE_JAR));
        command.add("dev.mulligan.app.Main");
        command.add(engine.toString());
        command.add(home.resolve("decks").toString());
        command.add(home.resolve("data").toString());
        Path log = home.resolve("data").resolve("logs").resolve("start.log");
        ProcessBuilder game = new ProcessBuilder(command).directory(home.toFile()).redirectErrorStream(true);
        if (System.getenv("MULLIGAN_SETUP_CHECK") != null) {    // automated check: can this Java run the engine at all?
            List<String> check = List.of(java(false), "-Xmx2g", "-Djava.awt.headless=true", "-Dtinylog.level=error", "-cp", command.get(command.indexOf("-cp") + 1),
                    "dev.mulligan.forge.PreconsCheck", engine.toString(), home.resolve("data").toString());
            System.exit(new ProcessBuilder(check).inheritIO().start().waitFor());
        }
        if (System.getenv("MULLIGAN_SETUP_YES") != null) {      // automated checks: wait and pass the result on
            int code = game.inheritIO().start().waitFor();
            System.exit(code);
        }
        game.redirectOutput(log.toFile()).start();
    }

    // ---- showing progress ----------------------------------------------------------------

    static final class PrintProgress implements Progress {
        private long last = -1;
        public void step(String words) { System.out.println(words + " ..."); }
        public void bytes(long done, long total) {
            long tenth = total > 0 ? done * 10 / total : 0;
            if (tenth != last) { last = tenth; System.out.println("  " + done / 1_000_000 + " of " + total / 1_000_000 + " MB"); }
        }
        public void close() { }
    }

    static final class WindowProgress implements Progress {
        private final javax.swing.JFrame frame = new javax.swing.JFrame("Mulligan: first-time set-up");
        private final javax.swing.JLabel label = new javax.swing.JLabel("Starting");
        private final javax.swing.JProgressBar bar = new javax.swing.JProgressBar(0, 1000);

        WindowProgress() {
            javax.swing.SwingUtilities.invokeLater(() -> {
                javax.swing.JPanel panel = new javax.swing.JPanel(new java.awt.BorderLayout(0, 12));
                panel.setBorder(javax.swing.BorderFactory.createEmptyBorder(20, 24, 20, 24));
                panel.add(label, java.awt.BorderLayout.NORTH);
                bar.setPreferredSize(new java.awt.Dimension(420, 22));
                bar.setStringPainted(true);
                bar.setString("");
                panel.add(bar, java.awt.BorderLayout.CENTER);
                panel.add(new javax.swing.JLabel("This happens only once. Closing this window stops the set-up."), java.awt.BorderLayout.SOUTH);
                try (java.io.InputStream icon = Launcher.class.getResourceAsStream("/icons/icon-256.png")) {
                    if (icon != null) frame.setIconImage(javax.imageio.ImageIO.read(icon));
                } catch (Exception ignored) { }
                frame.setContentPane(panel);
                frame.setDefaultCloseOperation(javax.swing.JFrame.EXIT_ON_CLOSE);
                frame.pack();
                frame.setLocationRelativeTo(null);
                frame.setVisible(true);
            });
        }
        public void step(String words) { javax.swing.SwingUtilities.invokeLater(() -> label.setText(words + " ...")); }
        public void bytes(long done, long total) {
            javax.swing.SwingUtilities.invokeLater(() -> {
                bar.setIndeterminate(total <= 0);
                if (total > 0) {
                    bar.setValue((int) (done * 1000 / total));
                    bar.setString(done / 1_000_000 + " of " + total / 1_000_000 + " MB");
                } else bar.setString("");
            });
        }
        public void close() { javax.swing.SwingUtilities.invokeLater(frame::dispose); }
    }
}
