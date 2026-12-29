package dev.mulligan.client;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.InputAdapter;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator.FreeTypeFontParameter;
import com.badlogic.gdx.graphics.glutils.ShapeRenderer;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.ScreenUtils;
import dev.mulligan.clientcore.RowLayout;
import dev.mulligan.host.LocalServices;
import dev.mulligan.host.SeatLink;
import dev.mulligan.host.SeatLink.TableUpdate;
import dev.mulligan.protocol.View;
import dev.mulligan.protocol.View.Choice;
import dev.mulligan.protocol.View.PermanentGroup;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * The application window: the game table, plus the small drawing and input toolkit the
 * menu screens in {@link Menus} share. The table draws only from protocol views handed over
 * by a {@link SeatLink} and answers prompts through it; nothing here knows about the rules
 * engine.
 *
 * <p>Deliberately plain: flat rectangles and text. Cards are drawn as text tiles. Identical
 * permanents arrive as one group and are drawn as one tile with a count. Nothing is redrawn
 * unless the state or the mouse changed.
 */
public final class TableApp extends ApplicationAdapter {

    /** Optional settings, mostly for automated checks. */
    public record Options(String fontFile, String regularFontFile, int autoplay, String screenshotFile, long seed, int hoverX, int hoverY,
                          boolean panelOpen, String startScreen, String quickStart) {}

    enum Screen { HOME, SOLO, HOST, JOIN, DECKS, EDITOR, HELP, SETTINGS, TABLE }

    final LocalServices services;
    private final Options options;
    private final Menus menus;
    Screen screen = Screen.HOME;
    private volatile SeatLink link;
    private volatile String tableStatus = "";
    /** Looks up card text for whatever the mouse is over; set by the screen being drawn. */
    private Function<String, View.CardInfo> cardResolver = k -> null;

    // one-line text fields
    String focus;
    private final Map<String, StringBuilder> fields = new HashMap<>();

    private OrthographicCamera cam;
    private ShapeRenderer shapes;
    private SpriteBatch batch;
    /** small and normal are regular weight for reading; the rest are bold for names and headings. */
    BitmapFont small, normal, smallBold, bold, big, title;
    float s = 1f;
    int w, h;

    int mouseX = -1, mouseY = -1;
    private long promptId = -1;
    private final List<Integer> picked = new ArrayList<>();
    private int listScroll;
    boolean panelOpen;
    private float userScale = 1f;

    /** Makes everything larger or smaller on top of the automatic fit to the window. */
    void setUserScale(float scale) {
        userScale = Math.max(0.7f, Math.min(1.6f, scale));
        if (cam != null) resize(w, h);
    }
    private volatile boolean running = true;

    // test hooks
    private int autoplayLeft;
    private long lastAuto;
    private int settleFrames;
    private Random rnd;

    // per-frame draw queues
    private record Fill(float x, float y, float w, float h, Color c, float r) {}
    private record Image(com.badlogic.gdx.graphics.Texture t, float x, float y, float w, float h, float alpha, float part) {}
    private final List<Image> images = new ArrayList<>();
    /** Shapes that belong on top of pictures: badges and the like. */
    private final List<Fill> overFills = new ArrayList<>();
    CardImages cardImages;
    private record Text(BitmapFont f, GlyphLayout g, float x, float y) {}
    /** A card in hand as drawn this frame: pressing it starts a click or a drag. */
    private record HandHit(long id, float x, float y, float w, float h, Runnable click, String name, Color tint) {}
    private final List<HandHit> handHits = new ArrayList<>();
    /** The player's own order for their hand: card ids, left to right. Kept only in this window. */
    private final List<Long> handOrder = new ArrayList<>();
    private HandHit pressed;
    private float pressX;
    private boolean dragging;

    /** Puts the player's hand in their own order; cards they have not placed yet go on the right. */
    private List<View.Card> ordered(List<View.Card> hand) {
        Map<Long, View.Card> byId = new java.util.LinkedHashMap<>();
        for (View.Card c : hand) byId.put(c.id(), c);
        handOrder.retainAll(byId.keySet());
        for (Long id : byId.keySet()) if (!handOrder.contains(id)) handOrder.add(id);
        List<View.Card> out = new ArrayList<>(hand.size());
        for (Long id : handOrder) out.add(byId.get(id));
        return out;
    }

    /** Where a dragged hand card would land if dropped at this x: an index into the hand as drawn. */
    private int dropIndex(float x) {
        int at = 0;
        for (HandHit hh : handHits) if (x > hh.x() + hh.w() / 2f) at++;
        return at;
    }

    private void dropHandCard(long id, float x) {
        int from = handOrder.indexOf(id);
        if (from < 0) return;
        int to = dropIndex(x);
        if (to > from) to--;                                   // the card itself leaves a gap
        handOrder.remove(from);
        handOrder.add(Math.max(0, Math.min(handOrder.size(), to)), id);
    }

    private record Hit(float x, float y, float w, float h, Runnable click, String cardKey, PermanentGroup group) {}
    private final List<Fill> fills = new ArrayList<>();
    private final List<float[]> thick = new ArrayList<>();       // x1, y1, x2, y2, width
    private final List<Color> thickColors = new ArrayList<>();
    /** Where things were drawn this frame, so combat arrows can find them. */
    private final Map<Long, float[]> groupCentres = new HashMap<>();
    private final Map<Integer, float[]> seatAnchors = new HashMap<>();
    private final List<PermanentGroup> inCombat = new ArrayList<>();
    private final List<float[]> tris = new ArrayList<>();
    private final List<Color> triColors = new ArrayList<>();
    private final List<Text> texts = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();
    private int inputGeneration;
    private boolean quickPending;
    String pictureAfterFrame;
    private boolean rematched;
    private int stackFrames;

    static final Color BG = Color.valueOf("111317"), PANEL = Color.valueOf("191c21"), LINE = Color.valueOf("2a2f37"),
            INK = Color.valueOf("15171b"), LIGHT = Color.valueOf("e6e9ed"), DIM = Color.valueOf("8b93a0"),
            SELECT = Color.valueOf("f5c84c"), SELECT_HOT = Color.valueOf("ffd970"), CHOSEN = Color.valueOf("58cf8a"),
            ATTACK = Color.valueOf("ff6b5e"), BLOCK = Color.valueOf("63a8ff"),
            BUTTON = Color.valueOf("262b33"), BUTTON_HOT = Color.valueOf("343b47"), BUTTON_OFF = Color.valueOf("1c1f25"),
            HIDDEN = Color.valueOf("5d646d"), ACTIVE_ZONE = Color.valueOf("171b21"), SHADE = new Color(0f, 0f, 0f, 0.62f);

    public TableApp(LocalServices services, Options options) {
        this.services = services;
        this.options = options;
        this.quickPending = options.quickStart() != null;
        this.autoplayLeft = options.autoplay();
        this.rnd = new Random(options.seed());
        this.panelOpen = options.panelOpen();
        this.mouseX = options.hoverX();
        this.mouseY = options.hoverY();
        this.menus = new Menus(this);             // last: it applies saved settings to the fields above
    }

    // ---- lifecycle ----------------------------------------------------------------------------

    @Override public void create() {
        MacDock.useAppIcon(services.dataDir());
        startFrameWatch();
        cam = new OrthographicCamera();
        shapes = new ShapeRenderer();
        batch = new SpriteBatch();
        cardImages = new CardImages(services.dataDir().resolve("cache").resolve("card-images"), menus.imagesOn());
        boolean testing = options.autoplay() > 0 || options.screenshotFile() != null;
        Gdx.graphics.setContinuousRendering(testing);
        Gdx.input.setInputProcessor(new InputAdapter() {
            @Override public boolean mouseMoved(int x, int y) { if (options.hoverX() < 0) { mouseX = x; mouseY = y; } return true; }
            @Override public boolean touchDragged(int x, int y, int pointer) {
                if (options.hoverX() < 0) { mouseX = x; mouseY = y; }
                if (pressed != null && Math.abs(x - pressX) > 10 * s) dragging = true;
                return true;
            }
            @Override public boolean touchDown(int x, int y, int pointer, int button) {
                mouseX = x; mouseY = y;
                if (screen == Screen.TABLE && pile == null) {
                    for (int i = handHits.size() - 1; i >= 0; i--) {             // a hand card: wait to see whether this is a click or a drag
                        HandHit hh = handHits.get(i);
                        if (over(hh.x(), hh.y(), hh.w(), hh.h())) { pressed = hh; pressX = x; dragging = false; return true; }
                    }
                }
                click();
                return true;
            }
            @Override public boolean touchUp(int x, int y, int pointer, int button) {
                HandHit was = pressed;
                pressed = null;
                if (was == null) return true;
                if (!dragging) { if (was.click() != null) was.click().run(); }
                else dropHandCard(was.id(), x);
                dragging = false;
                Gdx.graphics.requestRendering();
                return true;
            }
            @Override public boolean scrolled(float dx, float dy) {
                if (screen == Screen.TABLE && pile != null) pileScroll += (int) Math.signum(dy) * 2;
                else if (screen == Screen.TABLE && mouseX >= logLeft && mouseY >= logTop && mouseY <= logBottom) logScroll = Math.max(0, logScroll - (int) Math.signum(dy) * 3);
                else if (screen == Screen.TABLE) listScroll = Math.max(0, listScroll + (int) Math.signum(dy));
                else menus.scroll((int) Math.signum(dy));
                return true;
            }
            @Override public boolean keyDown(int key) { key(key); return true; }
            @Override public boolean keyTyped(char c) { typed(c); return true; }
        });
        // Redraw when the host publishes something new, without rendering continuously.
        Thread watcher = new Thread(() -> {
            long seen = -1;
            int lobbyTick = 0;
            String seenStatus = "";
            while (running) {
                SeatLink l = link;
                long rev = l == null ? -1 : l.latest().revision();
                String st = services.status() + services.ready() + screen + tableStatus;
                if (rev != seen || !st.equals(seenStatus)) { seen = rev; seenStatus = st; Gdx.graphics.requestRendering(); }
                else if ((screen == Screen.HOST || screen == Screen.JOIN) && ++lobbyTick % 8 == 0) Gdx.graphics.requestRendering();   // lobbies change on their own
                try { Thread.sleep(30); } catch (InterruptedException e) { return; }
            }
        }, "mulligan-redraw");
        watcher.setDaemon(true);
        watcher.start();
        resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
        if (options.startScreen() != null) {
            Screen start = Screen.valueOf(options.startScreen().toUpperCase());
            if (start == Screen.EDITOR) menus.demoEditor(); else menus.open(start);
        }
    }

    // ---- moving between the menus and a game ---------------------------------------------------

    /** Starts a local game in the background and switches to the table. */
    // ---- card pictures before the game ---------------------------------------------------------
    private List<String> artWanted;
    private long artDeadline;

    /** Asks for the pictures of these cards now and holds the table back, briefly, until they are in. */
    void wantArt(List<String> cardKeys) {
        if (cardImages == null || !cardImages.enabled() || cardKeys.isEmpty()) return;
        artWanted = new ArrayList<>(new java.util.LinkedHashSet<>(cardKeys));
        artDeadline = System.currentTimeMillis() + 90_000;          // a hundred new cards take about half a minute; there is a button to skip
        cardImages.preload(artWanted, false);
    }

    /** Draws the waiting screen and returns true while pictures for this game are still coming in. */
    private boolean artGate() {
        if (artWanted == null) return false;
        int missing = 0;
        for (String k : artWanted) if (!cardImages.settled(k)) missing++;
        if (missing == 0 || System.currentTimeMillis() > artDeadline || !cardImages.enabled()) { artWanted = null; return false; }
        int total = artWanted.size();
        line(big, "Getting card pictures\u2026", 0, h / 2f - 40 * s, w, LIGHT, Align.center);
        line(normal, (total - missing) + " of " + total + " ready. This happens once per card; they are kept on this computer.", 0, h / 2f, w, DIM, Align.center);
        float bw = 360 * s, bx = (w - bw) / 2f, by = h / 2f + 34 * s;
        rr(bx, by, bw, 8 * s, 4 * s, PANEL);
        rr(bx, by, bw * (total - missing) / (float) total, 8 * s, 4 * s, SELECT);
        button((w - 220 * s) / 2f, by + 30 * s, 220 * s, 40 * s, "Start without them", false, () -> artWanted = null);
        flush();
        Gdx.graphics.requestRendering();
        return true;
    }

    void startSolo(String format, java.nio.file.Path myDeck, List<java.nio.file.Path> aiDecks) {
        List<String> art = new ArrayList<>(menus.artFor(myDeck));
        for (java.nio.file.Path ai : aiDecks) art.addAll(menus.artFor(ai));
        wantArt(art);
        link = null;
        tableStatus = "Starting game\u2026";
        screen = Screen.TABLE;
        promptId = -1;
        Thread t = new Thread(() -> {
            try {
                link = services.startSolo(format, myDeck, aiDecks);
            } catch (Throwable e) {
                e.printStackTrace();
                tableStatus = "Could not start the game: " + e.getMessage() + "   (Esc: back to menu)";
            }
        }, "mulligan-start");
        t.setDaemon(true);
        t.start();
    }

    /** Switches to the table for a game that is already running: a hosted or joined one. */
    void enterTable(SeatLink seat) {
        resetEffects();
        link = seat;
        tableStatus = "Starting game\u2026";
        promptId = -1;
        pile = null;
        screen = Screen.TABLE;
    }

    /** Leaves the table for the home screen, conceding if the game is still going. */
    void leaveTable() {
        resetEffects();
        SeatLink l = link;
        if (l != null && !l.latest().finished()) l.leaveGame();
        menus.closeNetwork();
        link = null;
        pile = null;
        menus.open(Screen.HOME);
    }

    // ---- text fields ---------------------------------------------------------------------------

    String field(String id) { return fields.computeIfAbsent(id, k -> new StringBuilder()).toString(); }

    void setField(String id, String text) { fields.put(id, new StringBuilder(text == null ? "" : text)); }

    /** A one-line text box. Click to type in it. */
    void textField(String id, float x, float y, float fw, float fh, String placeholder) {
        boolean on = id.equals(focus);
        ringed(x, y, fw, fh, 6 * s, BUTTON_OFF, on ? SELECT : LINE, (on ? 2 : 1) * s);
        String text = field(id);
        boolean empty = text.isEmpty();
        line(normal, empty && !on ? placeholder : text + (on ? "|" : ""), x + 8 * s, y + (fh - normal.getCapHeight()) / 2f - 2 * s,
                fw - 16 * s, empty && !on ? DIM : LIGHT, Align.left);
        hits.add(new Hit(x, y, fw, fh, () -> focus = id, null, null));
    }

    private void typed(char c) {
        if (focus == null) return;
        StringBuilder sb = fields.computeIfAbsent(focus, k -> new StringBuilder());
        if (c == '\b') { if (sb.length() > 0) sb.setLength(sb.length() - 1); }
        else if (c >= 32 && c != 127 && sb.length() < 80) sb.append(c);
        inputGeneration++;
    }

    /** Changes whenever the player types; screens use it to know when to redo a search. */
    int inputGeneration() { return inputGeneration; }

