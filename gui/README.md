# gui

The CrossCurrent master GUI, for server owners, and a temporary simulator that feeds it. Both are Java apps that run on Windows and macOS (and Linux).

| Program | What it does |
|---|---|
| **GUI** | Only shows the data it receives and sends commands. It makes up nothing, so it's blank when nothing is connected. |
| **Simulator** | Pretends to be a master. It makes up the numbers, and its window controls workers, load and presets. Close it and the data stops. |

In the simulator, every number has a slider, a box to type in and an Auto switch. Moving a slider turns Auto off for that number. Typed numbers can go far past the end of the slider (up to 100,000 leases or players). Load belongs to the leases, so when a busy worker hands leases to the others, their load goes up. The Load slider sets how much load starts on a worker, and the heading shows what it runs at now. The others only take leases they have room for, so the worker you changed stays the busiest. At 200 ms or more it freezes: no replies, the watchdog triggers at 10 seconds, and it restarts. Switch Leases off Auto to stop a worker from handing them away.

There is no real master to connect to yet. The simulator follows the rules in [the architecture doc](../docs/architecture.md).

## Run them

You need Java 21 or newer (JDK). From this folder, in two terminals (use `./gradlew` on macOS and Linux):

- `gradlew.bat run` starts the GUI
- `gradlew.bat simulator` starts the simulator

`gradlew build` makes one file for each in `build/libs`: `crosscurrent-gui.jar` and `crosscurrent-simulator.jar`. Start them in any order.

## Where to change things

All in `src/main/java/dev/crosscurrent/`:

| To change | Edit |
|---|---|
| Colors and fonts, light and dark | `gui/Theme.java` |
| Panels, columns, sizes and layout | `gui/MainWindow.java` |
| The command box and suggestions popup | `gui/CommandBox.java` |
| How table cells, graphs and bars are drawn | `gui/StripedTable.java` |
| How the GUI connects | `gui/NetworkSource.java` |
| What data the GUI can show | `link/ClusterSnapshot.java`, and how it's sent in `link/Wire.java` |
| The simulator's window | `sim/ControlWindow.java` |
| Fake numbers, commands and presets | `sim/SimulatedCluster.java` |

`gui` never uses anything from `sim`, so the whole `sim` folder can be deleted once the master exists.

## Connecting the real master later

The master sends the same snapshots the simulator does, and the GUI shows them. The list of commands comes from the master too.

Still to do: the connection only works on one computer and has no login or encryption. The design requires both before the GUI connects over a network. The commands are examples until the real list is decided, and the design calls for Brigadier to handle them.
