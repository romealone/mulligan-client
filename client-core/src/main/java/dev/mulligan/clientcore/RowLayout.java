package dev.mulligan.clientcore;

/**
 * Lays out one row of card stacks (a player's creatures, lands, hand...) and reports which
 * slice of it is on screen.
 *
 * <p>Rules, in order: cards sit side by side with a gap; when they no longer fit they
 * overlap, down to a minimum visible strip; past that the row scrolls. The renderer draws
 * only {@code firstVisible..lastVisible}, so the cost of a frame depends on the width of the
 * screen and never on how many stacks exist.
 *
 * @param step         distance between the left edges of neighbouring cards
 * @param contentWidth total width of the row; larger than the viewport when it scrolls
 * @param maxScroll    largest valid scroll offset; 0 when everything fits
 * @param firstVisible index of the first card to draw, or 0 when the row is empty
 * @param lastVisible  index of the last card to draw, or -1 when the row is empty
 */
public record RowLayout(float step, float contentWidth, float maxScroll, int firstVisible, int lastVisible) {

    public static RowLayout compute(int items, float viewportWidth, float cardWidth, float gap,
                                    float minVisibleStrip, float scroll) {
        if (items <= 0) return new RowLayout(cardWidth + gap, 0f, 0f, 0, -1);

        float natural = cardWidth + gap;
        float step = natural;
        if (items > 1) {
            float fit = (viewportWidth - cardWidth) / (items - 1);
            step = Math.max(minVisibleStrip, Math.min(natural, fit));
        }
        float contentWidth = cardWidth + step * (items - 1);
        float maxScroll = Math.max(0f, contentWidth - viewportWidth);
        float s = Math.max(0f, Math.min(scroll, maxScroll));

        // Card i covers [i*step, i*step + cardWidth). Visible when it intersects [s, s+viewport).
        int first = (int) Math.max(0, Math.floor((s - cardWidth) / step) + 1);
        int last = (int) Math.min(items - 1, Math.ceil((s + viewportWidth) / step) - 1);
        return new RowLayout(step, contentWidth, maxScroll, first, last);
    }

    /** X position of a card's left edge on screen for a given scroll offset. */
    public float x(int index, float scroll) {
        return index * step - Math.max(0f, Math.min(scroll, maxScroll));
    }

    public int visibleCount() {
        return lastVisible - firstVisible + 1;
    }
}
