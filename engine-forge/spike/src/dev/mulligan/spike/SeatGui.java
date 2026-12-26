package dev.mulligan.spike;

import forge.LobbyPlayer;
import forge.deck.CardPool;
import forge.game.GameEntityView;
import forge.game.GameView;
import forge.game.card.CardView;
import forge.game.phase.PhaseType;
import forge.game.player.DelayedReveal;
import forge.game.player.IHasIcon;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbilityView;
import forge.game.spellability.StackItemView;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.AbstractGuiGame;
import forge.gamemodes.match.Selection;
import forge.interfaces.IGameController;
import forge.item.PaperCard;
import forge.localinstance.skin.FSkinProp;
import forge.trackable.TrackableCollection;
import forge.trackable.TrackableObject;
import forge.util.FSerializableFunction;
import forge.util.ITriggerEvent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * One human seat as Forge sees it: Forge's own "game GUI" interface, implemented with no
 * GUI. Forge pushes prompts and questions in; we turn each into a {@link Decider} call and
 * push the answer back through Forge's game controller.
 *
 * <p>This class is the proof of the adapter seam: 26 methods instead of a custom player
 * controller with hundreds, and Forge supports one of these per human player.
 */
public final class SeatGui extends AbstractGuiGame {
    private final Decider decider;
    private final ExecutorService ui;
    private final boolean showBoard;
    public final CountDownLatch finished = new CountDownLatch(1);
    public long inputPrompts;

    private volatile PlayerView promptOwner;
    private volatile String message = "";
    private volatile String label1 = "OK", label2 = "Cancel";
    private volatile boolean enable1, enable2;

    public SeatGui(Decider decider, ExecutorService ui, boolean showBoard) {
        this.decider = decider;
        this.ui = ui;
        this.showBoard = showBoard;
    }

    // ---- prompts driven by Forge's input system -------------------------------------------

    @Override public void showPromptMessage(PlayerView playerView, String msg, CardView card) {
        promptOwner = playerView;
        message = msg == null ? "" : msg;
    }

    @Override public void updateButtons(PlayerView owner, String l1, String l2, boolean e1, boolean e2, boolean focus1) {
        promptOwner = owner;
        label1 = l1; label2 = l2; enable1 = e1; enable2 = e2;
    }

    /** Forge's game thread parks here whenever it needs the player. We answer until it is released. */
    @Override public void awaitInput(CountDownLatch done) throws InterruptedException {
        int idle = 0;
        while (done.getCount() > 0) {
            GameView gv = getGameView();
            if (gv != null && gv.isGameOver()) { done.await(100, TimeUnit.MILLISECONDS); continue; }
            boolean acted;
            try {
                acted = ui.submit(this::act).get();
            } catch (java.util.concurrent.ExecutionException e) {
                throw new RuntimeException(e.getCause());
            }
            if (acted) idle = 0; else if (++idle > 200) throw new IllegalStateException("prompt with no options: " + message);
            done.await(acted ? 5 : 25, TimeUnit.MILLISECONDS);
        }
    }

    private boolean act() {
        PlayerView owner = promptOwner;
        IGameController c = owner != null ? getGameController(owner) : getGameController();
        if (c == null) c = getGameController();
        final IGameController ctl = c;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (enable1) { labels.add("<" + label1 + ">"); actions.add(ctl::selectButtonOk); }
        if (enable2) { labels.add("<" + label2 + ">"); actions.add(ctl::selectButtonCancel); }
        Selection s = getSelection();
        Set<CardView> cards = new LinkedHashSet<>(s.cards());
        cards.addAll(s.actionable());
        for (CardView cv : cards) {
            labels.add(Board.card(cv) + " [" + cv.getZone() + "]");
            actions.add(() -> ctl.selectCard(cv, null, null));
        }
        for (TrackableObject t : s.targets()) {
            if (t instanceof PlayerView pv) { labels.add("player " + pv.getName()); actions.add(() -> ctl.selectPlayer(pv, null)); }
            else if (t instanceof StackItemView si) { labels.add("stack: " + Decider.oneLine(si.getText())); actions.add(() -> ctl.selectStackItem(si)); }
            else if (t instanceof CardView cv && !cards.contains(cv)) { labels.add(Board.card(cv)); actions.add(() -> ctl.selectCard(cv, null, null)); }
        }
        if (labels.isEmpty()) return false;
        inputPrompts++;
        // With nothing playable and nothing to target, passing is the only real move: do it
        // without asking, so the player is not prompted in every step of every turn.
        if (showBoard && enable1 && actions.size() == (enable2 ? 2 : 1) && message.startsWith("Priority")) {
            ctl.selectButtonOk();
            return true;
        }
        if (showBoard) decider.info(Board.render(getGameView(), owner));
        int pick = decider.choose(Decider.oneLine(message), labels, 1, 1).get(0);
        actions.get(pick).run();
        return true;
    }

    // ---- modal questions --------------------------------------------------------------------

    private <T> List<T> pick(String title, List<T> items, List<String> labels, int min, int max) {
        if (items.isEmpty()) return new ArrayList<>();
        int hi = max < 0 || max > items.size() ? items.size() : max;
        int lo = Math.min(Math.max(min, 0), hi);
        List<T> out = new ArrayList<>();
        for (int i : decider.choose(Decider.oneLine(title), labels, lo, hi)) out.add(items.get(i));
        return out;
    }

