package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import dev.crosscurrent.link.ClusterSource;
import dev.crosscurrent.link.Version;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Image;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/** The main window. Lays out the panels and refreshes them from the ClusterSource. */
final class MainWindow extends JFrame {
    private static final int REFRESH_MILLIS = 250;

    private final ClusterSource source;
    private final StripedTable machines = new StripedTable(40,
            column("Machine", 120), column("Role", 140), column("CPU", 95), column("RAM", 95),
            column("Disk", 95), column("Network", 95));
    private final StripedTable workers = new StripedTable(28,
            column("Worker", 125), column("TPS", 55), column("MSPT", 65), column("Players", 78),
            column("Heap", 95), column("Leases", 76), column("Lease status", 130));
    private final StripedTable players = new StripedTable(26,
            column("Player", 130), column("Worker", 85), right("Ping", 70));
    private final StripedTable watchdog = new StripedTable(28,
            column("Machine", 95), column("Since last reply", 112), right("", 106));
    private final StripedTable triggers = new StripedTable(28,
            column("Time", 75), column("Machine", 105), column("Reason", 125));
    private final LogView log = new LogView();
    private final TitledPanel playersPanel = new TitledPanel("Players");
    private final TitledPanel watchdogPanel = new TitledPanel("Watchdog");
    private final JLabel connection = new JLabel();
    private final FlatButton mute = new FlatButton("Mute alarm");
    private final Toggle flashSwitch = new Toggle("Flashes", true, Theme.flashesOn());
    private final Toggle sound = new Toggle("Sound", true, true);
    private final Sounds sounds = new Sounds(worked ->
            sound.setText(worked ? "Sound" : "Sound (no speakers found)"));
    private final CommandBox commands;
    private final Alarm alarm;
    private final Status status;

