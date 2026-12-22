package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.Cue;
import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.function.Consumer;
import javax.swing.Timer;

/**
 * Plays the red, yellow and green cues: straight on, straight off, with no fading. A single flash is
 * everyday news and only lights the bar at the top (see BarFlashes). A double lights the whole window,
 * and is timed here.
 *
 * <p>No cue is skipped or made to wait. Each one beeps right away and lights up right away.
 * When doubles come too fast to flash safely, the window stays lit instead of flickering, and shows the
 * most serious color, until it's calm again. That way it never starts more than MOST_A_SECOND flashes
 * in any second, the usual limit for people with photosensitive epilepsy, so don't raise it.
 */
final class Cues {
    /** How long a flash lasts, and the pause before the next one. */
    static final int ON_MILLIS = 75;
    static final int OFF_MILLIS = 60;
    static final int MOST_A_SECOND = 3;
    /** After staying lit, it goes back to normal once there was no cue for this long. */
    static final int CALM_MILLIS = 400;
    private static final int CHECK_MILLIS = 50;

    /** Flashes still to come. */
    private final Deque<CueColor> waiting = new ArrayDeque<>();
    /** When the flashes of the last second started. */
    private final Deque<Long> started = new ArrayDeque<>();
    private final Consumer<CueColor> show;
    private final Consumer<Cue> sound;
    private final BarFlashes bar;
    private final Timer timer = new Timer(0, e -> step());
    private boolean on = true;
    /** The color on screen, or null when it looks normal. */
    private CueColor lit;
    private boolean staying;
    private long lastCue;

    /**
     * Both get the color when a flash starts, and null when it ends: showBar for the bar at the top,
     * and show for the whole window. They have to draw it before returning.
     */
    Cues(Consumer<CueColor> showBar, Consumer<CueColor> show, Consumer<Cue> sound) {
        this.bar = new BarFlashes(showBar);
        this.show = show;
        this.sound = sound;
        // Started again after each change is on screen, so a slow computer can't make flashes run together.
        timer.setRepeats(false);
    }

    /** Turns the flashes on or off. The beeps have their own switch. */
    void setOn(boolean on) {
        this.on = on;
    }

    void play(Cue cue) {
        sound.accept(cue);
        if (!on) return;
        if (flashes(cue) == 1) {
            bar.flash(cue.color());
            return;
        }
        flashWindow(cue.color(), flashes(cue));
    }

    /** Flashes the whole window without a sound. */
    void flashWindow(CueColor color, int flashes) {
        if (!on) return;
        lastCue = now();
        for (int i = 0; i < flashes; i++) waiting.add(color);
        if (staying) showWorst();
        else if (!timer.isRunning()) step();
    }

    private void step() {
        if (lit == null) {
            if (waiting.isEmpty()) return;
            // The last one that fits in this second will stay lit, so make it the most serious one.
            CueColor next = startedLastSecond() < MOST_A_SECOND - 1 ? waiting.peek() : Collections.min(waiting);
            waiting.remove(next);
            light(next, ON_MILLIS);
            return;
        }
        // It only goes dark when there's room for another flash, so the next cue can always light it at once.
        boolean room = startedLastSecond() < MOST_A_SECOND;
        if (!room) staying = true;
        if (staying && (!room || now() - lastCue < CALM_MILLIS)) {
            showWorst();
            again(CHECK_MILLIS);
            return;
        }
        staying = false;
        lit = null;
        show.accept(null);
        again(OFF_MILLIS);
    }

    /**
     * While it stays lit, a more serious color takes over: red over yellow over green. A change of color
     * counts as a flash too, so it waits when there were already three in the last second.
     */
    private void showWorst() {
        CueColor worst = lit;
        for (CueColor color : waiting) if (color.compareTo(worst) < 0) worst = color;
        waiting.clear();
        if (worst == lit) return;
        if (startedLastSecond() < MOST_A_SECOND) light(worst, CHECK_MILLIS);
        else waiting.add(worst);
    }

    private void light(CueColor color, int millis) {
        lit = color;
        started.addLast(now());
        show.accept(color);
        again(millis);
    }

    private int startedLastSecond() {
        while (!started.isEmpty() && now() - started.getFirst() > 1000) started.removeFirst();
        return started.size();
    }

    private void again(int millis) {
        timer.setInitialDelay(millis);
        timer.restart();
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    static int flashes(Cue cue) {
        return Math.max(1, Math.min(MOST_A_SECOND, cue.flashes()));
    }
}
