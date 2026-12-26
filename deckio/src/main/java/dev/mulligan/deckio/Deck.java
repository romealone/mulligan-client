package dev.mulligan.deckio;

import java.util.List;

/** A parsed decklist. Card names are as written by the source; resolution happens later. */
public record Deck(String name, List<Entry> entries, List<String> warnings) {

    public enum Section { MAIN, SIDEBOARD, COMMANDER, COMPANION, MAYBEBOARD }

    /**
     * @param setCode         printing hint such as "2X2", or null
     * @param collectorNumber printing hint such as "117", or null
     */
    public record Entry(int quantity, String cardName, Section section,
                        String setCode, String collectorNumber) {}

    public Deck {
        entries = List.copyOf(entries);
        warnings = List.copyOf(warnings);
    }

    public int count(Section section) {
        return entries.stream().filter(e -> e.section() == section).mapToInt(Entry::quantity).sum();
    }

    public List<Entry> section(Section section) {
        return entries.stream().filter(e -> e.section() == section).toList();
    }
}
