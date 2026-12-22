package dev.crosscurrent.gui;

import java.util.Arrays;

/** Makes every sound the GUI plays. They are all calculated here, so there are no recordings. */
enum Tones {
    /** Good news: started, connected, or a machine is back. */
    GREEN_CHIME,
    /** Two beeps: a machine is late. */
    YELLOW_BEEPS,
    /** The same beep nonstop over a steady tone: the watchdog triggered, or the GUI isn't connected. This is one round of it. */
    RED_ALARM;

    // The chime: one "ding", like in an old car but higher.
    static final double CHIME_PITCH = 1250;
    /** How long it rings. Higher is longer. */
    private static final double CHIME_RING = 0.2;
    private static final double CHIME_TAIL = 1.3;

    // The beeps: short and high. Yellow has two at a time, and red has them nonstop.
    private static final double BEEP_PITCH = 2000;
    private static final int YELLOW_COUNT = 2;
    private static final double BEEP_VOLUME = 0.41;
    static final double BEEP_ON = 0.09;
    static final double BEEP_OFF = 0.07;

    // The red alarm repeats one round. The beeps in it are all the same distance apart, also from the last one
    // to the first one of the next round. It also has a steady tone that never stops, with a whole number of
    // waves in a round, so nobody hears where it starts again.
    private static final int RED_COUNT = 12;
    static final double ALARM_ROUND = RED_COUNT * (BEEP_ON + BEEP_OFF);
    private static final double STEADY_PITCH = Math.round(355 * ALARM_ROUND) / ALARM_ROUND;
    private static final double STEADY_VOLUME = 0.1;

    private static final double VOLUME = 0.32;
    private static final double SOFT = 0.004; // fade in and out, so it doesn't click

    /** The sound as numbers from -1 to 1. */
    double[] make() {
        double[] sound = switch (this) {
            case GREEN_CHIME -> chime();
            case YELLOW_BEEPS -> beeps(YELLOW_COUNT);
            case RED_ALARM -> alarm();
        };
        for (int i = 0; i < sound.length; i++) sound[i] *= edges(i / (double) Sounds.RATE, sound.length / Sounds.RATE);
        return sound;
    }

    /** One round of the red alarm, made to be repeated without a gap. */
    static double[] alarm() {
        double[] sound = Arrays.copyOf(beeps(RED_COUNT), silence(ALARM_ROUND).length);
        for (int i = 0; i < sound.length; i++) {
            sound[i] += pulseWave(STEADY_PITCH, 0.3, i / (double) Sounds.RATE) * STEADY_VOLUME;
        }
        return sound;
    }

    /**
     * Old car chimes had no bell in them. They were an on/off signal that got shorter and shorter "on"
     * times after the strike. That's what makes them sound odd: the tone gets thinner and buzzier while
     * it fades, instead of just quieter.
     */
    private static double[] chime() {
        double[] sound = silence(CHIME_TAIL);
        double strikeSeconds = 7 / CHIME_PITCH; // it builds up over about seven waves
        for (int i = 0; i < sound.length; i++) {
            double time = i / Sounds.RATE;
            // How much of each wave is "on".
            double width = time < strikeSeconds ? 0.5 * time / strikeSeconds
                    : 0.5 * Math.exp(-(time - strikeSeconds) / CHIME_RING);
            sound[i] = pulseWave(CHIME_PITCH, width, time) * VOLUME;
        }
        return sound;
    }

    /** The two beeps of the yellow warning. */
    static double[] warning() {
        return beeps(YELLOW_COUNT);
    }

    /** Beeps that start and stop at once, with no ringing. */
    private static double[] beeps(int count) {
        double[] sound = silence(count * (BEEP_ON + BEEP_OFF) - BEEP_OFF);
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
