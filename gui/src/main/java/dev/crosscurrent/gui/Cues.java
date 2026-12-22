package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.Cue;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.Timer;

/**
 * Flashes the window red, yellow or green, once or twice. It lies over the whole window as its glass
 * pane, but clicks go straight through.
 *
 * <p>Flashes always start at least GAP_MILLIS apart, even when many cues arrive at once. That keeps
 * them under three a second, the usual limit for people with photosensitive epilepsy, so don't lower it.
 */
final class Cues extends JComponent {
    static final int GAP_MILLIS = 400;
    private static final int RISE_MILLIS = 50;
    private static final int HOLD_MILLIS = 160;
    private static final int END_MILLIS = 340;
    private static final int MOST_FLASHES = 3;
    private static final int MOST_WAITING = 4;
    private static final int BORDER = 14;

    private final Deque<Cue> waiting = new ArrayDeque<>();
    private final Consumer<Cue> sound;
    private final Timer timer = new Timer(25, e -> frame());
    private Cue current;
    private long startedAt;
    private double strength;

    /** The sound is started together with each cue's first flash. */
    Cues(Consumer<Cue> sound) {
        this.sound = sound;
        setVisible(false);
    }

    /** Plays a cue now, or after the ones already waiting. Far too many at once are dropped. */
    void play(Cue cue) {
        if (waiting.size() >= MOST_WAITING) return;
        waiting.add(cue);
        if (current == null) next();
    }

    private void next() {
        current = waiting.poll();
        if (current == null) {
            timer.stop();
            setVisible(false);
            return;
        }
        startedAt = System.nanoTime();
        strength = 0;
        sound.accept(current);
        setVisible(true);
        timer.start();
    }

    private void frame() {
        int time = (int) ((System.nanoTime() - startedAt) / 1_000_000);
        if (time >= flashes(current) * GAP_MILLIS) {
            next();
            return;
        }
        strength = strengthAt(time % GAP_MILLIS);
        repaint();
    }

    static int flashes(Cue cue) {
        return Math.max(1, Math.min(MOST_FLASHES, cue.flashes()));
    }

    /** How bright a flash is this long after it started, from 0 to 1: on quickly, then fading out. */
    static double strengthAt(int millis) {
        if (millis < RISE_MILLIS) return (double) millis / RISE_MILLIS;
        if (millis < HOLD_MILLIS) return 1;
        return Math.max(0, 1 - (double) (millis - HOLD_MILLIS) / (END_MILLIS - HOLD_MILLIS));
    }

    private static Color color(Cue cue) {
        return switch (cue.color()) {
            case RED -> new Color(0xE5332A);
            case YELLOW -> new Color(0xFFD21F);
            case GREEN -> new Color(0x2ECC5A);
        };
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        if (current == null || strength <= 0) return;
        Graphics2D g = (Graphics2D) graphics.create();
        Color c = color(current);
        // A light tint over everything, so the numbers stay readable, and a strong frame around it.
        g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) (60 * strength)));
        g.fillRect(0, 0, getWidth(), getHeight());
        g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) (255 * strength)));
        g.fillRect(0, 0, getWidth(), BORDER);
        g.fillRect(0, getHeight() - BORDER, getWidth(), BORDER);
        g.fillRect(0, BORDER, BORDER, getHeight() - 2 * BORDER);
        g.fillRect(getWidth() - BORDER, BORDER, BORDER, getHeight() - 2 * BORDER);
        g.dispose();
    }

    @Override
    public boolean contains(int x, int y) {
        return false;
    }
}
