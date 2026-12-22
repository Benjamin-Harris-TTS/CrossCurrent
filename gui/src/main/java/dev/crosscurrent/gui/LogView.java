package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.ListCellRenderer;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;

/** The log. It follows new lines, unless you've scrolled up to read something. */
final class LogView extends JPanel {
    private static final int MAX_LINES = 1000;

    private final DefaultListModel<ClusterSnapshot.LogLine> lines = new DefaultListModel<>();
    private final JScrollPane scroll;
    private long lastId = -1;
    private boolean following = true;

    LogView() {
        super(new BorderLayout());
        JList<ClusterSnapshot.LogLine> list = new JList<>(lines);
        list.setCellRenderer(new LineRenderer());
        list.setFixedCellHeight(24);
        scroll = new JScrollPane(list, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        add(scroll);
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                if (following) scrollToEnd();
            }
        });
    }

    private void scrollToEnd() {
        SwingUtilities.invokeLater(() -> {
            JScrollBar bar = scroll.getVerticalScrollBar();
            bar.setValue(bar.getMaximum());
        });
    }

    void update(List<ClusterSnapshot.LogLine> log) {
        if (log.isEmpty() || log.get(log.size() - 1).id() <= lastId) return;
        JScrollBar bar = scroll.getVerticalScrollBar();
        following = bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 30;
        for (ClusterSnapshot.LogLine line : log) {
            if (line.id() > lastId) lines.addElement(line);
        }
        lastId = log.get(log.size() - 1).id();
        if (following) {
            // Only trim while following, so lines don't jump while someone is reading.
            if (lines.size() > MAX_LINES) lines.removeRange(0, lines.size() - MAX_LINES - 1);
            scrollToEnd();
        }
    }

    private static final class LineRenderer implements ListCellRenderer<ClusterSnapshot.LogLine> {
        private final JLabel label = new JLabel();

        LineRenderer() {
            label.setOpaque(true);
            label.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends ClusterSnapshot.LogLine> list,
                ClusterSnapshot.LogLine line, int index, boolean selected, boolean focused) {
            Theme.Palette c = Theme.colors();
            label.putClientProperty("html.disable", true);
            label.setText(line.text());
            label.setFont(Theme.mono(12));
            // Colored by line id, not position, so stripes stay with their line.
            label.setBackground(selected ? c.header() : line.id() % 2 == 0 ? c.row() : c.zebra());
            label.setForeground(line.warning() ? c.warn() : c.text());
            return label;
        }
    }
}
