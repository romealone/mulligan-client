package dev.mulligan.forge;

import dev.mulligan.deckio.Deck;
import dev.mulligan.deckio.DecklistParser;
import dev.mulligan.deckio.Deck.Entry;
import dev.mulligan.deckio.Deck.Section;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Reads every preconstructed deck that ships with the engine the way the app does and reports
 * how many can be played as they are: the right size, a commander where one is needed, and
 * every card known to the engine. {@code PreconsCheck <forgeDir> <dataDir>}
 */
public final class PreconsCheck {
    public static void main(String[] args) throws Exception {
        Path forgeDir = Path.of(args[0]);
        ForgeBoot.boot(forgeDir, Path.of(args[1]));
        int bad = 0;
        for (String folder : new String[]{"commanderprecons", "precons"}) {
            Map<String, Integer> sizes = new TreeMap<>();
            int files = 0, good = 0, withUnknown = 0;
            List<String> examples = new ArrayList<>();
            try (Stream<Path> s = Files.list(forgeDir.resolve("res").resolve("quest").resolve(folder))) {
                for (Path f : (Iterable<Path>) s.sorted()::iterator) {
                    if (!f.toString().endsWith(".dck")) continue;
                    files++;
                    Deck d = DecklistParser.parse(f.getFileName().toString().replaceFirst("\\.dck$", ""), Files.readString(f));
                    int main = d.count(Section.MAIN), cmd = d.count(Section.COMMANDER), unknown = 0;
                    for (Entry e : d.entries()) if (forge.model.FModel.getMagicDb().getCommonCards().getCard(e.cardName()) == null) unknown++;
                    String shape = folder.startsWith("commander") ? (cmd + " commander + " + main) : (main >= 60 ? "60 or more" : main >= 40 ? "40 to 59" : "under 40");
                    sizes.merge(shape, 1, Integer::sum);
                    if (unknown > 0) { withUnknown++; if (examples.size() < 4) examples.add(d.name() + " (" + unknown + " unknown)"); }
                    boolean ok = unknown == 0 && (folder.startsWith("commander") ? cmd >= 1 && cmd + main == 100 : main >= 40);
                    if (ok) good++;
                }
            }
            System.out.println(folder + ": " + files + " files, playable as they are: " + good + ", with unknown cards: " + withUnknown + " " + examples);
            System.out.println("  shapes: " + sizes);
            if (good < files * 0.9) bad++;
        }
        System.out.println(bad == 0 ? "PRECONS CHECK PASSED" : "PRECONS CHECK FAILED");
        System.exit(bad);
    }
}
