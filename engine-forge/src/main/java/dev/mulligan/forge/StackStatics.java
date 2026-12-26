package dev.mulligan.forge;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityLayer;
import forge.game.staticability.StaticAbilityMode;
import forge.game.zone.ZoneType;

import java.util.concurrent.atomic.AtomicLong;

/**
 * A cheap question asked before an expensive one.
 *
 * <p>While something like Zinnia, Valley's Voice is out ("creature spells you cast have offspring"),
 * Forge works out what each card could be cast as by pretending it is on the stack and running
 * every static ability in the game over it, twice. The AI asks that of every card in every hand,
 * graveyard and exile it can see, each time it gets to act; with full graveyards a turn then
 * takes minutes and the game looks frozen.
 *
 * <p>Most of those cards cannot be reached by the ability at all: it speaks of spells "you" cast
 * and they belong to somebody else, or it speaks of creatures and they are not. This class answers
 * "could any such ability reach this card?" by reading the ability's own description of what it
 * affects. Whenever it is not sure, it says yes and Forge does the full work as before.
 */
public final class StackStatics {
    /** Checking mode for the lab: do the full work anyway and report any card this class would have wrongly skipped. */
    public static final boolean VERIFY = System.getenv("MULLIGAN_VERIFY_STACK") != null;
    public static final AtomicLong skipped = new AtomicLong(), kept = new AtomicLong(), misses = new AtomicLong();

    private StackStatics() {}

    static {
        if (VERIFY) Runtime.getRuntime().addShutdownHook(new Thread(() -> System.err.println("STACK FILTER TOTAL: full work kept for "
                + kept.get() + " cards, skipped for " + skipped.get() + ", wrongly skipped " + misses.get())));
    }

    public static boolean mayReach(Game game, Card source, Player activator) {
        try {
            for (final Card host : game.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
                for (final StaticAbility st : host.getStaticAbilities()) {
                    if (!st.getLayers().contains(StaticAbilityLayer.ABILITIES)) continue;
                    if (!ZoneType.listValueOf(st.getParamOrDefault("AffectedZone", ZoneType.Battlefield.toString())).contains(ZoneType.Stack)) continue;
                    if (!st.checkConditions(StaticAbilityMode.Continuous)) continue;
                    if (couldAffect(st, host, source, activator)) return true;
                }
            }
            return false;
        } catch (RuntimeException e) {
            return true;                       // not sure: let Forge do the full work
        }
    }

    private static final java.util.Set<String> TYPES = java.util.Set.of("Creature", "Artifact", "Enchantment", "Instant", "Sorcery", "Planeswalker", "Land");

    /**
     * The description is a list of alternatives ("Instant.YouCtrl,Sorcery.YouCtrl"); each is a kind of card
     * followed by conditions joined with "+". Only words understood here can rule a card out:
     * the main card types, and the words that tie the spell to the ability's controller. Every
     * other word is taken as possibly true.
     */
    private static boolean couldAffect(StaticAbility st, Card host, Card source, Player activator) {
        if (st.hasParam("AffectedDefined") || !st.hasParam("Affected")) return true;
        Player controller = host.getController();
        if (controller == null) return true;
        // On the stack the spell would be cast, and so controlled, by the player now looking at it.
        boolean castByYou = controller.equals(activator);
        boolean yours = castByYou || controller.equals(source.getOwner()) || controller.equals(source.getController());
        // A card's type on the stack is its type anywhere only for a plain single-faced card.
        boolean oneFace = source.getRules() != null && source.getRules().getOtherPart() == null && !source.isFaceDown();
        for (String alternative : st.getParam("Affected").split(",")) {
            String[] parts = alternative.trim().split("[.+]");
            boolean possible = true;
            for (int i = 0; i < parts.length && possible; i++) {
                String word = parts[i].trim();
                if (word.equals("wasCastByYou") || word.startsWith("wasCastFromYour")) possible = castByYou;
                else if (word.equals("YouCtrl") || word.equals("YouOwn")) possible = yours;
                else if (oneFace && TYPES.contains(word)) possible = source.getType().hasStringType(word);
                else if (oneFace && word.startsWith("non") && TYPES.contains(word.substring(3))) possible = !source.getType().hasStringType(word.substring(3));
            }
            if (possible) return true;
        }
        return false;
    }

    /** Checking mode: what the full work found for a card this class had judged. */
    public static void verified(Card source, boolean saidMayReach, int found) {
        if (saidMayReach) { kept.incrementAndGet(); return; }
        skipped.incrementAndGet();
        if (found > 0) {
            misses.incrementAndGet();
            System.err.println("STACK FILTER MISS: " + source + " would have lost " + found + " way(s) to be cast");
        }
    }
}