    @Override public void resize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        w = width; h = height;
        s = Math.max(0.6f, Math.min(width / 1280f, height / 800f)) * userScale;
        cam.setToOrtho(true, w, h);
        if (small != null) disposeFonts();
        String regular = options.regularFontFile() != null ? options.regularFontFile() : options.fontFile();
        small = font(regular, 12); normal = font(regular, 14);
        smallBold = font(options.fontFile(), 12); bold = font(options.fontFile(), 14);
        big = font(options.fontFile(), 18); title = font(options.fontFile(), 34);
    }

    private void disposeFonts() {
        small.dispose(); normal.dispose(); smallBold.dispose(); bold.dispose(); big.dispose(); title.dispose();
    }

    private BitmapFont font(String file, int size) {
        try {
            if (file != null && Gdx.files.absolute(file).exists()) {
                FreeTypeFontGenerator gen = new FreeTypeFontGenerator(Gdx.files.absolute(file));
                FreeTypeFontParameter p = new FreeTypeFontParameter();
                p.size = Math.max(9, Math.round(size * s));
                p.flip = true;
                p.hinting = FreeTypeFontGenerator.Hinting.Slight;
                p.minFilter = com.badlogic.gdx.graphics.Texture.TextureFilter.Linear;
                p.magFilter = com.badlogic.gdx.graphics.Texture.TextureFilter.Linear;
                p.characters = FreeTypeFontGenerator.DEFAULT_CHARS + "×—…·•«»";
                BitmapFont f = gen.generateFont(p);
                gen.dispose();
                return f;
            }
        } catch (RuntimeException e) {
            // fall through to the built-in font
        }
        return new BitmapFont(true);
    }

    @Override public void dispose() {
        running = false;
        menus.closeNetwork();          // closing the window tells the other players straight away
        shapes.dispose(); batch.dispose(); disposeFonts(); cardImages.dispose();
    }

    // ---- drawing primitives ---------------------------------------------------------------------

    void fill(float x, float y, float fw, float fh, Color c) { fills.add(new Fill(x, y, fw, fh, c, 0)); }

    /** A filled rectangle with rounded corners. */
    void rr(float x, float y, float fw, float fh, float radius, Color c) {
        fills.add(new Fill(x, y, fw, fh, c, Math.max(0, Math.min(radius, Math.min(fw, fh) / 2f))));
    }

    /** An arrow from one point to another, stopping a little short of both. */
    void arrow(float x1, float y1, float x2, float y2, Color c, float width) {
        float dx = x2 - x1, dy = y2 - y1, len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 30 * s) return;
        float ux = dx / len, uy = dy / len;
        float head = 13 * s, startGap = 18 * s, endGap = 6 * s;
        float sx = x1 + ux * startGap, sy = y1 + uy * startGap;
        float ex = x2 - ux * endGap, ey = y2 - uy * endGap;
        float bx = ex - ux * head, by = ey - uy * head;
        thick.add(new float[]{sx, sy, bx, by, width});
        thickColors.add(c);
        tris.add(new float[]{ex, ey, bx - uy * head * 0.55f, by + ux * head * 0.55f, bx + uy * head * 0.55f, by - ux * head * 0.55f});
        triColors.add(c);
    }

    /** A small heart, for life totals. */
    void heart(float x, float y, float z, Color c) {
        float r = z * 0.27f;
        rr(x, y + z * 0.04f, 2 * r, 2 * r, r, c);
        rr(x + z - 2 * r, y + z * 0.04f, 2 * r, 2 * r, r, c);
        tris.add(new float[]{x + z * 0.03f, y + z * 0.42f, x + z * 0.97f, y + z * 0.42f, x + z * 0.5f, y + z * 0.98f});
        triColors.add(c);
        fill(x + z * 0.2f, y + z * 0.25f, z * 0.6f, z * 0.2f, c);
    }

    /** A small headstone, for graveyards. */
    void headstone(float x, float y, float z, Color c) {
        rr(x + z * 0.16f, y, z * 0.68f, z * 0.8f, z * 0.34f, c);
        fill(x + z * 0.16f, y + z * 0.4f, z * 0.68f, z * 0.46f, c);
        fill(x, y + z * 0.84f, z, z * 0.16f, c);
    }

    /** A card picture, drawn over ordinary shapes and under text and {@link #rrOver} shapes. */
    void image(com.badlogic.gdx.graphics.Texture t, float x, float y, float iw, float ih, float alpha) {
        images.add(new Image(t, x, y, iw, ih, alpha, 1f));
    }

    /** Only the top part of a card picture (0 to 1 of its height): for the short tiles of graveyard and exile. */
    void imageTop(com.badlogic.gdx.graphics.Texture t, float x, float y, float iw, float ih, float part) {
        images.add(new Image(t, x, y, iw, ih, 1f, part));
    }

    /** A rounded shape drawn on top of pictures. */
    void rrOver(float x, float y, float fw, float fh, float radius, Color c) {
        overFills.add(new Fill(x, y, fw, fh, c, Math.max(0, Math.min(radius, Math.min(fw, fh) / 2f))));
    }

    /**
     * The mark on a card the player has ticked: a green band across it saying "Picked" (or how
     * many of a pile). With the thick green outline, it cannot be mistaken for a card that is
     * only available to pick.
     */
    private void pickedBand(float x, float y, float cw, float ch, int chosen, int outOf) {
        String label = outOf > 1 ? "Picked " + chosen + " of " + outOf : "Picked";
        if (new GlyphLayout(smallBold, label).width > cw - 10 * s) label = outOf > 1 ? chosen + " of " + outOf : "\u2022";
        float bh = 17 * s, by = y + ch * 0.56f;
        rrOver(x + 3 * s, by, cw - 6 * s, bh, 6 * s, CHOSEN);
        line(smallBold, label, x + 3 * s, by + (bh - smallBold.getLineHeight()) / 2f + 1 * s, cw - 6 * s, INK, Align.center);
    }

    /** A rounded shape with a ring around it: cards, selected buttons. */
    void ringed(float x, float y, float fw, float fh, float radius, Color c, Color ring, float ringW) {
        if (ring != null) rr(x - ringW, y - ringW, fw + 2 * ringW, fh + 2 * ringW, radius + ringW, ring);
        rr(x, y, fw, fh, radius, c);
    }

    void border(float x, float y, float bw, float bh, float t, Color c) {
        fill(x, y, bw, t, c); fill(x, y + bh - t, bw, t, c); fill(x, y, t, bh, c); fill(x + bw - t, y, t, bh, c);
    }

    /** Queues one line, cut short with an ellipsis if it does not fit. Returns its height. */
    float line(BitmapFont f, String str, float x, float y, float width, Color c, int align) {
        GlyphLayout g = new GlyphLayout(f, str == null ? "" : str, 0, str == null ? 0 : str.length(), c, width, align, false, "…");
        texts.add(new Text(f, g, x, y));
        return f.getLineHeight();
    }

    /** Queues wrapped text, at most maxHeight tall. Returns the height used. */
    float wrap(BitmapFont f, String str, float x, float y, float width, float maxHeight, Color c) {
        if (str == null || str.isEmpty()) return 0;
        // No room for even one line (a card shrunk to fit a crowded table): draw nothing.
        if (maxHeight < f.getCapHeight() || width < f.getSpaceXadvance()) return 0;
        String t = str;
        GlyphLayout g = new GlyphLayout(f, t, c, width, Align.left, true);
        // Cut the text back until it fits. Every pass makes it at least one character shorter, so
        // this always ends. (It used to stop shortening at nine characters and then go round for
        // ever when even those did not fit, which froze the whole window.)
        while (g.height > maxHeight && t.length() > 2) {
            int keep = Math.max(1, Math.min(t.length() - 2, (int) (t.length() * 0.85f)));
            t = t.substring(0, keep).trim() + "…";
            g = new GlyphLayout(f, t, c, width, Align.left, true);
        }
        if (g.height > maxHeight) return line(f, str, x, y, width, c, Align.left);     // still too tall: one line, cut short
        texts.add(new Text(f, g, x, y));
        return g.height + f.getLineHeight() * 0.25f;
    }

    void flush() {
        boolean lines = !thick.isEmpty() || !tris.isEmpty();
        if (!fills.isEmpty() || lines) {
            beginShapes();
            for (Fill f : fills) shape(f);
            for (int i = 0; i < thick.size(); i++) {
                float[] t = thick.get(i);
                shapes.setColor(thickColors.get(i));
                shapes.rectLine(t[0], t[1], t[2], t[3], t[4]);
            }
            for (int i = 0; i < tris.size(); i++) {
                float[] t = tris.get(i);
                shapes.setColor(triColors.get(i));
                shapes.triangle(t[0], t[1], t[2], t[3], t[4], t[5]);
            }
            shapes.end();
            fills.clear(); thick.clear(); thickColors.clear(); tris.clear(); triColors.clear();
        }
        if (!images.isEmpty()) {
            batch.setProjectionMatrix(cam.combined);
            batch.begin();
            for (Image im : images) {
                batch.setColor(1f, 1f, 1f, im.alpha());
                // the camera has y pointing down, so the picture is flipped back
                batch.draw(im.t(), im.x(), im.y(), im.w(), im.h(), 0, 0, im.t().getWidth(), Math.round(im.t().getHeight() * im.part()), false, true);
            }
            batch.setColor(Color.WHITE);
            batch.end();
            images.clear();
        }
        if (!overFills.isEmpty()) {
            beginShapes();
            for (Fill f : overFills) shape(f);
            shapes.end();
            overFills.clear();
        }
        if (!texts.isEmpty()) {
            batch.setProjectionMatrix(cam.combined);
            batch.begin();
            for (Text t : texts) t.f().draw(batch, t.g(), t.x(), t.y());
            batch.end();
            texts.clear();
        }
    }

    private void beginShapes() {
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        shapes.setProjectionMatrix(cam.combined);
        shapes.begin(ShapeRenderer.ShapeType.Filled);
    }

    private void shape(Fill f) {
        shapes.setColor(f.c());
        float r = f.r();
        if (r < 0.75f) { shapes.rect(f.x(), f.y(), f.w(), f.h()); return; }
        // Pieces that do not overlap, so see-through colours stay even.
        shapes.rect(f.x() + r, f.y(), f.w() - 2 * r, f.h());
        shapes.rect(f.x(), f.y() + r, r, f.h() - 2 * r);
        shapes.rect(f.x() + f.w() - r, f.y() + r, r, f.h() - 2 * r);
        int seg = Math.max(6, (int) r);
        shapes.arc(f.x() + r, f.y() + r, r, 180, 90, seg);
        shapes.arc(f.x() + f.w() - r, f.y() + r, r, 270, 90, seg);
        shapes.arc(f.x() + r, f.y() + f.h() - r, r, 90, 90, seg);
        shapes.arc(f.x() + f.w() - r, f.y() + f.h() - r, r, 0, 90, seg);
    }

    /** Draws what is queued turned a quarter turn about a point: how a tapped card is shown. */
    private void flushSideways(float cx, float cy) {
        Matrix4 m = new Matrix4().translate(cx, cy, 0).rotate(0, 0, 1, 90).translate(-cx, -cy, 0);
        shapes.setTransformMatrix(m);
        batch.setTransformMatrix(m);
        flush();
        m.idt();
        shapes.setTransformMatrix(m);
        batch.setTransformMatrix(m);
    }

    boolean over(float x, float y, float bw, float bh) {
        return mouseX >= x && mouseX < x + bw && mouseY >= y && mouseY < y + bh;
    }

    // ---- frame ----------------------------------------------------------------------------------

    private boolean hangTested;
    private volatile long frameStarted;                // 0 between frames
    private volatile boolean frameReported;

    /**
     * A frame that never finishes freezes the window without any error. This watcher notices one
     * that has been going for five seconds and writes where it is stuck to the logs, once.
     */
    private void startFrameWatch() {
        final Thread drawing = Thread.currentThread();
        Thread t = new Thread(() -> {
            while (running) {
                try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                long started = frameStarted;
                if (started == 0 || frameReported || System.currentTimeMillis() - started < 5000) continue;
                frameReported = true;
                StringBuilder b = new StringBuilder("WINDOW NOT RESPONDING: the screen has not finished drawing for 5 seconds. It is stuck here:");
                for (StackTraceElement e : drawing.getStackTrace()) b.append(System.lineSeparator()).append("\tat ").append(e);
                System.err.println(b);
                if (problemSink != null) problemSink.accept(b.toString());
            }
        }, "mulligan-frame-watch");
        t.setDaemon(true);
        t.start();
    }

    /** Where to also report a frozen window (the game's own log file); set by the app. */
    public java.util.function.Consumer<String> problemSink;

    @Override public void render() {
        frameStarted = System.currentTimeMillis();
        try {
            renderFrame();
        } finally {
            frameStarted = 0;
            frameReported = false;
        }
    }

    private void renderFrame() {
        ScreenUtils.clear(BG);
        hits.clear();
        if (System.getenv("MULLIGAN_SELFTEST_HANG") != null && !hangTested) {      // automated checks: the watcher must report a stuck frame
            hangTested = true;
            try { Thread.sleep(7000); } catch (InterruptedException e) { /* test only */ }
            Gdx.app.exit();
            return;
        }
        if (System.getenv("MULLIGAN_SELFTEST_WRAP") != null) {       // automated checks: text fitting must always finish
            String[] words = {"Armored Ascension", "Zombie Druid Token", "Rise of the Dark Realms", "Whenever one or more cards leave your graveyard, create a 2/2 black Zombie Druid creature token.", "Abcdefghi", "A"};
            float[] widths = {0.5f, 3, 12, 40, 160}, heights = {-20, 0, 1, 6, 13, 20, 60};
            int n = 0;
            for (BitmapFont f : new BitmapFont[]{small, smallBold, normal, big})
                for (String w : words) for (float wd : widths) for (float ht : heights) { wrap(f, w, 0, 0, wd, ht, INK); n++; }
            texts.clear();
            System.out.println("WRAP SELFTEST PASSED: " + n + " cases");
            Gdx.app.exit();
            return;
        }
        if (quickPending && services.ready()) {                 // test hook: straight into a game
            quickPending = false;
            String[] q = options.quickStart().split(";");
            List<java.nio.file.Path> ai = new ArrayList<>();
            for (int i = 2; i < q.length; i++) ai.add(java.nio.file.Path.of(q[i]));
            startSolo(q[0], java.nio.file.Path.of(q[1]), ai);
        }
        if (screen != Screen.TABLE) {
            cardResolver = menus::cardInfo;
            menus.draw();
            flush();
            popup();
            flush();
            if (pictureAfterFrame != null) { savePicture(pictureAfterFrame); pictureAfterFrame = null; }
            menuShot();
            return;
        }
        SeatLink link = this.link;
        TableUpdate u = link == null ? null : testPrompt(link.latest());
        if (u == null || u.game() == null) {
            line(big, link == null ? tableStatus : "Starting game\u2026", 0, h / 2f - 20 * s, w, LIGHT, Align.center);
            flush();
            return;
        }
        if (artGate()) return;
        cardResolver = link::card;
        View.Prompt p = u.prompt();
        if (p == null || p.promptId() != promptId) { picked.clear(); listScroll = 0; promptId = p == null ? -1 : p.promptId(); }

        float panelW = panelOpen ? Math.round(330 * s) : 0;
        float tableW = w - panelW;
        fxActive = false;
        drawTable(link, u, p, tableW);
        flush();
        if (fxActive) Gdx.graphics.requestRendering();          // keep drawing only while something is moving
        if (panelOpen) drawPanel(link, u, p, tableW, panelW);
        flush();
        if (pile != null) { drawPile(); flush(); }
        String fxShots = System.getenv("MULLIGAN_SHOT_FX");                 // automated checks: pictures of effects in flight
        if (fxShots != null && fxShot < 8 && ++fxFrame % 5 == 0) {
            String kind = !ghosts.isEmpty() ? "ghost" : !lifeFx.isEmpty() ? "life" : !popAt.isEmpty() ? "pop" : !hurtAt.isEmpty() ? "hurt" : !handBornAt.isEmpty() ? "hand" : null;
            if (kind != null && fxKinds.add(kind)) savePicture(fxShots + "_" + (fxShot++) + "_" + kind + ".png");
        }
        popup();
        flush();
        if (pictureAfterFrame != null && TARGET_SHOT != null) { flush(); savePicture(pictureAfterFrame); pictureAfterFrame = null; }   // automated checks
        autoplay(link, u, p);
    }

    /** Adds a card-shaped hover area: pointing at it opens the card large. */
    /**
     * The card to show large when a permanent is pointed at: the card itself, or, for a face-down
     * permanent this player may look at, the card it really is.
     */
    static String lookKey(View.PermanentGroup pg) {
        if (pg == null) return null;
        if (pg.cardKey() != null) return pg.cardKey();
        for (String key : pg.counters().keySet()) if (key.startsWith(View.PEEK)) return key.substring(View.PEEK.length());
        return null;
    }

    void hoverCard(float x, float y, float hw, float hh, String cardKey, Runnable click) {
        hits.add(new Hit(x, y, hw, hh, click, cardKey, null));
    }

    /** Prompts answered by one click. Blocking counts: its buttons answer at once and its pairs are sent by {@link #blockClick}. */
    /**
     * One colour per seat, the same in every player's window, so "the teal player" means one
     * thing. Chosen to sit between Magic's five card colours instead of on them (teal, violet,
     * copper, rose), so a quadrant is never mistaken for the colour of the cards lying in it.
     */
    static final Color[] SEAT_COLORS = {Color.valueOf("2fb5a8"), Color.valueOf("9a7be0"), Color.valueOf("d98f45"), Color.valueOf("d9659f")};

    static Color seatColor(int seat) { return SEAT_COLORS[Math.floorMod(seat, SEAT_COLORS.length)]; }

    /** The table background with this much of a colour mixed in. */
    private static Color wash(Color c, float amount) {
        return new Color(BG.r + (c.r - BG.r) * amount, BG.g + (c.g - BG.g) * amount, BG.b + (c.b - BG.b) * amount, 1);
    }

    /**
     * Which seat each log line is about: the player named first in the line. A line that names
     * nobody ("Forest enters tapped.") belongs with the line before it. -1 where unknown.
     */
    private static int[] logSeats(List<String> log, List<String> names) {
        int[] out = new int[log.size()];
        int last = -1;
        for (int i = 0; i < log.size(); i++) {
            String line = log.get(i);
            int best = -1, bestAt = Integer.MAX_VALUE, bestLen = 0;
            for (int seat = 0; seat < names.size(); seat++) {
                String name = names.get(seat);
                if (name == null || name.isEmpty()) continue;
                // A player called "You" also appears as "you", "Your" and "your".
                for (String n : name.equals("You") ? new String[]{"You", "Your", "you", "your"} : new String[]{name}) {
                    int at = line.indexOf(n);
                    while (at >= 0) {                               // whole words only
                        int end = at + n.length();
                        boolean whole = (at == 0 || !Character.isLetterOrDigit(line.charAt(at - 1))) && (end >= line.length() || !Character.isLetterOrDigit(line.charAt(end)));
                        if (whole) break;
                        at = line.indexOf(n, at + 1);
                    }
                    if (at >= 0 && (at < bestAt || (at == bestAt && n.length() > bestLen))) { best = seat; bestAt = at; bestLen = n.length(); }
                }
            }
            if (best >= 0) last = best;
            out[i] = last;
        }
        return out;
    }

    private static final java.util.regex.Pattern LOSES_LIFE = java.util.regex.Pattern.compile("\\blose(s)? \\d+ life\\b"),
            GAINS_LIFE = java.util.regex.Pattern.compile("\\bgain(s)? \\d+ life\\b"),
            REVEALS = java.util.regex.Pattern.compile("(?i)\\breveal(s|ed|ing)?\\b|searched their library for");

    /**
     * Red for a line in which a player loses life or is dealt damage, green for one in which a
     * player gains life, yellow for one in which cards are revealed, otherwise the ordinary log colour.
     */
    private static Color logColor(String line, List<String> names) {
        if (GAINS_LIFE.matcher(line).find()) return LIFE_UP;
        if (LOSES_LIFE.matcher(line).find()) return LIFE_DOWN;
        if (REVEALS.matcher(line).find()) return SELECT;
        int at = line.indexOf(" damage to ");
        if (at >= 0) {
            String target = line.substring(at + 11);
            if (target.startsWith("You") || target.startsWith("you")) return LIFE_DOWN;
            for (String n : names) if (n != null && !n.isEmpty() && target.startsWith(n)) return LIFE_DOWN;
        }
        return DIM;
    }

    static final Color LIFE_DOWN = Color.valueOf("ff7b72"), LIFE_UP = Color.valueOf("6fdc8c");

    /** "Game over. You win." for the winner, "Game over. Ann wins." for everyone else. */
    private static String gameOverText(TableUpdate u) {
        if (u.result() == null || u.result().isBlank()) return "Game over. It is a draw: nobody wins.";
        int me = u.game() == null ? -1 : u.game().viewerSeat();
        boolean mine = "You".equals(u.result()) || (me >= 0 && me < u.seatNames().size() && u.result().equals(u.seatNames().get(me)));
        return "Game over. " + (mine ? "You win." : u.result() + " wins.");
    }

    private boolean single(View.Prompt p) {
        return (p.min() == 1 && p.max() == 1) || p.kind() == View.PromptKind.DECLARE_BLOCKERS || p.kind() == View.PromptKind.DECLARE_ATTACKERS;
    }

    /**
     * Attacking when there are several players to attack: click your creature (it lights up),
     * then the name of the player, or their planeswalker. A creature that is already attacking
     * is taken back with one click.
     */
    private void attackClick(SeatLink link, View.Prompt p, PermanentGroup pg, List<Integer> candidates) {
        if (candidates.isEmpty()) return;
        if (pg.controllerSeat() != mySeat) {                       // an opponent's planeswalker: the thing to attack
            if (picked.isEmpty()) { hint = "Click one of your creatures first, then what it attacks."; hintAt = System.currentTimeMillis(); return; }
            link.respond(p.promptId(), List.of(picked.get(0), candidates.get(0)));
            picked.clear();
            return;
        }
        if (pg.attacking()) { link.respond(p.promptId(), List.of(candidates.get(0))); picked.clear(); return; }
        boolean same = !picked.isEmpty() && candidates.contains(picked.get(0));
        picked.clear();
        if (!same) picked.add(candidates.get(0));
    }

    /** A click on a player's name: the target of the attack being declared, or the answer to "choose a player". */
    private void playerClick(SeatLink link, View.Prompt p, int choice) {
        if (p.kind() == View.PromptKind.DECLARE_ATTACKERS) {
            if (picked.isEmpty()) { hint = "Click one of your creatures first, then the player it attacks."; hintAt = System.currentTimeMillis(); return; }
            link.respond(p.promptId(), List.of(picked.get(0), choice));
            picked.clear();
            return;
        }
        choose(link, p, List.of(choice));
    }

    private int mySeat;

    /**
     * Blocking by pointing: click your creature (it lights up), then the attacker. Clicking
     * another of your creatures first changes your mind; clicking the lit one again lets go.
     */
    private void blockClick(SeatLink link, View.Prompt p, PermanentGroup pg, List<Integer> candidates) {
        if (candidates.isEmpty()) return;
        if (pg.attacking()) {
            if (picked.isEmpty()) { hint = "Click one of your creatures first, then the attacker."; hintAt = System.currentTimeMillis(); return; }
            link.respond(p.promptId(), List.of(picked.get(0), candidates.get(0)));
            picked.clear();
            return;
        }
        boolean same = !picked.isEmpty() && candidates.contains(picked.get(0));
        picked.clear();
        if (!same) picked.add(candidates.get(0));
    }

    private boolean conceded;
    private long concedeAskedAt;
    private int logScroll;                        // lines scrolled up from the newest
    private long spotlightClosed = -1;            // the stack item whose pop-up the player closed, or -1
    private String logLast, logBeforeLast;        // the two newest lines when the log was last drawn

    /**
     * While the player is reading older lines, new ones must not move what is on screen. The
     * scroll position counts lines up from the newest, so it grows by however many lines have
     * arrived since the last frame. The old newest line is found again by its text (with the
     * line before it, since the same words can repeat); the log is cut at the top when it gets
     * long, so counting sizes would not do.
     */
    private int holdLogPlace(List<String> log, int scroll) {
        int added = 0;
        if (scroll > 0 && logLast != null) {
            for (int i = log.size() - 1; i >= 0; i--) {
                boolean same = log.get(i).equals(logLast)
                        && (logBeforeLast == null || i == 0 || log.get(i - 1).equals(logBeforeLast));
                if (same) { added = log.size() - 1 - i; break; }
            }
        }
        logLast = log.isEmpty() ? null : log.get(log.size() - 1);
        logBeforeLast = log.size() < 2 ? null : log.get(log.size() - 2);
        return scroll + added;
    }
    private float logTop, logBottom, logLeft;
    private String hint = "";
    private long hintAt;

    /**
     * Automated checks: once the game is under way, show a made-up question in place of the real
     * one, to try the window on prompts that are hard to reach by playing. The answer is not sent
     * to the game (its id is not a real one); it is written to the file named in MULLIGAN_TEST_ANSWER.
     */
    private TableUpdate testPrompt(TableUpdate u) {
        String kind = System.getenv("MULLIGAN_TEST_PROMPT");
        if (kind == null || u == null || u.game() == null || u.finished()) return u;
        String from = System.getenv("MULLIGAN_TEST_FROM_TURN");          // let the real game run until this turn of the viewer's
        if (from != null && (u.game().turn() < Integer.parseInt(from) || u.game().activeSeat() != u.game().viewerSeat() || !"MAIN1".equals(u.game().phase()))) return u;
        if (kind.equals("refused") && u.prompt() != null) {       // a block prompt that explains a refused block
            View.Prompt q = u.prompt();
            View.Prompt p = new View.Prompt(q.promptId(), q.seat(), View.PromptKind.DECLARE_BLOCKERS,
                    "Not allowed: Kappa Cannoneer can't be blocked right now: one of its own abilities has made it unblockable. || You are being attacked. To block, click one of your creatures, then the attacker it blocks. The same two again undoes it.",
                    List.of(new Choice("No blocks", null, null, null)), 1, 2, 0, 0, 0);
            return new TableUpdate(u.revision(), u.game(), p, u.log(), false, null, u.seatNames());
        }
        if (kind.equals("reveal")) {                                // two cards being revealed by an opponent
            int me = Math.max(0, u.game().viewerSeat());
            View.Prompt p = new View.Prompt(-76, me, View.PromptKind.SHOW, "AI 1 used Cultivate and searched their library for Forest and Grizzly Bears.",
                    List.of(new Choice("Played:", null, null, null), new Choice("Cultivate", 9600L, null, null), new Choice("Shown:", null, null, null),
                            new Choice("Forest", 9601L, null, null), new Choice("Grizzly Bears", 9602L, null, null)), 0, 0, 0, 0, 3000);
            return new TableUpdate(u.revision(), u.game(), p, u.log(), false, null, u.seatNames());
        }
        if (kind.equals("number")) {                                // a number to type, as an X spell asks
            int me = Math.max(0, u.game().viewerSeat());
            View.Prompt p = new View.Prompt(-77, me, View.PromptKind.CHOOSE_NUMBER, "Choose a value for X.", List.of(), 0, 1, 0, 7, 0);
            String typed = System.getenv("MULLIGAN_TEST_NUMBER_TEXT");
            if (typed != null && numberFor == -77 && !numberTestDone && numberSubmit != null) { numberTestDone = true; setField("number--77", typed); numberSubmit.run(); }
            return new TableUpdate(u.revision(), u.game(), p, u.log(), false, null, u.seatNames());
        }
        if (kind.equals("counters")) {                              // counters on permanents and players, and commander damage
            List<View.Player> players = new ArrayList<>(u.game().players());
            int me = Math.max(0, u.game().viewerSeat());
            for (int i = 0; i < players.size(); i++) {
                View.Player pl = players.get(i);
                List<PermanentGroup> groups = new ArrayList<>();
                int n = 0;
                for (PermanentGroup g : pl.battlefield()) {
                    Map<String, Integer> c = n % 3 == 0 ? Map.of("P1P1", 2, View.GRANTED + "Flying", 1, View.GRANTED + "Trample", 1) : n % 3 == 1 ? Map.of("M1M1", 1, View.GRANTED + "Deathtouch", 1) : Map.of("Oil", 1, "P1P1", 2, "Poison", 1, "Charge", 5);
                    boolean creature = g.power() != 0 || g.toughness() != 0;
                    int dp = n % 3 == 0 ? 3 : n % 3 == 1 ? -1 : 1;
                    groups.add(new PermanentGroup(g.groupId(), g.controllerSeat(), g.cardKey(), g.name(), g.token(), g.tapped(), g.summoningSick(), g.attacking(), g.blocking(),
                            creature ? g.power() + dp : g.power(), creature ? g.toughness() + dp : g.toughness(), g.damage(), c, g.count(), g.sampleIds(),
                            g.attackSeat(), g.attackTargetGroup(), g.blockedGroup(), g.attachedToGroup()));
                    n++;
                }
                Map<String, Long> counters = i == me ? Map.of("Poison", 8L, "Experience", 3L, "Energy", 5L) : Map.of("Poison", 2L);
                Map<String, Integer> damage = i == me ? Map.of("Azami, Lady of Scrolls", 16) : Map.of("Isamaru, Hound of Konda", 6);
                players.set(i, new View.Player(pl.seat(), pl.life(), pl.handSize(), pl.librarySize(), pl.manaPool(), counters, pl.hand(), pl.graveyard(), pl.exile(), pl.command(),
                        groups, pl.permanentCount(), pl.reserves(), pl.commanders(), pl.libraryTop(), pl.libraryTopPublic(), damage));
            }
            View.Game g = u.game();
            return new TableUpdate(u.revision(), new View.Game(g.viewerSeat(), g.turn(), g.activeSeat(), g.prioritySeat(), g.phase(), players, g.stack(), g.autoPass()), u.prompt(), u.log(), u.finished(), u.result(), u.seatNames());
        }
        if (kind.equals("selected")) {                              // one click at a time, as proliferate asks: every other permanent already picked
            List<Choice> choices = new ArrayList<>();
            int me = Math.max(0, u.game().viewerSeat());
            int n = 0;
            for (PermanentGroup pg : u.game().players().get(me).battlefield()) {
                boolean in = n++ % 2 == 0;
                choices.add(new Choice(in ? SELECTED + pg.name() : pg.name(), 9500L + choices.size(), pg.groupId(), null));
            }
            if (choices.isEmpty()) return u;
            choices.add(0, new Choice("Select these " + (n + 1) / 2, null, null, null));
            View.Prompt p = new View.Prompt(-78, me, View.PromptKind.CHOOSE_CARDS, "Proliferate. Choose any number of permanents and/or players.", choices, 1, 1, 0, 0, 0);
            return new TableUpdate(u.revision(), u.game(), p, u.log(), false, null, u.seatNames());
        }
        if (kind.equals("sacrifice")) {                             // choose among my own permanents, as Scapeshift asks
            List<Choice> choices = new ArrayList<>();
            int me = Math.max(0, u.game().viewerSeat());
            for (PermanentGroup pg : u.game().players().get(me).battlefield())
                for (int i = 0; i < pg.count(); i++) choices.add(new Choice(pg.name(), 9500L + choices.size(), pg.groupId(), null));
            if (choices.isEmpty()) return u;
            View.Prompt p = new View.Prompt(-79, me, View.PromptKind.CHOOSE_CARDS, "Scapeshift: sacrifice any number of lands.", choices, 0, choices.size(), 0, 0, 0);
            return new TableUpdate(u.revision(), u.game(), p, u.log(), false, null, u.seatNames());
        }
        if (kind.equals("pool")) {                                  // floating mana for the viewer and the next player
            List<View.Player> players = new ArrayList<>(u.game().players());
            int me = Math.max(0, u.game().viewerSeat());
            for (int i = 0; i < players.size(); i++) {
                View.Player pl = players.get(i);
                Map<String, Integer> pool = i == me ? Map.of("G", 2, "U", 1, "C", 3) : i == (me + 1) % players.size() ? Map.of("W", 1, "R", 12, "B", 1) : pl.manaPool();
                players.set(i, pl.withManaPool(pool));
            }
            View.Game g = u.game();
            return new TableUpdate(u.revision(), new View.Game(g.viewerSeat(), g.turn(), g.activeSeat(), g.prioritySeat(), g.phase(), players, g.stack(), g.autoPass()), u.prompt(), u.log(), u.finished(), u.result(), u.seatNames());
        }
        if (kind.equals("pick")) {
            List<Choice> choices = new ArrayList<>();
            String[] names = {"Forest", "Forest", "Forest", "Island", "Swamp", "Bojuka Bog", "Command Tower", "Simic Guildgate"};
            for (int i = 0; i < names.length; i++) choices.add(new Choice(names[i], 9000L + i, null, null));
            View.Prompt p = new View.Prompt(-78, Math.max(0, u.game().viewerSeat()), View.PromptKind.CHOOSE_CARDS,
                    "Scapeshift: choose lands to put onto the battlefield.", choices, 0, 4, 0, 0, 0);
            return new TableUpdate(u.revision(), u.game(), p, u.log(), false, null, u.seatNames());
        }
        if (kind.equals("order")) {
            List<Choice> choices = List.of(new Choice("Auto pick order", null, null, null),
                    new Choice("Whenever one or more cards leave your graveyard, <take no action> [Amount: 2]", null, null, null),
                    new Choice("Whenever one or more cards leave your graveyard, create a 2/2 black Zombie Druid creature token. [Amount: 2]", null, null, null));
            View.Prompt p = new View.Prompt(-77, Math.max(0, u.game().viewerSeat()), View.PromptKind.ORDER,
                    "Select order for simultaneous abilities (Resolve first). Click them in the order you want, first one first.", choices, 1, 3, 0, 0, 0);
            return new TableUpdate(u.revision(), u.game().withAutoPass(View.AutoPass.UNTIL_MY_NEXT_TURN), p, u.log(), false, null, u.seatNames());
        }
        return u;
    }

    private void choose(SeatLink link, View.Prompt p, List<Integer> candidates) {
        if (p.kind() == View.PromptKind.ORDER && candidates.size() == 1 && "Auto pick order".equals(p.choices().get(candidates.get(0)).label())) {
            link.respond(p.promptId(), List.of(candidates.get(0)));     // the player does not care about the order
            picked.clear();
            return;
        }
        if (candidates.isEmpty()) return;
        if (single(p)) { link.respond(p.promptId(), List.of(candidates.get(0))); return; }
        for (Integer c : candidates) {
            if (!picked.contains(c)) { if (picked.size() < p.max()) picked.add(c); return; }
        }
        picked.remove(candidates.get(candidates.size() - 1));       // all picked already: take one back
    }

    // ---- table ----------------------------------------------------------------------------------

    // ---- small animations -----------------------------------------------------------------------
    // Nothing moves across the table. A change is shown where it happens: a card that arrives
    // fades in (with a ring if it is really new), one that leaves fades out as an outline, a
    // creature that is hurt flashes red, a life total shows the amount lost or gained, and
    // combat arrows grow from the attacker. Every effect is a few hundred milliseconds, drawn
    // over the normal table, and at most a couple of dozen run at once.

    private float[] thickLineTo;
    private boolean blockStopped;
    boolean animations = true;
    private int fxShot, fxFrame;
    private final Set<String> fxKinds = new HashSet<>();
    private View.Game fxGame;
    private long fxRevision = Long.MIN_VALUE;
    private boolean fxActive;
    private final Map<Long, float[]> lastCentres = new HashMap<>();
    private final Map<Long, Long> bornAt = new HashMap<>(), popAt = new HashMap<>(), hurtAt = new HashMap<>(), handBornAt = new HashMap<>();
    private final Map<String, Long> arrowAt = new HashMap<>();
    private final Map<Integer, long[]> lifeFx = new HashMap<>();
    private record Ghost(float x, float y, float gw, float gh, String name, Color tint, long at) {}
    private final List<Ghost> ghosts = new ArrayList<>();
    private static final int FX_LIMIT = 24;

    // ---- stops: the steps in which the player wants the game to wait for them --------------------

    /** Saved choice per player position (0 = me, 1.. = opponents in turn order): step names joined by commas; null = the usual ones. */
    public final String[] stopsSaved = new String[4];
    /** Called when the player changes a stop, so the menus can save it. */
    public Runnable stopsChanged;
    private final Set<String> stops = new HashSet<>();     // "seat:STEP" for the game on screen
    private boolean stopsSent;

    private void sendStops(SeatLink link, View.Game g) {
        if (stopsSent || g == null || g.viewerSeat() < 0 || g.players().isEmpty()) return;
        stopsSent = true;
        stops.clear();
        int n = g.players().size();
        for (int seat = 0; seat < n; seat++) {
            int offset = Math.floorMod(seat - g.viewerSeat(), n);
            String saved = offset < stopsSaved.length ? stopsSaved[offset] : null;
            List<String> steps = saved != null ? Arrays.asList(saved.split(","))
                    : offset == 0 ? dev.mulligan.protocol.Stops.MY_TURN_DEFAULT : dev.mulligan.protocol.Stops.THEIR_TURN_DEFAULT;
            for (String step : steps) if (dev.mulligan.protocol.Stops.STEPS.contains(step)) stops.add(dev.mulligan.protocol.Stops.key(seat, step));
        }
        link.setStops(new ArrayList<>(stops));
    }

    private void toggleStop(SeatLink link, View.Game g, List<String> seatNames, int seat, String step, String stepLabel) {
        String key = dev.mulligan.protocol.Stops.key(seat, step);
        boolean on = !stops.remove(key);
        if (on) stops.add(key);
        link.setStops(new ArrayList<>(stops));
        int n = g.players().size(), offset = Math.floorMod(seat - g.viewerSeat(), n);
        if (offset < stopsSaved.length) {
            StringBuilder b = new StringBuilder();
            for (String st : dev.mulligan.protocol.Stops.STEPS) if (stops.contains(dev.mulligan.protocol.Stops.key(seat, st))) b.append(b.length() == 0 ? "" : ",").append(st);
            stopsSaved[offset] = b.toString();
            if (stopsChanged != null) stopsChanged.run();
        }
        String whose = seat == g.viewerSeat() ? "your" : name(seatNames, seat) + "'s";
        hint = (on ? "The game will stop for you in " : "The game will no longer stop for you in ") + whose + " " + stepLabel.toLowerCase() + " step.";
        hintAt = System.currentTimeMillis();
    }

    private void resetEffects() {
        stopsSent = false;
        conceded = false; concedeAskedAt = 0; logScroll = 0;
        handOrder.clear(); pressed = null; dragging = false;
        fxGame = null; fxRevision = Long.MIN_VALUE;
        bornAt.clear(); popAt.clear(); hurtAt.clear(); handBornAt.clear(); arrowAt.clear(); lifeFx.clear(); ghosts.clear(); lastCentres.clear();
    }

    /** Compares the new state of the table with the last one drawn and starts the matching effects. */
    private void trackChanges(SeatLink link, TableUpdate u) {
        if (u.revision() == fxRevision) return;
        View.Game prev = fxGame, g = u.game();
        fxGame = g;
        fxRevision = u.revision();
        if (prev == null || !animations || prev.players().size() != g.players().size()) return;
        long now = System.currentTimeMillis();
        for (Map<Long, Long> m : List.of(bornAt, popAt, hurtAt, handBornAt)) m.values().removeIf(at -> now - at > 1500);   // tiles that were never drawn
        int started = bornAt.size() + popAt.size();
        for (int i = 0; i < g.players().size(); i++) {
            View.Player a = prev.players().get(i), b = g.players().get(i);
            Map<String, Long> before = new HashMap<>(), after = new HashMap<>();
            Map<Long, PermanentGroup> old = new HashMap<>();
            for (PermanentGroup pg : a.battlefield()) { before.merge(pg.name(), pg.count(), Long::sum); old.put(pg.groupId(), pg); }
            for (PermanentGroup pg : b.battlefield()) after.merge(pg.name(), pg.count(), Long::sum);
            for (PermanentGroup pg : b.battlefield()) {
                PermanentGroup was = old.remove(pg.groupId());
                boolean more = after.get(pg.name()) > before.getOrDefault(pg.name(), 0L);
                if (was == null) { if (started++ < FX_LIMIT) (more ? popAt : bornAt).put(pg.groupId(), now); }
                else {
                    if (pg.count() > was.count() && started++ < FX_LIMIT) popAt.put(pg.groupId(), now);
                    if (pg.damage() > was.damage()) hurtAt.put(pg.groupId(), now);
                }
            }
            for (PermanentGroup gone : old.values()) {
                float[] c = lastCentres.get(gone.groupId());
                if (c == null || ghosts.size() >= FX_LIMIT || after.getOrDefault(gone.name(), 0L) >= before.get(gone.name())) continue;
                boolean side = gone.tapped();
                ghosts.add(new Ghost(c[0], c[1], side ? c[3] : c[2], side ? c[2] : c[3], gone.name(), tint(link.card(gone.cardKey())), now));
            }
            if (a.life() != b.life()) lifeFx.put(b.seat(), new long[]{b.life() - a.life(), now});
        }
        int me = Math.max(0, g.viewerSeat());
        Set<Long> held = new HashSet<>();
        for (View.Card c : prev.players().get(me).hand()) held.add(c.id());
        for (View.Card c : g.players().get(me).hand()) if (!held.contains(c.id())) handBornAt.put(c.id(), now);
    }

    /** How far through its effect this object is, from 0 to 1, or -1 if it has none running. */
    private <K> float fx(Map<K, Long> running, K key, int millis) {
        Long at = running.get(key);
        if (at == null) return -1;
        float t = (System.currentTimeMillis() - at) / (float) millis;
        if (t >= 1) { running.remove(key); return -1; }
        fxActive = true;
        return Math.max(0, t);
    }

    private static Color alpha(Color c, float a) { return new Color(c.r, c.g, c.b, Math.max(0, Math.min(1, a))); }

    /** Effects on one tile, drawn over it. */
    private void tileEffects(long id, float tx, float ty, float cw, float ch) {
        float t;
        if ((t = fx(popAt, id, 420)) >= 0) {
            rrOver(tx, ty, cw, ch, 5 * s, alpha(BG, 0.8f * (1 - t) * (1 - t)));
            float e = (2 + 9 * t) * s;
            border(tx - e, ty - e, cw + 2 * e, ch + 2 * e, 2 * s, alpha(SELECT, 1 - t));
        } else if ((t = fx(bornAt, id, 240)) >= 0) {
            rrOver(tx, ty, cw, ch, 5 * s, alpha(BG, 0.7f * (1 - t)));
        }
        if ((t = fx(hurtAt, id, 480)) >= 0) rrOver(tx, ty, cw, ch, 5 * s, alpha(ATTACK, 0.6f * (1 - t)));
    }

    /** Outlines of permanents that have just left, fading where they stood. */
    private void drawGhosts() {
        long now = System.currentTimeMillis();
        for (java.util.Iterator<Ghost> it = ghosts.iterator(); it.hasNext(); ) {
            Ghost gh = it.next();
            float t = (now - gh.at()) / 520f;
            if (t >= 1) { it.remove(); continue; }
            fxActive = true;
            float a = 1 - t, shrink = 4 * s * t;
            float x = gh.x() - gh.gw() / 2f + shrink, y = gh.y() - gh.gh() / 2f + shrink, gw = gh.gw() - 2 * shrink, ghh = gh.gh() - 2 * shrink;
            rrOver(x, y, gw, ghh, 5 * s, alpha(gh.tint(), 0.45f * a));
            border(x, y, gw, ghh, 2 * s, alpha(ATTACK, a));
            line(small, gh.name(), x + 3 * s, y + ghh / 2f - small.getLineHeight() / 2f, gw - 6 * s, alpha(LIGHT, a), Align.center);
        }
    }

    private void drawTable(SeatLink link, TableUpdate u, View.Prompt p, float tableW) {
        View.Game g = u.game();
        mySeat = Math.max(0, g.viewerSeat());
        sendStops(link, g);
        trackChanges(link, u);
        findAttachments(g);
        List<String> seatNames = u.seatNames();
        float pad = 6 * s;
        float handH = (cardImages.enabled() ? 128 : 96) * s;
        float stripH = panelOpen ? 0 : 40 * s;
        float phaseH = 50 * s;
        float boardH = h - handH - stripH - 3 * pad;

        // Seats in turn order starting with the viewer.
        groupCentres.clear();
        seatAnchors.clear();
        inCombat.clear();
        int n = g.players().size();
        int me = Math.max(0, g.viewerSeat());
        List<View.Player> order = new ArrayList<>();
        for (int i = 0; i < n; i++) order.add(g.players().get((me + i) % n));

        // Two players: top and bottom halves. More: quadrants, you bottom left, then clockwise.
        // The turn and phase bar runs across the middle, between the halves.
        int cols = n <= 2 ? 1 : (n + 1) / 2;
        float zw = tableW / cols, zh = (boardH - phaseH) / 2f;
        for (int i = 0; i < n; i++) {
            int col, rowIdx;
            if (n <= 2) { col = 0; rowIdx = i == 0 ? 1 : 0; }
            else if (i == 0) { col = 0; rowIdx = 1; }
            else if (i <= cols) { col = i - 1; rowIdx = 0; }
            else { col = cols - (i - cols); rowIdx = 1; }
            View.Player pl = order.get(i);
            String who = name(seatNames, pl.seat()) + (i == 0 ? " (you)" : "");
            zone(link, p, g, pl, who, col * zw, rowIdx * (zh + phaseH) + pad / 2, zw, zh, rowIdx == 0);
        }
        for (int c = 1; c < cols; c++) { fill(c * zw, pad, 1, zh - pad, LINE); fill(c * zw, zh + phaseH + pad, 1, zh - pad, LINE); }
        drawGhosts();
        if (thickLineTo != null && p != null && (p.kind() == View.PromptKind.DECLARE_BLOCKERS || p.kind() == View.PromptKind.DECLARE_ATTACKERS) && mouseY < boardH) {
            Color lc = p.kind() == View.PromptKind.DECLARE_BLOCKERS ? BLOCK : ATTACK;
            arrow(thickLineTo[0], thickLineTo[1], mouseX, mouseY, new Color(lc.r, lc.g, lc.b, 0.8f), 3 * s);
            Gdx.graphics.requestRendering();
        }
        thickLineTo = null;
        phaseBar(u, seatNames, 0, zh + pad / 2, tableW, phaseH);
        flush();
        combatArrows();
        lastCentres.clear();
        lastCentres.putAll(groupCentres);

        spotlight(link, g, seatNames, tableW, zh + pad / 2 + phaseH / 2f);
        revealed(p, g, tableW, zh + pad / 2 + phaseH / 2f);
        if (p != null && p.kind() == View.PromptKind.CHOOSE_NUMBER && p.choices().isEmpty()) panelOpen = true;   // typing needs the panel
        if (!panelOpen) strip(link, u, p, pad, boardH + pad, tableW - 2 * pad, stripH - 4 * s);
        hand(link, p, order.get(0), pad, h - pad - handH, tableW - 2 * pad, handH);
    }

    /** Engine name, label, and a shorter label for when the bar is narrow. */
    private static final String[][] PHASES = {
            {"UNTAP", "Untap", "Untap"}, {"UPKEEP", "Upkeep", "Upkp"}, {"DRAW", "Draw", "Draw"}, {"MAIN1", "Main 1", "Main 1"},
            {"COMBAT_BEGIN", "Combat", "Cmbt"}, {"COMBAT_DECLARE_ATTACKERS", "Attackers", "Attack"},
            {"COMBAT_DECLARE_BLOCKERS", "Blockers", "Block"}, {"COMBAT_DAMAGE", "Damage", "Dmg"}, {"COMBAT_END", "End combat", "End C"},
            {"MAIN2", "Main 2", "Main 2"}, {"END_OF_TURN", "End", "End"}, {"CLEANUP", "Cleanup", "Clean"}};

    private static String phaseKey(String phase) {
        return "COMBAT_FIRST_STRIKE_DAMAGE".equals(phase) ? "COMBAT_DAMAGE" : phase;
    }

    private static String phaseLabel(String phase) {
        for (String[] ph : PHASES) if (ph[0].equals(phaseKey(phase))) return ph[1];
        return phase == null || phase.isEmpty() ? "Starting" : phase;
    }

    /**
     * Whose turn it is, every step of the turn with the current one lit, and the last thing
     * that happened. Sits across the middle of the table so it is always in view.
     */
    private void phaseBar(TableUpdate u, List<String> seatNames, float x, float y, float bw, float bh) {
        View.Game g = u.game();
        boolean mine = g.activeSeat() == g.viewerSeat();
        rr(x + 6 * s, y, bw - 12 * s, bh, 8 * s, PANEL);
        x += 6 * s; bw -= 12 * s;
        float rowH = bh / 2f;
        String turn = "Turn " + g.turn() + "  \u00b7  " + (mine ? "YOUR TURN" : g.activeSeat() < 0 ? "Getting ready" : name(seatNames, g.activeSeat()) + "'s turn");
        float turnW = Math.min(bw * 0.34f, new GlyphLayout(bold, turn).width + 30 * s);
        rr(x + 3 * s, y + 3 * s, turnW - 3 * s, rowH - 4 * s, 6 * s, mine ? SELECT : BUTTON);
        line(bold, turn, x + 12 * s, y + (rowH - bold.getCapHeight()) / 2f - 2 * s, turnW - 18 * s, mine ? INK : LIGHT, Align.left);

        String current = phaseKey(g.phase());
        float cx = x + turnW + 6 * s, room = bw - turnW - 12 * s;
        float cw = room / PHASES.length;
        boolean reached = false;
        for (int i = PHASES.length - 1; i >= 0; i--) if (PHASES[i][0].equals(current)) reached = true;
        boolean before = reached;
        for (int i = 0; i < PHASES.length; i++) {
            boolean now = PHASES[i][0].equals(current);
            if (now) before = false;
            float px = cx + i * cw;
            if (now) rr(px, y + 3 * s, cw - 3 * s, rowH - 4 * s, 6 * s, mine ? SELECT : LIGHT);
            else rr(px + 4 * s, y + rowH - 5 * s, cw - 11 * s, 2 * s, 1 * s, before ? DIM : LINE);   // steps already passed are marked
            BitmapFont pf = now ? smallBold : small;
            String label = new GlyphLayout(smallBold, PHASES[i][1]).width <= cw - 9 * s ? PHASES[i][1] : PHASES[i][2];
            line(pf, label, px, y + (rowH - small.getCapHeight()) / 2f - 3 * s, cw - 3 * s, now ? INK : before ? LIGHT : DIM, Align.center);
        }
        // Stop signs: under each step, one per player in that player's colour (yours first). Lit = the
        // game waits for you in that player's step even when nothing is happening. Click to switch.
        SeatLink link = this.link;
        int n = Math.min(4, g.players().size());
        if (link != null && g.viewerSeat() >= 0 && !u.finished()) {
            float m = Math.max(6 * s, Math.min(12 * s, (cw - 6 * s) / n - 3 * s)), gap = 3 * s;
            float my = y + rowH + (rowH - m) / 2f - 1 * s;
            for (int i = 0; i < PHASES.length; i++) {
                final String step = PHASES[i][0], stepLabel = PHASES[i][1];
                if (!dev.mulligan.protocol.Stops.STEPS.contains(step)) continue;
                float total = n * m + (n - 1) * gap, sx = cx + i * cw + (cw - 3 * s - total) / 2f;
                for (int k = 0; k < n; k++) {
                    final int seat = Math.floorMod(g.viewerSeat() + k, g.players().size());
                    boolean on = stops.contains(dev.mulligan.protocol.Stops.key(seat, step));
                    float mx = sx + k * (m + gap);
                    Color c = seatColor(seat);
                    if (on) rr(mx, my, m, m, 3 * s, c);
                    else { rr(mx, my, m, m, 3 * s, alpha(c, 0.45f)); rr(mx + 1.5f * s, my + 1.5f * s, m - 3 * s, m - 3 * s, 2 * s, PANEL); }
                    hits.add(new Hit(mx - gap / 2f, y + rowH, m + gap, rowH, () -> toggleStop(link, g, seatNames, seat, step, stepLabel), null, null));
                }
            }
            line(small, "Stops", x + turnW - 44 * s, y + rowH + (rowH - small.getCapHeight()) / 2f - 3 * s, 44 * s, DIM, Align.right);
        }
        String last = u.log().isEmpty() ? "" : u.log().get(u.log().size() - 1);
        line(small, last, x + 12 * s, y + rowH + (rowH - small.getCapHeight()) / 2f - 3 * s, turnW - 64 * s, LIGHT, Align.left);
    }

    /**
     * Whatever is on top of the stack, shown as a card at the edge of the board until it
     * resolves. The host holds instants and sorceries there for a moment, so nothing happens
     * without being seen first.
     */
    /** How long something that targets stays on screen at least, with its arrows, even if it has already resolved. */
    private static final long TARGET_SHOW_MILLIS = 3000;
    private static final String TARGET_SHOT = System.getenv("MULLIGAN_SHOT_TARGET");
    private boolean targetShotTaken;
    private View.StackItem lastTop;                                  // the newest thing seen on top of the stack
    private long lastTopAt;                                          // when it was first seen
    private final Map<Long, float[]> lastTargetSpots = new HashMap<>();   // where its targets were, for when they are gone

    private void spotlight(SeatLink link, View.Game g, List<String> seatNames, float tableW, float midY) {
        long now = System.currentTimeMillis();
        View.StackItem top = g.stack().isEmpty() ? null : g.stack().get(0);
        if (top != null) {
            if (lastTop == null || lastTop.id() != top.id()) { lastTopAt = now; lastTargetSpots.clear(); }
            lastTop = top;
        } else {
            // Nothing on the stack any more. Something that targeted stays up until its three seconds are over.
            if (lastTop == null || lastTop.targets().isEmpty() || now - lastTopAt >= TARGET_SHOW_MILLIS) { lastTop = null; return; }
            top = lastTop;
            fxActive = true;
        }
        if (!top.targets().isEmpty() && now - lastTopAt < TARGET_SHOW_MILLIS) fxActive = true;
        final boolean lingering = g.stack().isEmpty();
        final int below = Math.max(0, g.stack().size() - 1);
        View.CardInfo ci = link.card(top.cardKey());
        float cw = 178 * s, ch = 232 * s, m = 16 * s;
        float x = tableW - cw - m, y = midY - ch / 2f;
        // Closed by the player because it was in the way: a small tab stays at the edge to bring it
        // back. It is closed for this one thing only; the next thing on the stack opens as usual.
        // (Something that targets is always shown for its three seconds, closed or not.)
        if (spotlightClosed == top.id() && !lingering && (top.targets().isEmpty() || now - lastTopAt >= TARGET_SHOW_MILLIS)) {
            String label = "Show " + (ci == null ? "the stack" : ci.name());
            float bw = Math.min(300 * s, new GlyphLayout(bold, label).width + 28 * s), bh = 24 * s;
            button(tableW - bw - m, midY + 36 * s, bw, bh, label, false, () -> spotlightClosed = -1);      // just under the turn bar
            flush();
            return;
        }
        final long topId = top.id();
        final float closeSize = 22 * s;
        String who = top.controllerSeat() == g.viewerSeat() ? "You" : top.controllerSeat() >= 0 ? name(seatNames, top.controllerSeat()) : "";
        boolean spell = ci != null && (ci.typeLine().contains("Instant") || ci.typeLine().contains("Sorcery"));
        String head = who.isEmpty() ? "On the stack" : who.equals("You") ? "You cast" : "Cast by " + who;
        com.badlogic.gdx.graphics.Texture pic = cardImages.get(top.cardKey(), CardImages.Size.NORMAL);
        if (pic == null && cardImages.enabled()) pic = cardImages.get(top.cardKey(), CardImages.Size.SMALL);
        if (pic != null) {
            cw = 164 * s; ch = cw / CardImages.ASPECT; x = tableW - cw - m; y = midY - ch / 2f - 20 * s;
            float textH = 54 * s;
            rr(x - 8 * s, y - 34 * s, cw + 16 * s, ch + 46 * s + textH + (below > 0 ? 18 * s : 0), 12 * s, SHADE);
            line(smallBold, head, x - 4 * s, y - 24 * s, cw + 8 * s, spell ? SELECT : LIGHT, Align.center);
            ringed(x, y, cw, ch, 8 * s, INK, spell ? SELECT : INK, 2.5f * s);
            image(pic, x, y, cw, ch, 1f);
            wrap(small, top.text(), x, y + ch + 8 * s, cw, textH - 6 * s, LIGHT);
            if (below > 0) line(small, "+" + below + " more below it on the stack", x, y + ch + textH + 8 * s, cw, LIGHT, Align.center);
            hits.add(new Hit(x, y, cw, ch, null, top.cardKey(), null));
            flush();
            targetArrows(top, x, y, cw, ch);
            if (!lingering) button(x + cw + 6 * s - closeSize, y - 31 * s, closeSize, closeSize, "\u00d7", false, () -> spotlightClosed = topId);
            flush();
            return;
        }
        rr(x - 8 * s, y - 34 * s, cw + 16 * s, ch + 46 * s + (below > 0 ? 18 * s : 0), 12 * s, SHADE);
        line(smallBold, head, x - 4 * s, y - 24 * s, cw + 8 * s, spell ? SELECT : LIGHT, Align.center);
        ringed(x, y, cw, ch, 9 * s, tint(ci), spell ? SELECT : INK, 2.5f * s);
        float ix = x + 9 * s, iw = cw - 18 * s, ty = y + 8 * s;
        if (ci != null) {
            float costW = ci.manaCost().isEmpty() ? 0 : ci.manaCost().length() * 10 * s + 8 * s;
            line(bold, ci.name(), ix, ty, iw - costW, INK, Align.left);
            if (costW > 0) line(bold, ci.manaCost(), ix, ty, iw, INK, Align.right);
            ty += bold.getLineHeight() + 2 * s;
            ty += line(small, shortType(ci.typeLine()), ix, ty, iw, INK, Align.left) + 3 * s;
            fill(ix, ty, iw, 1, INK);
            ty += 5 * s;
        }
        // The stack text says what it is doing right now, including targets.
        wrap(small, top.text(), ix, ty, iw, y + ch - ty - 8 * s, INK);
        if (below > 0) line(small, "+" + below + " more below it on the stack", x, y + ch + 8 * s, cw, LIGHT, Align.center);
        hits.add(new Hit(x, y, cw, ch, null, top.cardKey(), null));
        flush();
        targetArrows(top, x, y, cw, ch);
        if (!lingering) button(x + cw + 6 * s - closeSize, y - 31 * s, closeSize, closeSize, "\u00d7", false, () -> spotlightClosed = topId);
        flush();
    }

    private long numberFor = -1;            // the number question the box below belongs to
    private String numberError;             // what was wrong with what was typed, or null
    private Runnable numberSubmit;          // what Enter does while that box has the keyboard
    private boolean numberTestDone;         // automated checks only

    /**
     * A number to type: the value of X, an amount to pay. Only digits are accepted; anything
     * else, or a number outside what is allowed, gets a line in red and the box stays open.
     */
    private float numberEntry(SeatLink link, View.Prompt p, float x, float y, float cw) {
        final String id = "number-" + p.promptId();
        if (numberFor != p.promptId()) { numberFor = p.promptId(); numberError = null; setField(id, ""); focus = id; }
        String say = p.text();
        int cut = say.startsWith("Not allowed: ") ? say.indexOf(" || ") : -1;
        if (cut > 0) {
            y += wrap(bold, say.substring(0, cut), x, y, cw, 170 * s, LIFE_DOWN) + 8 * s;
            say = say.substring(cut + 4);
        }
        y += wrap(normal, say, x, y, cw, 150 * s, LIGHT) + 8 * s;
        final long lo = p.numberMin(), hi = p.numberMax();
        final String range = hi >= Integer.MAX_VALUE ? "A whole number, " + lo + " or more." : "A whole number from " + lo + " to " + hi + ".";
        y += line(small, range, x, y, cw, DIM, Align.left) + 8 * s;
        textField(id, x, y, cw, 38 * s, "Type a number");
        y += 46 * s;
        Runnable submit = () -> {
            String typed = field(id).strip();
            if (typed.isEmpty()) { numberError = "Type a number first."; return; }
            if (!typed.matches("[0-9]+")) { numberError = "\"" + typed + "\" is not a whole number. Use digits only, like 3."; return; }
            long value;
            try { value = Long.parseLong(typed); } catch (NumberFormatException e) { value = Long.MAX_VALUE; }
            if (value < lo || value > hi) { numberError = typed + " is not allowed here. " + range; return; }
            numberError = null;
            focus = null;
            link.respond(p.promptId(), List.of((int) value));
        };
        numberSubmit = submit;
        if (numberError != null) y += wrap(bold, numberError, x, y, cw, 90 * s, LIFE_DOWN) + 8 * s;
        button(x, y, cw, 36 * s, "OK", false, submit, true);
        y += 44 * s;
        button(x, y, cw, 30 * s, "Cancel", false, () -> { focus = null; numberError = null; link.respond(p.promptId(), List.of()); });
        return y + 38 * s;
    }

    /** The card a choice stands for, if it is one this player can look up; else null. */
    private String cardOf(Choice c) {
        if (c == null || c.objectId() == null || c.label() == null) return null;
        String name = c.label();
        for (String lead : new String[]{SELECTED, "Tap for mana: ", "Take back mana: "}) if (name.startsWith(lead)) name = name.substring(lead.length());
        return cardResolver.apply(name) == null ? null : name;
    }

    /** In front of a choice the host says is already picked (see the host's TableWords.SELECTED). */
    static final String SELECTED = "Selected: ";

    /** True if this choice is picked: here, in a pick-several question, or on the host, where picking goes one click at a time. */
    private boolean isPicked(View.Prompt p, int choice) {
        if (picked.contains(choice)) return true;
        if (p == null || choice < 0 || choice >= p.choices().size()) return false;
        String label = p.choices().get(choice).label();
        return label != null && label.startsWith(SELECTED);
    }

    /**
     * Cards that are being revealed, shown large at the edge of the table the way a spell is:
     * up to three side by side, to the left of whatever is on the stack. They stay while the
     * list is up; when the player is passing ahead the host takes the list away after a few seconds.
     */
    private void revealed(View.Prompt p, View.Game g, float tableW, float midY) {
        if (p == null || p.kind() != View.PromptKind.SHOW) return;
        List<String> cards = new ArrayList<>();
        int played = -1;                                              // the card that did the revealing, when the list names it
        boolean nextIsPlayed = false;
        for (Choice c : p.choices()) {
            if (c.objectId() == null) { nextIsPlayed = "Played:".equals(c.label()); continue; }
            if (c.label() != null && cardResolver.apply(c.label()) != null) {
                if (nextIsPlayed && played < 0) played = cards.size();
                cards.add(c.label());
            }
            nextIsPlayed = false;
        }
        if (cards.isEmpty()) return;
        if (p.timeoutMillis() > 0) fxActive = true;                 // it will go away by itself: keep drawing until it does
        int n = Math.min(3, cards.size());
        float cw = 150 * s, ch = cw / CardImages.ASPECT, gap = 10 * s, m = 16 * s;
        float right = tableW - m - (g.stack().isEmpty() && lastTop == null ? 0 : 200 * s);      // leave the spell on the stack where it is
        float x0 = right - n * cw - (n - 1) * gap, y = midY - ch / 2f - 10 * s;
        if (x0 < m) return;
        rr(x0 - 8 * s, y - 30 * s, n * cw + (n - 1) * gap + 16 * s, ch + 40 * s + (cards.size() > n ? 16 * s : 0), 12 * s, SHADE);
        if (played < 0) line(smallBold, cards.size() == 1 ? "Revealed" : "Revealed: " + cards.size() + " cards", x0 - 4 * s, y - 22 * s, n * cw + (n - 1) * gap + 8 * s, SELECT, Align.center);
        for (int i = 0; i < n; i++) {
            String key = cards.get(i);
            View.CardInfo ci = cardResolver.apply(key);
            float x = x0 + i * (cw + gap);
            if (played >= 0) line(smallBold, i == played ? "Played" : "Revealed", x, y - 22 * s, cw, i == played ? LIGHT : SELECT, Align.center);
            com.badlogic.gdx.graphics.Texture pic = cardImages.get(key, CardImages.Size.NORMAL);
            if (pic == null && cardImages.enabled()) pic = cardImages.get(key, CardImages.Size.SMALL);
            if (pic != null) {
                ringed(x, y, cw, ch, 8 * s, INK, SELECT, 2.5f * s);
                image(pic, x, y, cw, ch, 1f);
            } else {
                ringed(x, y, cw, ch, 8 * s, tint(ci), SELECT, 2.5f * s);
                float ix = x + 8 * s, iw = cw - 16 * s, ty = y + 8 * s;
                ty += wrap(bold, ci.name(), ix, ty, iw, bold.getLineHeight() * 2.2f, INK) + 2 * s;
                ty += line(small, shortType(ci.typeLine()), ix, ty, iw, INK, Align.left) + 3 * s;
                fill(ix, ty, iw, 1, INK);
                wrap(small, ci.text() == null ? "" : ci.text(), ix, ty + 5 * s, iw, y + ch - ty - 12 * s, INK);
            }
            hits.add(new Hit(x, y, cw, ch, null, key, null));
        }
        if (cards.size() > n) line(small, "and " + (cards.size() - n) + " more in the list", x0, y + ch + 6 * s, n * cw + (n - 1) * gap, LIGHT, Align.center);
        flush();
    }

    /** An arrow from the card being shown to each thing it targets: a permanent, or a player. */
    private void targetArrows(View.StackItem item, float x, float y, float cw, float ch) {
        if (item.targets().isEmpty()) return;
        Color c = new Color(SELECT.r, SELECT.g, SELECT.b, 0.95f);
        for (long t : item.targets()) {
            float[] to = t < 0 ? seatAnchors.get((int) (-t - 1)) : groupCentres.get(t);
            if (to != null) lastTargetSpots.put(t, new float[]{to[0], to[1]});
            else to = lastTargetSpots.get(t);                     // it has left the table (destroyed, say): point at where it was
            if (to == null) continue;
            arrow(x, y + ch / 2f, to[0], to[1], c, 4 * s);
            if (TARGET_SHOT != null && !targetShotTaken && (t > 0 || System.getenv("MULLIGAN_SHOT_TARGET_ANY") != null)) { targetShotTaken = true; pictureAfterFrame = TARGET_SHOT; }   // automated checks
        }
    }

    /**
     * Combat made visible: a red arrow from each attacking stack to the player or permanent
     * it attacks, and a blue one from each blocker to what it blocks.
     */
    private void combatArrows() {
        Color red = new Color(ATTACK.r, ATTACK.g, ATTACK.b, 0.9f), blue = new Color(BLOCK.r, BLOCK.g, BLOCK.b, 0.9f);
        Set<String> live = new HashSet<>();
        long now = System.currentTimeMillis();
        for (PermanentGroup pg : inCombat) {
            float[] from = groupCentres.get(pg.groupId());
            if (from == null) continue;
            if (pg.attacking()) {
                float[] to = pg.attackTargetGroup() != 0 ? groupCentres.get(pg.attackTargetGroup()) : seatAnchors.get(pg.attackSeat());
                if (to != null) growArrow("a" + pg.groupId() + ">" + pg.attackTargetGroup() + "/" + pg.attackSeat(), live, now, from, to, red, 4 * s);
            }
            if (pg.blocking() && pg.blockedGroup() != 0) {
                float[] to = groupCentres.get(pg.blockedGroup());
                if (to != null) growArrow("b" + pg.groupId() + ">" + pg.blockedGroup(), live, now, from, to, blue, 3 * s);
            }
        }
        arrowAt.keySet().retainAll(live);
        flush();
    }

    /** An arrow that takes a moment to reach its target the first time it is shown. */
    private void growArrow(String key, Set<String> live, long now, float[] from, float[] to, Color c, float width) {
        live.add(key);
        float t = animations ? Math.min(1, (now - arrowAt.computeIfAbsent(key, k -> now)) / 260f) : 1;
        if (t < 1) fxActive = true;
        float e = 1 - (1 - t) * (1 - t);                                   // quick start, soft landing
        if (e > 0.05f) arrow(from[0], from[1], from[0] + (to[0] - from[0]) * e, from[1] + (to[1] - from[1]) * e, c, width);
    }

    private static String ordinal(int n) {
        return n == 1 ? "1st" : n == 2 ? "2nd" : n == 3 ? "3rd" : n + "th";
    }

    /** What to say while nothing is being asked of this player. */
    private String waitingText(TableUpdate u) {
        if (conceded) return "You conceded. You can keep watching, or go back to the menu.";
        if (System.currentTimeMillis() - hintAt < 2500) return hint;
        View.Game g = u.game();
        if (g != null && g.autoPass() == View.AutoPass.UNTIL_END_OF_TURN) return "Passing for the rest of this turn.";
        if (g != null && g.autoPass() == View.AutoPass.UNTIL_MY_NEXT_TURN) return "Passing until your next turn. You will still be asked about blocks.";
        if (g != null && g.activeSeat() >= 0 && g.activeSeat() != g.viewerSeat()) return "Waiting for " + name(u.seatNames(), g.activeSeat()) + ".";
        return "Waiting\u2026";
    }

    private static boolean passingAhead(TableUpdate u) {
        return u.game() != null && u.game().autoPass() != null && u.game().autoPass() != View.AutoPass.OFF;
    }

    private static String name(List<String> seatNames, int seat) {
        return seat >= 0 && seat < seatNames.size() ? seatNames.get(seat) : "Seat " + (seat + 1);
    }

    /**
     * One player's part of the board. The info bar sits on the outer edge, lands next to it,
     * and everything else toward the middle of the table.
     */
    private void zone(SeatLink link, View.Prompt p, View.Game g, View.Player pl, String who,
                      float x, float y, float zw, float zh, boolean top) {
        float pad = 6 * s, info = 26 * s;
        float cx = x + pad, cw = zw - 2 * pad;
        float inner = zh - info - 3 * pad;
        // Three rows, from the player's edge inward: lands, then artifacts and enchantments, then creatures.
        // The middle row only takes room when there is something to put in it.
        List<PermanentGroup> landRow = split(link, pl, 0), midRow = split(link, pl, 1), mainRow = split(link, pl, 2);
        boolean mid = false;
        for (PermanentGroup pg : midRow) if (!tucked.contains(pg.groupId())) mid = true;
        float landH = inner * (mid ? 0.27f : 0.34f), midH = mid ? inner * 0.27f : 0;
        float otherH = inner - landH - midH - (mid ? pad : 0);
        float infoY = top ? y : y + zh - info - pad;
        float landY, midY, otherY;
        if (top) { landY = y + info + pad; midY = landY + landH + pad; otherY = mid ? midY + midH + pad : midY; }
        else { otherY = y + pad; midY = otherY + otherH + pad; landY = mid ? midY + midH + pad : midY; }

        boolean active = g.activeSeat() == pl.seat();
        // The whole quadrant carries the player's colour; the player whose turn it is gets a stronger wash.
        rr(x + 3 * s, y, zw - 6 * s, zh, 8 * s, wash(seatColor(pl.seat()), active ? 0.27f : 0.14f));
        rr(cx, infoY, cw, info, 6 * s, PANEL);
        if (active) rr(cx, infoY, 5 * s, info, 2 * s, SELECT);
        float ty = infoY + (info - bold.getCapHeight()) / 2f - 2 * s;
        float tx = cx + 14 * s, right = cx + cw - 8 * s;
        tx = stat(tx, ty, right, who, null, active ? LIGHT : DIM, true, null);
        float iz = small.getCapHeight() * 1.35f, iy = ty + 1 * s;
        seatAnchors.put(pl.seat(), new float[]{tx + iz / 2f, top ? infoY + info : infoY});     // arrows at a player end at their life total
        if (tx + iz < right) { heart(tx, iy, iz, ATTACK); tx += iz + 5 * s; }
        float lifeX = tx;
        // The Horde has no life total: what is left of its library is what the survivors wear down.
        final boolean theHorde = who != null && who.startsWith("The Horde");
        tx = theHorde ? stat(tx, ty, right, "Cards left", String.valueOf(pl.librarySize()), LIGHT, false, null)
                : stat(tx, ty, right, "Life", String.valueOf(pl.life()), LIGHT, false, null);
        // When a player can be chosen (to attack, or as a target), their name and life total are the thing to click.
        if (p != null) for (int k = 0; k < p.choices().size(); k++) {
            Integer seat = p.choices().get(k).seat();
            if (seat == null || seat != pl.seat()) continue;
            final int choice = k;
            float nx = cx + 8 * s, nw = tx - nx - 6 * s;
            boolean hot = over(cx, infoY, tx - cx, info);
            rr(nx, infoY + info - 5 * s, nw, 3 * s, 1.5f * s, hot ? LIGHT : SELECT);
            hits.add(new Hit(cx, infoY, tx - cx, info, () -> playerClick(link, p, choice), null, null));
            break;
        }
        long[] lf = lifeFx.get(pl.seat());
        if (lf != null) {
            float t = (System.currentTimeMillis() - lf[1]) / 1300f;
            if (t >= 1) lifeFx.remove(pl.seat());
            else {
                fxActive = true;
                Color c = lf[0] < 0 ? ATTACK : CHOSEN;
                float a = t < 0.6f ? 1 : 1 - (t - 0.6f) / 0.4f;
                rr(lifeX - iz - 9 * s, infoY + 2 * s, tx - lifeX + iz + 2 * s, info - 4 * s, 5 * s, alpha(c, 0.4f * (1 - t)));
                String amount = (lf[0] > 0 ? "+" : "-") + Math.abs(lf[0]);
                float rise = Math.min(1, t * 2.5f) * 20 * s;
                float ay = top ? infoY + info - 2 * s + rise : infoY - big.getLineHeight() + 2 * s - rise;
                float aw = new GlyphLayout(big, amount).width + 16 * s;
                rrOver(lifeX - 8 * s, ay - 3 * s, aw, big.getLineHeight() + 4 * s, 8 * s, alpha(INK, 0.85f * a));
                line(big, amount, lifeX - 8 * s, ay, aw, alpha(c, a), Align.center);
            }
        }
        if (pl.manaPool() != null && !pl.manaPool().isEmpty()) {
            // Mana made and not yet spent. It is lost when the step ends, so it is shown strongly.
            tx = floatingMana(pl.manaPool(), tx, ty, right);
        }
        tx = stat(tx, ty, right, "Hand", String.valueOf(pl.handSize()), DIM, false, null);
        tx = stat(tx, ty, right, "Library", String.valueOf(pl.librarySize()), DIM, false, null);
        tx = playerChips(pl, tx, ty, right);
        if (pl.permanentCount() > 12) stat(tx, ty, right, "Permanents", String.valueOf(pl.permanentCount()), DIM, false,
                () -> openBoard(who + ": battlefield", pl.battlefield()));

        // The zone column: commander, library, graveyard, exile, down the left side of the player's area.
        float colTop = top ? y + info + pad : y + pad, gap = 6 * s;
        float tileH = (inner - 3 * gap) / 2.92f, tileW = tileH * 0.715f;
        if (tileW > zw * 0.15f) { tileW = zw * 0.15f; tileH = tileW / 0.715f; }
        zoneColumn(link, p, pl, who, cx, colTop, tileW, tileH, gap);
        float bx = cx + tileW + pad + 4 * s, bw = cw - tileW - pad - 4 * s;

        flow(link, p, landRow, bx, landY, bw, landH, top ? +1 : -1);
        if (mid) flow(link, p, midRow, bx, midY, bw, midH, top ? +1 : -1);
        flow(link, p, mainRow, bx, otherY, bw, otherH, top ? +1 : -1);

        // Tokens past the table's object limit: one pill per kind, not objects on the board.
        float ry = otherY + otherH - 24 * s;
        for (View.Reserve r : pl.reserves()) {
            String text = "+" + String.format("%,d", r.count()) + " " + r.name() + " in reserve";
            float rw = Math.min(cw, new GlyphLayout(smallBold, text).width + 24 * s);
            rr(cx + cw - rw, ry, rw, 22 * s, 11 * s, INK);
            ringed(cx + cw - rw + 1.5f * s, ry + 1.5f * s, rw - 3 * s, 19 * s, 9.5f * s, BUTTON, SELECT, 1.5f * s);
            line(smallBold, text, cx + cw - rw, ry + 5 * s, rw, SELECT, Align.center);
            hits.add(new Hit(cx + cw - rw, ry, rw, 22 * s, null, r.cardKey(), null));
            ry -= 26 * s;
        }
        flush();
    }

    /**
     * What a player has collected, as chips after their other numbers: poison (out of 10),
     * commander damage from each commander (out of 21), then experience, energy and the rest.
     * Poison and commander damage turn red when the player is close to losing to them.
     */
    private float playerChips(View.Player pl, float tx, float ty, float right) {
        Long poison = null;
        for (Map.Entry<String, Long> c : pl.counters().entrySet()) if (counterName(c.getKey()).equalsIgnoreCase("poison")) poison = c.getValue();
        if (poison != null) tx = chip(tx, ty, right, "Poison " + poison + "/10", poison >= 7 ? COUNTER_MINUS : COUNTER_POISON, LIGHT);
        for (Map.Entry<String, Integer> d : pl.commanderDamage().entrySet()) {
            String from = d.getKey().contains(",") ? d.getKey().substring(0, d.getKey().indexOf(',')) : d.getKey();
            tx = chip(tx, ty, right, "Cmdr " + d.getValue() + "/21 " + from, d.getValue() >= 15 ? COUNTER_MINUS : COUNTER_OTHER, LIGHT);
        }
        for (Map.Entry<String, Long> c : pl.counters().entrySet()) {
            String n = counterName(c.getKey());
            if (n.equalsIgnoreCase("poison")) continue;
            Color fill = counterColor(c.getKey());
            tx = chip(tx, ty, right, n + " " + c.getValue(), fill, fill == COUNTER_KEYWORD ? INK : LIGHT);
        }
        return tx;
    }

    /** One chip in a player's info bar. Left out when there is no room for it. */
    private float chip(float x, float y, float right, String text, Color fill, Color ink) {
        float pw = new GlyphLayout(smallBold, text).width + 14 * s, ph = smallBold.getLineHeight() + 3 * s;
        if (x + pw > right) return x;
        rrOver(x, y - 1 * s, pw, ph, ph / 2f, fill);
        line(smallBold, text, x, y + 0.5f * s, pw, ink, Align.center);
        return x + pw + 8 * s;
    }

    static final Color GOLD = Color.valueOf("f2c14e"), SHOWN = Color.valueOf("2fb5a8"), CARD_BACK = Color.valueOf("3a3f4a"), BACK_EDGE = Color.valueOf("5a6170");

    /**
     * A player's commander, library, graveyard and exile as tiles, top to bottom. Pointing at a
     * tile shows its card large; clicking graveyard, exile or a commander opens the whole list.
     */
    private void zoneColumn(SeatLink link, View.Prompt p, View.Player pl, String who, float x, float y, float tw, float th, float gap) {
        float shortH = th * 0.46f;
        List<View.Commander> commanders = pl.commanders();
        if (!commanders.isEmpty()) {
            int n = Math.min(commanders.size(), 2);
            float each = (tw - (n - 1) * 3 * s) / n;
            for (int i = 0; i < n; i++) {
                View.Commander c = commanders.get(i);
                boolean home = c.zone().equals("Command");
                String tag = home ? "Cast " + c.casts() + "\u00d7" : switch (c.zone()) {
                    case "Battlefield" -> "In play";
                    case "Graveyard" -> "Grave";
                    case "" -> "Away";
                    default -> c.zone();
                };
                float tx = x + i * (each + 3 * s);
                // When the commander can be cast right now, its tile is the thing to click, like a card in hand.
                int cast = -1;
                if (home && p != null && link != null) for (int k = 0; k < p.choices().size(); k++) {
                    Long id = p.choices().get(k).objectId();
                    if (id != null && id == c.id()) { cast = k; break; }
                }
                final int castChoice = cast;
                if (cast >= 0) rr(tx - 3 * s, y - 3 * s, each + 6 * s, th + 6 * s, 7 * s, SELECT);
                tile(tx, y, each, th, c.cardKey(), c.name(), GOLD, !home, n > 1 && !home ? null : tag, GOLD, INK, 1f,
                        cast >= 0 ? () -> choose(link, p, List.of(castChoice)) : () -> openPile(who + ": command zone", pl.command()));
                if (home && c.casts() > 0) cornerPill(tx, y, each, "+" + (2 * c.casts()), GOLD, INK);
            }
            y += th + gap;
        }
        // The library: face down with its count, or its top card face up when the rules show it to this player.
        rr(x + 5 * s, y + 5 * s, tw, th, 5 * s, LINE);
        rr(x + 2.5f * s, y + 2.5f * s, tw, th, 5 * s, BUTTON_OFF);
        if (!pl.libraryTop().isEmpty()) {
            View.Card topCard = pl.libraryTop().get(0);
            tile(x, y, tw, th, topCard.cardKey(), topCard.name(), SHOWN, false, libraryTopTag(pl), SHOWN, INK, 1f, null);
            cornerPill(x, y, tw, String.valueOf(pl.librarySize()), INK, LIGHT);
        } else {
            ringed(x, y, tw, th, 5 * s, CARD_BACK, BACK_EDGE, 2 * s);
            ringed(x + tw * 0.2f, y + th * 0.2f, tw * 0.6f, th * 0.6f, tw * 0.12f, CARD_BACK, BACK_EDGE, 1.5f * s);
            tagPill(x, y, tw, th, pl.librarySize() + (pl.librarySize() == 1 ? " card" : " cards"), INK, LIGHT);
        }
        y += th + gap + 3 * s;
        pileTile(x, y, tw, shortH, pl.graveyard(), "Graveyard", "Grave", who + ": graveyard");
        y += shortH + gap;
        pileTile(x, y, tw, shortH, pl.exile(), "Exile", "Exile", who + ": exile");
    }

    /**
     * What to call a library's face-up top card. On somebody else's library the viewer only ever
     * sees it because it is being revealed, so it always says "Revealed" there. On the viewer's
     * own library it says "Revealed" when everyone may see it and "Only you" when they alone may look.
     */
    private String libraryTopTag(View.Player pl) {
        if (pl.libraryTopPublic() || pl.seat() != mySeat) return "Revealed";
        return "Only you";
    }

    /** Graveyard or exile: the top card and how many there are, or a faint outline when empty. */
    private void pileTile(float x, float y, float tw, float th, List<View.Card> cards, String word, String shortWord, String title) {
        if (cards.isEmpty()) {
            ringed(x, y, tw, th, 5 * s, PANEL, LINE, 1 * s);
            line(small, word, x, y + (th - small.getLineHeight()) / 2f, tw, DIM, Align.center);
            return;
        }
        View.Card topCard = cards.get(cards.size() - 1);
        tile(x, y, tw, th, topCard.faceDown() ? null : topCard.cardKey(), topCard.faceDown() ? "(face down)" : topCard.name(), null, false,
                shortWord + " " + cards.size(), INK, LIGHT, 0.46f, () -> openPile(title, cards));
    }

    /**
     * One card-shaped tile. {@code away}: only an outline with the name, for a commander that is
     * somewhere else. {@code part}: how much of the picture's height to show (short tiles show the top).
     */
    private void tile(float x, float y, float tw, float th, String cardKey, String name, Color ring, boolean away,
                      String tag, Color tagFill, Color tagInk, float part, Runnable click) {
        View.CardInfo ci = cardKey == null ? null : cardResolver.apply(cardKey);
        boolean hot = over(x, y, tw, th);
        Color edge = hot ? LIGHT : ring;
        if (away) {
            ringed(x, y, tw, th, 5 * s, wash(tint(ci), 0.2f), edge, 2 * s);
            wrap(small, name, x + 4 * s, y + 4 * s, tw - 8 * s, th - small.getLineHeight() - 12 * s, LIGHT);
        } else {
            ringed(x, y, tw, th, 5 * s, cardKey == null ? CARD_BACK : tint(ci), edge, edge == null ? 0 : 2.5f * s);
            com.badlogic.gdx.graphics.Texture pic = cardKey == null ? null : cardImages.get(cardKey, CardImages.Size.SMALL);
            if (pic != null) {
                float in = edge == null ? 0 : 2.5f * s;
                if (part < 1f) imageTop(pic, x + in, y + in, tw - 2 * in, th - 2 * in, Math.min(1f, (th - 2 * in) / ((tw - 2 * in) / 0.715f)));
                else image(pic, x + in, y + in, tw - 2 * in, th - 2 * in, 1f);
            } else {
                wrap(smallBold, name, x + 4 * s, y + 3 * s, tw - 8 * s, part < 1f ? smallBold.getLineHeight() * 1.1f : th - small.getLineHeight() - 12 * s, cardKey == null ? LIGHT : INK);
            }
        }
        if (tag != null) tagPill(x, y, tw, th, tag, tagFill, tagInk);
        hits.add(new Hit(x, y, tw, th, click, cardKey, null));
    }

    /** A small label along the bottom edge of a tile. */
    private void tagPill(float x, float y, float tw, float th, String text, Color fill, Color ink) {
        float ph = small.getLineHeight() + 2 * s;
        float pw = Math.min(tw - 4 * s, new GlyphLayout(small, text).width + 10 * s);
        rrOver(x + (tw - pw) / 2f, y + th - ph - 3 * s, pw, ph, ph / 2f, fill);
        line(small, text, x + (tw - pw) / 2f, y + th - ph - 2 * s, pw, ink, Align.center);
    }

    /** A small label in the top right corner of a tile: a count, or a commander's extra cost. */
    private void cornerPill(float x, float y, float tw, String text, Color fill, Color ink) {
        float ph = small.getLineHeight() + 2 * s;
        float pw = new GlyphLayout(small, text).width + 10 * s;
        rrOver(x + tw - pw - 2 * s, y + 2 * s, pw, ph, ph / 2f, fill);
        line(small, text, x + tw - pw - 2 * s, y + 3 * s, pw, ink, Align.center);
    }

    /**
     * Floating mana in a player's info bar: the word "Floating" and one pill per colour, in the
     * colour of that mana, with how much there is ("3" on green). Colourless is grey.
     */
    private float floatingMana(Map<String, Integer> pool, float x, float y, float right) {
        float lw = new GlyphLayout(bold, "Floating").width, ph = bold.getLineHeight() + 2 * s;
        if (x + lw + 40 * s > right) return x;
        line(bold, "Floating", x, y, lw + 2, SELECT, Align.left);
        x += lw + 7 * s;
        for (String colour : new String[]{"W", "U", "B", "R", "G", "C"}) {
            Integer n = pool.get(colour);
            if (n == null || n <= 0) continue;
            String text = String.valueOf(n);
            float pw = Math.max(24 * s, new GlyphLayout(bold, text).width + 14 * s);
            if (x + pw > right) break;
            Color fill = switch (colour) {
                case "W" -> Color.valueOf("f3eecf");
                case "U" -> Color.valueOf("5fa8e8");
                case "B" -> Color.valueOf("8d7fa6");
                case "R" -> Color.valueOf("e8705a");
                case "G" -> Color.valueOf("5fc46a");
                default -> Color.valueOf("b8bec6");
            };
            rr(x, y - 3 * s, pw, ph, ph / 2f, fill);
            line(bold, text, x, y, pw, INK, Align.center);
            x += pw + 4 * s;
        }
        return x + 14 * s;
    }

    /** One "Label 12" item in an info bar. With a click action it is underlined and opens a list. */
    private float stat(float x, float y, float right, String label, String value, Color c, boolean strong, Runnable click) {
        String text = value == null ? label : label + " " + value;
        BitmapFont f = strong ? bold : small;
        float tw = new GlyphLayout(f, text).width;
        if (x + tw > right) return x;
        boolean hot = click != null && over(x - 4 * s, y - 4 * s, tw + 8 * s, f.getLineHeight() + 6 * s);
        line(f, text, x, y + (strong ? 0 : 1 * s), tw + 2, hot ? SELECT : c, Align.left);
        if (click != null) {
            fill(x, y + f.getLineHeight() - 1 * s, tw, 1, hot ? SELECT : DIM);
            hits.add(new Hit(x - 4 * s, y - 4 * s, tw + 8 * s, f.getLineHeight() + 6 * s, click, null, null));
        }
        return x + tw + 18 * s;
    }

    // ---- pile viewer: graveyards, exile, a crowded battlefield ----------------------------------

    private record PileRow(String label, String cardKey) {}
    private String pileTitle;
    private List<PileRow> pile;
    private int pileScroll;

    private void openPile(String title, List<View.Card> cards) {
        List<PileRow> rows = new ArrayList<>();
        for (int i = cards.size() - 1; i >= 0; i--) rows.add(new PileRow(cards.get(i).faceDown() ? "(hidden card)" : cards.get(i).name(), cards.get(i).cardKey()));
        pileTitle = title + " (newest first)"; pile = rows; pileScroll = 0;
    }

    private void openBoard(String title, List<PermanentGroup> groups) {
        List<PileRow> rows = new ArrayList<>();
        for (PermanentGroup pg : groups) rows.add(new PileRow((pg.count() > 1 ? pg.count() + " \u00d7 " : "") + pg.name()
                + (pg.power() != 0 || pg.toughness() != 0 ? "   " + pg.power() + "/" + pg.toughness() : "") + (pg.tapped() ? "   tapped" : ""), pg.cardKey()));
        pileTitle = title; pile = rows; pileScroll = 0;
    }

    /** Drawn over the table; everything under it stops reacting until it is closed. */
    private void drawPile() {
        hits.clear();
        fill(0, 0, w, h, SHADE);
        hits.add(new Hit(0, 0, w, h, () -> pile = null, null, null));
        float pw = Math.min(w - 40 * s, 460 * s), ph = Math.min(h - 60 * s, 560 * s);
        float x = (w - pw) / 2f - 130 * s, y = (h - ph) / 2f;
        if (x < 20 * s) x = 20 * s;
        ringed(x, y, pw, ph, 10 * s, PANEL, LINE, 1 * s);
        hits.add(new Hit(x, y, pw, ph, null, null, null));
        line(big, pileTitle, x + 18 * s, y + 16 * s, pw - 120 * s, LIGHT, Align.left);
        button(x + pw - 96 * s, y + 12 * s, 80 * s, 30 * s, "Close", false, () -> pile = null);
        float rowH = 28 * s, ly = y + 56 * s;
        int fit = Math.max(1, (int) ((ph - 72 * s) / rowH));
        pileScroll = Math.max(0, Math.min(pileScroll, Math.max(0, pile.size() - fit)));
        for (int i = pileScroll; i < Math.min(pile.size(), pileScroll + fit); i++) {
            PileRow r = pile.get(i);
            float ry = ly + (i - pileScroll) * rowH;
            boolean hot = over(x + 10 * s, ry, pw - 20 * s, rowH - 2 * s);
            View.CardInfo ci = cardResolver.apply(r.cardKey());
            rr(x + 10 * s, ry, pw - 20 * s, rowH - 2 * s, 5 * s, hot ? BUTTON_HOT : BUTTON_OFF);
            if (ci != null) rr(x + 14 * s, ry + 5 * s, 6 * s, rowH - 12 * s, 3 * s, tint(ci));
            line(normal, r.label(), x + 28 * s, ry + 5 * s, pw - 110 * s, LIGHT, Align.left);
            if (ci != null) line(small, ci.manaCost(), x, ry + 7 * s, pw - 22 * s, DIM, Align.right);
            hits.add(new Hit(x + 10 * s, ry, pw - 20 * s, rowH - 2 * s, null, r.cardKey(), null));
        }
        if (pile.size() > fit) line(small, "Scroll for more: " + (pileScroll + 1) + " to " + Math.min(pile.size(), pileScroll + fit) + " of " + pile.size(),
                x, y + ph - 20 * s, pw, DIM, Align.center);
    }

    private static String commandZone(View.Player pl) {
        if (pl.command().isEmpty()) return "";
        StringBuilder sb = new StringBuilder("   Command: ");
        for (int i = 0; i < pl.command().size(); i++) sb.append(i > 0 ? ", " : "").append(pl.command().get(i).name());
        return sb.toString();
    }

    /** A player's permanents of one row: 0 lands, 1 artifacts and enchantments that are not creatures, 2 creatures and everything else. */
    private List<PermanentGroup> split(SeatLink link, View.Player pl, int row) {
        List<PermanentGroup> out = new ArrayList<>();
        for (PermanentGroup pg : pl.battlefield()) {
            View.CardInfo ci = link.card(pg.cardKey());
            String type = ci == null || ci.typeLine() == null ? "" : ci.typeLine();
            boolean creature = type.contains("Creature") || pg.power() != 0 || pg.toughness() != 0;
            int is = ci != null && ci.land() && !creature ? 0
                    : !creature && (type.contains("Artifact") || type.contains("Enchantment")) ? 1 : 2;
            if (is == row) out.add(pg);
        }
        return out;
    }

    static Color tint(View.CardInfo ci) {
        if (ci == null) return HIDDEN;
        if (ci.land()) return Color.valueOf("c2b294");
        String c = ci.colors();
        if (c.length() > 1) return Color.valueOf("dcc77c");
        return switch (c) {
            case "W" -> Color.valueOf("efebdc");
            case "U" -> Color.valueOf("a6c9ec");
            case "B" -> Color.valueOf("ada6b8");
            case "R" -> Color.valueOf("eeab97");
            case "G" -> Color.valueOf("acd6a4");
            default -> Color.valueOf("c9ced4");
        };
    }

    /**
     * Small upright cards flowing left to right and wrapping. A tapped card is turned
     * sideways, as on a real table. Cards shrink when the area fills up; whatever still
     * does not fit is summed up in a final "+N" tile, so the number drawn is bounded by the
     * area, never by the size of the board. Cards are meant to be recognised, not read:
     * point at one to see it large.
     */
    /** A counter's name as players say it: "+1/+1", "Charge", "Lore". */
    private static String counterName(String raw) {
        String n = raw.toUpperCase();
        if (n.equals("P1P1") || n.equals("+1/+1")) return "+1/+1";
        if (n.equals("M1M1") || n.equals("-1/-1")) return "-1/-1";
        String t = raw.replace('_', ' ').toLowerCase();
        return t.isEmpty() ? raw : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    /**
     * The counters on a permanent, as small labels up its left edge from the bottom: "Charge 5"
     * on a Spacecraft being stationed, "+1/+1 2" on a creature. Loyalty and defence are left
     * out here; they have their own number at the bottom right.
     */
    private void counterPills(PermanentGroup pg, View.CardInfo ci, float tx, float ty, float cardW, float cardH) {
        if (pg.counters().isEmpty()) return;
        // Counters: a row of coloured circles along the bottom left, each with its number, one
        // colour per kind of counter. +1/+1 and -1/-1 counters say what they add up to ("+2/+2").
        // What the card has been given (flying, trample...) is written out in gold above them.
        float d = 14 * s, gap = 2 * s, left = tx + 3 * s, rowY = ty + cardH - d - 3 * s;
        float rowRight = tx + cardW * 0.66f;                      // the bottom right corner belongs to the card's size
        float cx = left;
        Set<Color> used = new HashSet<>();
        int hidden = 0;
        boolean any = false;
        for (Map.Entry<String, Integer> c : pg.counters().entrySet()) {
            String low = c.getKey().toLowerCase();
            if (c.getKey().startsWith(View.GRANTED) || c.getKey().startsWith(View.INFO) || low.contains("loyal") || low.contains("defen")) continue;
            String name = counterName(c.getKey());
            int n = c.getValue();
            String text = name.equals("+1/+1") ? "+" + n + "/+" + n : name.equals("-1/-1") ? "-" + n + "/-" + n : String.valueOf(n);
            Color fill = circleColor(c.getKey(), used);
            float cw2 = Math.max(d, new GlyphLayout(smallBold, text).width + 7 * s);
            if (cx + cw2 > rowRight && cx > left) { cx = left; rowY -= d + gap; }              // next row up
            if (rowY < ty + cardH * 0.3f) { hidden++; continue; }
            rrOver(cx, rowY, cw2, d, d / 2f, fill);
            line(smallBold, text, cx, rowY + (d - smallBold.getLineHeight()) / 2f + 0.5f * s, cw2, bright(fill) ? INK : LIGHT, Align.center);
            cx += cw2 + gap;
            any = true;
        }
        if (hidden > 0) {
            String text = "+" + hidden;
            float cw2 = Math.max(d, new GlyphLayout(smallBold, text).width + 7 * s);
            rrOver(cx, Math.max(rowY, ty + cardH * 0.3f), cw2, d, d / 2f, COUNTER_OTHER);
            line(smallBold, text, cx, Math.max(rowY, ty + cardH * 0.3f) + (d - smallBold.getLineHeight()) / 2f + 0.5f * s, cw2, LIGHT, Align.center);
        }
        // Given abilities, as words, stacked above the counters.
        float ph = 15 * s, py = (any ? rowY : ty + cardH - 1 * s) - ph - 2 * s;
        int extra = 0;
        for (String key : pg.counters().keySet()) {
            if (!key.startsWith(View.GRANTED)) continue;
            if (py < ty + cardH * 0.22f) { extra++; continue; }
            String text = key.substring(View.GRANTED.length());
            float pw2 = Math.min(cardW * 0.78f, new GlyphLayout(smallBold, text).width + 10 * s);
            if (pw2 < new GlyphLayout(smallBold, text).width + 6 * s) {               // no room on a small card: the short form
                text = shortAbility(text);
                pw2 = Math.max(18 * s, new GlyphLayout(smallBold, text).width + 10 * s);
            }
            rrOver(left, py, pw2, ph, 6 * s, COUNTER_KEYWORD);
            line(smallBold, text, left, py + 1 * s, pw2, INK, Align.center);
            py -= ph + 2 * s;
        }
        if (extra > 0) {
            String text = "+" + extra;
            float pw2 = new GlyphLayout(smallBold, text).width + 10 * s;
            rrOver(left, py, pw2, ph, 6 * s, COUNTER_KEYWORD);
            line(smallBold, text, left, py + 1 * s, pw2, INK, Align.center);
        }
    }

    /** Colours for kinds of counter that have none of their own; picked by name, and never twice on one card. */
    private static final Color[] CIRCLE_COLOURS = {Color.valueOf("e08a2e"), Color.valueOf("1f9e9a"), Color.valueOf("d45f9b"), Color.valueOf("8a6a3b"),
            Color.valueOf("9aa12e"), Color.valueOf("d8d3c0"), Color.valueOf("6b7280")};      // none close to the green, red, purple, blue and gold that are spoken for

    /**
     * The colour of a counter's circle. The common kinds always have the same one (green +1/+1,
     * red -1/-1, purple poison, blue charge, gold shield and the like); any other kind gets one
     * from a fixed set by its name, moved along if that colour is already on this card.
     */
    private static Color circleColor(String raw, Set<Color> used) {
        Color own = counterColor(raw);
        if (own != COUNTER_OTHER && own != COUNTER_CHARGE && own != COUNTER_KEYWORD && used.add(own)) return own;
        String n = counterName(raw).toLowerCase();
        if (n.equals("charge") && used.add(COUNTER_CHARGE)) return COUNTER_CHARGE;
        if (n.equals("shield") && used.add(COUNTER_KEYWORD)) return COUNTER_KEYWORD;
        int start = Math.floorMod(n.hashCode(), CIRCLE_COLOURS.length);
        for (int i = 0; i < CIRCLE_COLOURS.length; i++) {
            Color c = CIRCLE_COLOURS[(start + i) % CIRCLE_COLOURS.length];
            if (used.add(c)) return c;
        }
        return CIRCLE_COLOURS[start];
    }

    private static boolean bright(Color c) { return 0.299f * c.r + 0.587f * c.g + 0.114f * c.b > 0.6f; }

    /** A given ability in a few letters, for cards too narrow for the word. */
    private static String shortAbility(String ability) {
        return switch (ability.toLowerCase()) {
            case "flying" -> "Fly"; case "first strike" -> "1st"; case "double strike" -> "Dbl"; case "deathtouch" -> "Dth";
            case "lifelink" -> "Life"; case "trample" -> "Trm"; case "vigilance" -> "Vig"; case "reach" -> "Rch"; case "menace" -> "Men";
            case "haste" -> "Hst"; case "hexproof" -> "Hex"; case "indestructible" -> "Ind"; case "defender" -> "Def"; case "shroud" -> "Shr";
            case "infect" -> "Inf";
            default -> ability.length() > 4 ? ability.substring(0, 4) : ability;
        };
    }

    static final Color COUNTER_PLUS = Color.valueOf("2a8f52"), COUNTER_MINUS = Color.valueOf("b8433a"), COUNTER_CHARGE = Color.valueOf("3573c4"),
            COUNTER_KEYWORD = Color.valueOf("e0b84a"), COUNTER_OTHER = Color.valueOf("4f5561"), COUNTER_POISON = Color.valueOf("7a4fb5");
    private static final Set<String> KEYWORD_COUNTERS = Set.of("flying", "first strike", "double strike", "deathtouch", "lifelink", "trample",
            "vigilance", "reach", "menace", "haste", "hexproof", "indestructible", "shield", "stun", "finality", "decayed");
    private static final Set<String> CHARGE_COUNTERS = Set.of("charge", "energy", "storage", "time", "fade", "age", "verse", "lore", "oil", "quest", "level", "experience", "ticket");

    /** Green for +1/+1, red for -1/-1, blue for counters that are spent or counted up, gold for ones that grant an ability, grey for the rest. */
    static Color counterColor(String raw) {
        String n = counterName(raw).toLowerCase();
        if (n.equals("+1/+1")) return COUNTER_PLUS;
        if (n.equals("-1/-1")) return COUNTER_MINUS;
        if (n.equals("poison") || n.equals("rad")) return COUNTER_POISON;
        if (KEYWORD_COUNTERS.contains(n)) return COUNTER_KEYWORD;
        if (CHARGE_COUNTERS.contains(n)) return COUNTER_CHARGE;
        if (n.matches("[+-]\\d+/[+-]\\d+")) return n.startsWith("+") ? COUNTER_PLUS : COUNTER_MINUS;
        return COUNTER_OTHER;
    }

    /** A card's printed power and toughness, or null when it has none or they are not plain numbers ("*"). */
    static int[] printedSize(View.CardInfo ci) {
        if (ci == null || ci.stats() == null) return null;
        String[] parts = ci.stats().split("/");
        if (parts.length != 2) return null;
        try { return new int[]{Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim())}; }
        catch (NumberFormatException e) { return null; }
    }

    /** Green when a creature is bigger than printed, red when smaller, otherwise the colour given. */
    static Color sizeColor(PermanentGroup pg, View.CardInfo ci, Color same) {
        int[] printed = printedSize(ci);
        if (printed == null) return same;
        int now = pg.power() + pg.toughness(), was = printed[0] + printed[1];
        return now > was ? LIFE_UP : now < was ? LIFE_DOWN : same;
    }

    /**
     * Where a creature's size comes from, and every counter on it by its full name: the lines
     * shown with the large card when the pointer is on it.
     */
    static List<String> sizeLines(PermanentGroup pg, View.CardInfo ci) {
        List<String> out = new ArrayList<>();
        int[] printed = printedSize(ci);
        boolean creature = ci != null && ci.typeLine() != null && ci.typeLine().contains("Creature") || pg.power() != 0 || pg.toughness() != 0;
        int plus = 0, minus = 0;
        for (Map.Entry<String, Integer> c : pg.counters().entrySet()) {
            String n = counterName(c.getKey());
            if (n.equals("+1/+1")) plus = c.getValue(); else if (n.equals("-1/-1")) minus = c.getValue();
        }
        if (creature && printed != null && (pg.power() != printed[0] || pg.toughness() != printed[1] || plus > 0 || minus > 0)) {
            out.add("Printed " + printed[0] + "/" + printed[1]);
            if (plus > 0) out.add("+1/+1 counters \u00d7" + plus + ":  +" + plus + "/+" + plus);
            if (minus > 0) out.add("-1/-1 counters \u00d7" + minus + ":  -" + minus + "/-" + minus);
            int otherP = pg.power() - printed[0] - plus + minus, otherT = pg.toughness() - printed[1] - plus + minus;
            if (otherP != 0 || otherT != 0) out.add("Other effects:  " + (otherP >= 0 ? "+" : "") + otherP + "/" + (otherT >= 0 ? "+" : "") + otherT);
            out.add("Now " + pg.power() + "/" + pg.toughness());
        }
        List<String> gained = new ArrayList<>();
        for (String key : pg.counters().keySet()) if (key.startsWith(View.GRANTED)) gained.add(key.substring(View.GRANTED.length()));
        if (!gained.isEmpty()) out.add("Given: " + String.join(", ", gained));
        for (String key : pg.counters().keySet()) {
            if (key.startsWith(View.PEEK)) out.add("Face down: only you see this.");
            else if (key.startsWith(View.INFO)) out.add(key.substring(View.INFO.length()));
        }
        for (Map.Entry<String, Integer> c : pg.counters().entrySet()) {
            String n = counterName(c.getKey());
            if (c.getKey().startsWith(View.GRANTED) || c.getKey().startsWith(View.INFO) || n.equals("+1/+1") || n.equals("-1/-1")) continue;
            out.add(n + " counters \u00d7" + c.getValue());
        }
        return out;
    }

    /** Auras and Equipment by the group they sit on, for this frame. They are drawn tucked under it, not in the row. */
    private final Map<Long, List<PermanentGroup>> tuckedUnder = new HashMap<>();
    private final Set<Long> tucked = new HashSet<>();
    /** How much of an attached card shows below the card above it: the bottom half. */
    private static final float TUCK = 0.5f;

    private void findAttachments(View.Game g) {
        tuckedUnder.clear();
        tucked.clear();
        Set<Long> present = new HashSet<>();
        for (View.Player pl : g.players()) for (PermanentGroup pg : pl.battlefield()) present.add(pg.groupId());
        for (View.Player pl : g.players()) {
            for (PermanentGroup pg : pl.battlefield()) {
                if (pg.attachedToGroup() == 0 || !present.contains(pg.attachedToGroup()) || pg.attachedToGroup() == pg.groupId()) continue;
                tuckedUnder.computeIfAbsent(pg.attachedToGroup(), k -> new ArrayList<>()).add(pg);
                tucked.add(pg.groupId());
            }
        }
        // An Aura on an Aura's host chain is rare; anything attached to a tucked card is shown under the same host.
        for (Long id : new ArrayList<>(tuckedUnder.keySet())) {
            if (!tucked.contains(id)) continue;
            for (Map.Entry<Long, List<PermanentGroup>> e : tuckedUnder.entrySet()) {
                boolean holds = false;
                for (PermanentGroup a : e.getValue()) if (a.groupId() == id) holds = true;
                if (holds && !e.getKey().equals(id)) { e.getValue().addAll(tuckedUnder.get(id)); tuckedUnder.get(id).clear(); break; }
            }
        }
    }

    /** One attached card, drawn where only its lower half will stay visible once the card above is drawn over it. */
    private void tuckedTile(SeatLink link, View.Prompt p, PermanentGroup at, float tx, float ty, float cardW, float cardH) {
        View.CardInfo ci = link.card(at.cardKey());
        List<Integer> cand = new ArrayList<>();
        if (p != null) for (int k = 0; k < p.choices().size(); k++) {
            Long gid = p.choices().get(k).groupId();
            if (gid != null && gid == at.groupId()) cand.add(k);
        }
        int chosen = 0;
        for (Integer c : cand) if (isPicked(p, c)) chosen++;
        float vy = ty + cardH * (1 - TUCK), vh = cardH * TUCK;             // the part that stays visible
        boolean hot = over(tx, vy, cardW, vh);
        Color edge = chosen > 0 ? CHOSEN : !cand.isEmpty() ? SELECT : hot ? LIGHT : LINE;
        ringed(tx, ty, cardW, cardH, 5 * s, tint(ci), edge, chosen > 0 ? 5 * s : cand.isEmpty() ? 1.5f * s : 2.5f * s);
        com.badlogic.gdx.graphics.Texture pic = cardImages.get(at.cardKey(), CardImages.Size.SMALL);
        if (pic != null) image(pic, tx, ty, cardW, cardH, 1f);
        else wrap(small, at.name(), tx + 5 * s, vy + 3 * s, cardW - 10 * s, vh - 6 * s, INK);
        if (chosen > 0) pickedBand(tx, vy - vh * 0.3f, cardW, vh, chosen, 1);
        tileEffects(at.groupId(), tx, vy, cardW, vh);
        groupCentres.put(at.groupId(), new float[]{tx + cardW / 2f, vy + vh / 2f, cardW, vh});
        final List<Integer> candidates = cand;
        hits.add(new Hit(tx, vy, cardW, vh, p == null || cand.isEmpty() ? null : () -> choose(link, p, candidates), lookKey(at), at));
        flush();
    }

    private void flow(SeatLink link, View.Prompt p, List<PermanentGroup> everything, float x, float y, float aw, float ah, int towardCentre) {
        List<PermanentGroup> groups = new ArrayList<>(everything.size());
        int deepest = 0;
        for (PermanentGroup pg : everything) {
            if (tucked.contains(pg.groupId())) continue;                    // drawn under its host instead
            groups.add(pg);
            List<PermanentGroup> under = tuckedUnder.get(pg.groupId());
            if (under != null) deepest = Math.max(deepest, Math.min(3, under.size()));
        }
        if (groups.isEmpty()) return;
        final float stack = 1 + TUCK * deepest;                             // a slot's height in cards: the card plus what peeks out below
        float gap = 5 * s;
        float cardW = 0, cardH = 0;
        int shown = 0;
        for (float f = 1.5f; f >= 0.3f; f -= 0.05f) {            // a full row zooms out, down to about a third size, before anything is hidden
            cardH = Math.min(ah / stack, 84 * s * f);
            cardW = cardH * 0.72f;
            int rows = Math.max(1, (int) ((ah + gap) / (cardH * stack + gap)));
            float fx = 0;
            int row = 0;
            shown = 0;
            for (PermanentGroup pg : groups) {
                float wNeed = pg.tapped() ? cardH : cardW;
                if (fx > 0 && fx + wNeed > aw) { row++; fx = 0; }
                if (row >= rows) break;
                fx += wNeed + gap;
                shown++;
            }
            if (shown == groups.size()) break;
        }
        if (shown < groups.size()) shown = Math.max(0, shown - 1);          // leave room for the "+N" tile
        float fx = 0, fy = 0;
        for (int i = 0; i < shown; i++) {
            PermanentGroup pg = groups.get(i);
            View.CardInfo ci = link.card(pg.cardKey());
            float slotW = pg.tapped() ? cardH : cardW;
            if (fx > 0 && fx + slotW > aw) { fy += cardH * stack + gap; fx = 0; }
            // The card is always laid out upright around the middle of its slot; a tapped one
            // is then drawn turned a quarter turn about that point.
            float mx = x + fx + slotW / 2f, my = y + fy + cardH / 2f + (pg.attacking() ? towardCentre * 5 * s : 0);
            float tx = mx - cardW / 2f, ty = my - cardH / 2f;
            float hx = pg.tapped() ? mx - cardH / 2f : tx, hy = pg.tapped() ? my - cardW / 2f : ty;
            float hw = pg.tapped() ? cardH : cardW, hh = pg.tapped() ? cardW : cardH;
            fx += slotW + gap;

            List<Integer> cand = new ArrayList<>();
            if (p != null) {
                for (int k = 0; k < p.choices().size(); k++) {
                    Long gid = p.choices().get(k).groupId();
                    if (gid != null && gid == pg.groupId()) cand.add(k);
                }
            }
            int chosen = 0;
            for (Integer c : cand) if (isPicked(p, c)) chosen++;
            List<PermanentGroup> under = tuckedUnder.get(pg.groupId());
            if (under != null && !under.isEmpty()) {
                // Attached cards go underneath, lowest first, each showing its bottom half below the one above.
                flush();
                float step = under.size() <= 3 ? TUCK : TUCK * 3f / under.size();      // more than three share the same room
                for (int k = under.size(); k >= 1; k--) tuckedTile(link, p, under.get(k - 1), tx, ty + cardH * step * k, cardW, cardH);
            }
            if (pg.tapped()) flush();
            Color base = tint(ci);
            // A card that can only be tapped for mana is clickable without being lit up: otherwise every land glows at every stop.
            boolean manaOnly = !cand.isEmpty();
            if (p != null) for (int k : cand) {
                String label = String.valueOf(p.choices().get(k).label());
                if (!label.startsWith("Tap for mana: ") && !label.startsWith("Take back mana: ")) manaOnly = false;
            }
            Color edge = chosen > 0 ? CHOSEN : !cand.isEmpty() && !manaOnly ? SELECT : pg.attacking() ? ATTACK : pg.blocking() ? BLOCK : null;
            boolean hoverTile = over(hx, hy, hw, hh);
            ringed(tx, ty, cardW, cardH, 5 * s, pg.tapped() ? new Color(base).lerp(BG, 0.3f) : base,
                    edge != null ? edge : hoverTile ? LIGHT : null, chosen > 0 ? 5 * s : edge != null ? 2.5f * s : 1.5f * s);
            float ix = tx + 5 * s, iw = cardW - 10 * s;
            boolean badge = pg.count() > 1;
            boolean creature = pg.power() != 0 || pg.toughness() != 0 || (ci != null && ci.typeLine().contains("Creature"));
            String live = pg.power() + "/" + pg.toughness();
            final boolean pickingStep = p != null && p.kind() != View.PromptKind.DECLARE_BLOCKERS && p.kind() != View.PromptKind.DECLARE_ATTACKERS;
            String mark = (pg.summoningSick() ? "new" : "") + (pg.damage() > 0 ? " -" + pg.damage() : "") + (chosen > 0 && !pickingStep ? " \u2022" + chosen : "");
            // A planeswalker's loyalty (or a battle's defence) as it stands now: a plain number, bottom right.
            String points = null;
            if (ci != null && ci.typeLine() != null && (ci.typeLine().contains("Planeswalker") || ci.typeLine().contains("Battle"))) {
                for (Map.Entry<String, Integer> c : pg.counters().entrySet()) {
                    String n = c.getKey().toLowerCase();
                    if (!c.getKey().startsWith(View.GRANTED) && !c.getKey().startsWith(View.INFO) && (n.contains("loyal") || n.contains("defen"))) points = String.valueOf(c.getValue());
                }
                if (points == null) points = "0";
            }
            com.badlogic.gdx.graphics.Texture pic = cardImages.get(pg.cardKey(), CardImages.Size.SMALL);
            if (points != null && pic != null) {
                float pw2 = Math.max(22 * s, new GlyphLayout(bold, points).width + 12 * s), ph = 20 * s;
                rrOver(tx + cardW - pw2 - 3 * s, ty + cardH - ph - 3 * s, pw2, ph, 6 * s, INK);
                line(bold, points, tx + cardW - pw2 - 3 * s, ty + cardH - ph - 3 * s + (ph - bold.getLineHeight()) / 2f, pw2, LIGHT, Align.center);
            }
            if (pic != null) {
                // The picture is the card. Only what the picture cannot know is written over it,
                // and only over the art, never over the name or the bottom line.
                image(pic, tx, ty, cardW, cardH, pg.tapped() ? 0.72f : 1f);
                float py = ty + cardH * 0.46f;
                // A size that differs from the printed one is written over the printed box in the
                // bottom right corner, so the card never shows two different sizes.
                if (creature && (ci == null || !live.equals(ci.stats()))) sizeOverPrinted(tx, ty, cardW, cardH, live, sizeColor(pg, ci, LIGHT));
                if (!mark.isBlank()) pill(tx + cardW - 3 * s, py, mark.trim(), cardW, true);
                if (badge) pill(tx + cardW - 3 * s, ty + cardH * 0.16f, "\u00d7" + pg.count(), cardW, false);
                if (pg.token() && cardImages.isCopyArt(pg.cardKey())) {      // a copy wears the real card's picture: say what it is
                    float tw = Math.min(cardW - 6 * s, new GlyphLayout(smallBold, "Token").width + 12 * s);
                    rrOver(tx + (cardW - tw) / 2f, ty + cardH * 0.3f, tw, 15 * s, 7 * s, INK);
                    line(smallBold, "Token", tx + (cardW - tw) / 2f, ty + cardH * 0.3f + 1 * s, tw, LIGHT, Align.center);
                }
            } else {
                float top = ty + 4 * s + (badge ? 16 * s : 0);
                float by = ty + cardH - small.getLineHeight() - 2 * s;
                wrap(small, pg.name(), ix, top, iw, Math.max(small.getLineHeight(), by - top - 2 * s), INK);
                if (creature && sizeColor(pg, ci, null) != null) sizePill(tx + cardW - 3 * s, ty + cardH - 19 * s, live, cardW, sizeColor(pg, ci, LIGHT));   // changed from printed: in colour
                else if (creature) line(smallBold, live, ix, by, iw, INK, Align.right);
                else if (points != null) {
                    float pw2 = Math.max(22 * s, new GlyphLayout(bold, points).width + 12 * s), ph = 20 * s;
                    rr(tx + cardW - pw2 - 3 * s, ty + cardH - ph - 3 * s, pw2, ph, 6 * s, INK);
                    line(bold, points, tx + cardW - pw2 - 3 * s, ty + cardH - ph - 3 * s + (ph - bold.getLineHeight()) / 2f, pw2, LIGHT, Align.center);
                }
                if (!mark.isBlank() && !creature) line(small, mark.trim(), ix, by, iw, INK, Align.left);
                else if (!mark.isBlank()) line(small, mark.trim(), ix, by - small.getLineHeight(), iw, INK, Align.right);
                if (badge) {
                    String cnt = "\u00d7" + pg.count();
                    float bw2 = Math.min(cardW - 6 * s, new GlyphLayout(smallBold, cnt).width + 12 * s);
                    rr(tx + cardW - bw2 - 3 * s, ty + 3 * s, bw2, 15 * s, 7 * s, INK);
                    line(smallBold, cnt, tx + cardW - bw2 - 3 * s, ty + 4 * s, bw2, LIGHT, Align.center);
                }
            }
            counterPills(pg, ci, tx, ty, cardW, cardH);
            tileEffects(pg.groupId(), tx, ty, cardW, cardH);
            if (chosen > 0 && pickingStep) pickedBand(tx, ty, cardW, cardH, chosen, (int) pg.count());
            if (pg.tapped()) flushSideways(mx, my);
            groupCentres.put(pg.groupId(), new float[]{mx, my, cardW, cardH});
            if (pg.attacking() || pg.blocking()) inCombat.add(pg);
            final List<Integer> candidates = cand;
            final boolean blockStep = p != null && p.kind() == View.PromptKind.DECLARE_BLOCKERS;
            final boolean attackStep = p != null && p.kind() == View.PromptKind.DECLARE_ATTACKERS;
            hits.add(new Hit(hx, hy, hw, hh, p == null || cand.isEmpty() ? null
                    : blockStep ? () -> blockClick(link, p, pg, candidates)
                    : attackStep ? () -> attackClick(link, p, pg, candidates) : () -> choose(link, p, candidates), lookKey(pg), pg));
            // While one of your creatures is picked up for blocking or attacking, a line follows the pointer to show what comes next.
            if ((blockStep || attackStep) && chosen > 0) { thickLineTo = new float[]{mx, my}; }
            if (under != null && !under.isEmpty()) flush();                 // so the next card's layers do not mix with this pile's
        }
        if (shown < groups.size()) {
            if (fx > 0 && fx + cardW > aw) { fy += cardH * stack + gap; fx = 0; }
            long hidden = 0;
            for (int i = shown; i < groups.size(); i++) hidden += groups.get(i).count();
            final List<PermanentGroup> all = groups;
            boolean hotMore = over(x + fx, y + fy, cardW, cardH);
            ringed(x + fx, y + fy, cardW, cardH, 5 * s, BUTTON_OFF, hotMore ? LIGHT : LINE, 1 * s);
            line(smallBold, "+" + hidden, x + fx, y + fy + cardH / 2f - small.getLineHeight(), cardW, LIGHT, Align.center);
            line(small, "show all", x + fx, y + fy + cardH / 2f + 1 * s, cardW, DIM, Align.center);
            hits.add(new Hit(x + fx, y + fy, cardW, cardH, () -> openBoard("Battlefield", all), null, null));
        }
        flush();
    }

    /** A small dark label on top of a card picture, right-aligned at x. Returns the y for the next one below. */
    private float pill(float right, float y, String text, float maxW, boolean upward) {
        float pw = Math.min(maxW - 6 * s, new GlyphLayout(smallBold, text).width + 12 * s), ph = 16 * s;
        rrOver(right - pw, y, pw, ph, 8 * s, new Color(INK.r, INK.g, INK.b, 0.92f));
        line(smallBold, text, right - pw, y + 2.5f * s, pw, LIGHT, Align.center);
        return upward ? y - ph - 2 * s : y + ph + 2 * s;
    }

    /** A creature's size on a dark pill, in the colour that says whether it is bigger or smaller than printed. */
    /** Covers the size printed on a card picture with the size the creature has now. */
    private void sizeOverPrinted(float tx, float ty, float cardW, float cardH, String text, Color ink) {
        float pw = Math.max(cardW * 0.27f, Math.min(cardW - 6 * s, new GlyphLayout(smallBold, text).width + 10 * s));
        float ph = Math.max(cardH * 0.075f, 15 * s);
        float right = tx + cardW - Math.max(2 * s, cardW * 0.04f);
        float y = Math.min(ty + cardH - ph - 1 * s, ty + cardH * 0.921f - ph / 2f);      // the printed box sits just above the bottom edge
        rrOver(right - pw, y, pw, ph, 5 * s, INK);
        line(smallBold, text, right - pw, y + (ph - smallBold.getLineHeight()) / 2f + 0.5f * s, pw, ink, Align.center);
    }

    private float sizePill(float right, float y, String text, float maxW, Color ink) {
        float pw = Math.min(maxW - 6 * s, new GlyphLayout(smallBold, text).width + 12 * s), ph = 16 * s;
        rrOver(right - pw, y, pw, ph, 8 * s, new Color(INK.r, INK.g, INK.b, 0.92f));
        line(smallBold, text, right - pw, y + 2.5f * s, pw, ink, Align.center);
        return y - ph - 2 * s;
    }

    private static String shortType(String typeLine) {
        return typeLine == null ? "" : typeLine.replace("Basic Land", "Land").replace(" - ", " — ");
    }

    private void hand(SeatLink link, View.Prompt p, View.Player mine, float x, float y, float rowW, float handH) {
        List<View.Card> cards = ordered(mine.hand());
        handHits.clear();
        if (cards.isEmpty()) { line(small, "No cards in hand", x, y + handH / 2, rowW, DIM, Align.center); return; }
        float cw = cardImages.enabled() ? handH * CardImages.ASPECT : 92 * s;
        RowLayout lay = RowLayout.compute(cards.size(), rowW, cw, 5 * s, 26 * s, 0);
        boolean overlapping = lay.step() < cw;
        for (int i = lay.firstVisible(); i <= lay.lastVisible(); i++) {
            View.Card card = cards.get(i);
            View.CardInfo ci = link.card(card.cardKey());
            float cx = x + lay.x(i, 0);
            List<Integer> cand = new ArrayList<>();
            if (p != null) {
                for (int k = 0; k < p.choices().size(); k++) {
                    Long id = p.choices().get(k).objectId();
                    if (id != null && id == card.id()) cand.add(k);
                }
            }
            boolean chosen = !cand.isEmpty() && isPicked(p, cand.get(0));
            boolean hover = over(cx, y, cw, handH);
            float cy = y - (hover || chosen ? 5 * s : 0);
            ringed(cx, cy, cw, handH, 6 * s, tint(ci),
                    chosen ? CHOSEN : !cand.isEmpty() ? SELECT : hover ? LIGHT : null, chosen ? 5 * s : !cand.isEmpty() ? 2.5f * s : 1.5f * s);
            if (chosen) pickedBand(cx, cy, cw, handH, 1, 1);
            float ix = cx + 5 * s, iw = cw - 10 * s, ty = cy + 4 * s;
            com.badlogic.gdx.graphics.Texture pic = cardImages.get(card.cardKey(), CardImages.Size.SMALL);
            if (pic != null) image(pic, cx, cy, cw, handH, 1f);
            else if (ci == null) { line(small, "Hidden", ix, ty, iw, INK, Align.left); }
            else {
                ty += wrap(smallBold, ci.name(), ix, ty, iw, smallBold.getLineHeight() * 2.2f, INK);
                if (!ci.manaCost().isEmpty()) ty += line(small, ci.manaCost(), ix, ty, iw, INK, Align.left);
                wrap(small, shortType(ci.typeLine()), ix, ty + 2 * s, iw, cy + handH - ty - small.getLineHeight() - 6 * s, INK);
                if (!ci.stats().isEmpty()) line(bold, ci.stats(), ix, cy + handH - bold.getLineHeight() - 2 * s, iw, INK, Align.right);
            }
            float born = fx(handBornAt, card.id(), 320);
            if (born >= 0) {
                rrOver(cx, cy, cw, handH, 6 * s, alpha(BG, 0.75f * (1 - born)));
                border(cx - 2 * s, cy - 2 * s, cw + 4 * s, handH + 4 * s, 2 * s, alpha(SELECT, 1 - born));
            }
            final List<Integer> candidates = cand;
            hits.add(new Hit(cx, cy, cw, handH, null, card.cardKey(), null));          // for the enlarged view; clicks go through handHits
            handHits.add(new HandHit(card.id(), cx, cy, cw, handH, p == null || cand.isEmpty() ? null : () -> choose(link, p, candidates),
                    ci == null ? "Card" : ci.name(), tint(ci)));
            if (dragging && pressed != null && pressed.id() == card.id()) rrOver(cx, cy, cw, handH, 6 * s, alpha(BG, 0.6f));
            if (overlapping) flush();
        }
        flush();
        if (dragging && pressed != null) {                     // where it would land, and the card under the pointer
            int at = dropIndex(mouseX);
            float mark = handHits.isEmpty() ? x : at >= handHits.size() ? handHits.get(handHits.size() - 1).x() + handHits.get(handHits.size() - 1).w() + 1 * s : handHits.get(at).x() - 4 * s;
            fill(mark, y - 4 * s, 3 * s, handH + 8 * s, SELECT);
            float gw = Math.min(cw, 110 * s), gh = 34 * s;
            ringed(mouseX - gw / 2f, mouseY - gh - 6 * s, gw, gh, 6 * s, pressed.tint(), SELECT, 2 * s);
            line(smallBold, pressed.name(), mouseX - gw / 2f + 4 * s, mouseY - gh - 6 * s + (gh - smallBold.getLineHeight()) / 2f, gw - 8 * s, INK, Align.center);
            flush();
            Gdx.graphics.requestRendering();
        }
    }

    /** Choices that are not cards on the table: buttons, players, cards in other zones. */
    private List<Integer> listed(View.Game g, View.Prompt p) {
        Set<Long> inHand = new HashSet<>();
        for (View.Card c : g.players().get(Math.max(0, g.viewerSeat())).hand()) inHand.add(c.id());
        List<Integer> out = new ArrayList<>();
        for (int k = 0; k < p.choices().size(); k++) {
            Choice c = p.choices().get(k);
            if (c.objectId() == null || (c.groupId() == null && !inHand.contains(c.objectId()))) out.add(k);
        }
        return out;
    }

    /**
     * The side panel folded down to one row above the hand: what is being asked, and the
     * buttons to answer it. Enough to play a whole game with the panel closed.
     */
    private void strip(SeatLink link, TableUpdate u, View.Prompt p, float x, float y, float sw, float sh) {
        View.Game g = u.game();
        rr(x, y, sw, sh, 8 * s, PANEL);
        float bx = x + sw;
        float togW = new GlyphLayout(bold, "« Panel").width + 28 * s;
        bx -= togW;
        button(bx, y, togW, sh, "« Panel", false, () -> panelOpen = true);
        float quitW = new GlyphLayout(bold, "Menu").width + 28 * s;
        bx -= quitW + 5 * s;
        button(bx, y, quitW, sh, u.finished() ? "Menu" : "Quit", false, this::leaveTable);
        bx -= 5 * s;
        String text;
        if (u.finished()) text = gameOverText(u);
        else if (p == null) text = conceded ? "You conceded." : waitingText(u);
        else if (System.currentTimeMillis() - hintAt < 2500) text = hint;
        else text = p.text().replace(" || ", " ") + (single(p) ? "" : "  (" + picked.size() + " picked, need "
                + (p.min() == p.max() ? p.min() : p.min() + " to " + p.max()) + ")");
        float left = x + 10 * s;
        if (p == null && !u.finished() && passingAhead(u) && !conceded) {
            // Passing ahead, with the panel hidden: the way to stop has to be here too.
            float dw = new GlyphLayout(bold, "Stop passing").width + 28 * s;
            bx -= dw + 5 * s;
            button(bx, y, dw, sh, "Stop passing", false, () -> link.setAutoPass(View.AutoPass.OFF));
        }
        if (p != null && !u.finished() && p.kind() == View.PromptKind.SHOW) {
            // Something to read: the list is in the panel; here, what it is and the way on.
            float dw = new GlyphLayout(bold, "OK").width + 28 * s;
            bx -= dw + 5 * s;
            button(bx, y, dw, sh, "OK", false, () -> link.respond(p.promptId(), List.of()));
            if (p.text().endsWith(".")) text = p.text();          // a whole sentence that already names the cards
            else {
                StringBuilder names = new StringBuilder(p.text()).append(": ");
                for (int i = 0; i < p.choices().size(); i++) names.append(i == 0 ? "" : ", ").append(p.choices().get(i).label());
                text = names.toString();
            }
        } else if (p != null && !u.finished()) {
            if (!single(p)) {
                boolean ok = picked.size() >= p.min() && picked.size() <= p.max();
                float dw = new GlyphLayout(bold, "Done").width + 28 * s;
                bx -= dw + 5 * s;
                button(bx, y, dw, sh, "Done", false, ok ? () -> link.respond(p.promptId(), new ArrayList<>(picked)) : null);
            }
            List<Integer> list = listed(g, p);
            float minText = sw * 0.28f;
            int fitted = 0;
            float[] widths = new float[list.size()];
            float total = 0;
            // Every button as wide as its words (in the bold face it is drawn in). Only when they do
            // not all fit are long ones cut short, and what still does not fit goes behind "+N more".
            float room = bx - left - minText, natural = 0;
            for (int i = 0; i < list.size(); i++) {
                Choice c = p.choices().get(list.get(i));
                String label = c.seat() != null ? "Player: " + c.label() : c.label();
                widths[i] = new GlyphLayout(bold, label).width + 28 * s;
                natural += widths[i] + 5 * s;
            }
            boolean tight = natural > room;
            for (int i = 0; i < list.size(); i++) {
                if (tight) widths[i] = Math.min(220 * s, widths[i]);
                if (total + widths[i] + 5 * s > room) break;
                total += widths[i] + 5 * s;
                fitted++;
            }
            float cx = bx - total;
            for (int i = 0; i < fitted; i++) {
                final int k = list.get(i);
                Choice c = p.choices().get(k);
                String label = c.seat() != null ? "Player: " + c.label() : c.label();
                String asCard = cardOf(c);
                if (asCard != null) hits.add(new Hit(cx, y, widths[i], sh, null, asCard, null));
                button(cx, y, widths[i], sh, label, isPicked(p, k), () -> choose(link, p, List.of(k)));
                cx += widths[i] + 5 * s;
            }
            bx -= total;
            if (fitted < list.size()) {
                String more = "+" + (list.size() - fitted) + " more (open panel)";
                float mw = new GlyphLayout(bold, more).width + 28 * s;
                bx -= mw + 5 * s;
                button(bx, y, mw, sh, more, false, () -> panelOpen = true);
            }
        }
        line(normal, text, left, y + (sh - normal.getCapHeight()) / 2f - 2 * s, bx - left - 10 * s,
                u.finished() ? SELECT : LIGHT, Align.left);
        flush();
    }

    // ---- side panel -----------------------------------------------------------------------------

    private void drawPanel(SeatLink link, TableUpdate u, View.Prompt p, float px, float pw) {
        View.Game g = u.game();
        List<String> seatNames = u.seatNames();
        fill(px, 0, pw, h, PANEL);
        fill(px, 0, 1, h, LINE);
        float x = px + 14 * s, cw = pw - 28 * s, y = 12 * s;
        button(px + pw - 100 * s, 10 * s, 86 * s, 28 * s, "Hide »", false, () -> panelOpen = false);
        button(px + pw - 192 * s, 10 * s, 86 * s, 28 * s, u.finished() || conceded ? "Menu" : "Quit", false, this::leaveTable);
        if (!u.finished() && !conceded) {
            // Concede stays at the table to watch; it asks once more so a stray click does not lose a game.
            boolean sure = System.currentTimeMillis() - concedeAskedAt < 4000;
            button(px + pw - 308 * s, 10 * s, 110 * s, 28 * s, sure ? "Sure?" : "Concede", sure, () -> {
                if (System.currentTimeMillis() - concedeAskedAt < 4000) { conceded = true; link.concedeGame(); }
                else concedeAskedAt = System.currentTimeMillis();
            });
            if (sure) Gdx.graphics.requestRendering();
        }
        y = 50 * s;
        y += line(big, "Turn " + g.turn() + " · " + phaseLabel(g.phase()), x, y, cw, LIGHT, Align.left) + 2 * s;
        y += line(small, g.activeSeat() < 0 ? "Before the first turn" : g.activeSeat() == g.viewerSeat() ? "Your turn" : name(seatNames, g.activeSeat()) + "'s turn", x, y, cw, DIM, Align.left) + 10 * s;

        float bottom = h - 12 * s;

        if (u.finished()) {
            y += wrap(big, gameOverText(u), x, y, cw, 120 * s, SELECT) + 8 * s;
            button(x, y, cw, 34 * s, "Back to menu", false, this::leaveTable);
            y += 42 * s;
        } else if (p == null) {
            y += wrap(normal, waitingText(u), x, y, cw, 60 * s, passingAhead(u) ? LIGHT : DIM) + 8 * s;
            if (passingAhead(u) && !conceded) {
                button(x, y, cw, 34 * s, "Stop passing", false, () -> link.setAutoPass(View.AutoPass.OFF));
                y += 42 * s;
            }
        } else if (p.kind() == View.PromptKind.CHOOSE_NUMBER && p.choices().isEmpty()) {
            y = numberEntry(link, p, x, y, cw);
        } else if (p.kind() == View.PromptKind.SHOW) {
            // Something to read, not to answer: plain lines, and one button to go on.
            y += wrap(normal, p.text(), x, y, cw, 150 * s, LIGHT) + 6 * s;
            float lh = normal.getLineHeight() + 3 * s;
            int room = Math.max(3, (int) ((bottom - y - 200 * s) / lh));
            for (int n = 0; n < Math.min(room, p.choices().size()); n++) {
                Choice c = p.choices().get(n);
                boolean heading = c.objectId() == null && c.label() != null && c.label().endsWith(":");
                // A card's name: pointing at it (or clicking it) shows the card large, like any card on the table.
                boolean isCard = !heading && c.objectId() != null && c.label() != null && cardResolver.apply(c.label()) != null;
                if (isCard) {
                    boolean hot = over(x, y - 1 * s, cw, lh);
                    if (hot) rr(x, y - 2 * s, cw, lh, 4 * s, BUTTON);
                    hits.add(new Hit(x, y - 1 * s, cw, lh, null, c.label(), null));
                }
                y += line(heading ? small : normal, heading ? c.label() : "\u2022  " + c.label(), x + (heading ? 0 : 6 * s), y, cw - 6 * s, heading ? DIM : isCard ? SELECT : LIGHT, Align.left) + 3 * s;
            }
            if (p.choices().size() > room) y += line(small, "and " + (p.choices().size() - room) + " more", x, y, cw, DIM, Align.left) + 3 * s;
            y += 6 * s;
            button(x, y, cw, 34 * s, "OK", false, () -> link.respond(p.promptId(), List.of()));
            y += 42 * s;
        } else {
            // "Not allowed: <why> || <the usual words>": the reason the last try failed, in red, above the prompt.
            String say = p.text();
            int cut = say.startsWith("Not allowed: ") ? say.indexOf(" || ") : -1;
            if (cut > 0) {
                y += wrap(bold, say.substring(0, cut), x, y, cw, 170 * s, LIFE_DOWN) + 8 * s;
                say = say.substring(cut + 4);
            }
            y += wrap(normal, System.currentTimeMillis() - hintAt < 2500 ? hint : say, x, y, cw, 150 * s, LIGHT) + 8 * s;
            // Putting things in order: every one has to be placed (or left to the game with "Auto pick order").
            final boolean ordering = p.kind() == View.PromptKind.ORDER && !p.choices().isEmpty() && "Auto pick order".equals(p.choices().get(0).label());
            final int toPlace = p.choices().size() - 1;
            if (ordering) y += line(small, picked.size() + " of " + toPlace + " placed", x, y, cw, SELECT, Align.left) + 6 * s;
            else if (!single(p)) y += line(small, "Pick " + (p.min() == p.max() ? p.min() : p.min() + " to " + p.max())
                    + " · " + picked.size() + " picked", x, y, cw, SELECT, Align.left) + 6 * s;
            List<Integer> listed = listed(g, p);
            float bh = 34 * s;
            int room = Math.max(3, (int) ((bottom - y - 150 * s) / (bh + 5 * s)));
            listScroll = Math.max(0, Math.min(listScroll, Math.max(0, listed.size() - room)));
            for (int n = listScroll; n < Math.min(listed.size(), listScroll + room); n++) {
                final int k = listed.get(n);
                Choice c = p.choices().get(k);
                boolean on = isPicked(p, k);
                String label = c.seat() != null ? "Player: " + c.label() : c.label();
                if (ordering && on) label = "(" + ordinal(picked.indexOf(k) + 1) + ") " + label;
                String shown = label;
                String asCard = cardOf(c);                                   // a card: pointing at its button shows it large
                // A long choice (a whole triggered ability) is written out in full on a taller button:
                // cut short, two different abilities can read exactly the same.
                if (new GlyphLayout(bold, shown).width > cw - 24 * s) {
                    GlyphLayout full = new GlyphLayout(bold, shown, LIGHT, cw - 24 * s, Align.left, true);
                    float th = Math.min(full.height, bold.getLineHeight() * 5), tall = th + 20 * s;
                    boolean hot = over(x, y, cw, tall);
                    ringed(x, y, cw, tall, 6 * s, on ? wash(CHOSEN, hot ? 0.46f : 0.36f) : hot ? BUTTON_HOT : BUTTON, on ? CHOSEN : null, 2.5f * s);
                    wrap(bold, shown, x + 12 * s, y + 9 * s, cw - 24 * s, th + 2 * s, LIGHT);
                    if (asCard != null) hits.add(new Hit(x, y, cw, tall, null, asCard, null));
                    hits.add(new Hit(x, y, cw, tall, () -> choose(link, p, List.of(k)), null, null));
                    y += tall + 5 * s;
                } else {
                    if (asCard != null) hits.add(new Hit(x, y, cw, bh, null, asCard, null));
                    button(x, y, cw, bh, shown, on, () -> choose(link, p, List.of(k)));
                    if (on && !ordering) {                                  // and says so, at the right-hand end
                        float tw = new GlyphLayout(smallBold, "Picked").width + 16 * s;
                        rr(x + cw - tw - 6 * s, y + 7 * s, tw, bh - 14 * s, 5 * s, CHOSEN);
                        line(smallBold, "Picked", x + cw - tw - 6 * s, y + (bh - smallBold.getCapHeight()) / 2f - 2 * s, tw, INK, Align.center);
                    }
                    y += bh + 5 * s;
                }
                if (y > bottom - 110 * s) break;
            }
            if (listed.size() > room) y += line(small, (listed.size() - room) + " more: scroll", x, y, cw, DIM, Align.left) + 4 * s;
            if (!single(p)) {
                boolean ok = ordering ? picked.size() == toPlace : picked.size() >= p.min() && picked.size() <= p.max();
                button(x, y, cw, bh, "Done", false, ok ? () -> link.respond(p.promptId(), new ArrayList<>(picked)) : null);
                y += bh + 5 * s;
            }
        }

        if (!g.stack().isEmpty()) {
            y += 6 * s;
            y += line(small, "STACK (top first)", x, y, cw, DIM, Align.left) + 2 * s;
            for (View.StackItem si : g.stack()) {
                if (y > bottom - 60 * s) break;
                y += wrap(small, si.text(), x, y, cw, 48 * s, LIGHT) + 2 * s;
            }
        }

        // Log: newest at the bottom, filling whatever room is left above the card view.
        y += 8 * s;
        fill(x, y, cw, 1, LINE);
        y += 6 * s;
        float ly = bottom;
        List<String> log = u.log();
        int[] who = logSeats(log, u.seatNames());
        float dot = 7 * s, indent = 14 * s;
        logTop = y; logBottom = bottom; logLeft = px;
        logScroll = holdLogPlace(log, logScroll);
        logScroll = Math.max(0, Math.min(logScroll, Math.max(0, log.size() - 3)));
        if (logScroll > 0) {                                    // looking at older lines: say so, and offer the way back
            float bh = 24 * s;
            button(x, bottom - bh, cw, bh, "Older actions shown. Back to newest", false, () -> logScroll = 0);
            ly = bottom - bh - 6 * s;
        }
        for (int i = log.size() - 1 - logScroll; i >= 0 && ly - y > small.getLineHeight() * 2; i--) {
            GlyphLayout gl = new GlyphLayout(small, log.get(i), logColor(log.get(i), u.seatNames()), cw - indent, Align.left, true);
            if (ly - gl.height - 4 * s < y) break;
            ly -= gl.height + 4 * s;
            if (who[i] >= 0) rr(x, ly + (small.getLineHeight() - dot) / 2f - 1 * s, dot, dot, dot / 2f, seatColor(who[i]));
            texts.add(new Text(small, gl, x + indent, ly));
        }
    }

    void button(float x, float y, float bw, float bh, String label, boolean on, Runnable click) {
        button(x, y, bw, bh, label, on, click, false);
    }

    /** @param primary the one button on a screen that moves things forward, drawn in the accent colour */
    void button(float x, float y, float bw, float bh, String label, boolean on, Runnable click, boolean primary) {
        boolean hot = click != null && over(x, y, bw, bh);
        // A ticked button is filled with the "chosen" green, not only outlined: it has to be plain at a glance.
        Color bg = click == null ? BUTTON_OFF : primary ? (hot ? SELECT_HOT : SELECT) : on ? wash(CHOSEN, hot ? 0.46f : 0.36f) : hot ? BUTTON_HOT : BUTTON;
        ringed(x, y, bw, bh, 6 * s, bg, on ? CHOSEN : null, 2.5f * s);
        boolean narrow = bw < 60 * s;                    // small square buttons: centre the label
        Color ink = click == null ? DIM : primary ? INK : LIGHT;
        line(bold, narrow ? label.trim() : label, narrow ? x : x + 12 * s, y + (bh - bold.getCapHeight()) / 2f - 2 * s,
                narrow ? bw : bw - 24 * s, ink, narrow ? Align.center : Align.left);
        hits.add(new Hit(x, y, bw, bh, click, null, null));
    }

    /** The whole card, large, next to the mouse: the only place card text has to be readable. */
    /**
     * What the large card cannot show, in a box under it (above it when there is no room below):
     * its state, where its size comes from, and its counters by name.
     */
    private void detailBox(float x, float y, float zw, float cardH, PermanentGroup pg, View.CardInfo ci, String live, String state) {
        List<String> lines = new ArrayList<>();
        List<String> size = pg == null ? List.of() : sizeLines(pg, ci);
        boolean sizeSaysNow = !size.isEmpty() && size.stream().anyMatch(l -> l.startsWith("Now "));
        String first = (pg != null && !live.isEmpty() && !live.equals(ci.stats()) && !sizeSaysNow ? "Now " + live + "   " : "") + state;
        if (!first.isBlank()) lines.add(first.trim());
        lines.addAll(size);
        if (lines.isEmpty()) return;
        float lh = smallBold.getLineHeight() + 3 * s, bh = lines.size() * lh + 12 * s;
        float by = y + cardH + 6 * s;
        if (by + bh > h - 4 * s) by = y - bh - 6 * s;
        if (by < 4 * s) return;
        rr(x, by, zw, bh, 8 * s, INK);
        float ly = by + 7 * s;
        for (String l : lines) {
            Color c = l.startsWith("Now ") && pg != null ? sizeColor(pg, ci, LIGHT) : l.startsWith("Printed") || l.startsWith("Other") ? DIM
                    : l.startsWith("Given: ") ? COUNTER_KEYWORD : l.startsWith("Chosen") || l.startsWith("Named card") ? SELECT : LIGHT;
            line(smallBold, l, x + 10 * s, ly, zw - 20 * s, c, Align.left);
            ly += lh;
        }
    }

    private void popup() {
        if (dragging) return;                                   // not while a hand card is being moved
        Hit hit = null;
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit t = hits.get(i);
            if (t.cardKey() != null && over(t.x(), t.y(), t.w(), t.h())) { hit = t; break; }
        }
        View.CardInfo ci = hit == null ? null : cardResolver.apply(hit.cardKey());
        if (ci == null) return;
        float zw = 250 * s, zh = (cardImages.enabled() ? 250 / CardImages.ASPECT + 30 : 340) * s, m = 14 * s;
        float x = hit.x() + hit.w() + m;
        if (x + zw > w - m) x = hit.x() - zw - m;
        if (x < m) x = m;
        float y = Math.max(m, Math.min(hit.y() + hit.h() / 2 - zh / 2, h - zh - m));
        if (screen == Screen.TABLE && pile == null && hit.group() == null && hit.y() - zh - m > 0) {          // a card in hand: open above it, not over its neighbours
            x = Math.max(m, Math.min(hit.x() + hit.w() / 2 - zw / 2, w - zw - m));
            y = hit.y() - zh - m;
        }
        PermanentGroup pg = hit.group();
        String live = pg != null && (pg.power() != 0 || pg.toughness() != 0) ? pg.power() + "/" + pg.toughness() : ci.stats();
        String state = pg == null ? "" : ((pg.count() > 1 ? pg.count() + " of these  " : "") + (pg.tapped() ? "tapped  " : "")
                + (pg.attacking() ? "attacking  " : "") + (pg.blocking() ? "blocking  " : "")
                + (pg.summoningSick() ? "summoning sick  " : "") + (pg.damage() > 0 ? pg.damage() + " damage" : "")).trim();
        com.badlogic.gdx.graphics.Texture pic = cardImages.get(hit.cardKey(), CardImages.Size.NORMAL);
        if (pic == null) pic = cardImages.enabled() ? cardImages.get(hit.cardKey(), CardImages.Size.SMALL) : null;   // a small picture while the large one loads
        rr(x - 1 * s, y + 5 * s, zw + 8 * s, zh + 6 * s, 14 * s, SHADE);      // soft shadow
        if (pic != null) {
            float ih = zw / CardImages.ASPECT;
            ringed(x, y, zw, ih, 10 * s, INK, INK, 3 * s);
            image(pic, x, y, zw, ih, 1f);
            // What the picture cannot show goes in a strip under it, not over it.
            detailBox(x, y, zw, ih, pg, ci, live, state);
            return;
        }
        if (pg != null && !sizeLines(pg, ci).isEmpty()) detailBox(x, y, zw, zh, pg, ci, "", "");
        ringed(x, y, zw, zh, 10 * s, tint(ci), INK, 3 * s);
        float ix = x + 10 * s, iw = zw - 20 * s, ty = y + 9 * s;
        float costW = ci.manaCost().isEmpty() ? 0 : ci.manaCost().length() * 12 * s + 10 * s;
        line(big, ci.name(), ix, ty, iw - costW, INK, Align.left);
        if (costW > 0) line(big, ci.manaCost(), ix, ty, iw, INK, Align.right);
        ty += big.getLineHeight() + 4 * s;
        ty += wrap(small, shortType(ci.typeLine()), ix, ty, iw, 40 * s, INK) + 6 * s;
        fill(ix, ty - 4 * s, iw, 1, INK);
        wrap(normal, ci.text(), ix, ty + 2 * s, iw, y + zh - ty - big.getLineHeight() - 14 * s, INK);
        if (!live.isEmpty()) line(big, live, ix, y + zh - big.getLineHeight() - 6 * s, iw, INK, Align.right);
        if (!state.isEmpty()) line(small, state, ix, y + zh - small.getLineHeight() - 8 * s, iw - 60 * s, INK, Align.left);
    }

    // ---- input ----------------------------------------------------------------------------------

    private void click() {
        focus = null;
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit t = hits.get(i);
            if (over(t.x(), t.y(), t.w(), t.h())) {
                if (t.click() != null) t.click().run();
                return;
            }
        }
    }

    private void key(int key) {
        if (focus == null && screen == Screen.TABLE && key == Input.Keys.Z
                && (Gdx.input.isKeyPressed(Input.Keys.CONTROL_LEFT) || Gdx.input.isKeyPressed(Input.Keys.CONTROL_RIGHT))) {
            SeatLink l = link;                                   // Ctrl+Z presses Undo whenever the table offers it
            View.Prompt p = l == null ? null : l.latest().prompt();
            if (p != null) for (int i = 0; i < p.choices().size(); i++) {
                if ("Undo".equals(p.choices().get(i).label())) { l.respond(p.promptId(), List.of(i)); break; }
            }
            return;
        }
        if (focus != null && focus.startsWith("number-") && key == Input.Keys.ENTER && numberSubmit != null) { numberSubmit.run(); return; }
        if (focus != null) {
            if (key == Input.Keys.ESCAPE || key == Input.Keys.ENTER) focus = null;
            else if (key == Input.Keys.V && (Gdx.input.isKeyPressed(Input.Keys.CONTROL_LEFT) || Gdx.input.isKeyPressed(Input.Keys.CONTROL_RIGHT))) {
                String clip = Gdx.app.getClipboard().getContents();
                if (clip != null) for (char c : clip.replaceAll("\\s+", " ").toCharArray()) typed(c);
            }
            return;
        }
        if (screen != Screen.TABLE) { if (key == Input.Keys.ESCAPE) menus.back(); return; }
        if (pile != null) { if (key == Input.Keys.ESCAPE || key == Input.Keys.SPACE || key == Input.Keys.ENTER) pile = null; return; }
        if (key == Input.Keys.TAB) { panelOpen = !panelOpen; return; }
        SeatLink link = this.link;
        if (link == null) { if (key == Input.Keys.ESCAPE) leaveTable(); return; }
        TableUpdate u = link == null ? null : testPrompt(link.latest());
        View.Prompt p = u == null ? null : u.prompt();
        if (p == null) return;
        List<Integer> listed = listed(u.game(), p);
        int n = -1;
        if (key == Input.Keys.SPACE || key == Input.Keys.ENTER) {
            if (!single(p)) {
                if (picked.size() >= p.min() && picked.size() <= p.max()) link.respond(p.promptId(), new ArrayList<>(picked));
                return;
            }
            n = 0;
        } else if (key == Input.Keys.ESCAPE) n = 1;
        else if (key >= Input.Keys.NUM_1 && key <= Input.Keys.NUM_9) n = key - Input.Keys.NUM_1;
        if (n >= 0 && n < listed.size()) choose(link, p, List.of(listed.get(n)));
    }

    // ---- automated check: play some moves, take a picture, quit -----------------------------------

    private void menuShot() {
        if (options.screenshotFile() == null || options.quickStart() != null || System.getenv("MULLIGAN_NET_TEST") != null) return;
        if (!services.ready()) { settleFrames = 0; return; }
        if (++settleFrames == 40) screenshotAndExit();
    }

    /** Saves what was drawn last frame. Automated checks only. */
    void savePicture(String file) {
        Pixmap pm = Pixmap.createFromFrameBuffer(0, 0, Gdx.graphics.getBackBufferWidth(), Gdx.graphics.getBackBufferHeight());
        PixmapIO.writePNG(Gdx.files.absolute(file), pm, 6, true);
        pm.dispose();
    }

    private void screenshotAndExit() {
        Pixmap pm = Pixmap.createFromFrameBuffer(0, 0, Gdx.graphics.getBackBufferWidth(), Gdx.graphics.getBackBufferHeight());
        PixmapIO.writePNG(Gdx.files.absolute(options.screenshotFile()), pm, 6, true);
        pm.dispose();
        Gdx.app.exit();
    }

    private void autoplay(SeatLink link, TableUpdate u, View.Prompt p) {
        if (options.autoplay() <= 0 && options.screenshotFile() == null) return;
        if (p != null && p.promptId() < 0) return;                           // a made-up test question: left to the scripted mouse
        long now = System.currentTimeMillis();
        if (System.getenv("MULLIGAN_TEST_CLOSE_POPUP") != null && !u.game().stack().isEmpty() && stackFrames >= 9)
            spotlightClosed = u.game().stack().get(0).id();                  // automated checks: as if the close button had been clicked
        if (System.getenv("MULLIGAN_SHOT_STACK") != null && options.screenshotFile() != null && !u.game().stack().isEmpty()
                && ++stackFrames == 12) { screenshotAndExit(); return; }       // picture of a spell on show
        if (System.getenv("MULLIGAN_SHOT_COMBAT") != null && options.screenshotFile() != null && !inCombat.isEmpty()
                && ++stackFrames == Integer.parseInt(System.getenv("MULLIGAN_SHOT_COMBAT"))) { screenshotAndExit(); return; }   // picture of combat arrows
        if (System.getenv("MULLIGAN_SHOT_ATTACH") != null && options.screenshotFile() != null && !tucked.isEmpty()
                && ++stackFrames == 14) { screenshotAndExit(); return; }       // picture of an Aura under its creature
        String shotTypes = System.getenv("MULLIGAN_SHOT_TYPE");             // automated checks: picture once permanents of all these types are out
        if (shotTypes != null && options.screenshotFile() != null) {
            boolean all = true;
            for (String want : shotTypes.split(",")) {
                boolean found = false;
                for (View.Player pl : u.game().players()) for (PermanentGroup pg : pl.battlefield()) {
                    View.CardInfo ci = link.card(pg.cardKey());
                    if (ci != null && ci.typeLine() != null && ci.typeLine().contains(want) && !tucked.contains(pg.groupId())) found = true;
                    if (want.equals("counters") && !pg.counters().isEmpty()) found = true;
                    if (want.equals("star") && ci != null && ci.stats().contains("*") && pg.power() >= 3) found = true;
                }
                all &= found;
            }
            if (all && ++stackFrames == 14) { screenshotAndExit(); return; }
        }
        String concedeAt = System.getenv("MULLIGAN_CONCEDE_AT");            // automated checks: concede after this many moves, then take the picture
        if (concedeAt != null) {
            if (conceded) { if (now - concedeAskedAt > 6000) screenshotAndExit(); return; }
            if (options.autoplay() - autoplayLeft >= Integer.parseInt(concedeAt)) { conceded = true; concedeAskedAt = now; link.concedeGame(); return; }
        }
        String attackFile = System.getenv("MULLIGAN_STOP_AT_ATTACK");       // automated checks: hand over to a scripted mouse
        if (attackFile != null && blockStopped) return;
        if (attackFile != null && p != null && p.text().startsWith("Attackers:")) {
            for (View.Choice c : p.choices()) {
                float[] at = c.groupId() == null ? null : groupCentres.get(c.groupId());
                if (at == null) continue;
                String where = (int) at[0] + " " + (int) at[1];
                for (View.Choice pc : p.choices()) {                 // and where to click the last player who can be attacked
                    float[] anchor = pc.seat() == null ? null : seatAnchors.get(pc.seat());
                    if (anchor != null) where = (int) at[0] + " " + (int) at[1] + " " + (int) (anchor[0] - 40 * s) + " " + (int) (anchor[1] + (anchor[1] < h / 2f ? -12 : 12) * s);
                }
                if (System.getenv("MULLIGAN_STOP_NEEDS_PLAYER") != null && where.split(" ").length < 4) continue;
                blockStopped = true;
                try { java.nio.file.Files.writeString(java.nio.file.Path.of(attackFile), where); } catch (java.io.IOException e) { /* test only */ }
                return;
            }
        }
        String stopFile = System.getenv("MULLIGAN_STOP_AT_BLOCK");          // automated checks: hand over to a scripted mouse
        if (stopFile != null && blockStopped) return;
        if (stopFile != null && p != null && p.kind() == View.PromptKind.DECLARE_BLOCKERS) {
            float[] mineAt = null, theirsAt = null;
            for (View.Choice c : p.choices()) {
                if (c.groupId() == null) continue;
                float[] at = groupCentres.get(c.groupId());
                if (at == null) continue;
                boolean attacker = false;
                for (PermanentGroup pg : inCombat) if (pg.groupId() == c.groupId() && pg.attacking()) attacker = true;
                if (attacker) theirsAt = at; else mineAt = at;
            }
            if (mineAt != null && theirsAt != null) {
                blockStopped = true;
                try { java.nio.file.Files.writeString(java.nio.file.Path.of(stopFile), (int) mineAt[0] + " " + (int) mineAt[1] + " " + (int) theirsAt[0] + " " + (int) theirsAt[1]); }
                catch (java.io.IOException e) { /* test only */ }
                return;
            }
        }
        boolean stop = autoplayLeft <= 0 || u.finished();
        if (stop && !rematched && System.getenv("MULLIGAN_REMATCH") != null) {       // leave mid-game, then start another
            rematched = true;
            leaveTable();
            quickPending = true;
            autoplayLeft = options.autoplay();
            return;
        }
        if (!stop && p != null && now - lastAuto > 120) {
            lastAuto = now;
            autoplayLeft--;
            List<Integer> cards = new ArrayList<>();
            for (int k = 0; k < p.choices().size(); k++) if (p.choices().get(k).objectId() != null) cards.add(k);
            List<Integer> answer = new ArrayList<>();
            if (System.getenv("MULLIGAN_SHOT_FLOAT") != null && p.kind() == View.PromptKind.PRIORITY && u.game().activeSeat() == mySeat && u.game().turn() >= 3) {
                // Automated checks: float mana from two lands, then take a picture of the table.
                int floating = 0, tap = -1;
                for (int n : u.game().players().get(mySeat).manaPool().values()) floating += n;
                for (int k = 0; k < p.choices().size(); k++) if (String.valueOf(p.choices().get(k).label()).startsWith("Tap for mana: ")) tap = k;
                if (floating >= 2 && options.screenshotFile() != null) { pictureAfterFrame = options.screenshotFile(); return; }
                if (floating >= 2) blockStopped = true;                       // no picture asked for: hand over to a scripted mouse
                if (blockStopped) return;
                if (tap >= 0) { link.respond(p.promptId(), List.of(tap)); return; }
            }
            if (System.getenv("MULLIGAN_AUTOPLAY_COPIES") != null) {
                // Automated checks: play lands, a Hare Apparent, Moonlit Meditation on it, then more Hares,
                // so that token copies of the enchanted Hare arrive.
                View.Player mine = u.game().players().get(mySeat);
                int hares = 0; boolean enchanted = false;
                for (PermanentGroup pg : mine.battlefield()) {
                    if (pg.name().equals("Moonlit Meditation")) enchanted = true;
                    if (pg.name().equals("Hare Apparent") && !pg.cardKey().startsWith("token:")) hares += pg.count();
                }
                int pick = -1;
                if (p.kind() == View.PromptKind.PRIORITY && u.game().stack().isEmpty() && u.game().activeSeat() == mySeat && u.game().phase().startsWith("MAIN")) {
                    int land = -1, aura = -1, hare = -1;
                    for (int k : cards) for (View.Card h : mine.hand()) if (h.id() == p.choices().get(k).objectId()) {
                        if (h.name().equals("Plains") || h.name().equals("Island")) land = k;
                        if (h.name().equals("Moonlit Meditation")) aura = k;
                        if (h.name().equals("Hare Apparent")) hare = k;
                    }
                    pick = land >= 0 ? land : aura >= 0 && hares > 0 && !enchanted ? aura : hare >= 0 && (enchanted || hares == 0 || aura < 0) ? hare : 0;
                } else if (p.text().contains("choose target")) {
                    for (int k = 0; k < p.choices().size() && pick < 0; k++) if (p.choices().get(k).groupId() != null) pick = k;
                }
                if (pick >= 0) answer.add(pick);
                else if (p.min() > 0 || single(p)) answer.add(0);
            } else if (single(p)) {
                boolean keep = p.choices().get(0).label().equals("Keep");
                answer.add(!keep && !cards.isEmpty() && rnd.nextInt(10) < 8 ? cards.get(rnd.nextInt(cards.size())) : 0);
            } else {
                for (int k = 0; k < p.min(); k++) answer.add(k);
            }
            link.respond(p.promptId(), answer);
            settleFrames = 0;
        }
        if (stop && pile == null && System.getenv("MULLIGAN_PILE") != null) {          // show the pile viewer in the picture
            for (View.Player pl : u.game().players()) if (!pl.graveyard().isEmpty()) { openPile("Graveyard", pl.graveyard()); break; }
        }
        if (stop && options.screenshotFile() != null && ++settleFrames == 30) screenshotAndExit();
    }
}
