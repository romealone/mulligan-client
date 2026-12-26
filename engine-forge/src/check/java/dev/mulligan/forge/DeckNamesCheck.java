package dev.mulligan.forge;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Loads deck files into the engine and reports any card it does not know. {@code DeckNamesCheck <forgeDir> <dataDir> <deck>...} */
public final class DeckNamesCheck {
    public static void main(String[] args) throws Exception {
        ForgeBoot.boot(Path.of(args[0]), Path.of(args[1]));
        boolean ok = true;
        for (int i = 2; i < args.length; i++) {
            List<String> warnings = new ArrayList<>();
            forge.deck.Deck d = ForgeTable.toForgeDeck(args[i], ForgeTable.readDeck(Path.of(args[i])), warnings);
            int commander = d.get(forge.deck.DeckSection.Commander) == null ? 0 : d.get(forge.deck.DeckSection.Commander).countAll();
            System.out.println("DECK " + Path.of(args[i]).getFileName() + ": main " + d.getMain().countAll() + ", commander " + commander + (warnings.isEmpty() ? "" : "  PROBLEMS " + warnings));
            ok &= warnings.isEmpty();
        }
        System.exit(ok ? 0 : 1);
    }
}
