package dev.mulligan.client;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;

/**
 * Card pictures, fetched from Scryfall by this player's own computer the first time a card
 * is seen and kept on disk afterwards.
 *
 * <p>Rules this class holds to, from Scryfall's API guidelines: one request at a time with
 * a pause between them, a User-Agent that names the app, whole unmodified card images, and
 * nothing passed on to anyone else. Every card can also be drawn as text, so a picture that
 * is missing, slow or switched off never blocks the game.
 *
 * <p>{@link #get} is called from the render thread and never waits: it returns the picture
 * if it is ready and otherwise queues it.
 */
final class CardImages {

    enum Size {
        /** 146 x 204: board and hand. */
        SMALL("small", 400),
        /** 488 x 680: the large card under the mouse. */
        NORMAL("normal", 40);

        final String version;
        final int keep;            // how many textures of this size stay in memory
        Size(String version, int keep) { this.version = version; this.keep = keep; }
    }

    /** Width divided by height of a card image. */
    static final float ASPECT = 488f / 680f;

    private static final String USER_AGENT = "Mulligan/0.1 (unofficial fan project; card images on demand)";
    private static final long PAUSE_MILLIS = 150;        // Scryfall asks for 50 to 100 ms between requests

    private final Path dir;
    private final String base;
    private volatile boolean enabled;

    private record Key(String name, Size size) {}
    private final Map<Key, Texture> textures = new LinkedHashMap<>(64, 0.75f, true);   // render thread only
    private final Map<Key, byte[]> ready = new ConcurrentHashMap<>();                    // downloaded or read, not yet a texture
    private final Set<Key> pending = ConcurrentHashMap.newKeySet();
    private final Map<Key, Long> failed = new ConcurrentHashMap<>();
    private final LinkedBlockingDeque<Key> queue = new LinkedBlockingDeque<>();
    private volatile String lastProblem = "";
    private Thread worker;

    CardImages(Path dir, boolean enabled) {
        this.dir = dir;
        this.enabled = enabled;
        String override = System.getenv("MULLIGAN_IMAGE_BASE");          // automated checks point this at a local server
        this.base = override != null ? override : "https://api.scryfall.com";
    }

    private final Set<Key> diskOnly = ConcurrentHashMap.newKeySet();
    private final Set<String> copies = ConcurrentHashMap.newKeySet();

    /** True if this token's picture is really the picture of the card it copies, so it should be marked as a token. */
    boolean isCopyArt(String cardKey) { return cardKey != null && copies.contains(cardKey); }

    /**
     * Gets pictures ahead of time so cards do not show up bare.
     *
     * @param toDiskOnly true to only make sure the files are in the cache folder (both sizes,
     *                   for whole decks in the background); false to also hold the small ones
     *                   ready to draw (for a game about to start)
     */
    void preload(java.util.Collection<String> cardKeys, boolean toDiskOnly) {
        if (!enabled) return;
        for (Size size : toDiskOnly ? new Size[]{Size.SMALL, Size.NORMAL} : new Size[]{Size.SMALL}) {
            for (String name : cardKeys) {
                if (name == null || name.startsWith("token:")) continue;
                Key key = new Key(name, size);
                if (!toDiskOnly) diskOnly.remove(key);
                if (ready.containsKey(key) || failed.containsKey(key)) continue;
                if (toDiskOnly && Files.isRegularFile(dir.resolve(fileName(key)))) continue;
                if (pending.add(key)) {
                    if (toDiskOnly) { diskOnly.add(key); queue.addLast(key); }     // whole decks, in the background, at the back
                    else queue.addFirst(key);                                       // a game is waiting for these
                } else if (!toDiskOnly && queue.remove(key)) {
                    queue.addFirst(key);                                            // already waiting at the back: bring it forward
                }
            }
        }
        if (!queue.isEmpty()) startWorker();
    }

    /** True once the small picture is ready to draw, or known to be unobtainable. Render thread only. */
    boolean settled(String cardKey) {
        if (!enabled || cardKey == null) return true;
        Key key = new Key(cardKey, Size.SMALL);
        return textures.containsKey(key) || ready.containsKey(key) || failed.containsKey(key);
    }

