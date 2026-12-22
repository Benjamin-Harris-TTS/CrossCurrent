package dev.crosscurrent.gui;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** A pretend cluster that follows the rules in docs/architecture.md, for building the GUI against. */
public final class SimulatedCluster implements ClusterSource {
    public enum Scenario {
        HEALTHY("Healthy"), SLOWING_DOWN("Worker slowing down"), MACHINE_FAILURE("Machine failure");

        private final String label;

        Scenario(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    // Example settings. The real defaults are still to be tuned.
    static final double WATCHDOG_SECONDS = 10;
    static final double OVERLOADED_MSPT = 45;
    static final double RECOVERED_MSPT = 35;
    static final double OVERLOADED_FOR_SECONDS = 5;
    static final double SECONDS_BETWEEN_MOVES = 2;
    static final double MOVE_SECONDS = 1.5;
    static final double COOLDOWN_SECONDS = 60;
    static final int MAX_WORKERS = 12;

    private static final double STEP = 0.25;
    private static final int HISTORY = 40;
    private static final int MAX_LOG = 500;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");

    private enum Lease { HEALTHY, RENEWING, MOVING, EXPIRED }

    private static final class WorkerState {
        final String id;
        final String name;
        final MachineState machine;
        boolean draining;
        boolean leaving;
        /** Set from the control window. While set, this worker's MSPT stays at this number. */
        Double manualMspt;
        double overloadedFor;
        boolean overloaded;

        WorkerState(String id, String name, MachineState machine) {
            this.id = id;
            this.name = name;
            this.machine = machine;
        }

        boolean available() {
            return machine.replying && !draining;
        }
    }

    private static final class MachineState {
        final String name;
        final String role;
        final double ramTotal;
        final int diskFree;
        boolean replying = true;
        boolean triggered;
        boolean warned;
        double sinceReply;
        double restartIn = -1;
        double cpu = 0.2;
        double ram = 0.4;
        double net = 0.2;
        final double[][] history = new double[4][HISTORY];

        MachineState(String name, String role, double ramTotal, int diskFree) {
            this.name = name;
            this.role = role;
            this.ramTotal = ramTotal;
            this.diskFree = diskFree;
        }
    }

    private static final class Region {
        final String name;
        WorkerState owner;
        WorkerState target;
        int version;
        double baseCost;
        double crowdCost;
        double crowdGoal;
        Lease lease = Lease.HEALTHY;
        double leaseTimer;
        double cooldown;

        Region(String name) {
            this.name = name;
        }

        double cost() {
            return baseCost + crowdCost;
        }
    }

    private static final class PlayerState {
        final String name;
        final int basePing;
        int ping;
        Region region;

        PlayerState(String name, int basePing) {
            this.name = name;
            this.basePing = basePing;
            this.ping = basePing;
        }
    }

    private final Random random;
    private final MachineState master = new MachineState("r715-master", "Master, gateway", 16, 820);
    private final List<MachineState> machines = new ArrayList<>();
    private final List<WorkerState> workers = new ArrayList<>();
    private final List<Region> regions = new ArrayList<>();
    private final List<PlayerState> players = new ArrayList<>();
    private final Deque<ClusterSnapshot.LogLine> log = new ArrayDeque<>();
    private final Deque<ClusterSnapshot.Trigger> triggers = new ArrayDeque<>();
    private long nextLogId;
    private double sinceHistory;
    private double untilMove;
    private double untilReassign;
    private double rebalanceFor;

    public SimulatedCluster(long seed) {
        random = new Random(seed);
        machines.add(master);
        for (int i = 0; i < 4; i++) newWorker();
        for (int i = 0; i < 40; i++) {
            Region region = new Region("r." + (i % 8 - 3) + "." + (i / 8 - 1));
            region.owner = workers.get((i % 8) / 2);
            region.version = 1 + random.nextInt(30);
            region.baseCost = 0.6 + random.nextDouble() * 0.7;
            regions.add(region);
        }
        String[] names = {"Steve_42", "AlexBuilds", "RedstoneRay", "MinerMae", "Creeperkid", "SkyBase_Sam",
            "Farmer_Joe", "NetherNick", "PixelPip", "IronIvy", "BlockBob", "LavaLena", "OreOscar", "EnderEve",
            "QuartzQuinn", "MossyMax", "TorchTina", "PistonPete", "CobbleCat", "GlowGus"};
        for (int i = 0; i < 41; i++) {
            String name = i < names.length ? names[i] : "Player_" + (i + 1);
            int ping = i % 13 == 8 ? 160 + random.nextInt(50) : 18 + random.nextInt(80);
            PlayerState player = new PlayerState(name, ping);
            player.region = regions.get(random.nextInt(regions.size()));
            players.add(player);
        }
        for (MachineState m : machines) {
            for (int i = 0; i < HISTORY; i++) {
                updateUsage(m);
                pushHistory(m);
            }
        }
        info("Simulated cluster started: 4 workers, 40 regions, 41 players");
        info("Type / in the box below to try a command");
    }

    /** Runs the simulation in real time on a background thread. */
    public void start() {
        var executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "simulated-cluster");
            thread.setDaemon(true);
            return thread;
        });
        long millis = Math.round(STEP * 1000);
        executor.scheduleAtFixedRate(this::step, millis, millis, TimeUnit.MILLISECONDS);
    }

    public synchronized void setScenario(Scenario scenario) {
        for (Region r : regions) r.crowdGoal = 0;
        for (WorkerState w : workers) {
            w.manualMspt = null;
            if (!w.machine.replying && w.machine.restartIn < 0) beginRestart(w.machine);
        }
        switch (scenario) {
            case HEALTHY -> info("Scenario: healthy");
            case SLOWING_DOWN -> {
                WorkerState busiest = busiestAvailable();
                if (busiest == null) return;
                List<Region> owned = ownedBy(busiest);
                double[] extra = {16, 14, 12, 10};
                for (int i = 0; i < Math.min(extra.length, owned.size()); i++) {
                    owned.get(i).crowdGoal = extra[i];
                    owned.get(i).cooldown = 0;
                }
                for (int i = 0; i < 14; i++) players.get(i).region = owned.get(i % Math.min(4, owned.size()));
                info("Scenario: 14 players gathered on " + busiest.name);
            }
            case MACHINE_FAILURE -> {
                WorkerState victim = null;
                for (WorkerState w : workers) if (w.machine.replying) victim = w;
                if (victim == null || workers.stream().filter(WorkerState::available).count() < 2) {
                    warn("Not enough running workers to fail one");
                    return;
                }
                victim.machine.replying = false;
                info("Scenario: " + victim.machine.name + " lost power");
            }
        }
    }

    // ---- Used by the control window ----

    /** What the control window shows for one worker. The load is null when it's automatic. */
    public record Control(String id, String name, boolean online, boolean leaving, double mspt, Double manualLoad) {}

    public synchronized List<Control> controls() {
        return workers.stream().map(w -> new Control(
                w.id, w.name, w.machine.replying, w.leaving, mspt(w), w.manualMspt)).toList();
    }

    public synchronized boolean canAddWorker() {
        return workers.size() < MAX_WORKERS;
    }

    public synchronized void addWorker() {
        if (!canAddWorker()) return;
        WorkerState w = newWorker();
        rebalanceFor = 30;
        info(w.name + " joined on " + w.machine.name);
    }

    /** Moves the worker's regions away first. It disappears once it's empty. */
    public synchronized void removeWorker(String id) {
        WorkerState w = worker(id);
        if (w == null || w.leaving) return;
        if (leastBusy(w) == null) {
            warn("Can't remove the last available worker");
            return;
        }
        w.leaving = true;
        w.draining = true;
        info("Removing " + w.name + ": moving " + ownedBy(w).size() + " regions away first");
    }

    /** Holds a worker at this many ms per tick, or null to go back to automatic. */
    public synchronized void setLoad(String id, Double mspt) {
        WorkerState w = worker(id);
        if (w == null) return;
        w.manualMspt = mspt;
        if (mspt == null) rebalanceFor = 30;
    }

    public synchronized void setOnline(String id, boolean online) {
        WorkerState w = worker(id);
        if (w == null) return;
        if (online && !w.machine.replying && w.machine.restartIn < 0) beginRestart(w.machine);
        if (!online && w.machine.replying) {
            w.machine.replying = false;
            info(w.machine.name + " lost power");
        }
    }

    private WorkerState newWorker() {
        String letter = "a";
        for (char c = 'a'; c <= 'z'; c++) {
            letter = String.valueOf(c);
            if (worker("worker-" + letter) == null) break;
        }
        String name = "Worker " + letter.toUpperCase(Locale.ROOT);
        MachineState machine = new MachineState("vm-worker-" + letter, name, 8, 35 + random.nextInt(8));
        WorkerState w = new WorkerState("worker-" + letter, name, machine);
        machines.add(machine);
        workers.add(w);
        return w;
    }

    private void removeEmptied() {
        for (WorkerState w : List.copyOf(workers)) {
            if (!w.leaving || regions.stream().anyMatch(r -> r.owner == w || r.target == w)) continue;
            workers.remove(w);
            machines.remove(w.machine);
            info(w.name + " removed");
        }
    }

    /** Moves the simulation forward a quarter of a second. */
    synchronized void step() {
        for (MachineState m : machines) stepMachine(m);
        for (Region r : regions) stepRegion(r);
        stepOverload();
        untilReassign -= STEP;
        if (untilReassign <= 0) reassignOne();
        stepDrains();
        removeEmptied();
        stepRebalance();
        stepPlayers();
        for (MachineState m : machines) if (m.replying) updateUsage(m);
        sinceHistory += STEP;
        if (sinceHistory >= 1) {
            sinceHistory = 0;
            for (MachineState m : machines) if (m.replying) pushHistory(m);
        }
    }

    private void stepMachine(MachineState m) {
        if (m.replying) {
            m.sinceReply = random.nextDouble() * 0.3;
            return;
        }
        if (m.restartIn >= 0) {
            m.restartIn -= STEP;
            if (m.restartIn < 0) {
                m.replying = true;
                m.triggered = false;
                m.warned = false;
                m.sinceReply = 0;
                rebalanceFor = 30;
                info(m.name + " is back online");
                return;
            }
        }
        m.sinceReply += STEP;
        if (m.sinceReply >= 3 && !m.warned) {
            m.warned = true;
            warn(m.name + " has not replied for 3s");
        }
        if (m.sinceReply >= WATCHDOG_SECONDS && !m.triggered) {
            m.triggered = true;
            int expired = 0;
            for (Region r : regions) {
                if (r.owner.machine == m) {
                    r.lease = Lease.EXPIRED;
                    r.target = null;
                    expired++;
                } else if (r.target != null && r.target.machine == m) {
                    r.lease = Lease.HEALTHY;
                    r.target = null;
                }
            }
            warn(m.name + " watchdog triggered (10s), " + expired + " leases expired");
            triggers.addFirst(new ClusterSnapshot.Trigger(now(), m.name, "No reply for 10s"));
            while (triggers.size() > 50) triggers.removeLast();
            untilReassign = 1;
        }
    }

    private void stepRegion(Region r) {
        double change = Math.max(-1.5, Math.min(1.5, r.crowdGoal - r.crowdCost));
        r.crowdCost += change * STEP * 2;
        r.cooldown = Math.max(0, r.cooldown - STEP);
        if (!r.owner.machine.replying) return;
        switch (r.lease) {
            case HEALTHY -> {
                if (random.nextInt(250) == 0) {
                    r.lease = Lease.RENEWING;
                    r.leaseTimer = 1;
                }
            }
            case RENEWING -> {
                r.leaseTimer -= STEP;
                if (r.leaseTimer <= 0) {
                    r.lease = Lease.HEALTHY;
                    info("Lease " + r.name + " renewed (v" + r.version + ", 10s)");
                }
            }
            case MOVING -> {
                r.leaseTimer -= STEP;
                if (r.leaseTimer <= 0) finishMove(r);
            }
            case EXPIRED -> { }
        }
    }

    private void stepOverload() {
        untilMove -= STEP;
        for (WorkerState w : workers) {
            if (!w.machine.replying) {
                w.overloaded = false;
                w.overloadedFor = 0;
                continue;
            }
            double mspt = mspt(w);
            w.overloadedFor = mspt > OVERLOADED_MSPT ? w.overloadedFor + STEP : 0;
            if (!w.overloaded && w.overloadedFor >= OVERLOADED_FOR_SECONDS) {
                w.overloaded = true;
                warn(w.name + " MSPT " + Math.round(mspt) + " for 5s, marked overloaded");
            }
            if (w.overloaded && mspt < RECOVERED_MSPT) {
                w.overloaded = false;
                info(w.name + " recovered (MSPT " + Math.round(mspt) + ")");
            }
            if (w.overloaded && untilMove <= 0 && !anyMovingFrom(w) && ownedBy(w).size() > 1) {
                for (Region r : ownedBy(w)) {
                    if (r.lease == Lease.MOVING || r.cooldown > 0) continue;
                    WorkerState target = leastBusy(w);
                    if (target != null && mspt(target) + r.cost() < RECOVERED_MSPT) {
                        beginMove(r, target);
                        untilMove = SECONDS_BETWEEN_MOVES;
                        break;
                    }
                }
            }
        }
    }

    private void reassignOne() {
        for (Region r : regions) {
            if (r.lease != Lease.EXPIRED) continue;
            WorkerState target = leastBusy(r.owner);
            if (target == null) return;
            r.owner = target;
            r.version++;
            r.lease = Lease.HEALTHY;
            r.cooldown = COOLDOWN_SECONDS;
            untilReassign = 0.5;
            info(r.name + " leased to " + target.name + " (v" + r.version + ")");
            return;
        }
    }

    private void stepDrains() {
        for (WorkerState w : workers) {
            if (!w.draining || !w.machine.replying || anyMovingFrom(w)) continue;
            List<Region> owned = ownedBy(w);
            WorkerState target = leastBusy(w);
            if (!owned.isEmpty() && target != null) beginMove(owned.get(owned.size() - 1), target);
        }
    }

    /** After a machine comes back, hand it regions one at a time until the counts are close. */
    private void stepRebalance() {
        if (rebalanceFor <= 0) return;
        rebalanceFor -= STEP;
        if (untilMove > 0) return;
        WorkerState most = null;
        WorkerState least = null;
        for (WorkerState w : workers) {
            if (!w.available()) continue;
            if (most == null || ownedBy(w).size() > ownedBy(most).size()) most = w;
            if (least == null || ownedBy(w).size() < ownedBy(least).size()) least = w;
        }
        if (most == null || anyMovingFrom(most) || ownedBy(most).size() - ownedBy(least).size() <= 2) return;
        List<Region> owned = ownedBy(most);
        beginMove(owned.get(owned.size() - 1), least);
        untilMove = 0.5;
    }

    private void stepPlayers() {
        for (PlayerState p : players) {
            if (random.nextInt(8) == 0) p.ping = Math.max(8, p.basePing + random.nextInt(13) - 6);
        }
        if (random.nextInt(24) != 0) return;
        PlayerState p = players.get(random.nextInt(players.size()));
        Region to = regions.get(random.nextInt(regions.size()));
        if (p.region.crowdGoal > 0 || p.region.lease == Lease.EXPIRED || to.lease == Lease.EXPIRED
                || !p.region.owner.machine.replying || !to.owner.machine.replying) return;
        if (to.owner != p.region.owner) {
            info(p.name + " crossed border: " + p.region.owner.name + " -> " + to.owner.name);
        }
        p.region = to;
    }

    private void beginMove(Region r, WorkerState target) {
        r.lease = Lease.MOVING;
        r.leaseTimer = MOVE_SECONDS;
        r.target = target;
        info(String.format(Locale.ROOT, "Moving %s (cost %.1fms) %s -> %s", r.name, r.cost(), r.owner.name, target.name));
    }

    private void finishMove(Region r) {
        r.lease = Lease.HEALTHY;
        if (r.target == null || !r.target.machine.replying) {
            r.target = null;
            warn("Move of " + r.name + " cancelled, target not ready");
            return;
        }
        WorkerState from = r.owner;
        r.owner = r.target;
        r.target = null;
        r.version++;
        r.cooldown = COOLDOWN_SECONDS;
        info(r.name + " now on " + r.owner.name + " (v" + r.version + ")");
        if (from.draining && ownedBy(from).isEmpty()) info(from.name + " is empty and safe to shut down");
    }

    private void beginRestart(MachineState m) {
        m.restartIn = 4;
        info("Restarting " + m.name);
    }

    private void updateUsage(MachineState m) {
        double cpuGoal = 0.12;
        double ramGoal = 0.33;
        double netGoal = 0.45;
        for (WorkerState w : workers) {
            if (w.machine != m) continue;
            cpuGoal = 0.15 + mspt(w) / 70;
            ramGoal = 0.25 + ownedBy(w).size() * 0.012 + mspt(w) / 160;
            netGoal = 0.12 + playersOn(w) * 0.014;
        }
        m.cpu = drift(m.cpu, cpuGoal, 0.05);
        m.ram = drift(m.ram, ramGoal, 0.01);
        m.net = drift(m.net, netGoal, 0.05);
    }

    private double drift(double value, double goal, double noise) {
        return Math.max(0.02, Math.min(0.98, value + (goal - value) * 0.2 + (random.nextDouble() - 0.5) * noise));
    }

    private void pushHistory(MachineState m) {
        double[] values = {m.cpu, m.ram, 0.3 + (m.diskFree % 5) * 0.02, m.net};
        for (int i = 0; i < values.length; i++) {
            System.arraycopy(m.history[i], 1, m.history[i], 0, HISTORY - 1);
            m.history[i][HISTORY - 1] = values[i];
        }
    }

    private double mspt(WorkerState w) {
        if (w.manualMspt != null) return w.manualMspt;
        double total = 2;
        for (Region r : regions) if (r.owner == w) total += r.cost();
        return total;
    }

    /** This worker's regions, most expensive first. */
    private List<Region> ownedBy(WorkerState w) {
        List<Region> owned = new ArrayList<>();
        for (Region r : regions) if (r.owner == w) owned.add(r);
        owned.sort(Comparator.comparingDouble(Region::cost).reversed());
        return owned;
    }

    private int playersOn(WorkerState w) {
        int count = 0;
        for (PlayerState p : players) if (p.region.owner == w && p.region.lease != Lease.EXPIRED) count++;
        return count;
    }

    private boolean anyMovingFrom(WorkerState w) {
        return regions.stream().anyMatch(r -> r.owner == w && r.lease == Lease.MOVING);
    }

    private WorkerState leastBusy(WorkerState except) {
        return workers.stream().filter(w -> w != except && w.available())
                .min(Comparator.comparingDouble(this::mspt)).orElse(null);
    }

    private WorkerState busiestAvailable() {
        return workers.stream().filter(WorkerState::available)
                .max(Comparator.comparingInt(w -> ownedBy(w).size())).orElse(null);
    }

    // ---- Commands. These are examples until the real command list is decided. ----

    private static final String[][] COMMANDS = {
        {"/help"},
        {"/workers", "list"},
        {"/workers", "drain", "<worker>"},
        {"/workers", "resume", "<worker>"},
        {"/region", "info", "<region>"},
        {"/region", "move", "<region>", "<worker>"},
        {"/machine", "restart", "<machine>"},
    };

    @Override
    public synchronized List<String> suggest(String typed) {
        if (!typed.startsWith("/")) return List.of();
        String[] words = typed.split(" +", -1);
        int last = words.length - 1;
        List<String> found = new ArrayList<>();
        for (String[] command : COMMANDS) {
            if (command.length <= last) continue;
            boolean matches = true;
            for (int i = 0; i < last; i++) matches &= options(command[i]).contains(words[i]);
            if (!matches) continue;
            for (String option : options(command[last])) {
                if (option.startsWith(words[last].toLowerCase(Locale.ROOT)) && !found.contains(option)) found.add(option);
            }
        }
        return found;
    }

    private List<String> options(String part) {
        return switch (part) {
            case "<worker>" -> workers.stream().map(w -> w.id).toList();
            case "<region>" -> regions.stream().map(r -> r.name).sorted().toList();
            case "<machine>" -> workers.stream().map(w -> w.machine.name).toList();
            default -> List.of(part);
        };
    }

    @Override
    public synchronized void execute(String command) {
        String typed = command.trim();
        if (typed.isEmpty()) return;
        info("> " + typed);
        String[] words = typed.split(" +");
        boolean known = Arrays.stream(COMMANDS).anyMatch(c -> {
            if (c.length != words.length) return false;
            for (int i = 0; i < c.length; i++) if (!options(c[i]).contains(words[i])) return false;
            return true;
        });
        if (!known) {
            warn("Unknown or incomplete command. Type /help for the list");
            return;
        }
        String key = words.length > 1 ? words[0] + " " + words[1] : words[0];
        switch (key) {
            case "/help" -> {
                for (String[] c : COMMANDS) info("  " + String.join(" ", c));
            }
            case "/workers list" -> {
                for (WorkerState w : workers) {
                    String state = !w.machine.replying ? "offline" : w.draining ? "draining" : "online";
                    info(String.format(Locale.ROOT, "  %s: %s, %d regions, %d players, MSPT %.1f",
                            w.id, state, ownedBy(w).size(), playersOn(w), mspt(w)));
                }
            }
            case "/workers drain" -> {
                WorkerState w = worker(words[2]);
                if (!w.machine.replying) warn(w.name + " is offline");
                else if (w.draining) info(w.name + " is already draining");
                else if (leastBusy(w) == null) warn("Can't drain the last available worker");
                else {
                    w.draining = true;
                    info("Draining " + w.name + ": moving " + ownedBy(w).size() + " regions away");
                }
            }
            case "/workers resume" -> {
                WorkerState w = worker(words[2]);
                w.draining = false;
                w.leaving = false;
                rebalanceFor = 30;
                info(w.name + " can take regions again");
            }
            case "/region info" -> {
                Region r = region(words[2]);
                info(String.format(Locale.ROOT, "  %s: %s, v%d, cost %.1fms, %s",
                        r.name, r.owner.name, r.version, r.cost(), r.lease.name().toLowerCase(Locale.ROOT)));
            }
            case "/region move" -> {
                Region r = region(words[2]);
                WorkerState w = worker(words[3]);
                if (r.owner == w) info(r.name + " is already on " + w.name);
                else if (!w.available()) warn(w.name + " can't take regions right now");
                else if (r.lease == Lease.MOVING) warn(r.name + " is already moving");
                else if (r.lease == Lease.EXPIRED || !r.owner.machine.replying) warn(r.name + " is waiting for a new owner");
                else beginMove(r, w);
            }
            case "/machine restart" -> {
                WorkerState w = workers.stream().filter(x -> x.machine.name.equals(words[2])).findFirst().orElseThrow();
                if (w.machine.replying && !ownedBy(w).isEmpty()) {
                    warn("Drain it first: /workers drain " + w.id);
                } else if (w.machine.restartIn >= 0) {
                    info(w.machine.name + " is already restarting");
                } else {
                    w.machine.replying = false;
                    beginRestart(w.machine);
                }
            }
            default -> warn("Not handled: " + key);
        }
    }

    private WorkerState worker(String id) {
        return workers.stream().filter(w -> w.id.equals(id)).findFirst().orElse(null);
    }

    private Region region(String name) {
        return regions.stream().filter(r -> r.name.equals(name)).findFirst().orElseThrow();
    }

    // ---- Output ----

    private static String now() {
        return LocalTime.now().format(CLOCK);
    }

    private void info(String text) {
        addLog("INFO", text);
    }

    private void warn(String text) {
        addLog("WARN", text);
    }

    private void addLog(String level, String text) {
        log.addLast(new ClusterSnapshot.LogLine(nextLogId++, "[" + now() + " " + level + "] " + text, level.equals("WARN")));
        while (log.size() > MAX_LOG) log.removeFirst();
    }

    @Override
    public synchronized ClusterSnapshot snapshot() {
        List<ClusterSnapshot.Machine> machineViews = new ArrayList<>();
        for (MachineState m : machines) {
            machineViews.add(new ClusterSnapshot.Machine(m.name, m.role, m.replying, m.sinceReply, m != master,
                    m.cpu, m.ram * m.ramTotal, m.ramTotal, m.diskFree, m.net * 60,
                    m.history[0].clone(), m.history[1].clone(), m.history[2].clone(), m.history[3].clone()));
        }
        List<ClusterSnapshot.Worker> workerViews = new ArrayList<>();
        for (WorkerState w : workers) {
            int healthy = 0;
            int changing = 0;
            int expired = 0;
            for (Region r : ownedBy(w)) {
                switch (r.lease) {
                    case HEALTHY -> healthy++;
                    case RENEWING, MOVING -> changing++;
                    case EXPIRED -> expired++;
                }
            }
            double mspt = mspt(w);
            workerViews.add(new ClusterSnapshot.Worker(w.name, w.machine.replying, w.draining,
                    Math.min(20, 1000 / mspt), mspt, playersOn(w), w.machine.ram * 6, 6, healthy, changing, expired));
        }
        List<ClusterSnapshot.Player> playerViews = new ArrayList<>();
        for (PlayerState p : players) {
            String where = p.region.lease == Lease.EXPIRED ? "Waiting" : p.region.owner.name;
            playerViews.add(new ClusterSnapshot.Player(p.name, where, p.ping));
        }
        return new ClusterSnapshot(List.copyOf(machineViews), List.copyOf(workerViews), List.copyOf(playerViews),
                List.copyOf(triggers), List.copyOf(log), WATCHDOG_SECONDS);
    }
}
