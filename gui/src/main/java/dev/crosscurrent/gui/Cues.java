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
 * <p>The flashes of one cue are very close together, but there are never more than MOST_A_SECOND in
 * any second, however many cues arrive. That's the usual limit for people with photosensitive
 * epilepsy, so don't raise it.
 */
final class Cues {
    /** How long a flash lasts, and the pause before the next one of the same cue. */
    static final int ON_MILLIS = 75;
    static final int OFF_MILLIS = 60;
    static final int MOST_A_SECOND = 3;
    private static final int MOST_WAITING = 4;

    private final Deque<Cue> waiting = new ArrayDeque<>();
    /** When the last few flashes started. */
    private final Deque<Long> started = new ArrayDeque<>();
    private final Consumer<CueColor> show;
    private final Consumer<Cue> sound;
    private final Timer timer = new Timer(0, e -> step());
    private Cue current;
    private int flashesLeft;
    private boolean lit;

    /** Show gets the color when a flash starts, and null when it ends. It has to draw it before returning. */
    Cues(Consumer<CueColor> show, Consumer<Cue> sound) {
        this.show = show;
        this.sound = sound;
        // Started again after each change is on screen, so a slow computer can't make flashes run together.
        timer.setRepeats(false);
    }

    /** Plays a cue now, or after the ones already waiting. Far too many at once are dropped. */
    void play(Cue cue) {
        if (waiting.size() >= MOST_WAITING) return;
        waiting.add(cue);
        if (!timer.isRunning()) step();
    }

    private void step() {
        if (lit) {
            lit = false;
            show.accept(null);
            again(OFF_MILLIS);
            return;
        }
        if (flashesLeft == 0) {
            if (waiting.isEmpty()) return;
            int pause = pauseBefore(flashes(waiting.peek()));
            if (pause > 0) {
                again(pause);
                return;
            }
            current = waiting.poll();
            flashesLeft = flashes(current);
            sound.accept(current);
        }
        flashesLeft--;
        lit = true;
        started.addLast(now());
        show.accept(current.color());
        again(ON_MILLIS);
    }

    /** How long until this many more flashes still fit in one second. */
    private int pauseBefore(int flashes) {
        while (started.size() > MOST_A_SECOND) started.removeFirst();
        int tooMany = started.size() + flashes - MOST_A_SECOND;
        if (tooMany <= 0) return 0;
        long mustBeOver = started.stream().skip(tooMany - 1).findFirst().orElseThrow();
        return (int) Math.max(0, mustBeOver + 1000 - now());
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
