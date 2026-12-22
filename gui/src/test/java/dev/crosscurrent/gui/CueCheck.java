package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.Cue;
import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;

/** Checks the flashes and beeps without needing a screen or speakers. Run by SimulationCheck. */
public final class CueCheck {
    private CueCheck() {}

    public static void run() {
        singlesOnlyLightTheBar();
        neverTooFast();
        check(Cues.flashes(new Cue(1, CueColor.RED, 2)) == 2 && Cues.flashes(new Cue(1, CueColor.RED, 1_000_000)) == 3);

        int lastPitch = 0;
        for (CueColor color : CueColor.values()) {
            byte[] one = Sounds.samples(new Cue(1, color, 1));
            byte[] two = Sounds.samples(new Cue(1, color, 2));
            // Red is the lowest and green the highest, so they can be told apart by ear.
            check(pitch(one) > lastPitch * 1.3);
            lastPitch = pitch(one);
            // The second beep starts with the second flash, with silence between them.
            int gap = (int) (Sounds.RATE * (Cues.ON_MILLIS + Cues.OFF_MILLIS) / 1000);
            check(two.length == one.length + gap * 2);
            check(loudest(two, one.length / 2, gap) == 0 && loudest(two, gap, two.length / 2) > 5000);
            check(loudest(two, 0, two.length / 2) < 16_000);
        }
    }

    private record Change(long at, CueColor color) {}

    /** Singles never light the window, and every one gets its own flash in the bar right away, however many there are. */
    private static void singlesOnlyLightTheBar() {
        List<CueColor> bar = new CopyOnWriteArrayList<>();
        AtomicReference<CueColor> lit = new AtomicReference<>();
        AtomicInteger beeps = new AtomicInteger();
        AtomicReference<Cues> cues = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> cues.set(new Cues(color -> {
                lit.set(color);
                if (color != null) bar.add(color);
            }, color -> check(false), cue -> beeps.incrementAndGet())));
            for (int i = 1; i <= 15; i++) {
                int number = i;
                SwingUtilities.invokeAndWait(() -> {
                    cues.get().play(new Cue(number, CueColor.YELLOW, 1));
                    check(lit.get() == CueColor.YELLOW && bar.size() == number && beeps.get() == number);
                });
                Thread.sleep(200);
                check(lit.get() == null);
            }
            // Three at the very same moment are all seen, one after the other.
            bar.clear();
            SwingUtilities.invokeAndWait(() -> {
                for (CueColor color : CueColor.values()) cues.get().play(new Cue(20, color, 1));
            });
            Thread.sleep(500);
            check(bar.equals(List.of(CueColor.values())) && lit.get() == null && beeps.get() == 18);
        } catch (InterruptedException | InvocationTargetException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A storm of doubles, one every tenth of a second. Each one has to beep and light the window at once,
     * without more than three flashes or color changes in any second.
     */
    private static void neverTooFast() {
        List<Change> changes = new CopyOnWriteArrayList<>();
        AtomicInteger beeps = new AtomicInteger();
        AtomicReference<CueColor> lit = new AtomicReference<>();
        AtomicReference<Cues> cues = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> cues.set(new Cues(color -> check(false), color -> {
                lit.set(color);
                if (color != null) changes.add(new Change(System.nanoTime() / 1_000_000, color));
            }, cue -> beeps.incrementAndGet())));
            CueColor[] storm = {CueColor.YELLOW, CueColor.GREEN, CueColor.YELLOW, CueColor.GREEN};
            for (int i = 0; i < 30; i++) {
                CueColor color = i == 15 ? CueColor.RED : storm[i % 4];
                int number = i + 1;
                SwingUtilities.invokeAndWait(() -> {
                    cues.get().play(new Cue(number, color, 2));
                    check(beeps.get() == number);
                });
                Thread.sleep(5);
                if (i > 3) check(lit.get() != null);
                if (i >= 15) check(lit.get() == CueColor.RED);
                Thread.sleep(95);
            }
            Thread.sleep(1500);
            check(lit.get() == null);
            for (int i = 3; i < changes.size(); i++) check(changes.get(i).at - changes.get(i - 3).at >= 999);

            // Red right after a burst of yellow still shows within a second, without breaking the limit.
            for (int wait = 0; wait <= 400; wait += 50) {
                changes.clear();
                for (int i = 0; i < 2; i++) {
                    SwingUtilities.invokeAndWait(() -> cues.get().play(new Cue(50, CueColor.YELLOW, 2)));
                    Thread.sleep(60);
                }
                Thread.sleep(wait);
                SwingUtilities.invokeAndWait(() -> cues.get().play(new Cue(51, CueColor.RED, 2)));
                Thread.sleep(1100);
                check(changes.stream().anyMatch(c -> c.color == CueColor.RED));
                Thread.sleep(1500);
                check(lit.get() == null);
                for (int i = 3; i < changes.size(); i++) check(changes.get(i).at - changes.get(i - 3).at >= 999);
            }

            // When it's calm, it flashes twice, close together.
            changes.clear();
            SwingUtilities.invokeAndWait(() -> cues.get().play(new Cue(41, CueColor.RED, 2)));
            Thread.sleep(800);
            check(changes.size() == 2 && changes.get(1).at - changes.get(0).at < 220 && lit.get() == null);
        } catch (InterruptedException | InvocationTargetException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int sample(byte[] sound, int i) {
        return (sound[i * 2 + 1] << 8) | (sound[i * 2] & 0xFF);
    }

    private static int loudest(byte[] sound, int from, int to) {
        int most = 0;
        for (int i = from; i < to; i++) most = Math.max(most, Math.abs(sample(sound, i)));
        return most;
    }

    /** Counts how often the wave goes from below zero to above it each second. */
    private static int pitch(byte[] sound) {
        int count = 0;
        int length = sound.length / 2;
        for (int i = 1; i < length; i++) if (sample(sound, i - 1) < 0 && sample(sound, i) >= 0) count++;
        return (int) (count * Sounds.RATE / length);
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("expected true");
    }
}
