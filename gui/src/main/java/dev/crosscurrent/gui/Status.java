package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Decides what the newest data means for the sounds. Good news is a green chime: the GUI started, it
 * connected to the simulator (later, the master), a machine was shut down properly, or one is back.
 * Everything bad goes to Alarm: machines that aren't replying, and not being connected at all.
 */
final class Status {
    /** Seconds it gets to connect after starting, before the red alarm. */
    static final double TIME_TO_CONNECT = 5;
    /** Connecting this soon after starting doesn't chime again, because starting already did. */
    static final double JUST_STARTED = 3;
    /**
     * A muted machine that's late on and off stays muted, unless it was fine for this many seconds. The
     * mute button stays this long too, so it can be clicked.
     */
    static final double REMEMBER = 5;
    private static final String NOT_CONNECTED = "";

    /** One thing that's wrong: a yellow bar, a red bar, or no connection. */
    private static final class Trouble {
        final boolean red;
        double lastSeen;
        boolean muted;

        Trouble(boolean red) {
            this.red = red;
        }
    }

    private final Runnable goodNews;
    /** Whether each machine was online the last time, to notice when that changes. */
    private final Map<String, Boolean> online = new HashMap<>();
    /** What's wrong with each machine, now or very recently. */
    private final Map<String, Trouble> troubles = new HashMap<>();
    private boolean muted;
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
     * the share of the watchdog's time that's used up, where 1 or more is the red alarm. Muted machines
     * only count when nothing else is wrong, so a new problem is always heard.
     */
    double update(ClusterSnapshot s, double now) {
        muted = false;
        if (!started) return 0;
        if (s == null) {
            if (connected) alarmFrom = now;
            connected = false;
            online.clear();
            troubles.keySet().removeIf(name -> !name.equals(NOT_CONNECTED));
            if (now < alarmFrom) return 0;
            muted = see(NOT_CONNECTED, true, now);
            return 1;
        }
        boolean good = !connected && now - startedAt > JUST_STARTED;
        connected = true;
        troubles.remove(NOT_CONNECTED);
        double heard = 0;
        double mutedLevel = 0;
        Set<String> listed = new HashSet<>();
        for (ClusterSnapshot.Machine m : s.machines()) {
            if (!m.watched()) continue;
            Boolean before = online.put(m.name(), m.online());
            if (before != null && before != m.online()) {
                if (m.online()) troubles.remove(m.name());
                good |= m.online() || m.off();
            }
            // A drained machine has nothing left to lose, so it can go silent. That's how one is turned off.
            if (m.drained()) continue;
            listed.add(m.name());
            double used = m.secondsSinceReply() / s.watchdogTimeout();
            if (used < Alarm.LATE) continue;
            if (see(m.name(), used >= 1, now)) mutedLevel = Math.max(mutedLevel, used);
            else heard = Math.max(heard, used);
        }
        online.keySet().retainAll(s.machines().stream().map(ClusterSnapshot.Machine::name).toList());
        troubles.keySet().retainAll(listed);
        troubles.values().removeIf(t -> now - t.lastSeen > REMEMBER);
        if (good) goodNews.run();
        muted = heard == 0 && mutedLevel > 0;
        return muted ? mutedLevel : heard;
    }

    /** Remembers that something is wrong, and says if it's muted. Muting yellow doesn't mute the red after it. */
    private boolean see(String name, boolean red, double now) {
        Trouble trouble = troubles.get(name);
        if (trouble == null || red && !trouble.red) troubles.put(name, trouble = new Trouble(red));
        trouble.lastSeen = now;
        return trouble.muted;
    }

    /** Whether something is wrong that can be muted or heard again. */
    boolean hasTrouble() {
        return !troubles.isEmpty();
    }

    /** Whether everything that's wrong is muted. The alarm goes on, with its flashes, but without sound. */
    boolean isMuted() {
        return muted;
    }

    /** Whether the mute button has been used on everything it can be used on. */
    boolean allMuted() {
        return troubles.values().stream().allMatch(t -> t.muted);
    }

    /** Mutes everything that's wrong right now, or lets it be heard again. */
    void setMuted(boolean mute) {
        troubles.values().forEach(t -> t.muted = mute);
    }
}
