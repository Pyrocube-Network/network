# Architecture

## Layers

```
 Minestom Instance
        │ ChunkLoader
 ┌──────▼──────────────────────────────────────────┐
 │ PumpChunkLoader     policies (data version, corruption, status), hooks, batching
 │ MinestomChunkMapper     Chunk     ⇄ PumpChunk
 │ MinestomLevelMapper     Instance  ⇄ LevelData
 │ PumpEntities            entities  ⇄ chunk custom data (EntityCodec per kind)
 └──────┬──────────────────────────┬───────────────┘
        │ PumpChunk                │ LevelData (immutable, server independent)
 ┌──────▼───────────────────┐  ┌───▼──────────────────────┐
 │ PumpStorage              │  │ PumpDataStore            │   level.pdat and named compounds:
 │ region cache, bulk ops,  │  │ PDAT files, atomic       │   temp file + renames, backup,
 │ async, statistics        │  │ replace, session.lock    │   striped per-name locks
 └──────┬───────────────────┘  └───┬──────────────────────┘
        │ frames (bytes)           │ frames (bytes)
 ┌──────▼───────────────────┐      │       ┌──────────────────────────┐
 │ PumpRegionFile           │      │       │ Parallel                 │ bounded fan-out of the
 │ superblock, table,       │      │       │ Gate, Async              │ CPU heavy stages; close()
 │ sector bitmap, COW commit│      │       └──────────────────────────┘ drains, virtual-thread futures
 └──────┬───────────────────┘      │         (used by both stores)
        │                          │
 ┌──────▼──────────────────────────▼────────────────┐
 │ ChunkFrame    u32 len, XXH64, Zstandard frame      │  encode and decode happen OUTSIDE the
 │ PchkCodec     PCHK v1 bytes ⇄ PumpChunk            │  locks of the files
 │ ZstdCodec, XXH64, NbtIO                            │
 └────────────────────────────────────────────────────┘

 WorldConverter ─ AnvilTranscoder ─ AnvilRegion      (Anvil ⇄ PumpChunk, parallel per region)
 LevelConverter                                      (level.dat ⇄ level.pdat)
```

