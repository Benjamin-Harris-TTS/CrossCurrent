package dev.crosscurrent.gui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingConstants;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellRenderer;

/** A read-only table with zebra rows. Each cell is one of the small Cell types below. */
final class StripedTable extends JPanel {
    sealed interface Cell permits Text, Graph, Counts, Bar {}

    record Text(String value, Color color, boolean bold) implements Cell {
        static Text of(String value) {
            return new Text(value, null, false);
        }
    }

    record Graph(String value, double[] history, Color color) implements Cell {}

    /** Colored dots with a number beside each, for lease status. */
    record Counts(int healthy, int changing, int expired) implements Cell {}

    record Bar(double fraction, Color color) implements Cell {}

    record Column(String name, int width, boolean rightAligned) {}

    private final Model model;

    StripedTable(int rowHeight, Column... columns) {
        super(new BorderLayout());
        setOpaque(false);
        model = new Model(columns);
        JTable table = new JTable(model);
        table.setRowHeight(rowHeight);
        table.setShowGrid(false);
        table.setIntercellSpacing(new Dimension(0, 0));
        table.setFocusable(false);
        table.setRowSelectionAllowed(false);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setDefaultRenderer(new HeaderRenderer(columns));
        CellView view = new CellView(columns);
        for (int i = 0; i < columns.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(columns[i].width());
            table.getColumnModel().getColumn(i).setCellRenderer(view);
        }
        JScrollPane scroll = new JScrollPane(table, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
                ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        add(scroll);
    }

    void setRows(List<List<Cell>> rows) {
        boolean sameSize = rows.size() == model.rows.size();
        model.rows = rows;
        if (sameSize) model.fireTableRowsUpdated(0, Math.max(0, rows.size() - 1));
        else model.fireTableDataChanged();
    }

    private static final class Model extends AbstractTableModel {
        private final Column[] columns;
        private List<List<Cell>> rows = List.of();

        Model(Column[] columns) {
            this.columns = columns;
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return columns.length;
        }

        @Override
        public String getColumnName(int column) {
            return columns[column].name();
        }

        @Override
        public Object getValueAt(int row, int column) {
            return rows.get(row).get(column);
        }
    }

    private static final class HeaderRenderer implements TableCellRenderer {
        private final Column[] columns;
        private final JLabel label = new JLabel();

        HeaderRenderer(Column[] columns) {
            this.columns = columns;
            label.setOpaque(true);
            label.setBorder(BorderFactory.createEmptyBorder(5, 8, 5, 8));
        }

        @Override
        public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int row, int column) {
            label.setText(String.valueOf(v));
            label.setFont(t.getFont().deriveFont(Font.BOLD));
            label.setBackground(Theme.colors().header());
            label.setForeground(Theme.colors().text());
            label.setHorizontalAlignment(columns[column].rightAligned() ? SwingConstants.RIGHT : SwingConstants.LEFT);
            return label;
        }
    }

    private static final class CellView extends JComponent implements TableCellRenderer {
        private final Column[] columns;
        private Cell cell;
        private int row;
        private boolean right;

        CellView(Column[] columns) {
            this.columns = columns;
        }

        @Override
        public Component getTableCellRendererComponent(JTable t, Object v, boolean s, boolean f, int row, int column) {
            this.cell = (Cell) v;
            this.row = row;
            this.right = columns[column].rightAligned();
            setFont(t.getFont());
            return this;
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = TitledPanel.smooth(graphics);
            Theme.Palette c = Theme.colors();
            g.setColor(row % 2 == 0 ? c.row() : c.zebra());
            g.fillRect(0, 0, getWidth(), getHeight());
            switch (cell) {
                case Text text -> {
                    g.setFont(text.bold() ? getFont().deriveFont(Font.BOLD) : getFont());
                    g.setColor(text.color() == null ? c.text() : text.color());
                    FontMetrics fm = g.getFontMetrics();
                    int x = right ? getWidth() - 8 - fm.stringWidth(text.value()) : 8;
                    g.drawString(text.value(), x, middle(fm));
                }
                case Graph graph -> paintGraph(g, graph);
                case Counts counts -> paintCounts(g, counts);
                case Bar bar -> {
                    int y = getHeight() / 2 - 5;
                    int width = getWidth() - 16;
                    g.setColor(c.track());
                    g.fillRoundRect(8, y, width, 10, 4, 4);
                    g.setColor(bar.color());
                    g.fillRoundRect(8, y, Math.max(4, (int) (width * Math.min(1, bar.fraction()))), 10, 4, 4);
                }
            }
            g.dispose();
        }

        private int middle(FontMetrics fm) {
            return (getHeight() + fm.getAscent() - fm.getDescent()) / 2;
        }

        private void paintGraph(Graphics2D g, Graph graph) {
            g.setFont(getFont().deriveFont(getFont().getSize2D() - 1));
            g.setColor(Theme.colors().text());
            FontMetrics fm = g.getFontMetrics();
            g.drawString(graph.value(), 8, 4 + fm.getAscent());
            double top = 7 + fm.getHeight();
            double height = getHeight() - top - 5;
            double width = getWidth() - 20;
            double[] h = graph.history();
            Path2D line = new Path2D.Double();
            for (int i = 0; i < h.length; i++) {
                double x = 8 + width * i / (h.length - 1);
                double y = top + height * (1 - h[i]);
                if (i == 0) line.moveTo(x, y); else line.lineTo(x, y);
            }
            g.setColor(graph.color());
            g.setStroke(new java.awt.BasicStroke(1.4f));
            g.draw(line);
        }

        private void paintCounts(Graphics2D g, Counts counts) {
            Theme.Palette c = Theme.colors();
            int[] numbers = {counts.healthy(), counts.changing(), counts.expired()};
            Color[] colors = {c.good(), c.warn(), c.bad()};
            g.setFont(getFont().deriveFont(Font.BOLD));
            FontMetrics fm = g.getFontMetrics();
            int x = 8;
            for (int i = 0; i < numbers.length; i++) {
                if (numbers[i] == 0) continue;
                g.setColor(colors[i]);
                g.fillOval(x, getHeight() / 2 - 4, 8, 8);
                g.drawString(String.valueOf(numbers[i]), x + 12, middle(fm));
                x += Math.max(44, fm.stringWidth(String.valueOf(numbers[i])) + 24);
            }
            if (x == 8) {
                g.setColor(c.muted());
                g.drawString("0", x, middle(fm));
            }
        }
    }
}
