package dev.mulligan.deckio;

import dev.mulligan.deckio.Deck.Entry;
import dev.mulligan.deckio.Deck.Section;

import java.util.List;

/**
 * Writes a deck as plain text with section headers, the form every deck site and
 * {@link DecklistParser} understand. This is the format of the files in the decks folder.
 */
public final class DecklistWriter {
    private DecklistWriter() {}

    public static String write(Deck deck) {
        StringBuilder sb = new StringBuilder();
        section(sb, "Commander", deck.section(Section.COMMANDER));
        section(sb, "Companion", deck.section(Section.COMPANION));
        section(sb, "Deck", deck.section(Section.MAIN));
        section(sb, "Sideboard", deck.section(Section.SIDEBOARD));
        section(sb, "Maybeboard", deck.section(Section.MAYBEBOARD));
        return sb.toString();
    }

    private static void section(StringBuilder sb, String header, List<Entry> entries) {
        if (entries.isEmpty()) return;
        if (sb.length() > 0) sb.append('\n');
        sb.append(header).append('\n');
        for (Entry e : entries) {
            sb.append(e.quantity()).append(' ').append(e.cardName());
            if (e.setCode() != null) {
                sb.append(" (").append(e.setCode()).append(')');
                if (e.collectorNumber() != null) sb.append(' ').append(e.collectorNumber());
            }
            sb.append('\n');
        }
    }
}
