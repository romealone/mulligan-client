package dev.mulligan.protocol;

import java.util.ArrayList;
import java.util.List;

/**
 * Stops: the steps of a turn in which a player wants the game to wait for them even though
 * nothing is happening. One per player per step, so "stop in Alex's end step" can be set
 * without stopping in everyone's.
 *
 * <p>A stop only matters when the stack is empty. When something is on the stack and the
 * player can respond, the game always waits (unless they asked to pass ahead).
 */
public final class Stops {
    private Stops() {}

    /** The steps that can carry a stop, in turn order. */
    public static final List<String> STEPS = List.of("UPKEEP", "DRAW", "MAIN1", "COMBAT_BEGIN", "COMBAT_DECLARE_ATTACKERS",
            "COMBAT_DECLARE_BLOCKERS", "COMBAT_DAMAGE", "COMBAT_END", "MAIN2", "END_OF_TURN");

    public static final List<String> MY_TURN_DEFAULT = List.of("MAIN1", "COMBAT_DECLARE_BLOCKERS", "MAIN2");
    public static final List<String> THEIR_TURN_DEFAULT = List.of("COMBAT_DECLARE_ATTACKERS", "END_OF_TURN");

    public static String key(int seat, String step) {
        return seat + ":" + ("COMBAT_FIRST_STRIKE_DAMAGE".equals(step) ? "COMBAT_DAMAGE" : step);
    }

    /** The stops a player starts with: their own main phases and after blocks; an opponent's attack and end step. */
    public static List<String> defaults(int mySeat, int seats) {
        List<String> out = new ArrayList<>();
        for (int seat = 0; seat < seats; seat++) {
            for (String step : seat == mySeat ? MY_TURN_DEFAULT : THEIR_TURN_DEFAULT) out.add(key(seat, step));
        }
        return out;
    }
}
