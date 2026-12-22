package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import dev.crosscurrent.link.ClusterSnapshot.Cue;
import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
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
        alarmNeverStopsUntilItsOver();
        check(Cues.flashes(new Cue(1, CueColor.RED, 2)) == 2 && Cues.flashes(new Cue(1, CueColor.RED, 1_000_000)) == 3);

        int lastPitch = 0;
        for (CueColor color : CueColor.values()) {
            double[] beep = Sounds.beep(color);
            // Red is the lowest and green the highest, so they can be told apart by ear.
            check(pitch(beep) > lastPitch * 1.3);
            lastPitch = pitch(beep);
            for (double[] sound : List.of(beep, DoubleSounds.of(color))) {
                // It starts right with the flash, isn't too loud, and doesn't click at the start or end.
                check(loudest(sound, 0, 0.015) > 0.1 && loudest(sound, 0, 9) < 0.5);
                check(Math.abs(sound[0]) < 0.01 && Math.abs(sound[sound.length - 1]) < 0.01);
            }
        }

        // The chime is struck twice, and fades after each strike.
        double[] chime = DoubleSounds.of(CueColor.GREEN);
        double again = DoubleSounds.CHIME_GAP;
        check(Math.abs(pitch(Arrays.copyOf(chime, chime.length / 4)) - DoubleSounds.CHIME_PITCH) < 10);
        for (double strike : new double[] {0, again}) {
            check(loudness(chime, strike + 0.02, strike + 0.07) > 5 * loudness(chime, strike + again - 0.06, strike + again - 0.01));
        }
        check(loudness(chime, again + 1.2, again + 1.29) < 0.002);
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

    /** Whether the GUI would sound the alarm for this data. */
    public static boolean alarmFor(ClusterSnapshot snapshot) {
        return Alarm.needed(snapshot);
    }

    /** Speakers that write down what they play, at the speed of real ones. */
    private static final class Recorder implements Alarm.Output {
        final java.io.ByteArrayOutputStream heard = new java.io.ByteArrayOutputStream();
        final long start = System.nanoTime();
        volatile boolean closed;
        volatile boolean broken;

        @Override
        public boolean write(byte[] samples, int from, int length) {
            if (broken) return false;
            heard.write(samples, from, length);
            double ahead = heard.size() / 2 / Sounds.RATE - (System.nanoTime() - start) / 1e9;
            try {
                Thread.sleep(Math.max(0, (long) (ahead * 1000) - Alarm.PIECE_MILLIS * Alarm.BUFFER_PIECES));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return true;
        }

        @Override
        public void close() {
            closed = true;
        }

        double[] sound() {
            byte[] bytes = heard.toByteArray();
            double[] sound = new double[bytes.length / 2];
            for (int i = 0; i < sound.length; i++) {
                sound[i] = (short) (bytes[i * 2 + 1] << 8 | bytes[i * 2] & 0xFF) / (double) Short.MAX_VALUE;
            }
            return sound;
        }
    }

    /** The tone has no gaps, there are two beeps every round, and it starts and stops right away. */
    private static void alarmNeverStopsUntilItsOver() {
        List<Recorder> speakers = new CopyOnWriteArrayList<>();
        AtomicInteger rounds = new AtomicInteger();
        Alarm alarm = new Alarm(() -> {
            speakers.add(new Recorder());
            return speakers.get(speakers.size() - 1);
        }, rounds::incrementAndGet);
        alarm.setAudible(true);
        try {
            Thread.sleep(100);
            check(speakers.isEmpty() && rounds.get() == 0);
            for (int i = 0; i < 10; i++) { // it's told again and again while it lasts
                alarm.set(true);
                Thread.sleep(500);
                if (i == 0) check(speakers.size() == 1 && rounds.get() == 1);
            }
            alarm.set(false);
            Thread.sleep(150);
            check(speakers.size() == 1 && speakers.get(0).closed && rounds.get() == 3);
            double[] sound = speakers.get(0).sound();
            check(sound.length / Sounds.RATE > 4.9 && sound.length / Sounds.RATE < 5.3);
            for (double t = 0.02; t < 4.9; t += 0.02) check(loudness(sound, t, t + 0.02) > 0.03);
            for (double round = 0; round < 4; round += 2) {
                for (double beep : new double[] {0, DoubleSounds.ALARM_ON + DoubleSounds.ALARM_OFF}) {
                    check(loudness(sound, round + beep + 0.01, round + beep + 0.05) > 3 * loudness(sound, round + 1.5, round + 1.9));
                }
            }
            // Between the beeps and after them there's only the steady tone: these beeps don't ring like the chime.
            double quiet = loudness(sound, 1.5, 1.9);
            check(loudness(sound, DoubleSounds.ALARM_ON + 0.005, DoubleSounds.ALARM_ON + 0.065) < quiet * 1.1);
            check(loudness(sound, 0.26, 0.4) < quiet * 1.1);
            double jump = 0;
            for (int i = 1; i < sound.length; i++) jump = Math.max(jump, Math.abs(sound[i] - sound[i - 1]));
            double[] once = DoubleSounds.alarm();
            double normal = 0;
            for (int i = 1; i < once.length; i++) normal = Math.max(normal, Math.abs(once[i] - once[i - 1]));
            check(jump < normal * 1.05); // no clicks where the round starts again
            check(Math.abs(sound[sound.length - 1]) < 0.01);

            // Turning the sound off keeps the flashes, and turning it back on carries on. So do new speakers.
            alarm.set(true);
            Thread.sleep(300);
            alarm.setAudible(false);
            Thread.sleep(2300);
            check(speakers.size() == 2 && speakers.get(1).closed && rounds.get() == 5);
            alarm.setAudible(true);
            Thread.sleep(100);
            check(speakers.size() == 3 && !speakers.get(2).closed);
            speakers.get(2).broken = true;
            Thread.sleep(900);
            check(speakers.size() == 4 && !speakers.get(3).closed);
            alarm.set(false);
            Thread.sleep(150);
            check(speakers.get(3).closed);
        } catch (InterruptedException e) {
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

    /** The loudest point between two times in seconds. */
    private static double loudest(double[] sound, double from, double to) {
        double most = 0;
        for (int i = (int) (from * Sounds.RATE); i < Math.min(sound.length, to * Sounds.RATE); i++) {
            most = Math.max(most, Math.abs(sound[i]));
        }
        return most;
    }

    /** How loud it is on average, which is closer to what you hear than the highest point. */
    private static double loudness(double[] sound, double from, double to) {
        double[] part = Arrays.copyOfRange(sound, (int) (from * Sounds.RATE), (int) (to * Sounds.RATE));
        return Math.sqrt(Arrays.stream(part).map(v -> v * v).average().orElseThrow());
    }

    /** Counts how often the wave goes from below zero to above it each second. */
    private static int pitch(double[] sound) {
        int count = 0;
        for (int i = 1; i < sound.length; i++) if (sound[i - 1] < 0 && sound[i] >= 0) count++;
        return (int) (count * Sounds.RATE / sound.length);
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("expected true");
    }
}
