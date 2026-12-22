package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.util.EnumSet;
import java.util.function.Consumer;
import javax.swing.Timer;

/**
 * Times the single flashes, which only light the bar at the top of the window.
 *
 * <p>These have no limit, because the bar is too small to be a risk for people with photosensitive
 * epilepsy. Keep it under 64 pixels tall for that to stay true. Whole-window flashes are in Cues.
 */
final class BarFlashes {
    /** Colors still to come, most serious first. One that is already waiting isn't added twice, so they never fall behind. */
    private final EnumSet<CueColor> waiting = EnumSet.noneOf(CueColor.class);
    private final Consumer<CueColor> show;
    private final Timer timer = new Timer(0, e -> step());
    private CueColor lit;

    /** Show gets the color when a flash starts, and null when it ends. */
    BarFlashes(Consumer<CueColor> show) {
        this.show = show;
        timer.setRepeats(false);
    }

    void flash(CueColor color) {
        waiting.add(color);
        if (!timer.isRunning()) step();
    }

    private void step() {
        CueColor next = waiting.isEmpty() ? null : waiting.iterator().next();
        // The same color twice needs a pause in between. Different colors can follow each other directly.
        if (lit != null && (next == null || next == lit)) {
            lit = null;
            show.accept(null);
            again(Cues.OFF_MILLIS);
        } else if (next != null) {
            waiting.remove(next);
            lit = next;
            show.accept(next);
            again(Cues.ON_MILLIS);
        }
    }

    private void again(int millis) {
        timer.setInitialDelay(millis);
        timer.restart();
    }
}
