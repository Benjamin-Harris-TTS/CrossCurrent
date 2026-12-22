package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import java.util.HashSet;
import java.util.Set;

/**
 * Decides what the newest data means for the sounds. Good news is a green chime: the GUI started, it
 * connected to the simulator (later, the master), or a machine is back after the red alarm. Everything
 * bad goes to Alarm: machines that aren't replying, and not being connected at all.
 */
final class Status {
    /** Seconds it gets to connect after starting, before the red alarm. */
    static final double TIME_TO_CONNECT = 5;
    /** Connecting this soon after starting doesn't chime again, because starting already did. */
    static final double JUST_STARTED = 3;

    private final Runnable goodNews;
    /** The machines that the red alarm is sounding for. */
    private final Set<String> silent = new HashSet<>();
    private boolean started;
    private boolean connected;
    private double startedAt;
    private double alarmFrom;

    Status(Runnable goodNews) {
        this.goodNews = goodNews;
    }

    /** Call once, when the window is on screen. All times are in seconds, from any clock. */
    void start(double now) {
        started = true;
        startedAt = now;
        alarmFrom = now + TIME_TO_CONNECT;
        goodNews.run();
    }

    /**
     * Call often, with the newest data or null when there is no connection. Gives the level for Alarm:
     * the share of the watchdog's time that's used up, where 1 or more is the red alarm.
     */
    double update(ClusterSnapshot s, double now) {
        if (!started) return 0;
        if (s == null) {
            if (connected) alarmFrom = now;
            connected = false;
            silent.clear();
            return now >= alarmFrom ? 1 : 0;
        }
        boolean good = !connected && now - startedAt > JUST_STARTED;
        connected = true;
        double level = 0;
        Set<String> listed = new HashSet<>();
        for (ClusterSnapshot.Machine m : s.machines()) {
            if (!m.watched()) continue;
            listed.add(m.name());
            double used = m.secondsSinceReply() / s.watchdogTimeout();
            level = Math.max(level, used);
            if (used >= 1) silent.add(m.name());
            else if (silent.remove(m.name())) good = true;
        }
        silent.retainAll(listed); // one that was removed didn't come back
        if (good) goodNews.run();
        return level;
    }
}
