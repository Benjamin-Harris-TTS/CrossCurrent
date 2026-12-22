# CrossCurrent architecture

Status: draft. Sections marked **Decided** are settled, **Proposed** are the
current plan but can still change, and **Open** still need a decision.

## Goal

CrossCurrent lets one Minecraft world run across several servers, so large
servers can hold more players with better performance. PaperMC is the first
target, and the design should allow other Java loaders later.

## Design principle: the master coordinates, it doesn't carry

The workers, gateways and chunk journal are the backbone: they run the
world, keep players connected and save everything. The master is a
dispatcher. It decides who does what and handles change (new players, new
regions, rebalancing, crash recovery), but the live game doesn't run
through it. If the master goes offline, the world keeps running; nothing new
gets assigned until it's back.

## Overview

![Overview](images/diagram-overview.svg)

Solid lines carry players and chunk data. Dashed orange lines are
instructions from the master.

## Pieces

| Piece | Job |
|---|---|
| Gateway | What players connect to. Holds each player's connection and moves it between workers. Custom-built, not Velocity. A cluster can run several gateways at once. |
| Master | Decides which worker owns which region, hands out leases, and tells the gateway where each region lives. Never touches gameplay or chunk data. |
| Workers | Game servers (PaperMC first). Each one runs only the regions it holds a lease for, with those chunks in RAM. |
| Chunk journal | Shared, append-only storage that every worker saves into. The official copy of the world. |
| Compactor | Background process that turns the journal into normal Minecraft region files. |
| Master GUI and console | Window and terminal for watching machine and worker stats and running commands, with in-game style autofill. |
| Protocol | The messages between the gateway, master and workers. |
| Core | Loader-independent region and ownership logic shared by everything. |

## Routing players (Decided)

