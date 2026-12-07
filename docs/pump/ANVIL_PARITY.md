# Anvil feature parity

What an Anvil world stores or does, and where each of it lives in a PUMP world handled by
`net.pyrocube.core.internal.pump`. The goal is that nothing a server needs is missing, not that the files look alike.
Statuses:

* **Covered**: PUMP has an equivalent that does at least the same.
* **Covered differently**: the need is met by a different mechanism; the row says how.
* **Not covered**: not provided, with the reason and the way around it.

## Storage container

| Anvil | PUMP | Status |
|---|---|---|
| `r.X.Z.mca`, 32 × 32 chunks per file | `r.X.Z.pump`, same grid | Covered |
| 4 KiB sectors, 8 KiB header | 256 byte sectors, 33 sector header; a small chunk wastes about 16 times less padding | Covered |
| chunk compression: zlib, gzip, none, LZ4 | Zstandard only | Covered differently. The converter reads zlib and gzip chunks; LZ4 and uncompressed chunks are not imported |
| no integrity check: damage is only noticed if parsing happens to fail | XXH64 of every chunk, verified on read | Covered (better) |
| in-place rewrite, a crash can tear the file | copy on write with two flush barriers, a crash leaves the old or the new chunk | Covered (better), see [ARCHITECTURE.md](ARCHITECTURE.md#why-a-crash-is-safe) |
| chunks above 1020 KiB go to an external `c.X.Z.mcc` file | frames up to 64 MiB inside the region, no external files | Covered differently. The converter reads `.mcc`; it does not write Anvil chunks above 255 sectors |
| second table: last modified time of each chunk (epoch seconds) | none; `LastUpdate` in the chunk's custom data is the world age of the last save that **changed** the chunk (unchanged chunks are not rewritten) | Covered differently: game ticks, not wall-clock time. Keep wall-clock timestamps in the chunk's custom data through a `PumpChunkHooks.beforeSave` hook if you need them |
| no locking, relies on `session.lock` | OS lock per writable region file, plus `session.lock` for the level and data files | Covered (better) |
| single IO worker thread | thread-safe storage: optimistic lock-free reads, parallel encode and commit, async API, graceful `close()` | Covered (better), see [ARCHITECTURE.md](ARCHITECTURE.md#concurrency-design) |

## Chunk content

| Anvil chunk NBT | PUMP | Status |
|---|---|---|
| `DataVersion` | `data_version`; the loader refuses other versions (`DataVersionPolicy`) | Covered. There is no automatic upgrade, see below |
| `xPos`, `zPos`, `yPos` | `x`, `z`, `min_section_y` | Covered |
| `Status` | `status` 0 to 9 (`noise`, `surface`, `carvers`, `liquid_carvers` map to `Terrain`) | Covered; `minimumStatus` regenerates partial chunks |
| `InhabitedTime` | `inhabited_time` header field | Covered |
| `LastUpdate` | custom data key `LastUpdate`, stamped with the world age by every save of the Minestom loader, preserved by the converter | Covered |
| `isLightOn`, `BlockLight`, `SkyLight` | `LIGHT_CORRECT` flag and per section nibble arrays | Covered |
| `sections[].block_states` (palette by name and properties, bit packed) | block state ids, three section modes | Covered differently: ids are version bound, the converter maps names and properties |
| `sections[].biomes` (palette by name) | biome ids, two section modes | Covered differently: ids come from the biome registry of the running server |
| `Heightmaps`: `WORLD_SURFACE`, `MOTION_BLOCKING`, `MOTION_BLOCKING_NO_LEAVES` | the same three, same word layout as Minecraft | Covered |
| other heightmaps (`OCEAN_FLOOR`, `WORLD_SURFACE_WG`, ...) | custom data key `Heightmaps` | Covered (preserved on conversion, not interpreted) |
| `block_entities` | block entity list, nameless NBT; custom blocks (machines) are block entities whose `id` is the handler key | Covered, see [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md#1-custom-blocks) |
| `block_ticks`, `fluid_ticks` | the two tick arrays | Covered. Minestom has no scheduled ticks, supply them with `PumpChunkHooks` |
| `structures`, `CarvingMasks`, `PostProcessing`, `blending_data`, `UpgradeData`, mod tags | custom data (spec §5.6, appendix B) | Covered (preserved on conversion, not interpreted) |
| `entities/r.X.Z.mca` (one entry per chunk) | custom data key `anvil:entities` for converted vanilla entities; `pump:entities` for the entities the server persists itself | Covered differently: the first is preserved and written back by `pump-to-anvil` but not spawned; the second is spawned by `PumpEntities` for every kind that has an `EntityCodec`, see [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md). Vanilla mobs are not converted into codec entities |
| `poi/r.X.Z.mca` | custom data key `anvil:poi` | Covered differently, same as entities |

## World state

| Anvil | PUMP | Status |
|---|---|---|
| `level.dat` (gzip NBT, `Data` compound) | `level.pdat` (`PDAT`, Zstandard, checksummed), `LevelData`: name, seeds, creation and last played time, world age, clocks, weather, border, spawn, instance tags, free extension keys | Covered, see [LEVEL.md](LEVEL.md) |
| `level.dat_old` | `level.pdat_old`, the previous version, used automatically when `level.pdat` is missing or damaged | Covered |
| `level.dat` replaced through `level.dat_new` and renames | the same scheme (`.tmp`, backup rename, rename), plus an explicit flush of the file and of the directory | Covered |
| `session.lock` | OS `FileLock` on `session.lock`, released by the system when the process dies, taken by the first write; also refuses a second writer in the same JVM | Covered |
| level fields PUMP has no model for (game rules, difficulty, data packs, version info, ...) | the whole vanilla `Data` compound travels in `extra["anvil:level_dat"]` and is restored by `pump-to-anvil` | Covered for conversion. A Minestom server has no game rules to persist |
| `data/*.dat`: maps, raids, scoreboard, command storage, `idcounts` | `PumpDataStore`, any number of named compounds `<name>.pdat` with the same atomic write and backup | Covered by the API. Not converted automatically, and no model for their content |
| `playerdata/<uuid>.dat` | `PlayerDataStore`: `<world>/playerdata/<uuid>.pdat`, `load`, `save`, atomic `update`, `delete`, `players`, async twins, `backupTo` | Covered by the API. Minestom has no player persistence, the server decides what to store ([OPERATIONS.md](OPERATIONS.md#5-player-data)) |
| `stats/*.json`, `advancements/*.json` | none | Not covered: application data, not world storage |
| `datapacks/` | none | Not covered: Minestom does not load data packs |
| dimension folders `DIM-1`, `DIM1`, `dimensions/<ns>/<value>` | `dimensions/<namespace>/<value>/` per dimension key | Covered (the current vanilla layout; legacy folders are the converter's business: point it at the region directory) |

## Behavior

| Anvil / vanilla | PUMP | Status |
|---|---|---|
| DataFixerUpper upgrades old chunks while loading | `ChunkMigrator` with a `StateTable` dumped on the old version: block states, biomes and tick targets are remapped by name while the chunk loads; without a migrator the loader rejects or accepts by policy | Covered differently, for ids only. The NBT of block entities, entities and custom data is not upgraded (your codecs and hooks can), see [OPERATIONS.md](OPERATIONS.md#4-moving-a-world-to-a-newer-minestom). Converting through Anvil with a version that upgrades also works |
| chunks are saved when they unload | `saveOnUnload`, on by default; snapshot taken before Minestom removes the entities, write asynchronous | Covered |
| autosave rewrites every loaded chunk | chunks that equal what is stored are skipped (`skipUnchanged`) | Covered (better) |
| `region-fixer` style tools | `verify` and `compact` (CLI and API) | Covered; `verify` reports, `compact --drop-damaged` removes damaged chunks so they regenerate |
| copying a world needs the server stopped or luck | `loader.backupTo(dir)` copies each region as one consistent state while the server runs | Covered, per file (not one instant for the whole world) |
| no defined behavior for a damaged chunk | `CorruptChunkPolicy`: `REGENERATE` (reported, default) or `FAIL`; the damaged slot can be overwritten | Covered (better) |
| `level.dat_old` is the backup of the previous version | falls back to it automatically with a warning, then the policy above if no usable backup exists | Covered |
| autosave from the server tick | `instance.saveInstance()` and `saveChunksToStorage()` are asynchronous, call them from a repeating task; `saveInstanceAsync` for code that holds only the loader | Covered |
| save on shutdown | `saveInstance`, `saveChunksToStorage`, then `loader.close()`, which waits for running operations | Covered |

## What was added to reach this

Revision of the original chunk-only implementation:

* `level.pdat` and `PumpDataStore` (named compounds, atomic, backed up, checksummed, locked), the
  `level.dat` equivalent, and the `loadInstance` / `saveInstance` hooks of Minestom's `ChunkLoader`.
* `LastUpdate` on every saved chunk.
* `level.dat` ⇄ `level.pdat` in the converter and the CLI (`--no-level` to skip it).
* Thread-safe lifecycle: `close()` waits for running operations, and every blocking method of
  `PumpStorage`, `PumpDataStore` and the loader has an asynchronous twin; `PumpStorage.deleteAll`
  removes many chunks with one commit per region.
* Custom blocks and persisted entities: `PumpEntities`, `EntityCodec`, the `pump:entities` record
  format, documented in [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md).
* Upkeep: save on unload, skipping unchanged chunks, `verify`/`compact`, hot backup, data version
  migration with `StateTable`, `PlayerDataStore`, atomic `PumpDataStore.update`; see
  [OPERATIONS.md](OPERATIONS.md).
* A fix to the on-disk heightmap layout (now Minecraft's, see [SPEC_COMPLIANCE.md](SPEC_COMPLIANCE.md#heightmap-layout)).
