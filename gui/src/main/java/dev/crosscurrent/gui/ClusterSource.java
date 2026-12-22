package dev.crosscurrent.gui;

import java.util.List;

/**
 * Where the GUI gets its data and sends its commands. The window only knows about this interface,
 * so the simulated cluster can be replaced by a connection to the real master without UI changes.
 * All methods must be safe to call from the UI thread and return quickly.
 */
public interface ClusterSource {
    ClusterSnapshot snapshot();

    /** What could come next, given everything typed so far (for example "/region move r"). */
    List<String> suggest(String typed);

    /** Runs a command. Its output appears in the log. */
    void execute(String command);
}
