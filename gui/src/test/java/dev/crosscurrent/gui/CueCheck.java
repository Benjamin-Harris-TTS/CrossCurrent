package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.Cue;
import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.SwingUtilities;

/** Checks the flashes and beeps without needing a screen or speakers. Run by SimulationCheck. */
public final class CueCheck {
    private CueCheck() {}

    public static void run() {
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

    /** Three double flashes at once: each pair is close together, but no second has more than three flashes. */
    private static void neverTooFast() {
        List<Long> on = new CopyOnWriteArrayList<>();
        SwingUtilities.invokeLater(() -> {
            Cues cues = new Cues(color -> {
                if (color != null) on.add(System.nanoTime() / 1_000_000);
            }, cue -> { });
            for (int i = 0; i < 3; i++) cues.play(new Cue(i, CueColor.RED, 2));
        });
        try {
            for (int i = 0; i < 60 && on.size() < 6; i++) Thread.sleep(100);
            Thread.sleep(200);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        check(on.size() == 6);
        for (int i = 0; i < 6; i += 2) check(on.get(i + 1) - on.get(i) < 220);
        for (int i = 3; i < 6; i++) check(on.get(i) - on.get(i - 3) >= 999);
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
