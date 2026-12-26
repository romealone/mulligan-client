package dev.mulligan.spike;

import forge.game.GameView;
import forge.game.card.CardView;
import forge.game.player.PlayerView;
import forge.game.spellability.StackItemView;
import forge.game.zone.ZoneType;

import java.util.LinkedHashMap;
import java.util.Map;

/** Text rendering of what one seat may see. Identical permanents are grouped with a count. */
public final class Board {
    private Board() {}

    public static String card(CardView cv) {
        if (cv == null) return "?";
        CardView.CardStateView st = cv.getCurrentState();
        String name = st == null || st.getName() == null || st.getName().isEmpty() ? "(hidden card)" : st.getName();
        StringBuilder sb = new StringBuilder(name);
        if (st != null && st.isCreature()) sb.append(' ').append(st.getPower()).append('/').append(st.getToughness());
        if (cv.isTapped()) sb.append(" (tapped)");
        if (cv.isAttacking()) sb.append(" (attacking)");
        if (cv.isBlocking()) sb.append(" (blocking)");
        return sb.toString();
    }

    public static String render(GameView g, PlayerView me) {
        if (g == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("\n---- turn ").append(g.getTurn()).append(", ").append(g.getPhase())
          .append(", active: ").append(g.getPlayerTurn() == null ? "-" : g.getPlayerTurn().getName()).append(" ----\n");
        for (PlayerView p : g.getPlayers()) {
            sb.append(p.getName()).append(p == me ? " (you)" : "").append(": life ").append(p.getLife())
              .append(", hand ").append(p.getZoneSize(ZoneType.Hand))
              .append(", library ").append(p.getZoneSize(ZoneType.Library))
              .append(", graveyard ").append(p.getZoneSize(ZoneType.Graveyard)).append('\n');
            Map<String, Integer> groups = new LinkedHashMap<>();
            if (p.getBattlefield() != null) for (CardView cv : p.getBattlefield()) groups.merge(card(cv), 1, Integer::sum);
            if (!groups.isEmpty()) {
                sb.append("   board: ");
                groups.forEach((k, v) -> sb.append(v > 1 ? v + "x " : "").append(k).append("; "));
                sb.append('\n');
            }
            if (p == me && p.getHand() != null) {
                sb.append("   hand: ");
                for (CardView cv : p.getHand()) sb.append(card(cv)).append("; ");
                sb.append('\n');
            }
        }
        if (g.getStack() != null && !g.getStack().isEmpty()) {
            sb.append("stack (top first):\n");
            for (StackItemView si : g.getStack()) sb.append("   ").append(Decider.oneLine(si.getText())).append('\n');
        }
        return sb.toString();
    }
}
