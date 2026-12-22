package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot;
import dev.crosscurrent.link.ClusterSource;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JTextPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.CaretEvent;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;

/**
 * The command line: colors each part as you type and shows suggestions above the cursor, like the
 * in-game chat box. Tab fills in the highlighted one, Up and Down pick another or go through past
 * commands. Short words are filled in by themselves after a space or Enter, so "/machine shutdown a"
 * becomes "/machine shutdown vm-worker-a".
 */
final class CommandBox extends JPanel {
    private static final int VISIBLE = 8;

    private final ClusterSource source;
    private final JTextPane input = new JTextPane();
    private final Popup popup = new Popup();
    private final List<String> history = new ArrayList<>();
    private int historyIndex;
    private List<String> suggestions = List.of();
    private int selected;
    /** Whether Up or Down was used to pick from the list. */
    private boolean picked;
    private boolean changing;

    CommandBox(ClusterSource source) {
        super(new BorderLayout());
        this.source = source;
        input.setFocusTraversalKeysEnabled(false);
        input.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        input.getAccessibleContext().setAccessibleName("Command");
        ((javax.swing.text.AbstractDocument) input.getDocument()).setDocumentFilter(new OneLine());
        input.addCaretListener(this::caretMoved);
        input.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                hidePopup();
            }

