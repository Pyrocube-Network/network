# Usage guide

Every feature also has a complete, tested example in [EXAMPLES.md](EXAMPLES.md).

This is the library. **A server does not use it directly**: it uses the worlds api in `core:api`
(`PyroServer.openWorld`, `Worlds`), which is built on it, see [../api/WORLDS.md](../api/WORLDS.md).

## 1. Minestom loader

```java
PumpChunkLoader loader = new PumpChunkLoader(world, dimensionKey);                 // defaults
// Hand the loader to the constructor of the instance. Minestom calls loadInstance (which restores
// the level data) only from there; instance.setChunkLoader(loader) would skip it.
InstanceContainer instance = MinecraftServer.getInstanceManager()
        .createInstanceContainer(DimensionType.OVERWORLD, loader);

PumpChunkLoader custom = new PumpChunkLoader(world, dimensionKey, PumpLoaderOptions.defaults()
        .withStorage(PumpOptions.defaults().withCompressionLevel(6))
        .withDataVersionPolicy(DataVersionPolicy.REJECT)
        .withCorruptChunkPolicy(CorruptChunkPolicy.REGENERATE)
        .withMinimumStatus(ChunkStatus.FULL)
        .withHooks(myHooks)
        .withEntities(myEntities)                                                  // section "Entities"
        .withSaveOnUnload(true)                                                    // default: save chunks Minestom unloads
        .withSkipUnchanged(true)                                                   // default: autosave only what changed
        .withMigrator(null));                                                      // see OPERATIONS.md, "Moving a world"
```

`PumpChunkLoader.forRegionDirectory(dir)` uses a directory of `r.X.Z.pump` files directly instead
of the `dimensions/<ns>/<value>/region` layout.

### What a save does

`MinestomChunkMapper.toPump(chunk)` takes the chunk's write lock for the copy only (Minestom's lazy
light and heightmap evaluation mutate internal state) and produces an immutable `PumpChunk`:

