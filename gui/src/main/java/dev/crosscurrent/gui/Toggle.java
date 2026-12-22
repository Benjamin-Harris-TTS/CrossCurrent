package dev.crosscurrent.gui;

import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import javax.swing.JToggleButton;

/** A flat button that stays pressed (for choices), or an on/off slider with a label. */
final class Toggle extends JToggleButton {
    private final boolean slider;

    Toggle(String text, boolean slider, boolean selected) {
        super(text, selected);
        this.slider = slider;
        setBorderPainted(false);
        setContentAreaFilled(false);
        setFocusPainted(false);
        setOpaque(false);
        setRolloverEnabled(true);
    }

    @Override
    public Dimension getPreferredSize() {
        int width = getFontMetrics(getFont()).stringWidth(getText());
        return new Dimension(width + (slider ? 58 : 26), 30);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = TitledPanel.smooth(graphics);
        Theme.Palette c = Theme.colors(this);
        g.setFont(getFont());
        FontMetrics fm = g.getFontMetrics();
        int baseline = (getHeight() + fm.getAscent() - fm.getDescent()) / 2;
        int width = getWidth() - 1;
        int height = getHeight() - 1;
        if (slider) {
            g.setColor(c.text());
            g.drawString(getText(), 8, baseline);
            int x = getWidth() - 42;
            int y = getHeight() / 2 - 9;
            g.setColor(isSelected() ? c.cpu() : c.muted());
            g.fillRoundRect(x, y, 34, 18, 18, 18);
            g.setColor(java.awt.Color.WHITE);
            g.fillOval(isSelected() ? x + 18 : x + 2, y + 2, 14, 14);
        } else {
            boolean on = isSelected();
            g.setColor(on ? c.text() : getModel().isRollover() ? c.header() : c.row());
            g.fillRoundRect(0, 0, width, height, 8, 8);
            g.setColor(on ? c.text() : c.border());
            g.drawRoundRect(0, 0, width, height, 8, 8);
            g.setColor(on ? c.background() : c.text());
            g.drawString(getText(), (getWidth() - fm.stringWidth(getText())) / 2, baseline);
        }
        if (isFocusOwner()) {
            g.setColor(c.cpu());
            g.drawRoundRect(1, 1, width - 2, height - 2, 8, 8);
        }
        g.dispose();
    }
}
