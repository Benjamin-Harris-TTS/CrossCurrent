package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.Cue;
import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.prefs.Preferences;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.swing.SwingUtilities;

/**
 * The sound for every cue. Single flashes get a short beep: low for red, middle for yellow, high for
 * green. Double flashes have their own sounds, see DoubleSounds. The alarm that keeps going is in
 * Alarm. There are no sound files.
 */
final class Sounds {
    static final float RATE = 44_100;
    private static final AudioFormat FORMAT = new AudioFormat(RATE, 16, 1, true, false);
    private static final int BEEP_MILLIS = 90;
    private static final double VOLUME = 0.3;
    private static final Preferences PREFS = Preferences.userRoot().node("dev/crosscurrent/gui");

    private final ExecutorService player = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "cue-sound"); // one each, so a beep never waits for another
        thread.setDaemon(true);
        return thread;
    });
    private final Consumer<Boolean> worked;
    /** Made once at the start, so a cue never waits for its sound. */
    private final Map<CueColor, byte[]> singles = new EnumMap<>(CueColor.class);
    private final Map<CueColor, byte[]> doubles = new EnumMap<>(CueColor.class);
    private boolean on = PREFS.getBoolean("sound", true);

    /** After each try, says on the UI thread whether the sound could be played. */
    Sounds(Consumer<Boolean> worked) {
        this.worked = worked;
        for (CueColor color : CueColor.values()) {
            singles.put(color, samples(beep(color)));
            doubles.put(color, samples(DoubleSounds.of(color)));
        }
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
            byte[] samples = (Cues.flashes(cue) == 1 ? singles : doubles).get(cue.color());
            Alarm.Output output = open(samples.length);
            if (output == null) return;
            output.write(samples, 0, samples.length);
            output.close();
        });
    }

    /** Opens the speakers with room for this many bytes, or gives null when there are none. */
    Alarm.Output open(int bytes) {
        try {
            SourceDataLine line = AudioSystem.getSourceDataLine(FORMAT);
            line.open(FORMAT, bytes);
            line.start();
            SwingUtilities.invokeLater(() -> worked.accept(true));
            return new Alarm.Output() {
                @Override
                public boolean write(byte[] samples, int from, int length) {
                    return line.write(samples, from, length) == length;
                }

                @Override
                public void close() {
                    line.drain();
                    line.close();
                }
            };
        } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) {
            // No speakers, which is common on servers and over Remote Desktop.
            SwingUtilities.invokeLater(() -> worked.accept(false));
            return null;
        }
    }

    /** The short beep for a single flash, as numbers from -1 to 1. */
    static double[] beep(CueColor color) {
        double pitch = switch (color) {
            case RED -> 330;
            case YELLOW -> 587;
            case GREEN -> 880;
        };
        double[] sound = new double[(int) (RATE * BEEP_MILLIS / 1000)];
        int soft = (int) (RATE * 0.005); // fade in and out, so it doesn't click
        for (int i = 0; i < sound.length; i++) {
            double fade = Math.min(1, Math.min(i, sound.length - i) / (double) soft);
            double angle = 2 * Math.PI * pitch * i / RATE;
            // A little of the next octave makes low beeps easier to hear on small speakers.
            sound[i] = (0.8 * Math.sin(angle) + 0.2 * Math.sin(2 * angle)) * fade * VOLUME;
        }
        return sound;
    }

    /** The same as 16-bit mono sound. */
    static byte[] samples(double[] sound) {
        byte[] samples = new byte[sound.length * 2];
        for (int i = 0; i < sound.length; i++) {
            int value = (int) (Math.max(-1, Math.min(1, sound[i])) * Short.MAX_VALUE);
            samples[i * 2] = (byte) value;
            samples[i * 2 + 1] = (byte) (value >> 8);
        }
        return samples;
    }
}