            @Override
            public void focusGained(FocusEvent e) {
                repaint();
            }
        });
        bind("ENTER", this::submit);
        bind("TAB", this::accept);
        bind("ESCAPE", this::hidePopup);
        bind("UP", () -> move(-1));
        bind("DOWN", () -> move(1));
        add(input);
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                hidePopup();
            }
        });
        applyTheme();
    }

    /** Puts the suggestion list above everything else. Call once, before the window is shown. */
    void attachPopup(JLayeredPane layers) {
        layers.add(popup, JLayeredPane.POPUP_LAYER);
    }

    void applyTheme() {
        Theme.Palette c = Theme.colors();
        setBorder(BorderFactory.createLineBorder(c.border(), 1, true));
        setBackground(c.row());
        input.setBackground(c.row());
        input.setForeground(c.text());
        input.setCaretColor(c.text());
        input.setFont(Theme.mono(13));
        highlight();
    }

    void focusInput() {
        input.requestFocusInWindow();
    }

    void type(String text) {
        input.setText(text);
        input.setCaretPosition(text.length());
        refresh();
    }

    private List<String> suggest(String typed) {
        ClusterSnapshot now = source.snapshot();
        return now == null ? List.of() : now.commands().suggest(typed);
    }

    private String expand(String typed) {
        ClusterSnapshot now = source.snapshot();
        return now == null ? typed : now.commands().expand(typed);
    }

    private void bind(String key, Runnable action) {
        input.getInputMap().put(KeyStroke.getKeyStroke(key), "cc-" + key);
        input.getActionMap().put("cc-" + key, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }

    private void caretMoved(CaretEvent e) {
        if (!changing) SwingUtilities.invokeLater(this::refresh);
    }

    private void refresh() {
        String typed = input.getText();
        boolean atEnd = input.getCaretPosition() == typed.length();
        if (atEnd && typed.endsWith(" ") && !expand(typed).equals(typed)) {
            type(expand(typed));
            return;
        }
        highlight();
        List<String> next = atEnd ? suggest(typed) : List.of();
        String word = typed.substring(typed.lastIndexOf(' ') + 1);
        if (next.size() == 1 && next.get(0).equals(word)) next = List.of();
        if (!next.equals(suggestions)) {
            selected = 0;
            picked = false;
        }
        suggestions = next;
        placePopup(typed.length() - word.length());
    }

    /** White or black for the command, then alternating colors for each argument. */
    private void highlight() {
        StyledDocument doc = input.getStyledDocument();
        Theme.Palette c = Theme.colors();
        String text = input.getText();
        Color[] colors = {c.text(), c.command(), c.argument()};
        changing = true;
        int word = 0;
        int start = 0;
        while (start < text.length()) {
            int end = text.indexOf(' ', start);
            end = end < 0 ? text.length() : end + 1;
            SimpleAttributeSet style = new SimpleAttributeSet();
            StyleConstants.setForeground(style, colors[word == 0 ? 0 : 1 + (word - 1) % 2]);
            doc.setCharacterAttributes(start, end - start, style, false);
            word++;
            start = end;
        }
        changing = false;
    }

    private void placePopup(int wordStart) {
        if (suggestions.isEmpty() || !input.isShowing()) {
            hidePopup();
            return;
        }
        try {
            Point at = SwingUtilities.convertPoint(input,
                    (int) input.modelToView2D(wordStart).getX() - Popup.PAD, 0, popup.getParent());
            Dimension size = popup.getPreferredSize();
            int x = Math.max(4, Math.min(at.x, popup.getParent().getWidth() - size.width - 4));
            popup.setBounds(x, at.y - size.height - 6, size.width, size.height);
            popup.setVisible(true);
            popup.repaint();
        } catch (BadLocationException e) {
            hidePopup();
        }
    }

    private void hidePopup() {
        popup.setVisible(false);
    }

    private void accept() {
        if (!popup.isVisible() || suggestions.isEmpty()) {
            refresh();
            return;
        }
        String typed = input.getText();
        String start = typed.substring(0, typed.lastIndexOf(' ') + 1);
        String completed = start + suggestions.get(selected);
        boolean more = !suggest(completed + " ").isEmpty();
        type(more ? completed + " " : completed);
    }

    private void submit() {
        String typed = input.getText();
        ClusterSnapshot now = source.snapshot();
        // Keep what was typed if there is nothing to send it to.
        if (typed.isBlank() || now == null) return;
        if (popup.isVisible() && picked) {
            accept(); // picked from the list, so fill it in first
            return;
        }
        String command = expand(typed.trim());
        if (!now.commands().isComplete(command) && popup.isVisible()) {
            // Not finished yet. Fill in the word that was started, and otherwise leave the list open.
            if (!typed.endsWith(" ")) accept();
            return;
        }
        history.remove(command);
        history.add(command);
        historyIndex = history.size();
        source.execute(command);
        type("");
    }

    private void move(int by) {
        if (popup.isVisible()) {
            selected = Math.floorMod(selected + by, suggestions.size());
            picked = true;
            popup.repaint();
            return;
        }
        int next = historyIndex + by;
        if (next < 0 || next > history.size()) return;
        historyIndex = next;
        changing = true; // keep the popup closed so Up and Down keep going through history
        String text = next == history.size() ? "" : history.get(next);
        input.setText(text);
        input.setCaretPosition(text.length());
        changing = false;
        highlight();
        SwingUtilities.invokeLater(this::hidePopup);
    }

    /** The see-through suggestion list. */
    private final class Popup extends JComponent {
        static final int PAD = 8;
        static final int LINE = 22;

        Popup() {
            setVisible(false);
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    int index = first() + (e.getY() - 5) / LINE;
                    if (index < 0 || index >= suggestions.size()) return;
                    selected = index;
                    accept();
                }
            });
        }

        private int first() {
            return Math.max(0, Math.min(selected - VISIBLE + 1, suggestions.size() - VISIBLE));
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(Theme.mono(13));
            int width = suggestions.stream().mapToInt(fm::stringWidth).max().orElse(0);
            return new Dimension(Math.max(120, width + PAD * 2 + 8),
                    Math.min(VISIBLE, suggestions.size()) * LINE + 10);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = TitledPanel.smooth(graphics);
            g.setColor(new Color(0x1C, 0x1C, 0x1C, 235));
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
            g.setColor(new Color(0x6A6D72));
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
            g.setFont(Theme.mono(13));
            FontMetrics fm = g.getFontMetrics();
            int first = first();
            for (int i = 0; i < Math.min(VISIBLE, suggestions.size()); i++) {
                g.setColor(first + i == selected ? new Color(0xFFFF55) : new Color(0xE6E6E6));
                g.drawString(suggestions.get(first + i), PAD, 5 + i * LINE + (LINE + fm.getAscent() - fm.getDescent()) / 2);
            }
            g.dispose();
        }
    }

    /** Pasted line breaks become spaces, so nothing runs until Enter is pressed. */
    private static final class OneLine extends DocumentFilter {
        @Override
        public void insertString(FilterBypass fb, int offset, String text, AttributeSet a) throws BadLocationException {
            fb.insertString(offset, clean(text), a);
        }

        @Override
        public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet a) throws BadLocationException {
            fb.replace(offset, length, clean(text), a);
        }

        private static String clean(String text) {
            return text == null ? "" : text.replaceAll("[\\r\\n\\t]+", " ");
        }
    }
}