- Players connect to the **gateway**, never directly to the master or a
  worker. The gateway keeps the connection open so switching workers has no
  loading screen. (Minecraft's built-in transfer packet would force a
  reconnect, so it isn't used for border crossings.)
- The **master decides** which worker owns each region. The **gateway
  follows**: it keeps a copy of the master's routing map and gets updates
  whenever the master changes something, so it doesn't ask the master on
  every step.
- When a player joins, the gateway sends them to the worker that owns their
  position.
- When a player crosses into another worker's region, the old worker hands
  over the player's data and the gateway switches the connection.
- When the master moves a region, it tells the gateway, and any players in
  that region are moved to the new worker.
- The gateway and master can start as **one program** for testing, but stay
  separate modules so they can run on separate machines later.
- **Multiple gateways:** a cluster can run several gateways, all active at
  once. Gateways make no decisions (they follow the master's routing map), so
  adding more is simple. Players are spread across them, for example with a
  DNS record listing every gateway. If a gateway dies, only its players are
  disconnected and rejoin through another gateway.

![Routing players](images/diagram-routing.svg)

## Joining and load balancing (Decided)

Players type one address (for example `play.yourserver.com`). The master
decides which gateway each player uses, but never carries their traffic and
never faces the internet.

1. The public address points at the **front door**, a small listener that
   runs on **every gateway**. The address can list all gateways in DNS (with
   a short cache time) or use a shared floating IP.
2. The front door asks the **master** which gateway the player should use.
   The master picks based on gateway health and load, player counts, worker
   load and where the player last logged out.
3. If the best gateway is a different one, the front door sends the client
   Minecraft's **transfer packet** and the client reconnects there. This
   happens while joining, so it just looks like part of logging in. If the
   front door's own gateway is the best one, no transfer is needed.
4. From then on, the player's traffic goes through that gateway only.

**Why this way**
- The master only **decides**; a few packets per join, then it steps out
  ("the master coordinates, it doesn't carry").
- The master stays **off the public internet**, so attacks on the server's
  address hit the gateways, not the machine that coordinates everything.
- Smarter than a plain load balancer, because the master knows about
  workers and players, not just connections.
- Fits **master down mode**: joins already pause when the master is offline.
- **Gateway crash:** players on the dead gateway rejoin through the front
  door on a working gateway, and the master won't send anyone to the dead
  one (the watchdog has already flagged it).

**Requirements**
- Transfer packets exist only in newer Minecraft versions, which is fine
  since CrossCurrent targets the newest versions. Gateways must be set to
  accept transfers.
- The front door should rate-limit new connections so a flood of joins
  can't overload a gateway or the master.

## Storage: leased regions + chunk journal (Decided)

A worker never keeps its own world files. While it holds a region, the
chunks are in its RAM, and every save goes to the shared chunk journal.

**Leases with version numbers**
- Each worker holds **many leases at once**, one per region it runs. The
  master gives each worker a time-limited **lease** on each region it owns, with a **version number** (for example, "region 5, version 42, for 10
  seconds").
- **Every region's lease is independent.** Each one renews, expires and
  moves on its own, never all of a worker's leases at once. (Renewals can
  share a network message to save traffic, but each lease keeps its own
  timer and state.) A whole machine going down is caught by the machine
  watchdog instead.
- When a region moves, or a worker stops renewing (crashed or frozen), the
  master re-issues it with a **higher version**.
- Every save is stamped with its lease version. **Saves with an old version
  are rejected.** A frozen worker that wakes up can never overwrite a region
  someone else now owns.

**How renewal works (Decided)**
1. **Workers renew early,** well before a lease runs out (for example every
   3 seconds on a 10-second lease), so one dropped message doesn't cost a
   region.
2. **One message, many leases:** a worker sends one renewal message listing
   all its regions, but each lease is handled on its own with its own timer.
3. **The master answers each lease.** Usually: "renewed, same region, same
   version," with a new expiry time.
4. **No renewal back:** the worker keeps running the region until the lease
   time actually runs out, then stops running and saving it. The master
   re-issues it with a higher version. (Exception: master down mode, see
   Failure handling.)
- **Timing:** workers count lease time from **when they sent** the renewal
  request, not from clock times in the reply, so a worker always gives a
  region up slightly **before** the master could hand it to someone else.
- **Watchdog vs. expiry:** the machine watchdog catches a dead machine fast
  and reassigns all its regions at once; lease expiry is the region-by-region
  safety net.

**Version numbers (Decided)**
- **A renewal with no change keeps the same version;** only the expiry time
  moves forward. A region that stays put all day can keep version 42 the
  whole time.
- **Any change gets a new version:** resized, split, merged, moved to another
  worker, or a border shift. Leases are never edited in place.
- **Why:** each version means exactly one rectangle owned by one worker, so
  storage can always tell whether a save is current. Bumping the version on
  every renewal would make saves already on their way look stale for no
  reason.

**Changes are delivered in the renewal reply and happen together (Decided)**
- When the layout needs to change, the master answers the renewal with the
  new lease instead: **"Renewed. New position: rectangle X, version 43.
  Prepare now, execute at 12:34:20."** Every worker affected by the change
  gets its own message for the **same moment**, so the change is
  all-or-nothing and regions always fit together.
- **Prepare, then execute:**
  - **Prepare** (the seconds before the scheduled time): a worker taking
    chunks loads them ahead of time (most are already in its border zone);
    a worker giving chunks up saves everything it can in advance.
  - **Execute** (at the scheduled time): the old owner saves its last few
    changes and stops; the new owner takes over. Because almost everything
    was preloaded, the pause is about a tick or two.
- **Synced clocks:** all machines sync their clocks to one source (the
  master), using NTP or, for tighter timing, PTP on the local network.
- **Safety margin:** the worker giving up chunks stops exactly at the
  scheduled time, and the worker taking them starts slightly after (for
  example 100 ms later), so even with small clock differences they never
  both run the same chunks.
- **Cancel if not ready:** if any affected worker reports it isn't ready or
  doesn't confirm in time, the master cancels the whole change and tries
  again later. Workers never switch on their own.
- **Emergencies don't wait:** a dead machine is handled by the watchdog
  right away, not at a renewal.
- **Not part of a lease's identity:** the storage location. If a storage
  machine fails over, the master sends an updated storage map, and the
  region's version stays the same because its owner and rectangle didn't
  change.

**Append-only journal**
- Workers **append** chunk snapshots to a per-region journal instead of
  overwriting files. A crash mid-save can only lose the unfinished last
  entry, never corrupt existing data.

**Compactor**
- A single background process reads the journals and writes the latest valid
  version of each chunk into normal Minecraft region files.
- Because only the compactor writes world files, they stay a normal world
  that BlueMap, backups and other tools can read safely.

**Handing off a region**

![Handing off a region](images/diagram-handoff.svg)

1. Worker A saves its last changes, seals the region and unloads it from RAM.
2. The master gives Worker B a lease with a higher version number.
3. Worker B loads the latest chunks from the journal and takes over. Any late
   save from Worker A with the old version is rejected.

If Worker A crashed and never sealed the region, its lease runs out, the
master issues version 43 to Worker B, and B starts from the last complete
journal entries.

**Optional later:** workers can keep a local cache of recently owned chunks
for faster reloads. The journal is always the official copy.

## Region ownership

**Dynamic rectangular regions (Decided)**

![Rectangular regions of different sizes, with a crowd split into small ones](images/diagram-dynamic-regions.svg)

- **Every region is a rectangle of chunks**, described by **two chunk
  coordinates**: its two opposite corners, plus the dimension (overworld,
  nether or end). For example, "overworld, chunk (10, -4) to chunk (25, 3)."
- Regions **change size** as players move around: quiet areas are covered by
  a few big rectangles, busy spots by many small ones spread across workers.
  Sizes don't have to match each other.
- **Regions always fit together:** the master keeps the active world fully
  covered by rectangles with **no gaps and no overlaps**, like tiles, and
  plans every change so the tiles still fit afterward. Areas no one is in
  have no region at all.
- **Splitting:** a busy rectangle is cut in two along a straight line (left
  and right, or top and bottom), and each half can go to a different worker.
- **Merging:** two neighboring rectangles merge back into one when it's quiet,
  as long as together they still form a rectangle.
- **Border shifts:** when two neighbors are uneven (one busy, one quiet), a
  strip of chunks moves from the busy rectangle to the quiet one, and both
  stay rectangles. This is cheaper than a full split.
- **Moves:** a worker that keeps slowing down, with no single region to
  blame, has its most expensive region moved to a worker with room.
- All of these are delivered in renewal replies and executed together at a
  scheduled time (see Storage).
- Each region has its own lease and version number. When a region is split
  or merged, the new regions get new versions.
- Rectangles keep things simple: "who owns this chunk?" is a quick check of
  whether it falls between two corners, borders are straight, regions have
  few neighbors and corners are simple.
- A minimum region size (for example 4x4 chunks; configurable) prevents
  slivers. The master avoids putting split lines through busy redstone,
  using the per-region load numbers, and cooldowns stop borders from
  jittering.
- Ownership doesn't have to line up with Minecraft's 32x32 region files.
  That's fine: workers only write to the journal, and the compactor is the
  only thing that writes region files.

**Splitting a region (Decided)**

Example: a crowd builds up in Region 2 on Worker B.
1. **The master notices:** Worker B's reports show Region 2 using most of its
   load and RAM, and the slowdowns keep coming back.
2. **The master plans the split:** a straight line through Region 2,
   ideally between groups of players and not through busy redstone. Worker
   B keeps one half; the other half goes to the worker with the most spare
   traffic, load and RAM (say Worker D).
3. **The master schedules it:** in their renewal replies, Worker B gets
   "your half, version 43" and Worker D gets "the other half, version 44,"
   both with the same execute time.
4. **Prepare:** Worker D preloads the other half's chunks; Worker B saves
   that half's chunks, mobs and items to the journal in advance.
5. **Execute:** at the scheduled time, Worker B saves its last changes for
   that half and seals Region 2 (version 42); the half B keeps becomes
   version 43 (already in B's RAM, so nothing reloads); Worker D takes over
   its half as version 44.
6. **Players in the moving half** are handed to Worker D like a border
   crossing; the gateway switches them with no loading screen. Players in
   the other half don't notice anything.
7. **The split line becomes a normal border**, with border zones on both
   sides.
8. **Late saves from Worker B stamped version 42 are rejected.**
- Players in the moving half may see a brief freeze while Worker D takes
  over; everyone else keeps playing normally.
- **Merging back:** when the crowd leaves and the cooldown has passed, the
  master merges the halves into one rectangle with a new version, using the
  same steps in reverse.

**Crowds in one spot (Decided)**
1. **Shrink and split:** the rectangle around a crowd is split into smaller
   rectangles on different workers, down to the minimum size. They merge back
   when the crowd leaves.
2. **Its own worker:** if a small region is still heavy, the master moves
   everything else off that worker so it spends all its time on the crowd.
3. **Gateways take per-player work:** compression and encryption of player
   traffic happen on the gateways, freeing worker CPU for the game.
4. **Copies of spawn (owner setting):** areas where nobody builds, like a
   spawn hub, can run as several identical copies, each holding some of the
   players.
5. **Slow only the heavy spot (owner setting, last resort):** the crowded
   region ticks slower (for example 15 TPS) while the rest of the world
   stays at full speed.
6. **Advice for owners:** several spawn points or random teleport on join
   keep players from piling up in one place.
- Limit: if hundreds of players stand in the same couple of chunks, that
  spot still has to run on one worker.

**Number of workers (Decided)**
- Any number of workers works: 1 for testing, 5, or more. Regions are
  assigned by load, not split evenly, so nothing has to divide into equal
  parts. Workers can be added or removed while the server is running.
- Machines don't have to be equal. Each worker gets a **capacity weight**
  (for example, a strong machine at 2 and a small VM at 1), and the master
  also uses live stats to give stronger workers more regions.

**Dynamic leasing (Decided)**
- Leases move automatically based on how each worker is performing. If a
  worker starts slowing down badly, its regions are moved to other machines
  that have room.
- The **master** makes the move, not the struggling worker, so two workers
  never fight over the same region. A worker that knows it's in trouble can
  send an **"overloaded" signal** so the master acts right away instead of
  waiting to notice.
- Regions move **one at a time**, starting with the ones that cost the most
  tick time, until the worker is healthy again.
- Each region goes to the healthiest worker, taking capacity weights into
  account.
- **No ping-pong:** a region that just moved stays put for a cooldown period,
  and a worker has to stay fast for a while before it's given regions back.
- Empty regions with no players are released entirely, like unloaded chunks.

**How load is measured (Decided)**

Load is measured by three things: **server traffic, load and RAM usage**.

| Signal | Per worker / machine | Per region (to pick which to move) |
|---|---|---|
| **Traffic** | Network data in and out | Data sent to the players in that region |
| **Load** | Tick time (MSPT) and CPU use | Milliseconds that region takes each tick |
| **RAM** | Java heap and machine memory use | Estimated from chunks loaded and entities in that region |

- Workers send the master a short report every few seconds with these
  numbers, plus counts of players, mobs and ticking blocks per region.
- The **worker and machine numbers** decide **when** a worker is struggling
  (see "slowing down" below) and **where** regions can go (the worker with
  the most spare traffic, load and RAM headroom, taking capacity weights
  into account).
- The **per-region numbers** decide **which** regions to move: the most
  expensive first.
- Exact RAM per region isn't something Java reports directly, so it's an
  estimate from chunk and entity counts; the machine-level RAM number is
  exact.
- A region that alone uses most of a worker's load is flagged as heavy (see
  "crowds in one spot"), and the GUI can show a "most expensive regions"
  list to help owners find laggy farms.

**What counts as "slowing down" (Decided)**
- A **single spike doesn't count.** A short lag from chunk generation, a
  big explosion or a Java garbage-collection pause is ignored.
- **Recurring slowdowns on one machine count.** The master keeps a short
  history for each worker and acts when slowdowns keep coming back (for
  example, MSPT over the limit several times within a few minutes) or last
  for a sustained stretch.
- When that happens, the master moves that worker's most expensive regions
  away one at a time until it's healthy again.
- **A machine with recurring problems over a longer time** (repeated
  slowdowns, watchdog near-misses or triggers) is marked as **unreliable**:
  the master lowers its capacity weight so it gets fewer regions, and the GUI
  flags it so the owner can check the hardware.
- All limits and time windows are settings with sensible defaults.

Still open:
- Exact default numbers for the rules below (to be tuned in load tests).

## Tool compatibility (Decided)

- The world on disk must always be a **normal Minecraft world** (standard
  region files), so BlueMap, backups and other tools work without changes.
- BlueMap renders from the compacted world files, either on one worker or as
  the standalone BlueMap CLI.
- Live player markers on BlueMap are **not planned**.

## Paper plugins (Decided)

CrossCurrent must work with **normal Paper plugins**. Server owners install
plugins the usual way, and the goal is that most plugins work without
changes.

- **Same plugins everywhere:** plugin jars and their configs are uploaded to
  the master once and sent to every worker (see Configuration), so every
  worker runs the identical set.
- **Events happen where the action is:** a plugin's events fire on the worker
  that owns the region (block broken, mob killed, player joins that
  worker).
- **Plugin data:** plugins that save to files would each keep separate copies
  on every worker. Plugins with global data (economy, permissions, homes,
  land claims) should use a shared database; many already support MySQL or
  similar. CrossCurrent can also offer shared storage on the storage
  machines.
- **Repeating tasks run on every worker:** a plugin that broadcasts an
  announcement every 10 minutes would send it once per worker. CrossCurrent
  provides a small **API** so plugins can say "run this on one worker only,"
  send messages to all workers, or check which worker owns a location.

Expected groups:
- **Works as is:** plugins that only affect what's near the player (custom
  items, block effects, most cosmetics).
- **Needs syncing:** plugins with global data. Needs a shared database.
- **Needs an adapter or the CrossCurrent API:** plugins that need the whole
  world or every player, or run global repeating tasks.

## Configuration (Decided)

- Server owners **upload config files to the master** (server settings,
  Paper configs, plugin jars and plugin configs). The master sends them to
  **every worker's server files**, so all workers stay identical.
- Settings that differ per machine (its role, address, capacity weight,
  certificate) are kept separately on each machine and are not overwritten.
- When configs change, the master pushes the new version and workers reload
  or restart one at a time (draining each first), so the server stays up.
- The master keeps previous versions, so a bad config can be rolled back.

## Commands (Decided)

Commands have to reach every server that needs them to work properly.

- **Global commands** change something for the whole world, for example
  `/gamerule`, `/difficulty`, `/time set`, `/weather`, `/whitelist`, `/ban`.
  They go to the **master**, which sends them to **every worker** (and to the
  gateways for bans and the whitelist), so all workers stay in sync.
- **Local commands** affect one player or one place, for example `/tp`,
  `/give`, `/gamemode`, `/setblock`. They run on the worker that owns that
  player or location; CrossCurrent forwards them there.
- **World time and weather** come from the master as one shared clock, so
  it's the same time of day on every worker.
- Plugin commands run where the plugin says; plugins can use the CrossCurrent
  API to mark a command as global.

## Crossing a border (Proposed)

![A player crossing from Worker A to Worker B](images/diagram-border-crossing.svg)

**The rule: the owner is always in charge.** Whatever is in a region
(blocks, mobs, players, chests) is simulated only by the worker holding that
region's lease. Other workers can **see** it and **ask** for changes, but only
the owner **makes** them.

**1. Seeing across a border (border zones)**
- Each worker gets a read-only view of a strip of chunks along its borders
  that belongs to its neighbors, about as deep as a player can see.
- The owner of the strip streams changes to its neighbors: blocks placed or
  broken, mobs moving, players walking.
- A player near the edge on Worker A sees Worker B's players, mobs and
  builds as if it were one server. Worker A shows them; Worker B controls
  them.

**2. A player walking across**
1. The player walks into a region owned by Worker B. The handoff only
   happens once they're a few blocks **past** the border, so players walking
   along the line don't bounce back and forth.
2. Worker A packages the player (position, speed, inventory, health,
   effects) and sends it to Worker B, and saves it to storage.
3. The gateway switches the player's connection to Worker B. B already has
   the surrounding chunks from its border zone, so the gateway hides the
   switch: no loading screen and no respawn.
4. The gateway translates **entity IDs**, since each worker numbers mobs and
   players differently, so the client never sees a mismatch.

**3. Mobs, items and arrows**
- Whoever owns the region an entity is in runs it.
- When one crosses the line, it's handed off to the neighbor in one piece.
- An entity exactly on the line belongs to the region containing its block
  position, with the same "few blocks past" margin to prevent flip-flopping.

**4. Doing things across the border**
- **Hitting a mob on the other side:** Worker A sends Worker B "player X hit
  mob Y," and B applies the damage.
- **Opening a chest across the border:** the chest belongs to B, so A asks
  B; B handles the inventory and sends updates back.
- **Explosions on the line:** the worker where the explosion starts works
  out the damage; blocks that break in B's region are sent to B as requests
  and B removes them.

**5. Redstone, pistons and water**
- When something at the edge affects a neighbor's block (a redstone signal,
  a piston push, flowing water or lava), the change is sent to the owner as
  a **neighbor update** and applied on its next tick.
