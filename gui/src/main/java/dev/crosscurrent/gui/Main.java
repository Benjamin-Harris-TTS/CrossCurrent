package dev.crosscurrent.gui;

import dev.crosscurrent.link.Startup;
import dev.crosscurrent.link.Wire;

/** Starts the CrossCurrent master GUI. */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        // macOS only (ignored elsewhere): menu at the top of the screen, and the app's name.
        System.setProperty("apple.laf.useScreenMenuBar", "true");
        System.setProperty("apple.awt.application.name", "CrossCurrent");
        System.setProperty("apple.awt.application.appearance", "system");
        // Smooth text on Linux desktops that don't ask for it. Windows and macOS already do.
        if (System.getProperty("os.name").startsWith("Linux")) System.setProperty("awt.useSystemAAFontSettings", "on");

        Startup.open("CrossCurrent Master", () -> {
            Theme.load();
            // Reads from the simulator for now, and from the real master later.
            NetworkSource source = new NetworkSource(Wire.PORT);
            source.start();
            new MainWindow(source).setVisible(true);
        });
    }
}
