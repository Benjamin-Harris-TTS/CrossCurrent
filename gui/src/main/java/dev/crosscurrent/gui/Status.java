package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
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
    /** A canceled yellow machine has to reply in time for this long before it can beep again. */
    static final double FINE_FOR = 10;
    /** Canceling works for this long after the last beep, so a machine that's late on and off can be canceled too. */
    static final double STILL_CANCELABLE = 3;

    /** How bad it is for one machine: its watchdog bar is green, yellow or red. */
    private enum Stage { FINE, LATE, DEAD }

    private static final class Trouble {
        final Stage stage;
        /** When it last sounded, or once it's canceled, since when the machine is fine again. */
        double time;

        Trouble(Stage stage, double time) {
            this.stage = stage;
            this.time = time;
        }
    }

    private final Runnable goodNews;
    /** The machines that are past the watchdog. */
    private final Set<String> silent = new HashSet<>();
    private final Map<String, Trouble> sounding = new HashMap<>();
    private final Map<String, Trouble> canceled = new HashMap<>();
    private boolean started;
    private boolean connected;
    private boolean lost;
    private boolean lostCanceled;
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
            sounding.clear();
            lost = now >= alarmFrom && !lostCanceled;
            return lost ? 1 : 0;
        }
        boolean good = !connected && now - startedAt > JUST_STARTED;
        connected = true;
        lost = false;
        lostCanceled = false;
        double level = 0;
        Set<String> listed = new HashSet<>();
        for (ClusterSnapshot.Machine m : s.machines()) {
            // A drained machine has nothing left to lose, so it can go silent. That's how one is turned off.
            if (!m.watched() || m.drained()) continue;
            listed.add(m.name());
            double used = m.secondsSinceReply() / s.watchdogTimeout();
            Stage stage = used >= 1 ? Stage.DEAD : used >= Alarm.LATE ? Stage.LATE : Stage.FINE;
            if (stage == Stage.DEAD) {
                silent.add(m.name());
            } else if (silent.remove(m.name())) {
                good = true;
                sounding.remove(m.name());
                canceled.remove(m.name());
            }
            if (stage == Stage.FINE) {
                Trouble c = canceled.get(m.name());
                if (c != null && now - c.time >= FINE_FOR) canceled.remove(m.name());
            } else if (isCanceled(m.name(), stage)) {
                canceled.get(m.name()).time = now;
            } else {
                sounding.put(m.name(), new Trouble(stage, now));
                level = Math.max(level, used);
            }
        }
        // One that was removed or drained didn't come back.
        silent.retainAll(listed);
        canceled.keySet().retainAll(listed);
        sounding.keySet().retainAll(listed);
        sounding.values().removeIf(t -> now - t.time > STILL_CANCELABLE);
        if (good) goodNews.run();
        return level;
    }

    /** Canceling yellow doesn't cancel the red alarm that can follow it. */
    private boolean isCanceled(String machine, Stage stage) {
        Trouble c = canceled.get(machine);
        return c != null && stage.compareTo(c.stage) <= 0;
    }

    /** Whether there is anything to cancel. */
    boolean canCancel() {
        return lost || !sounding.isEmpty();
    }

    /** Stops the beeps and the alarm for everything that's wrong now. Anything new sounds again. */
    void cancel(double now) {
        if (lost) lostCanceled = true;
        lost = false;
        sounding.forEach((machine, trouble) -> canceled.put(machine, new Trouble(trouble.stage, now)));
        sounding.clear();
    }
}