- This adds about **one tick of delay** at borders. Most things won't
  notice, but precise redstone timed across a border could break.
- To limit it: the master avoids drawing borders through busy redstone
  areas, so most builds sit inside one region.

**6. Chat, tab list and scoreboards**
- **Chat:** handled by the gateways, which pass messages to each other so
  everyone sees everyone.
- **Tab list:** built by the gateways from every worker's player list.
- **Scoreboards and teams:** stored with player data and synced to all
  workers.

**Hardest parts (most testing needed):** a fully seamless gateway switch,
keeping entity IDs straight, and the one-tick delay for redstone at borders.

## Dimensions and portals (Decided)

- **Each dimension has its own regions.** The overworld, nether and end are
  each split into their own rectangles (a region's two corners always come
  with its dimension). A worker can hold regions in more than one dimension
  at once.
- **Going through a portal is a handoff:**
  1. A player steps into a portal on Worker A.
  2. Worker A works out the arrival point (nether coordinates are the
     overworld's divided by 8).
  3. The master checks who owns that spot. If a worker owns it, the player
     is handed to that worker. If nobody does yet, the master creates a
     region there and leases it to the **best worker** (most spare traffic,
     load and RAM).
  4. The gateway switches the player over.
- Changing dimension already shows a loading screen in normal Minecraft, so
  this handoff is completely hidden from players.
- **Finding or building the arrival portal:** Minecraft searches a large area
  around the arrival point for an existing portal and builds one if none is
  found. The master makes sure the arrival region **covers the whole search
  area**, so one worker can search and build without asking neighbors.
- **Mobs and items** going through portals are handed off the same way.
- **The End:** the main island and the dragon fight stay **pinned to one
  region on one worker** and are never split, so the fight can't get
  tangled across workers. The outer islands work normally.
- **`/tp` to another dimension and respawning** in another dimension work the
  same as a portal handoff.

## World generation (Decided)

1. **Same seed and settings everywhere.** Every worker gets the same seed and
   generator settings from the master's config, so whichever worker
   generates a chunk produces exactly the same terrain, biomes and structure
   layouts.
2. **The owner generates its own chunks.**
3. **Border chunks get a temporary generation lease.** New chunks need their
   neighbors while generating, because trees, ores and structure pieces
   spill across chunk edges. When a new chunk is on a border, the master
   gives one worker a short **generation lease over a small area** around it
   (about 3x3 chunks) so it can generate with full access to the neighbors.
   The result is saved to the journal and each owner loads its chunks. The
   master never hands out overlapping generation leases at the same time.
4. **Structures across borders.** Villages, strongholds and other structures
   are laid out from the seed, so each piece lands in the same place no
   matter which worker generates its chunk. Villagers and other mobs created
   during generation belong to whoever owns the chunk they're in.
5. **Lighting at borders.** When a chunk's light depends on a neighbor's
   blocks, the owner recalculates it when border-zone updates arrive.
6. **Advice for owners:** pre-generating the world before opening (for
   example with the Chunky plugin) means border generation only matters at
   the edge of the explored world.

## Mob spawning (Decided)

Goal: spawning works **the same as default Minecraft/Paper**, including at
borders.

- **Default mob caps and settings.** Each player has the normal local mob
  cap, with the same rules and limits as Paper. Spawn settings come from the
  master's config, so every worker uses the same values.
- **Each worker only spawns mobs in chunks it owns**, never into a
  neighbor's chunks.
- **A player's cap is split by area.** Near a border, a player's spawnable
  chunks are on more than one worker. Each worker may fill only its share of
  that player's cap, based on how many of those chunks it owns (for example
  60% on Worker A and 40% on Worker B), so together they never go over the
  normal cap.
