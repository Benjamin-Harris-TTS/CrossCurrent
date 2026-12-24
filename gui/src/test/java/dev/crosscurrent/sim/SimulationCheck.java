package dev.crosscurrent.sim;

import dev.crosscurrent.gui.SoundCheck;
import dev.crosscurrent.gui.NetworkSource;
import dev.crosscurrent.link.ClusterSnapshot;
import java.util.List;

/** Plain checks with no test library. Exits with an error if any rule is broken. */
final class SimulationCheck {
    public static void main(String[] args) throws Exception {
        worksWithTheLookOfAMac();
        new SimulationCheck().healthyClusterStaysHealthy();
        new SimulationCheck().overloadedWorkerShedsRegionsAndRecovers();
        new SimulationCheck().failedMachineLosesItsRegionsAfterTheTimeout();
        new SimulationCheck().drainEmptiesAWorkerBeforeRestart();
        new SimulationCheck().suggestionsFollowWhatWasTyped();
        new SimulationCheck().shortWordsAreFilledIn();
        new SimulationCheck().losingAWorkerIsLikeRemovingIt();
        new SimulationCheck().shutdownCommands();
        new SimulationCheck().workersCanBeAddedAndRemoved();
        new SimulationCheck().thousandsOfWorkersKeepUp();
        new SimulationCheck().everyWorkerOffloadsInTurn();
        new SimulationCheck().loadMovesToTheOthersWithTheLeases();
        new SimulationCheck().helpersNeverEndUpWorse();
        new SimulationCheck().moreWorkersEachTakeLess();
        new SimulationCheck().slammedWorkerGoesPastTheWatchdog();
        new SimulationCheck().heldLeasesKeepTheLoad();
        new SimulationCheck().leaseAndPlayerCountsCanBeRaised();
        new SimulationCheck().leasesVaryButLoadIsEven();
        new SimulationCheck().playersNeedEnoughWorkers();
        new SimulationCheck().crowdedWorkerSharesItsPlayers();
        new SimulationCheck().morePlayersMeanMoreLeases();
        new SimulationCheck().hugeTypedNumbersWork();
        new SimulationCheck().totalLoadOnlyChangesPing();
        new SimulationCheck().everyNumberCanBeHeldAndReleased();
        new SimulationCheck().survivesRandomUse();
        SoundCheck.run();
        new SimulationCheck().logSaysWhenCommandsAreDone();
        new SimulationCheck().alarmFollowsTheWatchdog();
        new SimulationCheck().watchdogIgnoresDrainedMachines();
        new SimulationCheck().testButtonsReachTheGuiOnce();
        new SimulationCheck().guiReadsTheSimulatorAndGoesBlankWithoutIt();
        System.out.println("Simulation checks passed");
    }

    private static void assertTrue(boolean condition) {
        if (!condition) throw new AssertionError("expected true");
    }

