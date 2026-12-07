# Level and data storage

The PUMP specification stores chunks and nothing else. Anvil worlds also persist *world state*: the
`level.dat` (name, seed, world age, time, weather, world border, spawn, game rules), the `data/*.dat`
files (maps, raids, scoreboards, ...) and `playerdata/<uuid>.dat`. This module adds the equivalent
for PUMP worlds. It is an extension of this module, not part of PUMP SPEC 1.0.0; the chunk and
region formats are untouched, so other PUMP implementations read the same worlds and simply ignore
these files.

| | |
|---|---|
| Format | `PDAT`: a magic, a version and one NBT compound in the same Zstandard + XXH64 frame as a chunk |
| Files | `<name>.pdat`, with the previous version in `<name>.pdat_old`; the world level is `level.pdat` |
| Atomic | new bytes go to a temporary file, then two renames; a crash keeps the old or the new version |
| Verified | the XXH64 of every file is checked on load; a damaged file falls back to the backup |
| One writer | `session.lock`, an OS lock taken by the first write |
| Threads | every method is thread-safe, reads take no lock, every method has an `...Async` twin |
| Classes | `PumpDataStore` (files), `LevelData` (the level record), `MinestomLevelMapper`, `PumpChunkLoader` (integration), `LevelConverter` (Anvil) |

## 1. Files