- **Mobs across the border count too.** Each worker already sees its
  neighbors' mobs in the border zone and counts them when checking whether a
  player's area is full, so mobs wandering across don't cause extra spawns.
- **Despawning** is handled by whichever worker owns the mob, using the
  normal rules.
- **Mob farms** work like vanilla: the master avoids putting borders through
  busy areas, so most farms sit inside one region.

## World border (Decided)

- **Regions end at the world border.** When a region reaches the border, it's
  cut off there; no region extends past it.
- The world border is set in blocks and doesn't always land on a chunk edge,
  while regions are made of whole chunks. So a region ends at the **chunk
  containing the border**, and the normal border rules stop players from
  going past it inside that chunk.
- `/worldborder` is a **global command**: it goes through the master to every
  worker, so all workers enforce the same border.
- **When the border moves** (grows, or shrinks over time), the master adjusts
  the regions along it: shrinking cuts regions back (and releases any region
  left completely outside), growing lets regions extend toward the new edge.
  These are normal region changes with new lease versions.
- Each dimension has its own border, the same as default Minecraft.

## Player and plugin data (Decided)

- Player data (inventories, advancements, positions) and plugin data
  (economy, ranks) live on the **storage machines**, next to the chunk
  journal, so all saved state is in one place with the same protection.