    private static void assertEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected " + expected + " but was " + actual);
    }

    private final SimulatedCluster cluster = new SimulatedCluster(7);

    /** Runs the simulation, checking every step that every region has exactly one owner. */
    private void run(double seconds) {
        for (int i = 0; i < seconds * 4; i++) {
            cluster.step();
            assertEquals(knob(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LEASES),
                    (double) cluster.snapshot(-1).workers().stream().mapToInt(w -> w.leases() + w.expired()).sum());
        }
    }

    private ClusterSnapshot.Worker worker(String name) {
        return cluster.snapshot(-1).workers().stream().filter(w -> w.name().equals(name)).findFirst().orElseThrow();
    }

    private boolean logged(String text) {
        return cluster.snapshot(-1).newLog().stream().anyMatch(l -> l.text().contains(text));
    }

    void healthyClusterStaysHealthy() {
        run(120);
        assertTrue(cluster.snapshot(-1).triggers().isEmpty());
        assertTrue(cluster.snapshot(-1).workers().stream().allMatch(w -> w.mspt() < 40 && w.expired() == 0));
    }

    void overloadedWorkerShedsRegionsAndRecovers() {
        cluster.setScenario(SimulatedCluster.Scenario.SLOWING_DOWN);
        run(90);
        assertTrue(logged("marked overloaded"));
        assertTrue(logged("recovered"));
        assertTrue(cluster.snapshot(-1).workers().stream().allMatch(w -> w.mspt() < 45));
    }

    void failedMachineLosesItsRegionsAfterTheTimeout() {
        cluster.setScenario(SimulatedCluster.Scenario.MACHINE_FAILURE);
        run(9);
        assertEquals(0, worker("Worker D").expired());
        run(2);
        assertTrue(worker("Worker D").expired() > 0);
        assertEquals(0, worker("Worker D").leases());
        assertEquals(0, worker("Worker D").players());
        run(10);
        assertEquals(0, worker("Worker D").leases());
        assertEquals(1, cluster.snapshot(-1).triggers().size());
        assertEquals("No reply for 10s", cluster.snapshot(-1).triggers().get(0).reason());

        cluster.execute("/machine restart vm-worker-d");
        run(40);
        assertTrue(worker("Worker D").online());
        assertTrue(worker("Worker D").leases() > 5);
    }

    void drainEmptiesAWorkerBeforeRestart() {
        cluster.execute("/machine restart vm-worker-a");
        assertTrue(logged("Drain it first"));
        cluster.execute("/workers drain worker-a");
        run(40);
        assertEquals(0, worker("Worker A").leases());
        assertTrue(logged("safe to shut down"));
    }

    /**
     * macOS starts with its own look, where Metal's sliders crash. That closed the simulator right away in
     * v27. Motif stands in for it here, because the real one only exists on a Mac.
     */
    private static void worksWithTheLookOfAMac() throws Exception {
        javax.swing.UIManager.setLookAndFeel("com.sun.java.swing.plaf.motif.MotifLookAndFeel");
        boolean crashed = false;
        try {
            new javax.swing.JSlider().setUI(new javax.swing.plaf.metal.MetalSliderUI());
        } catch (NullPointerException e) {
            crashed = true;
        }
        assertTrue(crashed);
        dev.crosscurrent.link.Startup.useSameLookEverywhere();
        new javax.swing.JSlider().setUI(new javax.swing.plaf.metal.MetalSliderUI());
    }

    /** Short words work anywhere, as long as it's clear what they mean. */
    void shortWordsAreFilledIn() {
        cluster.setWorkerCount(28); // worker-a to worker-ab
        var commands = cluster.snapshot(-1).commands();
        assertEquals(List.of("worker-a", "worker-aa", "worker-ab"), commands.suggest("/workers drain a"));
        assertEquals("worker-b", commands.suggest("/workers drain b").get(0));
        assertEquals("/workers drain worker-a", commands.expand("/workers drain a"));
        assertEquals("/workers drain worker-ab", commands.expand("/w dr ab"));
        assertEquals("/workers drain worker-b", commands.expand("/workers drain B"));
        assertEquals("/machine shutdown vm-worker-c", commands.expand("/machine shutdown c"));
        assertEquals("/machine shutdown vm-worker-c", commands.expand("/m sh worker-c"));
        assertEquals("/machine restart vm-worker-aa ", commands.expand("/m r aa "));
        // Not clear, not finished or not a command: it's left as it was typed.
        assertEquals("/machine s", commands.expand("/machine s"));
        assertEquals("/workers drain worker-w", commands.expand("/w dr w"));
        assertEquals("/workers drain wo", commands.expand("/w dr wo"));
        assertEquals("/workers drain ", commands.expand("/w dr "));
        assertEquals("/workers drain zz", commands.expand("/w dr zz"));
        assertEquals("hello a", commands.expand("hello a"));
        assertEquals("/", commands.expand("/"));
        // Regions: a minus sign belongs to the number.
        var regions = new dev.crosscurrent.link.CommandSet(List.of("/region move <region> <worker>"),
                java.util.Map.of("<region>", List.of("r.2.1", "r.-2.1", "r.2.-1"), "<worker>", List.of("worker-a", "worker-b")));
        assertEquals("/region move r.2.1 worker-b", regions.expand("/region move 2.1 b"));
        assertEquals("/region move r.-2.1 worker-a", regions.expand("/r m -2.1 a"));
        assertEquals("/region move r.2.-1 ", regions.expand("/r m 2.-1 "));
        assertEquals("/region move 1 a", regions.expand("/region move 1 a")); // two regions end with 1
        // The master takes short words too, like the text console will.
        run(5);
        cluster.execute("/w dr a");
        assertTrue(logged("> /workers drain worker-a") && logged("Draining Worker A"));
    }

    /** However a worker goes away, the others end up just as busy as when it's removed. */
    void losingAWorkerIsLikeRemovingIt() {
        for (int gone = 1; gone <= 3; gone++) {
            for (double load : new double[] {0, 100}) {
                double removed = 0;
                for (String how : List.of("remove", "drain", "turn off", "fail")) {
                    double sum = 0;
                    for (int seed = 1; seed <= 3; seed++) {
                        SimulatedCluster c = new SimulatedCluster(seed);
                        for (int i = 0; i < 240; i++) c.step();
                        if (load > 0) c.set("worker-d", SimulatedCluster.Knob.LOAD, load);
                        for (int i = 0; i < 8; i++) c.step();
                        for (String id : List.of("worker-d", "worker-c", "worker-b").subList(0, gone)) {
                            switch (how) {
                                case "remove" -> c.removeWorker(id);
                                case "drain" -> c.execute("/workers drain " + id);
                                case "turn off" -> c.turnOff(id);
                                default -> c.fail(id);
                            }
                        }
                        for (int i = 0; i < 400; i++) c.step();
                        ClusterSnapshot after = c.snapshot(-1);
                        assertEquals(10 * (4 - gone) + 4, after.workers().stream().mapToInt(ClusterSnapshot.Worker::leases).sum());
                        assertEquals(40, after.players().size());
                        for (int i = 0; i < 40; i++) {
                            c.step();
                            sum += c.snapshot(-1).workers().stream().filter(w -> w.leases() > 0)
                                    .mapToDouble(ClusterSnapshot.Worker::mspt).average().orElseThrow();
                        }
                    }
                    double mspt = sum / 120;
                    if (how.equals("remove")) removed = mspt;
                    System.out.printf(java.util.Locale.ROOT, "%s %d of 4 with load %.0f: the others run at %.1f ms%n", how, gone, load, mspt);
                    // Regions have random sizes, so it's never exactly the same.
                    assertTrue(mspt < removed + 2 && mspt > removed - 5 && mspt < 45);
                }
            }
        }
    }

    void shutdownCommands() {
        run(5);
        cluster.execute("/machine shutdown b");
        run(0.5);
        assertTrue(machine("vm-worker-b").online() && !logged("Completed: /machine shutdown"));
        cluster.execute("/machine shutdown b");
        assertTrue(logged("vm-worker-b is already turning off"));
        run(30);
        assertTrue(!machine("vm-worker-b").online() && machine("vm-worker-b").drained() && logged("Completed: /machine shutdown vm-worker-b"));
        cluster.execute("/machine shutdown b");
        assertTrue(logged("vm-worker-b is already off"));

        // One that crashes before it's empty wasn't shut down.
        cluster.execute("/machine shutdown d");
        run(0.5);
        cluster.fail("worker-d");
        run(1);
        assertTrue(logged("Not completed: /machine shutdown vm-worker-d"));
        cluster.execute("/machine start d");
        run(60);
        assertTrue(logged("Completed: /machine start vm-worker-d") && worker("Worker D").leases() > 0);

        // The whole cluster asks first. Then everyone leaves, everything is saved, and nothing alarms.
        cluster.execute("/cluster shutdown");
        run(5);
        assertTrue(logged("Type /cluster shutdown confirm") && cluster.snapshot(-1).players().size() == 40);
        cluster.fail("worker-c");
        run(4);
        assertTrue(alarm() == YELLOW);
        cluster.execute("/cluster shutdown confirm");
        cluster.step();
        assertTrue(cluster.snapshot(-1).players().isEmpty() && machine("vm-worker-a").online());
        cluster.execute("/cluster shutdown confirm");
        assertTrue(logged("The cluster is already shutting down"));
        run(4);
        ClusterSnapshot off = cluster.snapshot(-1);
        assertTrue(off.machines().stream().filter(ClusterSnapshot.Machine::watched).allMatch(m -> !m.online() && m.drained()));
        assertTrue(off.workers().stream().allMatch(w -> w.leases() + w.expired() == 0) && logged("regions are saved"));
        assertTrue(logged("Completed: /cluster shutdown confirm"));
        for (int i = 0; i < 240; i++) {
            cluster.step();
            assertTrue(alarm() == null && cluster.snapshot(-1).players().isEmpty());
        }

        // Starting brings everything back, except the machine that was already off on purpose.
        cluster.execute("/cluster start");
        for (int i = 0; i < 240; i++) {
            cluster.step();
            assertTrue(alarm() == null);
        }
        assertTrue(logged("Completed: /cluster start") && cluster.snapshot(-1).players().size() == 40);
        for (String name : List.of("Worker A", "Worker C", "Worker D")) {
            assertTrue(worker(name).leases() > 0 && !worker(name).draining());
        }
        assertTrue(!machine("vm-worker-b").online() && machine("vm-worker-b").drained());
        cluster.execute("/cluster start");
        assertTrue(logged("The cluster is already on"));
        cluster.execute("/m start b");
        run(60);
        assertTrue(worker("Worker B").leases() > 0);

        // Changing your mind while it's still saving, and the presets, also bring it back.
        cluster.execute("/cluster shutdown confirm");
        run(1);
        cluster.execute("/cluster start");
        run(30);
        assertTrue(cluster.snapshot(-1).workers().stream().allMatch(w -> w.online() && w.leases() > 0 && !w.draining()));
        cluster.execute("/cluster shutdown confirm");
        run(20);
        cluster.setScenario(SimulatedCluster.Scenario.HEALTHY);
        run(60);
        assertTrue(cluster.snapshot(-1).workers().stream().allMatch(w -> w.online() && w.leases() > 0 && !w.draining()));
        assertEquals(40, cluster.snapshot(-1).players().size());
    }

    void suggestionsFollowWhatWasTyped() {
        assertEquals(List.of("/help", "/workers", "/region", "/machine", "/cluster"), cluster.snapshot(-1).commands().suggest("/"));
        assertEquals(List.of("list", "drain", "resume"), cluster.snapshot(-1).commands().suggest("/workers "));
        assertEquals(List.of("worker-a", "worker-b", "worker-c", "worker-d"), cluster.snapshot(-1).commands().suggest("/region move r.0.0 "));
        assertTrue(cluster.snapshot(-1).commands().suggest("/region move nowhere ").isEmpty());
        assertTrue(cluster.snapshot(-1).commands().suggest("hello").isEmpty());
        assertTrue(!cluster.snapshot(-1).commands().suggest("/machine restart vm").isEmpty());
    }

    void workersCanBeAddedAndRemoved() {
        cluster.setWorkerCount(5);
        run(40);
        assertTrue(worker("Worker E").leases() >= 2 && worker("Worker E").mspt() > 7);
        cluster.removeWorker("worker-b");
        run(40);
        assertEquals(4, workerIds().size());
        assertTrue(logged("Worker B removed"));
        cluster.setWorkerCount(5);
        assertEquals("worker-b", workerIds().get(4));
        // An offline worker can be removed too, once its regions have new owners.
        cluster.fail("worker-c");
        cluster.removeWorker("worker-c");
        run(40);
        assertEquals(4, workerIds().size());
        // The last available worker has to stay.
        for (String id : workerIds()) cluster.removeWorker(id);
        run(120);
        assertEquals(1, workerIds().size());
        cluster.setWorkerCount(0);
        assertEquals(1, cluster.workerCount());
    }

    void thousandsOfWorkersKeepUp() {
        cluster.setWorkerCount(30);
        assertTrue(workerIds().contains("worker-aa") && workerIds().contains("worker-ad"));
        cluster.setWorkerCount(2000);
        run(10);
        assertEquals(2000L, workerIds().stream().distinct().count());
        assertTrue(cluster.snapshot(-1).workers().stream().allMatch(w -> w.leases() >= 1));
        cluster.set("worker-a", SimulatedCluster.Knob.LOAD, 150.0);
        long start = System.nanoTime();
        for (int i = 0; i < 80; i++) {
            cluster.step();
            cluster.snapshot(-1);
            cluster.groups(0, 20);
        }
        double millis = (System.nanoTime() - start) / 80e6;
        System.out.printf("2000 workers: %.0f ms of every 250 ms%n", millis);
        assertTrue(millis < 125);
        assertTrue(worker("Worker A").mspt() < 60);
        cluster.setWorkerCount(4);
        run(60);
        assertEquals(List.of("worker-a", "worker-b", "worker-c", "worker-d"), workerIds());
    }

    /** Raising one worker after another: each one has to hand off leases, and players with them. */
    void everyWorkerOffloadsInTurn() {
        for (double load : new double[] {90, 120, 190}) {
            SimulationCheck check = new SimulationCheck();
            check.cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_PLAYERS, 400.0);
            check.run(10);
            for (String name : List.of("Worker A", "Worker B", "Worker C", "Worker D")) {
                check.cluster.set(name.toLowerCase().replace(' ', '-'), SimulatedCluster.Knob.LOAD, load);
                ClusterSnapshot.Worker before = check.worker(name);
                check.run(25);
                ClusterSnapshot.Worker after = check.worker(name);
                assertTrue(after.leases() < before.leases() && after.players() < before.players()
                        && after.mspt() < before.mspt());
            }
        }
    }

    private List<String> workerIds() {
        return cluster.snapshot(-1).workers().stream().map(w -> w.name().toLowerCase().replace(' ', '-')).toList();
    }

    private double knob(String group, SimulatedCluster.Knob knob) {
        return cluster.groups().stream().filter(g -> g.id().equals(group)).flatMap(g -> g.knobs().stream())
                .filter(k -> k.knob() == knob).findFirst().orElseThrow().value();
    }

    private void steps(double seconds) {
        for (int i = 0; i < seconds * 4; i++) cluster.step();
    }

    private double secondsSinceReply(String machine) {
        return cluster.snapshot(-1).machines().stream().filter(m -> m.name().equals(machine))
                .findFirst().orElseThrow().secondsSinceReply();
    }

    /** The main story: load goes up, the watchdog climbs, leases leave, and the others get busier. */
    void loadMovesToTheOthersWithTheLeases() {
        steps(5);
        double othersBefore = worker("Worker B").mspt() + worker("Worker C").mspt() + worker("Worker D").mspt();
        cluster.set("worker-a", SimulatedCluster.Knob.LOAD, 120.0);
        assertTrue(Math.abs(worker("Worker A").mspt() - 120) < 0.001);
        steps(4);
        assertTrue(secondsSinceReply("vm-worker-a") > 3);
        int leases = worker("Worker A").leases();
        run(40);
        assertTrue(worker("Worker A").leases() < leases);
        double othersAfter = worker("Worker B").mspt() + worker("Worker C").mspt() + worker("Worker D").mspt();
        assertTrue(worker("Worker A").mspt() < 60);
        assertTrue(othersAfter > othersBefore + 60);
        assertTrue(secondsSinceReply("vm-worker-a") < 2);
        assertTrue(cluster.snapshot(-1).triggers().isEmpty());

        // Back to automatic calms down everything it made heavy, even on the other workers.
        cluster.set("worker-a", SimulatedCluster.Knob.LOAD, null);
        run(40);
        assertTrue(cluster.snapshot(-1).workers().stream().allMatch(w -> w.mspt() < 25));
        assertEquals(44.0, knob(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LEASES));
        double least = cluster.snapshot(-1).workers().stream().mapToDouble(ClusterSnapshot.Worker::mspt).min().orElseThrow();
        assertTrue(worker("Worker A").mspt() > 8 && least > 8);
    }

    /** Whatever the slider says, the worker that was changed stays the busiest and the others never lag. */
    void helpersNeverEndUpWorse() {
        for (double load = 50; load < 200; load += 25) {
            // Setting it over and over, like dragging a slider, must not keep adding load.
            for (int i = 0; i < 4; i++) {
                cluster.set("worker-a", SimulatedCluster.Knob.LOAD, load);
                run(15);
            }
            for (String other : List.of("Worker B", "Worker C", "Worker D")) {
                assertTrue(worker(other).mspt() < worker("Worker A").mspt());
            }
        }
        double othersBefore = worker("Worker B").mspt();
        cluster.set("worker-a", SimulatedCluster.Knob.LOAD, 60.0);
        run(5);
        assertTrue(worker("Worker B").mspt() < othersBefore);
        cluster.set("worker-a", SimulatedCluster.Knob.LOAD, 0.0);
        assertTrue(worker("Worker A").mspt() < 0.001);
        assertTrue(cluster.snapshot(-1).triggers().isEmpty());
    }

    void moreWorkersEachTakeLess() {
        double withThree = extraLoadOnHelpers(new SimulatedCluster(5), 3);
        double withTen = extraLoadOnHelpers(new SimulatedCluster(5), 10);
        assertTrue(withTen > 0 && withThree > withTen * 2);
    }

    private static double extraLoadOnHelpers(SimulatedCluster cluster, int helpers) {
        cluster.setWorkerCount(helpers + 1);
        for (int i = 0; i < 400; i++) cluster.step();
        double before = helperLoad(cluster);
        cluster.set("worker-a", SimulatedCluster.Knob.LOAD, 120.0);
        for (int i = 0; i < 200; i++) cluster.step();
        return helperLoad(cluster) - before;
    }

    private static double helperLoad(SimulatedCluster cluster) {
        return cluster.snapshot(-1).workers().stream().skip(1).mapToDouble(ClusterSnapshot.Worker::mspt).average().orElseThrow();
    }

    /** All the way up: no replies, the watchdog triggers, the others help, and it gets the rest back. */
    void slammedWorkerGoesPastTheWatchdog() {
        for (double first : new double[] {0, 60, 120, 190}) {
            SimulationCheck check = new SimulationCheck();
            if (first > 0) check.cluster.set("worker-a", SimulatedCluster.Knob.LOAD, first);
            check.run(30);
            assertTrue(check.cluster.snapshot(-1).triggers().isEmpty());
            check.cluster.set("worker-a", SimulatedCluster.Knob.LOAD, 250.0);
            check.run(11);
            assertEquals("Frozen for 10s", check.cluster.snapshot(-1).triggers().get(0).reason());
            assertTrue(check.secondsSinceReply("vm-worker-a") > 10);
            assertTrue(!check.worker("Worker A").online());
            check.run(60);
            // Back online with what the others had no room for, and not stuck in a loop.
            assertEquals(1, check.cluster.snapshot(-1).triggers().size());
            assertTrue(check.worker("Worker A").online());
            assertEquals(0, check.worker("Worker A").expired());
            for (String other : List.of("Worker B", "Worker C", "Worker D")) {
                assertTrue(check.worker(other).mspt() < check.worker("Worker A").mspt());
            }
            // Regions that were cut in half are joined again once it's calm.
            check.cluster.setScenario(SimulatedCluster.Scenario.HEALTHY);
            check.run(40);
            assertEquals(44.0, check.knob(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LEASES));
            assertTrue(check.cluster.snapshot(-1).workers().stream().allMatch(w -> w.mspt() > 7 && w.mspt() < 22));
        }
    }

    void heldLeasesKeepTheLoad() {
        cluster.set("worker-a", SimulatedCluster.Knob.LEASES, 50.0);
        cluster.set("worker-a", SimulatedCluster.Knob.LOAD, 100.0);
        run(60);
        // Not exactly 100, because players walk in and out.
        assertTrue(Math.abs(worker("Worker A").mspt() - 100) < 5);
        assertEquals(50, worker("Worker A").leases());
    }

    void leaseAndPlayerCountsCanBeRaised() {
        double before = worker("Worker B").mspt();
        cluster.set("worker-b", SimulatedCluster.Knob.LEASES, 250.0);
        steps(5);
        assertEquals(250, worker("Worker B").leases());
        assertEquals(283.0, knob(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LEASES));
        assertTrue(worker("Worker B").mspt() > before + 10);
        cluster.set("worker-b", SimulatedCluster.Knob.LEASES, null);
        steps(30);
        assertEquals(44.0, knob(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LEASES));

        // A huge total is shared out evenly and the cluster still copes.
        cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LEASES, 5000.0);
