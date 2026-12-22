package dev.crosscurrent.sim;

import dev.crosscurrent.link.ClusterSnapshot;
import dev.crosscurrent.link.CommandSet;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * A pretend cluster that follows the rules in docs/architecture.md, for building the GUI against.
 *
 * <p>Load lives in the leases: every region costs some ms per tick, and a worker's load is what its
 * regions add up to. So when a region moves, its load moves with it. A load slider sets how much load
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
        TOTAL_LEASES("Total leases (shared out)", 1, ""),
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
            boolean frozen, double mspt, List<KnobView> knobs) {}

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
    /** A worker never gets a region that would take it past this, so helping never makes it lag. */
    static final double ROOM_MSPT = 44;
    /** Nor one that would leave it busier than this share of the worker it's helping. */
    static final double HELPER_SHARE = 0.85;
    /** How much load one helper takes at a time. */
    static final double BATCH_MSPT = 8;
    /** At this load a worker stops answering, so it can't even hand its leases over. */
    static final double FROZEN_MSPT = 200;
    static final double RESTART_SECONDS = 6;
    static final int MAX_WORKERS = 12;

    private static final int NORMAL_LEASES = 200;
    /** As many leases or players as the connection to the GUI can carry. */
    private static final int MOST_ITEMS = 100_000;
    private static final int SUGGESTED_REGIONS = 500;
    private static final int NORMAL_PLAYERS = 41;
    private static final double IDLE_MSPT = 2;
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
        double untilShed;
        /** What the load slider says, and the load the worker had before the slider took over. */
        double loadSetting;
        double loadBefore;

        WorkerState(String id, String name, MachineState machine) {
            this.id = id;
            this.name = name;
            this.machine = machine;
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

        double cost() {
            double total = everyday;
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

    public SimulatedCluster(long seed) {
        random = new Random(seed);
        machines.add(master);
        for (int i = 0; i < 4; i++) newWorker();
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
        info("Simulated cluster started: 4 workers, 200 regions, 41 players");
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
        List<Group> groups = new ArrayList<>();
        groups.add(new Group(EVERYTHING, "Everything", false, true, false, false, 0, List.of(
                new KnobView(Knob.TOTAL_LOAD, 100, totalLoad() * 100, !manual.containsKey(Knob.TOTAL_LOAD)),
                new KnobView(Knob.TOTAL_LEASES, 5000, regions.size(), !manual.containsKey(Knob.TOTAL_LEASES)),
                new KnobView(Knob.TOTAL_PLAYERS, 500, players.size(), !manual.containsKey(Knob.TOTAL_PLAYERS)))));
        // Every worker's lease slider has the same range, and it grows with the busiest one.
        int most = workers.stream().mapToInt(this::leases).max().orElse(0);
        double leaseRange = Math.max(200, Math.ceil(most * 1.5 / 100) * 100);
        for (WorkerState w : workers) {
            MachineState m = w.machine;
            groups.add(new Group(w.id, w.name, true, m.powered, w.leaving, m.powered && m.triggered, mspt(w), List.of(
                    view(m, Knob.LOAD, 250, w.holds(Knob.LOAD) ? w.loadSetting : mspt(w)),
                    new KnobView(Knob.LEASES, leaseRange, leases(w), !w.holds(Knob.LEASES)),
                    view(m, Knob.WATCHDOG, 12, m.sinceReply),
                    view(m, Knob.PLAYERS, 150, playersOn(w)),
                    view(m, Knob.TPS, 20, tps(w)),
                    view(m, Knob.CPU, 100, m.cpu * 100),
                    view(m, Knob.RAM, m.ramTotal, m.ram * m.ramTotal),
                    view(m, Knob.HEAP, HEAP_GB, m.heap * HEAP_GB),
                    view(m, Knob.DISK, m.diskTotal, m.disk),
                    view(m, Knob.NETWORK, 1000, m.network))));
        }
        groups.add(new Group(MASTER, "Master machine", false, true, false, false, 0, List.of(
                view(master, Knob.CPU, 100, master.cpu * 100),
                view(master, Knob.RAM, master.ramTotal, master.ram * master.ramTotal),
                view(master, Knob.DISK, master.diskTotal, master.disk),
                view(master, Knob.NETWORK, 1000, master.network))));
        return groups;
    }

    private static KnobView view(MachineState m, Knob knob, double max, double value) {
        return new KnobView(knob, max, value, !m.manual.containsKey(knob));
    }

    /** Takes over one number, or hands it back to the simulation when the value is null. */
    public synchronized void set(String group, Knob knob, Double value) {
        Group now = groups().stream().filter(g -> g.id().equals(group)).findFirst().orElse(null);
        KnobView view = now == null ? null
                : now.knobs().stream().filter(k -> k.knob() == knob).findFirst().orElse(null);
        if (view == null || value != null && value.isNaN()) return;
        Double kept = value == null ? null : (Double) Math.max(0, Math.min(view.limit(), value));
        WorkerState w = worker(group);
        Map<Knob, Double> target = w != null ? w.machine.manual : group.equals(MASTER) ? master.manual : manual;
        if (knob == Knob.LOAD) {
            if (kept == null) releaseLoad(w); else setLoad(w, kept);
        }
        if (kept == null) target.remove(knob); else target.put(knob, kept);
        if (knob == Knob.LEASES && kept == null) rebalanceFor = 30;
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
            double sum = owned.stream().mapToDouble(Region::cost).sum();
            for (Region r : owned) r.add(w, change * (sum > 0 ? r.cost() / sum : 1.0 / owned.size()));
            if (owned.isEmpty()) w.idle += change;
        }
    }

    /** Takes away the load this worker's slider made, wherever its regions are now. */
    private void releaseLoad(WorkerState w) {
        w.idle = IDLE_MSPT;
        for (Region r : regions) r.added.remove(w);
        rebalanceFor = 30;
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

    private WorkerState newWorker() {
        String letter = "a";
        for (char c = 'a'; c <= 'z'; c++) {
            letter = String.valueOf(c);
            if (worker("worker-" + letter) == null) break;
        }
        String name = "Worker " + letter.toUpperCase(Locale.ROOT);
        MachineState machine = new MachineState("vm-worker-" + letter, name, 8, 100, 35 + random.nextInt(8));
        WorkerState w = new WorkerState("worker-" + letter, name, machine);
        machines.add(machine);
        workers.add(w);
        return w;
    }

    private void removeEmptied() {
        for (WorkerState w : List.copyOf(workers)) {
            if (!w.leaving || regions.stream().anyMatch(r -> r.owner == w || r.target == w)) continue;
            releaseLoad(w);
            workers.remove(w);
            machines.remove(w.machine);
            info(w.name + " removed");
        }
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
    }

    /** Removes regions. Their players move to another region, on the same worker if there is one. */
    private void unloadRegions(Set<Region> gone) {
        regions.removeAll(gone);
        Map<WorkerState, List<Region>> left = new HashMap<>();
        for (WorkerState w : workers) left.put(w, ownedBy(w));
        for (PlayerState p : players) {
            if (!gone.contains(p.region)) continue;
            List<Region> near = left.get(p.region.owner);
            if (near.isEmpty()) near = regions;
            p.region = near.isEmpty() ? null : near.get(random.nextInt(near.size()));
        }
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
    }

    /**
     * Keeps lease counts where the sliders put them, sharing the total out evenly. On automatic the
     * total is 200, plus any extra given to single workers, so turning one worker up really adds leases.
     */
    private void enforceLeases() {
        double total = NORMAL_LEASES;
        Map<WorkerState, List<Region>> owned = new HashMap<>();
        for (WorkerState w : workers) owned.put(w, ownedBy(w));
        List<WorkerState> toLoad = new ArrayList<>();
        Set<Region> toUnload = new HashSet<>();
        for (WorkerState w : workers) {
            Double held = w.machine.manual.get(Knob.LEASES);
            if (held == null) continue;
            total += Math.max(0, held - (double) NORMAL_LEASES / workers.size());
            if (!w.available()) continue;
            int missing = (int) Math.round(held) - owned.get(w).size();
            for (; missing > 0; missing--) toLoad.add(w);
            for (; missing < 0; missing++) toUnload.add(owned.get(w).remove(owned.get(w).size() - 1));
        }
        int missing = (int) Math.round(manual.getOrDefault(Knob.TOTAL_LEASES, total))
                - regions.size() - toLoad.size() + toUnload.size();
        if (missing > 0) {
            List<WorkerState> open = workers.stream().filter(w -> w.available() && !w.holds(Knob.LEASES)).toList();
            // New leases skip workers that are being kept busy, unless there is nowhere else.
            List<WorkerState> calm = open.stream().filter(w -> !w.pushed()).toList();
            if (!calm.isEmpty()) open = calm;
            Map<WorkerState, Integer> counts = new HashMap<>();
            for (WorkerState w : open) counts.put(w, owned.get(w).size());
            for (; missing > 0 && !open.isEmpty(); missing--) {
                WorkerState w = open.stream().min(Comparator.comparingInt(counts::get)).orElseThrow();
                counts.merge(w, 1, Integer::sum);
                toLoad.add(w);
            }
        }
        List<WorkerState> loose = workers.stream().filter(w -> !w.holds(Knob.LEASES)).toList();
        for (; missing < 0; missing++) {
            WorkerState w = loose.stream().max(Comparator.comparingInt(x -> owned.get(x).size())).orElse(null);
            if (w == null || owned.get(w).isEmpty()) break;
            toUnload.add(owned.get(w).remove(owned.get(w).size() - 1)); // the quietest one
        }
        if (!toUnload.isEmpty()) unloadRegions(toUnload);
        if (!toLoad.isEmpty()) loadRegions(toLoad);
        updateLeaseWeight(regions.size());
        if (!toLoad.isEmpty()) info(toLoad.size() + " regions loaded, " + regions.size() + " leases in total");
        if (!toUnload.isEmpty()) info(toUnload.size() + " regions unloaded, " + regions.size() + " leases in total");
    }

    /** The same idea as enforceLeases, for players. */
    private void enforcePlayers() {
        if (!regions.isEmpty()) {
            for (PlayerState p : players) if (p.region == null) p.region = regions.get(random.nextInt(regions.size()));
        }
        Map<WorkerState, Integer> counts = new HashMap<>();
        for (WorkerState w : workers) counts.put(w, 0);
        for (PlayerState p : players) if (p.worker() != null) counts.merge(p.worker(), 1, Integer::sum);
        Map<WorkerState, Integer> change = new LinkedHashMap<>();
        double total = NORMAL_PLAYERS;
        int size = players.size();
        for (WorkerState w : workers) {
            Double held = w.machine.manual.get(Knob.PLAYERS);
            if (held == null) continue;
            total += Math.max(0, held - (double) NORMAL_PLAYERS / workers.size());
            if (!w.machine.up() || leases(w) == 0) continue;
            int missing = (int) Math.round(held) - counts.get(w);
            change.put(w, missing);
            size += missing;
        }
        int missing = (int) Math.round(manual.getOrDefault(Knob.TOTAL_PLAYERS, total)) - size;
        List<WorkerState> open = workers.stream()
                .filter(w -> !w.holds(Knob.PLAYERS) && (counts.get(w) > 0 || w.machine.up() && leases(w) > 0)).toList();
        Comparator<WorkerState> byPlayers = Comparator.comparingInt(counts::get);
        List<WorkerState> running = open.stream().filter(w -> w.machine.up() && leases(w) > 0).toList();
        for (; missing > 0 && !running.isEmpty(); missing--) {
            WorkerState w = running.stream().min(byPlayers).orElseThrow();
            counts.merge(w, 1, Integer::sum);
            change.merge(w, 1, Integer::sum);
        }
        for (; missing < 0 && !open.isEmpty(); missing++) {
            WorkerState w = open.stream().max(byPlayers).orElseThrow();
            if (counts.get(w) == 0) break;
            counts.merge(w, -1, Integer::sum);
            change.merge(w, -1, Integer::sum);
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
        if (!leaving.isEmpty()) players.removeAll(leaving);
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
                for (WorkerState w : workers) if (w.machine == m) w.freshPush = false;
                info(m.name + " restarted and is replying again");
            }
            return;
        }
        if (!m.powered) m.sinceReply += STEP;
        else if (held != null) m.sinceReply = held;
        else m.sinceReply = Math.min(m.sinceReply + STEP, replyDelay(m) + random.nextDouble() * 0.25);

        if (m.sinceReply >= 3 && !m.warned) {
            m.warned = true;
            warn(m.name + " has not replied for 3s");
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
        for (WorkerState w : workers) {
            if (w.machine != m) continue;
            return frozen(w) ? Double.MAX_VALUE : 0.05 + Math.max(0, mspt(w) - 30) * 0.05;
        }
        return 0.05;
    }

    private boolean frozen(WorkerState w) {
        double mspt = mspt(w);
        return mspt >= FROZEN_MSPT || mspt > OVERLOADED_MSPT && w.slammed();
    }

    private void trigger(MachineState m) {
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
        triggers.addFirst(new ClusterSnapshot.Trigger(now(), m.name, m.powered ? "Frozen for 10s" : "No reply for 10s"));
        while (triggers.size() > 50) triggers.removeLast();
        untilReassign = 1;
        if (m.powered && !m.manual.containsKey(Knob.WATCHDOG)) {
            m.recoverIn = RESTART_SECONDS;
            info("Restarting " + m.name + " after the freeze");
        }
    }

    private void stepRegions() {
        // About one renewal shows up every couple of seconds, however many leases there are.
        double renewChance = Math.min(1.0 / 250, 0.16 / Math.max(1, regions.size()));
        Map<String, Integer> arrived = new LinkedHashMap<>();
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
                arrived.merge(to.name, 1, Integer::sum);
                if (from.draining) emptied.add(from);
            }
        }
        arrived.forEach((name, count) -> info(count(count) + " now on " + name));
        if (cancelled > 0) warn("Move of " + count(cancelled) + " cancelled, target not ready");
        for (WorkerState w : emptied) if (leases(w) == 0) info(w.name + " is empty and safe to shut down");
    }

    private static String count(int regions) {
        return regions == 1 ? "1 region" : regions + " regions";
    }

    /** The region now belongs to this worker, with a new version. */
    private static void give(Region r, WorkerState to) {
        r.owner = to;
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
                warn(w.name + " MSPT " + Math.round(mspt) + " for 5s, marked overloaded");
            }
            boolean frozen = frozen(w);
            if (!frozen) w.saidFrozen = false;
            if (!w.overloaded || w.untilShed > 0 || anyMovingFrom(w)) continue;
            if (frozen) {
                if (!w.saidFrozen) warn(w.name + " is frozen and can't hand over its leases");
                w.saidFrozen = true;
                continue;
            }
            w.untilShed = SECONDS_BETWEEN_MOVES;
            if (mspt >= RECOVERED_MSPT && handOff(w, false)) continue;
            if (mspt <= OVERLOADED_MSPT) {
                w.overloaded = false;
                info(w.name + " recovered (MSPT " + Math.round(mspt) + ")");
            } else if (!w.saidNoRoom) {
                w.saidNoRoom = true;
                warn(w.name + " is overloaded, but no other worker has room");
            }
        }
    }

    /**
     * Hands a batch of regions to each worker that has room, least busy first, until this one is
     * fine. More workers means more places to put them, so each one takes less. Also used for the
     * expired regions of a frozen worker, which move at once. Returns whether anything moved.
     */
    private boolean handOff(WorkerState w, boolean expired) {
        if (w.holds(Knob.LEASES)) return false;
        Map<WorkerState, Double> load = expectedLoads();
        List<Region> ready = new ArrayList<>(ownedBy(w));
        ready.removeIf(r -> expired ? r.lease != Lease.EXPIRED : !r.settled() || r.cooldown > 0);
        List<WorkerState> helpers = workers.stream()
                .filter(x -> x != w && x.available() && !x.overloaded && !x.pushed() && !x.holds(Knob.LEASES))
                .sorted(Comparator.comparingDouble(load::get)).toList();
        boolean moved = false;
        for (WorkerState helper : helpers) {
            List<Region> batch = new ArrayList<>();
            double given = 0;
            for (Region r : ready) {
                double cost = r.cost();
                if (load.get(w) < RECOVERED_MSPT) break;
                if (given > 0 && given + cost > BATCH_MSPT) continue;
                if (load.get(helper) + cost > Math.min(ROOM_MSPT, (load.get(w) - cost) * HELPER_SHARE)) continue;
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
                info(count(batch.size()) + " leased to " + helper.name);
            } else {
                beginMove(batch, w, helper);
            }
        }
        return moved;
    }

    /**
     * Finds new owners for expired leases. A machine that froze is restarting, so the others only
     * take what they have room for and it gets the rest back. If it's really gone, they take it all.
     */
    private void stepExpired() {
        untilReassign -= STEP;
        if (untilReassign > 0) return;
        untilReassign = 0.5;
        for (WorkerState w : List.copyOf(workers)) {
            List<Region> expired = ownedBy(w).stream().filter(r -> r.lease == Lease.EXPIRED).toList();
            if (expired.isEmpty()) continue;
            if (w.machine.up()) {
                for (Region r : expired) give(r, w);
                info(count(expired.size()) + " leased to " + w.name + " again");
            } else if (w.machine.recoverIn > 0) {
                handOff(w, true);
            } else {
                Map<WorkerState, Double> load = expectedLoads();
                Map<String, Integer> given = new LinkedHashMap<>();
                for (Region r : expired.subList(0, (expired.size() + 4) / 5)) {
                    WorkerState taker = lightest(load, w);
                    if (taker == null) return;
                    load.merge(taker, r.cost(), Double::sum);
                    give(r, taker);
                    given.merge(taker.name, 1, Integer::sum);
                }
                given.forEach((name, count) -> info(count(count) + " leased to " + name));
            }
        }
    }

    private void drain(WorkerState w) {
        w.draining = true;
        w.machine.manual.remove(Knob.LEASES);
    }

    private void stepDrains() {
        for (WorkerState w : workers) {
            if (!w.draining || !w.machine.up() || anyMovingFrom(w)) continue;
            List<Region> ready = ownedBy(w).stream().filter(Region::settled).toList();
            Map<WorkerState, Double> load = expectedLoads();
            Map<WorkerState, List<Region>> batches = new LinkedHashMap<>();
            for (Region r : ready.subList(0, (ready.size() + 2) / 3)) {
                WorkerState taker = lightest(load, w);
                if (taker == null) break;
                load.merge(taker, r.cost(), Double::sum);
                batches.computeIfAbsent(taker, k -> new ArrayList<>()).add(r);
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
        WorkerState most = null;
        WorkerState least = null;
        for (WorkerState w : workers) {
            if (!w.available() || w.holds(Knob.LEASES)) continue;
            if (most == null || leases(w) > leases(most)) most = w;
            if (!w.overloaded && !w.pushed() && (least == null || leases(w) < leases(least))) least = w;
        }
        if (most == null || least == null || anyMovingFrom(most)) return;
        int difference = leases(most) - leases(least);
        if (difference <= 2) return;
        double load = expected(least);
        List<Region> owned = ownedBy(most);
        List<Region> batch = new ArrayList<>();
        for (int i = owned.size() - 1; i >= 0 && batch.size() < Math.max(1, difference / 4); i--) {
            Region r = owned.get(i);
            if (!r.settled() || load + r.cost() > ROOM_MSPT) continue;
            load += r.cost();
            batch.add(r);
        }
        if (batch.isEmpty()) return;
        beginMove(batch, most, least);
        untilRebalance = 0.5;
    }

    private void stepPlayers() {
        for (PlayerState p : players) if (random.nextInt(8) == 0) p.jitter = random.nextInt(13) - 6;
        if (random.nextInt(24) != 0 || players.isEmpty() || regions.isEmpty()) return;
        PlayerState p = players.get(random.nextInt(players.size()));
        Region to = regions.get(random.nextInt(regions.size()));
        WorkerState from = p.worker();
        if (from == null || to.lease == Lease.EXPIRED || !from.machine.up() || !to.owner.machine.up()
                || from.holds(Knob.PLAYERS) || to.owner.holds(Knob.PLAYERS)) return;
        if (to.owner != from) info(p.name + " crossed border: " + from.name + " -> " + to.owner.name);
        p.region = to;
    }

    private void beginMove(List<Region> batch, WorkerState from, WorkerState to) {
        double cost = 0;
        for (Region r : batch) {
            r.lease = Lease.MOVING;
            r.leaseTimer = MOVE_SECONDS;
            r.target = to;
            cost += r.cost();
        }
        info(String.format(Locale.ROOT, "Moving %s (%.1fms) %s -> %s",
                batch.size() == 1 ? batch.get(0).name : count(batch.size()), cost, from.name, to.name));
    }

    private void beginRestart(MachineState m) {
        m.restartIn = 4;
        info("Restarting " + m.name);
    }

    private void updateUsage(MachineState m) {
        double cpu = 0.12;
        double ram = 0.33;
        double network = 27;
        for (WorkerState w : workers) {
            if (w.machine != m) continue;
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

    private double mspt(WorkerState w) {
        double total = w.idle;
        // Expired regions have stopped, so they cost nothing until someone runs them again.
        for (Region r : regions) if (r.owner == w && r.lease != Lease.EXPIRED) total += r.cost();
        return total;
    }

    /** Every worker's load once the moves that have started are done and expired regions run again. */
    private Map<WorkerState, Double> expectedLoads() {
        Map<WorkerState, Double> load = new HashMap<>();
        for (WorkerState w : workers) load.put(w, w.idle);
        for (Region r : regions) load.merge(r.destination(), r.cost(), Double::sum);
        return load;
    }

    private double expected(WorkerState w) {
        return expectedLoads().get(w);
    }

    private int leases(WorkerState w) {
        int count = 0;
        for (Region r : regions) if (r.owner == w) count++;
        return count;
    }

    private double tps(WorkerState w) {
        return w.machine.manual.getOrDefault(Knob.TPS, Math.min(20, 1000 / Math.max(1, mspt(w))));
    }

    /** From 0 to 1. Only used for ping. On automatic it follows how busy the workers are. */
    private double totalLoad() {
        Double held = manual.get(Knob.TOTAL_LOAD);
        if (held != null) return held / 100;
        return Math.min(1, workers.stream().filter(w -> w.machine.up()).mapToDouble(this::mspt).average().orElse(0) / 50);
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
        for (PlayerState p : players) if (p.worker() == w) count++;
        return count;
    }

    private boolean anyMovingFrom(WorkerState w) {
        return regions.stream().anyMatch(r -> r.owner == w && r.lease == Lease.MOVING);
    }

    /** The least busy worker that can take a region, leaving held lease counts alone if possible. */
    private WorkerState lightest(Map<WorkerState, Double> load, WorkerState except) {
        Comparator<WorkerState> best = Comparator.comparing((WorkerState w) -> w.holds(Knob.LEASES))
                .thenComparing(WorkerState::pushed).thenComparing(load::get);
        return workers.stream().filter(w -> w != except && w.available()).min(best).orElse(null);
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
