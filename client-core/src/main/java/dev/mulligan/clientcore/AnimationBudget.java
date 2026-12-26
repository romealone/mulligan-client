package dev.mulligan.clientcore;

import dev.mulligan.protocol.View.GameEvent;

/**
 * Decides how much animation an event gets. Animations are cosmetic and must never make the
 * game wait: state is applied immediately, and animation only decorates it.
 *
 * <ul>
 *   <li>A few objects: each one animates (a token slides in, an attacker nudges forward).</li>
 *   <li>Many objects: one animation for the whole group (a single pulse on the stack's
 *       count badge), so 4,000 tokens cost the same as one.</li>
 *   <li>Backlog: when events arrive faster than they play, or the user turned animations
 *       off, they are skipped outright.</li>
 * </ul>
 */
public record AnimationBudget(boolean enabled, int perObjectLimit, int maxQueued, int durationMillis) {

    public enum Plan { PER_OBJECT, AGGREGATE, SKIP }

    public static final AnimationBudget DEFAULT = new AnimationBudget(true, 12, 6, 140);
    public static final AnimationBudget OFF = new AnimationBudget(false, 0, 0, 0);

    public Plan plan(GameEvent event, int queuedAnimations) {
        if (!enabled || queuedAnimations >= maxQueued) return Plan.SKIP;
        return switch (event.kind()) {
            case LOG, LIMIT_REACHED, CARD_DRAWN -> Plan.SKIP;
            default -> event.count() <= perObjectLimit ? Plan.PER_OBJECT : Plan.AGGREGATE;
        };
    }
}
