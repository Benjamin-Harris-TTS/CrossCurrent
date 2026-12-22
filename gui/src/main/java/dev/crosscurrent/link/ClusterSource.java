package dev.crosscurrent.link;

import java.util.List;
import java.util.function.Consumer;

/** Where the GUI gets its data and sends its commands. Safe to call from the UI thread. */
public interface ClusterSource {
    /** The newest data, or null when nothing is connected. */
    ClusterSnapshot snapshot();

    /** Log lines received so far, oldest first. They stay after a disconnect. */
    List<ClusterSnapshot.LogLine> log();

    /**
     * Calls this with all new data as soon as it arrives, and with null when the connection is lost or
     * can't be made. It can be on any thread.
     */
    void onUpdate(Consumer<ClusterSnapshot> listener);

    /** Sends a command. Its output comes back in the log. */
    void execute(String command);
}
