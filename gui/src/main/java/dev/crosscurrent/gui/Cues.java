package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.Cue;
import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;
import javax.swing.Timer;

/**
 * Times the red, yellow and green flashes: straight on, straight off, with no fading.
 *
 * <p>No cue is skipped or made to wait. Each one beeps right away and lights the window right away.
 * When cues come too fast to flash safely, the window stays lit instead of flickering, and shows the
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
    private final Timer timer = new Timer(0, e -> step());
    private boolean on = true;
    /** The color on screen, or null when it looks normal. */
    private CueColor lit;
    private boolean staying;
    private long lastCue;

    /** Show gets the color when a flash starts, and null when it ends. It has to draw it before returning. */
    Cues(Consumer<CueColor> show, Consumer<Cue> sound) {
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
        lastCue = now();
        for (int i = 0; i < flashes(cue); i++) waiting.add(cue.color());
        if (staying) showWorst();
        else if (!timer.isRunning()) step();
    }

    private void step() {
        if (lit == null) {
            if (!waiting.isEmpty()) light(waiting.poll(), ON_MILLIS);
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

    /** While it stays lit, a more serious color takes over right away: red over yellow over green. */
    private void showWorst() {
        CueColor worst = lit;
        for (CueColor color : waiting) if (color.compareTo(worst) < 0) worst = color;
        waiting.clear();
        if (worst != lit) light(worst, CHECK_MILLIS);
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
