package dev.mulligan.engineapi;

import dev.mulligan.protocol.View.PermanentGroup;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Collapses permanents that look and behave the same into one group with a count.
 *
 * <p>This is what keeps the network and the renderer cheap when someone goes wide: 4,000
 * identical untapped Saproling tokens are one group, one message entry and one drawn card
 * with a "x4000" badge. If 1,500 of them attack, there are briefly two groups. Cost is one
 * pass over the battlefield; output size depends on variety, not on quantity.
 *
 * <p>Permanents that are attached to something, or have things attached, are never merged,
 * because their relationships need to be drawn individually.
 */
public final class PermanentGrouper {
    private PermanentGrouper() {}

    /** How many member ids to include per group so clients can pick individuals. */
    public static final int SAMPLE_IDS = 8;

    /**
     * Flat state of one permanent, as read from the engine.
     *
     * @param attackSeat     seat of the player this permanent is attacking, or -1
     * @param attackTargetId id of the permanent it is attacking, or 0
     * @param blockingId     id of the attacker it is blocking, or 0
     */
    public record PermanentState(long id, int controllerSeat, String cardKey, String name,
                                 boolean token, boolean tapped, boolean summoningSick,
                                 boolean attacking, boolean blocking,
                                 int power, int toughness, int damage,
                                 Map<String, Integer> counters, boolean hasAttachmentLinks,
                                 int attackSeat, long attackTargetId, long blockingId) {

        /** A permanent that is not in combat. */
        public PermanentState(long id, int controllerSeat, String cardKey, String name,
                              boolean token, boolean tapped, boolean summoningSick,
                              boolean attacking, boolean blocking,
                              int power, int toughness, int damage,
                              Map<String, Integer> counters, boolean hasAttachmentLinks) {
            this(id, controllerSeat, cardKey, name, token, tapped, summoningSick, attacking, blocking,
                    power, toughness, damage, counters, hasAttachmentLinks, -1, 0, 0);
        }
    }

    private record Key(int controllerSeat, String cardKey, String name, boolean token,
                       boolean tapped, boolean summoningSick, boolean attacking, boolean blocking,
                       int power, int toughness, int damage, Map<String, Integer> counters,
                       long uniqueId, int attackSeat, long attackTargetId, long blockingId) {}

    private static final class Bucket {
        final PermanentState first;
        long count;
        final List<Long> samples = new ArrayList<>(SAMPLE_IDS);
        Bucket(PermanentState first) { this.first = first; }
    }

    /**
     * Groups in first-seen order. Creatures attacking different players, or blocking
     * different attackers, land in different groups. The combat fields of the result carry
     * permanent ids as given; the caller turns them into group ids once every player's
     * permanents have been grouped.
     *
     * <p>Groups in first-seen order. The group id is the id of the first member, which stays
     * stable while that permanent keeps its state.
     */
    public static List<PermanentGroup> group(Iterable<PermanentState> permanents) {
        return group(permanents, null);
    }

    /**
     * As {@link #group(Iterable)}, and also records which group each permanent landed in.
     * Prompts use this to say "these members of that stack may be chosen".
     *
     * @param idToGroup filled with permanent id to group id; may be null. Only pass a map
     *                  when the board is within the object budget, since it holds one entry
     *                  per permanent.
     */
    public static List<PermanentGroup> group(Iterable<PermanentState> permanents, Map<Long, Long> idToGroup) {
        Map<Key, Bucket> buckets = new LinkedHashMap<>();
        for (PermanentState p : permanents) {
            Key key = new Key(p.controllerSeat(), p.cardKey(), p.name(), p.token(), p.tapped(),
                    p.summoningSick(), p.attacking(), p.blocking(), p.power(), p.toughness(),
                    p.damage(), p.counters(), p.hasAttachmentLinks() ? p.id() : -1L,
                    p.attackSeat(), p.attackTargetId(), p.blockingId());
            Bucket b = buckets.computeIfAbsent(key, k -> new Bucket(p));
            b.count++;
            if (b.samples.size() < SAMPLE_IDS) b.samples.add(p.id());
            if (idToGroup != null) idToGroup.put(p.id(), b.first.id());
        }
        List<PermanentGroup> out = new ArrayList<>(buckets.size());
        for (Bucket b : buckets.values()) {
            PermanentState f = b.first;
            out.add(new PermanentGroup(f.id(), f.controllerSeat(), f.cardKey(), f.name(), f.token(),
                    f.tapped(), f.summoningSick(), f.attacking(), f.blocking(),
                    f.power(), f.toughness(), f.damage(), Map.copyOf(f.counters()),
                    b.count, List.copyOf(b.samples),
                    f.attackSeat(), f.attackTargetId(), f.blockingId()));
        }
        return out;
    }
}
