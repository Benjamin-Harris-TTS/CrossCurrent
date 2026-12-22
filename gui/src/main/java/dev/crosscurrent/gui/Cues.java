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
 * <p>Flashes always start at least GAP_MILLIS apart, even when many cues arrive at once. That keeps
 * them under three a second, the usual limit for people with photosensitive epilepsy, so don't lower it.
 */
final class Cues {
    static final int GAP_MILLIS = 400;
    private static final int MOST_FLASHES = 3;
    private static final int MOST_WAITING = 4;

    private final Deque<Cue> waiting = new ArrayDeque<>();
    private final Consumer<CueColor> show;
    private final Consumer<Cue> sound;
    private final Timer timer = new Timer(GAP_MILLIS / 2, e -> flip());
    private Cue current;
    private int flips;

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
        if (current == null) next();
    }

    private void next() {
        current = waiting.poll();
        if (current == null) {
            return;
        }
        flips = 0;
        sound.accept(current);
        show.accept(current.color());
        timer.restart();
    }

    /** Half the time on, half the time off. */
    private void flip() {
        flips++;
        if (flips == flashes(current) * 2) next();
        else {
            show.accept(flips % 2 == 0 ? current.color() : null);
            timer.restart();
        }
    }

    static int flashes(Cue cue) {
        return Math.max(1, Math.min(MOST_FLASHES, cue.flashes()));
    }
}
