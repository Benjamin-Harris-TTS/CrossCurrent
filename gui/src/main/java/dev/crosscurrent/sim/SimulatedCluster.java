package dev.crosscurrent.sim;

import dev.crosscurrent.link.ClusterSnapshot;
import dev.crosscurrent.link.CommandSet;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * A pretend cluster that follows the rules in docs/architecture.md, for building the GUI against.
 *
 * <p>Load lives in the leases: every region costs some ms per tick, mostly for the players in it, and
 * a worker's load is what its regions add up to. So when a region moves, its load moves with it. A load slider sets how much load
 * starts on that worker. Each region remembers how much of its cost came from which slider, so moving
 * a slider changes that amount instead of adding to it again.
 */
public final class SimulatedCluster {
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

    /** Every number the control window can take over. Anything not taken over is automatic. */
    public enum Knob {
        TOTAL_LOAD("Total load (only changes ping)", 1, "%"),
        TOTAL_LEASES("Total leases (follow players)", 1, ""),
        TOTAL_PLAYERS("Total players", 1, ""),
        LOAD("Load", 1, "ms"),
        LEASES("Leases", 1, ""),
        WATCHDOG("Watchdog", 0.1, "s"),
        PLAYERS("Players", 1, ""),
        TPS("TPS", 0.1, ""),
        CPU("CPU", 1, "%"),
        RAM("RAM", 0.1, "GB"),
        HEAP("Heap", 0.1, "GB"),
        DISK("Disk free", 1, "GB"),
        NETWORK("Network", 1, "Mb/s");

        final String label;
        final double step;
        final String unit;

        Knob(String label, double step, String unit) {
            this.label = label;
            this.step = step;
            this.unit = unit;
        }
    }

    /**
     * One slider: how far it goes, the real number right now, and whether it's automatic. The end of
     * the slider isn't a limit: any number up to limit() can be typed in.
     */
    public record KnobView(Knob knob, double max, double value, boolean auto) {
        double limit() {
            return switch (knob) {
                case LEASES, TOTAL_LEASES, PLAYERS, TOTAL_PLAYERS -> MOST_ITEMS;
                default -> 1_000_000;
            };
        }
    }

    /** A block of sliders: everything, one worker, or the master machine. */
    public record Group(String id, String name, boolean worker, boolean powered, boolean leaving,
            boolean frozen, double mspt, int players, List<KnobView> knobs) {}

    public static final String EVERYTHING = "everything";
    public static final String MASTER = "master";

    // Example settings. The real defaults are still to be tuned.
    static final double WATCHDOG_SECONDS = 10;
    static final double OVERLOADED_MSPT = 45;
    static final double RECOVERED_MSPT = 35;
    static final double OVERLOADED_FOR_SECONDS = 5;
    static final double SECONDS_BETWEEN_MOVES = 2;
    static final double MOVE_SECONDS = 1.5;
    static final double COOLDOWN_SECONDS = 20;
    /** Workers under this have room to spare, so evening out lease counts never goes past it. */
    static final double ROOM_MSPT = 44;
    /** Helping an overloaded worker can make the others slow, but never push them close to freezing. */
    static final double MOST_HELPER_MSPT = 180;
    /** A helper always stays less busy than this share of the worker it's helping. */
    static final double HELPER_SHARE = 0.85;
    /** How much load one helper takes at a time. */
    static final double BATCH_MSPT = 8;
    /** At this load a worker stops answering, so it can't even hand its leases over. */
    static final double FROZEN_MSPT = 200;
    static final double RESTART_SECONDS = 6;

    private static final int NORMAL_LEASES = 200;
    /** As many leases or players as the connection to the GUI can carry. */
    private static final int MOST_ITEMS = 100_000;
    private static final int MOST_WORKERS = 10_000;
    private static final int LEASES_PER_WORKER = 10;
    private static final int SUGGESTED_REGIONS = 500;
    private static final int NORMAL_PLAYERS = 40;
    private static final double IDLE_MSPT = 2;
    /** What one player costs. About 125 players keep one worker nicely busy, as docs/architecture.md plans for. */
    private static final double PLAYER_MSPT = 0.28;
    /** The load to aim for on every worker, leaving some room for busy moments. */
    private static final double COMFORTABLE_MSPT = 37;
    private static final double HEAP_GB = 6;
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
        double idle = IDLE_MSPT;
        double overloadedFor;
        boolean overloaded;
        boolean saidNoRoom;
        boolean saidFrozen;
        /** The load slider went up, and the worker hasn't been restarted since. */
        boolean freshPush;
        /** The players slider was moved, and the players still have to be put here. */
        boolean placePlayers;
        double untilShed;
        /** What the load slider says, and the load the worker had before the slider took over. */
        double loadSetting;
        double loadBefore;

        // Filled in by index().
        double load;
        double expected;
        int leases;
        int moving;
        int incoming;
        int playing;
        final List<Region> owned = new ArrayList<>();

        WorkerState(String id, String name, MachineState machine) {
            this.id = id;
            this.name = name;
            this.machine = machine;
            machine.worker = this;
        }

        boolean available() {
            return machine.up() && !draining;
        }

        boolean holds(Knob knob) {
            return machine.manual.containsKey(knob);
        }

        /** Pushed this hard, it freezes once even if some of its load had already moved away. */
        boolean slammed() {
            return holds(Knob.LOAD) && freshPush && loadSetting >= FROZEN_MSPT;
        }

