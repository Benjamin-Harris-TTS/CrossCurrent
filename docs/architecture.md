# CrossCurrent architecture

Status: draft. Sections marked **Open** still need a decision.

## Goal

CrossCurrent lets one Minecraft world run across several servers, so large servers can
hold more players with better performance. PaperMC is the first target, and
the design should allow other Java loaders later.

## Pieces

| Piece | Job |
|---|---|
| Gateway | The only address players connect to. Holds each player's connection and routes it to the right worker. Custom-built, not Velocity. |
| Master | Decides which worker owns which region, and moves regions based on load. |
| Workers | Game servers (PaperMC first). Each one simulates only the regions it owns. |
| Protocol | The messages between all three. |
| Core | Loader-independent region and ownership logic shared by everything. |

## Decided so far

- A master assigns chunk/region processing to workers dynamically.
- Workers can be different Java server loaders over time; PaperMC first.
- Players connect through our own gateway, not Velocity.
- Aimed at larger public servers, not just small private ones.

## Region ownership (Open)

- Region size: one Minecraft region (32x32 chunks), smaller, or variable?
- What load signal does the master use (tick time, players, entities)?
- When does a region move, and how do we avoid moving it back and forth?

## Crossing a border (Open)

- What happens when a player walks into a region another worker owns?
- How do workers see players, mobs and blocks just across the border?
- How are entities transferred, and who owns one standing on the line?
- Redstone, pistons, explosions and water/lava flowing across a border.

## Gateway handoff (Open)

- How does the gateway move a player between workers without a loading
  screen or disconnect?
- Chat, tab list and scoreboards across all workers.

## Shared world data (Open)

- Where chunks are saved, and how two workers are kept from writing the same
  chunk.
- Player data, inventories, advancements and plugin data that every worker
  needs.

## Failure handling (Open)

- What happens to players and regions if a worker crashes or the master goes
  down?

## Testing setup

- Development machine: Mac (Claude Code).
- Test workers and master: VMs on the Dell R715.
