# gui

The CrossCurrent master GUI, for server owners. One Java app that runs the same on Windows and macOS (and Linux).

**It runs on simulated data for now.** There is no master to connect to yet, so a pretend cluster follows the rules in [the architecture doc](../docs/architecture.md).

## Run it

You need Java 21 or newer (JDK). From this folder:

- **Windows:** `gradlew.bat run`
- **macOS or Linux:** `./gradlew run`

To make one file that runs on any OS, use `gradlew build`. The result is `build/libs/crosscurrent-gui.jar`. Double-click it, or run `java -jar crosscurrent-gui.jar`.

## Where to change things

All in `src/main/java/dev/crosscurrent/gui/`:

| To change | Edit |
|---|---|
| Colors and fonts, light and dark | `Theme.java` |
| Panels, columns, sizes and layout | `MainWindow.java` |
| The command box and suggestions popup | `CommandBox.java` |
| How table cells, graphs and bars are drawn | `StripedTable.java` |
| The temporary simulation controls window | `ControlWindow.java` |
| Commands, presets and example settings | `SimulatedCluster.java` |
| What data the GUI can show | `ClusterSnapshot.java` |

## Connecting the real master later

The window only talks to the `ClusterSource` interface. Write a version that connects to the master, then use it in `Main.java` instead of `SimulatedCluster`.

The commands are examples until the real list is decided. The design calls for Brigadier to handle them; this version uses a small built-in matcher so it needs no outside libraries. The login and encrypted connection aren't built yet either.
