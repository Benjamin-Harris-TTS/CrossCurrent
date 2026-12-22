package dev.crosscurrent.sim;

import dev.crosscurrent.gui.NetworkSource;
import dev.crosscurrent.link.ClusterSnapshot;
import java.util.List;

/** Plain checks with no test library. Exits with an error if any rule is broken. */
final class SimulationCheck {
    public static void main(String[] args) throws Exception {
        new SimulationCheck().healthyClusterStaysHealthy();
        new SimulationCheck().overloadedWorkerShedsRegionsAndRecovers();
        new SimulationCheck().failedMachineLosesItsRegionsAfterTheTimeout();
        new SimulationCheck().drainEmptiesAWorkerBeforeRestart();
        new SimulationCheck().suggestionsFollowWhatWasTyped();
        new SimulationCheck().workersCanBeAddedAndRemoved();
        new SimulationCheck().manualLoadHoldsAndShedsRegions();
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

    /** Runs the simulation, checking every step that no region is ever lost or doubled. */
    private void run(double seconds) {
        for (int i = 0; i < seconds * 4; i++) {
            cluster.step();
            assertEquals(40, cluster.snapshot(-1).workers().stream().mapToInt(ClusterSnapshot.Worker::leases).sum());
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
        run(10);
        assertEquals(0, worker("Worker D").leases());
        assertEquals(1, cluster.snapshot(-1).triggers().size());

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

    void suggestionsFollowWhatWasTyped() {
        assertEquals(List.of("/help", "/workers", "/region", "/machine"), cluster.commands().suggest("/"));
        assertEquals(List.of("list", "drain", "resume"), cluster.commands().suggest("/workers "));
        assertEquals(List.of("worker-a", "worker-b", "worker-c", "worker-d"), cluster.commands().suggest("/region move r.0.0 "));
        assertTrue(cluster.commands().suggest("/region move nowhere ").isEmpty());
        assertTrue(cluster.commands().suggest("hello").isEmpty());
        assertTrue(!cluster.commands().suggest("/machine restart vm").isEmpty());
    }

    void workersCanBeAddedAndRemoved() {
        cluster.addWorker();
        run(40);
        assertTrue(worker("Worker E").leases() > 5);
        cluster.removeWorker("worker-b");
        run(40);
        assertEquals(4, cluster.controls().size());
        assertTrue(logged("Worker B removed"));
        cluster.addWorker();
        assertEquals("worker-b", cluster.controls().get(4).id());
        for (int i = 0; i < 20; i++) cluster.addWorker();
        assertEquals(12, cluster.controls().size());
        // An offline worker can be removed too, once its regions have new owners.
        cluster.setOnline("worker-c", false);
        cluster.removeWorker("worker-c");
        run(40);
        assertEquals(11, cluster.controls().size());
        // The last available worker has to stay.
        for (SimulatedCluster.Control c : cluster.controls()) cluster.removeWorker(c.id());
        run(120);
        assertEquals(1, cluster.controls().size());
    }

    void manualLoadHoldsAndShedsRegions() {
        cluster.setLoad("worker-a", 80.0);
        run(60);
        assertEquals(80.0, worker("Worker A").mspt());
        assertEquals(1, worker("Worker A").leases());
        cluster.setLoad("worker-a", null);
        run(40);
        assertTrue(worker("Worker A").leases() > 5);
        assertTrue(worker("Worker A").mspt() < 40);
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
