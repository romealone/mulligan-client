package dev.mulligan.deckio;

import dev.mulligan.deckio.Deck.Entry;
import dev.mulligan.deckio.Deck.Section;

import java.util.List;

/** Dependency-free tests. Run with {@code gradle :deckio:check}. */
public final class SelfTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + what);
    }

    public static void main(String[] args) {
        mtgoStyle();
        arenaStyle();
        archidektStyle();
        oddities();
        sources();
        formats();
        forgeAndRoundTrip();
        System.out.println("deckio: " + checks + " checks passed");
    }

    private static void mtgoStyle() {
        Deck d = DecklistParser.parse("burn", """
                4 Lightning Bolt
                4 Chain Lightning
                16 Mountain

                3 Pyroblast
                SB: 2 Smash to Smithereens
                """);
        check(d.count(Section.MAIN) == 24, "mtgo main count");
        check(d.count(Section.SIDEBOARD) == 5, "blank line starts sideboard, SB: prefix works");
        check(d.warnings().isEmpty(), "no warnings");
    }

    private static void arenaStyle() {
        Deck d = DecklistParser.parse("arena", """
                About
                Name Izzet Thing

                Commander
                1 Niv-Mizzet, Parun (GRN) 192

                Deck
                4 Lightning Bolt (2X2) 117
                2 Fire // Ice (MH2) 290
                1 Lightning Bolt

                Sideboard
                2 Negate (ZNR) 71
                """);
        check(d.count(Section.COMMANDER) == 1, "arena commander");
        check(d.count(Section.MAIN) == 7, "arena main; blank lines do not switch section under headers");
        check(d.count(Section.SIDEBOARD) == 2, "arena sideboard");
        Entry bolt = d.section(Section.MAIN).get(0);
        check(bolt.cardName().equals("Lightning Bolt") && bolt.quantity() == 5, "duplicate lines merge");
        check("2X2".equals(bolt.setCode()) && "117".equals(bolt.collectorNumber()), "printing hint kept");
        check(d.section(Section.MAIN).get(1).cardName().equals("Fire // Ice"), "split card name kept");
        check(d.section(Section.COMMANDER).get(0).cardName().equals("Niv-Mizzet, Parun"), "comma names");
    }

    private static void archidektStyle() {
        Deck d = DecklistParser.parse("archidekt", """
                1x Atraxa, Praetors' Voice (2xm) 190 *F* [Commander{top}]
                1x Sol Ring (c21) 263 [Ramp] ^Have,#37d67a^
                1x Counterspell (cmr) 395 [Maybeboard{noDeck}{noPrice},Interaction]
                10x Forest (znr) 278 [Land]
                """);
        check(d.count(Section.COMMANDER) == 1, "archidekt commander category");
        check(d.section(Section.COMMANDER).get(0).cardName().equals("Atraxa, Praetors' Voice"), "foil marker stripped");
        check(d.count(Section.MAIN) == 11, "archidekt main");
        check(d.count(Section.MAYBEBOARD) == 1, "archidekt maybeboard");
        check(d.section(Section.MAIN).get(0).cardName().equals("Sol Ring"), "labels and categories stripped");
    }

    private static void oddities() {
        Deck d = DecklistParser.parse("odd", "// Sideboard\n2 Duress\n# note\nBrainstorm\n3 Wear / Tear\n");
        check(d.count(Section.SIDEBOARD) == 6, "comment header, missing quantity, single-slash split");
        check(d.entries().get(2).cardName().equals("Wear // Tear"), "split name normalized");
        check(DecklistParser.parse("empty", "\n\n").warnings().size() == 1, "empty deck warns");
        Deck crlf = DecklistParser.parse("crlf", "4 Ponder\r\n\r\n1 Flusterstorm\r\n");
        check(crlf.count(Section.MAIN) == 4 && crlf.count(Section.SIDEBOARD) == 1, "windows line endings");
    }

    private static void forgeAndRoundTrip() {
        Deck d = DecklistParser.parse("file name", "[metadata]\nName=Krenko Goblins\n[Commander]\n1 Krenko, Mob Boss|DDT\n[Main]\n30 Mountain|M21\n4 Goblin Guide\n[Sideboard]\n1 Shock\n");
        check(d.name().equals("Krenko Goblins"), "forge deck name from metadata");
        check(d.count(Section.COMMANDER) == 1 && d.section(Section.COMMANDER).get(0).cardName().equals("Krenko, Mob Boss"), "forge commander, printing suffix dropped");
        check(d.count(Section.MAIN) == 34 && d.count(Section.SIDEBOARD) == 1, "forge sections");

        Deck again = DecklistParser.parse(d.name(), DecklistWriter.write(d));
        check(again.entries().equals(d.entries()), "write then parse gives the same deck");
        Deck printing = DecklistParser.parse("p", "4 Lightning Bolt (2X2) 117\n");
        check(DecklistParser.parse("p", DecklistWriter.write(printing)).entries().equals(printing.entries()), "printing hints survive a round trip");
    }

    private static void sources() {
        DeckSource a = DeckSource.recognize("https://archidekt.com/decks/19345263/yurikoninjas_v3").orElseThrow();
        check(a.site() == DeckSource.Site.ARCHIDEKT && a.deckId().equals("19345263"), "archidekt id");
        check(a.fetchUrl().equals("https://archidekt.com/api/decks/19345263/"), "archidekt api url");
        DeckSource g = DeckSource.recognize("https://www.mtggoldfish.com/deck/7840407#paper").orElseThrow();
        check(g.site() == DeckSource.Site.MTGGOLDFISH && g.deckId().equals("7840407"), "goldfish id");
        DeckSource m = DeckSource.recognize("https://moxfield.com/decks/abc_123-XY").orElseThrow();
        check(m.method() == DeckSource.Method.PASTE_ONLY && m.fetchUrl() == null, "moxfield is paste only");
        check(DeckSource.recognize("4 Lightning Bolt").isEmpty(), "plain text is not a url");
    }

    private static void formats() {
        Deck sixty = DecklistParser.parse("d", "4 Lightning Bolt\n5 Chain Lightning\n51 Mountain\n");
        List<String> p = FormatRules.PAUPER.validate(sixty);
        check(p.size() == 1 && p.get(0).contains("Chain Lightning"), "copy limit, basics exempt");

        StringBuilder edh = new StringBuilder("Commander\n1 Krenko, Mob Boss\nDeck\n39 Mountain\n");
        for (int i = 0; i < 60; i++) edh.append("1 Card ").append(i).append('\n');
        Deck commander = DecklistParser.parse("edh", edh.toString());
        check(FormatRules.COMMANDER.validate(commander).isEmpty(), "legal commander shape");
        check(!FormatRules.COMMANDER.validate(sixty).isEmpty(), "sixty cards is not a commander deck");
        check(!FormatRules.CANADIAN_HIGHLANDER.validate(sixty).isEmpty(), "highlander is singleton and 100+");
    }
}