    private static List<String> labels(List<?> items) {
        List<String> l = new ArrayList<>();
        for (Object o : items) l.add(o instanceof CardView cv ? Board.card(cv) : Decider.oneLine(String.valueOf(o)));
        return l;
    }

    @Override public <T> List<T> getChoices(String msg, int min, int max, List<T> choices, List<T> selected, FSerializableFunction<T, String> display) {
        if (choices == null || choices.isEmpty()) return new ArrayList<>();
        List<String> l = new ArrayList<>();
        if (display != null) for (T c : choices) l.add(Decider.oneLine(display.apply(c))); else l = labels(choices);
        return pick(msg, choices, l, min, max);
    }

    @Override public boolean confirm(CardView c, String question, boolean defaultIsYes, List<String> options) {
        List<String> o = options == null || options.size() < 2 ? List.of("Yes", "No") : options;
        return decider.choose(Decider.oneLine(question), o.subList(0, 2), 1, 1).get(0) == 0;
    }

    @Override public boolean showConfirmDialog(String msg, String title, String yes, String no, boolean defaultYes) {
        return decider.choose(Decider.oneLine(msg), List.of(yes, no), 1, 1).get(0) == 0;
    }

    @Override public int showOptionDialog(String msg, String title, FSkinProp icon, List<String> options, int defaultOption) {
        return decider.choose(Decider.oneLine(msg), options, 1, 1).get(0);
    }

    @Override public String showInputDialog(String msg, String title, FSkinProp icon, String initial, List<String> inputOptions, boolean isNumeric) {
        if (inputOptions != null && !inputOptions.isEmpty()) return inputOptions.get(decider.choose(Decider.oneLine(msg), inputOptions, 1, 1).get(0));
        return isNumeric ? String.valueOf(decider.number(Decider.oneLine(msg), 0, 99)) : initial;
    }

    @Override public GameEntityView chooseSingleEntityForEffect(String title, List<? extends GameEntityView> options, DelayedReveal reveal, boolean isOptional) {
        List<GameEntityView> items = new ArrayList<>(options);
        List<GameEntityView> r = pick(title, items, labels(items), isOptional ? 0 : 1, 1);
        return r.isEmpty() ? null : r.get(0);
    }

    @Override public List<GameEntityView> chooseEntitiesForEffect(String title, List<? extends GameEntityView> options, int min, int max, DelayedReveal reveal) {
        List<GameEntityView> items = new ArrayList<>(options);
        return pick(title, items, labels(items), min, max);
    }

    @Override public SpellAbilityView getAbilityToPlay(CardView host, List<SpellAbilityView> abilities, ITriggerEvent e) {
        if (abilities.isEmpty()) return null;
        if (abilities.size() == 1) return abilities.get(0);
        return pick("Choose ability of " + Board.card(host), abilities, labels(abilities), 1, 1).get(0);
    }

    @Override public <T> OrderResult<T> order(String title, String top, int remMin, int remMax, List<T> source, List<T> dest, CardView ref, boolean sideboarding, boolean showRemember) {
        return new OrderResult<>(new ArrayList<>(source), false);   // spike: keep the offered order
    }

    @Override public List<CardView> manipulateCardList(String title, Iterable<CardView> cards, Iterable<CardView> manipulable, boolean toTop, boolean toBottom, boolean toAnywhere) {
        List<CardView> l = new ArrayList<>();
        cards.forEach(l::add);
        return l;                                                    // spike: leave as is
    }

    @Override public List<PaperCard> sideboard(CardPool sideboard, CardPool main, String msg) { return null; }

    @Override public Map<CardView, Integer> assignCombatDamage(CardView attacker, List<CardView> blockers, int damage, GameEntityView defender, boolean overrideOrder, boolean maySkip) {
        Map<CardView, Integer> m = new LinkedHashMap<>();            // spike: lethal in order, rest on the last
        int left = damage;
        for (int i = 0; i < blockers.size() && left > 0; i++) {
            CardView b = blockers.get(i);
            int lethal = Math.max(1, b.getCurrentState().getToughness() - b.getDamage());
            int give = i == blockers.size() - 1 ? left : Math.min(left, lethal);
            m.put(b, give);
            left -= give;
        }
        if (blockers.isEmpty()) m.put(null, damage);
        return m;
    }

    @Override public Map<Object, Integer> assignGenericAmount(CardView source, Map<Object, Integer> target, int amount, boolean atLeastOne, String label) {
        Map<Object, Integer> m = new LinkedHashMap<>();
        boolean first = true;
        for (Object k : target.keySet()) { m.put(k, first ? amount : 0); first = false; }
        return m;
    }

    @Override public void message(String msg, String title) { decider.info(msg); }
    @Override public void showErrorDialog(String msg, String title) { decider.info("ERROR: " + msg); }

    // ---- things a view-polling client does not need ----------------------------------------

    @Override protected void updateCurrentPlayer(PlayerView player) {}
    @Override public void openView(TrackableCollection<PlayerView> myPlayers) {}
    @Override public void finishGame() { finished.countDown(); }
    @Override public void showCombat() {}
    @Override public void flashIncorrectAction() {}
    @Override public void alertUser() {}
    @Override public void setPanelSelection(CardView hostCard) {}
    @Override public void setCard(CardView card) {}
    @Override public void setPlayerAvatar(LobbyPlayer player, IHasIcon ihi) {}
    @Override public boolean isUiSetToSkipPhase(PlayerView playerTurn, PhaseType phase) { return false; }
}
