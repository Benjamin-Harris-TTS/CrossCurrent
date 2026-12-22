package dev.crosscurrent.gui;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.plaf.ComponentUI;
import javax.swing.plaf.basic.BasicScrollBarUI;

/** A thin rounded scroll bar with no arrow buttons. Swing creates it by name from Theme. */
public final class SlimScrollBarUI extends BasicScrollBarUI {
    public static ComponentUI createUI(JComponent component) {
        return new SlimScrollBarUI();
    }

    @Override
    protected Dimension getMinimumThumbSize() {
        return new Dimension(12, 32);
    }

    @Override
    protected JButton createDecreaseButton(int orientation) {
        return noButton();
    }

    @Override
    protected JButton createIncreaseButton(int orientation) {
        return noButton();
    }

    private static JButton noButton() {
        JButton button = new JButton();
        button.setPreferredSize(new Dimension(0, 0));
        return button;
    }

    @Override
    protected void paintTrack(Graphics g, JComponent c, Rectangle r) {
        g.setColor(Theme.colors().row());
        g.fillRect(r.x, r.y, r.width, r.height);
    }

    @Override
    protected void paintThumb(Graphics graphics, JComponent c, Rectangle r) {
        Graphics2D g = TitledPanel.smooth(graphics);
        g.setColor(isDragging || isThumbRollover() ? Theme.colors().muted() : Theme.colors().border());
        g.fillRoundRect(r.x + 3, r.y + 2, r.width - 6, r.height - 4, 6, 6);
        g.dispose();
    }
}
