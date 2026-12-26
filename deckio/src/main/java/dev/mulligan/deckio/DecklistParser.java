package dev.mulligan.deckio;

import dev.mulligan.deckio.Deck.Entry;
import dev.mulligan.deckio.Deck.Section;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses the plain-text decklist dialects that deck sites export.
 *
 * <p>Pasted text is the import path that always works, because every deck site has a text
 * export. Handled here:
 * <ul>
 *   <li>MTGO style: {@code 4 Lightning Bolt}, a blank line, then the sideboard</li>
 *   <li>Arena style: {@code Deck} / {@code Sideboard} / {@code Commander} / {@code Companion}
 *       headers and {@code 4 Lightning Bolt (2X2) 117}</li>
 *   <li>{@code SB: 2 Pyroblast}, {@code 4x Lightning Bolt}, {@code // Sideboard} headers</li>
 *   <li>Archidekt text export: {@code 1x Sol Ring (c21) 263 *F* [Ramp] ^Have,#37d67a^}</li>
 *   <li>Forge {@code .dck} files: {@code [Main]} / {@code [Commander]} / {@code [Sideboard]}
 *       sections and {@code 4 Lightning Bolt|M10}</li>
 * </ul>
 */
public final class DecklistParser {
    private DecklistParser() {}

    private static final Pattern QTY = Pattern.compile("^(\\d{1,4})\\s*[xX]?\\s+(.+)$");
    private static final Pattern LABELS = Pattern.compile("\\s*\\^[^^]*\\^\\s*$");
    private static final Pattern CATEGORIES = Pattern.compile("\\s*\\[([^\\]]*)]\\s*$");
    private static final Pattern FINISH = Pattern.compile("\\s*\\*[A-Za-z]+\\*");
    private static final Pattern PRINTING = Pattern.compile("\\s+\\(([A-Za-z0-9]{2,6})\\)(?:\\s+(\\S+))?\\s*$");

    public static Deck parse(String name, String text) {
        // Keyed by section + card name so repeated lines merge and order is preserved.
        Map<String, Entry> merged = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        Section current = Section.MAIN;
        boolean explicitHeaders = false;
        boolean seenMain = false;
        boolean blankSinceCard = false;
        boolean skipNextLine = false;
        boolean skipSection = false;
        String deckName = name;

        int lineNo = 0;
        for (String raw : text.split("\\R", -1)) {
            lineNo++;
            String line = raw.strip();

            if (line.isEmpty()) {
                if (seenMain) blankSinceCard = true;
                continue;
            }
            if (skipNextLine) {            // the "Name My Deck" line after Arena's "About"
                skipNextLine = false;
                continue;
            }

            // Forge .dck: bracketed section names; [metadata] holds Name=... and is not cards.
            if (line.startsWith("[") && line.endsWith("]")) {
                String sec = line.substring(1, line.length() - 1).strip().toLowerCase(Locale.ROOT);
                Section mapped = headerSection(sec);
                skipSection = mapped == null;
                if (mapped != null) current = mapped;
                explicitHeaders = true;
                blankSinceCard = false;
                continue;
            }
            if (skipSection) {
                if (line.regionMatches(true, 0, "Name=", 0, 5) && line.length() > 5) deckName = line.substring(5).strip();
                continue;
            }
            int bar = line.indexOf('|');
            if (bar > 0) line = line.substring(0, bar).strip();          // Forge printing suffix

            Section header = headerSection(line);
            if (header != null) {
                current = header;
                explicitHeaders = true;
                blankSinceCard = false;
                continue;
            }
            if (line.equalsIgnoreCase("About")) {
                skipNextLine = true;
                continue;
            }
            if (line.startsWith("//") || line.startsWith("#")) continue;

            // MTGO convention: without headers, a blank line starts the sideboard.
            if (blankSinceCard && !explicitHeaders && current == Section.MAIN) {
                current = Section.SIDEBOARD;
            }
            blankSinceCard = false;

            Section section = current;
            if (line.regionMatches(true, 0, "SB:", 0, 3)) {
                section = Section.SIDEBOARD;
                line = line.substring(3).strip();
            }

            int qty = 1;
            String rest = line;
            Matcher q = QTY.matcher(line);
            if (q.matches()) {
                qty = Integer.parseInt(q.group(1));
                rest = q.group(2);
            }
            if (qty == 0) continue;

            rest = LABELS.matcher(rest).replaceFirst("");
            Matcher cat = CATEGORIES.matcher(rest);
            if (cat.find()) {
                Section fromCategory = categorySection(cat.group(1));
                if (fromCategory != null) section = fromCategory;
                rest = rest.substring(0, cat.start());
            }
            rest = FINISH.matcher(rest).replaceAll("");

            String setCode = null;
            String number = null;
            Matcher p = PRINTING.matcher(rest);
            if (p.find()) {
                setCode = p.group(1).toUpperCase(Locale.ROOT);
                number = p.group(2);
                rest = rest.substring(0, p.start());
            }

            String cardName = normalizeName(rest);
            if (cardName.isEmpty()) {
                warnings.add("Line " + lineNo + ": could not read a card name from \"" + raw.strip() + "\"");
                continue;
            }
            if (section == Section.MAIN) seenMain = true;

            String key = section + "|" + cardName.toLowerCase(Locale.ROOT);
            Entry prev = merged.get(key);
            if (prev == null) {
                merged.put(key, new Entry(qty, cardName, section, setCode, number));
            } else {
                merged.put(key, new Entry(prev.quantity() + qty, prev.cardName(), section,
                        prev.setCode(), prev.collectorNumber()));
            }
        }

        if (merged.isEmpty()) warnings.add("No cards found.");
        return new Deck(deckName, new ArrayList<>(merged.values()), warnings);
    }

    private static Section headerSection(String line) {
        String h = line.toLowerCase(Locale.ROOT);
        if (h.startsWith("//")) h = h.substring(2).strip();
        if (h.endsWith(":")) h = h.substring(0, h.length() - 1).strip();
        return switch (h) {
            case "deck", "main", "mainboard", "main deck", "maindeck" -> Section.MAIN;
            case "sideboard", "side", "sb" -> Section.SIDEBOARD;
            case "commander", "commanders" -> Section.COMMANDER;
            case "companion" -> Section.COMPANION;
            case "maybeboard", "considering" -> Section.MAYBEBOARD;
            default -> null;
        };
    }

    /** Archidekt puts board membership in categories, for example {@code [Commander{top}]}. */
    private static Section categorySection(String categories) {
        for (String c : categories.split(",")) {
            String name = c.replaceAll("\\{[^}]*}", "").strip().toLowerCase(Locale.ROOT);
            switch (name) {
                case "commander": return Section.COMMANDER;
                case "sideboard": return Section.SIDEBOARD;
                case "maybeboard": return Section.MAYBEBOARD;
                case "companion": return Section.COMPANION;
                default: break;
            }
        }
        return null;
    }

    /** Canonical form for split and double-faced names is {@code Front // Back}. */
    static String normalizeName(String name) {
        String n = name.strip().replaceAll("\\s+", " ");
        n = n.replaceAll("\\s*/{1,3}\\s*", " // ");
        return n;
    }
}
