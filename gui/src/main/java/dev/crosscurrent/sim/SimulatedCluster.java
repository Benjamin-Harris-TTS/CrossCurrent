package dev.crosscurrent.sim;

import dev.crosscurrent.link.ClusterSnapshot;
import dev.crosscurrent.link.CommandSet;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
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
        TOTAL_LEASES("Total leases", 1, ""),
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

    /** One slider: the real number right now, and whether it's automatic. */
    public record KnobView(Knob knob, double max, double value, boolean auto) {}

    /** A block of sliders: everything, one worker, or the master machine. */
    public record Group(String id, String name, boolean worker, boolean powered, boolean leaving,
            double mspt, List<KnobView> knobs) {}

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
    static final double SPLIT_ABOVE_MSPT = 8;
    static final double MERGE_BELOW_MSPT = 5;
    static final int MAX_WORKERS = 12;

    private static final int NORMAL_LEASES = 40;
    private static final int NORMAL_PLAYERS = 41;
    private static final double IDLE_MSPT = 2;
    private static final double HEAP_GB = 6;
    private static final double STEP = 0.25;
    private static final int HISTORY = 40;
    private static final int MAX_LOG = 500;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final List<String> NAMES = List.of("Steve_42", "AlexBuilds", "RedstoneRay", "MinerMae",
            "Creeperkid", "SkyBase_Sam", "Farmer_Joe", "NetherNick", "PixelPip", "IronIvy", "BlockBob", "LavaLena",
            "OreOscar", "EnderEve", "QuartzQuinn", "MossyMax", "TorchTina", "PistonPete", "CobbleCat", "GlowGus");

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
        /** The region this one was split from, or null. It merges back when things calm down. */
        Region parent;
        WorkerState owner;
        WorkerState target;
        int version = 1;
        /** Everyday cost, which wobbles a little around its normal value. */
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
        final String name;
        final int basePing;
        int jitter;
        Region region;

        PlayerState(String name, int basePing) {
            this.name = name;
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

    public SimulatedCluster(long seed) {
        random = new Random(seed);
        machines.add(master);
        for (int i = 0; i < 4; i++) newWorker();
        for (int i = 0; i < NORMAL_LEASES; i++) {
            newRegion(workers.get((i % 8) / 2)).version = 1 + random.nextInt(30);
        }
        for (int i = 0; i < NORMAL_PLAYERS; i++) newPlayer(regions.get(random.nextInt(regions.size())));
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
                        .max(Comparator.comparingInt(w -> ownedBy(w).size())).orElse(null);
                if (busiest == null || ownedBy(busiest).isEmpty()) return;
                List<Region> owned = ownedBy(busiest);
                for (int i = 0; i < Math.min(14, players.size()); i++) {
                    players.get(i).region = owned.get(i % Math.min(4, owned.size()));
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
        groups.add(new Group(EVERYTHING, "Everything", false, true, false, 0, List.of(
                new KnobView(Knob.TOTAL_LOAD, 100, totalLoad() * 100, !manual.containsKey(Knob.TOTAL_LOAD)),
                new KnobView(Knob.TOTAL_LEASES, 300, regions.size(), !manual.containsKey(Knob.TOTAL_LEASES)),
                new KnobView(Knob.TOTAL_PLAYERS, 500, players.size(), !manual.containsKey(Knob.TOTAL_PLAYERS)))));
        for (WorkerState w : workers) {
            MachineState m = w.machine;
            groups.add(new Group(w.id, w.name, true, m.powered, w.leaving, mspt(w), List.of(
                    view(m, Knob.LOAD, 250, w.holds(Knob.LOAD) ? w.loadSetting : mspt(w)),
                    view(m, Knob.LEASES, 80, ownedBy(w).size()),
                    view(m, Knob.WATCHDOG, 12, Math.min(12, m.sinceReply)),
                    view(m, Knob.PLAYERS, 150, playersOn(w)),
                    view(m, Knob.TPS, 20, tps(w)),
                    view(m, Knob.CPU, 100, m.cpu * 100),
                    view(m, Knob.RAM, m.ramTotal, m.ram * m.ramTotal),
                    view(m, Knob.HEAP, HEAP_GB, m.heap * HEAP_GB),
                    view(m, Knob.DISK, m.diskTotal, m.disk),
                    view(m, Knob.NETWORK, 1000, m.network))));
        }
        groups.add(new Group(MASTER, "Master machine", false, true, false, 0, List.of(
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
        Double kept = value == null ? null : (Double) Math.max(0, Math.min(view.max(), value));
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
        if (taker(w) == null) {
            warn("Can't remove the last available worker");
            return;
        }
        w.leaving = true;
        drain(w);
        info("Removing " + w.name + ": moving " + ownedBy(w).size() + " regions away first");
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

    private Region newRegion(WorkerState owner) {
        Set<String> used = regions.stream().map(r -> r.name).collect(Collectors.toSet());
        int i = 0;
        String name;
        do {
            name = "r." + (i % 8 - 3) + "." + (i / 8 - 1);
            i++;
        } while (used.contains(name));
        Region region = new Region(name, 0.6 + random.nextDouble() * 0.7);
        region.owner = owner;
        regions.add(region);
        return region;
    }

    /** Unloads a worker's quietest region. Its players move to another region. */
    private void unloadRegion(WorkerState w) {
        List<Region> owned = ownedBy(w);
        Region gone = owned.get(owned.size() - 1);
        regions.remove(gone);
        for (Region r : regions) if (r.parent == gone) r.parent = null;
        Region next = owned.size() > 1 ? owned.get(0) : regions.isEmpty() ? null : regions.get(0);
        for (PlayerState p : players) if (p.region == gone) p.region = next;
    }

    private void newPlayer(Region region) {
        Set<String> used = new HashSet<>();
        for (PlayerState p : players) used.add(p.name);
        String name = NAMES.stream().filter(n -> !used.contains(n)).findFirst().orElse(null);
        for (int i = NAMES.size() + 1; name == null; i++) {
            if (!used.contains("Player_" + i)) name = "Player_" + i;
        }
        PlayerState player = new PlayerState(name,
                random.nextInt(13) == 0 ? 160 + random.nextInt(50) : 18 + random.nextInt(80));
        player.region = region;
        players.add(player);
    }

    /**
     * Keeps lease counts where the sliders put them. On automatic the total is 40, plus any extra
     * given to single workers, so turning one worker up really adds leases. Split regions count
     * on top of that.
     */
    private void enforceLeases() {
        int before = regions.size();
        double total = NORMAL_LEASES + regions.stream().filter(r -> r.parent != null).count();
        for (WorkerState w : workers) {
            Double held = w.machine.manual.get(Knob.LEASES);
            if (held == null) continue;
            total += Math.max(0, held - (double) NORMAL_LEASES / workers.size());
            if (!w.available()) continue;
            int missing = (int) Math.round(held) - ownedBy(w).size();
            for (; missing > 0; missing--) newRegion(w);
            for (; missing < 0; missing++) unloadRegion(w);
        }
        int missing = (int) Math.round(manual.getOrDefault(Knob.TOTAL_LEASES, total)) - regions.size();
        Comparator<WorkerState> byLeases = Comparator.comparingInt(w -> ownedBy(w).size());
        for (; missing > 0; missing--) {
            WorkerState w = workers.stream().filter(x -> x.available() && !x.holds(Knob.LEASES)).min(byLeases).orElse(null);
            if (w == null) break;
            newRegion(w);
        }
        for (; missing < 0; missing++) {
            WorkerState w = workers.stream().filter(x -> !x.holds(Knob.LEASES)).max(byLeases).orElse(null);
            if (w == null || ownedBy(w).isEmpty()) break;
            unloadRegion(w);
        }
        int change = regions.size() - before;
        if (change > 0) info(change + " regions loaded, " + regions.size() + " leases in total");
        if (change < 0) info(-change + " regions unloaded, " + regions.size() + " leases in total");
    }

    /** The same idea as enforceLeases, for players. */
    private void enforcePlayers() {
        if (!regions.isEmpty()) {
            for (PlayerState p : players) if (p.region == null) p.region = regions.get(random.nextInt(regions.size()));
        }
        double total = NORMAL_PLAYERS;
        for (WorkerState w : workers) {
            Double held = w.machine.manual.get(Knob.PLAYERS);
            if (held == null) continue;
            total += Math.max(0, held - (double) NORMAL_PLAYERS / workers.size());
            List<Region> owned = ownedBy(w);
            if (!w.machine.up() || owned.isEmpty()) continue;
            int missing = (int) Math.round(held) - playersOn(w);
            for (; missing > 0; missing--) newPlayer(owned.get(random.nextInt(owned.size())));
            for (; missing < 0; missing++) removePlayer(w);
        }
        int missing = (int) Math.round(manual.getOrDefault(Knob.TOTAL_PLAYERS, total)) - players.size();
        for (; missing > 0; missing--) {
            WorkerState w = workers.stream()
                    .filter(x -> x.machine.up() && !x.holds(Knob.PLAYERS) && !ownedBy(x).isEmpty())
                    .min(Comparator.comparingInt(this::playersOn)).orElse(null);
            if (w == null) break;
            List<Region> owned = ownedBy(w);
            newPlayer(owned.get(random.nextInt(owned.size())));
        }
        for (; missing < 0; missing++) {
            WorkerState w = workers.stream().filter(x -> !x.holds(Knob.PLAYERS) && playersOn(x) > 0)
                    .max(Comparator.comparingInt(this::playersOn)).orElse(null);
            if (!removePlayer(w)) break;
        }
    }

    /** Removes the newest player on a worker, or a waiting one when the worker is null. */
    private boolean removePlayer(WorkerState w) {
        for (int i = players.size() - 1; i >= 0; i--) {
            if (players.get(i).worker() == w) {
                players.remove(i);
                return true;
            }
        }
        return false;
    }

    // ---- The simulation ----

    /** Moves the simulation forward a quarter of a second. */
    synchronized void step() {
        for (MachineState m : machines) stepMachine(m);
        for (Region r : regions) stepRegion(r);
        stepOverload();
        mergeQuiet();
        untilReassign -= STEP;
        if (untilReassign <= 0) reassignOne();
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
                m.sinceReply = 0;
                rebalanceFor = 30;
                info(m.name + " is back online");
                return;
            }
        }
        Double held = m.manual.get(Knob.WATCHDOG);
        if (!m.powered) m.sinceReply += STEP;
        else if (held != null) m.sinceReply = held;
        else m.sinceReply = Math.min(m.sinceReply + STEP, replyDelay(m) + random.nextDouble() * 0.25);

        if (m.sinceReply >= 3 && !m.warned) {
            m.warned = true;
            warn(m.name + " has not replied for 3s");
        }
        if (m.sinceReply < 2) m.warned = false;
        if (m.sinceReply >= WATCHDOG_SECONDS && !m.triggered) trigger(m);
        if (m.powered && m.triggered && m.sinceReply < 1) {
            m.triggered = false;
            rebalanceFor = 30;
            info(m.name + " is replying again");
        }
    }

    /** A busy worker answers late: normal up to 30 ms per tick, and past 10 seconds near 230 ms. */
    private double replyDelay(MachineState m) {
        for (WorkerState w : workers) if (w.machine == m) return 0.05 + Math.max(0, mspt(w) - 30) * 0.05;
        return 0.05;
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
    }

    private void stepRegion(Region r) {
        r.cooldown = Math.max(0, r.cooldown - STEP);
        if (!r.owner.holds(Knob.LOAD)) {
            if (random.nextInt(8) == 0) r.wobble = 0.85 + random.nextDouble() * 0.3;
            r.everyday += (r.normalCost * r.wobble - r.everyday) * 0.1;
        }
        if (!r.owner.machine.up()) return;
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
            if (!w.overloaded || w.untilShed > 0 || anyMovingFrom(w)) continue;
            w.untilShed = SECONDS_BETWEEN_MOVES;
            boolean moved = mspt >= RECOVERED_MSPT && shed(w);
            if (moved) continue;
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
     * Hands one region to each worker that has room, least busy first, until this one is fine. More
     * workers means more places to put it, so each one takes less. Returns whether anything moved.
     */
    private boolean shed(WorkerState w) {
        if (w.holds(Knob.LEASES)) return false;
        List<WorkerState> helpers = workers.stream()
                .filter(x -> x != w && x.available() && !x.overloaded && !x.holds(Knob.LEASES))
                .sorted(Comparator.comparingDouble(this::expected)).toList();
        if (helpers.stream().noneMatch(x -> expected(x) + MERGE_BELOW_MSPT / 2 < ROOM_MSPT)) return false;
        splitBusy(w);
        boolean moved = false;
        for (WorkerState helper : helpers) {
            for (Region r : ownedBy(w)) {
                double after = expected(w) - r.cost();
                if (expected(w) < RECOVERED_MSPT) return moved;
                if (!r.settled() || r.cooldown > 0) continue;
                if (expected(helper) + r.cost() > Math.min(ROOM_MSPT, after * HELPER_SHARE)) continue;
                beginMove(r, helper);
                moved = true;
                break;
            }
        }
        return moved;
    }

    /** Cuts this worker's busiest regions into pieces small enough to share out. */
    private void splitBusy(WorkerState w) {
        if (manual.containsKey(Knob.TOTAL_LEASES)) return;
        int before = 0;
        int after = 0;
        for (Region r : ownedBy(w)) {
            int pieces = (int) Math.ceil(r.cost() / SPLIT_ABOVE_MSPT);
            if (pieces < 2 || !r.settled()) continue;
            before++;
            after += pieces;
            r.normalCost /= pieces;
            r.everyday /= pieces;
            r.added.replaceAll((k, v) -> v / pieces);
            r.version++;
            List<Region> all = new ArrayList<>(List.of(r));
            for (int i = 1; i < pieces; i++) {
                Region piece = newRegion(w);
                piece.parent = r;
                piece.normalCost = r.normalCost;
                piece.everyday = r.everyday;
                piece.added = new HashMap<>(r.added);
                piece.version = r.version;
                piece.cooldown = r.cooldown;
                all.add(piece);
            }
            int next = 0;
            for (PlayerState p : players) if (p.region == r) p.region = all.get(next++ % pieces);
        }
        if (before > 0) info(w.name + " split " + before + " busy regions into " + after);
    }

    /** Puts split regions back together once both parts are quiet. */
    private void mergeQuiet() {
        int merged = 0;
        for (Region r : List.copyOf(regions)) {
            Region into = r.parent;
            if (into == null || !r.settled() || !into.settled() || r.cost() + into.cost() > MERGE_BELOW_MSPT) continue;
            into.normalCost += r.normalCost;
            into.everyday += r.everyday;
            r.added.forEach(into::add);
            into.version++;
            regions.remove(r);
            for (Region child : regions) if (child.parent == r) child.parent = into;
            for (PlayerState p : players) if (p.region == r) p.region = into;
            merged++;
        }
        if (merged > 0) info(merged + " quiet regions merged back, " + regions.size() + " leases in total");
    }

    private void reassignOne() {
        for (Region r : regions) {
            if (r.lease != Lease.EXPIRED) continue;
            WorkerState target = taker(r.owner);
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

    private void drain(WorkerState w) {
        w.draining = true;
        w.machine.manual.remove(Knob.LEASES);
    }

    private void stepDrains() {
        for (WorkerState w : workers) {
            if (!w.draining || !w.machine.up() || anyMovingFrom(w)) continue;
            List<Region> owned = ownedBy(w);
            WorkerState target = taker(w);
            if (!owned.isEmpty() && target != null) beginMove(owned.get(owned.size() - 1), target);
        }
    }

    /** After something changes, evens out the lease counts one region at a time. */
    private void stepRebalance() {
        if (rebalanceFor <= 0) return;
        rebalanceFor -= STEP;
        untilRebalance -= STEP;
        if (untilRebalance > 0) return;
        WorkerState most = null;
        WorkerState least = null;
        for (WorkerState w : workers) {
            if (!w.available() || w.holds(Knob.LEASES)) continue;
            if (most == null || ownedBy(w).size() > ownedBy(most).size()) most = w;
            if (!w.overloaded && (least == null || ownedBy(w).size() < ownedBy(least).size())) least = w;
        }
        if (most == null || least == null || anyMovingFrom(most)
                || ownedBy(most).size() - ownedBy(least).size() <= 2) return;
        List<Region> owned = ownedBy(most);
        Region r = owned.get(owned.size() - 1);
        if (!r.settled() || expected(least) + r.cost() > ROOM_MSPT) return;
        beginMove(r, least);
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

    private void beginMove(Region r, WorkerState target) {
        r.lease = Lease.MOVING;
        r.leaseTimer = MOVE_SECONDS;
        r.target = target;
        info(String.format(Locale.ROOT, "Moving %s (cost %.1fms) %s -> %s", r.name, r.cost(), r.owner.name, target.name));
    }

    private void finishMove(Region r) {
        r.lease = Lease.HEALTHY;
        if (r.target == null || !r.target.machine.up()) {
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
        double cpu = 0.12;
        double ram = 0.33;
        double network = 27;
        for (WorkerState w : workers) {
            if (w.machine != m) continue;
            cpu = 0.15 + mspt(w) / 70;
            ram = 0.25 + ownedBy(w).size() * 0.012 + mspt(w) / 400;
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
            m.history[i][HISTORY - 1] = values[i];
        }
    }

    private double mspt(WorkerState w) {
        double total = w.idle;
        for (Region r : regions) if (r.owner == w) total += r.cost();
        return total;
    }

    /** The load once every move that has started is done. */
    private double expected(WorkerState w) {
        double total = w.idle;
        for (Region r : regions) if (r.destination() == w) total += r.cost();
        return total;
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

    /** The best worker to give a region to, leaving out any whose lease count is held by hand. */
    private WorkerState leastBusy(WorkerState except) {
        return workers.stream().filter(w -> w != except && w.available() && !w.holds(Knob.LEASES))
                .min(Comparator.comparingDouble(this::expected)).orElse(null);
    }

    /** Like leastBusy, but a region that must go somewhere can also go to a held worker. */
    private WorkerState taker(WorkerState except) {
        WorkerState best = leastBusy(except);
        if (best != null) return best;
        return workers.stream().filter(w -> w != except && w.available())
                .min(Comparator.comparingDouble(this::expected)).orElse(null);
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

    synchronized CommandSet commands() {
        return new CommandSet(COMMANDS, Map.of(
                "<worker>", workers.stream().map(w -> w.id).toList(),
                "<region>", regions.stream().map(r -> r.name).sorted().toList(),
                "<machine>", workers.stream().map(w -> w.machine.name).toList()));
    }

    public synchronized void execute(String command) {
        String typed = command.trim();
        if (typed.isEmpty()) return;
        info("> " + typed);
        String[] words = typed.split(" +");
        if (!commands().isComplete(typed)) {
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
                            w.id, state, ownedBy(w).size(), playersOn(w), mspt(w)));
                }
            }
            case "/workers drain" -> {
                WorkerState w = worker(words[2]);
                if (!w.machine.up()) warn(w.name + " is offline");
                else if (w.draining) info(w.name + " is already draining");
                else if (taker(w) == null) warn("Can't drain the last available worker");
                else {
                    drain(w);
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
                else if (r.lease == Lease.EXPIRED || !r.owner.machine.up()) warn(r.name + " is waiting for a new owner");
                else beginMove(r, w);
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
                List.copyOf(triggers), log.stream().filter(line -> line.id() > afterLogId).toList(), commands());
    }
}
