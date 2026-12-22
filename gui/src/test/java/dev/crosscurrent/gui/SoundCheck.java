package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;

/** Checks the flashes, beeps and chimes without needing a screen or speakers. Run by SimulationCheck. */
public final class SoundCheck {
    private SoundCheck() {}

    public static void run() {
        chimesForGoodAndBadNews();
        greenForProperShutdowns();
        mutingOnlyTurnsOffTheSound();
        everyFlashIsSeen();
        alarmNeverStopsUntilItsOver();
        beepsSpeedUpUntilTheAlarm();

        for (Tones tone : Tones.values()) {
            double[] sound = tone.make();
            // It starts right with the flash, isn't too loud, and doesn't click at the start or end.
            check(loudest(sound, 0, 0.015) > 0.1 && loudest(sound, 0, 9) < 0.5);
            check(Math.abs(sound[0]) < 0.01 && Math.abs(sound[sound.length - 1]) < 0.01);
        }
        // The chime is one higher "ding" that only fades.
        double[] chime = Tones.GREEN_CHIME.make();
        check(Math.abs(pitch(chime, 0.02, 0.4) - Tones.CHIME_PITCH) < 10);
        for (double t = 0.02; t < 1.1; t += 0.1) check(loudness(chime, t + 0.1, t + 0.15) < loudness(chime, t, t + 0.05));
        check(loudness(chime, 1.2, 1.29) < 0.002);
    }

    /** Data with one entry for each machine: how long it hasn't replied. */
    private static ClusterSnapshot machines(double... silent) {
        ClusterSnapshot.Machine[] all = new ClusterSnapshot.Machine[silent.length];
        for (int i = 0; i < silent.length; i++) all[i] = machine(i, silent[i], silent[i] < 10, false, false);
        return with(all);
    }

    private static ClusterSnapshot.Machine machine(int number, double silent, boolean online, boolean drained, boolean off) {
        double[] none = {};
        return new ClusterSnapshot.Machine("vm-" + number, "", online, silent, true, drained, off, 0, 0, 0, 0, 0, none, none, none, none);
    }

    private static ClusterSnapshot with(ClusterSnapshot.Machine... machines) {
        return new ClusterSnapshot("", 10, List.of(machines), List.of(), List.of(), List.of(), List.of(), List.of(), null);
    }

    /** Green for a proper shutdown and for coming back, but not for a crash. */
    private static void greenForProperShutdowns() {
        StringBuilder heard = new StringBuilder();
        Status status = new Status(() -> heard.append("green "));
        status.start(0);
        heard.setLength(0);
        var fine = machine(1, 0, true, false, false);
        // Being emptied is nothing special. Turning off is, and so is coming back, once each.
        expect("", heard, () -> status.update(with(machine(0, 0, true, false, false), fine), 1));
        expect("", heard, () -> status.update(with(machine(0, 0, true, true, false), fine), 2));
        expect("green ", heard, () -> status.update(with(machine(0, 1, false, true, true), fine), 3));
        expect("", heard, () -> status.update(with(machine(0, 50, false, true, true), fine), 53));
        expect("green ", heard, () -> status.update(with(machine(0, 0, true, false, false), fine), 54));
        expect("", heard, () -> status.update(with(machine(0, 0, true, false, false), fine), 55));
        // A drained machine that crashes is no emergency, but no good news either. Being back is.
        expect("", heard, () -> status.update(with(machine(0, 0, true, true, false), fine), 56));
        expect("", heard, () -> status.update(with(machine(0, 20, false, true, false), fine), 76));
        expect("green ", heard, () -> status.update(with(machine(0, 0, true, true, false), fine), 77));
        // A crash: no green until it's back, also when its leases are safe on another machine by then.
        expect("yellow", heard, () -> status.update(with(machine(0, 5, false, false, false), fine), 82));
        expect("", heard, () -> status.update(with(machine(0, 12, false, true, false), fine), 89));
        expect("green ", heard, () -> status.update(with(machine(0, 0, true, false, false), fine), 95));
        // The whole cluster at once is one chime. New and removed machines don't chime.
        expect("green ", heard, () -> status.update(with(machine(0, 0, false, true, true), machine(1, 0, false, true, true)), 100));
        expect("green ", heard, () -> status.update(with(machine(0, 0, true, false, false), fine), 110));
        expect("", heard, () -> status.update(with(machine(0, 0, true, false, false), fine, machine(2, 0, true, false, false)), 111));
        expect("", heard, () -> status.update(with(fine), 112));
        // Something that changed while it wasn't connected only gives the chime for connecting.
        expect("red", heard, () -> status.update(null, 120));
        expect("green ", heard, () -> status.update(with(machine(1, 3, false, true, true)), 121));
        expect("", heard, () -> status.update(with(machine(1, 3, false, true, true)), 122));
    }