| Chunk part | Stored as |
|---|---|
| block palette | §5.3.2 section modes (uniform / indexed / dense), global state ids |
| biome palette | §5.3.3 biome cells, ids of the instance's biome registry |
| sky and block light | §5.3.4 nibble arrays; `LIGHT_CORRECT` only if every section has both and none needs a recompute |
| world surface and motion blocking heightmaps | §5.2, omitted for dimensions taller than 511 blocks |
| blocks with a handler or NBT | block entities (§5.5); `id` is the handler key, else the block entity type, else the block name |
| chunk tags (`chunk.tagHandler()`) | custom data (§5.6); the `InhabitedTime` tag is lifted into the header field |
| world age | custom data key `LastUpdate` (Anvil's name); file metadata, not restored as a chunk tag on load |
| status | always `Full` |

Compression, checksumming and the file commit happen after the lock is released.

### Loading

`loadChunk` reads, validates and decodes the chunk, then applies it to a chunk made by the
instance's chunk supplier. Problems are handled by policy:

| Situation | Behaviour |
|---|---|
| chunk absent | `null`, Minestom generates it |
| status below `minimumStatus` (default `FULL`) | `null`, the generator completes it |
| data version differs | with a `ChunkMigrator` it is upgraded while loading (a failure throws, never regenerates); otherwise `DataVersionPolicy.REJECT` (default) throws, `ACCEPT` loads anyway |
| chunk violates the format (checksum, indices, limits…) | `CorruptChunkPolicy.REGENERATE` (default) reports to Minestom's exception manager and returns `null`; `FAIL` throws and keeps the bytes for recovery |
| block state id unknown to this server | treated as corruption |
| I/O error | `UncheckedIOException` — never silently regenerated |
| biome id not in the registry | replaced by plains |

### Saving many chunks

`saveChunks(Collection<Chunk>)` (called by `Instance#saveChunksToStorage`) snapshots all chunks in
parallel, compresses them in parallel and commits each region once. `saveChunk(chunk)` pays two
flush barriers for a single chunk (about 3 000 chunks/s on the test machine against about
17 000 for the batched path), so prefer batches. Chunks that are exactly what is stored are left out of a batch (`skipUnchanged`,
on by default), and a chunk is saved when Minestom unloads it (`saveOnUnload`, on by default); both
are explained, with their limits, in [OPERATIONS.md](OPERATIONS.md#1-saving-only-what-is-needed).

### Level data

The loader also persists the instance itself, the `level.dat` equivalent: world age, hashed seed,
every world clock, weather, world border and the instance's tags, in `level.pdat` next to the
`region` directory. Format and guarantees are in [LEVEL.md](LEVEL.md).

```java
instance.saveInstance().join();            // level.pdat (atomic, previous version kept as level.pdat_old)
loader.saveInstanceAsync(instance);        // CompletableFuture<Void>, for code that only holds the loader
LevelData level = loader.levelStore().readLevel();   // null if the world was never saved
```

* `loadInstance` runs from the instance constructor, once; a world without `level.pdat` is left
  untouched and no file is created.
* A save keeps the fields an instance does not own (name, seed, spawn, creation time, extension keys).
* A damaged level falls back to the backup. If that is damaged too, `CorruptChunkPolicy` decides:
  `REGENERATE` starts with the instance defaults and reports the error, `FAIL` throws.
* The first save takes `session.lock`, so a second server writing the same world is refused.

### Hooks

```java
PumpChunkHooks hooks = new PumpChunkHooks() {
    public void afterLoad(Chunk chunk, PumpChunk data) {
        data.blockTicks().forEach(t -> myTickScheduler.restore(chunk, t));
    }
    public PumpChunk beforeSave(Chunk chunk, PumpChunk data) {
        return data.toBuilder().blockTick(new ScheduledTick(x, y, z, delay, 0, blockId)).build();
    }
};
```

Hooks run on the loading or saving thread, outside the chunk locks, and must be thread-safe.

### Custom blocks and entities

Machines and other custom blocks need nothing but a registered `BlockHandler`: the block's handler key
and NBT are stored with the chunk. Custom mobs and NPCs are stored when an `EntityCodec` describes
them:

```java
PumpEntities entities = new PumpEntities().register(new BankerCodec());   // before any chunk loads
PumpChunkLoader loader = new PumpChunkLoader(world, dimensionKey,
        PumpLoaderOptions.defaults().withEntities(entities));
```

Entities are written with every chunk save, spawned again when the chunk loads, and an entity whose
codec is missing stays in the file untouched. A chunk is saved when it unloads, entities included. The codec contract, the
rules for machine state, failure behaviour and limits are in [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md).

### Upkeep

* **Verify, compact:** `./gradlew :core:internal:verifyWorld -Pmode=verify -Pdir=<dimension dir>`; see
  [OPERATIONS.md](OPERATIONS.md#2-checking-and-compacting-verify-and-compact).
* **Backup while running:** `loader.backupTo(Path)` / `backupToAsync` copy the regions and the level
  files into a new directory, each file as one consistent state.
* **Newer Minestom:** `StateTable.read(file).migrator(biomeIds, UnknownBlockPolicy.FAIL)` in
  `withMigrator`, see [OPERATIONS.md](OPERATIONS.md#4-moving-a-world-to-a-newer-minestom).
* **Players:** `PlayerDataStore.open(world)` keeps one compound per UUID, see below.

### Lifecycle

Shutdown, in this order:

```java
instance.saveInstance().join();            // the level
instance.saveChunksToStorage().join();     // the chunks, one commit per region
loader.close();                            // waits for running saves, releases files and locks
```

`close()` is safe to call while other threads are still saving or loading: it stops accepting new
calls (they fail with a `PumpException`), waits for the running ones (at most
`PumpOptions.closeTimeout()`, default 30 s) and then closes the files. Calling it twice is harmless.
With the default strict durability everything committed earlier is already on stable storage.

## 2. `PumpStorage`

The thread-safe chunk store behind the loader, usable on its own.

```java
PumpOptions options = PumpOptions.defaults()
        .withCompressionLevel(3)          // zstd level
        .withMaxOpenRegions(64)           // LRU of open file descriptors
        .withDurability(Durability.STRICT)
        .withParallelism(16)              // concurrent encode/decode/commit tasks
        .withExecutor(null)               // null = internal virtual-thread executor
        .withReadOnly(false)
        .withCloseTimeout(Duration.ofSeconds(30));   // how long close() waits for running operations

try (PumpStorage s = PumpStorage.open(regionDirectory, options)) {
    s.write(chunk);                                   // one chunk, two flush barriers
    s.writeAll(chunks);                               // parallel, one commit per region
    PumpChunk c = s.read(x, z);                       // null if absent
    List<PumpChunk> cs = s.readAll(positions);        // parallel, null for absent
    s.delete(x, z);
    s.deleteAll(positions);                           // parallel, one commit per touched region
    CompletableFuture<PumpChunk> f = s.readAsync(x, z);   // twins: readAllAsync, existsAsync, writeAsync,
                                                          // writeAllAsync, deleteAsync, deleteAllAsync,
                                                          // flushAsync, closeAsync
    s.regions(); s.chunksIn(new RegionPos(0, 0));
    s.stats();                                        // counters, compression ratio
}
```

* `read` validates everything: frame size limits, Zstandard, XXH64, `PCHK` structure and the slot
  position. Failures are `PumpCorruptException` (`PumpLimitException` for resource bounds), the
  message names the chunk and region file.
* `PumpStorage` never loses unknown data: `PumpChunk` carries custom data, ticks and the third
  heightmap, so read → write round trips are lossless.
* Every method may be called from any thread. `close()` waits for running operations and makes later
  ones fail with a `PumpException`, see [ARCHITECTURE.md](ARCHITECTURE.md#concurrency-design).

### Durability

| Mode | Behaviour |
|---|---|
| `STRICT` (default) | both flush barriers of §6.2 on every commit; the only conforming mode for a live world |
| `DEFERRED` | no barriers until `flush()`/`close()`; write ordering is unchanged but a crash can lose recent commits or leave a region unreadable. For restartable bulk jobs such as conversion. |

### The chunk model

`PumpChunk` is an immutable record of everything in a `PCHK` payload; use `PumpChunk.builder(x, z)`
or `chunk.toBuilder()`. Block states and biomes are `BlockStates` / `Biomes` (a single id or an
array in `Y, Z, X` order); the codec picks the compact on-disk mode. Heightmaps are `short[256]`
with element `x + z * 16`.

## 3. Anvil conversion

```java
AnvilTranscoder transcoder = new AnvilTranscoder(
        BiomeIds.of(instance.registries().biome()), UnknownBlockPolicy.FAIL);
WorldConverter converter = new WorldConverter(transcoder, PumpOptions.defaults());

ConversionReport report = converter.anvilToPump(anvilRegionDir, pumpRegionDir);
converter.pumpToAnvil(pumpRegionDir, anvilRegionDir);
```

Regions are processed one after another (memory stays proportional to one region); inside a region
reading, parsing, transcoding and compressing run in parallel. Failures of single chunks (unknown
block, malformed NBT, a chunk stored in the wrong slot) are collected in the `ConversionReport`
and do not stop the run; the exit code of the CLI is 1 if anything failed. PUMP output is written
with deferred durability and flushed once at the end: an interrupted conversion must be restarted.

Mapping (Appendix B) in short: `Name` + `Properties` ⇄ state id, biome names ⇄ ids through
`BiomeIds`, `BlockLight`/`SkyLight` copied, heightmaps repacked, block entities copied, everything
Anvil stores that PCHK has no field for goes to the custom data and is merged back on the way out.
Tick targets use `Block#id()` for block ticks and 0 empty / 1 flowing water / 2 water /
3 flowing lava / 4 lava for fluid ticks. Statuses `noise`, `surface`, `carvers` and
`liquid_carvers` all become `Terrain` (and `Terrain` returns as `noise`).

**Entity and point-of-interest regions.** Vanilla keeps entities in `entities/r.X.Z.mca` and villager
points of interest in `poi/r.X.Z.mca`, next to `region/`. PUMP has no storage for either, so the
converter carries them inside the chunk: the chunk's entry of each file is stored unchanged in its
custom data (§5.6) under `anvil:entities` and `anvil:poi`. `anvil-to-pump` looks for sibling
`entities/` and `poi/` directories of the source directory by itself, `pump-to-anvil` writes them
back next to the target directory and keeps the two keys out of the terrain chunks. Notes:

* Entries without content (no entities, no point of interest) are dropped, vanilla treats them as absent.
* An entry whose chunk is missing from the terrain region, and a sidecar region with no terrain region
  of the same coordinates, cannot be attached to anything. They are counted in `warnings`.
* An entry that cannot be parsed is reported as a failure (exit code 1) but its chunk is still converted.
* Minestom itself does not read entities or points of interest. A `PumpChunkLoader` keeps the two keys
  as chunk tags, so they survive a load and save cycle, but they only become useful again after
  converting back to Anvil for a vanilla server.
* The data version stored in each entry is kept as is, it is not upgraded.

**Level file.** `world/level.dat` ⇄ `<dimension>/level.pdat` is converted with the regions: both sit in
the parent of the region directory, so pointing the CLI at `world/region` and
`<out>/dimensions/minecraft/overworld/region` converts the level too (`--no-level` skips it, a missing
file is noted and skipped). The whole vanilla `Data` compound is kept in the PUMP level and written
back, so nothing is lost. From code: `LevelConverter.anvilToPump(anvilWorld, pumpWorld, options)` and
`pumpToAnvil`. Details and the field mapping: [LEVEL.md](LEVEL.md#8-converting-leveldat),
[ANVIL_PARITY.md](ANVIL_PARITY.md).

Not supported: LZ4-compressed Anvil chunks, and writing Anvil chunks that exceed 255 sectors
(reading external `.mcc` files works).

CLI: `./gradlew :core:internal:convertWorld -Pmode=anvil-to-pump|pump-to-anvil -Psource=<dir> -Ptarget=<dir>
[-PextraArgs="--level=6 --threads=8 --unknown-blocks=air --no-level"]`.

## 4. `PumpDataStore`: any other persistent state

The store behind `level.pdat`, usable for your own data (maps, raids, player data, ...). Each name is
one compound, replaced atomically with the previous version kept as a backup.

```java
try (PumpDataStore store = PumpDataStore.open(worldDirectory.resolve("data"))) {
    store.write("raids", tag);                         // data/raids.pdat, data/raids.pdat_old
    CompoundBinaryTag raids = store.read("raids");     // null if absent, backup if damaged
    store.names();                                     // ["raids", ...]
    store.delete("raids");                             // also removes the backup
    store.writeAsync("map_3", tag);                    // CompletableFuture<Void>
    store.writeLevel(levelData);                       // the same, for LevelData under the name "level"
    store.update("raids", t -> t.putInt("n", t.getInt("n") + 1));   // atomic read-modify-write of one name
    store.backupTo(Path.of("backup/data"));            // consistent copy while it is in use
}
```

`update` holds the lock of the name for the whole read, change and write, so two threads updating the
same name never lose one another's change (the value returned is what was stored, an empty compound
is passed if the name does not exist yet).

**Players.** `PlayerDataStore` is the same store with UUID keys, in `<world>/playerdata/<uuid>.pdat`:

```java
try (PlayerDataStore players = PlayerDataStore.open(worldDirectory)) {
    CompoundBinaryTag saved = players.load(uuid);                  // null for a new player
    players.update(uuid, tag -> tag.putInt("kills", tag.getInt("kills") + 1));
    players.save(uuid, data); players.delete(uuid); players.players();
}
```

What goes in the compound is up to the server; see [OPERATIONS.md](OPERATIONS.md#5-player-data).

Names are `[A-Za-z0-9][A-Za-z0-9_.-]{0,127}`. Writers of the same name are serialized, readers never
wait, a second process writing the same directory is refused (`session.lock`). A read-only store
(`PumpOptions.withReadOnly(true)`) can inspect a live world. See [LEVEL.md](LEVEL.md).

## 5. Custom executors and virtual threads

The default executor is one virtual thread per task, which suits the blocking positional file I/O.
A custom executor is used for the parallel stages only; it is never shut down by the storage. The
`*Async` methods run the whole operation on their own virtual thread and wait for the stage tasks,
so a small fixed pool as stage executor cannot deadlock them.
