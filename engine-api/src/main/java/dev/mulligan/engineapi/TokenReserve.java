package dev.mulligan.engineapi;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The "placeholder token": holds the tokens that did not fit under the {@link ObjectBudget}.
 *
 * <p>When an effect makes more tokens than the budget allows, the engine gets as many real
 * tokens as fit and the remainder is deposited here as a plain number per player and token
 * kind. The table sees it as one extra stack: "Saproling, +999,995,000 in reserve".
 *
 * <p>The reserve lives beside the engine, not inside it. A single engine object standing for
 * N creatures would be wrong in every interaction: one blocker would stop all of it and one
 * removal spell would kill all of it. Instead the rules are:
 * <ul>
 *   <li><b>Refill.</b> When real tokens of that kind leave one at a time (die in combat, are
 *       sacrificed, get targeted), the host calls {@link #withdraw} and puts that many back
 *       from the reserve, without enter-the-battlefield triggers.</li>
 *   <li><b>Mass removal.</b> When one effect removes every real token of that kind a player
 *       controls, the reserve of that kind goes with them ({@link #clear}), without
 *       leaves-the-battlefield triggers.</li>
 *   <li><b>Not on the battlefield.</b> Reserved tokens do not attack, block or count for
 *       "number of creatures you control" until they are refilled in.</li>
 * </ul>
 *
 * <p>Not thread safe: owned by the match thread.
 */
public final class TokenReserve {

    private record Key(int seat, String tokenKey) {}

    /** One reserve stack as shown to players. */
    public record Entry(int seat, String tokenKey, long count) {}

    private final Map<Key, Long> held = new HashMap<>();

    /** Adds overflow to the reserve. Saturates instead of wrapping. */
    public void deposit(int seat, String tokenKey, long overflow) {
        if (overflow <= 0) return;
        held.merge(new Key(seat, tokenKey), overflow, ObjectBudget::saturatingAdd);
    }

    /**
     * Takes tokens out of the reserve to replace real ones that left.
     *
     * @param room how many more real tokens the budget allows right now
     * @return how many real tokens the host should create; never more than {@code room}
     */
    public int withdraw(int seat, String tokenKey, int room) {
        if (room <= 0) return 0;
        Key key = new Key(seat, tokenKey);
        long have = held.getOrDefault(key, 0L);
        int take = (int) Math.min(have, room);
        if (take == 0) return 0;
        if (have == take) held.remove(key); else held.put(key, have - take);
        return take;
    }

    /** Mass removal: empties one reserve stack and returns how many were in it. */
    public long clear(int seat, String tokenKey) {
        Long had = held.remove(new Key(seat, tokenKey));
        return had == null ? 0L : had;
    }

    public long held(int seat, String tokenKey) {
        return held.getOrDefault(new Key(seat, tokenKey), 0L);
    }

    /** Everything in reserve, for building views. Order is by seat, then token kind. */
    public List<Entry> entries() {
        return held.entrySet().stream()
                .map(e -> new Entry(e.getKey().seat(), e.getKey().tokenKey(), e.getValue()))
                .sorted((a, b) -> a.seat() != b.seat()
                        ? Integer.compare(a.seat(), b.seat())
                        : a.tokenKey().compareTo(b.tokenKey()))
                .toList();
    }
}
