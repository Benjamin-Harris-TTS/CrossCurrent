package dev.crosscurrent.sim;

import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import dev.crosscurrent.link.Version;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.ScrollPaneConstants;
import javax.swing.Timer;
import javax.swing.plaf.metal.MetalSliderUI;

/** Temporary window that controls the pretend cluster. Closing it stops the simulator. */
final class ControlWindow extends JFrame {
    private static final int REFRESH_MILLIS = 250;
    /** A worker shows this many sliders until More is pressed: load, leases and watchdog. */
    private static final int MAIN_SLIDERS = 3;
    /** Only this many workers are listed at once, so there can be thousands. */
    private static final int PAGE = 20;

    private final SimulatedCluster cluster;
    private final JPanel list = new JPanel();
    private final List<GroupPanel> panels = new ArrayList<>();
    private final JTextField workerCount = new JTextField(6);
    private final JLabel shown = new JLabel();
    private final JButton previous = new JButton("Previous");
    private final JButton next = new JButton("Next");
    private int page;

    ControlWindow(SimulatedCluster cluster) {
        super("CrossCurrent simulator v" + Version.NUMBER + " (temporary)");
        this.cluster = cluster;
        setDefaultCloseOperation(EXIT_ON_CLOSE);

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel("Presets:"));
        for (SimulatedCluster.Scenario scenario : SimulatedCluster.Scenario.values()) {
            JButton button = new JButton(scenario.toString());
            button.addActionListener(e -> {
                cluster.setScenario(scenario);
                refresh();
            });
            top.add(button);
        }
        JPanel counts = new JPanel(new FlowLayout(FlowLayout.LEFT));
        counts.add(new JLabel("Workers:"));
        workerCount.setHorizontalAlignment(JTextField.RIGHT);
        workerCount.getAccessibleContext().setAccessibleName("Number of workers");
        workerCount.addActionListener(e -> {
            try {
                cluster.setWorkerCount(Integer.parseInt(workerCount.getText().trim()));
            } catch (NumberFormatException wrong) {
                // Not a number: the next refresh puts the real one back.
            }
            getRootPane().requestFocusInWindow();
            refresh();
        });
        counts.add(workerCount);
        for (int change : new int[] {-1, 1}) {
            JButton button = new JButton(change < 0 ? "Remove one" : "Add one");
            button.addActionListener(e -> {
                cluster.setWorkerCount(cluster.workerCount() + change);
                refresh();
            });
            counts.add(button);
        }
        previous.addActionListener(e -> turnPage(-1));
        next.addActionListener(e -> turnPage(1));
        counts.add(previous);
        counts.add(next);
        counts.add(shown);
        JPanel head = new JPanel(new BorderLayout());
        head.add(top, BorderLayout.NORTH);
        head.add(counts, BorderLayout.CENTER);
        head.add(cueButtons(), BorderLayout.SOUTH);

        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        JPanel holder = new JPanel(new BorderLayout());
        holder.add(list, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(holder, ScrollPaneConstants.VERTICAL_SCROLLBAR_ALWAYS,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(20);
        add(head, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);

        // Right side of the screen; the GUI opens on the left.
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(620, Math.min(900, screen.height - 40));
        setMinimumSize(new Dimension(620, 300));
        setLocation(screen.x + screen.width - getWidth(), screen.y + 20);
        refresh();
        new Timer(REFRESH_MILLIS, e -> refresh()).start();
    }

    /** Makes the GUI flash and sound once, in each color. */
    private JPanel cueButtons() {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT));
        row.add(new JLabel("Test flash and sound:"));
        for (CueColor color : CueColor.values()) {
            JButton button = new JButton(switch (color) {
                case RED -> "Red";
                case YELLOW -> "Yellow";
                case GREEN -> "Green";
            });
            button.setBackground(switch (color) {
                case RED -> new Color(0xC62828);
                case YELLOW -> new Color(0xFFD21F);
                case GREEN -> new Color(0x4CCB6E);
            });
            button.setForeground(color == CueColor.RED ? Color.WHITE : Color.BLACK);
            button.getAccessibleContext().setAccessibleName("Test " + button.getText().toLowerCase(Locale.ROOT));
            button.addActionListener(e -> cluster.cue(color));
            row.add(button);
        }
        return row;
    }

    private void turnPage(int by) {
        page += by;
        refresh();
    }

    private void refresh() {
        int listed = cluster.listedWorkers();
        page = Math.max(0, Math.min(page, (listed - 1) / PAGE));
        List<SimulatedCluster.Group> groups = cluster.groups(page * PAGE, PAGE);
        if (!workerCount.isFocusOwner()) workerCount.setText(String.valueOf(cluster.workerCount()));
        boolean paged = listed > PAGE;
        for (JComponent part : List.of(previous, next, shown)) part.setVisible(paged);
        previous.setEnabled(page > 0);
        next.setEnabled((page + 1) * PAGE < listed);
        shown.setText(page * PAGE + 1 + "-" + Math.min(listed, (page + 1) * PAGE) + " of " + listed);
        List<String> ids = groups.stream().map(SimulatedCluster.Group::id).toList();
        if (!panels.stream().map(p -> p.id).toList().equals(ids)) {
            List<GroupPanel> old = List.copyOf(panels);
            panels.clear();
            list.removeAll();
            for (SimulatedCluster.Group group : groups) {
                // Keep existing panels, so opened ones stay open when a worker is added or removed.
                GroupPanel panel = old.stream().filter(p -> p.id.equals(group.id())).findFirst()
                        .orElseGet(() -> new GroupPanel(group));
                panels.add(panel);
                list.add(panel);
            }
            list.revalidate();
            list.repaint();
        }
        for (int i = 0; i < panels.size(); i++) panels.get(i).update(groups.get(i));
    }

    /** One block: a heading with buttons, then its sliders. */
    private final class GroupPanel extends JPanel {
        final String id;
        private final List<KnobRow> rows = new ArrayList<>();
        private final JLabel heading;
        private final JButton more = new JButton("More");
        private final JButton power = new JButton("Turn off");
        private final JButton fail = new JButton("Fail");
        private final JButton remove = new JButton("Remove");
        private final int alwaysShown;
        private boolean open;
        private boolean powered = true;
        private boolean staysOn = true;

        GroupPanel(SimulatedCluster.Group group) {
            super(new BorderLayout());
            id = group.id();
            alwaysShown = group.worker() ? MAIN_SLIDERS : id.equals(SimulatedCluster.MASTER) ? 0 : group.knobs().size();
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(1, 0, 0, 0, Color.GRAY),
                    BorderFactory.createEmptyBorder(2, 6, 6, 6)));

            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 2));
            if (alwaysShown < group.knobs().size()) buttons.add(more);
            if (group.worker()) {
                buttons.add(power);
                buttons.add(fail);
                buttons.add(remove);
            }
            more.addActionListener(e -> {
                open = !open;
                more.setText(open ? "Less" : "More");
                showRows();
            });
            power.addActionListener(e -> {
                if (staysOn) cluster.turnOff(id);
                else cluster.turnOn(id);
                refresh();
            });
            power.setToolTipText("Turning off moves everything to the other workers first");
            fail.addActionListener(e -> {
                cluster.fail(id);
                refresh();
            });
            fail.setToolTipText("Pulls the plug without warning, like a crash");
            remove.addActionListener(e -> {
                cluster.removeWorker(id);
                refresh();
            });
            heading = new JLabel(group.name());
            heading.setFont(heading.getFont().deriveFont(Font.BOLD, 14f));
            JPanel head = new JPanel(new BorderLayout());
            head.add(heading, BorderLayout.WEST);
            head.add(buttons, BorderLayout.EAST);
            head.setPreferredSize(new Dimension(100, 32));
            add(head, BorderLayout.NORTH);

            JPanel grid = new JPanel(new GridBagLayout());
            for (SimulatedCluster.KnobView knob : group.knobs()) rows.add(new KnobRow(this, group.name(), knob, grid, rows.size()));
            add(grid, BorderLayout.CENTER);
            showRows();
        }

        private void showRows() {
            for (int i = 0; i < rows.size(); i++) rows.get(i).setVisible(open || i < alwaysShown);
            revalidate();
        }

        void update(SimulatedCluster.Group group) {
            powered = group.powered();
            staysOn = powered && !group.turningOff();
            heading.setText(group.name() + (!powered ? group.turningOff() ? " (off)" : " (failed)" : group.frozen() ? " (watchdog triggered)" : group.turningOff() ? " (turning off)" : group.leaving() ? " (removing)" : group.worker()
                    ? ", now at " + Math.round(group.mspt()) + " ms with " + group.players()
                            + (group.players() == 1 ? " player" : " players") : ""));
            power.setText(staysOn ? "Turn off" : "Turn on");
            fail.setEnabled(powered);
            remove.setEnabled(!group.leaving());
            for (int i = 0; i < rows.size(); i++) {
                // Once the watchdog triggers, the worker has no leases until it's back.
                boolean leaseless = group.frozen() && rows.get(i).knob == SimulatedCluster.Knob.LEASES;
                rows.get(i).update(group.knobs().get(i), powered && !leaseless);
            }
        }
    }

    /** One number: a slider, a box to type in, and the Auto switch. */
    private final class KnobRow {
        private final String group;
        private final SimulatedCluster.Knob knob;
        private final JLabel name;
        private final JSlider slider;
        private final JTextField box = new JTextField(6);
        private final JLabel unit;
        private final Switch auto = new Switch();
        private boolean updating;
        private double current;

        KnobRow(GroupPanel parent, String groupName, SimulatedCluster.KnobView view, JPanel grid, int row) {
            group = parent.id;
            knob = view.knob();
            name = new JLabel(knob.label);
            slider = new JSlider(0, (int) Math.round(view.max() / knob.step));
            slider.setUI(new JumpingSliderUI());
            unit = new JLabel(knob.unit);
            String spoken = groupName + " " + knob.label;
            slider.getAccessibleContext().setAccessibleName(spoken);
            box.getAccessibleContext().setAccessibleName(spoken + " number");
            auto.getAccessibleContext().setAccessibleName(spoken + " auto");
            box.setHorizontalAlignment(JTextField.RIGHT);

            slider.addChangeListener(e -> {
                if (!updating) take(slider.getValue() * knob.step);
            });
            box.addActionListener(e -> typed());
            box.addFocusListener(new FocusAdapter() {
                @Override
                public void focusGained(FocusEvent e) {
                    box.selectAll();
                }
            });
            auto.addActionListener(e -> {
                cluster.set(group, knob, auto.isSelected() ? null : (Double) current);
                refresh();
            });

            name.setPreferredSize(new Dimension(parent.id.equals(SimulatedCluster.EVERYTHING) ? 205 : 75, 24));
            slider.setPreferredSize(new Dimension(150, 24));
            unit.setPreferredSize(new Dimension(36, 24));
            GridBagConstraints c = new GridBagConstraints();
            c.gridy = row;
            c.insets = new Insets(1, 4, 1, 4);
            c.fill = GridBagConstraints.HORIZONTAL;
            for (JComponent part : List.of(name, slider, box, unit, auto)) {
                c.weightx = part == slider ? 1 : 0;
                grid.add(part, c);
            }
        }

        /** Moving a slider or typing a number turns Auto off. */
        private void take(double value) {
            auto.setSelected(false);
            box.setText(format(value));
            cluster.set(group, knob, value);
        }

        private void typed() {
            try {
                take(Double.parseDouble(box.getText().trim().replace(',', '.')));
            } catch (NumberFormatException e) {
                // Not a number: the next refresh puts the real one back.
            }
            slider.requestFocusInWindow();
        }

        private String format(double value) {
            return String.format(Locale.ROOT, knob.step < 1 ? "%.1f" : "%.0f", value);
        }

        void setVisible(boolean visible) {
            for (JComponent part : List.of(name, slider, box, unit, auto)) part.setVisible(visible);
        }

        void update(SimulatedCluster.KnobView view, boolean enabled) {
            for (JComponent part : List.of(slider, box, auto)) part.setEnabled(enabled);
            current = view.value();
            if (slider.getValueIsAdjusting()) return;
            updating = true;
            // A typed number can be past the end, so the slider stretches to reach it.
            slider.setMaximum((int) Math.round(Math.max(view.max(), view.value()) / knob.step));
            slider.setValue((int) Math.round(view.value() / knob.step));
            updating = false;
            auto.setSelected(view.auto());
            if (!box.isFocusOwner()) box.setText(enabled ? format(view.value()) : "--");
        }
    }

    /** Clicking anywhere on the track jumps there, instead of moving one step. */
    private static final class JumpingSliderUI extends MetalSliderUI {
        @Override
        protected void scrollDueToClickInTrack(int direction) {
            Point mouse = slider.getMousePosition();
            if (mouse != null) slider.setValue(valueForXPosition(mouse.x));
        }
    }

    /** An on/off switch labeled Auto. */
    private static final class Switch extends JToggleButton {
        Switch() {
            super("Auto", true);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setPreferredSize(new Dimension(76, 24));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int y = getHeight() / 2 - 8;
            boolean on = isSelected();
            g.setColor(!isEnabled() ? Color.LIGHT_GRAY : on ? new Color(0x2E7D4F) : new Color(0x808080));
            g.fillRoundRect(2, y, 30, 16, 16, 16);
            g.setColor(Color.WHITE);
            g.fillOval(on ? 18 : 4, y + 2, 12, 12);
            g.setColor(isEnabled() ? Color.BLACK : Color.GRAY);
            g.drawString("Auto", 38, (getHeight() + g.getFontMetrics().getAscent() - g.getFontMetrics().getDescent()) / 2);
            if (isFocusOwner()) {
                g.setColor(new Color(0x4A90D9));
                g.drawRoundRect(0, y - 2, 34, 20, 20, 20);
            }
            g.dispose();
        }
    }
}
