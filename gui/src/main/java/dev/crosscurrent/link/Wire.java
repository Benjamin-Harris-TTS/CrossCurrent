package dev.crosscurrent.link;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * How data travels between the GUI and whatever feeds it. The feeder sends HEADER once, then a
 * snapshot every quarter second. The GUI sends commands back as text.
 *
 * <p>There is no login or encryption, so this is only for one computer. The real master connection
 * needs both (see docs/architecture.md).
 */
public final class Wire {
    public static final int PORT = 25590;
    public static final int HEADER = 0x43433035; // "CC05": change the number when the format changes
    private static final int MAX_ITEMS = 100_000;

    private Wire() {}

    private interface Writer<T> {
        void write(T item) throws IOException;
    }

    private interface Reader<T> {
        T read() throws IOException;
    }

    public static void write(DataOutputStream out, ClusterSnapshot s) throws IOException {
        out.writeUTF(s.label());
        out.writeDouble(s.watchdogTimeout());
        writeList(out, s.machines(), m -> {
            out.writeUTF(m.name());
            out.writeUTF(m.role());
            out.writeBoolean(m.online());
            out.writeDouble(m.secondsSinceReply());
            out.writeBoolean(m.watched());
            out.writeBoolean(m.drained());
            out.writeBoolean(m.off());
            out.writeDouble(m.cpu());
            out.writeDouble(m.ramUsedGb());
            out.writeDouble(m.ramTotalGb());
            out.writeInt(m.diskFreeGb());
            out.writeDouble(m.networkMbps());
            writeHistory(out, m.cpuHistory());
            writeHistory(out, m.ramHistory());
            writeHistory(out, m.diskHistory());
            writeHistory(out, m.networkHistory());
        });
        writeList(out, s.workers(), w -> {
            out.writeUTF(w.name());
            out.writeBoolean(w.online());
            out.writeBoolean(w.draining());
            out.writeDouble(w.tps());
            out.writeDouble(w.mspt());
            out.writeInt(w.players());
            out.writeDouble(w.heapUsedGb());
            out.writeDouble(w.heapTotalGb());
            out.writeInt(w.healthy());
            out.writeInt(w.changing());
            out.writeInt(w.expired());
        });
        writeList(out, s.players(), p -> {
            out.writeUTF(p.name());
            out.writeUTF(p.worker());
            out.writeInt(p.ping());
        });
        writeList(out, s.triggers(), t -> {
            out.writeUTF(t.time());
            out.writeUTF(t.machine());
            out.writeUTF(t.reason());
        });
        writeList(out, s.newLog(), l -> {
            out.writeLong(l.id());
            out.writeUTF(l.text());
            out.writeBoolean(l.warning());
        });
        writeList(out, s.newCues(), c -> {
            out.writeLong(c.id());
            out.writeByte(c.color().ordinal());
        });
        writeList(out, s.commands().patterns(), out::writeUTF);
        writeList(out, List.copyOf(s.commands().options().entrySet()), e -> {
            out.writeUTF(e.getKey());
            writeList(out, e.getValue(), out::writeUTF);
        });
    }

    public static ClusterSnapshot read(DataInputStream in) throws IOException {
        String label = in.readUTF();
        double timeout = in.readDouble();
        // Java evaluates arguments left to right, so these read in the order they were written.
        List<ClusterSnapshot.Machine> machines = readList(in, () -> new ClusterSnapshot.Machine(
                in.readUTF(), in.readUTF(), in.readBoolean(), in.readDouble(), in.readBoolean(), in.readBoolean(), in.readBoolean(),
                in.readDouble(), in.readDouble(), in.readDouble(), in.readInt(), in.readDouble(),
                readHistory(in), readHistory(in), readHistory(in), readHistory(in)));
        List<ClusterSnapshot.Worker> workers = readList(in, () -> new ClusterSnapshot.Worker(
                in.readUTF(), in.readBoolean(), in.readBoolean(), in.readDouble(), in.readDouble(), in.readInt(),
                in.readDouble(), in.readDouble(), in.readInt(), in.readInt(), in.readInt()));
        List<ClusterSnapshot.Player> players = readList(in, () -> new ClusterSnapshot.Player(
                in.readUTF(), in.readUTF(), in.readInt()));
        List<ClusterSnapshot.Trigger> triggers = readList(in, () -> new ClusterSnapshot.Trigger(
                in.readUTF(), in.readUTF(), in.readUTF()));
        List<ClusterSnapshot.LogLine> log = readList(in, () -> new ClusterSnapshot.LogLine(
                in.readLong(), in.readUTF(), in.readBoolean()));
        List<ClusterSnapshot.Cue> cues = readList(in, () -> new ClusterSnapshot.Cue(
                in.readLong(), readColor(in)));
        List<String> patterns = readList(in, in::readUTF);
        Map<String, List<String>> options = new LinkedHashMap<>();
        int count = readCount(in);
        for (int i = 0; i < count; i++) options.put(in.readUTF(), readList(in, in::readUTF));
        return new ClusterSnapshot(label, timeout, machines, workers, players, triggers, log, cues,
                new CommandSet(patterns, options));
    }

    private static <T> void writeList(DataOutputStream out, List<T> items, Writer<T> writer) throws IOException {
        out.writeInt(items.size());
        for (T item : items) writer.write(item);
    }

    private static <T> List<T> readList(DataInputStream in, Reader<T> reader) throws IOException {
        int count = readCount(in);
        List<T> items = new ArrayList<>();
        for (int i = 0; i < count; i++) items.add(reader.read());
        return items;
    }

    private static ClusterSnapshot.CueColor readColor(DataInputStream in) throws IOException {
        int number = in.readUnsignedByte();
        ClusterSnapshot.CueColor[] colors = ClusterSnapshot.CueColor.values();
        if (number >= colors.length) throw new IOException("Bad data: color " + number);
        return colors[number];
    }

    private static int readCount(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > MAX_ITEMS) throw new IOException("Bad data: list of " + count);
        return count;
    }

    private static void writeHistory(DataOutputStream out, double[] values) throws IOException {
        out.writeInt(values.length);
        for (double value : values) out.writeFloat((float) value);
    }

    private static double[] readHistory(DataInputStream in) throws IOException {
        double[] values = new double[readCount(in)];
        for (int i = 0; i < values.length; i++) values[i] = in.readFloat();
        return values;
    }
}
