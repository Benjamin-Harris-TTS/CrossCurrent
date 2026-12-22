package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The sound for machines that aren't replying. It follows the watchdog bars:
 *
 * <p>Yellow bar: two high beeps with a double yellow flash, more and more often as the time runs out.
 * <br>Red bar: the same beeps with a double red flash, over a steady tone that never stops.
 *
 * <p>The sounds themselves are made in DoubleSounds.
 */
final class Alarm {
    /** The bar turns yellow, and the beeps start, at this share of the watchdog's time. */
    static final double LATE = 0.3;
    /** Seconds from one double beep to the next, when the bar just turned yellow and right before it turns red. */
    static final double SLOWEST = 1.6;
    static final double FASTEST = 0.4;

    /** Somewhere to play sound. Writing waits while there's still enough to play, and says if it worked. */
    interface Output {
        boolean write(byte[] samples, int from, int length);

        /** Plays what's left and closes. */
        void close();
    }

    /** The sound goes out in small pieces, so everything starts, changes and stops right away. */
    static final int PIECE_MILLIS = 20;
    private static final int PIECE = (int) (Sounds.RATE * PIECE_MILLIS / 1000);
    static final int PIECE_BYTES = PIECE * 2;
    /** How much is ready to play at any time. */
    static final int BUFFER_PIECES = 5;
    private static final int TRY_AGAIN_PIECES = 25;

    private final double[] warning = DoubleSounds.warning();
    private final double[] alarm = DoubleSounds.alarm();
    private final Supplier<Output> open;
    private final Consumer<CueColor> beeps;
    private double level;
    private volatile boolean audible;
    private long lastBeeps = System.nanoTime() - 1_000_000_000_000L;

    /** Open gives a place to play sound, or null when there is none. Beeps runs every time the two beeps sound. */
    Alarm(Supplier<Output> open, Consumer<CueColor> beeps) {
        this.open = open;
        this.beeps = beeps;
        Thread thread = new Thread(this::run, "alarm");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY); // so a busy window can't make the tone stutter
        thread.start();
    }

    /** How much of the watchdog's time the most silent machine has used up: 1 or more means it triggered. */
    static double level(ClusterSnapshot s) {
        return s == null ? 0 : s.machines().stream().filter(ClusterSnapshot.Machine::watched)
                .mapToDouble(m -> m.secondsSinceReply() / s.watchdogTimeout()).max().orElse(0);
    }

    synchronized void set(double level) {
        this.level = level;
        notifyAll();
    }

    /** Whether it makes sound. The flashes have their own switch. */
    void setAudible(boolean audible) {
        this.audible = audible;
    }

    private synchronized double level() {
        return level;
    }

    private synchronized void waitUntilLate() throws InterruptedException {
        while (level < LATE) wait();
    }

    private void run() {
        try {
            while (true) {
                waitUntilLate();
                sound();
            }
        } catch (InterruptedException e) {
            // Closing.
        }
    }

    /** Plays until every machine replies in time again. Without sound it keeps the same time, for the flashes. */
    private void sound() throws InterruptedException {
        Output output = null;
        int untilTry = 0;
        double[] round = null;
        int piece = 0;
        for (double now = level(); now >= LATE; now = level()) {
            double[] sound = new double[PIECE];
            double[] wanted = now >= 1 ? alarm : warning;
            boolean fadeIn = round != wanted;
            if (fadeIn) {
                if (round != null) add(sound, round, piece, false, true);
                round = wanted;
                // A machine that's late on and off doesn't get extra beeps: it goes on where it was.
                piece = round == alarm ? 0 : (int) Math.min(1000, (System.nanoTime() - lastBeeps) / 1_000_000 / PIECE_MILLIS);
            }
            if (piece >= pieces(now)) piece = 0;
            if (piece == 0) lastBeeps = System.nanoTime();

            if (!audible) {
                untilTry = 0;
            } else if (output == null && untilTry-- <= 0) {
                output = open.get();
                fadeIn = true;
                untilTry = TRY_AGAIN_PIECES;
            }
            // What's written now is heard once the pieces before it are played, so the flash waits for that.
            if (piece == (output == null ? 0 : BUFFER_PIECES)) beeps.accept(round == alarm ? CueColor.RED : CueColor.YELLOW);
            if (output == null) {
                Thread.sleep(PIECE_MILLIS);
            } else {
                boolean muted = !audible;
                add(sound, round, piece, fadeIn, muted);
                boolean played = output.write(Sounds.samples(sound), 0, PIECE_BYTES);
                if (muted || !played) {
                    output.close();
                    output = null;
                }
            }
            piece++;
        }
        if (output == null) return;
        double[] last = new double[PIECE];
        add(last, round, piece, false, true);
        output.write(Sounds.samples(last), 0, PIECE_BYTES);
        output.close();
    }

    /** How long a round is right now, from one double beep to the next. */
    private int pieces(double level) {
        if (level >= 1) return alarm.length / PIECE;
        double seconds = SLOWEST - (SLOWEST - FASTEST) * (level - LATE) / (1 - LATE);
        return (int) Math.round(seconds * 1000 / PIECE_MILLIS);
    }

    /** Adds one piece of a round, fading in or out if asked, so it doesn't click. After its end there's silence. */
    private static void add(double[] sound, double[] round, int piece, boolean fadeIn, boolean fadeOut) {
        for (int i = 0; i < PIECE && piece * PIECE + i < round.length; i++) {
            double part = i / (double) PIECE;
            double volume = (fadeIn ? Math.min(1, part * 5) : 1) * (fadeOut ? 1 - part : 1);
            sound[i] += round[piece * PIECE + i] * volume;
        }
    }
}
