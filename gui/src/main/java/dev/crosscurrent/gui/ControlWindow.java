package dev.crosscurrent.gui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.Timer;

/**
 * Temporary window for controlling the pretend cluster. Delete it, and the lines in MainWindow that
 * open it, once the GUI connects to a real master.
 */
final class ControlWindow extends JFrame {
    private static final int MAX_LOAD = 120;

    private final SimulatedCluster cluster;
    private final JPanel list = new JPanel(new GridBagLayout());
    private final List<Row> rows = new ArrayList<>();
    private final JButton add = new JButton("Add worker");

    ControlWindow(SimulatedCluster cluster) {
        super("Simulation controls (temporary)");
        this.cluster = cluster;
        setDefaultCloseOperation(HIDE_ON_CLOSE);

        JPanel presets = new JPanel(new FlowLayout(FlowLayout.LEFT));
        presets.add(new JLabel("Presets:"));
        for (SimulatedCluster.Scenario scenario : SimulatedCluster.Scenario.values()) {
            JButton button = new JButton(scenario.toString());
            button.addActionListener(e -> {
                cluster.setScenario(scenario);
                refresh();
            });
            presets.add(button);
        }

        JPanel top = new JPanel(new BorderLayout());
        top.add(presets, BorderLayout.NORTH);
        JPanel addRow = new JPanel(new FlowLayout(FlowLayout.LEFT));
        add.addActionListener(e -> {
            cluster.addWorker();
            refresh();
        });
        addRow.add(add);
        addRow.add(new JLabel("Load is ms per tick. Over 50 means lag."));
        top.add(addRow, BorderLayout.SOUTH);

        JPanel holder = new JPanel(new BorderLayout());
        holder.add(list, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(holder);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        add(top, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        setSize(610, 420);
        setMinimumSize(new Dimension(560, 260));
        refresh();
        new Timer(500, e -> refresh()).start();
    }

    /** Opens to the right of the main window, or over its corner if the screen is too small. */
    void showBeside(JFrame main) {
        Rectangle screen = main.getGraphicsConfiguration().getBounds();
        int spare = screen.width - main.getWidth() - getWidth();
        if (spare >= 0) {
            main.setLocation(screen.x + spare / 2, main.getY());
            setLocation(main.getX() + main.getWidth(), main.getY());
        } else {
            setLocation(new Point(screen.x + screen.width - getWidth() - 20, screen.y + 60));
        }
        setAutoRequestFocus(false);
        setVisible(true);
        setAutoRequestFocus(true);
    }

    private void refresh() {
        List<SimulatedCluster.Control> workers = cluster.controls();
        add.setEnabled(cluster.canAddWorker());
        if (!rows.stream().map(r -> r.id).toList().equals(workers.stream().map(SimulatedCluster.Control::id).toList())) {
            rows.clear();
            list.removeAll();
            for (SimulatedCluster.Control worker : workers) rows.add(new Row(worker, rows.size()));
            list.revalidate();
            list.repaint();
        }
        for (int i = 0; i < rows.size(); i++) rows.get(i).update(workers.get(i));
    }

    /** One worker: name, load slider, automatic checkbox, power and remove buttons. */
    private final class Row {
        final String id;
        private final JLabel name = new JLabel();
        private final JSlider load = new JSlider(1, MAX_LOAD);
        private final JLabel value = new JLabel();
        private final JCheckBox auto = new JCheckBox("Auto", true);
        private final JButton power = new JButton("Turn off");
        private final JButton remove = new JButton("Remove");
        private boolean updating;
        private boolean online;

        Row(SimulatedCluster.Control worker, int row) {
            id = worker.id();
            load.getAccessibleContext().setAccessibleName(worker.name() + " load");
            load.addChangeListener(e -> {
                if (updating) return;
                auto.setSelected(false);
                value.setText(load.getValue() + " ms");
                cluster.setLoad(id, (double) load.getValue());
            });
            auto.addActionListener(e -> cluster.setLoad(id, auto.isSelected() ? null : (double) load.getValue()));
            power.addActionListener(e -> {
                cluster.setOnline(id, !online);
                refresh();
            });
            remove.addActionListener(e -> {
                cluster.removeWorker(id);
                refresh();
            });
            name.setPreferredSize(new Dimension(70, 24));
            load.setPreferredSize(new Dimension(170, 24));
            value.setPreferredSize(new Dimension(50, 24));
            JComponent[] parts = {name, load, value, auto, power, remove};
            GridBagConstraints c = new GridBagConstraints();
            c.gridy = row;
            c.insets = new Insets(4, 4, 4, 4);
            c.fill = GridBagConstraints.HORIZONTAL;
            for (JComponent part : parts) {
                c.weightx = part == load ? 1 : 0;
                list.add(part, c);
            }
        }

        void update(SimulatedCluster.Control worker) {
            online = worker.online();
            name.setText(worker.name());
            power.setText(online ? "Turn off" : "Turn on");
            remove.setText(worker.leaving() ? "Removing" : "Remove");
            remove.setEnabled(!worker.leaving());
            load.setEnabled(online);
            auto.setEnabled(online);
            if (load.getValueIsAdjusting()) return;
            updating = true;
            auto.setSelected(worker.manualLoad() == null);
            load.setValue((int) Math.round(worker.mspt()));
            updating = false;
            value.setText(online ? Math.round(worker.mspt()) + " ms" : "Off");
        }
    }
}
