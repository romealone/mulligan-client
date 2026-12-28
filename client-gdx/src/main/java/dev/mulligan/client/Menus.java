package dev.mulligan.client;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.Align;
import dev.mulligan.client.TableApp.Screen;
import dev.mulligan.deckio.Deck;
import dev.mulligan.deckio.Deck.Entry;
import dev.mulligan.deckio.Deck.Section;
import dev.mulligan.deckio.DecklistParser;
import dev.mulligan.deckio.DecklistWriter;
import dev.mulligan.deckio.FormatRules;
import dev.mulligan.host.LocalServices;
import dev.mulligan.protocol.View;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

/**
 * Everything before and around a game: home screen, solo set-up, the deck list, the deck
 * editor and a help page. Drawn with the toolkit in {@link TableApp}.
 *
 * <p>Every deck, made here or imported, is one text file in the decks folder.
 */
final class Menus {
    private final TableApp ui;
    private final LocalServices services;

    /** One file in the decks folder. */
    record DeckFile(Path path, Deck deck) {
        boolean commander() { return deck.count(Section.COMMANDER) > 0; }
        int cards() { return deck.count(Section.MAIN) + deck.count(Section.COMMANDER); }
        String summary() { return cards() + " cards" + (commander() ? ", Commander" : "") + (deck.count(Section.SIDEBOARD) > 0 ? ", sideboard " + deck.count(Section.SIDEBOARD) : ""); }
    }

    // ---- preconstructed decks that come with the rules engine ------------------------------------

    private List<DeckFile> stock;                                  // null until first asked for
    private final Map<Path, String> stockNote = new HashMap<>();   // "Precon 2025" and the like, shown in the list

    private static final java.util.regex.Pattern PRECON_NAME = java.util.regex.Pattern.compile("^(.*?)\\s*\\[([A-Za-z0-9]+)\\]\\s*\\[(\\d{4})\\]$");

