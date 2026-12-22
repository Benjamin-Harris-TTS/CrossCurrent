package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.CueColor;

/**
 * The sounds for double flashes, like the ones in an old car: a chime for green, quick pulses for
 * yellow, and a steady tone with a chime over it for red. Everything is calculated here, so there are no recordings.
 */
final class DoubleSounds {
    // Green: "ding, ding". Car chimes from around 1980 were a tone of about 750 Hz.
    static final double CHIME_PITCH = 750;
    static final double CHIME_GAP = 0.6;
    private static final int STRIKES = 2;
    /** How long it rings. Higher is longer. */
    private static final double CHIME_RING = 0.2;
    private static final double CHIME_TAIL = 1.3;

    // Yellow: four short beeps, like a turn signal reminder.
    private static final double PULSE_PITCH = 1050;
    private static final int PULSES = 4;
    private static final double PULSE_ON = 0.055;
    private static final double PULSE_OFF = 0.045;

    // Red: a steady tone that never stops, with a quick, higher "ding-ding" over it. This is one round of
    // it. The tone has to fit a whole number of waves in a round, so nobody hears where it starts again.
    private static final double ALARM_ROUND = 2;
    private static final double ALARM_PITCH = 1000;
    private static final double ALARM_GAP = 0.2;
    private static final double ALARM_RING = 0.1;
    private static final double STEADY_PITCH = 355;
    private static final double STEADY_VOLUME = 0.1;

    private static final double VOLUME = 0.32;
    private static final double SOFT = 0.004; // fade in and out, so it doesn't click

    private DoubleSounds() {}

    /** The sound as numbers from -1 to 1. */
    static double[] of(CueColor color) {
        double[] sound = switch (color) {
            case GREEN -> chime(CHIME_PITCH, CHIME_GAP, CHIME_RING, CHIME_GAP + CHIME_TAIL);
            case YELLOW -> pulses();
            case RED -> alarm();
        };
        for (int i = 0; i < sound.length; i++) sound[i] *= edges(i / (double) Sounds.RATE, sound.length / Sounds.RATE);
        return sound;
    }

    /** One round of the red alarm, made to be repeated without a gap. */
    static double[] alarm() {
        double[] sound = chime(ALARM_PITCH, ALARM_GAP, ALARM_RING, ALARM_ROUND);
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
    private static double[] chime(double pitch, double gap, double ring, double seconds) {
        double[] sound = silence(seconds);
        double strikeSeconds = 7 / pitch; // each strike builds up over about seven waves
        double before = 0;
        double width = 0; // how much of each wave is "on"
        int strike = -1;
        for (int i = 0; i < sound.length; i++) {
            double time = i / Sounds.RATE;
            int now = Math.min(STRIKES - 1, (int) (time / gap));
            if (now != strike) {
                strike = now;
                before = width;
            }
            double since = time - strike * gap;
            width = since < strikeSeconds ? before + (0.5 - before) * since / strikeSeconds
                    : 0.5 * Math.exp(-(since - strikeSeconds) / ring);
            sound[i] = pulseWave(pitch, width, time) * VOLUME;
        }
        return sound;
    }

    private static double[] pulses() {
        double[] sound = silence(PULSES * (PULSE_ON + PULSE_OFF) - PULSE_OFF);
        for (int i = 0; i < sound.length; i++) {
            double time = i / Sounds.RATE;
            sound[i] = pulseWave(PULSE_PITCH, 0.5, time) * VOLUME * edges(time % (PULSE_ON + PULSE_OFF), PULSE_ON);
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