Per dimension, next to the `region` directory (see [FORMAT.md](FORMAT.md#1-a-world-on-disk)):

```
dimensions/minecraft/overworld/
├── region/r.0.0.pump
├── level.pdat            the level of this dimension
├── level.pdat_old        the version before the last write
└── session.lock          OS lock of the writer, text of the owner for humans
```

The level is stored per dimension because that is what a Minestom `Instance` is: one set of clocks,
one weather, one world border. `PumpDataStore` itself is just a directory of named compounds, the
loader opens it on the dimension directory, and a plugin can open another one:

```java
try (PumpDataStore players = PumpDataStore.open(world.resolve("playerdata"))) {
    players.write(uuid.toString(), tag);          // playerdata/<uuid>.pdat
    CompoundBinaryTag saved = players.read(uuid.toString());   // null if never saved
}
```

Names are 1 to 128 characters of `[A-Za-z0-9_.-]`, starting with a letter or digit. A UUID, `raids`,
`map_3` and `level` are valid, `../x`, `a/b` and the empty string are rejected before any file is
touched, so a name can never leave the directory.

## 2. The `PDAT` file

```
offset  size  field
0       4     magic            50 44 41 54   "PDAT"
4       1     version          01
5       12+n  chunk frame      u32 uncompressed_len, u64 XXH64 (seed 0) of the uncompressed bytes,
                               then a Zstandard frame
```

The frame is byte for byte the *chunk frame* of the region format ([FORMAT.md §3](FORMAT.md#3-chunk-frame)),
so the same code decodes it and the same guarantees apply: at most 64 MiB uncompressed, the declared
size is checked before anything is allocated and against the size the Zstandard frame declares, the
checksum is verified after decompression. The decompressed bytes are one unnamed `TAG_Compound`
(nameless root, as in a chunk's custom data).

A reader rejects, with a `PumpCorruptException` that names the file: a file shorter than the prefix
and the frame header, a wrong magic, a version other than 1, a size above the limit, and everything the
frame check rejects.

### Example

The compound `{n: 1}` is the 10 bytes `0A 03 00 01 6E 00 00 00 01 00` (compound, int tag, name length 1,
`n`, value 1, end). The file `n.pdat` is:

```
50 44 41 54  01                              "PDAT", version 1
00 00 00 0A                                  uncompressed_len = 10
2B 08 AE E1 91 61 52 F2                      XXH64 of the 10 bytes above
28 B5 2F FD 20 0A  51 00 00                  Zstandard frame header, raw block header
0A 03 00 01 6E 00 00 00 01 00                the 10 bytes
```

36 bytes. `PumpDataStoreTest.fileHasTheDocumentedLayout` checks the prefix, the length and the checksum.
(Zstandard stores such a short input as a raw block; real levels are compressed. Only the frame being
valid is part of the format, not the exact compressed bytes.)

## 3. The level record

`LevelData` is the typed view of `level.pdat`. It is immutable (builder and `toBuilder()`) and does
not depend on Minestom. Stored as a compound:

| Key | Type | Default when missing | Meaning |
|---|---|---|---|
| `DataVersion` | int | 0 | data version of the server that last wrote it |
| `LevelName` | string | `""` | display name |
| `Seed` | long | 0 | world generation seed (informational) |
| `HashedSeed` | long | 0 | the seed hash clients use for biome blending |
| `Created` | long | 0 | creation time, epoch milliseconds |
| `LastPlayed` | long | 0 | time of the last save, epoch milliseconds |
| `WorldAge` | long | 0 | game ticks since creation |
| `Clocks` | compound | none | one entry per world clock, see below |
| `Weather` | compound | clear | `Rain` float, `Thunder` float, each 0..1 |
| `Border` | compound | none | world border, see below |
| `Spawn` | compound | none | `X`, `Y`, `Z` int, `Yaw`, `Pitch` float |
| `Tags` | compound | empty | the instance's tag handler content |
| anything else | any | | kept as is, see [extending](#extending-the-level) |

* **Clocks**: key = the clock's registry key (`minecraft:overworld`), value `{Time: long, Rate: float,
  Paused: byte}`. `Rate` is ticks added per game tick, 1 = normal, never negative.
* **Border**: `Diameter` double (required, 0 or more), `CenterX` and `CenterZ` double,
  `WarningDistance` int (5), `WarningTime` int (15), `TeleportBoundary` int (29 999 984).

An example, as SNBT:

```
{
  DataVersion: 4556, LevelName: "Lobby", Seed: -1234567890123L, HashedSeed: 42L,
  Created: 1700000000000L, LastPlayed: 1700000500000L, WorldAge: 987654L,
  Clocks: {
    "minecraft:overworld": {Time: 6000L, Rate: 1.0f, Paused: 0b}
  },
  Weather: {Rain: 0.25f, Thunder: 1.0f},
  Border: {Diameter: 512.5d, CenterX: 10.5d, CenterZ: -20.25d,
           WarningDistance: 7, WarningTime: 20, TeleportBoundary: 1000},
  Spawn: {X: 4, Y: 70, Z: -9, Yaw: 90.0f, Pitch: -15.0f},
  Tags: {owner: "pyrocube"},
  "plugin:answer": 42
}
```

### Reading is lenient, writing is strict

The reader accepts what an older or newer writer may have produced: missing keys take the default,
a numeric tag of another width is converted, a rain level above 1 is clamped, `NaN` becomes 0, a
border with a negative diameter is dropped, a clock with an ill-typed value is skipped, a negative
rate falls back to 1. The record's constructors reject the same values, so a `LevelData` is always
valid and a rewrite never writes something the reader would have to repair.

Clocks are written sorted by key, so equal levels serialize to equal bytes.

### Extending the level

Every top-level key the record does not model lands in `LevelData.extra()` and is written back
unchanged. That makes the level forward compatible: a file written by a newer version with new keys
survives a load and save through an older one. Plugins can keep their own state there, namespaced to
stay clear of the keys above:

```java
LevelData level = loader.levelStore().readLevel();     // null if the world was never saved
CompoundBinaryTag extra = CompoundBinaryTag.builder().put(level.extra())
        .putInt("myplugin:season", 3).build();
loader.levelStore().writeLevel(level.toBuilder().extra(extra).build());
```

The `extra` compound must not contain a modeled key (`IllegalArgumentException`). `PumpChunkLoader`
carries the loaded level (including `extra`, name, seed, creation time and spawn) into every later
save, so an instance that does not own those fields never erases them.

## 4. Atomic replacement and crash recovery

`PumpDataStore.write(name, tag)`:

1. Serialize and compress the compound (no lock held).
2. Take the per-name lock (64 striped `ReentrantLock`s, different names rarely contend).
3. Write `<name>.pdat.tmp` completely and flush it to stable storage (**barrier 1**).
4. If `<name>.pdat` exists, rename it to `<name>.pdat_old`, replacing the previous backup.
5. Rename `<name>.pdat.tmp` to `<name>.pdat`.
6. Flush the directory so both renames are durable (**barrier 2**; skipped on platforms that cannot
   open a directory, where the renames are still atomic).

Renames within a directory are atomic. The store always flushes, whatever `PumpOptions.durability`
says: these files are small and rarely written, and losing a level is not acceptable.

`read(name)` decodes `<name>.pdat` without taking any lock. Only when that file is missing or
damaged does it take the per-name lock (which waits for a writer that is between its renames),
looks again, and then falls back to `<name>.pdat_old`, logging a warning. This is what each crash
leaves behind:

| Crash point | On disk | `read` returns |
|---|---|---|
| during step 3 | `.pdat` (old, intact), `.tmp` torn | the old version, the torn `.tmp` is overwritten by the next write |
| after step 3, before 4 | `.pdat` (old), `.tmp` complete | the old version |
| between 4 and 5 | `.pdat` missing, `.pdat_old` = old | the old version, from the backup, with a warning |
| after 5, before 6 | new `.pdat`, or after power loss one of the rows above | the new or the old version |
| first write ever, any point | no `.pdat` | `null` (nothing was acknowledged) |
| bit rot in `.pdat` later | `.pdat` fails its checksum | the previous version from `.pdat_old`, with a warning |
| both files damaged | | `PumpCorruptException` (never a silent empty level) |

`write` returns only after step 6, so an acknowledged write is never lost; an unacknowledged one is
either applied completely or not at all. `delete(name)` removes the backup first and the main file
last, so a crash in between cannot resurrect deleted data from the backup.

`PumpDataStoreTest` reproduces each row: `aMissingMainFileFallsBackToTheBackup`,
`aDamagedMainFileFallsBackToTheBackup`, `aLeftoverTemporaryFileIsIgnoredAndReplaced` and
`bothFilesDamagedIsReportedNotHidden`; `concurrentWritersOfOneNameNeverTearTheFile` runs 16 writers
of one name against a lock-free reader that must always see a whole version.

## 5. One writer per world: `session.lock`

The first `write` or `delete` of a store takes an exclusive OS `FileLock` on `<dir>/session.lock`
and keeps it until `close()`. A second process that tries to write fails with

```
World is locked by another writer: …/session.lock (a world must only be opened by one server at a time)
```

* The lock is on the open file, not on its existence, so a `session.lock` left behind by a crashed
  server does not block anyone: the operating system releases the lock when the process dies.
* Reading never locks, and neither does a read-only store (`PumpOptions.withReadOnly(true)`), so tools
  can inspect a live world.
* POSIX locks belong to the process, not to the file handle, so a second store of the same
  directory in the same JVM would silently drop the first one's lock when its channel closed. The
  store therefore keeps a JVM-wide set of locked paths and refuses the second store itself, with the
  same message, before it opens the file.
* The file contains `pid <pid> <timestamp>` for humans; nothing reads the content, only the OS lock
  matters.
* The region files take their own locks (`r.X.Z.pump`, see [ARCHITECTURE.md](ARCHITECTURE.md)); the
  session lock is what protects the data files, which have no per-file lock of their own.

## 6. Thread safety and asynchrony

| Property | Mechanism |
|---|---|
| any thread may call any method | immutable inputs and results, no shared mutable state outside the locks below |
| reads | lock free while the main file is intact |
| writers of one name | serialized by a striped lock; writers of different names run in parallel |
| CPU work (NBT, Zstandard, checksum) | done before the lock is taken, so a lock is held only for file I/O |
| `close()` while threads are working | [`Gate`](../../core/internal/src/main/java/net/pyrocube/core/internal/pump/concurrent/Gate.java): new calls fail with `PumpException("… is closed")`, running calls finish first (at most `PumpOptions.closeTimeout()`, default 30 s), then the lock and the Zstandard contexts are released. Idempotent. |
| asynchrony | every blocking method has an `...Async` twin (`readAsync`, `writeAsync`, `deleteAsync`, `existsAsync`, `namesAsync`, `readLevelAsync`, `writeLevelAsync`, `closeAsync`) that runs on its own virtual thread and reports failures through the future |

The gate is a counter, not a read/write lock, on purpose: a queued `close()` must not block the
children of an operation that is already running, and bulk operations of `PumpStorage` that fan out
to other threads would deadlock against a fair read/write lock. The same gate guards `PumpStorage`.

## 7. Using it with Minestom

```java
PumpChunkLoader loader = new PumpChunkLoader(Path.of("world"), DimensionType.OVERWORLD.key());
// The loader must be handed to the constructor: Minestom calls ChunkLoader.loadInstance(...) only
// from there, setChunkLoader(...) does not restore the level.
InstanceContainer instance = MinecraftServer.getInstanceManager()
        .createInstanceContainer(DimensionType.OVERWORLD, loader);

instance.saveInstance().join();          // level.pdat, runs on a virtual thread
instance.saveChunksToStorage().join();   // chunks, one commit per region
loader.close();                          // waits for running saves, releases the locks
```

`MinestomLevelMapper` converts between an `Instance` and a `LevelData`:

| State | Saved | Restored |
|---|---|---|
| world age | `Instance#getWorldAge` | `setWorldAge` |
| hashed seed | `getHashedSeed` | `setHashedSeed` |
| clocks | time, rate, paused of every clock in the instance's registry | the clocks the instance has too, others are ignored |
| weather | the target weather (`getWeather`) | `setWeather(…, 1)`, without a transition |
| world border | the current border | `setWorldBorder`, instantly. A shrinking border in progress is saved at its current size and does not resume. |
| tags | `Instance#tagHandler()` content | `tagHandler().updateContent` |
| data version, last played | `MinecraftServer.DATA_VERSION`, now | |
| name, seed, spawn, created, `extra` | carried from the loaded level | stored in `LevelData` only |

`loadInstance` runs once, from the instance constructor, so it blocks that thread for one small file
read. A world that was never saved leaves the instance untouched and creates no file.
`CorruptChunkPolicy` also applies to the level: with `REGENERATE` (default) a level that cannot be
read at all (damaged, and no usable backup) is reported to Minestom's exception manager and the instance starts
with its defaults, the next save replaces the damaged files; with `FAIL` creating the instance throws
`UncheckedIOException` and the files are left for recovery. I/O errors always throw.

`loader.saveInstanceAsync(instance)` is the future based `saveInstance`; `loader.levelStore()` exposes
the `PumpDataStore` for everything else. Autosave is the same call on a timer:

```java
MinecraftServer.getSchedulerManager().buildTask(() -> instance.saveInstance())
        .repeat(TaskSchedule.minutes(5)).schedule();
```

Every chunk the loader saves is also stamped with `LastUpdate`, the world age (see
[ANVIL_PARITY.md](ANVIL_PARITY.md)).

## 8. Converting `level.dat`

`pump-to-anvil` and `anvil-to-pump` (CLI and `LevelConverter`) convert the level next to the region
directory: `world/level.dat` ⇄ `<dimension>/level.pdat`. The whole vanilla `Data` compound travels in
`extra["anvil:level_dat"]`, so a round trip loses nothing; the modeled fields map as in the table of
`LevelConverter`. Weather, game rules and clocks that newer Minecraft versions keep in
`data/minecraft/*.dat` are not converted. See [USAGE.md](USAGE.md#3-anvil-conversion).

## 9. Limits and non-goals

* A level or data file is at most 64 MiB uncompressed. Intended content is a few kilobytes.
* There is no history beyond the one backup, and no transactions across names: two `write` calls for
  two names are two independent atomic replacements.
* The store persists what it is given. Players, game rules and scoreboards have no model here;
  Minestom has no counterpart for most of them. `PumpDataStore` is the place to keep them. Entities
  are not level data, they are stored with their chunk, see [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md).
* Format version 1 only. A reader refuses other versions instead of guessing.
