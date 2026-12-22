package dev.crosscurrent.gui;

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

/** Plays the sounds that Tones makes. The beeps and the alarm that keep going are played by Alarm. */
final class Sounds {
    static final float RATE = 44_100;
    private static final AudioFormat FORMAT = new AudioFormat(RATE, 16, 1, true, false);
    private static final Preferences PREFS = Preferences.userRoot().node("dev/crosscurrent/gui");

    private final ExecutorService player = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "sound"); // one each, so a sound never waits for another
        thread.setDaemon(true);
        return thread;
    });
    private final Consumer<Boolean> worked;
    /** Made once at the start, so nothing has to wait for its sound. */
    private final Map<Tones, byte[]> ready = new EnumMap<>(Tones.class);
    private boolean on = PREFS.getBoolean("sound", true);

    /** After each try, says on the UI thread whether the sound could be played. */
    Sounds(Consumer<Boolean> worked) {
        this.worked = worked;
        for (Tones tone : Tones.values()) ready.put(tone, samples(tone.make()));
    }

    boolean isOn() {
        return on;
    }

    void setOn(boolean on) {
        this.on = on;
        PREFS.putBoolean("sound", on);
    }

    void play(Tones tone) {
        if (!on) return;
        player.execute(() -> {
            byte[] samples = ready.get(tone);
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

    /** Numbers from -1 to 1 as 16-bit mono sound. */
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
