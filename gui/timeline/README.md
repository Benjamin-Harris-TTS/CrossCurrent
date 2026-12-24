# GUI timeline

Every version of the master GUI and its simulator, from the first one to v28. Versions 1 to 27 were made on December 22, 2026. Times are Eastern.

**The first 27 versions took about 6 hours.** The version number is in both window titles since v11. Versions 1 to 10 were counted afterward.

Click a version to see its code.

## 1. The window and the simulator

![Version 1: the first GUI, with a worker slowing down](images/v1-first-gui.png)

*Version 1. The presets were still buttons inside the GUI itself.*

| Version | Time | What was new |
|---|---|---|
| [v1](https://github.com/Benny027/CrossCurrent/commit/cd83d50) | 11:37 AM | The first GUI: machines, workers, players, watchdog, log and a command box, all on made-up data |
| [v2](https://github.com/Benny027/CrossCurrent/commit/deb8f9b) | 11:48 AM | A second window to add workers, change their load and pick presets |
| [v3](https://github.com/Benny027/CrossCurrent/commit/52a7b5b) | 11:53 AM | The simulator became its own program. The GUI only shows what it receives, and goes blank without it |
| [v4](https://github.com/Benny027/CrossCurrent/commit/af55497) | 12:05 PM | A slider and an Auto switch for every number |
| [v5](https://github.com/Benny027/CrossCurrent/commit/9d3d7fc) | 12:15 PM | Moving a load slider no longer piles load up on the other workers |

![Version 4: the GUI next to the simulator's sliders](images/v4-sliders.png)

*Version 4. Two separate programs, with sliders for everything.*

## 2. Acting like a real cluster

| Version | Time | What was new |
|---|---|---|
| [v6](https://github.com/Benny027/CrossCurrent/commit/6953e54) | 12:31 PM | Workers can freeze and set off the watchdog, players are numbered, and you can type huge numbers |
| [v7](https://github.com/Benny027/CrossCurrent/commit/c21d38a) | 12:56 PM | Leases follow players, every busy worker hands work off, and up to 10,000 workers |
| [v8](https://github.com/Benny027/CrossCurrent/commit/4b9b303) | 1:05 PM | Players are the main load, about 125 per worker. Shows how many workers you need |
| [v9](https://github.com/Benny027/CrossCurrent/commit/847cf76) | 1:12 PM | 10 leases per worker, plus one for every 10 players |
| [v10](https://github.com/Benny027/CrossCurrent/commit/79e35bb) | 1:20 PM | Regions have different sizes, and some players are busier than others |
| [v11](https://github.com/Benny027/CrossCurrent/commit/aa71257) | 1:24 PM | The version number is in both window titles |

![Version 8: 200 workers with 25,000 players](images/v8-200-workers.png)

*Version 8. 200 workers carrying 25,000 players.*

## 3. Flashes and beeps

| Version | Time | What was new |
|---|---|---|
| [v12](https://github.com/Benny027/CrossCurrent/commit/01be6bc) | 1:31 PM | Red, yellow and green flashes with beeps, from buttons in the simulator |
| [v12, second try](https://github.com/Benny027/CrossCurrent/commit/afea11b) | 1:37 PM | The whole window turns one solid color, with black text and no fading |
| [v13](https://github.com/Benny027/CrossCurrent/commit/b4d28db) | 1:40 PM | Much shorter flashes, with double flashes close together |
| [v14](https://github.com/Benny027/CrossCurrent/commit/8c865e9) | 1:47 PM | Single flashes happen by themselves when leases change. A switch turns flashes off |
| [v15](https://github.com/Benny027/CrossCurrent/commit/063cf15) | 1:56 PM | Single flashes only light the bar at the top. Green means a command finished |

![Version 12: the whole window is yellow](images/v12-flash.png)

*Version 12. A yellow flash.*

![Version 15: only the top bar is green](images/v15-top-bar.png)

*Version 15. A small green flash, only at the top.*

## 4. Alarms

| Version | Time | What was new |
|---|---|---|
| [v16](https://github.com/Benny027/CrossCurrent/commit/1957bd0) | 2:03 PM | Double flashes sound like an old car, with a chime for green |
| [v17](https://github.com/Benny027/CrossCurrent/commit/a84dc6e) | 2:13 PM | The red alarm: it sounds the whole time that a machine isn't replying |
| [v18](https://github.com/Benny027/CrossCurrent/commit/f874f9c) | 2:19 PM | Two high beeps in the red alarm instead of a chime |
| [v19](https://github.com/Benny027/CrossCurrent/commit/c0c5f81) | 2:28 PM | Yellow beeps that speed up as the watchdog gets closer to 10 seconds |
| [v20](https://github.com/Benny027/CrossCurrent/commit/172ce12) | 2:38 PM | Green when something starts, connects or comes back. Red when the GUI isn't connected. Single beeps are gone |
| [v21](https://github.com/Benny027/CrossCurrent/commit/19039ca) | 2:45 PM | Green is one higher ding. Not being connected sounds the normal red alarm. No more flash limit |
| [v22](https://github.com/Benny027/CrossCurrent/commit/ce3b078) | 2:56 PM | The watchdog ignores machines that were drained or turned off. A Cancel alarm button |
| [v23](https://github.com/Benny027/CrossCurrent/commit/a11902b) | 3:10 PM | A Mute button instead of Cancel. The watchdog keeps counting after it triggers. **The first public release** |

![Version 17: vm-worker-d isn't replying and its watchdog triggered](images/v17-red-alarm.png)

*Version 17. The alarm is sounding because vm-worker-d stopped replying.*

![Version 23: the Mute alarm button at the top](images/v23-mute.png)

*Version 23. One machine is off on purpose, and two have failed. The Mute button is at the top left.*

## 5. Commands and shutdowns

| Version | Time | What was new |
|---|---|---|
| [v24](https://github.com/Benny027/CrossCurrent/commit/8f2b9b3) | 5:07 PM | Short commands get filled in. Commands to shut down and start one machine or the whole cluster |
| [v25](https://github.com/Benny027/CrossCurrent/commit/cd010c8) | 5:14 PM | Green when a machine shuts down properly, and when it's back |
| [v26](https://github.com/Benny027/CrossCurrent/commit/2e8211c) | 5:18 PM | The red alarm beeps nonstop, with the same gap every time |
| [v27](https://github.com/Benny027/CrossCurrent/commit/6ecf6d6) | 5:25 PM | Draining or shutting off a worker no longer slows the others down more than removing it |

![Version 24: every worker is off after a cluster shutdown](images/v24-cluster-shutdown.png)

*Version 24. The whole cluster was shut down with one command.*

## 6. Fixes after the beta

| Version | Time | What was new |
|---|---|---|
| [v28](https://github.com/Benny027/CrossCurrent/commit/8f6c0c0) | Dec 23, 7:53 PM | A fix for the simulator closing right away on a Mac, which v5 to v27 did. Both programs say why if they can't start |

**[Download v28](https://github.com/Benny027/CrossCurrent/raw/main/gui/timeline/downloads/CrossCurrent-GUI-v28.zip)** (zip, needs Java 21 or newer). It isn't a full release yet because the fix hasn't been tried on a real Mac. The window flashes for alerts, so read the [flashing lights warning](../README.md) first if that's a problem for you.
