package dev.mulligan.deckio;

import dev.mulligan.deckio.Deck.Entry;
import dev.mulligan.deckio.Deck.Section;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deck construction rules for a format: sizes and copy limits.
 *
 * <p>This covers the shape of a deck only. Which cards are legal (sets, ban lists, rarity
 * for Pauper, colour identity for Commander, points for Highlander) needs card data and is
 * checked against the card database on the host. Formats are data: new ones are added as
 * definitions, not as code. The presets below are placeholders until they move to
 * {@code formats/*.toml}.
 *
 * @param maxMain          0 means no upper limit
 * @param commanderCount   0 for formats without a commander; main + commanders must equal minMain
 */
public record FormatRules(String id, String displayName, int minMain, int maxMain,
                          int maxCopies, int maxSideboard, int commanderCount, int maxCommanders) {

    public static final FormatRules STANDARD = new FormatRules("standard", "Standard", 60, 0, 4, 15, 0, 0);
    public static final FormatRules PAUPER = new FormatRules("pauper", "Pauper", 60, 0, 4, 15, 0, 0);
    public static final FormatRules MODERN = new FormatRules("modern", "Modern", 60, 0, 4, 15, 0, 0);
    public static final FormatRules COMMANDER = new FormatRules("commander", "Commander", 100, 100, 1, 0, 1, 2);
    public static final FormatRules CANADIAN_HIGHLANDER =
            new FormatRules("canlander", "Canadian Highlander", 100, 0, 1, 0, 0, 0);

    public static final FormatRules EUROPEAN_HIGHLANDER =
            new FormatRules("eurolander", "European Highlander", 100, 0, 1, 0, 0, 0);

    /**
     * Dandan (Forgetful Fish): one 80-card list shared by both players. The list is fixed by
     * convention rather than by copy limits, so copies are not capped here.
     */
    public static final FormatRules DANDAN = new FormatRules("dandan", "Dandan", 80, 80, 80, 0, 0, 0);

    public static final List<FormatRules> PRESETS = List.of(STANDARD, PAUPER, MODERN, COMMANDER,
            CANADIAN_HIGHLANDER, EUROPEAN_HIGHLANDER, DANDAN);

    private static final Set<String> BASICS = Set.of(
            "plains", "island", "swamp", "mountain", "forest", "wastes",
            "snow-covered plains", "snow-covered island", "snow-covered swamp",
            "snow-covered mountain", "snow-covered forest", "snow-covered wastes");

    /** Returns a list of problems; empty means the deck has a legal shape for this format. */
    public List<String> validate(Deck deck) {
        List<String> problems = new ArrayList<>();
        int main = deck.count(Section.MAIN);
        int commanders = deck.count(Section.COMMANDER);
        int side = deck.count(Section.SIDEBOARD);

        if (commanderCount > 0) {
            if (commanders < commanderCount || commanders > maxCommanders) {
                problems.add(displayName + " needs " + commanderCount
                        + (maxCommanders > commanderCount ? " to " + maxCommanders : "")
                        + " commander(s); found " + commanders + ".");
            }
            if (main + commanders != minMain) {
                problems.add(displayName + " decks are exactly " + minMain
                        + " cards including the commander; found " + (main + commanders) + ".");
            }
        } else {
            if (main < minMain) problems.add("Main deck has " + main + " cards; minimum is " + minMain + ".");
            if (maxMain > 0 && main > maxMain) problems.add("Main deck has " + main + " cards; maximum is " + maxMain + ".");
        }
        if (side > maxSideboard) problems.add("Sideboard has " + side + " cards; maximum is " + maxSideboard + ".");

        // Copy limits count across main, sideboard and commander together.
        // TODO(M2): cards whose text allows any number of copies need a card-database flag.
        Map<String, Integer> copies = new HashMap<>();
        Map<String, String> display = new HashMap<>();
        for (Entry e : deck.entries()) {
            if (e.section() == Section.MAYBEBOARD) continue;
            String key = e.cardName().toLowerCase(Locale.ROOT);
            if (BASICS.contains(key)) continue;
            copies.merge(key, e.quantity(), Integer::sum);
            display.putIfAbsent(key, e.cardName());
        }
        copies.entrySet().stream()
                .filter(en -> en.getValue() > maxCopies)
                .sorted(Map.Entry.comparingByKey())
                .forEach(en -> problems.add(en.getValue() + " copies of " + display.get(en.getKey())
                        + "; maximum is " + maxCopies + "."));
        return problems;
    }
}
