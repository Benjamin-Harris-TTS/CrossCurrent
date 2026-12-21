# Beige

**Dynamic multi-server scaling for Minecraft**

Multi-server dynamic scaling for Minecraft. Spreads chunk/region load across multiple servers for higher player counts and smoother gameplay. Built for PaperMC, more loaders planned for the future.

Clean, neutral, and in the background: Beige just works.

## Layout

| Folder | What it is |
|---|---|
| `core/` | Shared chunk/region logic, no loader code |
| `protocol/` | Messages between the master, workers and gateway |
| `master/` | Assigns regions to worker servers based on load |
| `gateway/` | The proxy players connect to |
| `platforms/paper/` | The PaperMC worker |
| `docs/` | Design docs, starting with [architecture.md](docs/architecture.md) |

## Status

Early planning. See [docs/architecture.md](docs/architecture.md).

## License

GPLv3. See [LICENSE](LICENSE).
