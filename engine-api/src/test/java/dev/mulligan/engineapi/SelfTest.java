package dev.mulligan.engineapi;

import dev.mulligan.engineapi.PermanentGrouper.PermanentState;
import dev.mulligan.protocol.View.PermanentGroup;

import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Dependency-free tests. Run with {@code gradle :engine-api:check}. */
public final class SelfTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + what);
    }

    public static void main(String[] args) {
        budget();
        grouping();
        hugeBoard();
        reserve();
        System.out.println("engine-api: " + checks + " checks passed");
    }

    private static void budget() {
        ObjectBudget b = new ObjectBudget(2_000, 5_000);
        check(b.grant(1_000_000_000L, 0, 0) == 2_000, "a billion tokens is cut to the player limit");
        check(b.grant(Long.MAX_VALUE, 1_990, 4_995) == 5, "game limit applies too");
        check(b.grant(50, 100, 100) == 50, "small requests pass untouched");
        check(b.grant(10, 2_000, 2_000) == 0, "nothing granted at the limit");
        check(b.grant(-5, 0, 0) == 0, "negative requests grant nothing");
        check(ObjectBudget.saturatingAdd(Long.MAX_VALUE - 1, 10) == Long.MAX_VALUE, "life does not wrap");
        check(ObjectBudget.saturatingAdd(Long.MIN_VALUE + 1, -10) == Long.MIN_VALUE, "nor downward");
        check(ObjectBudget.saturatingAdd(40, -3) == 37, "ordinary addition");
    }

    /** A billion tokens: 5,000 real ones, the rest in reserve, refilled as real ones die. */
    private static void reserve() {
        ObjectBudget budget = new ObjectBudget(5_000, 12_000);
        TokenReserve reserve = new TokenReserve();
        long requested = 1_000_000_000L;
        int real = budget.grant(requested, 0, 0);
        reserve.deposit(0, "tok:saproling", requested - real);
        check(real == 5_000 && reserve.held(0, "tok:saproling") == 999_995_000L, "overflow goes to reserve");

        int lost = 30;                                   // thirty die in combat
        int room = budget.grant(Long.MAX_VALUE, real - lost, real - lost);
        check(reserve.withdraw(0, "tok:saproling", room) == 30, "losses are refilled from reserve");
        check(reserve.held(0, "tok:saproling") == 999_994_970L, "reserve shrinks by the refill");
        check(reserve.withdraw(0, "tok:saproling", 0) == 0, "no refill without room");
        check(reserve.withdraw(1, "tok:saproling", 10) == 0, "other players have no reserve");

        reserve.deposit(0, "tok:saproling", Long.MAX_VALUE);
        check(reserve.held(0, "tok:saproling") == Long.MAX_VALUE, "reserve saturates");
        reserve.deposit(0, "tok:goblin", 7);
        check(reserve.entries().size() == 2 && reserve.entries().get(0).tokenKey().equals("tok:goblin"), "entries sorted");
        check(reserve.withdraw(0, "tok:goblin", 100) == 7 && reserve.held(0, "tok:goblin") == 0, "small reserve drains fully");

        check(reserve.clear(0, "tok:saproling") == Long.MAX_VALUE, "board wipe takes the reserve too");
        check(reserve.entries().isEmpty(), "nothing left");
    }

    private static PermanentState token(long id, boolean tapped, boolean attacking, boolean linked) {
        return new PermanentState(id, 0, "tok:saproling", "Saproling", true, tapped, false,
                attacking, false, 1, 1, 0, Map.of(), linked);
    }

    private static void grouping() {
        List<PermanentState> board = List.of(
                token(1, false, false, false),
                token(2, false, false, false),
                token(3, true, true, false),
                token(4, false, false, true),      // enchanted: must stay on its own
                token(5, false, false, false),
                new PermanentState(6, 0, "tok:saproling", "Saproling", true, false, false,
                        false, false, 1, 1, 0, Map.of("+1/+1", 2), false));
        List<PermanentGroup> groups = PermanentGrouper.group(board);
        check(groups.size() == 4, "four distinct looks");
        check(groups.get(0).count() == 3 && groups.get(0).groupId() == 1, "identical tokens merge");
        check(groups.get(0).sampleIds().equals(List.of(1L, 2L, 5L)), "sample ids kept in order");
        check(groups.get(1).attacking() && groups.get(1).count() == 1, "attackers split off");
        check(groups.get(2).count() == 1 && groups.get(2).groupId() == 4, "attached permanents never merge");
        check(groups.get(3).counters().get("+1/+1") == 2, "counters split groups");
        Map<Long, Long> membership = new java.util.HashMap<>();
        PermanentGrouper.group(board, membership);
        check(membership.get(5L) == 1L && membership.get(3L) == 3L && membership.size() == 6, "membership recorded");

        PermanentState a1 = new PermanentState(10, 0, "tok:goblin", "Goblin", true, true, false, true, false, 1, 1, 0, Map.of(), false, 1, 0, 0);
        PermanentState a2 = new PermanentState(11, 0, "tok:goblin", "Goblin", true, true, false, true, false, 1, 1, 0, Map.of(), false, 1, 0, 0);
        PermanentState a3 = new PermanentState(12, 0, "tok:goblin", "Goblin", true, true, false, true, false, 1, 1, 0, Map.of(), false, 2, 0, 0);
        List<PermanentGroup> combat = PermanentGrouper.group(List.of(a1, a2, a3));
        check(combat.size() == 2 && combat.get(0).count() == 2 && combat.get(0).attackSeat() == 1 && combat.get(1).attackSeat() == 2,
                "attackers are grouped by who they attack");
    }

    /** Ten million identical tokens, streamed so the test itself stays small in memory. */
    private static void hugeBoard() {
        final int n = 10_000_000;
        Iterable<PermanentState> stream = () -> new Iterator<>() {
            int i;
            public boolean hasNext() { return i < n; }
            public PermanentState next() {
                i++;
                return token(i, i % 3 == 0, false, false);
            }
        };
        long start = System.nanoTime();
        List<PermanentGroup> groups = PermanentGrouper.group(stream);
        long ms = (System.nanoTime() - start) / 1_000_000;
        check(groups.size() == 2, "ten million tokens are two groups");
        check(groups.get(0).count() + groups.get(1).count() == n, "nobody lost");
        check(groups.get(0).sampleIds().size() == PermanentGrouper.SAMPLE_IDS, "samples are capped");
        System.out.println("engine-api: grouped " + n + " permanents into " + groups.size()
                + " groups in " + ms + " ms");
    }
}