    private static void chimesForGoodAndBadNews() {
        StringBuilder heard = new StringBuilder();
        Status status = new Status(() -> heard.append("green "));
        // Quiet until the window is open. Then green for starting, and not again when it connects right after.
        expect("", heard, () -> status.update(null, 99));
        status.start(100);
        expect("green ", heard, () -> status.update(null, 101));
        expect("", heard, () -> status.update(machines(0, 0, 0), 102));
        expect("yellow", heard, () -> status.update(machines(0, 4, 0), 110));
        expect("", heard, () -> status.update(machines(0, 0, 0), 111)); // only late, so no green
        // Green when a machine comes back after the red alarm, for each one, but not when it's removed.
        expect("red", heard, () -> status.update(machines(0, 10, 12), 120));
        expect("green red", heard, () -> status.update(machines(0, 0, 13), 121));
        expect("red", heard, () -> status.update(machines(0, 0, 14), 122));
        expect("green ", heard, () -> status.update(machines(0, 0, 0), 123));
        expect("red", heard, () -> status.update(machines(0, 0, 11), 130));
        expect("", heard, () -> status.update(machines(0, 0), 131));
        expect("", heard, () -> status.update(machines(0, 0, 0), 132));
        // The red alarm right when the connection is lost, for as long as it's gone, and green when it's back.
        for (double t = 200; t < 230; t++) {
            double now = t;
            expect("red", heard, () -> status.update(null, now));
        }
        expect("green ", heard, () -> status.update(machines(0), 230));
        // Started with nothing to connect to: green, then red after a moment, then green once it's there.
        Status alone = new Status(() -> heard.append("green "));
        alone.start(0);
        expect("green ", heard, () -> alone.update(null, 4.9));
        expect("red", heard, () -> alone.update(null, 5));
        expect("green ", heard, () -> alone.update(machines(0), 11));
    }

    /** Muting keeps the alarm going without sound, and only for what's wrong right now. */
    private static void mutingOnlyTurnsOffTheSound() {
        StringBuilder heard = new StringBuilder();
        Status status = new Status(() -> heard.append("green "));
        status.start(0);
        heard.setLength(0);
        expectSound(status, "", heard, 1, 0, 0);
        check(!status.hasTrouble());
        // Red: the alarm goes on, only muted, for as long as it takes.
        expectSound(status, "red", heard, 10, 11, 0);
        check(status.hasTrouble() && !status.allMuted());
        status.setMuted(true);
        for (int t = 11; t < 100; t++) expectSound(status, "red muted", heard, t, t, 0);
        check(status.allMuted());
        // Another machine is always heard, first yellow and then red. After it's fine, the first is still muted.
        expectSound(status, "yellow", heard, 101, 101, 3);
        check(!status.allMuted());
        expectSound(status, "red", heard, 108, 108, 10);
        expectSound(status, "green red muted", heard, 109, 109, 0);
        // The same button lets it be heard again.
        status.setMuted(false);
        expectSound(status, "red", heard, 110, 110, 0);
        status.setMuted(true);
        expectSound(status, "red muted", heard, 111, 111, 0);
        // When it's back and fails again, it's a new alarm, right from yellow. Muting that doesn't mute the red after it.
        expectSound(status, "green ", heard, 112, 0, 0);
        check(!status.hasTrouble());
        expectSound(status, "yellow", heard, 115, 3, 0);
        status.setMuted(true);
        expectSound(status, "yellow muted", heard, 121.9, 9.9, 0);
        expectSound(status, "red", heard, 122, 10, 0);
        expectSound(status, "green ", heard, 123, 0, 0);
        // A slow machine that's late on and off stays muted, until it was fine for a while.
        expectSound(status, "yellow", heard, 130, 3.1, 0);
        status.setMuted(true);
        for (int t = 131; t < 160; t++) expectSound(status, t % 2 == 0 ? "yellow muted" : "", heard, t, t % 2 == 0 ? 3.1 : 2.9, 0);
        for (int t = 160; t < 166; t++) expectSound(status, "", heard, t, 0, 0);
        check(!status.hasTrouble());
        expectSound(status, "yellow", heard, 170, 3.1, 0);
        // Not connected: muted until it's connected, and heard the next time.
        expectSound(status, "red", heard, 200);
        status.setMuted(true);
        expectSound(status, "red muted", heard, 300);
        expectSound(status, "green ", heard, 301, 0, 0);
        expectSound(status, "red", heard, 302);
    }