    MainWindow(ClusterSource source) {
        super("CrossCurrent Master v" + Version.NUMBER);
        this.source = source;
        this.commands = new CommandBox(source);
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setIconImages(icons());

        JPanel content = new JPanel(new BorderLayout());
        content.add(topBar(), BorderLayout.NORTH);
        JComponent panels = panels();
        panels.setBorder(BorderFactory.createEmptyBorder(0, 12, 12, 12));
        content.add(panels, BorderLayout.CENTER);
        setContentPane(content);
        Flashes flashes = new Flashes(color -> {
            Theme.flash(color, getContentPane());
            commands.applyTheme();
            refresh();
            // Draw it now instead of whenever there's time, so every flash is seen.
            JComponent all = getRootPane();
            all.paintImmediately(0, 0, all.getWidth(), all.getHeight());
            Toolkit.getDefaultToolkit().sync();
        });
        flashes.setOn(flashSwitch.isSelected());
        flashSwitch.addActionListener(e -> {
            flashes.setOn(flashSwitch.isSelected());
            Theme.setFlashesOn(flashSwitch.isSelected());
            commands.focusInput();
        });
        alarm = new Alarm(() -> sounds.open(Alarm.BUFFER_PIECES * Alarm.PIECE_BYTES),
                color -> SwingUtilities.invokeLater(() -> flashes.flash(color)));
        status = new Status(() -> {
            sounds.play(Tones.GREEN_CHIME);
            flashes.flash(ClusterSnapshot.CueColor.GREEN);
        });
        source.onUpdate(s -> SwingUtilities.invokeLater(() -> {
            react();
            if (s == null) return;
            for (ClusterSnapshot.Cue cue : s.newCues()) {
                sounds.play(switch (cue.color()) {
                    case RED -> Tones.RED_ALARM;
                    case YELLOW -> Tones.YELLOW_BEEPS;
                    case GREEN -> Tones.GREEN_CHIME;
                });
                flashes.flash(cue.color());
            }
        }));
        commands.attachPopup(getLayeredPane());

        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        setSize(Math.min(1120, screen.width - 40), Math.min(900, screen.height - 80));
        setMinimumSize(new Dimension(1000, 700));
        setLocation(20, 20);
        refresh();
        new Timer(REFRESH_MILLIS, e -> {
            refresh();
            react();
        }).start();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent e) {
                commands.focusInput();
                status.start(seconds());
            }
        });
    }

    private static double seconds() {
        return System.nanoTime() / 1e9;
    }

    /** Sounds for the newest data. Called when it arrives, and regularly in case nothing arrives. */
    private void react() {
        double level = status.update(source.snapshot(), seconds());
        alarm.setAudible(sounds.isOn() && !status.isMuted());
        alarm.set(level);
        mute.setText(status.allMuted() ? "Unmute alarm" : "Mute alarm");
        mute.setVisible(sounds.isOn() && status.hasTrouble());
    }

    private static StripedTable.Column column(String name, int width) {
        return new StripedTable.Column(name, width, false);
    }

    private static StripedTable.Column right(String name, int width) {
        return new StripedTable.Column(name, width, true);
    }

    private static List<Image> icons() {
        List<Image> images = new ArrayList<>();
        for (String name : List.of("/icon-32.png", "/icon-256.png")) {
            URL url = MainWindow.class.getResource(name);
            if (url != null) images.add(Toolkit.getDefaultToolkit().getImage(url));
        }
        return images;
    }

    private JComponent topBar() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        Toggle dark = new Toggle("Dark mode", true, Theme.isDark());
        dark.addActionListener(e -> {
            Theme.setDark(dark.isSelected());
            SwingUtilities.updateComponentTreeUI(this);
            commands.applyTheme();
            refresh();
            commands.focusInput();
        });
        connection.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 0));
        mute.setVisible(false);
        mute.addActionListener(e -> {
            status.setMuted(!status.allMuted());
            react();
            commands.focusInput();
        });
        JPanel left = new JPanel(new BorderLayout(16, 0));
        left.add(connection, BorderLayout.WEST);
        left.add(mute, BorderLayout.CENTER);
        bar.add(left, BorderLayout.WEST);
        sound.setSelected(sounds.isOn());
        sound.addActionListener(e -> {
            sounds.setOn(sound.isSelected());
            react();
            commands.focusInput();
        });
        JPanel switches = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        switches.add(flashSwitch);
        switches.add(sound);
        switches.add(dark);
        bar.add(switches, BorderLayout.EAST);
        return bar;
    }

    private JComponent panels() {
        JPanel left = new JPanel(new GridBagLayout());
        // Header plus five 40px machines, and header plus four 28px workers and the legend.
        addRow(left, 0, sized(titled("Machines", machines), 255), 0);
        TitledPanel workersPanel = titled("Workers", workers);
        workersPanel.add(new Legend(), BorderLayout.SOUTH);
        addRow(left, 1, sized(workersPanel, 191), 0);
        addRow(left, 2, titled("Log", log), 1);
        addRow(left, 3, commands, 0);

        playersPanel.add(players);
        JPanel watch = new JPanel(new BorderLayout(0, 8));
        watch.setOpaque(false);
        watch.add(sized(watchdog, 139), BorderLayout.NORTH);
        JPanel past = new JPanel(new BorderLayout(0, 4));
        past.setOpaque(false);
        JLabel heading = new JLabel("Trigger history");
        heading.setFont(heading.getFont().deriveFont(Font.BOLD));
        past.add(heading, BorderLayout.NORTH);
        past.add(triggers);
        watch.add(past);
        watchdogPanel.add(watch);
        JPanel right = new JPanel(new GridBagLayout());
        addRow(right, 0, playersPanel, 1);
        addRow(right, 1, watchdogPanel, 0.8);

        JPanel all = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.fill = GridBagConstraints.BOTH;
        c.weighty = 1;
        c.weightx = 1;
        all.add(sizedWidth(left, 660), c);
        c.gridx = 1;
        c.weightx = 0.35;
        c.insets = new Insets(0, 12, 0, 0);
        all.add(sizedWidth(right, 330), c);
        return all;
    }

    private static TitledPanel titled(String title, Component inside) {
        TitledPanel panel = new TitledPanel(title);
        panel.add(inside);
        return panel;
    }

    private static JComponent sized(JComponent component, int height) {
        component.setPreferredSize(new Dimension(100, height));
        component.setMinimumSize(new Dimension(100, height));
        return component;
    }

    private static JComponent sizedWidth(JComponent component, int width) {
        component.setPreferredSize(new Dimension(width, 100));
        component.setMinimumSize(new Dimension(Math.min(width, 280), 100));
        return component;
    }

    private static void addRow(JPanel panel, int row, Component component, double weight) {
        GridBagConstraints c = new GridBagConstraints();
        c.gridy = row;
        c.weightx = 1;
        c.weighty = weight;
        c.fill = GridBagConstraints.BOTH;
        c.insets = new Insets(row == 0 ? 0 : 8, 0, 0, 0);
        panel.add(component, c);
    }

    private void refresh() {
        ClusterSnapshot s = source.snapshot();
        Theme.Palette c = Theme.colors();
        log.update(source.log());
        showStatus(s);
        if (s == null) {
            for (StripedTable table : List.of(machines, workers, players, watchdog, triggers)) table.setRows(List.of());
            playersPanel.setTitle("Players");
            watchdogPanel.setTitle("Watchdog");
            return;
        }
        machines.setRows(s.machines().stream().map(m -> machineRow(m, c)).toList());
        workers.setRows(s.workers().stream().map(w -> workerRow(w, c)).toList());
        playersPanel.setTitle("Players (" + s.players().size() + "), average ping " + s.averagePing() + " ms");
        players.setRows(s.players().stream().map(p -> row(
                StripedTable.Text.of(p.name()),
                new StripedTable.Text(p.worker(), c.muted(), false),
                new StripedTable.Text(p.ping() + " ms", pingColor(p.ping(), c), true))).toList());
        watchdogPanel.setTitle("Watchdog (timeout " + Math.round(s.watchdogTimeout()) + "s)");
        watchdog.setRows(s.machines().stream().filter(ClusterSnapshot.Machine::watched)
                .map(m -> watchdogRow(m, s.watchdogTimeout(), c)).toList());
        if (s.triggers().isEmpty()) {
            triggers.setRows(List.of(row(new StripedTable.Text("None yet", c.muted(), false),
                    StripedTable.Text.of(""), StripedTable.Text.of(""))));
        } else {
            triggers.setRows(s.triggers().stream().map(t -> row(
                    new StripedTable.Text(t.time(), c.muted(), false),
                    new StripedTable.Text(t.machine(), null, true),
                    StripedTable.Text.of(t.reason()))).toList());
        }
    }

    private void showStatus(ClusterSnapshot s) {
        Theme.Palette c = Theme.colors();
        connection.setText(s == null ? "Not connected. Waiting for data..." : "Connected: " + s.label());
        connection.setForeground(s == null ? c.warn() : c.good());
    }

    private static List<StripedTable.Cell> row(StripedTable.Cell... cells) {
        return List.of(cells);
    }

    private static List<StripedTable.Cell> machineRow(ClusterSnapshot.Machine m, Theme.Palette c) {
        StripedTable.Text name = new StripedTable.Text(m.name(), null, !m.watched());
        StripedTable.Text role = new StripedTable.Text(m.role(), c.muted(), false);
        if (!m.online()) {
            StripedTable.Text none = new StripedTable.Text("--", c.muted(), false);
            if (m.drained()) return row(name, role, new StripedTable.Text(m.off() ? "Off" : "No reply", c.muted(), false), none, none, none);
            return row(name, role, new StripedTable.Text("No reply", c.bad(), true),
                    new StripedTable.Text("for " + Math.round(m.secondsSinceReply()) + "s", c.bad(), true), none, none);
        }
        return row(name, role,
                new StripedTable.Graph(Math.round(m.cpu() * 100) + "%", m.cpuHistory(), c.cpu()),
                new StripedTable.Graph(format("%.1f / %.0f GB", m.ramUsedGb(), m.ramTotalGb()), m.ramHistory(), c.ram()),
                new StripedTable.Graph(m.diskFreeGb() + " GB free", m.diskHistory(), c.disk()),
                new StripedTable.Graph(format("%.0f Mb/s", m.networkMbps()), m.networkHistory(), c.network()));
    }

    private static List<StripedTable.Cell> workerRow(ClusterSnapshot.Worker w, Theme.Palette c) {
        StripedTable.Text name = StripedTable.Text.of(w.name() + (!w.draining() ? ""
                : w.leases() + w.expired() > 0 ? " (draining)" : w.online() ? " (drained)" : " (off)"));
        StripedTable.Counts leases = new StripedTable.Counts(w.healthy(), w.changing(), w.expired());
        StripedTable.Text players = StripedTable.Text.of(String.valueOf(w.players()));
        StripedTable.Text count = StripedTable.Text.of(String.valueOf(w.leases()));
        if (!w.online()) {
            StripedTable.Text none = new StripedTable.Text("--", c.muted(), false);
            return row(name, none, none, players, none, count, leases);
        }
        // A tick has 50 ms; past that the worker can't hold 20 TPS.
        Color speed = w.mspt() > 50 ? c.bad() : w.mspt() > 40 ? c.warn() : null;
        return row(name,
                new StripedTable.Text(format("%.1f", w.tps()), speed, speed != null),
                new StripedTable.Text(format("%.1f", w.mspt()), speed, speed != null),
                players, StripedTable.Text.of(format("%.1f / %.0f GB", w.heapUsedGb(), w.heapTotalGb())), count, leases);
    }

    private static List<StripedTable.Cell> watchdogRow(ClusterSnapshot.Machine m, double timeout, Theme.Palette c) {
        if (m.drained()) {
            return row(new StripedTable.Text(m.name(), c.muted(), false), new StripedTable.Bar(0, c.muted()),
                    new StripedTable.Text(m.off() ? "Off" : "Drained", c.muted(), false));
        }
        double fraction = m.secondsSinceReply() / timeout;
        Color color = fraction >= 1 ? c.bad() : fraction >= Alarm.LATE ? c.warn() : c.good();
        String text = fraction >= 1 ? "Triggered, " + (m.secondsSinceReply() < 120 ? format("%.0fs", m.secondsSinceReply())
                : (int) (m.secondsSinceReply() / 60) + "m") : format("%.1fs", m.secondsSinceReply());
        return row(StripedTable.Text.of(m.name()), new StripedTable.Bar(fraction, color),
                new StripedTable.Text(text, color, true));
    }

    private static Color pingColor(int ping, Theme.Palette c) {
        return ping < 80 ? c.good() : ping < 150 ? c.warn() : c.bad();
    }

    private static String format(String pattern, Object... values) {
        return String.format(Locale.ROOT, pattern, values);
    }

    /** Explains the lease status dots. */
    private static final class Legend extends JComponent {
        @Override
        public Dimension getPreferredSize() {
            return new Dimension(100, 24);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = TitledPanel.smooth(graphics);
            Theme.Palette c = Theme.colors();
            g.setFont(new JLabel().getFont().deriveFont(Font.PLAIN, 12f));
            int x = 8;
            String[] names = {"Healthy", "Renewing or moving", "Expired, waiting for a new worker"};
            Color[] colors = {c.good(), c.warn(), c.bad()};
            for (int i = 0; i < names.length; i++) {
                g.setColor(colors[i]);
                g.fillOval(x, 9, 8, 8);
                g.setColor(c.muted());
                g.drawString(names[i], x + 13, 17);
                x += 33 + g.getFontMetrics().stringWidth(names[i]);
            }
            g.dispose();
        }
    }
}
