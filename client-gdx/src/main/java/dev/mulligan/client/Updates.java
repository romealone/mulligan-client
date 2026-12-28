package dev.mulligan.client;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Properties;

/**
 * Updating from inside the app. It asks GitHub what the newest build of mulligan-client is,
 * and if that is not the one running, downloads the new program file into the Mulligan folder
 * in the user's home folder and starts the app again on it. Nothing else is needed on the
 * computer: no git, no copy of the project.
 *
 * <p>Only the program file is replaced (about 1 MB). The Java that came with the download and
 * the rules engine stay as they are; a build that needs a newer engine fetches it on its
 * first start, the same way the first start did.
 */
final class Updates {
    enum State { IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, FAILED }

    private static final String LATEST = "https://api.github.com/repos/romealone/mulligan-client/releases/tags/latest";
    private static final String FILE = "mulligan-app.jar";

    private volatile State state = State.IDLE;
    private volatile String words = "";
    private volatile String address;          // where the new program file is

    State state() { return state; }
    String words() { return words; }

    /** Updating needs the app to have been started by its launcher, which is what knows how to switch to a new file. */
    static boolean possible() { return System.getProperty("mulligan.launcher") != null && System.getProperty("mulligan.home") != null; }

    /** What this build is: the commit it was built from, and when. */
    static Properties running() {
        Properties p = new Properties();
        try (InputStream in = Updates.class.getResourceAsStream("/mulligan-version.txt")) { if (in != null) p.load(in); } catch (Exception ignored) { }
        return p;
    }

    static String runningWords() {
        Properties p = running();
        String commit = p.getProperty("commit", "");
        String built = p.getProperty("built", "");
        String when = "";
        try { when = java.time.Instant.ofEpochSecond(Long.parseLong(built)).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString(); } catch (Exception ignored) { }
        return commit.length() >= 7 ? "build " + commit.substring(0, 7) + (when.isEmpty() ? "" : " of " + when) : "a build made on this computer";
    }

    void check() {
        if (state == State.CHECKING || state == State.DOWNLOADING) return;
        state = State.CHECKING;
        words = "Looking for a newer build...";
        background(() -> {
            HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(10)).build();
            HttpRequest req = HttpRequest.newBuilder(URI.create(System.getProperty("mulligan.updateUrl", LATEST))).timeout(Duration.ofSeconds(20))
                    .header("User-Agent", "Mulligan").header("Accept", "application/vnd.github+json").GET().build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() == 404) { fail("The download page could not be read. While the project is private on GitHub, the app cannot fetch updates."); return; }
            if (res.statusCode() == 403 || res.statusCode() == 429) { fail("GitHub asked to wait before checking again. Try in an hour."); return; }
            if (res.statusCode() != 200) { fail("GitHub answered " + res.statusCode() + "."); return; }
            com.badlogic.gdx.utils.JsonValue release = new com.badlogic.gdx.utils.JsonReader().parse(res.body());
            String newest = "";
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("commit ([0-9a-f]{40})").matcher(release.getString("body", ""));
            if (m.find()) newest = m.group(1);
            String found = null;
            com.badlogic.gdx.utils.JsonValue assets = release.get("assets");
            if (assets != null) for (com.badlogic.gdx.utils.JsonValue a = assets.child; a != null; a = a.next)
                if (FILE.equals(a.getString("name", ""))) found = a.getString("browser_download_url", null);
            if (found == null || newest.isEmpty()) { fail("The newest build has no program file yet. Try again in a few minutes."); return; }
            if (newest.equals(running().getProperty("commit", ""))) { state = State.CURRENT; words = "You have the newest version (" + runningWords() + ")."; return; }
            address = found;
            state = State.AVAILABLE;
            words = "Newer version " + newest.substring(0, 7) + " is ready. You have " + runningWords() + ".";
        });
    }

    /** Downloads the new program file; then {@code restart} is run (on this background thread) to start the app again. */
    void install(Runnable restart) {
        if (state != State.AVAILABLE || address == null) return;
        state = State.DOWNLOADING;
        words = "Downloading the update...";
        background(() -> {
            Path dir = Path.of(System.getProperty("mulligan.home"), "update");
            Files.createDirectories(dir);
            Path part = dir.resolve(FILE + ".part");
            HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(10)).build();
            HttpRequest req = HttpRequest.newBuilder(URI.create(address)).timeout(Duration.ofSeconds(120)).header("User-Agent", "Mulligan").GET().build();
            HttpResponse<InputStream> res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (res.statusCode() != 200) { fail("The download answered " + res.statusCode() + "."); return; }
            try (InputStream in = res.body(); OutputStream out = Files.newOutputStream(part)) { in.transferTo(out); }
            // Never switch to a file that is not a whole Mulligan program.
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(part.toFile())) {
                if (zip.getEntry("dev/mulligan/app/Launcher.class") == null || zip.getEntry("mulligan-version.txt") == null) {
                    fail("The downloaded file is not a Mulligan program file."); return;
                }
            }
            // Each update gets a file name of its own. The game may be running from the last one, and
            // Windows does not let a file in use be replaced ("The process cannot access the file").
            // The launcher picks the newest file in this folder and clears out the older ones.
            String stamp;
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(part.toFile()); InputStream in = zip.getInputStream(zip.getEntry("mulligan-version.txt"))) {
                java.util.Properties p = new java.util.Properties();
                p.load(in);
                stamp = p.getProperty("built", "").trim().replaceAll("[^0-9]", "");
            }
            if (stamp.isEmpty()) stamp = String.valueOf(System.currentTimeMillis() / 1000);
            Path target = dir.resolve("mulligan-app-" + stamp + ".jar");
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            downloaded = target;
            words = "Starting again...";
            restart.run();
        });
    }

    /** The program file the last update was saved as. */
    private static volatile Path downloaded;

    /** Starts the app again through the launcher inside the freshly downloaded file. */
    static void startAgain() throws Exception {
        Path home = Path.of(System.getProperty("mulligan.home"));
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        String java = Path.of(System.getProperty("java.home"), "bin", windows ? "javaw.exe" : "java").toString();
        new ProcessBuilder(java, "-Xmx256m", "-Dmulligan.home=" + home, "-cp", (downloaded != null ? downloaded : home.resolve("update").resolve(FILE)).toString(), "dev.mulligan.app.Launcher")
                .directory(home.toFile()).redirectErrorStream(true)
                .redirectOutput(home.resolve("data").resolve("logs").resolve("restart.log").toFile()).start();
    }

    private interface Work { void run() throws Exception; }

    private void background(Work work) {
        Thread t = new Thread(() -> {
            try { work.run(); }
            catch (Exception e) { fail("It did not work: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage()) + ". Is the internet connection up?"); }
            if (com.badlogic.gdx.Gdx.graphics != null) com.badlogic.gdx.Gdx.graphics.requestRendering();
        }, "mulligan-update");
        t.setDaemon(true);
        t.start();
    }

    private void fail(String why) { state = State.FAILED; words = why; }
}
