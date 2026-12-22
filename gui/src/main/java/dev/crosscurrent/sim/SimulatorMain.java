package dev.crosscurrent.sim;

import dev.crosscurrent.link.Wire;
import java.io.IOException;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/** Starts the temporary simulator. Closing its window stops the data. */
public final class SimulatorMain {
    private SimulatorMain() {}

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            SimulatedCluster cluster = new SimulatedCluster(System.nanoTime());
            try {
                new SimulatorServer(cluster, Wire.PORT);
            } catch (IOException e) {
                JOptionPane.showMessageDialog(null, "Could not start on port " + Wire.PORT
                        + ".\nThe simulator is probably already running.", "CrossCurrent simulator",
                        JOptionPane.ERROR_MESSAGE);
                System.exit(1);
            }
            cluster.start();
            new ControlWindow(cluster).setVisible(true);
        });
    }
}
