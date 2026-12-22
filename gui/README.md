# gui

The CrossCurrent master GUI, for server owners, and a temporary simulator that feeds it. Both are Java apps that run on Windows and macOS (and Linux).

| Program | What it does |
|---|---|
| **GUI** | Only shows the data it receives and sends commands. It makes up nothing, so it's blank when nothing is connected. |
| **Simulator** | Pretends to be a master. It makes up the numbers, and its window controls workers, load and presets. Close it and the data stops. |

In the simulator, every number has a slider, a box to type in and an Auto switch. Moving a slider turns Auto off for that number. Typed numbers can go far past the end of the slider (up to 100,000 leases or players). On Auto there are 10 leases for every worker, plus one for every 10 players. Regions are 4 to 32 chunks on each side and some players are busier than others, so workers with the same load have different numbers of leases and players. Players are the main load: about 125 keep one worker busy, so 25,000 need about 200 workers. The top of the window says how many are needed. Load belongs to the leases, so when a busy worker hands leases to the others, their load goes up. The Load slider sets how much load starts on a worker, and the heading shows what it runs at now. Any overloaded worker hands leases, and the players in them, to workers that are less busy. If they are all busy, everyone slows down, and adding workers fixes it: type how many you want (up to 10,000). At 200 ms or more it freezes: no replies, the watchdog triggers at 10 seconds, and it restarts. Switch Leases off Auto to stop a worker from handing them away.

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
| The red, yellow and green flashes | Timing in `gui/BarFlashes.java` (single) and `gui/Cues.java` (double), colors in `gui/Theme.java` |
| The beeps for single flashes | `gui/Sounds.java` |
| The sounds for double flashes and the alarm | `gui/DoubleSounds.java` |
| When the alarm starts and stops | `gui/Alarm.java` |
| How the GUI connects | `gui/NetworkSource.java` |
| What data the GUI can show | `link/ClusterSnapshot.java`, and how it's sent in `link/Wire.java` |
| The simulator's window | `sim/ControlWindow.java` |
| Fake numbers, commands and presets | `sim/SimulatedCluster.java` |

`gui` never uses anything from `sim`, so the whole `sim` folder can be deleted once the master exists.

## Flashes

The simulator, and later the master, tells the GUI when to flash and beep. A single flash is everyday news, so it only lights the bar at the top:

| Flash | When |
|---|---|
| Green | A command given to a worker is completely done (drain, resume, move, restart) |
| Yellow | A lease started renewing or moving |
| Red | Leases expired |

Commands that only show something, like `/workers list`, don't flash. A command that fails doesn't either, and says so in the log.

A double flash lights the whole window. They follow the watchdog bars, for as long as any machine isn't replying:

| Double | When | Sound |
|---|---|---|
| Yellow | A bar is yellow: 3 to 10 seconds without a reply | Two high beeps, from every 1.6 seconds to every 0.4 seconds as the time runs out |
| Red | A bar is red: the watchdog triggered at 10 seconds | The same beeps every 2 seconds, over a steady tone that never stops |
| Green | Not linked to anything yet | An old car chime |

It stops when every machine replies again or is removed. The Sound and Flashes switches turn off their own part. The GUI works this out itself from the time since each machine's last reply, so the master doesn't have to send anything extra. The simulator has buttons to test them all.

Every cue beeps and lights up right away. There is no limit on the bar, because it's small. Keep it under 64 pixels tall. When doubles come faster than three flashes a second, the window stays lit in the most serious color instead of flickering, because fast full-screen flashing can cause seizures. Keep that limit.

## Version number

Both window titles show the version. Raise `NUMBER` in `link/Version.java` every time a new version goes out.

## Connecting the real master later

The master sends the same snapshots the simulator does, and the GUI shows them. The list of commands comes from the master too.

Still to do: the connection only works on one computer and has no login or encryption. The design requires both before the GUI connects over a network. The commands are examples until the real list is decided, and the design calls for Brigadier to handle them.
