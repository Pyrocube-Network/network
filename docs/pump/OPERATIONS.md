# Operating a PUMP world

Runnable examples of each task are in [EXAMPLES.md](EXAMPLES.md#3-looking-after-a-world).

Everything here is about keeping a world healthy over time: checking it, shrinking it, copying it
while the server runs, and moving it to a newer Minestom. Day-to-day saving and loading is in
[USAGE.md](USAGE.md).

| Task | Tool | Server running? |
|---|---|---|
| Find damaged chunks or data files | `verify` (CLI, `PumpVerifier.verify`) | best on a stopped world or on a backup |
| Give the disk space of dead chunks back | `compact` (CLI, `PumpVerifier.compact`) | **no**; a region another process has open is skipped |
| Copy the world while it is in use | `PumpChunkLoader.backupTo`, `PumpStorage.backupTo` | yes |
| Use a world written by another Minecraft data version | `StateTable` + `ChunkMigrator` | the migration runs inside the loader |
| Do not lose chunks that Minestom unloads | `saveOnUnload` (on by default) | yes |
| Do not rewrite chunks nobody changed | `skipUnchanged` (on by default) | yes |
| Per player data | `PlayerDataStore` | yes |

## 1. Saving only what is needed

### Saving a chunk when it unloads

Minestom unloads chunks that no player needs and removes their entities. Without more, everything
that happened in such a chunk since the last save is lost. With `saveOnUnload` (default **on**) the
loader listens to `InstanceChunkUnloadEvent`. The event fires before Minestom removes the entities,
so the snapshot, entities included, is complete; only compression and I/O are left for a background
write.

* The snapshot is taken on the thread that unloads the chunk. The write is asynchronous.
* A chunk that is **loaded again right after** its unload waits for that write, so it always sees it.
* `close()` waits for the writes that are still running.
* A read-only storage and a closed loader never write.
* A failed write goes to Minestom's exception manager; the chunk is gone from memory either way.
* Off: `PumpLoaderOptions.defaults().withSaveOnUnload(false)`. Then save explicitly, as before.

The loader attaches its listener to the instance of the first chunk it loads. One loader serves one
instance, as the entity registry does.

### Not rewriting unchanged chunks

An autosave that rewrites thousands of chunks nobody touched wastes CPU, disk and wear. With
`skipUnchanged` (default **on**) a save leaves a chunk out if what would be written is byte for byte
what is stored.

How it is decided, and what that means:

1. The loader remembers, for every chunk it **read or wrote**, the `LastUpdate` it carries on disk.
   Chunks it never read or wrote (a fresh generated chunk, a chunk whose read failed) are always
   written.
2. For such a chunk the new payload is built with the stored `LastUpdate` in place of the current
   world age, encoded, and compared with the stored frame through the length and checksum in its
   header (`PumpStorage.isUnchanged`). Equal: skipped.
3. So `LastUpdate` is **the world age of the last save that changed the chunk**, not of the last
   autosave.

Costs and limits:

* A chunk that did change pays one extra encode (no compression) before it is written. Measured in
  [PERFORMANCE.md](PERFORMANCE.md#skipping-unchanged-chunks).
* The comparison trusts the stored checksum. It does not read the chunk body, so damage inside a
  stored chunk is not noticed by a skipped save. That is why only chunks this process read or wrote
  are eligible: the body was verified when it was read or written. `verify` finds such damage.
* Anything that makes the snapshot differ makes it a change: a block, a tag, an entity that moved or
  whose codec data changed, an unspawned entity record, a migration (the stored copy has another data
  version).
* Off: `withSkipUnchanged(false)` writes everything, as before.

## 2. Checking and compacting: `verify` and `compact`

### verify

Decodes **every** chunk of every region (checksum, structure, limits), every data file
(`level.pdat`, `*.pdat`, and their `_old` backups), and reports what is wrong. It never writes and
takes no lock, so it can be pointed at a world that is in use, but **a live world can report false
problems**: it reads each region's location table once when it opens the file, and a server that
rewrites a chunk meanwhile may reuse the sectors the verifier is about to read. Verify a stopped
world, or, for a live one, verify a backup (section 3), which is a consistent copy.

```
./gradlew :core:internal:verifyWorld -Pmode=verify -Pdir=world/dimensions/minecraft/overworld
./gradlew :core:internal:verifyWorld -Pmode=verify -Pdir=world/dimensions/minecraft/overworld/region -PextraArgs="--threads=8"
```

`<dir>` is a `region` directory or the dimension directory that contains one; with the latter the
data files beside the regions are checked too. Without Gradle:
`java --enable-native-access=ALL-UNNAMED -cp <classpath> net.pyrocube.core.internal.pump.region.PumpVerifyTool verify <dir>`.

Output: a summary line (regions, chunks, data files, bytes, how many bytes `compact` would give
back, duration) and one `problem:` line per finding, with the file and chunk coordinates. Exit code
**0** clean, **1** problems found, **2** usage error.

From code: `PumpVerifier.verify(Path, int parallelism)` returns a `Report` (`clean()`, `problems()`,
...). Regions are verified in parallel.

What a problem means:

| Message mentions | Meaning | What to do |
|---|---|---|
| `chunk x, z: ...` | that chunk is damaged (checksum, structure, limits). On a live world it can also mean the chunk was rewritten during the check: run again | the loader regenerates it (or fails, per `CorruptChunkPolicy`); restore it from a backup, or let it regenerate |
| `header: ...` | the region file itself (signature, table) is damaged | restore the file from a backup |
| `data` | `level.pdat` or another data file is damaged | the loader falls back to the `_old` file; if both are damaged, restore |

### compact

Copy-on-write leaves holes: when a chunk is rewritten larger the old sectors are freed but a hole in
the middle of the file stays until reused. `compact` rewrites a region with every chunk
contiguous, removing the holes and the unused tail, only if that saves space.

```
./gradlew :core:internal:verifyWorld -Pmode=compact -Pdir=world/dimensions/minecraft/overworld
./gradlew :core:internal:verifyWorld -Pmode=compact -Pdir=<dir> -PextraArgs="--drop-damaged"
```

* **Stop the server first.** A region that another process has open for writing is skipped
  (reported as `not compacted: Region file is locked by another writer`), but do not rely on that.
* Per region: every chunk is decoded first; the new file is written beside the original as
  `r.X.Z.pump.compact`, validated by opening it and counting its chunks, and atomically renamed over
  the original. A crash leaves either the old file or the new one; a leftover `.compact` file is
  removed by the next run and never loaded.
* A region with a **damaged chunk is not compacted**: the problem is reported and the file left as
  it is. `--drop-damaged` rewrites it without the damaged chunks (they are listed as `dropped:`),
  which makes them regenerate. Use a backup first.
* A region that would not shrink is left untouched.
* Exit code **0** if every region is fine, **1** if there were problems.

From code: `PumpVerifier.compact(Path, boolean dropDamaged, int parallelism)`.

## 3. Backup while the server runs

```java
BackupReport report = loader.backupTo(Path.of("backups/2026-12-06"));
loader.backupToAsync(target);                  // CompletableFuture<BackupReport>
storage.backupTo(target);                      // regions only, any PumpStorage
dataStore.backupTo(target);                    // PumpDataStore: its *.pdat files
players.backupTo(target);                      // PlayerDataStore
```

`loader.backupTo(dir)` produces `dir/region/r.X.Z.pump` and `dir/level.pdat` (plus any other data
file of the dimension): the same layout as a dimension directory, so
`PumpChunkLoader.forRegionDirectory(dir.resolve("region"))` opens it and `verify` accepts it.

Guarantees, per file, with writers still running:

* **A region file is copied as one consistent state.** The copy holds the region's `commitLock` while
  it streams the bytes, so it sees the header and the sectors of one commit, never a half-applied
  one. A commit of the same region waits for the copy (writes to other regions go on). The copy is
  written as `<name>.partial`, flushed, and renamed; a backup file either exists complete or not at
  all.
* **A data file is copied under the lock of its name**, so it is never half-written.
* **Not one point in time across files.** Region A may be copied before and region B after a save.
  Chunk-level consistency is exact; world-level consistency is as of "each file at the moment it was
  copied". For a copy of one moment, save, then back up while nothing writes.
* It copies what is **saved**. Call `instance.saveInstance()` and `saveChunksToStorage()` first to
  include the present state.
* It refuses to overwrite: a destination file that exists fails with `FileAlreadyExistsException`
  (regions and data files alike; files already copied stay). Back up to a new directory.
* The backup is a plain file copy: size equals the source files, including their free sectors. Run
  `compact` on the copy if size matters.

**Restoring.** Stop the server, replace the dimension directory with the backup (or copy back the
files you need), start the server. Run `verify` on the result if in doubt.

## 4. Moving a world to a newer Minestom

Chunks store **ids**: block state ids, biome ids, the target ids of scheduled ticks. When Minestom
updates Minecraft's data these ids can mean something else. The data version in each chunk header
says which Minecraft version wrote it; by default the loader refuses a chunk whose version differs
from the running server (`DataVersionPolicy.REJECT`), because loading it would silently turn
blocks into other blocks.

A `ChunkMigrator` upgrades the chunk while it loads. The one that covers ids is built from a
`StateTable`: the names behind the ids of the old version.

### Workflow

1. **Before upgrading**, on the old server version, write the table:

   ```
   ./gradlew :core:internal:dumpStateTable -Pout=states-<dataversion>.txt
   ```

   (or `StateTable.ofRunningServer(biomeIds).write(file)`). Keep the file with the world; it is
   small and plain text. Do this for **every** Minestom version a world may later be upgraded from.
2. **Upgrade** the server.
3. **Install the migrator**:

   ```java
   StateTable old = StateTable.read(Path.of("states-4000.txt"));
   BiomeIds biomes = BiomeIds.of(MinecraftServer.process().biome());
   PumpLoaderOptions options = PumpLoaderOptions.defaults()
           .withMigrator(old.migrator(biomes, UnknownBlockPolicy.FAIL));
   ```
4. Chunks migrate **as they load**. A migrated chunk differs from the stored one, so the next save
   (an unload counts) writes it in the new version. Chunks nobody loads stay as they are; load them
   all (or convert the world offline) to finish the upgrade.

### What is mapped

| Stored | Migrated |
|---|---|
| block state ids of every section | by name and properties; a block whose properties changed becomes its default state |
| biome ids | by name; an unknown biome becomes the registry's fallback (plains) |
| target ids of scheduled block ticks | by block name |
| a block removed from Minecraft | `UnknownBlockPolicy.FAIL` fails the chunk load, `AIR` makes it air |

**Not migrated:** the NBT of block entities, entity data and custom data. They are opaque to the
format. An `EntityCodec` can read old data itself; a `PumpChunkHooks.afterLoad` can upgrade block
entity NBT.

### Safety

* The table must describe the **data version of the chunk**. A chunk of any other version is
  refused: the load fails with a message naming both versions. A wrong table can never scramble a
  world quietly.
* A migrator failure is **never** answered by regenerating the chunk, whatever the
  `CorruptChunkPolicy`: the load throws and the stored chunk stays exactly as it was.
* The migrator must return the running data version and the same coordinates, or the load fails.
* Without a migrator the old rule applies (`REJECT` throws, `ACCEPT` loads anyway).
* Convert-then-upgrade (`pump-to-anvil`, upgrade with vanilla, `anvil-to-pump`) still works and also
  upgrades NBT content.

### State table file

Text, UTF-8, the id of an entry is its position in its section:

```
pump-state-table 1
data-version 4000
[states] 2
minecraft:air
minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]
[blocks] 1
minecraft:air
[biomes] 1
minecraft:plains
```

## 5. Player data

`PlayerDataStore` keeps one compound per player in `<world>/playerdata/<uuid>.pdat`, the
`playerdata/<uuid>.dat` of Anvil, with everything `PumpDataStore` gives (atomic replacement, backup
of the previous version, checksum, one writer per world, thread safety):

```java
try (PlayerDataStore players = PlayerDataStore.open(world)) {
    CompoundBinaryTag saved = players.load(uuid);                     // null for a new player
    players.save(uuid, data);
    players.update(uuid, tag -> tag.putInt("kills", tag.getInt("kills") + 1));   // atomic per player
    players.delete(uuid);
    List<UUID> everyone = players.players();
    players.loadAsync(uuid); players.saveAsync(uuid, data); players.updateAsync(uuid, f);
    players.backupTo(Path.of("backups/players"));
}
```

* It sits beside the dimensions, not inside one: a player moves between dimensions.
* What the compound holds (position, inventory, stats) is the server's choice. Minestom has no
  player persistence of its own.
* `update` is the read-modify-write that two simultaneous saves of the same player (a quit and an
  autosave) need: it holds the lock of that player's file for the whole operation, so neither
  change is lost. Different players never wait for each other.
* `players()` lists the files named with a canonical UUID; other compounds in the directory are
  ignored.
* Opening takes the same `session.lock` rule as `PumpDataStore`: a second process writing the same
  directory is refused.

## 6. Failure behaviour in short

| Situation | Result |
|---|---|
| crash during a save | the previous committed state, never a mix (copy-on-write, see [FORMAT.md](FORMAT.md)) |
| crash during `compact` | the original region or the compacted one, never a half file |
| crash during `backupTo` | the finished backup files, plus `*.partial` leftovers that are not loaded |
| `verify` finds a damaged chunk | reported; nothing is changed |
| unload write fails | reported to Minestom's exception manager; chunk lost from memory |
| migration fails | load fails, stored chunk untouched |
