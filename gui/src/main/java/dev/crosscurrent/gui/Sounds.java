package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.Cue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.prefs.Preferences;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.swing.SwingUtilities;

/** A beep for every flash: low for red, middle for yellow, high for green. Made here, so there are no sound files. */
final class Sounds {
    static final float RATE = 44_100;
    private static final int BEEP_MILLIS = 90;
    private static final double VOLUME = 0.3;
    private static final Preferences PREFS = Preferences.userRoot().node("dev/crosscurrent/gui");

    private final ExecutorService player = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "cue-sound"); // one each, so a beep never waits for another
        thread.setDaemon(true);
        return thread;
    });
    private final Consumer<Boolean> worked;
    private boolean on = PREFS.getBoolean("sound", true);

    /** After each try, says on the UI thread whether the sound could be played. */
    Sounds(Consumer<Boolean> worked) {
        this.worked = worked;
    }

    boolean isOn() {
        return on;
    }

    void setOn(boolean on) {
        this.on = on;
        PREFS.putBoolean("sound", on);
    }

    void play(Cue cue) {
        if (!on) return;
        player.execute(() -> {
            boolean played = playNow(samples(cue));
            SwingUtilities.invokeLater(() -> worked.accept(played));
        });
    }

    private static boolean playNow(byte[] samples) {
        AudioFormat format = new AudioFormat(RATE, 16, 1, true, false);
        try (SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
            line.open(format);
            line.start();
            line.write(samples, 0, samples.length);
            line.drain();
            return true;
        } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) {
            return false; // no speakers, which is common on servers and over Remote Desktop
        }
    }

    /** 16-bit mono sound with one beep for each flash, in time with them. */
    static byte[] samples(Cue cue) {
        double pitch = switch (cue.color()) {
            case RED -> 330;
            case YELLOW -> 587;
            case GREEN -> 880;
        };
        int gap = (int) (RATE * (Cues.ON_MILLIS + Cues.OFF_MILLIS) / 1000);
        int beep = (int) (RATE * BEEP_MILLIS / 1000);
        int soft = (int) (RATE * 0.005); // fade in and out, so it doesn't click
        byte[] samples = new byte[((Cues.flashes(cue) - 1) * gap + beep) * 2];
        for (int flash = 0; flash < Cues.flashes(cue); flash++) {
            for (int i = 0; i < beep; i++) {
                double fade = Math.min(1, Math.min(i, beep - i) / (double) soft);
                double angle = 2 * Math.PI * pitch * i / RATE;
                // A little of the next octave makes low beeps easier to hear on small speakers.
                double wave = 0.8 * Math.sin(angle) + 0.2 * Math.sin(2 * angle);
                int value = (int) (wave * fade * VOLUME * Short.MAX_VALUE);
                int at = (flash * gap + i) * 2;
                samples[at] = (byte) value;
                samples[at + 1] = (byte) (value >> 8);
            }
        }
        return samples;
    }
}
