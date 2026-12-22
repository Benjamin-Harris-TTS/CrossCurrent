package dev.crosscurrent.gui;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.BorderFactory;
import javax.swing.JPanel;

/** A box with its name set into the top border. */
final class TitledPanel extends JPanel {
    private String title;

    TitledPanel(String title) {
        super(new BorderLayout());
        this.title = title;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(20, 8, 8, 8));
        getAccessibleContext().setAccessibleName(title);
    }

    void setTitle(String title) {
        if (this.title.equals(title)) return;
        this.title = title;
        getAccessibleContext().setAccessibleName(title);
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = smooth(graphics);
        g.setFont(getFont().deriveFont(Font.BOLD));
        FontMetrics fm = g.getFontMetrics();
        int top = 9;
        g.setColor(Theme.colors().border());
        g.setStroke(new BasicStroke(1));
        g.drawRoundRect(0, top, getWidth() - 1, getHeight() - top - 1, 8, 8);
        g.setColor(Theme.colors().background());
        g.fillRect(10, top, fm.stringWidth(title) + 10, 1);
        g.setColor(Theme.colors().text());
        g.drawString(title, 15, top + (fm.getAscent() - fm.getDescent()) / 2 + 1);
        g.dispose();
    }

    static Graphics2D smooth(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }
}