- Small servers: on the one storage machine (mirrored drives, off-machine
  snapshots). Large servers: sharded and kept in 2 copies, like the journal.
- **Workers keep a copy** of the player data for players currently on them,
  so it's fast to read and change. The storage machines (the journal) hold
  the **official copy**, and workers save changes to it.
- **Format: the same as Paper (Decided).** Player data is stored exactly the
  way a normal Paper server stores it: `playerdata/<uuid>.dat` (inventory,
  position, health and so on), `stats/<uuid>.json` and
  `advancements/<uuid>.json`, inside the world folder. Workers' copies use
  the same files.
- Because it matches Paper, existing worlds can be moved into CrossCurrent
  (and back out) without converting player data, and tools and plugins that
  read these files keep working.
- **Only one worker writes a player's data at a time:** the worker the player
  is currently on. When the player crosses to another worker, the handoff
  passes ownership along with the data, the same idea as region leases.

## Failure handling

**Worker or machine crash (Decided):** the machine watchdog and lease expiry
catch it, and the master reassigns its regions (see Storage). Players stay
connected through the gateway and see a short freeze.

**Gateway crash (Decided):** with several gateways, only the players on the
dead gateway are disconnected; they rejoin through another one.

**Master down mode (Decided):** if the master goes offline, the server stays
live for players already online:
- **Keeps working:** gameplay in regions that already have owners, chunk
  loading and generation inside those regions, crossing borders between
  owned regions (the gateway uses its copy of the routing map), and saving
  (the chunk journal is on its own machine, not the master's).
- **Paused until the master returns:** new players can't join (the gateway
  shows a "server is busy, try again in a moment" message), regions with no
  owner can't be loaded or generated (players stop at their edge),
  rebalancing, and recovering regions from a worker that crashes meanwhile.
- **Leases are frozen:** nothing can renew them, so workers keep running the
  regions they hold instead of letting the leases expire. When the master
  returns, it reads the current leases, resumes renewals and reopens joins
  and new regions.
- **Cut-off worker vs. dead master:** a worker only enters master down mode
  if the **gateway agrees** the master is unreachable. If the gateway can
  still reach the master, the worker is the one cut off and must stop. The
  journal's version check also rejects any stale saves from it.

**Multiple masters (Future, optional):** one master is enough for most
servers, because master down mode keeps the game running. Large public
servers that need rebalancing and joins to never pause can run 3 or 5
masters that vote on a leader (for example with Raft). Only the leader hands
out leases; the others keep a live copy and take over within seconds. Masters
run in **odd numbers** so a vote always has a majority. The master should be
written so this can be added later without a redesign.

**Still open:** replicating the chunk journal across machines, so storage
isn't a single point of failure.

## Example deployment: 8 machines

An example cluster of 8 machines (for example Mac minis):

![Example deployment with 8 machines](images/diagram-example-8-machines.svg)