    /** What sounds with these machines, or without a connection if there are none. */
    private static void expectSound(Status status, String wanted, StringBuilder heard, double now, double... silent) {
        String muted = wanted.endsWith(" muted") ? " muted" : "";
        expect(wanted.substring(0, wanted.length() - muted.length()), heard,
                () -> status.update(silent.length == 0 ? null : machines(silent), now));
        check(status.isMuted() == !muted.isEmpty());
    }

    private static void expect(String wanted, StringBuilder heard, java.util.function.DoubleSupplier update) {
        double level = update.getAsDouble();
        String got = heard + (level >= 1 ? "red" : level >= Alarm.LATE ? "yellow" : "");
        heard.setLength(0);
        if (!got.equals(wanted)) throw new AssertionError("expected '" + wanted + "' but got '" + got + "'");
    }

    /** What the GUI would sound for this data: red, yellow, or null for nothing. */
    public static CueColor alarmFor(ClusterSnapshot snapshot) {
        Status status = new Status(() -> { });
        status.start(0);
        double level = status.update(snapshot, 1);
        return level >= 1 ? CueColor.RED : level >= Alarm.LATE ? CueColor.YELLOW : null;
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
        }, color -> {
            check(color == CueColor.RED);
            rounds.incrementAndGet();
        });
        alarm.setAudible(true);
        try {
            Thread.sleep(100);
            check(speakers.isEmpty() && rounds.get() == 0);
            for (int i = 0; i < 10; i++) { // it's told again and again while it lasts
                alarm.set(1);
                Thread.sleep(500);
                if (i == 0) check(speakers.size() == 1 && rounds.get() == 1);
            }
            alarm.set(0);
            Thread.sleep(150);
            check(speakers.size() == 1 && speakers.get(0).closed && rounds.get() == 3);
            double[] sound = speakers.get(0).sound();
            check(sound.length / Sounds.RATE > 4.9 && sound.length / Sounds.RATE < 5.3);
            for (double t = 0.02; t < 4.9; t += 0.02) check(loudness(sound, t, t + 0.02) > 0.03);
            for (double round = 0; round < 4; round += 2) {
                for (double beep : new double[] {0, Tones.BEEP_ON + Tones.BEEP_OFF}) {
                    check(loudness(sound, round + beep + 0.01, round + beep + 0.05) > 3 * loudness(sound, round + 1.5, round + 1.9));
                }
            }
            // Between the beeps and after them there's only the steady tone: these beeps don't ring like the chime.
            double quiet = loudness(sound, 1.5, 1.9);
            check(loudness(sound, Tones.BEEP_ON + 0.005, Tones.BEEP_ON + 0.065) < quiet * 1.1);
            check(loudness(sound, 0.26, 0.4) < quiet * 1.1);
            double jump = 0;
            for (int i = 1; i < sound.length; i++) jump = Math.max(jump, Math.abs(sound[i] - sound[i - 1]));
            double[] once = Tones.alarm();
            double normal = 0;
            for (int i = 1; i < once.length; i++) normal = Math.max(normal, Math.abs(once[i] - once[i - 1]));
            check(jump < normal * 1.05); // no clicks where the round starts again
            check(Math.abs(sound[sound.length - 1]) < 0.01);

            // Turning the sound off keeps the flashes, and turning it back on carries on. So do new speakers.
            alarm.set(1);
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
            alarm.set(0);
            Thread.sleep(150);
            check(speakers.get(3).closed);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** When double beeps start in a recording, in seconds. */
    private static List<Double> doubleBeeps(double[] sound) {
        List<Double> starts = new java.util.ArrayList<>();
        double last = -1;
        for (int i = 0; i < sound.length; i++) {
            if (Math.abs(sound[i]) < 0.2) continue;
            double time = i / (double) Sounds.RATE;
            // The second beep of a double starts 0.16 seconds after the first.
            if (starts.isEmpty() || time - last > 0.05 && time - starts.get(starts.size() - 1) > 0.3) starts.add(time);
            last = time;
        }
        return starts;
    }

    /** Seven seconds from a bar turning yellow to red: double beeps faster and faster, then the steady tone. */
    private static void beepsSpeedUpUntilTheAlarm() {
        List<Recorder> speakers = new CopyOnWriteArrayList<>();
        List<CueColor> flashes = new CopyOnWriteArrayList<>();
        Alarm alarm = new Alarm(() -> {
            speakers.add(new Recorder());
            return speakers.get(speakers.size() - 1);
        }, flashes::add);
        alarm.setAudible(true);
        try {
            alarm.set(0.29);
            Thread.sleep(200);
            check(speakers.isEmpty() && flashes.isEmpty());
            long start = System.nanoTime();
            for (int i = 0; i <= 28; i++) {
                alarm.set(0.3 + i * 0.025);
                Thread.sleep(Math.max(0, (i + 1) * 250 - (System.nanoTime() - start) / 1_000_000));
            }
            Thread.sleep(1000);
            alarm.set(0);
            Thread.sleep(200);
            check(speakers.size() == 1 && speakers.get(0).closed);
            double[] sound = speakers.get(0).sound();
            // Red starts where the silences end, because its tone never stops. It takes over right at 10 seconds.
            double red = 0;
            for (double t = 0; t < 7.9; t += 0.01) if (loudness(sound, t, t + 0.01) < 0.0001) red = t + 0.01;
            check(Math.abs(red - 7) < 0.15 && loudness(sound, red + 0.3, red + 0.9) > 0.05);
            check(flashes.get(flashes.size() - 1) == CueColor.RED && flashes.indexOf(CueColor.RED) == flashes.size() - 1);

            // Each gap is shorter than the one before, from about 1.5 seconds to about half a second.
            List<Double> beeps = doubleBeeps(Arrays.copyOf(sound, (int) (red * Sounds.RATE)));
            System.out.println("Double beeps at " + beeps.stream().map(t -> String.format(java.util.Locale.ROOT, "%.1f", t + 3)).toList()
                    + String.format(java.util.Locale.ROOT, " seconds without a reply, and red at %.1f", red + 3));
            check(beeps.size() >= 7 && beeps.get(0) < 0.02 && beeps.get(1) - beeps.get(0) > 1.2);
            for (int i = 2; i < beeps.size(); i++) check(beeps.get(i) - beeps.get(i - 1) < beeps.get(i - 1) - beeps.get(i - 2) + 0.001);
            check(beeps.get(beeps.size() - 1) - beeps.get(beeps.size() - 2) < 0.6 && loudness(sound, 0.4, 1) < 0.0001);

            // A slow machine that's just late again and again doesn't make it beep faster than the slowest speed.
            flashes.clear();
            Thread.sleep(1700);
            for (int i = 0; i < 40; i++) {
                alarm.set(i % 2 == 0 ? 0.31 : 0.29);
                Thread.sleep(100);
            }
            alarm.set(0);
            check(flashes.size() >= 2 && flashes.size() <= 3);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** When the window changed, and to which color. Null is back to normal. */
    private record Change(long at, CueColor color) {}

    /** Doubles as fast as right before the red alarm: every flash is on its own, and nothing falls behind. */
    private static void everyFlashIsSeen() {
        List<Change> changes = new CopyOnWriteArrayList<>();
        AtomicReference<Flashes> flashes = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> flashes.set(new Flashes(
                    color -> changes.add(new Change(System.nanoTime() / 1_000_000, color)))));
            for (int i = 0; i < 10; i++) {
                CueColor color = i == 9 ? CueColor.RED : CueColor.YELLOW;
                SwingUtilities.invokeAndWait(() -> flashes.get().flash(color));
                Thread.sleep(400);
                check(changes.size() == (i + 1) * 4 && changes.get(i * 4).color == color);
                check(changes.get(i * 4 + 1).color == null && changes.get(i * 4 + 3).color == null);
                check(changes.get(i * 4 + 2).at - changes.get(i * 4).at < 220);
            }
            // Turning them off stops the ones that were still to come.
            changes.clear();
            SwingUtilities.invokeAndWait(() -> {
                for (int i = 0; i < 5; i++) flashes.get().flash(CueColor.RED);
                flashes.get().setOn(false);
                flashes.get().flash(CueColor.RED);
            });
            Thread.sleep(500);
            check(changes.size() == 2 && changes.get(1).color == null);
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
    private static double pitch(double[] sound, double from, double to) {
        int count = 0;
        for (int i = (int) (from * Sounds.RATE); i < to * Sounds.RATE; i++) if (sound[i - 1] < 0 && sound[i] >= 0) count++;
        return count / (to - from);
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("expected true");
    }
}
