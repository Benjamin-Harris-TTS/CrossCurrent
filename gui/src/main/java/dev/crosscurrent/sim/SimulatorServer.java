package dev.crosscurrent.sim;

import dev.crosscurrent.link.ClusterSnapshot;
import dev.crosscurrent.link.Wire;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/** Sends the pretend cluster's numbers to any GUI on this computer. */
final class SimulatorServer implements AutoCloseable {
    private static final int SEND_EVERY_MILLIS = 250;

    private final SimulatedCluster cluster;
    private final ServerSocket server;

    /** Only listens on this computer, never on the network. */
    SimulatorServer(SimulatedCluster cluster, int port) throws IOException {
        this.cluster = cluster;
        this.server = new ServerSocket(port, 5, InetAddress.getLoopbackAddress());
        daemon("simulator-server", this::acceptForever);
    }

    int port() {
        return server.getLocalPort();
    }

    private void acceptForever() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                daemon("simulator-send", () -> send(socket));
                daemon("simulator-receive", () -> receive(socket));
            } catch (IOException e) {
                // Closed, or one bad connection. The loop decides which.
            }
        }
    }

    private void send(Socket socket) {
        try (socket) {
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            out.writeInt(Wire.HEADER);
            long lastLogId = -1;
            long lastCueId = cluster.latestCue(); // a GUI that just opened doesn't get old flashes
            while (!server.isClosed()) {
                ClusterSnapshot snapshot = cluster.snapshot(lastLogId, lastCueId);
                if (!snapshot.newLog().isEmpty()) lastLogId = snapshot.newLog().get(snapshot.newLog().size() - 1).id();
                Wire.write(out, snapshot);
                out.flush();
                if (!snapshot.newCues().isEmpty()) lastCueId = snapshot.newCues().get(snapshot.newCues().size() - 1).id();
                cluster.waitForCue(lastCueId, SEND_EVERY_MILLIS);
            }
        } catch (IOException | InterruptedException e) {
            // The GUI closed.
        }
    }

    private void receive(Socket socket) {
        try {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            while (true) cluster.execute(in.readUTF());
        } catch (IOException e) {
            // The GUI closed.
        }
    }

    private static void daemon(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