| Machines | Role | Notes |
|---|---|---|
| 1-2 | Gateways | Players connect to either one. If one dies, only its players rejoin. |
| 3 | Master | Leases, watchdog, GUI. If it dies, master down mode keeps the game live. |
| 4-7 | Workers | Run the regions, load spread across all four. Losing one moves its regions to the other three. |
| 8 | Storage | Chunk journal, compactor and player data, on mirrored SSDs. Off-machine snapshots to a NAS or cloud. |

- No single machine takes the whole server down, except storage: if machine
  8 dies, saves stop until it's back. Mirrored drives and off-machine
  snapshots protect against data loss.
- Networking: the storage machine and both gateways carry the most traffic,
  so they should get 10 Gb first.

## Scaling to very large servers (Future)

The same design can grow toward very large servers (tens of thousands of
players at once), but a few parts need to grow with it. The 8-machine setup
comes first; each step below becomes necessary gradually as player counts go
from hundreds to thousands to tens of thousands.

**Example: about 25,000 players** (rough numbers, to be confirmed by load
tests)

![Example deployment for about 25,000 players](images/diagram-example-25000-players.svg)

| Part | Rough count | Notes |
|---|---|---|
| Gateways | ~20 | About 1,250 players each, in more than one location for good ping worldwide. |
| Masters | 3 | Leader-elected (one leader, two standbys). Required at this size so rebalancing never pauses. |
| Workers | ~200 | About 125 players each; all in the same data center so border syncing stays fast. |
| Storage | ~12 | Sharded journal and player data, 2 copies of everything. |
| World files | Object storage | Shared region files (for example MinIO) for BlueMap and backups. |

**1. Redundant, sharded storage**

![Storage redundancy: a normal save and a storage machine failing](images/diagram-storage-redundancy.svg)

- **Sharding:** each region is assigned to a storage machine (for example by
  a formula on its coordinates), spreading saves evenly. Adding a machine
  moves a small slice of regions onto it.
- **Replication:** every region has a **primary** storage machine and **1
  copy** on another machine. A worker saves to the primary, which sends the
  save to the copy and only confirms it once **both** have it. One storage
  machine dying never loses a confirmed save.
- **Where to save:** the master tells workers. Every lease includes the
  region's storage location ("region r.4.2, version 42, save to Storage 1").
  Workers keep a copy of this **storage map**, like the gateway's routing
  map, and the master sends updates when it changes.
- **While a copy is missing:** if one of a region's two machines is down, the
  other keeps saving on its own and the region is marked **unprotected** in
  the GUI. A second failure before the machine returns could lose recent
  saves; off-machine snapshots are the fallback.
- **Version checks:** the primary checks each save's lease version and
  rejects stale ones, the same as the single journal. The master tells
  storage machines the current version whenever it issues a lease.
- **Storage machine failure:** the master promotes the copy to primary for
  every region the dead machine held and sends the updated storage map to
  the workers, which switch to saving to the new primary. No new copy is made
  on another machine.
- **When the machine comes back:** it rejoins as the **copy**, catches up on
  the saves it missed from the new primary, and the regions are protected
  again.
- **Master down mode:** workers keep saving using the storage map they
  already have. If a storage machine also fails while the master is down,
  saves for its regions wait in the workers' RAM until the master returns
  and promotes the copy. Workers never switch storage machines on their own,
  so two machines can never both act as primary.
- **World files:** each storage machine compacts its own regions into normal
  region files, all written to one shared place (a NAS or S3-compatible
  object storage), so it's still one normal world folder.
- **Build or use proven storage:** the chunk journal is written as an
  **interface with swappable back ends**. Small servers use one machine's
  disk (the current design); large servers plug in a proven distributed
  store (for example FoundationDB, which also supports the version checks
  leases need) without changing how workers or the master behave.

**2. Leader-elected masters** (see Failure handling) become required.

**3. Crowds in one spot:** handled by dynamic regions and the crowd tools in
Region ownership; at this size, spawn copies and random spawn points matter
most.

**4. One world, many locations:** gateways can be worldwide, but workers
sharing one world need to stay close together (same data center).

**5. Player and plugin data** live on the storage machines alongside the
journal, sharded and replicated the same way (2 copies).

## Security (Decided)

**1. Private cluster network behind a firewall (main protection)**
- All CrossCurrent machines (master, workers, storage, gateways) are on
  their own private network: a separate switch or VLAN behind a physical
  **firewall**. ("Firewall" here is the network device; "gateway" always
  means CrossCurrent's player gateways.)
- The firewall only lets cluster machines talk to each other.
- From the internet, the **only** thing allowed in is the Minecraft port on
  the **player gateways**. Master, workers and storage are unreachable from
  outside.
- Admin access (Remote Desktop, the GUI) comes in over a **VPN** only.

**2. Certificates inside the network (second layer)**
- Every machine gets a **certificate** for its role (master, worker,
  storage, gateway), and every connection between cluster parts checks it
  (mutual TLS). Only real CrossCurrent machines with the right role can
  talk: a worker can't act as the master, and a plugin on a worker can't
  fake leases or saves.
- The master hands out certificates when a machine is added, and can revoke
  one if a machine is removed or compromised.
- This protects against threats already inside the network: a malicious
  plugin, a compromised machine or a firewall misconfiguration.

**3. DDoS protection in the gateways**
- Gateways are the only part facing the internet, so they handle attack
  protection: rate limiting new connections per IP, dropping malformed or
  incomplete handshakes, limiting how fast players can join, and blocking
  known bad addresses.
- The front door's join flow already passes through gateways, so the master
  never sees attack traffic.
- **Limit:** very large floods (many gigabits per second) fill up the
  internet connection before reaching the gateways, so nothing on the
  gateway can stop them. Large public servers should put an upstream DDoS
  protection service or a protected host in front of the gateways.

## Adding and removing machines (Decided)

**Adding a machine**
1. Install CrossCurrent on the new machine. It's the same install for every
   role.
2. In its settings, enter the **master's IP and port** (and its role:
   worker, gateway or storage).
