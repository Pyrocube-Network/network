# core:pump — the PUMP world format for Minestom

A complete reader and writer of the **PUMP** region and chunk storage format
([specification 1.0.0](https://github.com/Pumpkin-MC/pump-spec/blob/master/SPEC.md)) for the
Minestom of this network (`gradle/libs.versions.toml`), with a drop-in `ChunkLoader`, persistent level data
(the `level.dat` equivalent), multithreaded and asynchronous I/O, Anvil conversion in both
directions, tests and benchmarks.

| | |
|---|---|
| Format | `.pump` region files (`r.X.Z.pump`), `PCHK` v1 chunk payloads, Zstandard frames with XXH64 |
| Custom content | machines (block handler key + NBT) and mobs/NPCs through an `EntityCodec`, stored inside the chunk they stand in ([CUSTOM_CONTENT.md](../../docs/pump/CUSTOM_CONTENT.md)) |
| Level data | `level.pdat` per dimension: world age, clocks, weather, border, tags; `PumpDataStore` for any other named compound ([LEVEL.md](../../docs/pump/LEVEL.md)) |
| Minestom | `PumpChunkLoader` — create the instance with it, parallel load and save, restores and saves the level |
| Threading | thread-safe everywhere, lock-free optimistic reads, parallel compression, one commit per region, `...Async` twins of every blocking method, `close()` waits for running work |
| Crash safety | the four phase copy-on-write commit of §6.2 with both flush barriers; level files by temp file, renames and a backup |
| Conversion | Anvil `.mca` and `level.dat` ⇄ PUMP, multithreaded, Gradle task and API |
| Upkeep | save on unload, skipping unchanged chunks on autosave, `verify` and `compact` tools, hot backup, migration of old data versions, per player data ([OPERATIONS.md](../../docs/pump/OPERATIONS.md)) |
| Tests | 298 unit and integration tests, plus a tagged performance suite |

## Quick start

```java
// Server setup: one loader per dimension, regions under
// <world>/dimensions/<namespace>/<value>/region/r.X.Z.pump and the level beside them.
// The loader must be passed to the constructor, only there does Minestom restore the level.
PumpChunkLoader loader = new PumpChunkLoader(Path.of("world"), DimensionType.OVERWORLD.key());
InstanceContainer instance = MinecraftServer.getInstanceManager()
        .createInstanceContainer(DimensionType.OVERWORLD, loader);

// Persist. The level (world age, clocks, weather, border, tags) goes to level.pdat, the chunks are
// batched: snapshot, compress and commit run in parallel, one commit per region.
instance.saveInstance().join();
instance.saveChunksToStorage().join();

// On shutdown release the files; close() waits for saves that are still running.
MinecraftServer.getSchedulerManager().buildShutdownTask(() -> {
    try { loader.close(); } catch (PumpException e) { /* log */ }
});
```

Convert an existing Anvil world (needs no running server, it uses Minestom's registries):

```
./gradlew :core:pump:convertWorld -Pmode=anvil-to-pump \
    -Psource=world/region -Ptarget=world/dimensions/minecraft/overworld/region
```

Use the format without Minestom (the chunk model has no server dependencies):

```java
try (PumpStorage storage = PumpStorage.open(Path.of("regions"))) {
    storage.writeAll(chunks);                       // parallel encode, one commit per region
    PumpChunk chunk = storage.read(12, -3);         // null when absent, fully validated
    List<PumpChunk> many = storage.readAll(positions);
}
```

## Build and run

The module is `:core:pump`. **Servers do not depend on it**: they use the worlds api of `:core:api`
(`PyroServer.openWorld`, [WORLDS.md](../../docs/api/WORLDS.md)), whose implementation in `:core:internal`
brings `:core:pump` (and `zstd-jni`, whose native library is bundled in their shadow jars) to the
runtime. Use `:core:pump` directly for tools, tests and anything that is not a server.

| Task | What it does |
|---|---|
| `./gradlew :core:pump:test` | all unit and integration tests (performance tests excluded) |
| `./gradlew :core:pump:perfTest` | performance suite, report in `core/pump/build/perf/report.md` |
| `./gradlew :core:pump:convertWorld -Pmode=… -Psource=… -Ptarget=…` | Anvil ⇄ PUMP conversion |
| `./gradlew :core:pump:verifyWorld -Pmode=verify\|compact -Pdir=…` | check every chunk of a world, or compact its regions |
| `./gradlew :core:pump:dumpStateTable -Pout=…` | write the block and biome ids of this Minestom, to migrate worlds later |

`zstd-jni` loads a native library through JNI, which the JDK 24+ warns about unless the JVM is
started with `--enable-native-access=ALL-UNNAMED`. The Gradle tasks above pass it; add it to your
server start script.

## Documentation

* [Worlds api for servers](../../docs/api/WORLDS.md) — what a server imports: `openWorld`, `WorldConfig`,
  `EntityCodec`, player and plugin data, backup, verify, upgrade, conversion.
* [Examples](../../docs/pump/EXAMPLES.md) — one runnable example per feature (storage, loader, machines, NPCs,
  level data, backup, verify, migration, conversion, player data), checked by the test suite.
* [Usage guide](../../docs/pump/USAGE.md) — loader options, policies, hooks, level data, direct storage API,
  data store, conversion.
* [On-disk formats](../../docs/pump/FORMAT.md) — region file, chunk frame, `PCHK` payload and `PDAT`
  file, with byte-level examples.
* [Operating a world](../../docs/pump/OPERATIONS.md) — save on unload, skipping unchanged chunks, `verify`
  and `compact`, backup while running, migration to a newer Minestom, player data.
* [Custom blocks and entities](../../docs/pump/CUSTOM_CONTENT.md) — persisting machines, mobs and NPCs:
  the `EntityCodec` contract, stored form, lifecycle, failure behaviour, limits.
* [Level and data storage](../../docs/pump/LEVEL.md) — the `level.dat` equivalent: format, atomic
  replacement and crash recovery, `session.lock`, thread safety, Minestom integration.
* [Anvil feature parity](../../docs/pump/ANVIL_PARITY.md) — what Anvil stores and where each part lives
  in PUMP, and what is not covered.
* [Architecture](../../docs/pump/ARCHITECTURE.md) — layers, locking protocol, commit protocol and why it is
  crash safe, lifecycle gate, memory behaviour.
* [Specification compliance](../../docs/pump/SPEC_COMPLIANCE.md) — clause by clause mapping to code and tests,
  and every place where the specification is ambiguous or this module deviates from it.
* [Performance](../../docs/pump/PERFORMANCE.md) — methodology, results, caveats, tuning.

## Things worth knowing before you rely on it

* **Block state and biome ids are version bound.** They are ids of the running Minestom registries;
  a chunk records the data version it was written with and the loader refuses chunks of another
  version by default (`DataVersionPolicy.REJECT`). Dump a `StateTable` before you upgrade Minestom and
  install its migrator afterwards, see [OPERATIONS.md](../../docs/pump/OPERATIONS.md#4-moving-a-world-to-a-newer-minestom).
* **Minestom has no scheduled ticks, generation status or no-leaves heightmap.** Chunks are saved
  as `Full` without them; `PumpChunkHooks` lets you supply or consume them. Data PUMP stores that
  Minestom cannot model is still preserved when it is read and rewritten through `PumpStorage` or
  the converters.
* **Heightmaps use Minecraft's bit layout, not the literal prose of §5.2.** That is what the reference
  implementation (Pumpkin) writes and what keeps the "37 words" meaningful; see
  [SPEC_COMPLIANCE.md](../../docs/pump/SPEC_COMPLIANCE.md#heightmap-layout). Worlds written by an earlier
  revision of this module have wrong heightmaps and need them regenerated.
* **Pumpkin chunks that preserve extra Anvil tags are rejected.** It sets a flag bit the specification
  reserves, see [SPEC_COMPLIANCE.md](../../docs/pump/SPEC_COMPLIANCE.md#reserved-flag-bits-and-pumpkin).
* **Custom entities need an `EntityCodec`; custom blocks need a registered handler.** Entities nobody
  describes are not stored. Whatever cannot be restored (a plugin was removed) stays in the file and
  comes back when it can. A chunk is saved when it unloads (`saveOnUnload`), entities included.
* **`LastUpdate` is the world age of the last save that changed the chunk**, not of the last autosave:
  unchanged chunks are not rewritten (`skipUnchanged`).
* **Verify a live world with care.** `verify` takes no lock; chunks the server rewrites meanwhile can be
  reported as damaged. Verify a stopped world or a backup.
* **One writer per world.** Region files and `session.lock` are locked against a second writer process.
* **`setChunkLoader` does not restore the level.** Pass the loader to `createInstanceContainer`.
* The format is not designed for dimensions taller than 511 blocks (9 bit heightmaps); Minestom
  heightmaps are then simply not stored.