    /** Pictures still waiting to be fetched or read. */
    int waiting() { return pending.size(); }

    void setEnabled(boolean on) { enabled = on; if (!on) queue.clear(); }

    boolean enabled() { return enabled; }

    /** The last thing that went wrong fetching a picture, for the settings screen. */
    String lastProblem() { return lastProblem; }

    /**
     * The picture for a card, or null if it is not ready, cannot be had, or pictures are off.
     * Tokens and hidden cards have no picture here; they stay as text.
     */
    Texture get(String cardKey, Size size) {
        if (!enabled || cardKey == null) return null;
        Key key = new Key(cardKey, size);
        Texture t = textures.get(key);
        if (t != null) return t;
        byte[] bytes = ready.remove(key);
        if (bytes != null) {
            try {
                Pixmap pm = new Pixmap(bytes, 0, bytes.length);
                t = new Texture(pm);
                t.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
                pm.dispose();
                textures.put(key, t);
                trim(size);
                return t;
            } catch (RuntimeException e) {
                failed.put(key, System.currentTimeMillis());
                lastProblem = "A downloaded picture could not be read (" + cardKey + ").";
                return null;
            }
        }
        Long failedAt = failed.get(key);
        if (failedAt != null && System.currentTimeMillis() - failedAt < 5 * 60_000) return null;
        if (pending.add(key)) {
            queue.addFirst(key);                                   // anything on screen goes ahead of background fetching
            startWorker();
        } else if (diskOnly.remove(key) && queue.remove(key)) {
            queue.addFirst(key);                                   // it was waiting as background work: it is wanted now
        }
        return null;
    }

    private void trim(Size size) {
        int count = 0;
        for (Key k : textures.keySet()) if (k.size() == size) count++;
        Iterator<Map.Entry<Key, Texture>> it = textures.entrySet().iterator();   // least recently used first
        while (count > size.keep && it.hasNext()) {
            Map.Entry<Key, Texture> e = it.next();
            if (e.getKey().size() != size) continue;
            e.getValue().dispose();
            it.remove();
            count--;
        }
    }

    void dispose() {
        for (Texture t : textures.values()) t.dispose();
        textures.clear();
    }

