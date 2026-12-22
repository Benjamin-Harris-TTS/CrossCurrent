# gui (beta)

> [!WARNING]
> **Flashing lights.** For alerts the whole window flashes, up to six times a second right before the red alarm. That can cause seizures in people with photosensitive epilepsy. The Flashes switch at the top of the window turns it off, and it stays off.

The beta of the CrossCurrent master GUI, for server owners, and a temporary simulator that feeds it. To just try it, [download it from the releases page](https://github.com/Benny027/CrossCurrent/releases). Both are Java apps that run on Windows and macOS (and Linux).

| Program | What it does |
|---|---|
| **GUI** | Only shows the data it receives and sends commands. It makes up nothing, so it's blank when nothing is connected. |
| **Simulator** | Pretends to be a master. It makes up the numbers, and its window controls workers, load and presets. Close it and the data stops. |

In the simulator, every number has a slider, a box to type in and an Auto switch. Moving a slider turns Auto off for that number. Typed numbers can go far past the end of the slider (up to 100,000 leases or players). On Auto there are 10 leases for every worker, plus one for every 10 players. Regions are 4 to 32 chunks on each side and some players are busier than others, so workers with the same load have different numbers of leases and players. Players are the main load: about 125 keep one worker busy, so 25,000 need about 200 workers. The top of the window says how many are needed. Load belongs to the leases, so when a busy worker hands leases to the others, their load goes up. The Load slider sets how much load starts on a worker, and the heading shows what it runs at now. Any overloaded worker hands leases, and the players in them, to workers that are less busy. If they are all busy, everyone slows down, and adding workers fixes it: type how many you want (up to 10,000). At 200 ms or more it freezes: no replies, the watchdog triggers at 10 seconds, and it restarts. Switch Leases off Auto to stop a worker from handing them away. Turn off moves everything to the other workers first, and Fail pulls the plug like a crash. Whichever way a worker goes, the others end up as busy as if it was removed: its share of the leases and any load its slider added go away with it. Players always move to the others.

There is no real master to connect to yet. The simulator follows the rules in [the architecture doc](../docs/architecture.md).

## Run them from the code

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
| When there is a sound | `gui/Status.java` |
| The yellow beeps and red alarm | `gui/Alarm.java` |
| How every sound is made | `gui/Tones.java` |
| The red, yellow and green flashes | Timing in `gui/Flashes.java`, colors in `gui/Theme.java` |
| How the GUI connects | `gui/NetworkSource.java` |
| What data the GUI can show | `link/ClusterSnapshot.java`, and how it's sent in `link/Wire.java` |
| The simulator's window | `sim/ControlWindow.java` |
| Fake numbers, commands and presets | `sim/SimulatedCluster.java` |

`gui` never uses anything from `sim`, so the whole `sim` folder can be deleted once the master exists.

## Commands

Type `/` in the box at the bottom to see them. Short words work as long as it's clear what they mean, and they're filled in after a space or Enter: `/m sh b` becomes `/machine shutdown vm-worker-b`. Tab or Enter fills in the highlighted suggestion, and Up and Down pick another one.

| Command | What it does |
|---|---|
| `/machine shutdown <machine>` | Moves everything off a machine, then turns it off |
| `/machine start <machine>` | Turns it back on |
| `/machine restart <machine>` | Restarts a drained machine |
| `/cluster shutdown` | Asks you to type `/cluster shutdown confirm`. Then everyone is disconnected, every region is saved, and all workers turn off |
| `/cluster start` | Turns on every worker that was turned off by the cluster shutdown |
| `/workers list`, `drain`, `resume` | See the workers, empty one, or let it take regions again |
| `/region info`, `move` | Look at a region, or move it to another worker |

These are examples until the real list is decided, and the simulator only pretends to do them.

## Sounds and flashes

Every sound comes with a double flash of the whole window in its color:

| Color | When | Sound |
|---|---|---|
| Green | The GUI starts, it connects, a machine was shut down properly, or a machine is back | One high chime, "ding" |
| Yellow | A watchdog bar is yellow: 3 to 10 seconds without a reply | Two high beeps, from every 1.6 seconds to every 0.4 seconds as the time runs out |
| Red | A watchdog bar is red: the watchdog triggered at 10 seconds. Or the GUI isn't connected | The same beep nonstop, all the same distance apart, over a steady tone. The window flashes about every 2 seconds |

A machine that was emptied on purpose (drained, removed or turned off) is ignored by the watchdog, because there is nothing left to lose. If it stops before it's empty, that's still a failure.

**Mute alarm** shows up at the top while something is wrong. It only turns off the sound of what's wrong right now: the alarm goes on, with its flashes, and the watchdog doesn't notice. A new problem is always heard, and so is the red alarm after a muted yellow one. The same button turns the sound back on.

After starting, the GUI gets 5 seconds to connect before the red alarm. If it connects within 3 seconds, starting and connecting share one green chime.

The GUI works all of this out itself from the data, so the master doesn't have to send anything extra. The Sound and Flashes switches turn off their own part. The simulator has a button to test each color.

## Version number

Both window titles show the version. Raise `NUMBER` in `link/Version.java` every time a new version goes out. Then add a line to the [timeline](timeline), which shows every version so far.

## Connecting the real master later

The master sends the same snapshots the simulator does, and the GUI shows them. The list of commands comes from the master too.

Still to do: the connection only works on one computer and has no login or encryption. The design requires both before the GUI connects over a network. The commands are examples until the real list is decided, and the design calls for Brigadier to handle them.
