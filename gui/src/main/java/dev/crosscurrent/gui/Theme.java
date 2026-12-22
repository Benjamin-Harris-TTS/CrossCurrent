package dev.crosscurrent.gui;

import java.awt.Color;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.util.List;
import java.util.Set;
import java.util.prefs.Preferences;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.FontUIResource;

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
    private static boolean dark;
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

    static void setDark(boolean on) {
        PREFS.putBoolean("dark", on);
        apply(on);
    }

    private static void apply(boolean on) {
        dark = on;
        Palette c = colors();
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
        return dark ? DARK : LIGHT;
    }

    public static Font mono(float size) {
        return new Font(monoFamily, Font.PLAIN, Math.round(size));
    }

    private static Color hex(int rgb) {
        return new Color(rgb);
    }
}
