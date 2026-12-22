package dev.crosscurrent.gui;

import java.util.Arrays;

/** Makes every sound the GUI plays. They are all calculated here, so there are no recordings. */
enum Tones {
    /** Good news: started, connected, or a machine is back. */
    GREEN_CHIME,
    /** The GUI isn't connected. */
    RED_CHIME,
    /** Two beeps: a machine is late. */
    YELLOW_BEEPS,
    /** The same beeps over a steady tone: the watchdog triggered. This is one round of it. */
    RED_ALARM;

    // The chimes: green is "ding, ding", and red drops from a high to a low note. Car chimes from around
    // 1980 were a tone of about 750 Hz.
    static final double CHIME_PITCH = 750;
    static final double RED_CHIME_HIGH = 620;
    static final double RED_CHIME_LOW = 465;
    static final double CHIME_GAP = 0.6;
    private static final int STRIKES = 2;
    /** How long it rings. Higher is longer. */
    private static final double CHIME_RING = 0.2;
    private static final double CHIME_TAIL = 1.3;

    // The beeps: two short, high beeps, in time with the flashes.
    private static final double BEEP_PITCH = 2000;
    private static final int BEEPS = 2;
    private static final double BEEP_VOLUME = 0.41;
    static final double BEEP_ON = 0.09;
    static final double BEEP_OFF = 0.07;

    // The red alarm also has a steady tone that never stops. This is one round of it, with the beeps at the start.
    // The tone has to fit a whole number of waves in a round, so nobody hears where it starts again.
    private static final double ALARM_ROUND = 2;
    private static final double STEADY_PITCH = 355;
    private static final double STEADY_VOLUME = 0.1;

    private static final double VOLUME = 0.32;
    private static final double SOFT = 0.004; // fade in and out, so it doesn't click

    /** The sound as numbers from -1 to 1. */
    double[] make() {
        double[] sound = switch (this) {
            case GREEN_CHIME -> chime(CHIME_PITCH, CHIME_PITCH);
            case RED_CHIME -> chime(RED_CHIME_HIGH, RED_CHIME_LOW);
            case YELLOW_BEEPS -> beeps();
            case RED_ALARM -> alarm();
        };
        for (int i = 0; i < sound.length; i++) sound[i] *= edges(i / (double) Sounds.RATE, sound.length / Sounds.RATE);
        return sound;
    }

    /** One round of the red alarm, made to be repeated without a gap. */
    static double[] alarm() {
        double[] sound = Arrays.copyOf(beeps(), silence(ALARM_ROUND).length);
        for (int i = 0; i < sound.length; i++) {
            sound[i] += pulseWave(STEADY_PITCH, 0.3, i / (double) Sounds.RATE) * STEADY_VOLUME;
        }
        return sound;
    }

    /**
     * Those chimes had no bell in them. They were an on/off signal that got shorter and shorter "on"
     * times after each strike. That's what makes them sound odd: the tone gets thinner and buzzier while
     * it fades, instead of just quieter.
     */
    private static double[] chime(double first, double second) {
        double[] sound = silence(CHIME_GAP + CHIME_TAIL);
        double strikeSeconds = 7 / first; // each strike builds up over about seven waves
        double before = 0;
        double width = 0; // how much of each wave is "on"
        int strike = -1;
        for (int i = 0; i < sound.length; i++) {
            double time = i / Sounds.RATE;
            int now = Math.min(STRIKES - 1, (int) (time / CHIME_GAP));
            if (now != strike) {
                strike = now;
                before = width;
            }
            double since = time - strike * CHIME_GAP;
            width = since < strikeSeconds ? before + (0.5 - before) * since / strikeSeconds
                    : 0.5 * Math.exp(-(since - strikeSeconds) / CHIME_RING);
            sound[i] = pulseWave(strike == 0 ? first : second, width, time) * VOLUME;
        }
        return sound;
    }

    /** The two beeps. They start and stop at once, with no ringing. */
    static double[] beeps() {
        double[] sound = silence(BEEPS * (BEEP_ON + BEEP_OFF) - BEEP_OFF);
        for (int i = 0; i < sound.length; i++) {
            double time = i / Sounds.RATE;
            sound[i] = pulseWave(BEEP_PITCH, 0.5, time) * BEEP_VOLUME * edges(time % (BEEP_ON + BEEP_OFF), BEEP_ON);
        }
        return sound;
    }

    /**
     * An on/off signal that is on for the given part of each wave, played through a small speaker: the
     * highest parts are softer. At half on it's a hollow tone, and below that it gets thinner and buzzier.
     */
    private static double pulseWave(double pitch, double width, double time) {
        double value = 0;
        for (int n = 1; n * pitch < 9000; n++) {
            double speaker = 1 / (1 + Math.pow(n * pitch / 2800, 2));
            value += Math.sin(Math.PI * n * width) / n * speaker * Math.cos(2 * Math.PI * n * pitch * time);
        }
        return value;
    }

    private static double edges(double time, double length) {
        return Math.max(0, Math.min(1, Math.min(time, length - time) / SOFT));
    }

    private static double[] silence(double seconds) {
        return new double[(int) (seconds * Sounds.RATE)];
    }
}
