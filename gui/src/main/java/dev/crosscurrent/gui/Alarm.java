package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import java.util.function.Supplier;

/**
 * The red alarm. It sounds the whole time that a machine isn't replying: a steady tone that never
 * stops, with a two-beep chime over it every couple of seconds and a double red flash with each chime.
 * The sound itself is made in DoubleSounds.
 */
final class Alarm {
    /** Somewhere to play sound. Writing waits while there's still enough to play, and says if it worked. */
    interface Output {
        boolean write(byte[] samples, int from, int length);

        /** Plays what's left and closes. */
        void close();
    }

    /** The sound goes out in small pieces, so the alarm starts and stops right away. */
    static final int PIECE_MILLIS = 20;
    static final int PIECE_BYTES = (int) (Sounds.RATE * PIECE_MILLIS / 1000) * 2;
    /** How much is ready to play at any time. */
    static final int BUFFER_PIECES = 5;
    private static final int TRY_AGAIN_PIECES = 25;

    private final byte[] loop = Sounds.samples(DoubleSounds.alarm());
    private final int pieces = loop.length / PIECE_BYTES;
    private final Supplier<Output> open;
    private final Runnable chime;
    private boolean on;
    private volatile boolean audible;

    /** Open gives a place to play sound, or null when there is none. Chime runs with every two-beep chime. */
    Alarm(Supplier<Output> open, Runnable chime) {
        this.open = open;
        this.chime = chime;
        Thread thread = new Thread(this::run, "alarm");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY); // so a busy window can't make the tone stutter
        thread.start();
    }

    /** True while any machine has been silent for as long as the watchdog allows. */
    static boolean needed(ClusterSnapshot s) {
        return s != null && s.machines().stream()
                .anyMatch(m -> m.watched() && m.secondsSinceReply() >= s.watchdogTimeout());
    }

    synchronized void set(boolean on) {
        this.on = on;
        notifyAll();
    }

    /** Whether it makes sound. The flashes have their own switch. */
    void setAudible(boolean audible) {
        this.audible = audible;
    }

    private synchronized boolean isOn() {
        return on;
    }

    private synchronized void waitUntilOn() throws InterruptedException {
        while (!on) wait();
    }

    private void run() {
        try {
            while (true) {
                waitUntilOn();
                sound();
            }
        } catch (InterruptedException e) {
            // Closing.
        }
    }

    /** Plays the loop until the alarm is over. Without sound it keeps the same time, for the flashes. */
    private void sound() throws InterruptedException {
        Output output = null;
        int untilTry = 0;
        int piece = 0;
        for (; isOn(); piece = (piece + 1) % pieces) {
            boolean fadeIn = false;
            if (!audible) {
                untilTry = 0;
            } else if (output == null && untilTry-- <= 0) {
                output = open.get();
                fadeIn = output != null;
                untilTry = TRY_AGAIN_PIECES;
            }
            // What's written now is heard once the pieces before it are played, so the flash waits for that.
            if (piece == (output == null ? 0 : BUFFER_PIECES)) chime.run();
            if (output == null) {
                Thread.sleep(PIECE_MILLIS);
                continue;
            }
            boolean muted = !audible;
            boolean played = output.write(piece(piece, fadeIn, muted), 0, PIECE_BYTES);
            if (muted || !played) {
                output.close();
                output = null;
            }
        }
        if (output == null) return;
        output.write(piece(piece, false, true), 0, PIECE_BYTES);
        output.close();
    }

    /** One piece of the loop, fading in or out if asked, so it doesn't click. */
    private byte[] piece(int number, boolean fadeIn, boolean fadeOut) {
        byte[] piece = new byte[PIECE_BYTES];
        System.arraycopy(loop, number * PIECE_BYTES, piece, 0, PIECE_BYTES);
        if (!fadeIn && !fadeOut) return piece;
        for (int i = 0; i < PIECE_BYTES; i += 2) {
            double part = i / (double) PIECE_BYTES;
            double volume = (fadeIn ? Math.min(1, part * 5) : 1) * (fadeOut ? 1 - part : 1);
            int value = (int) ((short) (piece[i + 1] << 8 | piece[i] & 0xFF) * volume);
            piece[i] = (byte) value;
            piece[i + 1] = (byte) (value >> 8);
        }
        return piece;
    }
}
