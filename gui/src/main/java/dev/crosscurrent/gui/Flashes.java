package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;
import javax.swing.Timer;

/**
 * Times the double flashes of the whole window, in red, yellow or green: straight on, straight off,
 * with no fading.
 *
 * <p>There is no limit on how often they come. Right before the red alarm that's up to six flashes a
 * second, which can cause seizures in people with photosensitive epilepsy. The Flashes switch turns
 * them off.
 */
final class Flashes {
    /** How long a flash lasts, and the pause before the next one. */
    static final int ON_MILLIS = 75;
    static final int OFF_MILLIS = 60;

    /** Flashes still to come. */
    private final Deque<CueColor> waiting = new ArrayDeque<>();
    private final Consumer<CueColor> show;
    private final Timer timer = new Timer(0, e -> step());
    private boolean on = true;
    private boolean lit;

    /** Show gets the color when a flash starts, and null when it ends. It has to draw it before returning. */
    Flashes(Consumer<CueColor> show) {
        this.show = show;
        // Started again after each change is on screen, so a slow computer can't make flashes run together.
        timer.setRepeats(false);
    }

    void setOn(boolean on) {
        this.on = on;
        if (!on) waiting.clear();
    }

    /** Two quick flashes. */
    void flash(CueColor color) {
        if (!on) return;
        waiting.add(color);
        waiting.add(color);
        if (!timer.isRunning()) step();
    }

    private void step() {
        if (lit) {
            lit = false;
            show.accept(null);
            again(OFF_MILLIS);
        } else if (!waiting.isEmpty()) {
            lit = true;
            show.accept(waiting.poll());
            again(ON_MILLIS);
        }
    }

    private void again(int millis) {
        timer.setInitialDelay(millis);
        timer.restart();
    }
}