    private static String fileName(Key key) {
        // Plain ASCII only: some systems cannot store other characters in file names at all.
        StringBuilder sb = new StringBuilder();
        for (char ch : key.name().toCharArray()) {
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == ' ' || ch == '.' || ch == '_' || ch == '-') sb.append(ch);
            else if (ch < 128) sb.append('_');
            else sb.append('~').append(Integer.toHexString(ch));
        }
        return sb + "." + key.size().version + ".jpg";
    }

    private synchronized void startWorker() {
        if (worker != null && worker.isAlive()) return;
        worker = new Thread(this::work, "mulligan-card-images");
        worker.setDaemon(true);
        worker.start();
    }

    private void work() {
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(10)).build();
        while (true) {
            Key key;
            try { key = queue.take(); } catch (InterruptedException e) { return; }
            try {
                if (!enabled) continue;
                Path file = dir.resolve(fileName(key));
                byte[] bytes;
                if (Files.isRegularFile(file) && diskOnly.contains(key)) { diskOnly.remove(key); continue; }   // already cached
                if (Files.isRegularFile(file)) {
                    bytes = Files.readAllBytes(file);
                    if (key.name().startsWith("token:") && Files.exists(dir.resolve(fileName(key) + ".copy"))) copies.add(key.name());
                } else {
                    if (key.name().startsWith("token:")) bytes = fetchToken(http, key);
                    else {
                        bytes = fetch(http, key, "exact");
                        if (bytes == null) bytes = fetch(http, key, "fuzzy");  // one face of a two-faced card, small spelling differences
                    }
                    Thread.sleep(PAUSE_MILLIS);
                    if (bytes == null) { failed.put(key, System.currentTimeMillis()); continue; }
                    Files.createDirectories(dir);
                    Files.write(file, bytes);
                }
                if (!diskOnly.remove(key)) ready.put(key, bytes);
                if (Gdx.graphics != null) Gdx.graphics.requestRendering();
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                failed.put(key, System.currentTimeMillis());
                lastProblem = "Could not get pictures: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage());
            } finally {
                pending.remove(key);
            }
        }
    }

    /**
     * A token's picture. Tokens are keyed "token:Name:power/toughness". Scryfall is searched for
     * token cards of that exact name (and size, when it has one), oldest printing first, and
     * the first hit's picture is used.
     */
    private byte[] fetchToken(HttpClient http, Key key) throws Exception {
        String[] parts = key.name().split(":", 3);
        String name = parts.length > 1 ? parts[1].strip() : "";
        if (name.endsWith(" Token")) name = name.substring(0, name.length() - 6).strip();
        if (name.isEmpty()) return null;
        String size = "";
        if (parts.length > 2 && parts[2].matches("-?\\d+/-?\\d+")) {
            String[] pt = parts[2].split("/");
            size = " pow=" + pt[0] + " tou=" + pt[1];
        }
        String picture = tokenPictureUrl(http, "!\"" + name + "\" t:token" + size, key.size().version);
        if (picture == null && !size.isEmpty()) {                    // counters or effects have changed its size: any printing will do
            Thread.sleep(PAUSE_MILLIS);
            picture = tokenPictureUrl(http, "!\"" + name + "\" t:token", key.size().version);
        }
        if (picture == null) {
            // No token card of that name: it is a token copy of a real card. Use that card's picture; the table writes "Token" on it.
            Thread.sleep(PAUSE_MILLIS);
            byte[] card = fetch(http, new Key(name, key.size()), "exact");
            if (card != null) {
                copies.add(key.name());
                Files.createDirectories(dir);
                Files.write(dir.resolve(fileName(key) + ".copy"), new byte[0]);
            }
            return card;
        }
        Thread.sleep(PAUSE_MILLIS);
        HttpRequest req = HttpRequest.newBuilder(URI.create(picture)).timeout(Duration.ofSeconds(20))
                .header("User-Agent", USER_AGENT).header("Accept", "image/jpeg, image/*;q=0.9, */*;q=0.5").GET().build();
        HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        return res.statusCode() == 200 && res.body().length >= 500 ? res.body() : null;
    }

    /** The picture address of the oldest printing matching a Scryfall search, or null if nothing matches. */
    private String tokenPictureUrl(HttpClient http, String query, String version) throws Exception {
        String url = base + "/cards/search?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8) + "&order=released&dir=asc&unique=prints";
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                .header("User-Agent", USER_AGENT).header("Accept", "application/json").GET().build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() == 429) { Thread.sleep(2000); lastProblem = "Scryfall asked us to slow down."; return null; }
        if (res.statusCode() != 200) return null;                      // 404 means no such token
        return firstPicture(res.body(), version);
    }

    /** Pulls the first picture address of the wanted size out of a Scryfall search answer. The list is already oldest first. */
    static String firstPicture(String json, String version) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"" + version + "\"\\s*:\\s*\"(https?://[^\"]+)\"").matcher(json);
        return m.find() ? m.group(1).replace("\\u0026", "&").replace("\\/", "/") : null;
    }

    private byte[] fetch(HttpClient http, Key key, String mode) throws Exception {
        String url = base + "/cards/named?" + mode + "=" + URLEncoder.encode(key.name(), StandardCharsets.UTF_8)
                + "&format=image&version=" + key.size().version;
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                .header("User-Agent", USER_AGENT).header("Accept", "image/jpeg, image/*;q=0.9, */*;q=0.5").GET().build();
        HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (res.statusCode() == 429) { Thread.sleep(2000); lastProblem = "Scryfall asked us to slow down."; return null; }
        if (res.statusCode() != 200 || res.body().length < 500) {
            if (res.statusCode() != 404) lastProblem = "Scryfall answered " + res.statusCode() + " for " + key.name() + ".";
            return null;
        }
        return res.body();
    }
}