| Package | Responsibility |
|---|---|
| `net.pyrocube.core.internal.pump` | `PumpFormat` constants and index maths, the exception types |
| `…io` | big-endian `ByteReader`/`ByteWriter`, `XXH64`, pooled `ZstdCodec`, `NbtIO` (nameless compounds) |
| `…chunk` | the model (`PumpChunk`, `PumpSection`, `BlockStates`, `Biomes`, `ScheduledTick`), `PchkCodec`, `ChunkFrame`, `Heightmaps` |
| `…region` | `PumpRegionFile`, `PumpStorage`, `PumpOptions`, `Durability`, `PumpStats` |
| `…entity` | `PumpEntity` (one persisted entity), `ChunkEntities` (the two lists in a chunk's custom data), see [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md) |
| `…level` | `LevelData` (the level record), `PumpDataStore` (`PDAT` files, session lock), see [LEVEL.md](LEVEL.md) |
| `…concurrent` | `Parallel.map` (order preserving bounded parallelism), `Gate` (close drains running operations), `Async` (virtual-thread futures) |
| `…minestom` | `PumpChunkLoader`, `MinestomChunkMapper`, `MinestomLevelMapper`, `PumpEntities`, `EntityCodec`, policies and hooks |
| `…anvil` | `AnvilRegion` (.mca), `AnvilTranscoder`, `WorldConverter`, `LevelConverter`, `PumpConvertTool`, `BiomeIds` |

The chunk model is the seam: everything above it knows Minestom, everything below it knows bytes.
`chunk`, `region` and `level` do not import any Minestom type (they use `adventure-nbt` for compounds
only), so the format can be used by tools and tests without a server.

## Read path

1. `PumpStorage.read(x, z)` finds the region (`ConcurrentHashMap` hit, one atomic increment).
2. `PumpRegionFile.readFrame(slot)` returns the `byte_length` bytes of the frame (optimistic read,
   below).
3. **Outside every lock**: `ChunkFrame.decode` checks the 12 byte header, rejects declared sizes
   above 64 MiB *before allocating*, cross-checks the size the Zstandard frame declares, decompresses
   into an array of exactly the declared size, verifies XXH64.
4. `PchkCodec.decode` parses and validates the payload, including that the header position equals
   the slot.
5. The region's use count is released.

## Write path (batched)

1. **Prepare, parallel and lock free.** Each chunk is serialized (`PchkCodec`), checksummed and
   compressed into an `EncodedChunk`: the frame, zero padded to whole sectors. The padding is
   cleared explicitly because the compressor may scribble past the size it reports.
2. Chunks are grouped by region and each region gets one `commit(List<Write>)`; regions commit in
   parallel.
3. `PumpRegionFile.commit` runs the four phases of §6.2:

| Phase | Action | Lock |
|---|---|---|
| 2a | first-fit allocate sectors from the bitmap; they are *occupied* but not referenced by the table | write lock, short |
| 2b | write the frames into the staged sectors, **Barrier 1** (`force`) | none |
| 3 | swap the in-memory table entries, snapshot the 33 sector header, write it at offset 0, **Barrier 2** | write lock for the swap only; `commitLock` for the whole phase |
| 4 | free the previous runs, truncate the file to the highest occupied sector | write lock, short |

If a phase fails, the staged sectors are released and (after phase 3 started) the table entries are
restored, so the in-memory state keeps matching the disk.

### Why a crash is safe

| Crash point | State on disk | After reopening |
|---|---|---|
| during 2b, before Barrier 1 | table untouched, some new sectors written | old table; the new sectors are not referenced, they are free again and a tail beyond the highest referenced sector is truncated on open (§6.3) |
| after Barrier 1, before the header reaches the disk | complete new frames, old table | same as above, old version |
| during the header write | old or new header sector-wise (spec assumption) | each entry resolves to a fully written frame, old or new |
| after Barrier 2, before phase 4 | new table, old runs still present | new version; the old runs are unreferenced and reclaimed |

`PumpRegionFileTest.crashBetweenDataAndHeaderLeavesTheOldVersion` and
`crashAfterHeaderBeforeReclaimLeavesTheNewVersion` reproduce the second and fourth rows from real
file images. As the specification itself notes, the header write being atomic per sector is an
assumption about the storage, not something this code can guarantee. The checksum of every chunk
makes a violation detectable instead of silent.

Reserved superblock bytes are written back exactly as found, so a file touched by a newer writer
keeps its extension flags.

## Concurrency design

`PumpRegionFile` uses a `StampedLock` for the table and the bitmap plus a separate `commitLock`.

**Optimistic reads.** A reader takes a stamp, looks the slot up, reads the frame with a positional
read and validates the stamp. The sectors of an entry can only be reclaimed and then reused by a
writer holding the write lock; any such writer invalidates the stamp, so a validated read provably
returned the bytes of the entry it looked up. If validation fails the read is repeated under the
read lock. Readers never write to shared lock state, which is why read throughput scales with
cores (see [PERFORMANCE.md](PERFORMANCE.md)). The optimistic path re-checks the entry's bounds
before allocating, because a torn read of `offset`/`length` can only produce two valid values but
must never be trusted to allocate.

**Writers do not block readers during I/O.** Data is written into staged sectors, which readers
cannot reach because no table entry points to them. Only the in-memory swap and the reclaim hold
the write lock; the flush barriers run without it. `commitLock` serializes the header writes so an
older table snapshot can never overwrite a newer one on disk.

**Region cache.** `PumpStorage` keeps open regions in a `ConcurrentHashMap`. A hit is `get` plus a
CAS increment of the slot's use count; `openLock` is only taken to open a region or evict. Eviction
(least recently used first, only regions with use count 0, retired by CAS to −1) happens when the
limit is exceeded. A last-use timestamp is written at most once per millisecond so hot regions do
not bounce a cache line.

**Parallel stages.** `Parallel.map` runs items on an executor with a semaphore bounding the number
in flight, returns results in input order and waits for all tasks before rethrowing the first
failure, so no work survives a failed call. Bulk calls hold the compressed batch in memory; use
batches of a region's size (≤1024 chunks) for conversions.

**Zstd contexts** are pooled in a capped, lock free queue (a `ThreadLocal` would create one native
context per virtual thread). A context that raised an error is discarded.

**Cross-process safety.** A writable region takes an exclusive `FileLock`; a second server opening
the same world fails with a clear message instead of corrupting it. The level and data files are
protected the same way by `session.lock`, taken by the first write of a `PumpDataStore` (see
[LEVEL.md](LEVEL.md#5-one-writer-per-world-sessionlock)).

**Lifecycle gate.** Every public operation of `PumpStorage` and `PumpDataStore` enters a `Gate` and
leaves it in a `finally`. `close()` flips a flag so that new operations fail with
`PumpException("… is closed")`, then waits (at most `PumpOptions.closeTimeout()`, 30 s by default)
until the running ones have left, and only then closes files and Zstandard contexts. If the timeout
passes it logs a warning and closes anyway; the stragglers fail with an I/O error rather than touch
freed state. The gate is a counting semaphore holding `Integer.MAX_VALUE` permits: entering is one
`tryAcquire`, leaving one `release`, and `close` waits for *all* permits to come back. A read/write
lock was rejected on purpose: bulk operations hold the "read" side while they wait for their stage
tasks, which would deadlock against a queued writer (`close`) that blocks those tasks from taking
the read side. Bulk operations enter once and call ungated internals for their children, so closing
never fails half of a batch. Measured cost: none visible in
[PERFORMANCE.md](PERFORMANCE.md#after-the-level-storage-and-gate-changes).

**Asynchrony.** `Async.supply`/`Async.run` start one virtual thread per call and complete a
`CompletableFuture` with the result or the exception. It is a separate thread from the executor of
the parallel stages, so a small fixed pool configured for the stages cannot starve the operation
that waits for them. `PumpChunkLoader`, `PumpStorage` and `PumpDataStore` offer `...Async` twins of
their blocking methods; Minestom itself already runs `Instance#saveInstance` and
`saveChunksToStorage` off the tick thread because the loader reports `supportsParallelSaving`.

**Level data.** Reads of a `PDAT` file take no lock; writers of one name are serialized by one of 64
striped locks while different names proceed in parallel; the CPU work happens before the lock.
Reading a file that is missing or damaged takes the same lock to wait out a writer between its two
renames before it decides whether to use the backup, so a read that overlaps a write never reports a
spurious failure.

## Maintenance

Operations that are not part of the read and write paths, all built on the same locks:

* `PumpRegionFile.copyTo` holds `commitLock` while it streams the file, so a copy never contains a
  half-applied commit, and commits of that region wait for it. Reads and writes of other regions go
  on. `PumpStorage.backupTo` does this per region file with an atomic rename from `*.partial`;
  `PumpDataStore.backupTo` copies each name under its stripe lock.
* `PumpRegionFile.compactTo` holds `commitLock` and the read lock and writes the live chunks
  contiguously into a new file. `PumpVerifier.compact` validates the new file (open and count) and
  renames it over the original while the original is still locked, so no writer can slip in. It
  works on regions nobody else has open for writing and skips others.
* `PumpVerifier.verify` opens regions read-only (table read once, no lock), which is why it is exact
  for a stopped world or a backup and approximate for a live one.
* `PumpDataStore.update` takes the stripe lock once and does the read and the write under it (the
  lock is reentrant), which is what makes it atomic per name.

## Validation model

Faults are classified by how much they poison:

* **Container fatal (open fails):** bad signature or version, coordinates not matching the file
  name, truncated header, an entry pointing into the header, two entries sharing sectors.
* **Per chunk (that chunk's read fails, the region stays usable):** entry range outside the file,
  frame ≤ 12 bytes, oversized or inconsistent sizes, checksum mismatch, any `PCHK` violation. A
  damaged slot can be overwritten by a normal write.

All limits of chapter 7 are enforced before memory is committed (declared decompressed size,
section count, tick counts, block entity count; every length prefix is checked against the bytes
that remain).

## Minestom specifics

* Loading calls the instance's `ChunkSupplier`, fills the sections under the chunk write lock and
  places block entities with `setBlock`, exactly as `AnvilLoader` does, so handlers get `onPlace`.
* `supportsParallelLoading`/`supportsParallelSaving` are true; `loadChunk` never touches another
  chunk of the instance (a requirement of the `ChunkLoader` contract).
* Entities: `PumpChunkLoader` calls `PumpEntities.capture` on the snapshot of every chunk it saves,
  which reads the chunk's entities from the instance's entity tracker (a thread-safe structure) and
  asks the codecs to describe them. On load the records are moved out of the chunk's tags into a
  concurrent map keyed by chunk and spawned from an `InstanceChunkLoadEvent` listener, because the
  chunk is not yet part of the instance while `loadChunk` runs and entities need a live chunk. The map
  entry is cleared per entity once it is alive, and by `ChunkLoader.unloadChunk`. Details and failure
  behaviour: [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md).
* Unload: the loader listens to `InstanceChunkUnloadEvent`, which `Instance.unloadChunk` fires before
  it removes the chunk's entities and before it calls `ChunkLoader.unloadChunk`. The listener takes
  the snapshot on the unloading thread and starts `storage.writeAsync`; the future is kept in a
  concurrent map keyed by chunk index until the write completes. `loadChunk` of the same index and
  `close()` join that future first, so a reload sees the write and shutdown loses none.
* Unchanged chunks: a concurrent map of chunk index to the `LastUpdate` of the stored copy is filled
  by every successful read and write of this loader and emptied on unload. A save builds its payload
  with that stamp and asks `PumpStorage.isUnchanged` (encode without compression, read the frame,
  compare length and checksum) before it commits anything. Chunks not in the map are always written.
* Migration runs in `loadChunk` after the read and before the data version check; the stored file is
  not touched.
* Palette values are written/read through `Palette.getAll`/`setAll`/`fill`, the public API;
  `singleValue()` (internal API, also used by `AnvilLoader`) short-circuits uniform sections.

## Extending

* **A second payload version:** `PchkCodec` switches on the header version; add `PCHK` v2 beside it
  and a new model if it changes the layout.
* **Another server:** write a mapper `Chunk ⇄ PumpChunk` and a `ChunkLoader` equivalent; nothing
  below the model changes.
* **Storing extra data per chunk:** the custom data compound (§5.6) is preserved by every code
  path. Persisting another kind of mob or NPC needs only an `EntityCodec`.
