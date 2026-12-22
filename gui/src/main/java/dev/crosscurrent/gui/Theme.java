package dev.crosscurrent.gui;

import dev.crosscurrent.link.ClusterSnapshot.CueColor;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.prefs.Preferences;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JViewport;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.FontUIResource;
import javax.swing.table.JTableHeader;

/** Every color and font in the app. Change the look here. */
public final class Theme {
    public record Palette(
            Color background, Color row, Color zebra, Color header, Color text, Color muted, Color border,
            Color good, Color warn, Color bad, Color track,
            Color cpu, Color ram, Color disk, Color network,
            Color command, Color argument) {}

    private static final Palette LIGHT = new Palette(
            hex(0xECECEC), hex(0xFFFFFF), hex(0xF1F1F1), hex(0xDADADA), hex(0x1E1E1E), hex(0x555555), hex(0xA8A8A8),
            hex(0x23744A), hex(0x9A5B00), hex(0xB83227), hex(0xE2E2E2),
            hex(0x4A90D9), hex(0x7B61C9), hex(0x3BA676), hex(0xD98A2B),
            hex(0x117582), hex(0x8A6500));

    private static final Palette DARK = new Palette(
            hex(0x18191B), hex(0x232528), hex(0x2A2C30), hex(0x33363A), hex(0xFFFFFF), hex(0xC9CCD1), hex(0x4A4D52),
            hex(0x5CC093), hex(0xE9A24C), hex(0xFF8A7D), hex(0x3E4146),
            hex(0x6AA8E8), hex(0x9A85E0), hex(0x5CC093), hex(0xE9A24C),
            hex(0x5BC8D6), hex(0xE3C15B));

    private static final Preferences PREFS = Preferences.userRoot().node("dev/crosscurrent/gui");
    /** During a flash everything is this color, with black text on it. */
    private static final Map<CueColor, Palette> FLASHES = Map.of(
            CueColor.RED, flash(0xFF4D42, 0xFF6A60, 0xE03A30),
            CueColor.YELLOW, flash(0xFFD21F, 0xFFDC50, 0xE6BA00),
            CueColor.GREEN, flash(0x2ECC5A, 0x55D97B, 0x22B04B));

    /** Set on a part of the window that has its own colors for now. */
    private static final String OWN_COLORS = "crosscurrent.colors";

    private static boolean dark;
    private static Palette flashing;
    private static String monoFamily = Font.MONOSPACED;
    private static String sansFamily = Font.SANS_SERIF;

    private Theme() {}

    static void load() {
        Set<String> installed = Set.copyOf(List.of(
                GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        monoFamily = firstInstalled(installed, monoFamily, "Cascadia Mono", "Consolas", "Menlo", "DejaVu Sans Mono");
        sansFamily = firstInstalled(installed, sansFamily, "Segoe UI", "Helvetica Neue", "Inter", "DejaVu Sans");
        try {
            // The same look on every OS, so Windows and Mac match.
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        } catch (ReflectiveOperationException | UnsupportedLookAndFeelException e) {
            throw new IllegalStateException("Could not set up the window style", e);
        }
        apply(PREFS.getBoolean("dark", false));
    }

    /** Whether cues flash the window. Remembered, like dark mode. */
    static boolean flashesOn() {
        return PREFS.getBoolean("flashes", true);
    }

    static void setFlashesOn(boolean on) {
        PREFS.putBoolean("flashes", on);
    }

    static void setDark(boolean on) {
        PREFS.putBoolean("dark", on);
        apply(on);
    }

    private static void apply(boolean on) {
        dark = on;
        Palette c = dark ? DARK : LIGHT;
        FontUIResource font = new FontUIResource(sansFamily, Font.PLAIN, 13);
        for (String type : List.of("Label", "Table", "ToggleButton", "ToolTip", "TextPane", "List", "Panel", "Slider", "CheckBox")) {
            UIManager.put(type + ".font", font);
            UIManager.put(type + ".foreground", new ColorUIResource(c.text()));
            UIManager.put(type + ".background", new ColorUIResource(c.background()));
        }
        UIManager.put("Button.font", font);
        for (String type : List.of("Table", "List", "TextPane", "ToolTip")) {
            UIManager.put(type + ".background", new ColorUIResource(c.row()));
        }
        UIManager.put("Viewport.background", new ColorUIResource(c.row()));
        UIManager.put("ScrollPane.background", new ColorUIResource(c.row()));
        UIManager.put("ScrollBar.width", 12);
        UIManager.put("ScrollBarUI", SlimScrollBarUI.class.getName());
        UIManager.put(SlimScrollBarUI.class.getName(), SlimScrollBarUI.class);
    }

    private static String firstInstalled(Set<String> installed, String fallback, String... families) {
        for (String family : families) if (installed.contains(family)) return family;
        return fallback;
    }

    public static boolean isDark() {
        return dark;
    }

    public static Palette colors() {
        return flashing != null ? flashing : dark ? DARK : LIGHT;
    }

    /** The colors for this component, which are different while the bar it's in is flashing. */
    static Palette colors(Component component) {
        for (Component c = component; c != null; c = c.getParent()) {
            if (c instanceof JComponent part && part.getClientProperty(OWN_COLORS) instanceof Palette own) return own;
        }
        return colors();
    }

    public static Font mono(float size) {
        return new Font(monoFamily, Font.PLAIN, Math.round(size));
    }

    private static Palette flash(int color, int lighter, int darker) {
        Color black = Color.BLACK;
        return new Palette(hex(color), hex(color), hex(lighter), hex(darker), black, black, black,
                black, black, black, hex(darker), black, black, black, black, black, black);
    }

    /** Switches the whole window to a flash color, or back to normal with null. */
    static void flash(CueColor color, Component window) {
        flashing = color == null ? null : FLASHES.get(color);
        recolor(window);
        window.repaint();
    }

    /** The same for one part of the window, while the rest keeps its colors. */
    static void flashOnly(CueColor color, JComponent part) {
        part.putClientProperty(OWN_COLORS, color == null ? null : FLASHES.get(color));
        recolor(part);
    }

    /**
     * Gives every component the current colors without rebuilding it, so typing, scrolling and
     * selections aren't disturbed.
     */
    private static void recolor(Component component) {
        Palette c = colors(component);
        boolean list = component instanceof JTable || component instanceof JList || component instanceof JViewport
                || component instanceof JScrollPane;
        // These color types let dark mode replace them again later.
        if (list || component instanceof JPanel || component instanceof JTableHeader) {
            component.setBackground(new ColorUIResource(list ? c.row() : c.background()));
        }
        if (component instanceof JLabel) component.setForeground(new ColorUIResource(c.text()));
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) recolor(child);
        }
    }

    private static Color hex(int rgb) {
        return new Color(rgb);
    }
}
