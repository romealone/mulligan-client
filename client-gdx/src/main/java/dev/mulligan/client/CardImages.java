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
    private static final long PAUSE_MILLIS = 150;        // Scryfall asks for 50 to 100 ms between requests to its lookup service
    /** How many cards one lookup may ask about (Scryfall's limit for /cards/collection). */
    private static final int BATCH = 75;
    /** Picture files fetched at the same time. The file servers have no stated limit; this stays modest on purpose. */
    private static final int DOWNLOADS = 4;

    private final Path dir;
    private final String base;
    private volatile boolean enabled;

    private record Key(String name, Size size) {}
    private final Map<Key, Texture> textures = new LinkedHashMap<>(64, 0.75f, true);   // render thread only
    private final Map<Key, byte[]> ready = new ConcurrentHashMap<>();                    // downloaded or read, not yet a texture
    private final Set<Key> pending = ConcurrentHashMap.newKeySet();
    private final Map<Key, Long> failed = new ConcurrentHashMap<>();
    // Three lines of work, so that nothing waits behind something slower than itself:
    private final LinkedBlockingDeque<Key> diskQueue = new LinkedBlockingDeque<>();     // pictures already on this computer
    private final LinkedBlockingDeque<Key> queue = new LinkedBlockingDeque<>();         // pictures whose address must be asked for
    private final LinkedBlockingDeque<Key> fetchQueue = new LinkedBlockingDeque<>();    // pictures whose address is known
    private final Map<Key, String> addressOf = new ConcurrentHashMap<>();
    /** Card name in lower case to its picture addresses by size, as Scryfall last told us. */
    private final Map<String, Map<String, String>> addresses = new ConcurrentHashMap<>();
    private volatile String lastProblem = "";
    private boolean started;
    private volatile boolean batchLookup = true;        // switched off for the session if the batched lookup does not answer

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
                    if (toDiskOnly) { diskOnly.add(key); enqueue(key, false); }    // whole decks, in the background, at the back
                    else enqueue(key, true);                                        // a game is waiting for these
                } else if (!toDiskOnly) {
                    bringForward(key);                                              // already waiting at the back
                }
            }
        }
    }

    /** True once the small picture is ready to draw, or known to be unobtainable. Render thread only. */
    boolean settled(String cardKey) {
        if (!enabled || cardKey == null) return true;
        Key key = new Key(cardKey, Size.SMALL);
        return textures.containsKey(key) || ready.containsKey(key) || failed.containsKey(key);
    }

    /** Pictures still waiting to be fetched or read. */
    int waiting() { return pending.size(); }

    void setEnabled(boolean on) { enabled = on; if (!on) { pending.removeAll(queue); pending.removeAll(fetchQueue); queue.clear(); fetchQueue.clear(); } }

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
            enqueue(key, true);                                    // anything on screen goes ahead of background fetching
        } else if (diskOnly.remove(key)) {
            bringForward(key);                                     // it was waiting as background work: it is wanted now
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

    private void enqueue(Key key, boolean front) {
        LinkedBlockingDeque<Key> line = Files.isRegularFile(dir.resolve(fileName(key))) ? diskQueue : queue;
        if (front) line.addFirst(key); else line.addLast(key);
        startWorkers();
    }

    private void bringForward(Key key) {
        if (queue.remove(key)) queue.addFirst(key);
        else if (fetchQueue.remove(key)) fetchQueue.addFirst(key);
        else if (diskQueue.remove(key)) diskQueue.addFirst(key);
    }

    private synchronized void startWorkers() {
        if (started) return;
        started = true;
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(10)).build();
        start("mulligan-pictures-disk", this::readFromDisk);
        start("mulligan-pictures-lookup", () -> lookUp(http));
        for (int i = 1; i <= DOWNLOADS; i++) start("mulligan-pictures-fetch-" + i, () -> download(http));
    }

    private static void start(String name, Runnable work) {
        Thread t = new Thread(work, name);
        t.setDaemon(true);
        t.start();
    }

    /** Hands a fetched or read picture over, or notes that it could not be had. */
    private void finish(Key key, byte[] bytes, boolean save) {
        try {
            if (bytes == null) { failed.put(key, System.currentTimeMillis()); diskOnly.remove(key); return; }
            if (save) {
                Files.createDirectories(dir);
                Files.write(dir.resolve(fileName(key)), bytes);
            }
            if (!diskOnly.remove(key)) ready.put(key, bytes);
            if (Gdx.graphics != null) Gdx.graphics.requestRendering();
        } catch (Exception e) {
            problem(key, e);
        } finally {
            pending.remove(key);
        }
    }

    private void problem(Key key, Exception e) {
        failed.put(key, System.currentTimeMillis());
        pending.remove(key);
        lastProblem = "Could not get pictures: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage());
        long now = System.currentTimeMillis();
        if (now - problemPrinted > 30_000) {              // into the run's log, but not once per picture
            problemPrinted = now;
            System.out.println("Pictures: " + lastProblem + " (" + key.name() + ")");
        }
    }
    private volatile long problemPrinted;

    /** Pictures that are already on this computer: read at once, never behind a download. */
    private void readFromDisk() {
        while (true) {
            Key key;
            try { key = diskQueue.take(); } catch (InterruptedException e) { return; }
            try {
                Path file = dir.resolve(fileName(key));
                if (diskOnly.contains(key)) { diskOnly.remove(key); pending.remove(key); continue; }    // only had to be there
                byte[] bytes = Files.readAllBytes(file);
                if (key.name().startsWith("token:") && Files.exists(dir.resolve(fileName(key) + ".copy"))) copies.add(key.name());
                finish(key, bytes, false);
            } catch (Exception e) {
                queue.addFirst(key);                       // unreadable: fetch it again
            }
        }
    }

    /**
     * Finds out where pictures are. Only this line talks to Scryfall's lookup service: one
     * question at a time with a pause after each, and up to 75 cards per question.
     */
    private void lookUp(HttpClient http) {
        while (true) {
            Key first;
            try { first = queue.take(); } catch (InterruptedException e) { return; }
            java.util.List<Key> batch = new java.util.ArrayList<>();
            int handled = 0;
            try {
                if (!enabled) { pending.remove(first); continue; }
                if (first.name().startsWith("token:")) {
                    finish(first, fetchToken(http, first), true);
                    Thread.sleep(PAUSE_MILLIS);
                    continue;
                }
                // Everything else that is waiting and fits goes into the same question.
                java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
                batch.add(first);
                names.add(first.name());
                for (Key k : queue) {
                    if (k.name().startsWith("token:")) continue;
                    if (names.size() >= BATCH && !names.contains(k.name())) continue;
                    names.add(k.name());
                    batch.add(k);
                }
                queue.removeAll(batch.subList(1, batch.size()));

                java.util.List<String> unknown = new java.util.ArrayList<>();
                for (String n : names) if (!addresses.containsKey(n.toLowerCase(java.util.Locale.ROOT))) unknown.add(n);
                if (batchLookup && !unknown.isEmpty()) {
                    askForMany(http, unknown);
                    Thread.sleep(PAUSE_MILLIS);
                }
                for (Key k : batch) {
                    handled++;
                    Map<String, String> known = addresses.get(k.name().toLowerCase(java.util.Locale.ROOT));
                    String address = known == null ? null : known.get(k.size().version);
                    if (address != null) {
                        addressOf.put(k, address);
                        if (diskOnly.contains(k)) fetchQueue.addLast(k); else fetchQueue.addFirst(k);
                    } else {
                        // Not found by its exact name (one face of a two-faced card, a spelling difference): ask the forgiving way.
                        byte[] bytes = fetch(http, k, "exact");
                        if (bytes == null) { Thread.sleep(PAUSE_MILLIS); bytes = fetch(http, k, "fuzzy"); }
                        finish(k, bytes, true);
                        Thread.sleep(PAUSE_MILLIS);
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                if (batch.isEmpty()) problem(first, e);
                for (int i = Math.max(0, handled - 1); i < batch.size(); i++) problem(batch.get(i), e);   // nobody is left waiting for ever
            }
        }
    }

    /** One question to Scryfall about many cards. Fills {@link #addresses} with what it learns. */
    private void askForMany(HttpClient http, java.util.List<String> names) throws Exception {
        StringBuilder body = new StringBuilder("{\"identifiers\":[");
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) body.append(',');
            body.append("{\"name\":\"").append(names.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append("\"}");
        }
        body.append("]}");
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/cards/collection")).timeout(Duration.ofSeconds(30))
                .header("User-Agent", USER_AGENT).header("Accept", "application/json").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)).build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() == 429) { lastProblem = "Scryfall asked us to slow down."; Thread.sleep(5000); return; }
        if (res.statusCode() != 200) { batchLookup = false; return; }        // not available: one card at a time from here on
        learn(res.body(), names, addresses);
    }

    /** Reads Scryfall's answer about many cards and notes the picture addresses of those that were asked for by name. */
    static void learn(String json, java.util.List<String> asked, Map<String, Map<String, String>> into) {
        com.badlogic.gdx.utils.JsonValue data = new com.badlogic.gdx.utils.JsonReader().parse(json).get("data");
        if (data == null) return;
        for (com.badlogic.gdx.utils.JsonValue card = data.child; card != null; card = card.next) {
            String cardName = card.getString("name", "");
            com.badlogic.gdx.utils.JsonValue faces = card.get("card_faces");
            for (String want : asked) {
                String lower = want.toLowerCase(java.util.Locale.ROOT);
                if (into.containsKey(lower)) continue;
                com.badlogic.gdx.utils.JsonValue pictures = null;
                if (faces != null) {
                    for (com.badlogic.gdx.utils.JsonValue face = faces.child; face != null; face = face.next)
                        if (want.equalsIgnoreCase(face.getString("name", "")) && face.get("image_uris") != null) pictures = face.get("image_uris");
                }
                boolean whole = want.equalsIgnoreCase(cardName);
                if (pictures == null && !whole) continue;                     // this card is not the one asked for
                if (pictures == null) pictures = card.get("image_uris");
                if (pictures == null && faces != null && faces.child != null) pictures = faces.child.get("image_uris");
                if (pictures == null) continue;
                Map<String, String> bySize = new java.util.HashMap<>();
                for (com.badlogic.gdx.utils.JsonValue p = pictures.child; p != null; p = p.next) if (p.isString()) bySize.put(p.name, p.asString());
                into.put(lower, bySize);
            }
        }
    }

    /** Fetches picture files whose address is known, a few at a time. */
    private void download(HttpClient http) {
        while (true) {
            Key key;
            try { key = fetchQueue.take(); } catch (InterruptedException e) { return; }
            try {
                String address = addressOf.remove(key);
                if (!enabled || address == null) { pending.remove(key); continue; }
                HttpRequest req = HttpRequest.newBuilder(URI.create(address)).timeout(Duration.ofSeconds(20))
                        .header("User-Agent", USER_AGENT).header("Accept", "image/jpeg, image/*;q=0.9, */*;q=0.5").GET().build();
                HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
                if (res.statusCode() == 429 || res.statusCode() == 503) {    // asked to ease off: wait, and let this one be asked for again later
                    lastProblem = "The picture server asked us to slow down.";
                    Thread.sleep(3000);
                    finish(key, null, false);
                    continue;
                }
                finish(key, res.statusCode() == 200 && res.body().length >= 500 ? res.body() : null, true);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                problem(key, e);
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
