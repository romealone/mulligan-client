package dev.mulligan.engineapi;

/**
 * Hard ceiling on how many game objects a match may hold.
 *
 * <p>A rules engine that tracks every permanent individually cannot hold a billion tokens:
 * each one costs memory and is visited by state-based checks. So the host decides how many
 * objects an effect is allowed to create before the engine creates them. Past the limit the
 * effect is truncated, the table is told, and the game goes on. Nothing crashes.
 *
 * <p>The engine adapter must call {@link #grant} at every point where an effect creates a
 * variable number of objects (tokens, copies, counters-as-objects).
 *
 * @param perPlayer limit on permanents one player may control
 * @param perGame   limit on permanents across the whole table
 */
public record ObjectBudget(int perPlayer, int perGame) {

    /**
     * Default for desktop hosts. From the Milestone 0 stress test: at 1,000 permanents per
     * player the engine needed about 0.4 s per priority pass. See docs/M0-FINDINGS.md.
     */
    public static final ObjectBudget DESKTOP = new ObjectBudget(250, 1_000);

    /** Default when the host is a handheld such as a Steam Deck. Not yet measured there. */
    public static final ObjectBudget HANDHELD = new ObjectBudget(150, 600);

    public ObjectBudget {
        if (perPlayer < 1 || perGame < perPlayer) throw new IllegalArgumentException("bad budget");
    }

    /**
     * @param requested          how many objects the effect wants to create; may be huge or negative
     * @param playerCurrentCount permanents the receiving player controls now
     * @param gameCurrentCount   permanents on the whole battlefield now
     * @return how many may actually be created, from 0 to {@code requested}
     */
    public int grant(long requested, int playerCurrentCount, int gameCurrentCount) {
        if (requested <= 0) return 0;
        long roomPlayer = Math.max(0L, (long) perPlayer - playerCurrentCount);
        long roomGame = Math.max(0L, (long) perGame - gameCurrentCount);
        return (int) Math.min(requested, Math.min(roomPlayer, roomGame));
    }

    /** Adds without wrapping, for life totals and counters that combos push toward infinity. */
    public static long saturatingAdd(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0) return a > 0 ? Long.MAX_VALUE : Long.MIN_VALUE;
        return r;
    }
}
