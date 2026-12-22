package dev.crosscurrent.link;

import java.util.List;

/**
 * Everything the GUI shows at one moment. The label says where the data comes from, and newLog
 * and newCues hold only what was added since the last snapshot.
 */
public record ClusterSnapshot(
        String label, double watchdogTimeout,
        List<Machine> machines, List<Worker> workers, List<Player> players,
        List<Trigger> triggers, List<LogLine> newLog, List<Cue> newCues,
        CommandSet commands) {

    /**
     * Watched is false for the master. Drained means it was emptied on purpose, so the watchdog ignores it.
     * Off means it was shut down properly, so it isn't a crash. The history arrays hold values from 0 to 1, oldest first, for the small
     * graphs.
     */
    public record Machine(
            String name, String role, boolean online, double secondsSinceReply, boolean watched, boolean drained, boolean off,
            double cpu, double ramUsedGb, double ramTotalGb, int diskFreeGb, double networkMbps,
            double[] cpuHistory, double[] ramHistory, double[] diskHistory, double[] networkHistory) {}

    public record Worker(
            String name, boolean online, boolean draining, double tps, double mspt, int players,
            double heapUsedGb, double heapTotalGb, int healthy, int changing, int expired) {
        /** Leases the worker really holds. Expired ones are waiting for a new owner. */
        public int leases() {
            return healthy + changing;
        }
    }

    public record Player(String name, String worker, int ping) {}

    public record Trigger(String time, String machine, String reason) {}

    /** The id only ever goes up, so the log view can tell which lines are new. */
    public record LogLine(long id, String text, boolean warning) {}

    /** Asks the GUI to flash and sound once, to test it. */
    public record Cue(long id, CueColor color) {}

    /** Most serious first. */
    public enum CueColor { RED, YELLOW, GREEN }

    public int averagePing() {
        return (int) Math.round(players.stream().mapToInt(Player::ping).average().orElse(0));
    }
}