3. Start it. It connects to the master, and that's it: no join code,
   allowlist or approval step. This relies on the machine being on the
   private cluster network behind the firewall (see Security), since the
   master isn't reachable from anywhere else.
4. The master sets it up automatically:
   - issues its certificate for its role,
   - sends it the configs, Paper settings, plugins and world seed,
   - reads its hardware (CPU cores, RAM, disk, network, x86 or ARM) and sets
     a starting capacity weight, which the owner can change in the GUI.
5. It appears in the GUI as ready, and the watchdog starts tracking its
   replies.
6. The master eases it in:
   - **Worker:** starts with a few regions and gets more as it proves
     healthy.
   - **Gateway:** added to the front door list (and DNS, if automatic).
   - **Storage:** some regions' primaries or copies are moved onto it
     gradually.

**Removing a machine**
1. Run a **remove command** for that machine from the master's GUI or console.
2. The master **offloads everything** from it to the other machines, using
   the normal scheduled changes:
   - **Worker:** its regions are moved to other workers, and its players are
     handed over like a border crossing.
   - **Gateway:** it stops taking new players, and its players are moved to
     other gateways.
   - **Storage:** its regions' primaries and copies are moved to other
     storage machines. This takes longest, since the data has to be copied.
3. The GUI shows progress, then marks the machine **safe to shut down**.
4. Shut it down. The master revokes its certificate.
- A machine shut down **without** running the remove command is treated
  like a failure: the watchdog triggers and its regions are reassigned.

**Note:** because any machine that can reach the master's port can join,
the firewall and private network are what keep unknown machines out. An
optional approval step could be added later as a setting if needed.

## Logs (Decided)

- Each worker stores its **own logs on its own storage**. The master,
  gateways and storage machines also keep their own logs locally.
- Log lines include the time, machine and any region or player involved, so
  a problem can be traced across machines.
- The GUI can fetch logs from any machine to show them in one place.

## Future items

- **Updates without downtime:** updating CrossCurrent or Minecraft across a
  cluster (for example, draining and updating one worker at a time).
- **Bedrock players:** for example with Geyser on the gateways.

## Network and hardware (Recommended)

Fast wired links between the gateway, master, workers and chunk journal are
recommended, not required, so smaller servers can still run on normal
gigabit. Latency matters more than raw speed.

**What crosses the network**
- **Gateway and workers:** every player's packets. Light per player but
  constant, and any delay here adds to players' ping.
- **Workers and chunk journal:** constant chunk saves, plus bursts when a
  region moves and all of its chunks are loaded. The heaviest
  traffic.
- **Master and everything else:** replies and lease messages. Very small.

**Tiers**
- **Testing (R715):** VMs talk through the host's virtual switch, which is
  already very fast. No network cards needed.
- **Minimum:** wired 1 Gb Ethernet. Never Wi-Fi between cluster machines.
- **Recommended for large servers:** 10 Gb SFP+ cards in PCIe slots (used
  cards such as Mellanox ConnectX-3 or Intel X520 are inexpensive).
  - Same rack, short runs: DAC (direct-attach copper) cables, cheaper than
    fiber and just as fast over a few meters.
  - Longer runs or between rooms: fiber with SFP+ modules.
- **Storage:** the machine holding the chunk journal gains the most from a
  fast link and fast disks (SSDs).

Fast internal links can't fix players' own internet connection. They only
make sure CrossCurrent doesn't add lag of its own.

## Operating systems (Decided)

CrossCurrent runs on Java, so it stays **cross-platform**: no Windows-only or
Linux-only code, and it's tested on more than one OS now and then. Server
owners can pick whichever OS they prefer.

- **Testing: Windows Server**, used for development testing because it's
  easier to work with (desktop over Remote Desktop, built-in Hyper-V for
  worker VMs).
- **Final releases: Windows Server and Linux** (Ubuntu Server LTS or Debian).
  Both are supported and tested before each release. Linux is lighter on RAM
  per VM and the usual choice for game servers.
