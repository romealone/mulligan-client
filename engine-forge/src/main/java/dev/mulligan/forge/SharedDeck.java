package dev.mulligan.forge;

import com.google.common.eventbus.Subscribe;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.event.GameEvent;
import forge.game.event.GameEventPlayerPriority;
import forge.game.player.Player;
import forge.game.zone.PlayerZone;
import forge.game.zone.ZoneType;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * Dandan (Forgetful Fish): every player uses one shared library and one shared graveyard.
 *
 * <p>Two things make that work in an engine built for a library each:
 * <ul>
 *   <li>Before the game is set up, every player's library and graveyard entries are pointed
 *       at the last player's zones. That player brings the whole shared deck; the others
 *       bring empty decks.</li>
 *   <li>The engine sends cards to "their owner's" hand or library. In this format a card
 *       belongs to whoever holds or controls it, so ownership is brought into line with
 *       that every time a player is about to act.</li>
 * </ul>
 */
final class SharedDeck {
    private final Game game;

    private SharedDeck(Game game) { this.game = game; }

    /** Call after the game object exists and before the engine deals the decks out. */
    @SuppressWarnings("unchecked")
    static void install(Game game) {
        try {
            Field zones = Player.class.getDeclaredField("zones");
            zones.setAccessible(true);
            Player last = game.getPlayers().get(game.getPlayers().size() - 1);
            Map<ZoneType, PlayerZone> shared = (Map<ZoneType, PlayerZone>) zones.get(last);
            for (Player p : game.getPlayers()) {
                if (p == last) continue;
                Map<ZoneType, PlayerZone> mine = (Map<ZoneType, PlayerZone>) zones.get(p);
                mine.put(ZoneType.Library, shared.get(ZoneType.Library));
                mine.put(ZoneType.Graveyard, shared.get(ZoneType.Graveyard));
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("This version of the rules engine cannot share a library", e);
        }
        game.subscribeToEvents(new SharedDeck(game));
    }

    @Subscribe
    public void on(GameEvent event) {
        if (!(event instanceof GameEventPlayerPriority)) return;
        for (Player p : game.getPlayers()) {
            for (Card c : p.getCardsIn(ZoneType.Hand)) if (c.getOwner() != p) c.setOwner(p);
            for (Card c : p.getCardsIn(ZoneType.Battlefield)) if (c.getOwner() != p && !c.isToken()) c.setOwner(p);
        }
        for (Card c : game.getStackZone().getCards()) {
            Player caster = c.getController();
            if (caster != null && c.getOwner() != caster && !c.isToken()) c.setOwner(caster);
        }
    }
}
