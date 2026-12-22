package dev.crosscurrent.gui;

import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import javax.swing.JButton;

/** A solid button in the warning color, which stays readable during flashes. */
final class FlatButton extends JButton {
    FlatButton(String text) {
        super(text);
        setBorderPainted(false);
        setContentAreaFilled(false);
        setFocusPainted(false);
        setOpaque(false);
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(getFontMetrics(getFont()).stringWidth(getText()) + 28, 30);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = TitledPanel.smooth(graphics);
        Theme.Palette c = Theme.colors();
        g.setColor(getModel().isPressed() ? c.text() : c.bad());
        g.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
        g.setColor(getModel().isPressed() ? c.background() : c.row());
        g.setFont(getFont());
        FontMetrics fm = g.getFontMetrics();
        g.drawString(getText(), (getWidth() - fm.stringWidth(getText())) / 2, (getHeight() + fm.getAscent() - fm.getDescent()) / 2);
        if (isFocusOwner()) {
            g.setColor(c.text());
            g.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 8, 8);
        }
        g.dispose();
    }
}