- **Development: macOS** on the Mac with Claude Code, plus the master GUI app.
- **macOS as a server OS** is also allowed, for clusters built from Mac minis
  (current Apple Silicon Macs don't run Linux well). Each one runs headless,
  starts CrossCurrent at boot and never sleeps.
  Hackintosh is not supported (macOS Tahoe is the last release for Intel).

**CPU architectures: x86 and ARM**
- CrossCurrent runs on both **x86** and **ARM** (Java is the same on both),
  and a cluster can **mix** them. Capacity weights handle speed differences.
- ARM suits CrossCurrent well. ARM servers (for example Ampere, AWS Graviton
  or Hetzner ARM) have many cores and use little power. A single Minecraft
  server leans on one main thread, but CrossCurrent gives every worker its
  own main thread, so many cores running many small workers plays to its
  strengths.
- Watch for:
  - **Single-core speed:** typical ARM server cores are slower than modern
    x86 cores. Give each ARM worker fewer regions, and benchmark.
  - **Plugins with native code:** a few plugins ship x86-only native code
    and won't run on ARM until their authors add ARM builds.
  - **OS:** ARM servers mean Linux in practice, since Windows Server for ARM
    isn't generally available to install.
- **Development on the Mac (M4 Pro):** Java and builds run natively. The Mac
  can run ARM VMs only (Parallels or UTM): ARM Linux and Windows 11 on ARM
  (not Windows Server) are both useful for catching OS-specific bugs early,
  including Windows file locking. Multi-machine testing happens on the R715.
- Test on an ARM Linux VM regularly, not just before releases.

**Windows notes**
- **File locking:** Windows can block one program from reading a file
  another program has open. The chunk journal and compactor must open
  files in **shared mode** so workers can append while the compactor reads.
- **Updates:** set maintenance hours so Windows Update doesn't restart
  workers unexpectedly. Drain a worker (move its regions away) before it
  restarts.
- **RAM:** each Windows VM uses a few GB on its own. **Server Core** (no
  desktop) uses much less and suits worker VMs; keep the full desktop for
  the master machine.
- **Licensing:** the 180-day evaluation is enough for testing; a real cluster
  needs licenses.
- **R715 check:** Windows Server 2025 requires SSE4.2 and POPCNT. Opteron
  6200/6300 CPUs have these; older Opteron 6100 CPUs lack SSE4.2, so they'd
  need Windows Server 2022 instead. Check which CPUs the R715 has first.

## Master GUI and console (GUI in beta, console planned)

A beta of the GUI is in [`gui/`](../gui) and on the [releases page](https://github.com/Benny027/CrossCurrent/releases). It runs on
made-up data from a simulator until there is a real master. This section
describes the full plan, so some of it isn't in the beta yet.

> **Who it's for:** the GUI and console are for server owners and managers
> running a CrossCurrent cluster, not for players. Players never see them.

The master gets both a graphical window and a text console. They share the
same commands, so anything you can do in one you can do in the other.

**GUI window**
- Styled like the Paper/vanilla server window: stat graphs at the top, a log
  in the middle and a command box at the bottom, with the same look and feel.
- **Machine stats for every machine:** CPU, RAM, disk and network for each
  computer or VM in the cluster (master, gateway and every worker), each with
  small live graphs. A machine that stops reporting is shown as offline.
- **Worker stats:** for each worker, TPS/MSPT, player count, Java heap use,
  how many region leases it holds, and a count of those leases by status
  (healthy, renewing or moving, expired), since each region's lease has its
  own state.
- No region map; the workers table shows how many regions each one holds.
- **Watchdog (per machine):** a timer for each machine showing how long
  since it last replied, filling up toward the timeout (for example 10s).
  If it hits the timeout, the watchdog triggers: every region lease held by
  workers on that machine is reassigned right away (without waiting for the
  leases to run out), a thread dump is saved if the machine is frozen rather
  than gone, and it can be restarted.
- **Trigger history:** a list of past watchdog triggers with the time, the
  machine and what happened (no reply, frozen).
- **Player list:** every connected player, which worker they're on and their
  ping (green under 80 ms, orange under 150 ms, red above), with the average
  ping of all players in the title.

**Commands with highlighting and autofill**
- Typing a `/command` shows suggestions and colors each part as you type,
  the same way the in-game chat box does.
- Built on **Brigadier**, Mojang's open-source command library (MIT license)
  that Minecraft itself uses. Define each command once, and Brigadier gives
  parsing, suggestions and highlighting in both the GUI and the console.
- In the terminal console, tab completion and colors use **JLine**, which
  Paper's console also relies on.

**Example states** (mockups; names and numbers are examples)

Healthy: every lease renews quietly, with the odd region renewing or being
unloaded.

![Master GUI, healthy](images/gui-healthy.svg)

A worker slowing down: Worker B goes over its MSPT limit, signals that it's
overloaded, and the master moves its most expensive regions to other
workers one at a time. Several of its leases show as moving.

![Master GUI, worker slowing down](images/gui-slowing-down.svg)

A machine failing: vm-worker-d stops replying, its watchdog
triggers at 10s, all of its leases expire and the master starts handing its
regions to the other workers.

![Master GUI, machine failure](images/gui-machine-failure.svg)

**Where the GUI runs (Decided)**
- The GUI is its own app that connects to the master over the network. It
  can run **on a separate device** (for example the Mac) or **on the master
  machine itself**, where it simply connects locally.
- **Using the GUI that runs on the master from somewhere else:** connect to
  the master machine with **Remote Desktop** and use the GUI there. This
  needs a master OS with a desktop (for example Windows Server with the
  desktop experience). Like the GUI port, Remote Desktop should only be
  reachable on the local network or over a VPN.
- Without a screen or Remote Desktop, the text console works on its own.
- The GUI connection requires a **login** and is **encrypted**, and the
  master's GUI port should only be reachable on the local network or over a
  VPN, never open to the internet.
- More than one GUI can be connected at once (for example, two staff
  members).

**Open questions**
- Which commands to start with (for example: list workers, move a region,
  drain a worker before shutdown, show lease status).

## Built-in backups (Future)

Planned for after the core system works. Goal: CrossCurrent handles its own
backups, so servers don't need a separate backup mod.

**Worker local journals**
- When a worker saves a chunk, it writes the entry to the shared journal and
  to a small local journal on its own disk (same data, same version number).
- Workers keep only the entries made since the last snapshot, so the local
  copy stays small.
- The same local copy doubles as a cache for faster reloads when a worker
  gets a region back.

**Scheduled snapshots**
- The compactor takes regular snapshots of the world files (for example,
  every few hours).
- Snapshots are sent to **different hardware**: another machine, a NAS or
  cloud storage.

**Restoring**
1. Restore the latest snapshot.
2. Collect the local journals from every worker.
3. For each chunk, keep the entry with the highest version number.
4. Run the compactor to rebuild the world files.

**Limits to remember**
- Worker local journals only cover regions they touched since the last
  snapshot, so snapshots are still needed for the full world.
- Local journals only protect against storage failure when workers are on
  separate physical machines. On a single host (like the R715 test setup),
  the off-machine snapshot is the real protection.

## Testing

- Development machine: Mac (Claude Code).
- Test workers and master: VMs on the Dell R715.
- Crash tests: bots walk around and build while worker VMs are killed at
  random; afterwards, check the compacted world for lost or corrupted chunks.
- Tests must cover: killing a worker mid-save, freezing a worker past its
  lease, and moving a region while players build in it.