assertTrue(cluster.snapshot(-1).workers().stream().allMatch(w -> w.leases() > 1100 && w.leases() < 1400));
        steps(60);
        assertTrue(cluster.snapshot(-1).workers().stream().allMatch(w -> w.mspt() < 40));
        assertTrue(cluster.snapshot(-1).triggers().isEmpty());
        cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LEASES, 0.0);
        steps(5);
        cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LEASES, null);
        cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_PLAYERS, 200.0);
        cluster.set("worker-c", SimulatedCluster.Knob.PLAYERS, 7.0);
        assertEquals(7, worker("Worker C").players());
        steps(20);
        assertEquals(200, cluster.snapshot(-1).players().size());
        assertTrue(cluster.snapshot(-1).players().stream().allMatch(p -> p.name().matches("Player \\d+")));
        assertEquals(200L, cluster.snapshot(-1).players().stream().map(ClusterSnapshot.Player::name).distinct().count());
    }

    /** Regions come in all sizes, so workers hold different numbers of leases for the same load. */
    void leasesVaryButLoadIsEven() {
        cluster.setWorkerCount(200);
        cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_PLAYERS, 25000.0);
        run(40);
        var leases = cluster.snapshot(-1).workers().stream().mapToInt(ClusterSnapshot.Worker::leases).summaryStatistics();
        var mspt = cluster.snapshot(-1).workers().stream().mapToDouble(ClusterSnapshot.Worker::mspt).summaryStatistics();
        assertTrue(leases.getMin() < 15 && leases.getMax() > 28);
        assertTrue(mspt.getMin() > 30 && mspt.getMax() < 45);
        // Players differ a little too, because some are busier than others.
        var players = cluster.snapshot(-1).workers().stream().mapToInt(ClusterSnapshot.Worker::players).summaryStatistics();
        assertTrue(players.getMin() > 95 && players.getMin() < 118 && players.getMax() > 132 && players.getMax() < 160);

        SimulatedCluster small = new SimulatedCluster(1);
        for (int i = 0; i < 80; i++) small.step();
        assertTrue(small.snapshot(-1).workers().stream().mapToInt(ClusterSnapshot.Worker::leases).distinct().count() > 1);
        small.execute("/region info r.0.0");
        assertTrue(small.snapshot(-1).newLog().stream().anyMatch(l -> l.text().matches(".*r\\.0\\.0: \\d+ x \\d+ chunks.*")));
    }

    /** Players are the main load: 25,000 need about 200 workers, like the plan in docs/architecture.md. */
    void playersNeedEnoughWorkers() {
        double[] mspt = new double[3];
        int[] workers = {20, 100, 200};
        for (int i = 0; i < workers.length; i++) {
            SimulatedCluster c = new SimulatedCluster(5);
            c.setWorkerCount(workers[i]);
            c.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_PLAYERS, 25000.0);
            assertTrue(c.groups().get(0).name().matches("Everything, needs about (19|20|21)\\d workers"));
            for (int step = 0; step < 240; step++) c.step();
            ClusterSnapshot now = c.snapshot(-1);
            mspt[i] = now.workers().stream().mapToDouble(ClusterSnapshot.Worker::mspt).max().orElseThrow();
            if (workers[i] == 20) assertTrue(now.triggers().size() >= 20);
            if (workers[i] == 20) assertTrue(now.averagePing() > 150);
            if (workers[i] == 100) assertTrue(now.workers().stream().allMatch(w -> w.online() && w.tps() < 17));
            if (workers[i] == 200) assertTrue(now.workers().stream().allMatch(w -> w.online() && w.tps() == 20 && w.mspt() < 45)
                    && now.triggers().isEmpty());
            if (workers[i] > 20) continue;
            // Adding the missing workers rescues it.
            c.setWorkerCount(200);
            for (int step = 0; step < 160; step++) c.step();
            assertTrue(c.snapshot(-1).workers().stream().allMatch(w -> w.online() && w.tps() == 20));
        }
        assertTrue(mspt[1] > mspt[2] * 1.5);
    }

    /** Lots of players on one worker: it gets busy and hands them to the others with its leases. */
    void crowdedWorkerSharesItsPlayers() {
        double before = worker("Worker A").mspt();
        cluster.set("worker-a", SimulatedCluster.Knob.PLAYERS, 300.0);
        assertEquals(300, worker("Worker A").players());
        assertTrue(worker("Worker A").mspt() > before + 70);
        int total = cluster.snapshot(-1).players().size();
        run(40);
        assertTrue(worker("Worker A").players() < 200 && worker("Worker B").players() > 40);
        assertEquals(total, cluster.snapshot(-1).players().size());
    }

    void morePlayersMeanMoreLeases() {
        var totalLeases = SimulatedCluster.Knob.TOTAL_LEASES;
        double before = 0;
        for (double players : new double[] {0, 10, 40, 100, 500, 25000}) {
            cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_PLAYERS, players);
            double leases = knob(SimulatedCluster.EVERYTHING, totalLeases);
            assertTrue(leases > before);
            before = leases;
            steps(2);
            assertEquals((int) players, cluster.snapshot(-1).players().size());
        }
        // Far fewer leases than players: 10 for each worker, plus one for every 10 players.
        assertEquals(2540.0, before);
        // Fewer players let leases go again, and extra players on one worker count too.
        cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_PLAYERS, null);
        assertEquals(44.0, knob(SimulatedCluster.EVERYTHING, totalLeases));
        cluster.set("worker-b", SimulatedCluster.Knob.PLAYERS, 300.0);
        assertEquals(300, worker("Worker B").players());
        assertEquals(73.0, knob(SimulatedCluster.EVERYTHING, totalLeases));
        // Setting the lease total by hand wins over the players.
        cluster.set(SimulatedCluster.EVERYTHING, totalLeases, 120.0);
        steps(5);
        assertEquals(120.0, knob(SimulatedCluster.EVERYTHING, totalLeases));
    }

    /** Typed numbers can go far past the end of the sliders, and it all still runs in real time. */
    void hugeTypedNumbersWork() {
        cluster.setWorkerCount(200);
        cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LEASES, 25000.0);
        cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_PLAYERS, 25000.0);
        steps(30);
        assertEquals(25000, cluster.snapshot(-1).players().size());
        long start = System.nanoTime();
        cluster.set("worker-a", SimulatedCluster.Knob.LOAD, 150.0);
        for (int i = 0; i < 40; i++) {
            cluster.step();
            cluster.snapshot(-1);
            cluster.groups();
        }
        double millis = (System.nanoTime() - start) / 40e6;
        System.out.printf("25000 leases and 25000 players: %.0f ms of every 250 ms%n", millis);
        assertTrue(millis < 125);
        cluster.setWorkerCount(4);

        cluster.setScenario(SimulatedCluster.Scenario.HEALTHY);
        steps(120);
        assertEquals(4, workerIds().size());
        assertEquals(40, cluster.snapshot(-1).players().size());
        for (SimulatedCluster.Group group : cluster.groups()) {
            for (SimulatedCluster.KnobView k : group.knobs()) {
                if (k.limit() < 1_000_000) continue;
                cluster.set(group.id(), k.knob(), 25000.0);
                assertHeld(group.id(), k.knob(), 25000);
                steps(2);
                cluster.set(group.id(), k.knob(), null);
            }
        }
        steps(120);
        assertTrue(cluster.snapshot(-1).workers().stream().allMatch(w -> w.online() && w.mspt() < 45));
    }

    void totalLoadOnlyChangesPing() {
        ClusterSnapshot before = cluster.snapshot(-1);
        cluster.set(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LOAD, 100.0);
        ClusterSnapshot after = cluster.snapshot(-1);
        assertTrue(after.averagePing() > before.averagePing() * 2);
        assertEquals(before.workers(), after.workers());
        assertEquals(before.newLog(), after.newLog());
        for (int i = 0; i < before.machines().size(); i++) {
            assertEquals(before.machines().get(i).cpu(), after.machines().get(i).cpu());
        }
    }

    private void assertHeld(String group, SimulatedCluster.Knob knob, double wanted) {
        double value = knob(group, knob);
        if (Math.abs(value - wanted) > 0.001) {
            throw new AssertionError(group + " " + knob + " should be held at " + wanted + " but was " + value);
        }
    }

    void everyNumberCanBeHeldAndReleased() {
        for (SimulatedCluster.Group group : cluster.groups()) {
            for (SimulatedCluster.KnobView k : group.knobs()) {
                double wanted = Math.min(k.max(), Math.round(k.max() * 0.3));
                cluster.set(group.id(), k.knob(), wanted);
                assertHeld(group.id(), k.knob(), wanted);
                steps(1);
                assertHeld(group.id(), k.knob(), wanted);
                cluster.set(group.id(), k.knob(), null);
                steps(3);
            }
        }
        cluster.setScenario(SimulatedCluster.Scenario.HEALTHY);
        assertTrue(cluster.groups().stream().flatMap(g -> g.knobs().stream()).allMatch(SimulatedCluster.KnobView::auto));
        run(30);
    }

    /** Random clicking for a long time. Nothing may crash, vanish or be owned twice. */
    void survivesRandomUse() {
        java.util.Random random = new java.util.Random(3);
        for (int i = 0; i < 3000; i++) {
            List<SimulatedCluster.Group> groups = cluster.groups();
            SimulatedCluster.Group group = groups.get(random.nextInt(groups.size()));
            SimulatedCluster.KnobView k = group.knobs().get(random.nextInt(group.knobs().size()));
            switch (random.nextInt(12)) {
                case 0 -> cluster.setWorkerCount(1 + random.nextInt(random.nextInt(20) == 0 ? 200 : 12));
                case 1 -> cluster.removeWorker(group.id());
                case 2 -> {
                    if (random.nextBoolean()) cluster.turnOn(group.id());
                    else if (random.nextBoolean()) cluster.turnOff(group.id());
                    else cluster.fail(group.id());
                }
                case 3 -> cluster.setScenario(SimulatedCluster.Scenario.values()[random.nextInt(3)]);
                case 4, 5 -> cluster.set(group.id(), k.knob(), null);
                default -> cluster.set(group.id(), k.knob(), random.nextDouble() * k.max());
            }
            steps(random.nextInt(8));
            ClusterSnapshot s = cluster.snapshot(-1);
            assertEquals((double) s.workers().stream().mapToInt(w -> w.leases() + w.expired()).sum(),
                    knob(SimulatedCluster.EVERYTHING, SimulatedCluster.Knob.TOTAL_LEASES));
            assertTrue(!s.workers().isEmpty());
        }
        cluster.setWorkerCount(6);
        cluster.setScenario(SimulatedCluster.Scenario.HEALTHY);
        steps(120);
        run(30);
        assertTrue(cluster.snapshot(-1).workers().stream().allMatch(w -> w.mspt() < 45));
    }

    /** The log says when a worker command is really done: not when it starts, and not when it fails. */
    void logSaysWhenCommandsAreDone() {
        run(5);
        for (String quiet : List.of("/help", "/workers list", "/workers nonsense", "/machine restart vm-worker-a")) cluster.execute(quiet);
        run(1);
        assertTrue(!logged("ompleted: "));

        cluster.execute("/workers drain worker-a");
        run(0.5);
        assertTrue(worker("Worker A").leases() > 0 && !logged("ompleted: "));
        run(30);
        assertTrue(worker("Worker A").leases() == 0 && logged("Completed: /workers drain worker-a"));
        cluster.execute("/machine restart vm-worker-a");
        run(2);
        assertTrue(!logged("Completed: /machine restart vm-worker-a"));
        run(10);
        assertTrue(logged("Completed: /machine restart vm-worker-a"));
        cluster.execute("/workers resume worker-a");
        assertTrue(logged("Completed: /workers resume worker-a"));
        run(60);

        String region = cluster.snapshot(-1).commands().options().get("<region>").stream().filter(r -> {
            cluster.execute("/region info " + r);
            return cluster.snapshot(-1).newLog().stream()
                    .anyMatch(l -> l.text().contains("  " + r + ":") && l.text().contains("Worker B") && l.text().endsWith("healthy"));
        }).findFirst().orElseThrow();
        cluster.execute("/region move " + region + " worker-c");
        run(1);
        assertTrue(!logged("Completed: /region move"));
        run(3);
        assertTrue(logged("Completed: /region move " + region + " worker-c"));

        // The worker dies halfway.
        cluster.execute("/workers drain worker-d");
        run(0.5);
        cluster.fail("worker-d");
        run(30);
        assertTrue(logged("Not completed: /workers drain worker-d"));
        cluster.execute("/workers resume worker-d"); // it's offline
        assertTrue(!logged("Completed: /workers resume worker-d"));
    }

    private static final ClusterSnapshot.CueColor RED = ClusterSnapshot.CueColor.RED;
    private static final ClusterSnapshot.CueColor YELLOW = ClusterSnapshot.CueColor.YELLOW;

    private ClusterSnapshot.CueColor alarm() {
        return SoundCheck.alarmFor(cluster.snapshot(-1));
    }

    /** Yellow from 3 seconds without a reply, red from the moment of the watchdog, and quiet when it's back. */
    void alarmFollowsTheWatchdog() {
        for (int i = 0; i < 240; i++) {
            cluster.step();
            assertTrue(alarm() == null);
        }
        cluster.fail("worker-b");
        for (int i = 1; i <= 400; i++) {
            cluster.step();
            double silent = cluster.snapshot(-1).machines().stream().filter(m -> m.name().equals("vm-worker-b"))
                    .findFirst().orElseThrow().secondsSinceReply();
            assertTrue(alarm() == (silent >= 10 ? RED : silent >= 3 ? YELLOW : null));
            assertEquals(!cluster.snapshot(-1).triggers().isEmpty(), alarm() == RED);
            assertTrue(i < 41 || alarm() == RED);
        }
        cluster.turnOn("worker-b");
        run(5);
        assertTrue(alarm() == null);

        // Removing a dead machine ends it too.
        cluster.fail("worker-d");
        run(20);
        assertTrue(alarm() == RED);
        cluster.removeWorker("worker-d");
        run(5);
        assertTrue(alarm() == null);

        // A slow worker is only late, and a planned restart is over before the watchdog.
        cluster.setScenario(SimulatedCluster.Scenario.SLOWING_DOWN);
        for (int i = 0; i < 240; i++) {
            cluster.step();
            assertTrue(alarm() != RED);
        }
        assertTrue(SoundCheck.alarmFor(null) == null);
    }

    private ClusterSnapshot.Machine machine(String name) {
        return cluster.snapshot(-1).machines().stream().filter(m -> m.name().equals(name)).findFirst().orElseThrow();
    }

    /** Turning a machine off on purpose, or losing one that's already empty, never bothers the watchdog. */
    void watchdogIgnoresDrainedMachines() {
        run(5);
        cluster.turnOff("worker-b");
        run(0.5);
        assertTrue(machine("vm-worker-b").online() && !machine("vm-worker-b").drained() && worker("Worker B").leases() > 0);
        for (int i = 0; i < 240; i++) {
            cluster.step();
            assertTrue(alarm() == null);
        }
        ClusterSnapshot.Machine off = machine("vm-worker-b");
        assertTrue(!off.online() && off.drained() && off.secondsSinceReply() > 20 && worker("Worker B").leases() == 0);
        assertTrue(cluster.snapshot(-1).triggers().isEmpty() && logged("vm-worker-b is empty and turned off"));
        assertTrue(!logged("not replied") && !logged("expired"));
        // Turned on again, it gets work and is watched again.
        cluster.turnOn("worker-b");
        run(60);
        assertTrue(machine("vm-worker-b").online() && !machine("vm-worker-b").drained() && worker("Worker B").leases() > 0);
        cluster.fail("worker-b");
        run(11);
        assertTrue(alarm() == RED);
        cluster.turnOn("worker-b");
        run(60);

        // Already drained: crashing or restarting it is fine, and it stays drained.
        cluster.execute("/workers drain worker-c");
        run(30);
        assertTrue(machine("vm-worker-c").drained() && machine("vm-worker-c").online());
        cluster.fail("worker-c");
        for (int i = 0; i < 80; i++) {
            cluster.step();
            assertTrue(alarm() == null);
        }
        cluster.turnOn("worker-c");
        run(10);
        assertTrue(machine("vm-worker-c").online() && machine("vm-worker-c").drained());
        cluster.execute("/workers resume worker-c");
        run(1);
        assertTrue(!machine("vm-worker-c").drained());
        run(60);

        // One that dies while it still has leases is a real failure, until those leases are safe on another worker.
        cluster.turnOff("worker-d");
        run(0.5);
        cluster.fail("worker-d");
        run(8);
        assertTrue(alarm() == YELLOW && worker("Worker D").leases() > 0);
        run(3);
        assertTrue(cluster.snapshot(-1).triggers().get(0).machine().equals("vm-worker-d"));
        run(30);
        assertTrue(alarm() == null && machine("vm-worker-d").drained());
        cluster.turnOn("worker-d");
        run(60);

        // Changing your mind keeps it on, and the last worker can't be turned off.
        cluster.turnOff("worker-a");
        run(1);
        cluster.turnOn("worker-a");
        run(60);
        assertTrue(machine("vm-worker-a").online() && worker("Worker A").leases() > 0 && !worker("Worker A").draining());
        for (String id : List.of("worker-a", "worker-b", "worker-c", "worker-d")) cluster.turnOff(id);
        run(120);
        assertTrue(logged("Can't turn off the last available worker") && machine("vm-worker-d").online());
        assertTrue(cluster.snapshot(-1).machines().stream().filter(m -> m.watched() && !m.online()).count() == 3 && alarm() == null);
    }

    /** Nothing makes the GUI flash by itself except the test buttons: the rest it works out from the data. */
    void testButtonsReachTheGuiOnce() throws Exception {
        for (int i = 0; i < 1200; i++) {
            if (i == 400) cluster.set("worker-a", SimulatedCluster.Knob.LOAD, 120.0);
            if (i == 800) cluster.setScenario(SimulatedCluster.Scenario.MACHINE_FAILURE);
            cluster.step();
        }
        assertTrue(cluster.latestCue() == 0);
        cluster.cue(RED); // before the GUI opens, so it must not arrive
        try (SimulatorServer server = new SimulatorServer(cluster, 0)) {
            NetworkSource gui = new NetworkSource(server.port());
            List<ClusterSnapshot.CueColor> heard = new java.util.concurrent.CopyOnWriteArrayList<>();
            gui.onUpdate(s -> {
                if (s != null) s.newCues().forEach(cue -> heard.add(cue.color()));
            });
            gui.start();
            waitFor(() -> gui.snapshot() != null);
            long start = System.nanoTime();
            cluster.cue(ClusterSnapshot.CueColor.GREEN);
            while (heard.isEmpty() && System.nanoTime() - start < 3e9) Thread.sleep(2);
            double millis = (System.nanoTime() - start) / 1e6;
            System.out.printf("A test flash reaches the GUI in %.0f ms%n", millis);
            assertTrue(millis < 150);
            cluster.cue(YELLOW);
            cluster.cue(RED);
            Thread.sleep(900);
            assertEquals(List.of(ClusterSnapshot.CueColor.GREEN, YELLOW, RED), List.copyOf(heard));
        }
    }

    void guiReadsTheSimulatorAndGoesBlankWithoutIt() throws Exception {
        SimulatorServer server = new SimulatorServer(cluster, 0);
        int port = server.port();
        NetworkSource gui = new NetworkSource(port);
        assertTrue(gui.snapshot() == null);
        gui.start();
        waitFor(() -> gui.snapshot() != null);
        ClusterSnapshot sent = cluster.snapshot(-1);
        ClusterSnapshot received = gui.snapshot();
        assertEquals(sent.workers(), received.workers());
        assertEquals(sent.players(), received.players());
        assertEquals(sent.commands(), received.commands());
        assertEquals(sent.machines().size(), received.machines().size());
        gui.execute("/workers list");
        waitFor(() -> gui.log().stream().anyMatch(l -> l.text().contains("worker-d: online")));
        assertEquals(1L, gui.log().stream().filter(l -> l.text().contains("> /workers list")).count());

        server.close();
        waitFor(() -> gui.snapshot() == null);
        assertTrue(!gui.log().isEmpty());
        try (SimulatorServer again = new SimulatorServer(new SimulatedCluster(8), port)) {
            waitFor(() -> gui.snapshot() != null);
        }
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 100 && !condition.getAsBoolean(); i++) Thread.sleep(100);
        assertTrue(condition.getAsBoolean());
    }
}