        /** The load slider is keeping this worker overloaded. */
        boolean pushed() {
            return holds(Knob.LOAD) && loadSetting > OVERLOADED_MSPT;
        }
    }

    private static final class MachineState {
        final String name;
        final String role;
        final double ramTotal;
        final double diskTotal;
        final double normalDisk;
        final Map<Knob, Double> manual = new EnumMap<>(Knob.class);
        /** The worker that runs here, or null for the master. */
        WorkerState worker;
        boolean powered = true;
        boolean triggered;
        boolean warned;
        double sinceReply;
        double restartIn = -1;
        /** Counts down after a freeze, while the machine restarts by itself. */
        double recoverIn;
        double cpu = 0.2;
        double ram = 0.4;
        double heap = 0.4;
        double network = 12;
        double disk;
        final double[][] history = new double[4][HISTORY];

        MachineState(String name, String role, double ramTotal, double diskTotal, double disk) {
            this.name = name;
            this.role = role;
            this.ramTotal = ramTotal;
            this.diskTotal = diskTotal;
            this.normalDisk = disk;
            this.disk = disk;
        }

        /** Has power and hasn't hit the watchdog timeout. */
        boolean up() {
            return powered && !triggered;
        }
    }

    private static final class Region {
        final String name;
        WorkerState owner;
        WorkerState target;
        /** Who had it before. It can't go straight back there until the cooldown is over. */
        WorkerState cameFrom;
        int version = 1;
        /** Everyday cost, which wobbles a little and is smaller when there are many regions. */
        double normalCost;
        double everyday;
        double wobble = 1;
        /** Extra cost from load sliders, by the worker whose slider it was. */
        Map<WorkerState, Double> added = new HashMap<>();
        Lease lease = Lease.HEALTHY;
        double leaseTimer;
        double cooldown;

        Region(String name, double cost) {
            this.name = name;
            this.normalCost = cost;
            this.everyday = cost;
        }

        /** Players in this region, counted by index(). */
        int playing;

        double cost() {
            double total = everyday + playing * PLAYER_MSPT;
            for (double extra : added.values()) total += extra;
            return Math.max(0, total);
        }

        void add(WorkerState slider, double mspt) {
            added.merge(slider, mspt, Double::sum);
        }

        boolean settled() {
            return lease == Lease.HEALTHY || lease == Lease.RENEWING;
        }

        /** Where the region is, or where it's on its way to. */
        WorkerState destination() {
            return target != null ? target : owner;
        }
    }

    private static final class PlayerState {
        final int number;
        final String name;
        final int basePing;
        int jitter;
        Region region;

        PlayerState(int number, int basePing) {
            this.number = number;
            this.name = "Player " + number;
            this.basePing = basePing;
        }

        /** Null while the player is waiting for a region to get a new owner. */
        WorkerState worker() {
            return region == null || region.lease == Lease.EXPIRED ? null : region.owner;
        }
    }

    private final Random random;
    private final MachineState master = new MachineState("r715-master", "Master, gateway", 16, 1000, 820);
    private final Map<Knob, Double> manual = new EnumMap<>(Knob.class);
    private final List<MachineState> machines = new ArrayList<>();
    private final List<WorkerState> workers = new ArrayList<>();
    private final Map<String, WorkerState> workersById = new HashMap<>();
    private final List<Region> regions = new ArrayList<>();
    private final List<PlayerState> players = new ArrayList<>();
    private final Deque<ClusterSnapshot.LogLine> log = new ArrayDeque<>();
    private final Deque<ClusterSnapshot.Trigger> triggers = new ArrayDeque<>();
    private long nextLogId;
    private double sinceHistory;
    private double untilRebalance;
    private double untilReassign;
    private double rebalanceFor;
    private double leaseWeight = 1;
    private int loaded;
    private int unloaded;
    /** False when something changed since index() last added everything up. */
    private boolean indexed;

    private record Move(WorkerState from, WorkerState to, int count, double cost, String only) {}

    /** The same news about several workers in one step becomes one line. */
    private record Note(boolean warning, List<String> each, int[] total) {}

    private final Map<String, Note> notes = new LinkedHashMap<>();

    /** Moves started and regions received this step, for the log. */
    private final List<Move> started = new ArrayList<>();
    private final Map<WorkerState, Integer> arrived = new LinkedHashMap<>();
    private final Map<WorkerState, Integer> leased = new LinkedHashMap<>();

    public SimulatedCluster(long seed) {
        random = new Random(seed);
        machines.add(master);
        for (int i = 0; i < 4; i++) newWorker(letters(i));
        List<WorkerState> owners = new ArrayList<>();
        for (int i = 0; i < NORMAL_LEASES; i++) owners.add(workers.get(i % workers.size()));
        loadRegions(owners);
        for (Region r : regions) r.version = 1 + random.nextInt(30);
        enforcePlayers();
        for (MachineState m : machines) {
            for (int i = 0; i < HISTORY; i++) {
                updateUsage(m);
                pushHistory(m);
            }
        }
        info("Simulated cluster started: 4 workers, 200 regions, 40 players");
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

    // ---- Used by the control window ----

    public synchronized void setScenario(Scenario scenario) {
        manual.clear();
        for (MachineState m : machines) m.manual.clear();
        for (WorkerState w : workers) {
            w.idle = IDLE_MSPT;
            if (!w.machine.powered && w.machine.restartIn < 0) beginRestart(w.machine);
        }
        for (Region r : regions) r.added.clear();
        indexed = false;
        rebalanceFor = 30;
        switch (scenario) {
            case HEALTHY -> info("Preset: healthy, everything automatic");
            case SLOWING_DOWN -> {
                WorkerState busiest = workers.stream().filter(WorkerState::available)
                        .max(Comparator.comparingInt(w -> leases(w))).orElse(null);
                if (busiest == null || ownedBy(busiest).isEmpty()) return;
                List<Region> owned = ownedBy(busiest);
                for (int i = 0; i < Math.min(14, players.size()); i++) {
                    players.get(i).region = owned.get(i % owned.size());
                }
                for (Region r : owned) r.cooldown = 0;
                info("Preset: 14 players gathered on " + busiest.name);
                set(busiest.id, Knob.LOAD, 90.0);
            }
            case MACHINE_FAILURE -> {
                List<WorkerState> running = workers.stream().filter(WorkerState::available).toList();
                if (running.size() < 2) {
                    warn("Not enough running workers to fail one");
                    return;
                }
                MachineState victim = running.get(running.size() - 1).machine;
                victim.powered = false;
                info("Preset: " + victim.name + " lost power");
            }
        }
    }

    /** Every block of sliders, with the real numbers right now. */
    public synchronized List<Group> groups() {
        return groups(0, workers.size());
    }

    /** The same, with only some of the workers. */
    public synchronized List<Group> groups(int first, int count) {
        List<Group> groups = new ArrayList<>();
        groups.add(everything());
        double range = leaseRange();
        workers.stream().skip(first).limit(count).forEach(w -> groups.add(group(w, range)));
        groups.add(new Group(MASTER, "Master machine", false, true, false, false, 0, 0, List.of(
                view(master, Knob.CPU, 100, master.cpu * 100),
                view(master, Knob.RAM, master.ramTotal, master.ram * master.ramTotal),
                view(master, Knob.DISK, master.diskTotal, master.disk),
                view(master, Knob.NETWORK, 1000, master.network))));
        return groups;
    }

    private Group everything() {
        return new Group(EVERYTHING, "Everything, needs about " + (workersNeeded() == 1 ? "1 worker" : workersNeeded() + " workers"),
                false, true, false, false, 0, 0, List.of(
                new KnobView(Knob.TOTAL_LOAD, 100, totalLoad() * 100, !manual.containsKey(Knob.TOTAL_LOAD)),
                new KnobView(Knob.TOTAL_LEASES, 5000, regions.size(), !manual.containsKey(Knob.TOTAL_LEASES)),
                new KnobView(Knob.TOTAL_PLAYERS, 500, players.size(), !manual.containsKey(Knob.TOTAL_PLAYERS))));
    }

    /** How many workers it would take to keep every one of them comfortable. */
    private int workersNeeded() {
        index();
        double load = 0;
        for (WorkerState w : workers) load += w.expected - w.idle;
        return Math.max(1, (int) Math.ceil(load / (COMFORTABLE_MSPT - IDLE_MSPT)));
    }

    /** Every worker's lease slider has the same range, and it grows with the one that has the most. */
    private double leaseRange() {
        int most = workers.stream().mapToInt(this::leases).max().orElse(0);
        return Math.max(200, Math.ceil(most * 1.5 / 100) * 100);
    }

    private Group group(WorkerState w, double leaseRange) {
        MachineState m = w.machine;
        return new Group(w.id, w.name, true, m.powered, w.leaving, m.powered && m.triggered, mspt(w), playersOn(w), List.of(
                view(m, Knob.LOAD, 250, w.holds(Knob.LOAD) ? w.loadSetting : mspt(w)),
                view(m, Knob.LEASES, leaseRange, leases(w)),
                view(m, Knob.WATCHDOG, 12, m.sinceReply),
                view(m, Knob.PLAYERS, 150, m.manual.getOrDefault(Knob.PLAYERS, (double) playersOn(w))),
                view(m, Knob.TPS, 20, tps(w)),
                view(m, Knob.CPU, 100, m.cpu * 100),
                view(m, Knob.RAM, m.ramTotal, m.ram * m.ramTotal),
                view(m, Knob.HEAP, HEAP_GB, m.heap * HEAP_GB),
                view(m, Knob.DISK, m.diskTotal, m.disk),
                view(m, Knob.NETWORK, 1000, m.network)));
    }

    private static KnobView view(MachineState m, Knob knob, double max, double value) {
        return new KnobView(knob, max, value, !m.manual.containsKey(knob));
    }

    /** Takes over one number, or hands it back to the simulation when the value is null. */
    public synchronized void set(String group, Knob knob, Double value) {
        WorkerState w = worker(group);
        Group now = w != null ? group(w, leaseRange())
                : groups(0, 0).stream().filter(g -> g.id().equals(group)).findFirst().orElse(null);
        KnobView view = now == null ? null
                : now.knobs().stream().filter(k -> k.knob() == knob).findFirst().orElse(null);
        if (view == null || value != null && value.isNaN()) return;
        Double kept = value == null ? null : (Double) Math.max(0, Math.min(view.limit(), value));
        Map<Knob, Double> target = w != null ? w.machine.manual : group.equals(MASTER) ? master.manual : manual;
        if (knob == Knob.LOAD) {
            if (kept == null) releaseLoad(w); else setLoad(w, kept);
        }
        if (kept == null) target.remove(knob); else target.put(knob, kept);
        if (knob == Knob.LEASES && kept == null) rebalanceFor = 30;
        if (knob == Knob.PLAYERS) w.placePlayers = kept != null;
        if (knob == Knob.WATCHDOG && kept != null && w.machine.powered) w.machine.sinceReply = kept;
        // Show the new number right away instead of waiting for the next step.
        enforceLeases();
        enforcePlayers();
        for (MachineState m : machines) if (m.powered) applyManualUsage(m);
    }

    /**
     * Sets how much load starts on this worker. Raising it adds the difference to the regions the
     * worker has now. Lowering it takes the slider's load away wherever those regions have gone.
     */
    private void setLoad(WorkerState w, double mspt) {
        if (!w.holds(Knob.LOAD)) w.loadBefore = mspt(w);
        w.loadSetting = mspt;
        double extra = Math.max(0, w.idle - IDLE_MSPT);
        double missingIdle = Math.max(0, IDLE_MSPT - w.idle);
        double soFar = extra - missingIdle;
        double positive = extra;
        for (Region r : regions) {
            double mine = r.added.getOrDefault(w, 0.0);
            soFar += mine;
            positive += Math.max(0, mine);
        }
        double change = mspt - w.loadBefore - soFar;
        if (change < 0 && mspt < OVERLOADED_MSPT) rebalanceFor = 30;
        if (change > 0.5) w.freshPush = true;
        List<Region> owned = ownedBy(w);
        if (change < 0) {
            double cut = Math.min(-change, positive);
            double keep = positive > 0 ? 1 - cut / positive : 1;
            for (Region r : regions) r.added.computeIfPresent(w, (k, mine) -> mine > 0 ? mine * keep : mine);
            w.idle -= extra * (1 - keep);
            change += cut;
            double sum = owned.stream().mapToDouble(Region::cost).sum();
            double take = Math.min(-change, sum);
            if (take > 0) for (Region r : owned) r.add(w, -take * r.cost() / sum);
            w.idle = Math.max(0, w.idle - (-change - take));
        } else {
            double refill = Math.min(change, missingIdle);
            w.idle += refill;
            change -= refill;
            for (Region r : owned) r.add(w, change / owned.size());
            if (owned.isEmpty()) w.idle += change;
        }
        indexed = false;
    }

    /** Takes away the load this worker's slider made, wherever its regions are now. */
    private void releaseLoad(WorkerState w) {
        w.idle = IDLE_MSPT;
        for (Region r : regions) r.added.remove(w);
        indexed = false;
        rebalanceFor = 30;
    }

    /** How many workers there are, not counting any on their way out. */
    public synchronized int workerCount() {
        return (int) workers.stream().filter(w -> !w.leaving).count();
    }

    /** The same, including those on their way out. */
    synchronized int listedWorkers() {
        return workers.size();
    }

    /** Adds workers, or removes the newest ones after moving their regions away. */
    public synchronized void setWorkerCount(int wanted) {
        int target = Math.max(1, Math.min(MOST_WORKERS, wanted));
        int count = workerCount();
        int before = count;
        for (WorkerState w : workers) {
            if (count >= target) break;
            if (!w.leaving) continue;
            w.leaving = false;
            w.draining = false;
            count++;
        }
        int letter = 0;
        for (; count < target; count++) {
            while (workersById.containsKey("worker-" + letters(letter))) letter++;
            newWorker(letters(letter));
        }
        for (int i = workers.size() - 1; i >= 0 && count > target; i--) {
            WorkerState w = workers.get(i);
            if (w.leaving || !canHandOff(w)) continue;
            w.leaving = true;
            drain(w);
            count--;
        }
        if (count == before) return;
        rebalanceFor = 30;
        info(count > before ? count - before + " workers joined, " + count + " in total"
                : "Removing " + (before - count) + " workers, moving their regions away first");
        enforceLeases();
        enforcePlayers();
    }

    /** a to z, then aa, ab and so on. */
    private static String letters(int index) {
        StringBuilder text = new StringBuilder();
        for (int i = index + 1; i > 0; i = (i - 1) / 26) text.insert(0, (char) ('a' + (i - 1) % 26));
        return text.toString();
    }

    /** Moves the worker's regions away first. It disappears once it's empty. */
    public synchronized void removeWorker(String id) {
        WorkerState w = worker(id);
        if (w == null || w.leaving) return;
        if (!canHandOff(w)) {
            warn("Can't remove the last available worker");
            return;
        }
        w.leaving = true;
        drain(w);
        info("Removing " + w.name + ": moving " + leases(w) + " regions away first");
    }

    public synchronized void setPower(String id, boolean on) {
        WorkerState w = worker(id);
        if (w == null) return;
        if (on && !w.machine.powered && w.machine.restartIn < 0) beginRestart(w.machine);
        if (!on && w.machine.powered) {
            w.machine.powered = false;
            info(w.machine.name + " lost power");
        }
    }

    // ---- Creating and removing things ----

    private void newWorker(String letters) {
        String name = "Worker " + letters.toUpperCase(Locale.ROOT);
        MachineState machine = new MachineState("vm-worker-" + letters, name, 8, 100, 35 + random.nextInt(8));
        WorkerState w = new WorkerState("worker-" + letters, name, machine);
        machines.add(machine);
        workers.add(w);
        workersById.put(w.id, w);
        indexed = false;
    }

    private void removeEmptied() {
        index();
        List<WorkerState> gone = workers.stream().filter(w -> w.leaving && w.leases == 0 && w.incoming == 0).toList();
        if (gone.isEmpty()) return;
        for (WorkerState w : gone) {
            if (w.holds(Knob.LOAD)) releaseLoad(w);
            workersById.remove(w.id);
        }
        workers.removeAll(new HashSet<>(gone));
        machines.removeIf(m -> m.worker != null && m.worker.leaving && !workersById.containsKey(m.worker.id));
        indexed = false;
        info(gone.size() == 1 ? gone.get(0).name + " removed" : gone.size() + " workers removed");
    }

    /** Creates one region for each owner in the list. */
    private void loadRegions(List<WorkerState> owners) {
        Set<String> used = regions.stream().map(r -> r.name).collect(Collectors.toSet());
        updateLeaseWeight(regions.size() + owners.size());
        int i = 0;
        for (WorkerState owner : owners) {
            String name;
            do {
                name = "r." + (i % 16 - 8) + "." + (i / 16 - 2);
                i++;
            } while (!used.add(name));
            Region region = new Region(name, 0.12 + random.nextDouble() * 0.16);
            region.everyday = region.normalCost * leaseWeight;
            region.owner = owner;
            regions.add(region);
        }
        indexed = false;
    }

    /** Removes regions. Their players move to another region, on the same worker if there is one. */
    private void unloadRegions(Set<Region> gone) {
        regions.removeAll(gone);
        indexed = false;
        Map<WorkerState, List<Region>> left = new HashMap<>();
        for (WorkerState w : workers) left.put(w, ownedBy(w));
        for (PlayerState p : players) {
            if (!gone.contains(p.region)) continue;
            List<Region> near = left.get(p.region.owner);
            if (near.isEmpty()) near = regions;
            p.region = near.isEmpty() ? null : near.get(random.nextInt(near.size()));
        }
        indexed = false;
    }

    /** With more regions each one is quieter, so thousands of leases don't stop the server by themselves. */
    private void updateLeaseWeight(int total) {
        leaseWeight = Math.pow((double) NORMAL_LEASES / Math.max(10, total), 0.85);
    }

    /** Adds one player for each region in the list, using the lowest free numbers. */
    private void addPlayers(List<Region> homes) {
        BitSet used = new BitSet();
        for (PlayerState p : players) used.set(p.number);
        int number = 0;
        for (Region home : homes) {
            number = used.nextClearBit(number + 1);
            PlayerState player = new PlayerState(number,
                    random.nextInt(13) == 0 ? 160 + random.nextInt(50) : 18 + random.nextInt(80));
            player.region = home;
            players.add(player);
        }
        indexed = false;
    }

    /**
     * How many regions this many players keep loaded: 200 for 40 players, 400 for 100 and 25,000 for
     * 25,000. It grows slower than the player count, because players near each other share regions.
     * There are always a few for each worker, so any worker has something it can hand over.
     */
    private int leasesFor(int playerCount) {
        double leases = NORMAL_LEASES * Math.pow((double) playerCount / NORMAL_PLAYERS, 0.75);
        return (int) Math.min(MOST_ITEMS, Math.max((long) workers.size() * LEASES_PER_WORKER, Math.round(leases)));
    }

    /** How many players there should be: 40, plus any extra given to single workers, or the slider's number. */
    private int wantedPlayers() {
        double total = NORMAL_PLAYERS;
        for (WorkerState w : workers) {
            Double held = w.machine.manual.get(Knob.PLAYERS);
            if (held != null) total += Math.max(0, held - (double) NORMAL_PLAYERS / workers.size());
        }
        return (int) Math.round(Math.min(MOST_ITEMS, manual.getOrDefault(Knob.TOTAL_PLAYERS, total)));
    }

    /**
     * Keeps lease counts where the sliders put them, sharing the total out evenly. On automatic the
     * total follows the players, plus any extra given to single workers, so turning one worker up
     * really adds leases.
     */
    private void enforceLeases() {
        double fromPlayers = leasesFor(wantedPlayers());
        double total = fromPlayers;
        Map<WorkerState, List<Region>> owned = new HashMap<>();
        for (WorkerState w : workers) owned.put(w, ownedBy(w));
        List<WorkerState> toLoad = new ArrayList<>();
        Set<Region> toUnload = new HashSet<>();
        for (WorkerState w : workers) {
            Double held = w.machine.manual.get(Knob.LEASES);
            if (held == null) continue;
            total += Math.max(0, held - fromPlayers / workers.size());
            if (!w.available()) continue;
            int missing = (int) Math.round(held) - owned.get(w).size();
            for (; missing > 0; missing--) toLoad.add(w);
            for (; missing < 0; missing++) toUnload.add(owned.get(w).remove(owned.get(w).size() - 1));
        }
        int missing = (int) Math.round(Math.min(MOST_ITEMS, manual.getOrDefault(Knob.TOTAL_LEASES, total)))
                - regions.size() - toLoad.size() + toUnload.size();
        if (missing > 0) {
            List<WorkerState> open = workers.stream().filter(w -> w.available() && !w.holds(Knob.LEASES)).toList();
            // New leases skip workers that are being kept busy, unless there is nowhere else.
            List<WorkerState> calm = open.stream().filter(w -> !w.pushed()).toList();
            if (!calm.isEmpty()) open = calm;
            Map<WorkerState, Integer> counts = new HashMap<>();
            for (WorkerState w : open) counts.put(w, owned.get(w).size());
            level(open, counts, missing, toLoad::add);
        } else if (missing < 0) {
            Map<WorkerState, Integer> counts = new HashMap<>();
            List<WorkerState> loose = workers.stream().filter(w -> !w.holds(Knob.LEASES)).toList();
            for (WorkerState w : loose) counts.put(w, owned.get(w).size());
            // The quietest regions go first.
            level(loose, counts, missing, w -> toUnload.add(owned.get(w).remove(owned.get(w).size() - 1)));
        }
        if (!toUnload.isEmpty()) unloadRegions(toUnload);
        if (!toLoad.isEmpty()) loadRegions(toLoad);
        updateLeaseWeight(regions.size());
        loaded += toLoad.size();
        unloaded += toUnload.size();
    }

    /**
     * Adds to whichever worker has the fewest, or takes from whichever has the most, one at a time.
     * Returns how many were left over.
     */
    private static int level(List<WorkerState> among, Map<WorkerState, Integer> counts, int change,
            Consumer<WorkerState> each) {
        int direction = Integer.signum(change);
        Map<WorkerState, Integer> order = new HashMap<>();
        for (WorkerState w : among) order.put(w, order.size());
        PriorityQueue<WorkerState> queue = new PriorityQueue<>(Comparator
                .comparingInt((WorkerState w) -> direction * counts.get(w)).thenComparingInt(order::get));
        queue.addAll(among);
        int left = change;
        while (left != 0 && !queue.isEmpty()) {
            WorkerState w = queue.poll();
            if (direction < 0 && counts.get(w) == 0) break;
            counts.merge(w, direction, Integer::sum);
            each.accept(w);
            left -= direction;
            queue.add(w);
        }
        return left;
    }

    /**
     * The same idea as enforceLeases, for players. A worker's own slider puts that many players there,
     * but they aren't stuck: if it gets too busy, they move along with its leases.
     */
    private void enforcePlayers() {
        if (!regions.isEmpty()) {
            for (PlayerState p : players) if (p.region == null) p.region = regions.get(random.nextInt(regions.size()));
            indexed = false;
        }
        Map<WorkerState, Integer> counts = new HashMap<>();
        for (WorkerState w : workers) counts.put(w, playersOn(w));
        Map<WorkerState, Integer> change = new LinkedHashMap<>();
        int size = players.size();
        for (WorkerState w : workers) {
            Double held = w.machine.manual.get(Knob.PLAYERS);
            if (held == null || !w.placePlayers || !w.machine.up() || leases(w) == 0) continue;
            w.placePlayers = false;
            int missing = (int) Math.round(held) - counts.get(w);
            change.put(w, missing);
            size += missing;
        }
        int missing = wantedPlayers() - size;
        List<WorkerState> open = workers.stream()
                .filter(w -> !change.containsKey(w) && (counts.get(w) > 0 || w.machine.up() && leases(w) > 0)).toList();
        if (missing > 0) {
            level(open.stream().filter(w -> w.machine.up() && leases(w) > 0).toList(), counts, missing,
                    w -> change.merge(w, 1, Integer::sum));
        } else if (missing < 0) {
            missing = level(open, counts, missing, w -> change.merge(w, -1, Integer::sum));
        }

        // Whatever is still too many are players waiting for a region. Newest players leave first.
        int waiting = Math.max(0, -missing);
        Set<PlayerState> leaving = new HashSet<>();
        for (int i = players.size() - 1; i >= 0; i--) {
            PlayerState p = players.get(i);
            WorkerState w = p.worker();
            if (w == null) {
                if (waiting-- > 0) leaving.add(p);
            } else if (change.getOrDefault(w, 0) < 0) {
                change.merge(w, 1, Integer::sum);
                leaving.add(p);
            }
        }
        if (!leaving.isEmpty()) {
            players.removeAll(leaving);
            indexed = false;
        }
        List<Region> homes = new ArrayList<>();
        change.forEach((w, count) -> {
            if (count <= 0) return;
            List<Region> owned = ownedBy(w);
            for (int i = 0; i < count; i++) homes.add(owned.get(random.nextInt(owned.size())));
        });
        if (!homes.isEmpty()) addPlayers(homes);
    }

    // ---- The simulation ----

    /** Moves the simulation forward a quarter of a second. */
    synchronized void step() {
        for (MachineState m : machines) stepMachine(m);
        stepRegions();
        stepOverload();
        stepExpired();
        stepDrains();
        removeEmptied();
        stepRebalance();
        enforceLeases();
        // Once per step, so dragging a slider doesn't flood the log.
        if (loaded > 0) info(count(loaded) + " loaded, " + regions.size() + " leases in total");
        if (unloaded > 0) info(count(unloaded) + " unloaded, " + regions.size() + " leases in total");
        loaded = 0;
        unloaded = 0;
        logMoves();
        stepPlayers();
        enforcePlayers();
        for (MachineState m : machines) if (m.powered) updateUsage(m);
        sinceHistory += STEP;
        if (sinceHistory >= 1) {
            sinceHistory = 0;
            for (MachineState m : machines) if (m.powered) pushHistory(m);
        }
    }

    private void stepMachine(MachineState m) {
        if (!m.powered && m.restartIn >= 0) {
            m.restartIn -= STEP;
            if (m.restartIn < 0) {
                m.powered = true;
                m.triggered = false;
                m.warned = false;
                m.recoverIn = 0;
                m.sinceReply = 0;
                rebalanceFor = 30;
                info(m.name + " is back online");
                return;
            }
        }
        Double held = m.manual.get(Knob.WATCHDOG);
        if (held != null || !m.powered) m.recoverIn = 0;
        if (m.recoverIn > 0) {
            m.recoverIn -= STEP;
            m.sinceReply += STEP;
            if (m.recoverIn <= 0) {
                m.triggered = false;
                m.warned = false;
                m.sinceReply = 0;
                if (m.worker != null) m.worker.freshPush = false;
                note(false, m.name + " restarted and is replying again", "%d machines restarted and are replying again", 0);
            }
            return;
        }
        if (!m.powered) m.sinceReply += STEP;
        else if (held != null) m.sinceReply = held;
        else m.sinceReply = Math.min(m.sinceReply + STEP, replyDelay(m) + random.nextDouble() * 0.25);

        if (m.sinceReply >= 3 && !m.warned) {
            m.warned = true;
            note(true, m.name + " has not replied for 3s", "%d machines have not replied for 3s", 0);
        }
        if (m.sinceReply < 2) m.warned = false;
        if (m.sinceReply >= WATCHDOG_SECONDS && !m.triggered) trigger(m);
        if (m.powered && m.triggered && m.sinceReply < WATCHDOG_SECONDS) {
            m.triggered = false;
            rebalanceFor = 30;
            info(m.name + " is replying again");
        }
    }

    /** A busy worker answers late: normal up to 30 ms per tick, and not at all once it's frozen. */
    private double replyDelay(MachineState m) {
        WorkerState w = m.worker;
        if (w == null) return 0.05;
        return frozen(w) ? Double.MAX_VALUE : 0.05 + Math.max(0, mspt(w) - 30) * 0.05;
    }

    private boolean frozen(WorkerState w) {
        double mspt = mspt(w);
        return mspt >= FROZEN_MSPT || mspt > OVERLOADED_MSPT && w.slammed();
    }

    private void trigger(MachineState m) {
        m.triggered = true;
        indexed = false;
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
        note(true, m.name + " watchdog triggered (10s), " + expired + " leases expired",
                "%d machines hit the watchdog (10s), %d leases expired", expired);
        triggers.addFirst(new ClusterSnapshot.Trigger(now(), m.name, m.powered ? "Frozen for 10s" : "No reply for 10s"));
        while (triggers.size() > 50) triggers.removeLast();
        untilReassign = 1;
        if (m.powered && !m.manual.containsKey(Knob.WATCHDOG)) {
            m.recoverIn = RESTART_SECONDS;
            note(false, "Restarting " + m.name + " after the freeze", "Restarting %d machines after the freeze", 0);
        }
    }

    private void stepRegions() {
        // About one renewal shows up every couple of seconds, however many leases there are.
        double renewChance = Math.min(1.0 / 250, 0.16 / Math.max(1, regions.size()));
        indexed = false;
        Set<WorkerState> emptied = new HashSet<>();
        int cancelled = 0;
        for (Region r : regions) {
            r.cooldown = Math.max(0, r.cooldown - STEP);
            if (!r.owner.holds(Knob.LOAD)) {
                if (random.nextInt(8) == 0) r.wobble = 0.85 + random.nextDouble() * 0.3;
                r.everyday += (r.normalCost * leaseWeight * r.wobble - r.everyday) * 0.1;
            }
            if (!r.owner.machine.up()) continue;
            r.leaseTimer -= STEP;
            if (r.lease == Lease.HEALTHY && random.nextDouble() < renewChance) {
                r.lease = Lease.RENEWING;
                r.leaseTimer = 1;
            } else if (r.lease == Lease.RENEWING && r.leaseTimer <= 0) {
                r.lease = Lease.HEALTHY;
                info("Lease " + r.name + " renewed (v" + r.version + ", 10s)");
            } else if (r.lease == Lease.MOVING && r.leaseTimer <= 0) {
                WorkerState from = r.owner;
                WorkerState to = r.target;
                r.lease = Lease.HEALTHY;
                r.target = null;
                if (to == null || !to.machine.up()) {
                    cancelled++;
                    continue;
                }
                give(r, to);
                arrived.merge(to, 1, Integer::sum);
                if (from.draining) emptied.add(from);
            }
        }
        if (cancelled > 0) warn("Move of " + count(cancelled) + " cancelled, target not ready");
        for (WorkerState w : emptied) if (leases(w) == 0) info(w.name + " is empty and safe to shut down");
    }

    private static String count(int regions) {
        return regions == 1 ? "1 region" : regions + " regions";
    }

    /** The region now belongs to this worker, with a new version. */
    private void give(Region r, WorkerState to) {
        r.cameFrom = r.owner;
        r.owner = to;
        indexed = false;
        r.lease = Lease.HEALTHY;
        r.version++;
        r.cooldown = COOLDOWN_SECONDS;
    }

    private void stepOverload() {
        for (WorkerState w : workers) {
            w.untilShed -= STEP;
            if (!w.machine.up()) {
                w.overloaded = false;
                w.overloadedFor = 0;
                continue;
            }
            double mspt = mspt(w);
            w.overloadedFor = mspt > OVERLOADED_MSPT ? w.overloadedFor + STEP : 0;
            if (!w.overloaded && w.overloadedFor >= OVERLOADED_FOR_SECONDS) {
                w.overloaded = true;
                w.saidNoRoom = false;
                note(true, w.name + " MSPT " + Math.round(mspt) + " for 5s, marked overloaded",
                        "%d workers marked overloaded", 0);
            }
            boolean frozen = frozen(w);
            if (!frozen) w.saidFrozen = false;
            if (!w.overloaded || w.untilShed > 0 || anyMovingFrom(w)) continue;
            if (frozen) {
                if (!w.saidFrozen) note(true, w.name + " is frozen and can't hand over its leases",
                        "%d workers are frozen and can't hand over their leases", 0);
                w.saidFrozen = true;
                continue;
            }
            w.untilShed = SECONDS_BETWEEN_MOVES;
            if (mspt >= RECOVERED_MSPT && handOff(w, false)) continue;
            if (mspt <= OVERLOADED_MSPT) {
                w.overloaded = false;
                note(false, w.name + " recovered (MSPT " + Math.round(mspt) + ")", "%d workers recovered", 0);
            } else if (!w.saidNoRoom) {
                w.saidNoRoom = true;
                note(true, w.name + " is still overloaded, and the other workers are just as busy",
                        "%d workers are overloaded with nowhere to hand off. This needs about "
                                + workersNeeded() + " workers", 0);
            }
        }
    }

    /**
     * Hands a batch of regions, with the players in them, to every worker that is less busy, least
     * busy first, until this one is fine or they're all about as busy. More workers means more places
     * to put them, so each one takes less. Also used for the expired regions of a frozen worker, which
     * move at once. Returns whether anything moved.
     */
    private boolean handOff(WorkerState w, boolean expired) {
        if (w.holds(Knob.LEASES)) return false;
        Map<WorkerState, Double> load = expectedLoads();
        List<Region> ready = ownedBy(w);
        ready.removeIf(r -> expired ? r.lease != Lease.EXPIRED : !r.settled());
        List<WorkerState> helpers = workers.stream()
                .filter(x -> x != w && x.available() && !x.holds(Knob.LEASES))
                .sorted(Comparator.comparingDouble(load::get)).toList();
        boolean moved = false;
        for (WorkerState helper : helpers) {
            if (ready.isEmpty() || load.get(w) < RECOVERED_MSPT) break;
            List<Region> batch = new ArrayList<>();
            double given = 0;
            for (Region r : ready) {
                double cost = r.cost();
                if (load.get(w) < RECOVERED_MSPT) break;
                if (given > 0 && given + cost > BATCH_MSPT) continue;
                if (r.cameFrom == helper && r.cooldown > 0) continue;
                double most = Math.min(MOST_HELPER_MSPT, (load.get(w) - cost) * HELPER_SHARE);
                if (load.get(helper) + cost > most) continue;
                batch.add(r);
                given += cost;
                load.merge(helper, cost, Double::sum);
                load.merge(w, -cost, Double::sum);
            }
            if (batch.isEmpty()) continue;
            moved = true;
            ready.removeAll(new HashSet<>(batch));
            if (expired) {
                for (Region r : batch) give(r, helper);
                leased.merge(helper, batch.size(), Integer::sum);
            } else {
                beginMove(batch, w, helper);
            }
        }
        return moved;
    }

    /** Workers that can take regions, least busy first, leaving held lease counts alone if possible. */
    private PriorityQueue<WorkerState> takers(Map<WorkerState, Double> load) {
        PriorityQueue<WorkerState> queue = new PriorityQueue<>(
                Comparator.comparing((WorkerState w) -> w.holds(Knob.LEASES)).thenComparing(load::get));
        for (WorkerState w : workers) if (w.available()) queue.add(w);
        return queue;
    }

    private static WorkerState take(PriorityQueue<WorkerState> takers, Map<WorkerState, Double> load, double cost) {
        WorkerState taker = takers.poll();
        load.merge(taker, cost, Double::sum);
        takers.add(taker);
        return taker;
    }

    /**
     * Finds new owners for expired leases. A machine that froze is restarting, so the others only
     * take a fair share and it gets the rest back. If it's really gone, they take it all.
     */
    private void stepExpired() {
        untilReassign -= STEP;
        if (untilReassign > 0) return;
        untilReassign = 0.5;
        Map<WorkerState, Double> load = null;
        PriorityQueue<WorkerState> takers = null;
        for (WorkerState w : workers) {
            if (leases(w) == 0) continue;
            List<Region> expired = ownedBy(w).stream().filter(r -> r.lease == Lease.EXPIRED).toList();
            if (expired.isEmpty()) continue;
            if (w.machine.up()) {
                for (Region r : expired) give(r, w);
                note(false, count(expired.size()) + " leased to " + w.name + " again",
                        "%d workers got back %d leases", expired.size());
            } else if (w.machine.recoverIn > 0) {
                handOff(w, true);
                takers = null;
            } else {
                if (takers == null) {
                    load = expectedLoads();
                    takers = takers(load);
                }
                if (takers.isEmpty()) return;
                for (Region r : expired.subList(0, (expired.size() + 4) / 5)) {
                    WorkerState taker = take(takers, load, r.cost());
                    give(r, taker);
                    leased.merge(taker, 1, Integer::sum);
                }
            }
        }
    }

    private void drain(WorkerState w) {
        w.draining = true;
        w.machine.manual.remove(Knob.LEASES);
    }

    private void stepDrains() {
        Map<WorkerState, Double> load = null;
        PriorityQueue<WorkerState> takers = null;
        for (WorkerState w : workers) {
            if (!w.draining || !w.machine.up() || leases(w) == 0 || anyMovingFrom(w)) continue;
            if (takers == null) {
                load = expectedLoads();
                takers = takers(load);
            }
            if (takers.isEmpty()) return;
            List<Region> ready = ownedBy(w).stream().filter(Region::settled).toList();
            Map<WorkerState, List<Region>> batches = new LinkedHashMap<>();
            for (Region r : ready.subList(0, (ready.size() + 2) / 3)) {
                batches.computeIfAbsent(take(takers, load, r.cost()), k -> new ArrayList<>()).add(r);
            }
            batches.forEach((taker, batch) -> beginMove(batch, w, taker));
        }
    }

    /** After something changes, evens out the lease counts a few at a time. */
    private void stepRebalance() {
        if (rebalanceFor <= 0) return;
        rebalanceFor -= STEP;
        untilRebalance -= STEP;
        if (untilRebalance > 0) return;
        untilRebalance = 0.5;
        List<WorkerState> open = workers.stream().filter(w -> w.available() && !w.holds(Knob.LEASES))
                .sorted(Comparator.comparingInt(this::leases).reversed()).toList();
        if (open.isEmpty()) return;
        double average = open.stream().mapToInt(this::leases).average().orElse(0);
        Map<WorkerState, Integer> counts = new HashMap<>();
        for (WorkerState w : open) counts.put(w, w.leases + w.incoming);
        Map<WorkerState, Double> load = expectedLoads();
        PriorityQueue<WorkerState> needy = new PriorityQueue<>(Comparator.comparingInt(counts::get));
        for (WorkerState w : open) {
            if (counts.get(w) <= average - 1 && !w.overloaded && !w.pushed()) needy.add(w);
        }
        for (WorkerState from : open) {
            int extra = leases(from) - (int) Math.ceil(average);
            if (extra < 1 || needy.isEmpty()) break;
            if (anyMovingFrom(from) || frozen(from)) continue;
            List<Region> owned = ownedBy(from);
            Collections.shuffle(owned, random); // a fair mix of busy and quiet ones
            Map<WorkerState, List<Region>> batches = new LinkedHashMap<>();
            int left = Math.max(1, extra / 2);
            for (int i = owned.size() - 1; i >= 0 && left > 0 && !needy.isEmpty(); i--) {
                Region r = owned.get(i);
                if (!r.settled()) continue;
                WorkerState to = needy.poll();
                if (load.get(to) + r.cost() > ROOM_MSPT) continue; // full, so leave it out
                load.merge(to, r.cost(), Double::sum);
                counts.merge(to, 1, Integer::sum);
                batches.computeIfAbsent(to, k -> new ArrayList<>()).add(r);
                if (counts.get(to) <= average - 1) needy.add(to);
                left--;
            }
            batches.forEach((to, batch) -> beginMove(batch, from, to));
        }
    }

    private void stepPlayers() {
        for (PlayerState p : players) if (random.nextInt(8) == 0) p.jitter = random.nextInt(13) - 6;
        if (random.nextInt(24) != 0 || players.isEmpty() || regions.isEmpty()) return;
        PlayerState p = players.get(random.nextInt(players.size()));
        Region to = regions.get(random.nextInt(regions.size()));
        WorkerState from = p.worker();
        if (from == null || to.lease == Lease.EXPIRED || !from.machine.up() || !to.owner.machine.up()) return;
        if (to.owner != from) info(p.name + " crossed border: " + from.name + " -> " + to.owner.name);
        p.region = to;
        indexed = false;
    }

    private void beginMove(List<Region> batch, WorkerState from, WorkerState to) {
        index();
        double cost = 0;
        for (Region r : batch) {
            r.lease = Lease.MOVING;
            r.leaseTimer = MOVE_SECONDS;
            r.target = to;
            cost += r.cost();
        }
        // Keep the totals right without adding everything up again.
        from.expected -= cost;
        to.expected += cost;
        from.moving += batch.size();
        to.incoming += batch.size();
        started.add(new Move(from, to, batch.size(), cost, batch.get(0).name));
    }

    /** One line for each move, or one line for all of them when there are a lot. */
    private void logMoves() {
        notes.forEach((together, note) -> {
            if (note.each.size() > 3) addLog(note.warning ? "WARN" : "INFO",
                    String.format(together, note.each.size(), note.total[0]));
            else for (String line : note.each) addLog(note.warning ? "WARN" : "INFO", line);
        });
        notes.clear();
        Map<WorkerState, List<Move>> byWorker = new LinkedHashMap<>();
        for (Move m : started) byWorker.computeIfAbsent(m.from, k -> new ArrayList<>()).add(m);
        if (byWorker.size() > 4) {
            info("Moving " + count(started.stream().mapToInt(Move::count).sum()) + " off " + byWorker.size() + " workers");
        } else {
            byWorker.forEach((from, moves) -> {
                if (moves.size() > 4) {
                    info(String.format(Locale.ROOT, "Moving %s (%.1fms) %s -> %d workers",
                            count(moves.stream().mapToInt(Move::count).sum()),
                            moves.stream().mapToDouble(Move::cost).sum(), from.name, moves.size()));
                    return;
                }
                for (Move m : moves) {
                    info(String.format(Locale.ROOT, "Moving %s (%.1fms) %s -> %s",
                            m.count == 1 ? m.only : count(m.count), m.cost, from.name, m.to.name));
                }
            });
        }
        started.clear();
        logReceived(arrived, " now on ");
        logReceived(leased, " leased to ");
    }

    /** Logs a line at the end of this step, or the shared line when more than three workers have the same news. */
    private void note(boolean warning, String line, String together, int amount) {
        Note note = notes.computeIfAbsent(together, k -> new Note(warning, new ArrayList<>(), new int[1]));
        note.each.add(line);
        note.total[0] += amount;
    }

    private void logReceived(Map<WorkerState, Integer> received, String what) {
        if (received.size() > 4) {
            info(count(received.values().stream().mapToInt(Integer::intValue).sum()) + what + received.size() + " workers");
        } else {
            received.forEach((w, count) -> info(count(count) + what + w.name));
        }
        received.clear();
    }

    private void beginRestart(MachineState m) {
        m.restartIn = 4;
        info("Restarting " + m.name);
    }

    private void updateUsage(MachineState m) {
        double cpu = 0.12;
        double ram = 0.33;
        double network = 27;
        WorkerState w = m.worker;
        if (w != null) {
            cpu = 0.15 + mspt(w) / 70;
            ram = 0.33 + leases(w) * 0.0003 + mspt(w) / 400;
            network = 7 + playersOn(w) * 0.85;
        }
        m.cpu = drift(m.cpu, cpu, 0.05);
        m.ram = drift(m.ram, ram, 0.01);
        m.heap = drift(m.heap, ram, 0.01);
        m.network = Math.max(0, m.network + (network - m.network) * 0.2 + (random.nextDouble() - 0.5) * 3);
        m.disk = m.normalDisk;
        applyManualUsage(m);
    }

    private static void applyManualUsage(MachineState m) {
        m.manual.forEach((knob, value) -> {
            switch (knob) {
                case CPU -> m.cpu = value / 100;
                case RAM -> m.ram = value / m.ramTotal;
                case HEAP -> m.heap = value / HEAP_GB;
                case DISK -> m.disk = value;
                case NETWORK -> m.network = value;
                default -> { }
            }
        });
    }

    private double drift(double value, double goal, double noise) {
        return Math.max(0.02, Math.min(0.98, value + (goal - value) * 0.2 + (random.nextDouble() - 0.5) * noise));
    }

    private void pushHistory(MachineState m) {
        double[] values = {m.cpu, m.ram, m.disk / m.diskTotal, Math.min(1, m.network / 100)};
        for (int i = 0; i < values.length; i++) {
            System.arraycopy(m.history[i], 1, m.history[i], 0, HISTORY - 1);
            m.history[i][HISTORY - 1] = Math.max(0, Math.min(1, values[i]));
        }
    }

    /** Adds up every worker's regions and players in one pass. The results are kept until something changes. */
    private void index() {
        if (indexed) return;
        indexed = true;
        for (WorkerState w : workers) {
            w.load = w.idle;
            w.expected = w.idle;
            w.leases = 0;
            w.moving = 0;
            w.incoming = 0;
            w.playing = 0;
            w.owned.clear();
        }
        for (Region r : regions) r.playing = 0;
        for (PlayerState p : players) {
            if (p.region != null) p.region.playing++;
            if (p.worker() != null) p.worker().playing++;
        }
        for (Region r : regions) {
            WorkerState w = r.owner;
            double cost = r.cost();
            // Expired regions have stopped, so they cost nothing until someone runs them again.
            if (r.lease != Lease.EXPIRED) w.load += cost;
            r.destination().expected += cost;
            w.leases++;
            w.owned.add(r);
            if (r.lease == Lease.MOVING) w.moving++;
            if (r.target != null) r.target.incoming++;
        }
    }

    private double mspt(WorkerState w) {
        index();
        return w.load;
    }

    /** Every worker's load once the moves that have started are done and expired regions run again. */
    private Map<WorkerState, Double> expectedLoads() {
        index();
        Map<WorkerState, Double> load = new HashMap<>();
        for (WorkerState w : workers) load.put(w, w.expected);
        return load;
    }

    private int leases(WorkerState w) {
        index();
        return w.leases;
    }

    private double tps(WorkerState w) {
        return w.machine.manual.getOrDefault(Knob.TPS, Math.min(20, 1000 / Math.max(1, mspt(w))));
    }

    /** From 0 to 1. Only used for ping. On automatic it follows how busy the workers are. */
    private double totalLoad() {
        Double held = manual.get(Knob.TOTAL_LOAD);
        if (held != null) return held / 100;
        // All the work there is, shared over the workers that are running. So it's full when they're all down.
        index();
        long running = workers.stream().filter(w -> w.machine.up()).count();
        return Math.min(1, workers.stream().mapToDouble(w -> w.expected).sum() / Math.max(1, running) / 50);
    }

    /** This worker's regions, most expensive first. */
    private List<Region> ownedBy(WorkerState w) {
        index();
        List<Region> owned = new ArrayList<>(w.owned);
        owned.sort(Comparator.comparingDouble(Region::cost).reversed());
        return owned;
    }

    private int playersOn(WorkerState w) {
        index();
        return w.playing;
    }

    private boolean anyMovingFrom(WorkerState w) {
        index();
        return w.moving > 0;
    }

    private boolean canHandOff(WorkerState w) {
        return workers.stream().anyMatch(x -> x != w && x.available());
    }

    // ---- Commands. These are examples until the real command list is decided. ----

    private static final List<String> COMMANDS = List.of(
            "/help",
            "/workers list",
            "/workers drain <worker>",
            "/workers resume <worker>",
            "/region info <region>",
            "/region move <region> <worker>",
            "/machine restart <machine>");

    private CommandSet commands(int mostRegions) {
        return new CommandSet(COMMANDS, Map.of(
                "<worker>", workers.stream().map(w -> w.id).toList(),
                "<region>", regions.stream().limit(mostRegions).map(r -> r.name).sorted().toList(),
                "<machine>", workers.stream().map(w -> w.machine.name).toList()));
    }

    public synchronized void execute(String command) {
        String typed = command.trim();
        if (typed.isEmpty()) return;
        info("> " + typed);
        String[] words = typed.split(" +");
        if (!commands(Integer.MAX_VALUE).isComplete(typed)) {
            warn("Unknown or incomplete command. Type /help for the list");
            return;
        }
        String key = words.length > 1 ? words[0] + " " + words[1] : words[0];
        switch (key) {
            case "/help" -> {
                for (String c : COMMANDS) info("  " + c);
            }
            case "/workers list" -> {
                for (WorkerState w : workers) {
                    String state = !w.machine.up() ? "offline" : w.draining ? "draining" : "online";
                    info(String.format(Locale.ROOT, "  %s: %s, %d regions, %d players, MSPT %.1f",
                            w.id, state, leases(w), playersOn(w), mspt(w)));
                }
            }
            case "/workers drain" -> {
                WorkerState w = worker(words[2]);
                if (!w.machine.up()) warn(w.name + " is offline");
                else if (w.draining) info(w.name + " is already draining");
                else if (!canHandOff(w)) warn("Can't drain the last available worker");
                else {
                    drain(w);
                    info("Draining " + w.name + ": moving " + leases(w) + " regions away");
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
                index();
                info(String.format(Locale.ROOT, "  %s: %s, v%d, cost %.1fms, %s",
                        r.name, r.owner.name, r.version, r.cost(), r.lease.name().toLowerCase(Locale.ROOT)));
            }
            case "/region move" -> {
                Region r = region(words[2]);
                WorkerState w = worker(words[3]);
                if (r.owner == w) info(r.name + " is already on " + w.name);
                else if (!w.available()) warn(w.name + " can't take regions right now");
                else if (r.lease == Lease.MOVING) warn(r.name + " is already moving");
                else if (r.lease == Lease.EXPIRED || !r.owner.machine.up()) warn(r.name + " is waiting for a new owner");
                else beginMove(List.of(r), r.owner, w);
            }
            case "/machine restart" -> {
                WorkerState w = workers.stream().filter(x -> x.machine.name.equals(words[2])).findFirst().orElseThrow();
                if (w.machine.powered && !ownedBy(w).isEmpty()) {
                    warn("Drain it first: /workers drain " + w.id);
                } else if (w.machine.restartIn >= 0) {
                    info(w.machine.name + " is already restarting");
                } else {
                    w.machine.powered = false;
                    beginRestart(w.machine);
                }
            }
            default -> warn("Not handled: " + key);
        }
    }

    private WorkerState worker(String id) {
        return workersById.get(id);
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

    /** The current state, with only the log lines newer than the given id (-1 for all). */
    synchronized ClusterSnapshot snapshot(long afterLogId) {
        List<ClusterSnapshot.Machine> machineViews = new ArrayList<>();
        for (MachineState m : machines) {
            machineViews.add(new ClusterSnapshot.Machine(m.name, m.role, m.up(), m.sinceReply, m != master,
                    m.cpu, m.ram * m.ramTotal, m.ramTotal, (int) Math.round(m.disk), m.network,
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
            workerViews.add(new ClusterSnapshot.Worker(w.name, w.machine.up(), w.draining, tps(w), mspt(w),
                    playersOn(w), w.machine.heap * HEAP_GB, HEAP_GB, healthy, changing, expired));
        }
        List<ClusterSnapshot.Player> playerViews = new ArrayList<>();
        // About half the usual ping when nothing is busy, up to three times it at full load.
        double slowdown = 0.5 + 2.5 * totalLoad();
        for (PlayerState p : players) {
            WorkerState w = p.worker();
            int ping = Math.max(1, (int) Math.round(p.basePing * slowdown) + p.jitter);
            playerViews.add(new ClusterSnapshot.Player(p.name, w == null ? "Waiting" : w.name, ping));
        }
        return new ClusterSnapshot("Simulated data", WATCHDOG_SECONDS, machineViews, workerViews, playerViews,
                List.copyOf(triggers), log.stream().filter(line -> line.id() > afterLogId).toList(), commands(SUGGESTED_REGIONS));
    }
}
