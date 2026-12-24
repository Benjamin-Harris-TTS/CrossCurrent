package dev.crosscurrent.link;

import java.io.PrintWriter;
import java.io.StringWriter;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;

/** What both programs do first, so they work the same on Windows, macOS and Linux. */
public final class Startup {
    private Startup() {}

    /**
     * Java's own look, called Metal. Windows and Linux start with it, but macOS starts with a different
     * one, and the sliders and scroll bars here are built from Metal's parts.
     */
    public static void useSameLookEverywhere() {
        try {
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        } catch (ReflectiveOperationException | UnsupportedLookAndFeelException e) {
            throw new IllegalStateException("Java's standard look is missing", e);
        }
    }

    /** Opens a program's window. If that fails it says why, instead of closing without a word. */
    public static void open(String name, Runnable window) {
        SwingUtilities.invokeLater(() -> {
            try {
                window.run();
            } catch (RuntimeException | LinkageError e) {
                e.printStackTrace();
                JOptionPane.showMessageDialog(null, message(e), name + " v" + Version.NUMBER + " could not start",
                        JOptionPane.ERROR_MESSAGE);
                System.exit(1);
            }
        });
    }

    private static Object message(Throwable e) {
        StringWriter text = new StringWriter();
        e.printStackTrace(new PrintWriter(text));
        JTextArea details = new JTextArea("Please open an issue on GitHub with this text.\n\n"
                + System.getProperty("os.name") + " " + System.getProperty("os.version") + ", Java "
                + System.getProperty("java.version") + "\n" + text, 16, 70);
        details.setEditable(false);
        details.setCaretPosition(0);
        return new JScrollPane(details);
    }
}
