package dev.crosscurrent.gui;

import java.util.List;

/** Everything the window shows at one moment. Immutable, so any thread can create one. */
public record ClusterSnapshot(
        List<Machine> machines, List<Worker> workers, List<Player> players,
        List<Trigger> triggers, List<LogLine> log, double watchdogTimeout) {

    /** The history arrays hold values from 0 to 1, oldest first, for the small graphs. */
    public record Machine(
            String name, String role, boolean online, double secondsSinceReply, boolean watched,
            double cpu, double ramUsedGb, double ramTotalGb, int diskFreeGb, double networkMbps,
            double[] cpuHistory, double[] ramHistory, double[] diskHistory, double[] networkHistory) {}

    public record Worker(
            String name, boolean online, boolean draining, double tps, double mspt, int players,
            double heapUsedGb, double heapTotalGb, int healthy, int changing, int expired) {
        public int leases() {
            return healthy + changing + expired;
        }
    }

    public record Player(String name, String worker, int ping) {}

    public record Trigger(String time, String machine, String reason) {}

    /** The id only ever goes up, so the log view can tell which lines are new. */
    public record LogLine(long id, String text, boolean warning) {}

    public int averagePing() {
        return (int) Math.round(players.stream().mapToInt(Player::ping).average().orElse(0));
    }
}
