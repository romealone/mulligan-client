package forge.game.mulligan;

import forge.game.player.Player;

/** Mulligan (the app): a table setting. Every mulligan draws a fresh full hand, costs nothing, and there is no limit. */
public class FreeMulligan extends AbstractMulligan {
    public FreeMulligan(Player p) {
        super(p, true);
    }

    @Override
    public boolean canMulligan() {
        return !kept;
    }

    @Override
    public int handSizeAfterNextMulligan() {
        return player.getMaxHandSize();
    }
}
