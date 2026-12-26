package forge.game.mulligan;

import forge.game.player.Player;

/**
 * Mulligan (the app): the London mulligan, stopping at a one-card hand. Each mulligan draws
 * a full hand and puts one more card of the player's choice on the bottom of their library;
 * where the first mulligan is free (Commander), the count starts with the second.
 */
public class DownToOneMulligan extends LondonMulligan {
    public DownToOneMulligan(Player p, boolean firstMullFree) {
        super(p, firstMullFree);
    }

    @Override
    public boolean canMulligan() {
        // After the next mulligan this many cards go to the bottom; at least one card must be left.
        int tuckNext = timesMulliganed + 1 - (firstMulliganFree ? 1 : 0);
        return !kept && tuckNext <= player.getMaxHandSize() - 1;
    }
}
