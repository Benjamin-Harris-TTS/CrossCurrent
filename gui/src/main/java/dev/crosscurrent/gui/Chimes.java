package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import java.util.HashSet;
import java.util.Set;

/**
 * Decides when to chime. Green is good news: the GUI started, it connected to the simulator (later, the
 * master), or a machine is back after the red alarm. Red means that the GUI isn't connected, and
 * repeats until it is. The beeps for machines that aren't replying are in Alarm.
 */
final class Chimes {
    /** Seconds between red chimes. */
    static final double RED_EVERY = 5;
    /** Seconds it gets to connect after starting, before the first red chime. */
    static final double TIME_TO_CONNECT = 5;
    /** Connecting this soon after starting doesn't chime again, because starting already did. */
    static final double JUST_STARTED = 3;

    private final Runnable green;
    private final Runnable red;
    /** The machines that the red alarm is sounding for. */
    private final Set<String> silent = new HashSet<>();
    private boolean started;
    private boolean connected;
    private double startedAt;
    private double nextRed;

    Chimes(Runnable green, Runnable red) {
        this.green = green;
        this.red = red;
    }

    /** Call once, when the window is on screen. All times are in seconds, from any clock. */
    void start(double now) {
        started = true;
        startedAt = now;
        nextRed = now + TIME_TO_CONNECT;
        green.run();
    }

    /** Call often, with the newest data or null when there is no connection. */
    void update(ClusterSnapshot s, double now) {
        if (!started) return;
        if (s == null) {
            if (connected) nextRed = now;
            connected = false;
            silent.clear();
            if (now < nextRed) return;
            nextRed = now + RED_EVERY;
            red.run();
            return;
        }
        boolean goodNews = !connected && now - startedAt > JUST_STARTED;
        connected = true;
        Set<String> listed = new HashSet<>();
        for (ClusterSnapshot.Machine m : s.machines()) {
            if (!m.watched()) continue;
            listed.add(m.name());
            if (m.secondsSinceReply() >= s.watchdogTimeout()) silent.add(m.name());
            else if (silent.remove(m.name())) goodNews = true;
        }
        silent.retainAll(listed); // one that was removed didn't come back
        if (goodNews) green.run();
    }
}
