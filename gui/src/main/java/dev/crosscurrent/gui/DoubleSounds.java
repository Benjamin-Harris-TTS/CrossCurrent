package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.util.Random;

/**
 * The sounds for double flashes, like the ones in an old car: a chime for green, quick pulses for
 * yellow and a harsh buzzer for red. Everything is calculated here, so there are no recordings.
 */
final class DoubleSounds {
    // Green: "ding, ding". Car chimes from around 1980 were a tone of about 750 Hz.
    static final double CHIME_PITCH = 750;
    static final double CHIME_GAP = 0.6;
    private static final int CHIME_STRIKES = 2;
    /** How long it rings. Higher is longer. */
    private static final double CHIME_RING = 0.2;
    private static final double CHIME_TAIL = 1.3;

    // Yellow: four short beeps, like a turn signal reminder.
    private static final double PULSE_PITCH = 1050;
    private static final int PULSES = 4;
    private static final double PULSE_ON = 0.055;
    private static final double PULSE_OFF = 0.045;

    // Red: two short buzzes, like leaving the key in.
    private static final double BUZZ_PITCH = 145;
    private static final int BUZZES = 2;
    private static final double BUZZ_ON = 0.24;
    private static final double BUZZ_OFF = 0.09;

    private static final double VOLUME = 0.32;
    private static final double SOFT = 0.004; // fade in and out, so it doesn't click

    private DoubleSounds() {}

    /** The sound as numbers from -1 to 1. */
    static double[] of(CueColor color) {
        return switch (color) {
            case GREEN -> chime();
            case YELLOW -> pulses();
            case RED -> buzzer();
        };
    }

    /**
     * Those chimes had no bell in them. They were an on/off signal that got shorter and shorter "on"
     * times after each strike. That's what makes them sound odd: the tone gets thinner and buzzier while
     * it fades, instead of just quieter.
     */
    private static double[] chime() {
        double[] sound = silence((CHIME_STRIKES - 1) * CHIME_GAP + CHIME_TAIL);
        double strikeSeconds = 7 / CHIME_PITCH; // each strike builds up over about seven waves
        double before = 0;
        double width = 0; // how much of each wave is "on"
        int strike = -1;
        for (int i = 0; i < sound.length; i++) {
            double time = i / Sounds.RATE;
            int now = Math.min(CHIME_STRIKES - 1, (int) (time / CHIME_GAP));
            if (now != strike) {
                strike = now;
                before = width;
            }
            double since = time - strike * CHIME_GAP;
            width = since < strikeSeconds ? before + (0.5 - before) * since / strikeSeconds
                    : 0.5 * Math.exp(-(since - strikeSeconds) / CHIME_RING);
            sound[i] = pulseWave(CHIME_PITCH, width, time) * VOLUME * edges(time, sound.length / Sounds.RATE);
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

    /** A metal strip rattling against a contact: a low, rough buzz that's never perfectly even. */
    private static double[] buzzer() {
        double[] sound = silence(BUZZES * (BUZZ_ON + BUZZ_OFF) - BUZZ_OFF);
        Random rattle = new Random(1); // the same every time
        double wave = 0;
        double pitch = BUZZ_PITCH;
        double strength = 1;
        for (int i = 0; i < sound.length; i++) {
            double before = wave;
            wave += pitch / Sounds.RATE;
            if ((int) wave != (int) before) {
                pitch = BUZZ_PITCH * (1 + (rattle.nextDouble() - 0.5) * 0.04);
                strength = 0.85 + rattle.nextDouble() * 0.15;
            }
            double value = 0;
            // Loudest around 1500 Hz, so small speakers can play it.
            for (int n = 1; n <= 28; n++) {
                double off = (n * BUZZ_PITCH - 1500) / 1300;
                value += Math.sin(2 * Math.PI * n * wave + n * n * 0.35) / (1 + off * off);
            }
            double time = i / Sounds.RATE;
            sound[i] = value / 9 * strength * VOLUME * edges(time % (BUZZ_ON + BUZZ_OFF), BUZZ_ON);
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
