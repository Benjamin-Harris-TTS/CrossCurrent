package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.util.Arrays;

/**
 * The sounds for double flashes, like the ones in an old car: a chime for green, quick pulses for
 * yellow, and a steady tone with two high beeps over it for red. Everything is calculated here, so there are no recordings.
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

    // Red: a steady tone that never stops, with two short, high beeps over it, in time with the flashes.
    // This is one round of it. The tone has to fit a whole number of waves in a round, so nobody hears
    // where it starts again.
    private static final double ALARM_ROUND = 2;
    private static final double ALARM_PITCH = 2000;
    private static final int ALARM_BEEPS = 2;
    private static final double ALARM_VOLUME = 0.41;
    static final double ALARM_ON = 0.09;
    static final double ALARM_OFF = 0.07;
    private static final double STEADY_PITCH = 355;
    private static final double STEADY_VOLUME = 0.1;

    private static final double VOLUME = 0.32;
    private static final double SOFT = 0.004; // fade in and out, so it doesn't click

    private DoubleSounds() {}

    /** The sound as numbers from -1 to 1. */
    static double[] of(CueColor color) {
        double[] sound = switch (color) {
            case GREEN -> chime();
            case YELLOW -> beeps(PULSES, PULSE_PITCH, PULSE_ON, PULSE_OFF, VOLUME);
            case RED -> alarm();
        };
        for (int i = 0; i < sound.length; i++) sound[i] *= edges(i / (double) Sounds.RATE, sound.length / Sounds.RATE);
        return sound;
    }

    /** One round of the red alarm, made to be repeated without a gap. */
    static double[] alarm() {
        double[] beeps = beeps(ALARM_BEEPS, ALARM_PITCH, ALARM_ON, ALARM_OFF, ALARM_VOLUME);
        double[] sound = Arrays.copyOf(beeps, silence(ALARM_ROUND).length);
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
    private static double[] chime() {
        double[] sound = silence(CHIME_GAP + CHIME_TAIL);
        double strikeSeconds = 7 / CHIME_PITCH; // each strike builds up over about seven waves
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
            sound[i] = pulseWave(CHIME_PITCH, width, time) * VOLUME;
        }
        return sound;
    }

    /** Short beeps that start and stop at once, with no ringing. */
    private static double[] beeps(int count, double pitch, double on, double off, double volume) {
        double[] sound = silence(count * (on + off) - off);
        for (int i = 0; i < sound.length; i++) {
            double time = i / Sounds.RATE;
            sound[i] = pulseWave(pitch, 0.5, time) * volume * edges(time % (on + off), on);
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