    /** Every precon, read once. They are files inside the engine's folder: listed and played, never edited. */
    private List<DeckFile> stockDecks() {
        if (stock != null) return stock;
        List<DeckFile> out = new ArrayList<>();
        for (Path dir : services.stockDeckDirs()) {
            if (!Files.isDirectory(dir)) continue;
            if (sets.isEmpty() && dir.getParent() != null && dir.getParent().getParent() != null) readSets(dir.getParent().getParent().resolve("editions"));
            try (Stream<Path> files = Files.list(dir)) {
                for (Path f : (Iterable<Path>) files.sorted()::iterator) {
                    if (!f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".dck")) continue;
                    try {
                        String text = Files.readString(f);
                        Deck d = DecklistParser.parse(f.getFileName().toString().replaceFirst("\\.[^.]*$", ""), text);
                        if (d.entries().isEmpty()) continue;
                        String note = "Precon";
                        java.util.regex.Matcher m = PRECON_NAME.matcher(d.name());
                        if (m.matches()) {                       // "Abzan Armor [TDC] [2025]"
                            d = new Deck(m.group(1), d.entries(), d.warnings());
                            note = "Precon " + m.group(3);
                        }
                        out.add(new DeckFile(f, d));
                        stockNote.put(f, note);
                        // Which set it came out in: the code in the file name, else a "Set=" line in the file.
                        String code = m.matches() ? m.group(2) : null;
                        if (code == null) {
                            java.util.regex.Matcher inFile = SET_LINE.matcher(text);
                            if (inFile.find()) code = inFile.group(1);
                        }
                        stockSet.put(f, code == null ? "" : code.toUpperCase(Locale.ROOT));
                        if (m.matches()) stockYear.put(f, m.group(3));
                    } catch (IOException | RuntimeException e) {
                        // one unreadable file: leave it out
                    }
                }
            } catch (IOException e) {
                // no precons folder: the player's own decks are still there
            }
        }
        // Newest set first, then older and older; inside a set, by name. Decks of no known set come last.
        out.sort(Comparator.comparing((DeckFile d) -> setDate(d.path())).reversed()
                .thenComparing(d -> setTitle(d.path()))
                .thenComparing(d -> d.deck().name().toLowerCase(Locale.ROOT)));
        // The engine keeps some decks twice, once with the year in the file name and once without. One is enough.
        Map<String, DeckFile> dated = new HashMap<>();
        for (DeckFile d : out) if (!stockNote.get(d.path()).equals("Precon")) dated.put(d.commander() + "|" + d.deck().name().toLowerCase(Locale.ROOT), d);
        out.removeIf(d -> stockNote.get(d.path()).equals("Precon") && dated.containsKey(d.commander() + "|" + d.deck().name().toLowerCase(Locale.ROOT)));
        stock = out;
        return out;
    }

    private boolean isStock(DeckFile d) { return stockNote.containsKey(d.path()); }

    // ---- which set a precon belongs to -------------------------------------------------------------
    private record SetInfo(String name, String date) {}
    private final Map<String, SetInfo> sets = new HashMap<>();          // by set code, from the engine's list of sets
    private final Map<Path, String> stockSet = new HashMap<>();         // precon file to set code ("" when unknown)
    private final Map<Path, String> stockYear = new HashMap<>();
    private final java.util.Set<Path> headers = new java.util.HashSet<>();   // made-up rows that only carry a set's title
    private final Map<String, String> identities = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.regex.Pattern SET_LINE = java.util.regex.Pattern.compile("(?m)^Set=([A-Za-z0-9]+)\\s*$");

    /** The engine keeps one small file per set with its code, name and release date. */
    private void readSets(Path dir) {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                String code = null, name = null, date = null;
                try (java.io.BufferedReader in = Files.newBufferedReader(f)) {
                    String l;
                    for (int n = 0; n < 12 && (l = in.readLine()) != null; n++) {
                        if (l.startsWith("Code=")) code = l.substring(5).strip();
                        else if (l.startsWith("Name=")) name = l.substring(5).strip();
                        else if (l.startsWith("Date=")) date = l.substring(5).strip();
                    }
                } catch (IOException | RuntimeException e) {
                    continue;
                }
                if (code != null && name != null) sets.put(code.toUpperCase(Locale.ROOT), new SetInfo(name, date == null ? "" : date));
            }
        } catch (IOException e) {
            // no list of sets: precons are then grouped by the year in their name
        }
    }

    /** When a precon's set came out, as text that sorts by time ("2025-04-11"). */
    private String setDate(Path deck) {
        SetInfo set = sets.get(stockSet.getOrDefault(deck, ""));
        if (set != null && !set.date().isEmpty()) return set.date();
        return stockYear.getOrDefault(deck, "0000");
    }

    private String setTitle(Path deck) {
        String code = stockSet.getOrDefault(deck, "");
        SetInfo set = sets.get(code);
        String year = setDate(deck).substring(0, Math.min(4, setDate(deck).length()));
        if (set != null) return set.name() + (year.equals("0000") ? "" : "  \u00b7  " + year);
        return code.isEmpty() ? "Other precons" : code + (year.equals("0000") ? "" : "  \u00b7  " + year);
    }

    /** The commanders of a deck, by name. */
    private static List<String> commandersOf(Deck deck) {
        List<String> out = new ArrayList<>();
        for (Deck.Entry e : deck.entries()) if (e.section() == Section.COMMANDER) out.add(e.cardName());
        return out;
    }

    /** The colour identity of a deck's commanders together, in WUBRG order. */
    private String identityOf(Deck deck) {
        StringBuilder all = new StringBuilder();
        for (String name : commandersOf(deck)) all.append(identities.computeIfAbsent(name, services::colorIdentity));
        StringBuilder out = new StringBuilder();
        for (char c : "WUBRG".toCharArray()) if (all.indexOf(String.valueOf(c)) >= 0) out.append(c);
        return out.toString();
    }

    /** Which tab each deck list is on: true = Precons, false = Your Decks. Keyed by list. */
    private final Map<String, Boolean> onPrecons = new HashMap<>();

    /**
     * The bar above a deck list: the tabs "Your Decks" and "Precons", and a search box. Each list
     * has its own. A list starts on Precons when the player has no deck of their own for the format.
     */
    private float sourceBar(String id, List<DeckFile> fit, float x, float y, float w) {
        float s = ui.s, bh = 32 * s;
        boolean anyOwn = false;
        for (DeckFile d : fit) if (!isStock(d)) { anyOwn = true; break; }
        final boolean none = !anyOwn;
        boolean precons = onPrecons.computeIfAbsent(id, k -> none);
        ui.button(x, y, 124 * s, bh, "Your Decks", !precons, () -> onPrecons.put(id, false));
        ui.button(x + 130 * s, y, 104 * s, bh, "Precons", precons, () -> onPrecons.put(id, true));
        ui.textField("find-" + id, x + 244 * s, y, Math.max(120 * s, w - 244 * s), bh, "Search by name");
        return bh + 8 * s;
    }

    /** The decks a list shows: its tab's decks whose name has the words in its search box. */
    private List<DeckFile> shownIn(String id, List<DeckFile> fit) {
        boolean precons = Boolean.TRUE.equals(onPrecons.get(id));
        String want = ui.field("find-" + id).strip().toLowerCase(Locale.ROOT);
        List<DeckFile> out = new ArrayList<>();
        String lastTitle = null;
        for (DeckFile d : fit) {
            if (isStock(d) != precons) continue;
            if (!want.isEmpty()) {
                // the search looks at the deck's name and, for precons, its commander and its set
                String hay = d.deck().name().toLowerCase(Locale.ROOT);
                if (precons) hay += " " + String.join(" ", commandersOf(d.deck())).toLowerCase(Locale.ROOT) + " " + setTitle(d.path()).toLowerCase(Locale.ROOT)
                        + " " + stockSet.getOrDefault(d.path(), "").toLowerCase(Locale.ROOT);
                if (!hay.contains(want)) continue;
            }
            if (precons) {                                   // a title row above the first deck of each set
                String title = setTitle(d.path());
                if (!title.equals(lastTitle)) {
                    Path mark = Path.of("#set", title.replaceAll("[^A-Za-z0-9 ]", "_"));
                    headers.add(mark);
                    out.add(new DeckFile(mark, new Deck(title, List.of(), List.of())));
                    lastTitle = title;
                }
            }
            out.add(d);
        }
        return out;
    }

    /** A line for a list with nothing in it, saying why. */
    private void emptyNote(String id, float x, float y, float w) {
        boolean precons = Boolean.TRUE.equals(onPrecons.get(id));
        String say = !ui.field("find-" + id).isBlank() ? "No deck with that name here." : precons ? "No precons for this format."
                : "You have no decks of your own for this format yet. Build or import one under Decks, or pick a precon.";
        ui.wrap(ui.small, say, x + 16 * ui.s, y + 14 * ui.s, w - 32 * ui.s, 60 * ui.s, TableApp.DIM);
    }

    private List<DeckFile> decks = List.of();
    private String notice = "";

    // solo set-up
    private String format = "Constructed";
    private int opponents = 1;
    private int allies = 0;                    // Horde, solo: computer players on your side
    private String hordeDeck = "";             // Horde: which Horde to face
    private Path myDeck;
    private final Path[] theirDecks = new Path[3]; // one per AI opponent; null: a random deck for that one
    private int aiTab;                            // which opponent's deck the list on the Play screen is choosing

    // deck list
    private Path selected;
    private Path confirmDelete;

    // editor
    private static final class Row { String name; int qty; Section section; Row(String n, int q, Section s) { name = n; qty = q; section = s; } }
    private final List<Row> rows = new ArrayList<>();
    private Path editing;                         // null: a new deck
    private List<String> results = List.of();
    private int resultsFor = -1;
    private final Map<String, View.CardInfo> infoCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Boolean> knownCache = new HashMap<>();

    // scrolling: every list registers its area each frame
    private record ListArea(String id, float x, float y, float w, float h, int max) {}
    private final List<ListArea> areas = new ArrayList<>();
    private final Map<String, Integer> scrolls = new HashMap<>();

    // settings, kept in data/settings.properties
    private int aiPause = 2000;
    private int scalePercent = 100;
    private boolean images = true;
    private boolean animate = true;
    private boolean undo = true;
    private static final String[] AI_PROFILES = {"Default", "Hard", "Hardest", "Experimental", "Cautious", "Reckless"};
    private static final String[] AI_PROFILE_LABELS = {"Default", "Hard", "Hardest", "Exper.", "Cautious", "Reckless"};
    private int aiProfile = 0;
    private String mulligans = "standard";         // "standard", "none" or "all"
    private String playerName = "";
    private String relayAddress = "";

    // hosting and joining
    private dev.mulligan.host.net.TableServer hosting;
    private dev.mulligan.host.net.RemoteTable joined;
    private int hostSeats = 2;
    private Path sentDeck;
    private volatile String netStatus = "";
    private volatile boolean busy;
    private volatile boolean relayBusy;
    private boolean onServer;
    private volatile String joinedCode;

    /** Shuts down whatever table this window is hosting or has joined. */
    void closeNetwork() {
        if (hosting != null) { hosting.close(); hosting = null; }
        if (joined != null) { joined.close(); joined = null; }
        joinedCode = null;
        sentDeck = null;
        busy = false;
    }

    boolean imagesOn() { return images; }

    Menus(TableApp ui) {
        this.ui = ui;
        this.services = ui.services;
        loadSettings();
    }

    private Path settingsFile() { return services.dataDir().resolve("settings.properties"); }

    private void loadSettings() {
        java.util.Properties p = new java.util.Properties();
        try (java.io.Reader r = Files.newBufferedReader(settingsFile())) {
            p.load(r);
            aiPause = Integer.parseInt(p.getProperty("aiPace", "2000"));        // (the older "aiPauseMillis" key held the old 0.7 s default)
            scalePercent = Integer.parseInt(p.getProperty("scalePercent", "100"));
            images = !"false".equals(p.getProperty("cardImages"));
            animate = !"false".equals(p.getProperty("animations"));
            undo = !"false".equals(p.getProperty("allowUndo"));
            aiProfile = Math.max(0, java.util.Arrays.asList(AI_PROFILES).indexOf(p.getProperty("aiProfile", "Default")));
            mulligans = p.getProperty("mulligans", "standard");
            if (!mulligans.equals("none") && !mulligans.equals("all")) mulligans = "standard";
            playerName = p.getProperty("playerName", "");
            if (System.getenv("MULLIGAN_FORMAT") != null) format = System.getenv("MULLIGAN_FORMAT");      // automated checks only
            relayAddress = p.getProperty("relayAddress", "");
            ui.panelOpen = ui.panelOpen && !"false".equals(p.getProperty("panelOpen"));
            for (int i = 0; i < ui.stopsSaved.length; i++) ui.stopsSaved[i] = p.getProperty("stops" + i);
            ui.stopsChanged = () -> applySettings(true);
        } catch (IOException | RuntimeException e) {
            // first run, or a damaged file: keep the defaults
        }
        applySettings(false);
    }

    private void applySettings(boolean save) {
        services.setAiPause(aiPause);
        ui.setUserScale(scalePercent / 100f);
        if (ui.cardImages != null) ui.cardImages.setEnabled(images);
        ui.animations = animate;
        services.setAiProfile(AI_PROFILES[aiProfile]);
        if (!save) return;
        java.util.Properties p = new java.util.Properties();
        p.setProperty("aiPace", String.valueOf(aiPause));
        p.setProperty("scalePercent", String.valueOf(scalePercent));
        p.setProperty("cardImages", String.valueOf(images));
        p.setProperty("animations", String.valueOf(animate));
        p.setProperty("allowUndo", String.valueOf(undo));
        p.setProperty("aiProfile", AI_PROFILES[aiProfile]);
        p.setProperty("mulligans", mulligans);
        p.setProperty("playerName", playerName);
        p.setProperty("relayAddress", relayAddress);
        p.setProperty("panelOpen", String.valueOf(ui.panelOpen));
        for (int i = 0; i < ui.stopsSaved.length; i++) if (ui.stopsSaved[i] != null) p.setProperty("stops" + i, ui.stopsSaved[i]);
        try {
            Files.createDirectories(services.dataDir());
            try (java.io.Writer w = Files.newBufferedWriter(settingsFile())) { p.store(w, "Mulligan settings"); }
        } catch (IOException e) {
            notice = "Could not save settings: " + e.getMessage();
        }
    }

    // ---- navigation -----------------------------------------------------------------------------

    void open(Screen screen) {
        ui.focus = null;
        confirmDelete = null;
        if (screen != Screen.EDITOR && screen != Screen.HELP && screen != Screen.SETTINGS) { reloadDecks(); if (screen != Screen.HOME) notice = ""; }
        if (screen == Screen.HOST || screen == Screen.JOIN) {
            netStatus = "";
            if (ui.field("player-name").isBlank()) ui.setField("player-name", playerName);
            if (ui.field("relay-address").isBlank()) ui.setField("relay-address", relayAddress);
        }
        ui.screen = screen;
    }

    /** Automated checks only: the editor with a deck loaded and a search typed. */
    void demoEditor() {
        reloadDecks();
        if (!decks.isEmpty()) edit(decks.get(0).path(), decks.get(0).deck());
        ui.setField("search", "goblin g");
        resultsFor = -1;
    }

    void back() {
        if (ui.screen == Screen.HOST || ui.screen == Screen.JOIN) closeNetwork();
        open(ui.screen == Screen.EDITOR ? Screen.DECKS : Screen.HOME);
    }

    void scroll(int dir) {
        for (ListArea a : areas) {
            if (ui.over(a.x(), a.y(), a.w(), a.h())) {
                scrolls.put(a.id(), Math.max(0, Math.min(a.max(), scrolls.getOrDefault(a.id(), 0) + dir * 2)));
                return;
            }
        }
    }

    View.CardInfo cardInfo(String name) {
        if (name == null || !services.ready()) return null;
        return infoCache.computeIfAbsent(name, services::cardInfo);
    }

    private boolean known(String name) {
        if (!services.ready()) return true;
        return knownCache.computeIfAbsent(name, services::knowsCard);
    }

    // ---- decks folder ---------------------------------------------------------------------------

    private void reloadDecks() {
        artQueued = false;
        List<DeckFile> out = new ArrayList<>();
        try {
            Files.createDirectories(services.decksDir());
            try (Stream<Path> files = Files.list(services.decksDir())) {
                for (Path f : (Iterable<Path>) files.sorted()::iterator) {
                    String n = f.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!Files.isRegularFile(f) || !(n.endsWith(".txt") || n.endsWith(".dck") || n.endsWith(".dec"))) continue;
                    try {
                        String base = f.getFileName().toString().replaceFirst("\\.[^.]*$", "");
                        Deck d = DecklistParser.parse(base, Files.readString(f));
                        if (!d.entries().isEmpty()) out.add(new DeckFile(f, d));
                    } catch (IOException | RuntimeException e) {
                        // unreadable file: leave it out of the list
                    }
                }
            }
        } catch (IOException e) {
            notice = "Cannot read the decks folder: " + e.getMessage();
        }
        out.sort(Comparator.comparing(d -> d.deck().name().toLowerCase(Locale.ROOT)));
        decks = out;
    }

    private DeckFile find(Path p) {
        if (p == null) return null;
        for (DeckFile d : decks) if (d.path().equals(p)) return d;
        if (stock != null) for (DeckFile d : stock) if (d.path().equals(p)) return d;
        return null;
    }

    private void openFolder() {
        try {
            String dir = services.decksDir().toAbsolutePath().toString();
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            String[] cmd = os.contains("win") ? new String[]{"explorer", dir} : os.contains("mac") ? new String[]{"open", dir} : new String[]{"xdg-open", dir};
            new ProcessBuilder(cmd).start();
        } catch (IOException e) {
            notice = "Could not open the folder. It is at " + services.decksDir().toAbsolutePath();
        }
    }

    // ---- shared pieces ----------------------------------------------------------------------------

    private boolean artQueued;

    /** The engine's names for the cards in a deck: what pictures are stored under. */
    List<String> artFor(Path deckPath) {
        List<String> out = new ArrayList<>();
        DeckFile d = deckPath == null ? null : find(deckPath);
        if (d == null && deckPath != null) {
            if (decks.isEmpty()) reloadDecks();
            for (DeckFile f : decks) if (f.path().getFileName().equals(deckPath.getFileName())) d = f;     // same file, written another way
        }
        if (d == null) return out;
        for (Entry e : d.deck().entries()) {
            View.CardInfo ci = cardInfo(e.cardName());
            if (ci != null && ci.cardKey() != null) out.add(ci.cardKey());
        }
        return out;
    }

    /** Once the engine is up, fetch the pictures for every deck in the folder in the background, so games start with art. */
    private void queueArt() {
        if (artQueued || !services.ready() || ui.cardImages == null || !ui.cardImages.enabled()) return;
        if (decks.isEmpty()) reloadDecks();
        artQueued = true;
        final List<Path> paths = new ArrayList<>();
        for (DeckFile d : decks) paths.add(d.path());
        Thread t = new Thread(() -> {
            java.util.Set<String> keys = new java.util.LinkedHashSet<>();
            for (Path p : paths) keys.addAll(artFor(p));
            ui.cardImages.preload(keys, true);
        }, "mulligan-art-preload");
        t.setDaemon(true);
        t.start();
    }

    void draw() {
        areas.clear();
        queueArt();
        switch (ui.screen) {
            case SOLO -> solo();
            case HOST -> host();
            case JOIN -> join();
            case DECKS -> deckList();
            case EDITOR -> editor();
            case HELP -> help();
            case SETTINGS -> settings();
            default -> home();
        }
    }

    private float header(String title) {
        float s = ui.s, m = 28 * s;
        ui.button(m, 18 * s, 92 * s, 34 * s, "« Back", false, this::back);
        ui.line(ui.big, title, m + 112 * s, 25 * s, ui.w - 2 * m - 112 * s, TableApp.LIGHT, Align.left);
        ui.fill(m, 64 * s, ui.w - 2 * m, 1, TableApp.LINE);
        if (!notice.isEmpty()) ui.line(ui.normal, notice, m, ui.h - 34 * s, ui.w - 2 * m, TableApp.SELECT, Align.left);
        return 76 * s;
    }

    /** A scrolling list of selectable rows. Returns nothing; calls back on click. */
    private void list(String id, float x, float y, float lw, float lh, int count, float rowH, RowDrawer drawer) {
        float s = ui.s;
        ui.ringed(x, y, lw, lh, 8 * s, TableApp.BG, TableApp.LINE, 1 * s);
        int fit = Math.max(1, (int) ((lh - 4 * s) / rowH));
        int max = Math.max(0, count - fit);
        int from = Math.min(max, scrolls.getOrDefault(id, 0));
        scrolls.put(id, from);
        areas.add(new ListArea(id, x, y, lw, lh, max));
        for (int i = from; i < Math.min(count, from + fit); i++) drawer.row(i, x + 4 * s, y + 4 * s + (i - from) * rowH, lw - 8 * s - (max > 0 ? 8 * s : 0), rowH - 3 * s);
        if (max > 0) {                                           // scroll position marker
            float track = lh - 4 * s, knob = Math.max(20 * s, track * fit / count);
            ui.rr(x + lw - 8 * s, y + 2 * s + (track - knob) * from / max, 5 * s, knob, 2.5f * s, TableApp.DIM);
        }
    }

    private static final Color PIP_W = Color.valueOf("f3edd3"), PIP_U = Color.valueOf("4a90d9"), PIP_B = Color.valueOf("2e2a33"),
            PIP_R = Color.valueOf("d9534a"), PIP_G = Color.valueOf("4caf6a"), PIP_NONE = Color.valueOf("8a909b");

    private interface RowDrawer { void row(int index, float x, float y, float w, float h); }

    private void deckRow(DeckFile d, boolean on, float x, float y, float rw, float rh, Runnable click) {
        float s = ui.s;
        if (headers.contains(d.path())) {                    // the title of a set: not a deck, nothing to click
            ui.line(ui.bold, d.deck().name(), x + 6 * s, y + rh - ui.bold.getCapHeight() - 12 * s, rw - 12 * s, TableApp.SELECT, Align.left);
            ui.fill(x + 4 * s, y + rh - 3 * s, rw - 8 * s, 1 * s, TableApp.LINE);
            return;
        }
        boolean hot = ui.over(x, y, rw, rh);
        ui.rr(x, y, rw, rh, 6 * s, on ? TableApp.BUTTON_HOT : hot ? TableApp.BUTTON : TableApp.PANEL);
        if (on) ui.rr(x + 3 * s, y + 6 * s, 4 * s, rh - 12 * s, 2 * s, TableApp.SELECT);
        if (isStock(d) && d.commander()) {                   // a Commander precon: its name, who leads it, and that commander's colours
            String pips = identityOf(d.deck());
            float dot = 13 * s, pipsW = Math.max(1, pips.length()) * (dot + 3 * s);
            float px = x + rw - 12 * s - pipsW;
            if (pips.isEmpty()) ui.ringed(px, y + (rh - dot) / 2f, dot, dot, dot / 2f, PIP_NONE, TableApp.DIM, 1 * s);
            for (int i = 0; i < pips.length(); i++) {
                Color c = switch (pips.charAt(i)) { case 'W' -> PIP_W; case 'U' -> PIP_U; case 'B' -> PIP_B; case 'R' -> PIP_R; default -> PIP_G; };
                ui.ringed(px + i * (dot + 3 * s), y + (rh - dot) / 2f, dot, dot, dot / 2f, c, pips.charAt(i) == 'B' ? TableApp.DIM : null, 1 * s);
            }
            String leader = String.join(" + ", commandersOf(d.deck()));
            float nameW = Math.min(new com.badlogic.gdx.graphics.g2d.GlyphLayout(on ? ui.bold : ui.normal, d.deck().name()).width + 8 * s, (px - x) * 0.55f);
            ui.line(on ? ui.bold : ui.normal, d.deck().name(), x + 16 * s, y + (rh - ui.normal.getCapHeight()) / 2f - 2 * s, nameW, TableApp.LIGHT, Align.left);
            ui.line(ui.small, leader, x + 24 * s + nameW, y + (rh - ui.small.getCapHeight()) / 2f - 2 * s, px - x - nameW - 36 * s, TableApp.DIM, Align.right);
            ui.hoverCard(x, y, rw, rh, commandersOf(d.deck()).isEmpty() ? null : commandersOf(d.deck()).get(0), click);
            return;
        }
        String summary = (isStock(d) ? stockNote.get(d.path()) + " \u00b7 " : "") + d.summary();
        float sumW = new com.badlogic.gdx.graphics.g2d.GlyphLayout(ui.small, summary).width;
        ui.line(on ? ui.bold : ui.normal, d.deck().name(), x + 16 * s, y + (rh - ui.normal.getCapHeight()) / 2f - 2 * s, rw - sumW - 52 * s, TableApp.LIGHT, Align.left);
        ui.line(ui.small, summary, x + 12 * s, y + (rh - ui.small.getCapHeight()) / 2f - 2 * s, rw - 26 * s, TableApp.DIM, Align.right);
        ui.hoverCard(x, y, rw, rh, null, click);
    }

    // ---- home -------------------------------------------------------------------------------------

    private void home() {
        float s = ui.s;
        float bw = 400 * s, bh = 46 * s, gap = 8 * s;
        float x = (ui.w - bw) / 2f, y = Math.max(16 * s, ui.h * 0.07f);
        ui.line(ui.title, "Mulligan", x, y, bw, TableApp.LIGHT, Align.center);
        y += ui.title.getLineHeight() + 2 * s;
        ui.line(ui.normal, services.ready() ? decks.size() + (decks.size() == 1 ? " deck" : " decks") + " in your folder" : services.status(), x, y, bw,
                services.ready() ? TableApp.DIM : TableApp.SELECT, Align.center);
        y += 36 * s;

        ui.button(x, y, bw, bh + 6 * s, "Play solo", false, () -> open(Screen.SOLO), true);
        ui.line(ui.small, "against the AI, or the Horde", x, y + (bh + 6 * s - ui.small.getCapHeight()) / 2f - 2 * s, bw - 16 * s, TableApp.INK, Align.right);
        y += bh + 6 * s + gap;
        float halfTop = (bw - gap) / 2f;
        ui.button(x, y, halfTop, bh, "Host game", false, () -> open(Screen.HOST));
        ui.button(x + halfTop + gap, y, halfTop, bh, "Join game", false, () -> open(Screen.JOIN));
        y += bh + gap;
        y = item(x, y, bw, bh, gap, "Decks", "build, import, edit", () -> open(Screen.DECKS));
        float half = (bw - gap) / 2f;
        ui.button(x, y, half, bh, "Settings", false, () -> open(Screen.SETTINGS));
        ui.button(x + half + gap, y, half, bh, "How to play", false, () -> open(Screen.HELP));
        y += bh + gap;
        ui.button(x, y, half, bh, "Open decks folder", false, this::openFolder);
        ui.button(x + half + gap, y, half, bh, "Quit", false, () -> Gdx.app.exit());
        y += bh + gap;
        y = updateButton(x, y, bw, bh) + 10 * s;

        if (!notice.isEmpty()) ui.line(ui.normal, notice, 20 * s, ui.h - 60 * s, ui.w - 40 * s, TableApp.SELECT, Align.center);
        ui.line(ui.small, "Decks folder: " + services.decksDir().toAbsolutePath(), 20 * s, ui.h - 40 * s, ui.w - 40 * s, TableApp.DIM, Align.center);
        ui.line(ui.small, "Unofficial fan project. Not approved or endorsed by Wizards of the Coast.", 20 * s, ui.h - 22 * s, ui.w - 40 * s, TableApp.DIM, Align.center);
    }

    /**
     * The update button: greyed "You have the newest version" when there is nothing to fetch,
     * "Download the newest update and restart" when there is. The app looks once as it starts.
     * Returns the y below it.
     */
    private float updateButton(float x, float y, float bw, float bh) {
        float s = ui.s;
        Updates.State us = updates.state();
        if (!Updates.possible()) {            // started from the project folder: that copy is updated there
            ui.button(x, y, bw, bh, "Updates: this copy runs from the project folder", false, null);
            return y + bh;
        }
        Runnable install = () -> updates.install(() -> {
            try { Updates.startAgain(); com.badlogic.gdx.Gdx.app.postRunnable(() -> com.badlogic.gdx.Gdx.app.exit()); }
            catch (Exception e) { notice = "Could not start again: " + e.getMessage(); }
        });
        switch (us) {
            case AVAILABLE -> ui.button(x, y, bw, bh, "Download the newest update and restart", false, install, true);
            case CURRENT -> ui.button(x, y, bw, bh, "You have the newest version", false, null);          // greyed: nothing to do
            case CHECKING -> ui.button(x, y, bw, bh, "Checking for updates...", false, null);
            case DOWNLOADING -> ui.button(x, y, bw, bh, "Downloading the update...", false, null);
            default -> ui.button(x, y, bw, bh, "Check for updates", false, updates::check);                // not checked yet, or it failed: try again
        }
        y += bh;
        // Under it, small: which build this is, or why the check failed.
        String say = us == Updates.State.FAILED || us == Updates.State.AVAILABLE ? updates.words() : Updates.runningWords();
        y += 4 * s;
        y += ui.wrap(ui.small, say, x + 2 * s, y, bw - 4 * s, 34 * s, us == Updates.State.FAILED ? TableApp.SELECT : TableApp.DIM);
        return y;
    }

    private float item(float x, float y, float bw, float bh, float gap, String label, String note, Runnable click) {
        ui.button(x, y, bw, bh, label, false, click);
        if (!note.isEmpty()) ui.line(ui.small, note, x, y + (bh - ui.small.getCapHeight()) / 2f - 2 * ui.s, bw - 16 * ui.s, TableApp.DIM, Align.right);
        return y + bh + gap;
    }

    // ---- settings ---------------------------------------------------------------------------------

    private final Updates updates = new Updates();
    {
        if (Updates.possible()) updates.check();        // once, as the app starts
    }

    private void settings() {
        float s = ui.s, m = 28 * s;
        float y = header("Settings") + 14 * s;
        y = choice(m, y, "AI speed", "How long the game waits after each thing an opponent does, so you can follow it.",
                new String[]{"No wait", "0.7 sec", "2 sec", "3.5 sec"}, new int[]{0, 700, 2000, 3500}, aiPause, v -> { aiPause = v; applySettings(true); });
        y = choice(m, y, "Interface size", "On top of the automatic fit to the window.",
                new String[]{"85%", "100%", "115%", "130%"}, new int[]{85, 100, 115, 130}, scalePercent, v -> { scalePercent = v; applySettings(true); });
        y = choice(m, y, "Side panel", "Whether a game starts with the panel on the right open. Tab switches it during a game.",
                new String[]{"Open", "Hidden"}, new int[]{1, 0}, ui.panelOpen ? 1 : 0, v -> { ui.panelOpen = v == 1; applySettings(true); });
        y = choice(m, y, "Card pictures", "Each picture is downloaded from Scryfall by this computer the first time the card is seen, then kept in the data folder. Off: text cards only, nothing is downloaded.",
                new String[]{"On", "Off"}, new int[]{1, 0}, images ? 1 : 0, v -> { images = v == 1; applySettings(true); });
        y = choice(m, y, "AI opponents", "How the computer players think. These are the rules engine's own styles; Hardest and Exper. (experimental) look further ahead and take longer over a turn.",
                AI_PROFILE_LABELS, new int[]{0, 1, 2, 3, 4, 5}, aiProfile, v -> { aiProfile = v; applySettings(true); });
        y = choice(m, y, "Animations", "Short fades and flashes that show what just changed: cards arriving and leaving, damage, life totals, attacks. Off: everything changes at once.",
                new String[]{"On", "Off"}, new int[]{1, 0}, animate ? 1 : 0, v -> { animate = v == 1; applySettings(true); });
        String problem = ui.cardImages == null ? "" : ui.cardImages.lastProblem();
        if (images && !problem.isEmpty()) ui.line(ui.small, "Last problem getting pictures: " + problem, m + 190 * s, y - 22 * s, ui.w - m - 220 * s, TableApp.SELECT, Align.left);
    }

    private float choice(float x, float y, String label, String help, String[] names, int[] values, int current, java.util.function.IntConsumer set) {
        float s = ui.s;
        ui.line(ui.bold, label, x, y + 9 * s, 180 * s, TableApp.LIGHT, Align.left);
        float bx = x + 190 * s;
        for (int i = 0; i < names.length; i++) {
            final int v = values[i];
            ui.button(bx, y, 104 * s, 36 * s, names[i], current == v, () -> set.accept(v));
            bx += 112 * s;
        }
        ui.line(ui.small, help, x + 190 * s, y + 44 * s, ui.w - x - 220 * s, TableApp.DIM, Align.left);
        return y + 86 * s;
    }

    // ---- play solo ----------------------------------------------------------------------------------

    /** The format as the table is told it: Horde carries the Horde deck's name ("Horde: Zombies"). */
    private String formatToSend() {
        return format.equals("Horde") ? "Horde: " + hordeChoice() : format;
    }

    private String hordeChoice() {
        List<String[]> all = services.hordeDecks();
        for (String[] d : all) if (d[0].equals(hordeDeck)) return hordeDeck;
        return all.isEmpty() ? "Zombies" : all.get(0)[0];
    }

    /** The list of Horde decks to pick from, in a column. */
    private void hordePicker(float x, float y, float w, float h) {
        float s = ui.s;
        List<String[]> all = services.hordeDecks();
        String chosen = hordeChoice();
        float rowH = 58 * s;
        list("horde-decks", x, y, w, h, all.size(), rowH, (i, rx, ry, rw, rh) -> {
            String[] d = all.get(i);
            boolean on = d[0].equals(chosen);
            ui.rr(rx, ry, rw, rh - 4 * s, 6 * s, on ? TableApp.BUTTON_HOT : ui.over(rx, ry, rw, rh - 4 * s) ? TableApp.BUTTON : TableApp.PANEL);
            if (on) ui.rr(rx + 3 * s, ry + 6 * s, 4 * s, rh - 16 * s, 2 * s, TableApp.SELECT);
            ui.line(ui.bold, d[0], rx + 16 * s, ry + 6 * s, rw - 24 * s, TableApp.LIGHT, Align.left);
            ui.wrap(ui.small, d[1], rx + 16 * s, ry + 26 * s, rw - 24 * s, rh - 30 * s, TableApp.DIM);
            ui.hoverCard(rx, ry, rw, rh - 4 * s, null, () -> hordeDeck = d[0]);
        });
    }

    private List<DeckFile> forFormat() {
        boolean commander = format.equals("Commander"), dandan = format.equals("Dandan"), horde = format.equals("Horde");
        List<DeckFile> out = new ArrayList<>();
        if (horde) {                                          // any deck may face the Horde, Commander or not
            out.addAll(decks);
            for (DeckFile d : stockDecks()) if (d.commander() || d.cards() >= 60) out.add(d);
            return out;
        }
        for (DeckFile d : decks) if (d.commander() == commander && (!dandan || d.cards() == 80)) out.add(d);   // a Dandan deck is one shared 80-card list
        // After the player's own decks, the precons: Commander ones for Commander, 60-card ones for Constructed.
        if (!dandan) for (DeckFile d : stockDecks()) if (d.commander() == commander && (commander || d.cards() >= 60)) out.add(d);
        return out;
    }

    /** The table setting for taking actions back, shown where a game is set up. */
    private void undoToggle(float x, float y) {
        float s = ui.s;
        ui.line(ui.normal, "Undo", x, y + 8 * s, 52 * s, TableApp.DIM, Align.left);
        ui.button(x + 54 * s, y, 96 * s, 36 * s, "Allowed", undo, () -> { undo = true; applySettings(true); });
        ui.button(x + 154 * s, y, 60 * s, 36 * s, "Off", !undo, () -> { undo = false; applySettings(true); });
        float mx = x + 250 * s;
        ui.line(ui.normal, "Mulligans", mx, y + 8 * s, 90 * s, TableApp.DIM, Align.left);
        ui.button(mx + 92 * s, y, 104 * s, 36 * s, "Standard", mulligans.equals("standard"), () -> { mulligans = "standard"; applySettings(true); });
        ui.button(mx + 200 * s, y, 104 * s, 36 * s, "None free", mulligans.equals("none"), () -> { mulligans = "none"; applySettings(true); });
        ui.button(mx + 308 * s, y, 90 * s, 36 * s, "All free", mulligans.equals("all"), () -> { mulligans = "all"; applySettings(true); });
        String say = mulligans.equals("all") ? "Take a fresh seven as often as you like."
                : mulligans.equals("none") ? "Every mulligan puts one more card on the bottom, down to one card."
                : (format.equals("Commander") ? "First one free, then one" : "One") + " card to the bottom each time, down to one card.";
        ui.line(ui.small, say, mx + 412 * s, y + 10 * s, ui.w - mx - 412 * s - 28 * s, TableApp.DIM, Align.left);
    }

    private void solo() {
        float s = ui.s, m = 28 * s;
        float y = header("Play solo");
        List<DeckFile> fit = forFormat();
        if (find(myDeck) == null || !fit.contains(find(myDeck))) myDeck = fit.isEmpty() ? null : fit.get(0).path();
        for (int i = 0; i < theirDecks.length; i++)
            if (theirDecks[i] != null && (find(theirDecks[i]) == null || !fit.contains(find(theirDecks[i])))) theirDecks[i] = null;
        aiTab = Math.max(0, Math.min(aiTab, opponents - 1));

        ui.line(ui.normal, "Format", m, y + 8 * s, 90 * s, TableApp.DIM, Align.left);
        float bx = m + 90 * s;
        for (String f : new String[]{"Constructed", "Commander", "Dandan", "Horde"}) {
            float fw = (f.length() > 8 ? 138 : 100) * s;
            ui.button(bx, y, fw, 36 * s, f, format.equals(f), () -> format = f);
            bx += fw + 6 * s;
        }
        bx += 24 * s;
        final boolean dandan = format.equals("Dandan"), horde = format.equals("Horde");
        ui.line(ui.normal, horde ? "AI allies" : "Opponents", bx, y + 8 * s, 100 * s, TableApp.DIM, Align.left);
        bx += 100 * s;
        if (dandan) opponents = 1;
        if (horde) {                                           // you, and up to two computer players on your side
            for (int n = 0; n <= 2; n++) {
                final int count = n;
                ui.button(bx, y, 44 * s, 34 * s, " " + n, allies == n, () -> allies = count);
                bx += 50 * s;
            }
        } else
        for (int n = 1; n <= (dandan ? 1 : 3); n++) {
            final int count = n;
            ui.button(bx, y, 44 * s, 34 * s, " " + n, opponents == n, () -> opponents = count);
            bx += 50 * s;
        }
        y += 46 * s;
        undoToggle(m, y);
        y += 52 * s;

        float colW = (ui.w - 2 * m - 20 * s) / 2f, listH = ui.h - y - 150 * s, rowH = 32 * s;
        DeckFile chosen = find(myDeck);
        ui.line(ui.normal, dandan ? "The shared deck" : chosen == null ? "Your deck" : "Your deck: " + chosen.deck().name(), m, y, colW, TableApp.LIGHT, Align.left);
        final float barH = dandan || fit.isEmpty() ? 0 : sourceBar("mine", fit, m, y + 24 * s, colW);
        final List<DeckFile> shown = dandan ? fit : shownIn("mine", fit);
        float rightX = m + colW + 20 * s;
        float tabsH = 0;
        if (horde) {
            ui.line(ui.normal, "The Horde you face", rightX, y, colW, TableApp.LIGHT, Align.left);
        } else if (dandan || fit.isEmpty()) {
            ui.line(ui.normal, dandan ? "How Dandan works" : "Opponents play", rightX, y, colW, TableApp.LIGHT, Align.left);
        } else {
            // One tab per opponent, each showing what that opponent will play. The list below sets
            // the deck of the tab that is lit.
            ui.line(ui.normal, opponents == 1 ? "Your opponent plays" : "Each opponent's deck: pick an opponent, then a deck", rightX, y, colW, TableApp.LIGHT, Align.left);
            tabsH = 44 * s;
            float tw = (colW - (opponents - 1) * 6 * s) / opponents;
            for (int i = 0; i < opponents; i++) {
                final int which = i;
                DeckFile d = find(theirDecks[i]);
                String name = d == null ? "Random" : d.deck().name() == null || d.deck().name().isBlank() ? d.path().getFileName().toString() : d.deck().name();
                ui.button(rightX + i * (tw + 6 * s), y + 24 * s, tw, 36 * s, "AI " + (i + 1) + ": " + name, aiTab == i, () -> aiTab = which);
            }
        }
        y += 24 * s;
        if (fit.isEmpty()) {
            ui.ringed(m, y, ui.w - 2 * m, listH, 8 * s, TableApp.BG, TableApp.LINE, 1 * s);
            ui.line(ui.normal, "No " + format + " decks in your folder yet. Go to Decks to build or import one.", m, y + listH / 2, ui.w - 2 * m, TableApp.DIM, Align.center);
        } else {
            if (shown.isEmpty()) emptyNote("mine", m, y + barH, colW);
            list("solo-mine", m, y + barH, colW, listH - barH, shown.size(), rowH, (i, rx, ry, rw, rh) -> {
                DeckFile d = shown.get(i);
                deckRow(d, d.path().equals(myDeck), rx, ry, rw, rh, () -> myDeck = d.path());
            });
            if (horde) {
                float noteH = 128 * s;
                hordePicker(rightX, y, colW, listH - noteH - 8 * s);
                ui.wrap(ui.small, "You and your allies are one side; the Horde plays itself. It has no hand and no life: damage you deal it mills its library, and it loses when "
                        + "its library is empty and it has no creatures. It waits three turns, then each turn turns cards over until one is not rank and file: those creatures "
                        + "enter, that card is cast free. Its creatures have haste and always attack. If every deck on your side has a commander, Commander rules apply (40 life). "
                        + "Allies play a random deck of the same kind as yours.",
                        rightX + 4 * s, y + listH - noteH, colW - 8 * s, noteH, TableApp.DIM);
            } else if (dandan) {
                ui.ringed(m + colW + 20 * s, y, colW, listH, 8 * s, TableApp.BG, TableApp.LINE, 1 * s);
                ui.wrap(ui.normal, "Two players, 20 life each, one shared 80-card library and one shared graveyard. "
                        + "Whoever holds or controls a card counts as its owner. The only creature is Dand\u00e2n, a 4/1 that can attack only a player who controls an Island.\n\n"
                        + "Any 80-card deck in your folder can be the shared deck.",
                        m + colW + 36 * s, y + 16 * s, colW - 32 * s, listH - 32 * s, TableApp.DIM);
            } else
            {
            final float aiBar = sourceBar("ai", fit, rightX, y + tabsH, colW);
            final List<DeckFile> theirs = shownIn("ai", fit);
            list("solo-theirs", rightX, y + tabsH + aiBar, colW, listH - tabsH - aiBar, theirs.size() + 1, rowH, (i, rx, ry, rw, rh) -> {
                final Path theirDeck = theirDecks[aiTab];
                if (i == 0) {
                    boolean on = theirDeck == null;
                    ui.rr(rx, ry, rw, rh, 6 * s, on ? TableApp.BUTTON_HOT : ui.over(rx, ry, rw, rh) ? TableApp.BUTTON : TableApp.PANEL);
                    if (on) ui.rr(rx + 3 * s, ry + 6 * s, 4 * s, rh - 12 * s, 2 * s, TableApp.SELECT);
                    ui.line(on ? ui.bold : ui.normal, "A random deck", rx + 16 * s, ry + (rh - ui.normal.getCapHeight()) / 2f - 2 * s, rw - 24 * s, TableApp.LIGHT, Align.left);
                    ui.hoverCard(rx, ry, rw, rh, null, () -> theirDecks[aiTab] = null);
                } else {
                    DeckFile d = theirs.get(i - 1);
                    deckRow(d, d.path().equals(theirDeck), rx, ry, rw, rh, () -> {
                        theirDecks[aiTab] = d.path();
                        // On to the next opponent that has not been given a deck yet, to save a click.
                        for (int n = 1; n < opponents; n++) { int next = (aiTab + n) % opponents; if (theirDecks[next] == null) { aiTab = next; break; } }
                    });
                }
            });
            }
        }
        y += listH + 10 * s;

        DeckFile mine = find(myDeck);
        if (mine != null) {
            List<String> problems = problems(mine.deck());
            ui.wrap(ui.small, problems.isEmpty() ? "Deck looks fine for " + format + "." : "Check your deck: " + String.join("  ", problems),
                    m, y, ui.w - 2 * m - 240 * s, 60 * s, problems.isEmpty() ? TableApp.DIM : TableApp.SELECT);
        }
        boolean can = services.ready() && mine != null;
        String label = !services.ready() ? services.status() : "Start game";
        ui.button(ui.w - m - 220 * s, y, 220 * s, 46 * s, label, false, can ? this::start : null, true);
    }

    private List<String> problems(Deck deck) {
        boolean hasCommander = false;
        for (Entry e : deck.entries()) if (e.section() == Section.COMMANDER) hasCommander = true;
        FormatRules rules = format.equals("Commander") || (format.equals("Horde") && hasCommander) ? FormatRules.COMMANDER : format.equals("Dandan") ? FormatRules.DANDAN : FormatRules.STANDARD;
        List<String> out = new ArrayList<>(rules.validate(deck));
        int unknown = 0;
        String first = null;
        for (Entry e : deck.entries()) if (e.section() != Section.MAYBEBOARD && !known(e.cardName())) { unknown++; if (first == null) first = e.cardName(); }
        if (unknown > 0) out.add(unknown + " card(s) the engine does not know will be left out, for example " + first + ".");
        return out;
    }

    private void start() {
        List<DeckFile> fit = forFormat();
        List<Path> ai = new ArrayList<>();
        Random rnd = new Random();
        // A random opponent takes a deck nobody at the table is playing yet, while there are any left.
        List<Path> taken = new ArrayList<>();
        taken.add(myDeck);
        for (int i = 0; i < opponents; i++) if (theirDecks[i] != null) taken.add(theirDecks[i]);
        for (int i = 0; i < opponents; i++) {
            Path pick = format.equals("Dandan") ? myDeck : theirDecks[i];
            if (pick == null) {
                List<Path> free = new ArrayList<>();
                for (DeckFile d : fit) if (!taken.contains(d.path())) free.add(d.path());
                pick = free.isEmpty() ? fit.get(rnd.nextInt(fit.size())).path() : free.get(rnd.nextInt(free.size()));
                taken.add(pick);
            }
            ai.add(pick);
        }
        if (format.equals("Horde")) {                          // allies, not opponents: a random deck each, of the same kind as yours
            ai.clear();
            DeckFile mine = find(myDeck);
            List<Path> same = new ArrayList<>();
            for (DeckFile d : fit) if (mine != null && d.commander() == mine.commander() && !d.path().equals(myDeck)) same.add(d.path());
            for (int i = 0; i < allies; i++) ai.add(same.isEmpty() ? myDeck : same.get(rnd.nextInt(same.size())));
        }
        services.setUndo(undo);
        services.setMulligans(mulligans);
        ui.startSolo(formatToSend(), myDeck, ai);
    }

    // ---- host a game ---------------------------------------------------------------------------------

    private String myName() {
        String n = ui.field("player-name").strip();
        if (!n.equals(playerName)) { playerName = n; applySettings(true); }
        return n.isEmpty() ? "Player" : n;
    }

    private boolean codeWritten;
    private int testFrames;
    private long testLastTry;

    /** Automated checks only: drive the host or join screen without a person. */
    private void netTest() {
        String test = System.getenv("MULLIGAN_NET_TEST");
        if (test == null || busy) return;
        if (test.equals("hostserver") && ui.screen == Screen.HOST) {
            onServer = true;
            if (joined == null && services.ready() && myDeck != null && System.currentTimeMillis() - testLastTry > 3000) { testLastTry = System.currentTimeMillis(); openTable(); }
        } else if (test.equals("hostserver") && ui.screen == Screen.JOIN) {
            if (joinedCode != null && !codeWritten && System.getenv("MULLIGAN_CODE_FILE") != null) {
                codeWritten = true;
                try { Files.writeString(Path.of(System.getenv("MULLIGAN_CODE_FILE")), joinedCode); } catch (IOException e) { /* test only */ }
            }
        } else if (test.equals("host") && ui.screen == Screen.HOST) {
            if (hosting == null) { if (services.ready() && myDeck != null) openTable(); }
            else if (System.getenv("MULLIGAN_CODE_FILE") != null && hosting.joinCode() != null && !codeWritten) {
                codeWritten = true;
                try { Files.writeString(Path.of(System.getenv("MULLIGAN_CODE_FILE")), hosting.joinCode()); } catch (IOException e) { /* test only */ }
            } else if (hosting.canStart()) {
                testFrames++;
                if (testFrames == 45) ui.pictureAfterFrame = System.getenv("MULLIGAN_SHOT_LOBBY");
                if (testFrames == 50) startHosted();
            }
        } else if (test.startsWith("join:") && ui.screen == Screen.JOIN) {
            if (joined == null && System.currentTimeMillis() - testLastTry > 1500) {
                testLastTry = System.currentTimeMillis();
                String target = test.substring(5);
                if (target.startsWith("@")) {                 // a file the host test wrote its join code into
                    try { target = Files.readString(Path.of(target.substring(1))).strip(); } catch (IOException e) { return; }
                }
                ui.setField("join-address", target);
                connect();
            } else if (joined != null && joined.lobby() != null && sentDeck == null && !forFormat().isEmpty()) {
                sendDeck(forFormat().get(0));
            } else if (joined != null && sentDeck != null && ++testFrames == 20) {
                ui.pictureAfterFrame = System.getenv("MULLIGAN_SHOT_LOBBY");
            }
        }
    }

    private String myRelay() {
        String r = ui.field("relay-address").strip();
        if (!r.equals(relayAddress)) { relayAddress = r; applySettings(true); }
        return r;
    }

    private void host() {
        float s = ui.s, m = 28 * s;
        netTest();
        float y = header(hosting == null ? "Host game" : "Your table");
        if (hosting == null) {
            List<DeckFile> fit = forFormat();
            if (format.equals("Dandan")) hostSeats = 2;
            if (find(myDeck) == null || !fit.contains(find(myDeck))) myDeck = fit.isEmpty() ? null : fit.get(0).path();
            ui.line(ui.normal, "Format", m, y + 8 * s, 90 * s, TableApp.DIM, Align.left);
            float bx = m + 90 * s;
            final boolean hostHorde = format.equals("Horde");
            if (hostHorde) hostSeats = Math.min(3, hostSeats); else hostSeats = Math.max(2, hostSeats);
            for (String f : new String[]{"Constructed", "Commander", "Dandan", "Horde"}) {
                float fw = (f.length() > 8 ? 138 : 96) * s;
                ui.button(bx, y, fw, 36 * s, f, format.equals(f), () -> format = f);
                bx += fw + 6 * s;
            }
            bx += 16 * s;
            ui.line(ui.normal, hostHorde ? "Players" : "Seats", bx, y + 8 * s, 66 * s, TableApp.DIM, Align.left);
            bx += 68 * s;
            for (int n = hostHorde ? 1 : 2; n <= (hostHorde ? 3 : 4); n++) {
                final int count = n;
                ui.button(bx, y, 44 * s, 36 * s, " " + n, hostSeats == n, () -> hostSeats = count);
                bx += 50 * s;
            }
            bx += 30 * s;
            ui.line(ui.normal, "Your name", bx, y + 8 * s, 90 * s, TableApp.DIM, Align.left);
            ui.textField("player-name", bx + 92 * s, y, Math.max(120 * s, ui.w - m - bx - 92 * s), 36 * s, "Player");
            y += 46 * s;
            ui.line(ui.normal, "Server", m, y + 8 * s, 90 * s, TableApp.DIM, Align.left);
            ui.textField("relay-address", m + 90 * s, y, 320 * s, 36 * s, "optional, for join codes");
            ui.line(ui.normal, "Run on", m + 440 * s, y + 8 * s, 70 * s, TableApp.DIM, Align.left);
            ui.button(m + 512 * s, y, 150 * s, 36 * s, "This computer", !onServer, () -> onServer = false);
            ui.button(m + 668 * s, y, 110 * s, 36 * s, "Server", onServer, () -> onServer = true);
            y += 46 * s;
            if (!onServer) undoToggle(m, y);
            else ui.line(ui.small, "Server tables allow undo and use normal mulligans.", m, y + 10 * s, ui.w - 2 * m, TableApp.DIM, Align.left);
            y += 54 * s;
            if (hostHorde) {                                   // which Horde the table faces
                ui.line(ui.normal, "Horde", m, y + 8 * s, 90 * s, TableApp.DIM, Align.left);
                float hx = m + 90 * s;
                final String chosenHorde = hordeChoice();
                for (String[] d : services.hordeDecks()) {
                    ui.button(hx, y, 118 * s, 36 * s, d[0], d[0].equals(chosenHorde), () -> hordeDeck = d[0]);
                    hx += 124 * s;
                }
                y += 46 * s;
            }
            ui.line(ui.normal, format.equals("Dandan") ? "The shared deck (both players use it)" : "Your deck", m, y, 400 * s, TableApp.LIGHT, Align.left);
            y += 24 * s;
            final boolean hostDandan = format.equals("Dandan");
            if (!hostDandan && !fit.isEmpty()) y += sourceBar("host", fit, m, y, Math.min(ui.w - 2 * m, 620 * s));
            final List<DeckFile> shownDecks = hostDandan ? fit : shownIn("host", fit);
            float listH = ui.h - y - 110 * s;
            if (fit.isEmpty()) {
                ui.ringed(m, y, ui.w - 2 * m, listH, 8 * s, TableApp.BG, TableApp.LINE, 1 * s);
                ui.line(ui.normal, "No " + format + " decks in your folder yet. Go to Decks to build or import one.", m, y + listH / 2, ui.w - 2 * m, TableApp.DIM, Align.center);
            } else {
                if (shownDecks.isEmpty()) emptyNote("host", m, y, ui.w - 2 * m);
                list("host-deck", m, y, ui.w - 2 * m, listH, shownDecks.size(), 32 * s, (i, rx, ry, rw, rh) -> {
                    DeckFile d = shownDecks.get(i);
                    deckRow(d, d.path().equals(myDeck), rx, ry, rw, rh, () -> myDeck = d.path());
                });
            }
            y += listH + 12 * s;
            ui.wrap(ui.small, "With a server, others join by code. Without one they type this computer's address, which works on the same network, or across the internet if you forward port "
                    + dev.mulligan.protocol.Protocol.DEFAULT_HOST_PORT + " or share a VPN. Connections are encrypted between players.", m, y, ui.w - 2 * m - 250 * s, 60 * s, TableApp.DIM);
            boolean can = services.ready() && myDeck != null && !busy;
            ui.button(ui.w - m - 220 * s, y, 220 * s, 46 * s, busy ? "Asking the server\u2026" : services.ready() ? "Open table" : services.status(), false, can ? this::openTable : null, true);
            if (!netStatus.isEmpty()) ui.wrap(ui.normal, netStatus, m, y - 34 * s, ui.w - 2 * m - 250 * s, 30 * s, TableApp.SELECT);
            return;
        }

        dev.mulligan.protocol.HostMessage.Lobby lobby = hosting.lobby(0);
        List<String> addrs = dev.mulligan.host.net.TableServer.localAddresses();
        String port = hosting.port() == dev.mulligan.protocol.Protocol.DEFAULT_HOST_PORT ? "" : ":" + hosting.port();
        String direct = addrs.isEmpty() ? "(this computer's address)" + port : String.join("   or   ", addrs.stream().map(a -> a + port).toList());
        String code = hosting.joinCode();
        if (code != null) {
            ui.line(ui.normal, "Tell your friends to choose Join game, use the same server, and type this code:", m, y, ui.w - 2 * m, TableApp.DIM, Align.left);
            y += 26 * s;
            ui.line(ui.big, code.substring(0, 3) + " " + code.substring(3), m, y, 200 * s, TableApp.SELECT, Align.left);
            ui.line(ui.small, "On your own network they can also type  " + direct, m + 200 * s, y + 8 * s, ui.w - 2 * m - 200 * s, TableApp.DIM, Align.left);
        } else {
            ui.line(ui.normal, relayBusy ? "Getting a join code from the server\u2026 Meanwhile, friends can choose Join game and type:" : "Tell your friends to choose Join game and type:", m, y, ui.w - 2 * m, TableApp.DIM, Align.left);
            y += 26 * s;
            ui.line(ui.big, direct, m, y, ui.w - 2 * m, TableApp.SELECT, Align.left);
        }
        y += 40 * s;
        ui.line(ui.small, lobby.format() + "  \u00b7  seats fill in the order people join  \u00b7  an open seat nobody takes is left out", m, y, ui.w - 2 * m, TableApp.DIM, Align.left);
        y += 30 * s;
        List<DeckFile> fit = forFormat();
        for (dev.mulligan.protocol.HostMessage.LobbySeat seat : lobby.seats()) {
            float rh = 48 * s;
            ui.rr(m, y, ui.w - 2 * m, rh, 8 * s, TableApp.PANEL);
            ui.line(ui.bold, "Seat " + (seat.seat() + 1), m + 16 * s, y + 15 * s, 70 * s, TableApp.DIM, Align.left);
            String who = switch (seat.kind()) {
                case HOST -> seat.name() + " (you)";
                case REMOTE -> seat.name() + (hosting.seatCheck(seat.seat()) == null ? "" : "   \u00b7   check " + hosting.seatCheck(seat.seat()));
                case AI -> "AI opponent";
                case OPEN -> "Open, waiting for someone to join\u2026";
                default -> "Closed";
            };
            ui.line(ui.bold, who, m + 96 * s, y + 15 * s, 330 * s, seat.kind() == dev.mulligan.protocol.HostMessage.SeatKind.CLOSED ? TableApp.DIM : TableApp.LIGHT, Align.left);
            String deck = seat.deckName() == null ? (seat.kind() == dev.mulligan.protocol.HostMessage.SeatKind.REMOTE ? "choosing a deck\u2026" : "") : seat.deckName() + (seat.ready() ? "   ready" : "");
            ui.line(ui.normal, deck, m + 430 * s, y + 15 * s, ui.w - 2 * m - 430 * s - 330 * s, seat.ready() ? TableApp.CHOSEN : TableApp.DIM, Align.left);
            if (seat.seat() > 0) {
                float bx = ui.w - m - 312 * s;
                final int idx = seat.seat();
                boolean open = seat.kind() == dev.mulligan.protocol.HostMessage.SeatKind.OPEN || seat.kind() == dev.mulligan.protocol.HostMessage.SeatKind.REMOTE;
                ui.button(bx, y + 7 * s, 96 * s, 34 * s, "Open", open, () -> hosting.setSeat(idx, dev.mulligan.protocol.HostMessage.SeatKind.OPEN, null, null));
                ui.button(bx + 102 * s, y + 7 * s, 96 * s, 34 * s, "AI", seat.kind() == dev.mulligan.protocol.HostMessage.SeatKind.AI, fit.isEmpty() ? null : () -> {
                    DeckFile d = fit.get(new Random().nextInt(fit.size()));
                    try { hosting.setSeat(idx, dev.mulligan.protocol.HostMessage.SeatKind.AI, d.deck().name(), Files.readString(d.path())); }
                    catch (IOException e) { notice = "Could not read " + d.deck().name() + "."; }
                });
                ui.button(bx + 204 * s, y + 7 * s, 96 * s, 34 * s, "Closed", seat.kind() == dev.mulligan.protocol.HostMessage.SeatKind.CLOSED, () -> hosting.setSeat(idx, dev.mulligan.protocol.HostMessage.SeatKind.CLOSED, null, null));
            }
            y += rh + 8 * s;
        }
        y += 10 * s;
        String state = !netStatus.isEmpty() ? netStatus : lobby.notice() != null && !lobby.notice().isEmpty() ? lobby.notice()
                : hosting.canStart() ? "Everyone seated has a deck. Start when you are ready." : "Waiting: every seated player needs a deck, and you need at least two players.";
        ui.wrap(ui.normal, state, m, y + 10 * s, ui.w - 2 * m - 250 * s, 60 * s, hosting.canStart() ? TableApp.LIGHT : TableApp.DIM);
        ui.button(ui.w - m - 220 * s, y, 220 * s, 46 * s, busy ? "Starting\u2026" : "Start game", false, hosting.canStart() && !busy ? this::startHosted : null, true);
    }

    /** Asks the server for a free table, sits down at it as its owner and hands over to the joined-table screen. */
    private void openServerTable() {
        final String relay = myRelay(), name = myName(), fmt = formatToSend();
        final int count = hostSeats;
        final DeckFile deck = find(myDeck);
        if (relay.isEmpty()) { netStatus = "Fill in the server address to run the game on the server."; return; }
        busy = true;
        netStatus = "";
        Thread t = new Thread(() -> {
            try {
                String code = dev.mulligan.host.net.RelayClient.findServerTable(relay);
                dev.mulligan.host.net.RemoteTable table = dev.mulligan.host.net.RemoteTable.connectByCode(relay, code, name);
                table.configure(fmt, count);
                String text = Files.readString(deck.path());
                table.submitDeck(deck.deck().name(), text);
                Gdx.app.postRunnable(() -> { joined = table; joinedCode = code; sentDeck = deck.path(); busy = false; open(Screen.JOIN); });
            } catch (IOException | RuntimeException e) {
                netStatus = "Could not get a server table: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                busy = false;
            }
        }, "mulligan-server-table");
        t.setDaemon(true);
        t.start();
    }

    private void openTable() {
        if (onServer) { openServerTable(); return; }
        try {
            services.setUndo(undo);
            services.setMulligans(mulligans);
            hosting = services.hostGame(formatToSend(), hostSeats, myName(), myDeck);
            netStatus = "";
            final String relay = myRelay();
            final dev.mulligan.host.net.TableServer table = hosting;
            if (!relay.isEmpty()) {
                relayBusy = true;
                Thread t = new Thread(() -> {
                    try { table.useRelay(relay); }
                    catch (IOException | RuntimeException e) {
                        netStatus = "No join code: could not reach the server at " + relay + " (" + e.getMessage() + "). Friends can still type your address.";
                    }
                    relayBusy = false;
                }, "mulligan-relay-register");
                t.setDaemon(true);
                t.start();
            }
        } catch (IOException | RuntimeException e) {
            notice = "Could not open a table: " + e.getMessage() + (String.valueOf(e.getMessage()).contains("in use") ? " (is another copy already hosting?)" : "");
        }
    }

    private void startHosted() {
        busy = true;
        final dev.mulligan.host.net.TableServer server = hosting;
        Thread t = new Thread(() -> {
            try {
                dev.mulligan.host.SeatLink seat = server.start();
                Gdx.app.postRunnable(() -> { busy = false; ui.wantArt(artFor(myDeck)); ui.enterTable(seat); });
            } catch (IOException | RuntimeException e) {
                netStatus = "Could not start: " + e.getMessage();
                busy = false;
            }
        }, "mulligan-host-start");
        t.setDaemon(true);
        t.start();
    }

    // ---- join a game ----------------------------------------------------------------------------------

    private void join() {
        float s = ui.s, m = 28 * s;
        netTest();
        float y = header(joined == null ? "Join game" : joined.serverTable() ? "Server table" : "Joined table");
        if (joined != null && joined.seat() != null) { ui.wantArt(artFor(sentDeck)); ui.enterTable(joined.seat()); return; }
        if (joined != null && joined.ended() != null) {
            notice = joined.ended();
            closeNetwork();
        }
        if (joined == null) {
            ui.line(ui.normal, "Code or address", m, y + 8 * s, 130 * s, TableApp.DIM, Align.left);
            ui.textField("join-address", m + 132 * s, y, 300 * s, 36 * s, "ABC234 or 192.168.1.20");
            ui.line(ui.normal, "Your name", m + 460 * s, y + 8 * s, 90 * s, TableApp.DIM, Align.left);
            ui.textField("player-name", m + 552 * s, y, 220 * s, 36 * s, "Player");
            ui.line(ui.normal, "Server", m, y + 54 * s, 130 * s, TableApp.DIM, Align.left);
            ui.textField("relay-address", m + 132 * s, y + 46 * s, 300 * s, 36 * s, "needed for join codes");
            ui.line(ui.small, "The host tells you this once; it is remembered.", m + 448 * s, y + 56 * s, 500 * s, TableApp.DIM, Align.left);
            boolean can = !busy && !ui.field("join-address").isBlank();
            ui.button(ui.w - m - 200 * s, y - 4 * s, 200 * s, 44 * s, busy ? "Connecting\u2026" : "Connect", false, can ? this::connect : null, true);
            y += 102 * s;
            ui.wrap(ui.normal, netStatus.isEmpty() ? "Ask the host for the join code or address shown on their Host game screen. You pick your deck after connecting." : netStatus,
                    m, y, ui.w - 2 * m, 80 * s, netStatus.isEmpty() ? TableApp.DIM : TableApp.SELECT);
            return;
        }
        dev.mulligan.protocol.HostMessage.Lobby lobby = joined.lobby();
        if (lobby == null) { ui.line(ui.normal, "Connected. Waiting for the host\u2026", m, y, ui.w - 2 * m, TableApp.DIM, Align.left); return; }
        format = lobby.format();
        if (format.regionMatches(true, 0, "Horde", 0, 5)) {    // "Horde: Zombies": the format, and which Horde
            int colon = format.indexOf(':');
            if (colon >= 0) hordeDeck = format.substring(colon + 1).strip();
            format = "Horde";
        }
        float leftW = (ui.w - 2 * m - 20 * s) * 0.5f, rx = m + leftW + 20 * s, rightW = ui.w - 2 * m - 20 * s - leftW;
        boolean own = joined.owner();
        String code = joinedCode;
        ui.line(ui.normal, lobby.format() + " table" + (own && code != null ? " on the server  \u00b7  join code " + code.substring(0, 3) + " " + code.substring(3) : ""), m, y, leftW, own ? TableApp.SELECT : TableApp.LIGHT, Align.left);
        ui.line(ui.normal, "Your deck", rx, y, rightW, TableApp.LIGHT, Align.left);

        y += 26 * s;
        float sy = y;
        for (dev.mulligan.protocol.HostMessage.LobbySeat seat : lobby.seats()) {
            float rh = 44 * s;
            ui.rr(m, sy, leftW, rh, 8 * s, TableApp.PANEL);
            boolean me = seat.seat() == lobby.yourSeat();
            String who = switch (seat.kind()) {
                case HOST -> seat.name() + " (host)";
                case REMOTE -> seat.name() + (me ? " (you)" : "");
                case AI -> "AI opponent";
                case OPEN -> "Open";
                default -> "Closed";
            };
            if (me) ui.rr(m + 3 * s, sy + 8 * s, 4 * s, rh - 16 * s, 2 * s, TableApp.SELECT);
            ui.line(ui.bold, who, m + 16 * s, sy + 13 * s, leftW * 0.55f, TableApp.LIGHT, Align.left);
            float controls = own && !me ? 244 * s : 0;
            ui.line(ui.small, seat.deckName() == null ? "" : seat.deckName() + (seat.ready() ? "   ready" : ""), m, sy + 15 * s, leftW - 16 * s - controls, seat.ready() ? TableApp.CHOSEN : TableApp.DIM, Align.right);
            if (own && !me) {
                float bx = m + leftW - 238 * s;
                final int idx = seat.seat();
                final List<DeckFile> decks = forFormat();
                boolean open = seat.kind() == dev.mulligan.protocol.HostMessage.SeatKind.OPEN || seat.kind() == dev.mulligan.protocol.HostMessage.SeatKind.REMOTE;
                ui.button(bx, sy + 6 * s, 78 * s, 32 * s, "Open", open, () -> joined.setSeat(idx, dev.mulligan.protocol.HostMessage.SeatKind.OPEN, null, null));
                ui.button(bx + 82 * s, sy + 6 * s, 52 * s, 32 * s, "AI", seat.kind() == dev.mulligan.protocol.HostMessage.SeatKind.AI, decks.isEmpty() ? null : () -> {
                    DeckFile d = decks.get(new Random().nextInt(decks.size()));
                    try { joined.setSeat(idx, dev.mulligan.protocol.HostMessage.SeatKind.AI, d.deck().name(), Files.readString(d.path())); }
                    catch (IOException e) { notice = "Could not read " + d.deck().name() + "."; }
                });
                ui.button(bx + 138 * s, sy + 6 * s, 94 * s, 32 * s, "Closed", seat.kind() == dev.mulligan.protocol.HostMessage.SeatKind.CLOSED, () -> joined.setSeat(idx, dev.mulligan.protocol.HostMessage.SeatKind.CLOSED, null, null));
            }
            sy += rh + 6 * s;
        }
        List<DeckFile> fit = forFormat();
        float listH = ui.h - y - 110 * s;
        if (lobby.format().equals("Dandan") && lobby.yourSeat() != 0) {
            if (sentDeck == null) { joined.submitDeck("Shared deck", "1 Island"); sentDeck = Path.of("shared deck"); }
            ui.ringed(rx, y, rightW, listH, 8 * s, TableApp.BG, TableApp.LINE, 1 * s);
            ui.wrap(ui.normal, "Dandan is played with one shared deck, chosen by the player in the first seat. You do not need a deck of your own.",
                    rx + 20 * s, y + 20 * s, rightW - 40 * s, 80 * s, TableApp.DIM);
        } else if (fit.isEmpty()) {
            ui.ringed(rx, y, rightW, listH, 8 * s, TableApp.BG, TableApp.LINE, 1 * s);
            ui.wrap(ui.normal, "You have no " + lobby.format() + " decks. Leave, build or import one under Decks, and join again.", rx + 20 * s, y + listH / 2 - 20 * s, rightW - 40 * s, 80 * s, TableApp.DIM);
        } else {
            final float joinBar = sourceBar("join", fit, rx, y, rightW);
            final List<DeckFile> shownDecks = shownIn("join", fit);
            if (shownDecks.isEmpty()) emptyNote("join", rx, y + joinBar, rightW);
            list("join-deck", rx, y + joinBar, rightW, listH - joinBar, shownDecks.size(), 32 * s, (i, lx, ly, lw, lh) -> {
                DeckFile d = shownDecks.get(i);
                deckRow(d, d.path().equals(sentDeck), lx, ly, lw, lh, () -> sendDeck(d));
            });
        }
        int seated = 0;
        boolean allReady = true;
        for (dev.mulligan.protocol.HostMessage.LobbySeat seat : lobby.seats()) {
            if (seat.kind() != dev.mulligan.protocol.HostMessage.SeatKind.REMOTE && seat.kind() != dev.mulligan.protocol.HostMessage.SeatKind.AI) continue;
            seated++;
            allReady &= seat.ready();
        }
        final boolean canStart = own && seated >= 2 && allReady;
        if (System.getenv("MULLIGAN_NET_TEST") != null && own && canStart && ++testFrames == 60) {
            ui.pictureAfterFrame = System.getenv("MULLIGAN_SHOT_LOBBY");
            joined.start();
        }
        String waitText = sentDeck == null ? "Click a deck to play it."
                : !own ? "Deck sent. Waiting for the game to start\u2026"
                : canStart ? "Everyone seated has a deck. Start when you are ready."
                : "Give friends the join code. You need at least two players, each with a deck.";
        ui.wrap(ui.normal, lobby.notice() != null && !lobby.notice().isEmpty() ? lobby.notice() : waitText,
                m, ui.h - 84 * s, ui.w - 2 * m - (own ? 250 * s : 0), 40 * s, sentDeck == null || canStart ? TableApp.SELECT : TableApp.DIM);
        if (own) ui.button(ui.w - m - 220 * s, ui.h - 96 * s, 220 * s, 46 * s, "Start game", false, canStart ? joined::start : null, true);
        if (joined.check() != null) ui.line(ui.small, joined.serverTable() ? "Encrypted between your computer and the server table."
                        : "Encrypted. Check number " + joined.check() + ": if the host sees the same number next to your name, nobody is in between.",
                m, ui.h - 52 * s, ui.w - 2 * m, TableApp.DIM, Align.left);
    }

    private void connect() {
        busy = true;
        netStatus = "";
        final String address = ui.field("join-address").replace(" ", ""), name = myName(), relay = myRelay();
        final boolean byCode = dev.mulligan.host.net.RelayClient.looksLikeCode(address) && !address.contains(".");
        if (byCode && relay.isEmpty()) {
            netStatus = "That looks like a join code. Fill in the server address (ask the host) to use it.";
            busy = false;
            return;
        }
        Thread t = new Thread(() -> {
            try {
                dev.mulligan.host.net.RemoteTable table = byCode
                        ? dev.mulligan.host.net.RemoteTable.connectByCode(relay, address, name)
                        : dev.mulligan.host.net.RemoteTable.connect(address, name);
                Gdx.app.postRunnable(() -> { joined = table; sentDeck = null; busy = false; });
            } catch (IOException | RuntimeException e) {
                String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                netStatus = byCode ? "Could not join with code " + address.toUpperCase() + ": " + why
                        : "Could not connect to " + address.strip() + ": " + why + ". Check the address, that the host has opened a table, and that both computers are on the same network.";
                busy = false;
            }
        }, "mulligan-join");
        t.setDaemon(true);
        t.start();
    }

    private void sendDeck(DeckFile d) {
        try {
            joined.submitDeck(d.deck().name(), Files.readString(d.path()));
            sentDeck = d.path();
        } catch (IOException e) {
            notice = "Could not read " + d.deck().name() + ".";
        }
    }

    // ---- deck list ------------------------------------------------------------------------------------

    private void deckList() {
        float s = ui.s, m = 28 * s;
        float y = header("Decks");
        float sideW = 250 * s, listW = ui.w - 2 * m - sideW - 20 * s, listH = ui.h - y - 60 * s;
        if (decks.isEmpty()) {
            ui.ringed(m, y, listW, listH, 8 * s, TableApp.BG, TableApp.LINE, 1 * s);
            ui.wrap(ui.normal, "No decks yet. Make a new one, or copy a decklist on a deck site and choose Import from clipboard.",
                    m + 30 * s, y + listH / 2 - 20 * s, listW - 60 * s, 80 * s, TableApp.DIM);
        } else {
            list("decks", m, y, listW, listH, decks.size(), 34 * s, (i, rx, ry, rw, rh) -> {
                DeckFile d = decks.get(i);
                deckRow(d, d.path().equals(selected), rx, ry, rw, rh, () -> { selected = d.path(); confirmDelete = null; });
            });
        }
        float bx = m + listW + 20 * s, by = y, bh = 40 * s, gap = 8 * s;
        DeckFile sel = find(selected);
        ui.button(bx, by, sideW, bh, "New deck", false, () -> edit(null, new Deck("New deck", List.of(), List.of())));
        by += bh + gap;
        ui.button(bx, by, sideW, bh, "Import from clipboard", false, this::importClipboard);
        by += bh + gap + 14 * s;
        ui.button(bx, by, sideW, bh, "Edit", false, sel == null ? null : () -> edit(sel.path(), sel.deck()));
        by += bh + gap;
        ui.button(bx, by, sideW, bh, "Duplicate", false, sel == null ? null : () -> edit(null, new Deck(sel.deck().name() + " copy", sel.deck().entries(), List.of())));
        by += bh + gap;
        boolean sure = sel != null && sel.path().equals(confirmDelete);
        ui.button(bx, by, sideW, bh, sure ? "Click again to delete" : "Delete", sure, sel == null ? null : () -> delete(sel));
        by += bh + gap + 14 * s;
        ui.button(bx, by, sideW, bh, "Open decks folder", false, this::openFolder);
        by += bh + gap + 10 * s;
        ui.wrap(ui.small, "Import: on Archidekt, MTGGoldfish, Moxfield or Arena, export or copy the deck as text, then press Import from clipboard. "
                + "You can also drop .txt or .dck files straight into the decks folder.", bx, by, sideW, 160 * s, TableApp.DIM);
    }

    private void importClipboard() {
        String clip = Gdx.app.getClipboard().getContents();
        Deck d = clip == null ? null : DecklistParser.parse("Imported deck", clip);
        if (d == null || d.entries().isEmpty()) { notice = "The clipboard does not hold a decklist. Copy one as text first."; return; }
        notice = "";
        edit(null, d);
    }

    private void delete(DeckFile d) {
        if (!d.path().equals(confirmDelete)) { confirmDelete = d.path(); return; }
        try {
            Files.delete(d.path());
            notice = "Deleted " + d.deck().name() + ".";
        } catch (IOException e) {
            notice = "Could not delete: " + e.getMessage();
        }
        confirmDelete = null;
        selected = null;
        reloadDecks();
    }

    // ---- editor ---------------------------------------------------------------------------------------

    private void edit(Path file, Deck deck) {
        editing = file;
        rows.clear();
        for (Entry e : deck.entries()) rows.add(new Row(e.cardName(), e.quantity(), e.section()));
        ui.setField("deck-name", deck.name());
        ui.setField("search", "");
        results = List.of();
        resultsFor = -1;
        notice = "";
        open(Screen.EDITOR);
    }

    private int count(Section sec) {
        int n = 0;
        for (Row r : rows) if (r.section == sec) n += r.qty;
        return n;
    }

    private void add(String name) {
        for (Row r : rows) if (r.section == Section.MAIN && r.name.equalsIgnoreCase(name)) { r.qty++; return; }
        rows.add(new Row(name, 1, Section.MAIN));
        scrolls.put("editor-deck", Integer.MAX_VALUE / 2);      // jump to the new row; clamped when drawn
    }

    private void editor() {
        float s = ui.s, m = 28 * s;
        float y = header(editing == null ? "New deck" : "Edit deck");
        float leftW = (ui.w - 2 * m - 20 * s) * 0.56f, rightW = ui.w - 2 * m - 20 * s - leftW, rx = m + leftW + 20 * s;

        ui.textField("deck-name", m, y, leftW - 230 * s, 34 * s, "Deck name");
        ui.button(m + leftW - 220 * s, y, 105 * s, 34 * s, "Save", false, this::save, true);
        ui.button(m + leftW - 105 * s, y, 105 * s, 34 * s, "Discard", false, this::back);
        ui.textField("search", rx, y, rightW, 34 * s, "Type a card name to search");
        y += 44 * s;

        ui.line(ui.small, "Main " + count(Section.MAIN) + "    Commander " + count(Section.COMMANDER) + "    Sideboard " + count(Section.SIDEBOARD)
                + (count(Section.MAYBEBOARD) > 0 ? "    Maybe " + count(Section.MAYBEBOARD) : ""), m, y, leftW, TableApp.DIM, Align.left);
        ui.line(ui.small, services.ready() ? "Click a result to add it. Point at a card to read it." : services.status(), rx, y, rightW, TableApp.DIM, Align.left);
        y += 20 * s;
        float listH = ui.h - y - 50 * s, rowH = 30 * s;

        if (rows.isEmpty()) {
            ui.ringed(m, y, leftW, listH, 8 * s, TableApp.BG, TableApp.LINE, 1 * s);
            ui.line(ui.normal, "Empty. Search on the right and click cards to add them.", m, y + listH / 2, leftW, TableApp.DIM, Align.center);
        } else {
            list("editor-deck", m, y, leftW, listH, rows.size(), rowH, (i, x, ry, rw, rh) -> {
                Row r = rows.get(i);
                boolean ok = known(r.name);
                ui.rr(x, ry, rw, rh, 6 * s, TableApp.PANEL);
                float b = rh;
                ui.button(x, ry, b, rh, " -", false, () -> { if (--r.qty <= 0) rows.remove(r); });
                ui.line(ui.normal, String.valueOf(r.qty), x + b, ry + 5 * s, 34 * s, TableApp.LIGHT, Align.center);
                ui.button(x + b + 34 * s, ry, b, rh, " +", false, () -> r.qty++);
                float secW = 96 * s, nx = x + 2 * b + 44 * s;
                Color c = ok ? TableApp.LIGHT : TableApp.ATTACK;
                ui.line(ui.normal, r.name + (ok ? "" : "   (not in the engine)"), nx, ry + 5 * s, rw - (nx - x) - secW - 8 * s, c, Align.left);
                ui.hoverCard(nx, ry, rw - (nx - x) - secW - 8 * s, rh, r.name, null);
                ui.button(x + rw - secW, ry, secW, rh, label(r.section), r.section != Section.MAIN, () -> r.section = next(r.section));
            });
        }

        int gen = ui.inputGeneration();
        if ((gen != resultsFor || (results.isEmpty() && resultsFor < 0)) && services.ready()) { results = services.searchCards(ui.field("search"), 60); resultsFor = gen; scrolls.put("editor-results", 0); }
        final List<String> shown = results;
        if (shown.isEmpty()) {
            ui.ringed(rx, y, rightW, listH, 8 * s, TableApp.BG, TableApp.LINE, 1 * s);
            ui.line(ui.normal, ui.field("search").isBlank() ? "Search results appear here" : "No card with that name", rx, y + listH / 2, rightW, TableApp.DIM, Align.center);
        } else {
            list("editor-results", rx, y, rightW, listH, shown.size(), rowH, (i, x, ry, rw, rh) -> {
                String name = shown.get(i);
                View.CardInfo ci = cardInfo(name);
                boolean hot = ui.over(x, ry, rw, rh);
                ui.rr(x, ry, rw, rh, 6 * s, hot ? TableApp.BUTTON_HOT : TableApp.PANEL);
                if (ci != null) ui.rr(x + 4 * s, ry + 5 * s, 6 * s, rh - 10 * s, 3 * s, TableApp.tint(ci));
                ui.line(ui.normal, name, x + 18 * s, ry + 5 * s, rw - 90 * s, TableApp.LIGHT, Align.left);
                if (ci != null) ui.line(ui.small, ci.manaCost(), x, ry + 7 * s, rw - 10 * s, TableApp.DIM, Align.right);
                ui.hoverCard(x, ry, rw, rh, name, () -> add(name));
            });
        }
    }

    private static String label(Section sec) {
        return switch (sec) {
            case COMMANDER -> "Commander";
            case SIDEBOARD -> "Sideboard";
            case COMPANION -> "Companion";
            case MAYBEBOARD -> "Maybe";
            default -> "Main";
        };
    }

    private static Section next(Section sec) {
        return switch (sec) {
            case MAIN -> Section.COMMANDER;
            case COMMANDER -> Section.SIDEBOARD;
            case SIDEBOARD -> Section.MAYBEBOARD;
            default -> Section.MAIN;
        };
    }

    private void save() {
        String name = ui.field("deck-name").strip();
        String safe = name.replaceAll("[^\\p{L}\\p{N} ._-]", "").strip();
        if (safe.isEmpty()) { notice = "Give the deck a name first."; return; }
        if (rows.isEmpty()) { notice = "The deck is empty."; return; }
        List<Entry> entries = new ArrayList<>();
        for (Row r : rows) entries.add(new Entry(r.qty, r.name, r.section, null, null));
        Path target = services.decksDir().resolve(safe + ".txt");
        try {
            if (Files.exists(target) && !target.equals(editing)) { notice = "A deck called " + safe + " already exists. Pick another name."; return; }
            Files.createDirectories(services.decksDir());
            Files.writeString(target, DecklistWriter.write(new Deck(safe, entries, List.of())));
            // A renamed deck, or one converted from another file type, replaces its old file.
            if (editing != null && !editing.equals(target)) Files.deleteIfExists(editing);
            selected = target;
            open(Screen.DECKS);
            notice = "Saved " + safe + ".";
        } catch (IOException e) {
            notice = "Could not save: " + e.getMessage();
        }
    }

    // ---- help -------------------------------------------------------------------------------------------

    private void help() {
        float s = ui.s, m = 28 * s;
        float y = header("How to play") + 10 * s;
        String[] lines = {
                "Cards you can play or pick are outlined in yellow. Click one to use it.",
                "The bar across the middle shows whose turn it is and the current step.",
                "Point at any card to see it large with its full text.",
                "A sideways card is tapped.",
                "",
                "Space or Enter   press the first button (usually Pass or OK)",
                "Esc              press the second button (usually Cancel)",
                "Ctrl+Z           undo your last action, when the table allows undo",
                "1 to 9           press that numbered button",
                "Tab              show or hide the side panel",
                "Mouse wheel      scroll a list",
                "",
                "Decks are text files in your decks folder. Build them under Decks, or paste a list",
                "copied from a deck site with Import from clipboard.",
        };
        for (String l : lines) { ui.line(ui.normal, l, m, y, ui.w - 2 * m, TableApp.LIGHT, Align.left); y += 26 * s; }
    }
}
