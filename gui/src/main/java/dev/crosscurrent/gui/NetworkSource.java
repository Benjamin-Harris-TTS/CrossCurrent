package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import dev.crosscurrent.link.ClusterSource;
import dev.crosscurrent.link.Wire;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

/** Reads snapshots from the simulator (later, the master). Keeps trying whenever it's not connected. */
public final class NetworkSource implements ClusterSource {
    private static final int SILENCE_MILLIS = 3000;
    private static final int RETRY_MILLIS = 1000;
    private static final int MAX_LOG = 1000;

    private final int port;
    private final Deque<ClusterSnapshot.LogLine> log = new ArrayDeque<>();
    private final BlockingQueue<String> outgoing = new LinkedBlockingQueue<>();
    private long nextLogId;
    private volatile ClusterSnapshot latest;
    private volatile Consumer<ClusterSnapshot> listener = snapshot -> { };

    public NetworkSource(int port) {
        this.port = port;
    }

    public void start() {
        daemon("cluster-link", this::connectForever);
    }

    private void connectForever() {
        while (true) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 2000);
                socket.setSoTimeout(SILENCE_MILLIS); // no data for this long counts as disconnected
                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                if (in.readInt() != Wire.HEADER) throw new IOException("Not a matching CrossCurrent version");
                outgoing.clear();
                Thread sender = daemon("cluster-commands", () -> sendCommands(socket));
                try {
                    while (true) receive(Wire.read(in));
                } finally {
                    sender.interrupt();
                }
            } catch (IOException e) {
                // Not running, closed, or went silent. Blank the window and try again.
            }
            latest = null;
            listener.accept(null);
            try {
                Thread.sleep(RETRY_MILLIS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void receive(ClusterSnapshot snapshot) {
        synchronized (log) {
            for (ClusterSnapshot.LogLine line : snapshot.newLog()) {
                // Renumbered here, because a restarted feeder starts counting from zero again.
                log.addLast(new ClusterSnapshot.LogLine(nextLogId++, line.text(), line.warning()));
            }
            while (log.size() > MAX_LOG) log.removeFirst();
        }
        latest = snapshot;
        listener.accept(snapshot);
    }

    private void sendCommands(Socket socket) {
        try {
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            while (true) {
                out.writeUTF(outgoing.take());
                out.flush();
            }
        } catch (IOException | InterruptedException e) {
            // The connection ended; the reading side handles it.
        }
    }

    private static Thread daemon(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    @Override
    public ClusterSnapshot snapshot() {
        return latest;
    }

    @Override
    public List<ClusterSnapshot.LogLine> log() {
        synchronized (log) {
            return List.copyOf(log);
        }
    }

    @Override
    public void onUpdate(Consumer<ClusterSnapshot> listener) {
        this.listener = listener;
    }

    @Override
    public void execute(String command) {
        if (latest != null) outgoing.add(command);
    }
}
