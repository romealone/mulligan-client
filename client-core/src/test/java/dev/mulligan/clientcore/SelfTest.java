package dev.mulligan.clientcore;

import dev.mulligan.clientcore.AnimationBudget.Plan;
import dev.mulligan.protocol.View.GameEvent;

import java.util.List;

/** Dependency-free tests. Run with {@code gradle :client-core:check}. */
public final class SelfTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + what);
    }

    public static void main(String[] args) {
        layout();
        animations();
        System.out.println("client-core: " + checks + " checks passed");
    }

    private static void layout() {
        // 1280 wide (Steam Deck), cards 100 wide, gap 10, at least 24 px of each card showing.
        RowLayout few = RowLayout.compute(5, 1280, 100, 10, 24, 0);
        check(few.step() == 110 && few.maxScroll() == 0, "few cards sit side by side");
        check(few.firstVisible() == 0 && few.lastVisible() == 4, "all visible");

        RowLayout squeezed = RowLayout.compute(30, 1280, 100, 10, 24, 0);
        check(squeezed.step() < 110 && squeezed.step() >= 24 && squeezed.maxScroll() == 0, "overlap before scrolling");
        check(squeezed.visibleCount() == 30, "still all visible");

        RowLayout many = RowLayout.compute(100_000, 1280, 100, 10, 24, 0);
        check(many.step() == 24 && many.maxScroll() > 0, "then it scrolls");
        check(many.visibleCount() <= 55, "draw count is bounded by the screen: " + many.visibleCount());

        RowLayout scrolled = RowLayout.compute(100_000, 1280, 100, 10, 24, 1_000_000);
        check(scrolled.firstVisible() > 40_000 && scrolled.visibleCount() <= 60, "bounded when scrolled");
        float x = scrolled.x(scrolled.firstVisible(), 1_000_000);
        check(x > -100 && x <= 0, "first visible card overlaps the left edge");
        float xl = scrolled.x(scrolled.lastVisible(), 1_000_000);
        check(xl < 1280 && xl >= 1280 - 24 - 1, "last visible card touches the right edge");

        RowLayout past = RowLayout.compute(10, 1280, 100, 10, 24, 99_999);
        check(past.firstVisible() == 0 && past.lastVisible() == 9, "scroll is clamped");
        check(RowLayout.compute(0, 1280, 100, 10, 24, 0).visibleCount() == 0, "empty row");
        check(RowLayout.compute(1, 1280, 100, 10, 24, 0).visibleCount() == 1, "single card");
    }

    private static GameEvent tokens(long count) {
        return new GameEvent(GameEvent.Kind.TOKENS_CREATED, 0, "tok:saproling", "", count, List.of(), List.of());
    }

    private static void animations() {
        AnimationBudget b = AnimationBudget.DEFAULT;
        check(b.plan(tokens(3), 0) == Plan.PER_OBJECT, "a few tokens animate individually");
        check(b.plan(tokens(1_000_000_000L), 0) == Plan.AGGREGATE, "a billion tokens is one animation");
        check(b.plan(tokens(3), 6) == Plan.SKIP, "backlog skips animation");
        check(AnimationBudget.OFF.plan(tokens(3), 0) == Plan.SKIP, "animations can be turned off");
        GameEvent log = new GameEvent(GameEvent.Kind.LOG, 0, null, "x", 1, List.of(), List.of());
        check(b.plan(log, 0) == Plan.SKIP, "log lines never animate");
    }
}
