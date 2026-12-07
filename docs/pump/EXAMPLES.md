# Examples

One short, complete example for every feature of the module. They are not pasted snippets that can
rot: the code below is exactly the code of the classes in
[`core/internal/src/test/java/net/pyrocube/core/internal/pump/examples`](../../core/internal/src/test/java/net/pyrocube/core/internal/pump/examples),
`ExamplesTest` runs every one of them, and it fails if this document and those classes differ.

Conventions: `dir`, `world` and the other `Path` names are directories you choose; `// ->` and
trailing comments say what a value is afterwards; a `return` at the end is only there so the test can
check the result; every example uses the imports of its class
(`net.pyrocube.core.internal.pump.*` for the module, `net.minestom.server.*` for Minestom). Details of each
feature are in the document named in the table.

| I want to | Example | Details |
|---|---|---|
| store chunks without Minestom | [1.1](#11-write-read-delete-a-chunk), [1.3](#13-many-chunks-futures-listing-statistics) | [USAGE.md §2](USAGE.md#2-pumpstorage) |
| build a chunk by hand (blocks, light, heightmaps, ticks, block entities, custom data) | [1.2](#12-everything-a-chunk-can-carry) | [FORMAT.md](FORMAT.md) |
| tune compression, threads, durability | [1.4](#14-options) | [PERFORMANCE.md](PERFORMANCE.md#tuning) |
| keep named compounds (maps, raids, ...) | [1.5](#15-named-data-pumpdatastore) | [LEVEL.md](LEVEL.md) |
| keep data per player | [1.6](#16-data-per-player) | [OPERATIONS.md §5](OPERATIONS.md#5-player-data) |
| use PUMP as the world of a Minestom instance | [2.1](#21-create-save-restart) | [USAGE.md §1](USAGE.md#1-minestom-loader) |
| choose policies and options | [2.2](#22-options-and-policies) | [USAGE.md](USAGE.md#loading) |
| keep scheduled ticks or other extra data with a chunk | [2.3](#23-hooks) | [USAGE.md](USAGE.md#hooks) |
| keep world age, tags and level fields | [2.4](#24-level-data) | [LEVEL.md](LEVEL.md) |
| save when a chunk unloads, skip unchanged chunks | [2.5](#25-unloading-and-autosave) | [OPERATIONS.md §1](OPERATIONS.md#1-saving-only-what-is-needed) |
| custom blocks, machines | [2.6](#26-custom-blocks-machines) | [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md) |
| custom mobs and NPCs | [2.7](#27-custom-entities-mobs-and-npcs) | [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md#2-custom-entities) |
| wire it into a server (autosave, shutdown) | [2.8](#28-a-server) | [USAGE.md](USAGE.md#lifecycle) |
| check and shrink a world | [3.1](#31-verify-and-compact) | [OPERATIONS.md §2](OPERATIONS.md#2-checking-and-compacting-verify-and-compact) |
| back up a running world | [3.2](#32-backup-while-the-server-runs) | [OPERATIONS.md §3](OPERATIONS.md#3-backup-while-the-server-runs) |
| move a world to a newer Minestom | [3.3](#33-a-newer-minestom) | [OPERATIONS.md §4](OPERATIONS.md#4-moving-a-world-to-a-newer-minestom) |
| convert from and to Anvil | [3.4](#34-anvil) | [ANVIL_PARITY.md](ANVIL_PARITY.md) |
| run the tools from a shell | [4](#4-command-line) | |

## 1. Without Minestom

The chunk model and the storage have no server dependency: a tool, a web map or a test can use them
alone.

### 1.1 Write, read, delete a chunk

A chunk is a position, a data version (which Minecraft the ids belong to), sections and optional
parts. Block state and biome ids are those of the registry of the server that will load the world.

```java
try (PumpStorage storage = PumpStorage.open(dir)) { // dir holds the r.X.Z.pump files
    PumpChunk.Builder builder =
            PumpChunk.builder(12, -3) // chunk coordinates
                    .dataVersion(4000) // the Minecraft data version of the ids below
                    .minSectionY(-4) // the overworld starts at y = -64
                    .status(ChunkStatus.FULL);
    for (int i = 0; i < 24; i++) {
        builder.section(
                new PumpSection(
                        BlockStates.uniform(i < 8 ? 1 : 0), // a block state id per section
                        Biomes.uniform(0))); // a biome id
    }
    storage.write(builder.build());

    PumpChunk chunk = storage.read(12, -3); // null when absent, checksum verified
    if (storage.exists(12, -3)) storage.delete(12, -3); // true, then gone
    return chunk;
}
```

### 1.2 Everything a chunk can carry

```java
char[] states = new char[4096]; // one state id per block, index = (y * 16 + z) * 16 + x
states[0] = 1;
states[4095] = 2;
byte[] biomes = new byte[64]; // 4 x 4 x 4 cells of 4 blocks, index = (y * 4 + z) * 4 + x
biomes[5] = 3;
short[] surface = new short[256]; // per column, index z * 16 + x: highest block + 1, 0..511
Arrays.fill(surface, (short) 70);

PumpChunk chunk =
        PumpChunk.builder(0, 0)
                .dataVersion(4000)
                .minSectionY(-4)
                .status(ChunkStatus.FULL)
                .inhabitedTime(1_200)
                .lightCorrect(true) // the stored light can be used as it is
                .worldSurface(surface)
                .motionBlocking(surface)
                .section(
                        new PumpSection(
                                BlockStates.of(states),
                                Biomes.of(biomes),
                                new byte[2048], // block light, 4 bits per block, null = not stored
                                new byte[2048])) // sky light
                .blockTick(new ScheduledTick(3, -64, 5, 20, 0, 1)) // x y z delay priority blockId
                .blockEntity( // a machine: position, handler id and your own data
                        CompoundBinaryTag.builder()
                                .putInt("x", 3)
                                .putInt("y", -64)
                                .putInt("z", 5)
                                .putString("id", "pyrocube:furnace")
                                .putInt("progress", 40)
                                .build())
                .customData( // anything a plugin wants to keep with the chunk
                        CompoundBinaryTag.builder().putString("owner", "guild-7").build())
                .build();

try (PumpStorage storage = PumpStorage.open(dir)) {
    storage.write(chunk);
    return storage.read(0, 0); // equal to chunk
}
```

The heightmap values are heights above the bottom of the world, 0 to 511, stored in Minecraft's
bit layout (see [SPEC_COMPLIANCE.md](SPEC_COMPLIANCE.md#heightmap-layout)). A block entity needs
`x`, `y`, `z` and `id`; the rest of its compound is yours.

### 1.3 Many chunks, futures, listing, statistics

Batches are the fast path: compression runs in parallel and each region file gets one commit.

```java
try (PumpStorage storage = PumpStorage.open(dir)) {
    List<PumpChunk> chunks = new ArrayList<>();
    for (int x = 0; x < 64; x++) {
        chunks.add(PumpChunk.builder(x, 0).dataVersion(4000).minSectionY(-4).build());
    }
    storage.writeAll(chunks); // compressed in parallel, one commit per region

    List<PumpChunk> back = storage.readAll(List.of(new ChunkPos(0, 0), new ChunkPos(63, 0))); // 2 chunks
    storage.deleteAll(List.of(new ChunkPos(1, 0), new ChunkPos(2, 0)));

    List<RegionPos> regions = storage.regions(); // r.0.0 and r.1.0
    List<ChunkPos> stored = storage.chunksIn(regions.get(0)); // the chunks a region holds

    // every blocking method has a twin that returns a future
    CompletableFuture<PumpChunk> future = storage.readAsync(5, 0);
    CompletableFuture<Void> saved = storage.writeAsync(future.join());
    saved.join();

    return storage.stats(); // chunks read and written, bytes, commits
}
```

### 1.4 Options

```java
PumpOptions options =
        PumpOptions.defaults()
                .withCompressionLevel(6) // Zstandard level, higher is smaller and slower
                .withParallelism(4) // threads used for compression and decoding
                .withMaxOpenRegions(32) // open files, least recently used are closed
                .withDurability(Durability.STRICT) // flush barriers; DEFERRED for bulk jobs
                .withCloseTimeout(Duration.ofSeconds(10)) // how long close() waits for work
                .withExecutor(Executors.newVirtualThreadPerTaskExecutor()); // optional

try (PumpStorage storage = PumpStorage.open(dir, options)) {
    storage.write(PumpChunk.builder(0, 0).dataVersion(4000).minSectionY(-4).build());
}
// a read-only storage can inspect a world another process is writing
try (PumpStorage inspector = PumpStorage.open(dir, options.withReadOnly(true))) {
    return inspector.read(0, 0);
}
```

### 1.5 Named data: `PumpDataStore`

The store that keeps `level.pdat`, for any other state: maps, raids, scoreboards, a plugin's own
files. Each name is a compound, replaced atomically, with the previous version kept as a backup.

```java
try (PumpDataStore store = PumpDataStore.open(dir)) {
    store.write("raids", CompoundBinaryTag.builder().putInt("wave", 1).build());
    CompoundBinaryTag raids = store.read("raids"); // null if absent, the backup if damaged

    // atomic read-modify-write: two threads never lose each other's change
    store.update("raids", tag -> tag.putInt("wave", tag.getInt("wave") + 1));

    List<String> names = store.names(); // ["raids"]
    store.writeAsync("map_3", raids).join(); // futures for everything
    store.backupTo(dir.resolveSibling("data-backup")); // copy while it is in use
    store.delete("map_3"); // also removes its backup file
    return store.read("raids"); // wave = 2
}
```

### 1.6 Data per player

```java
UUID player = UUID.fromString("00000000-0000-0000-0000-000000000001");
try (PlayerDataStore players = PlayerDataStore.open(world)) { // world/playerdata/<uuid>.pdat
    CompoundBinaryTag saved = players.load(player); // null for a new player
    players.save(player, CompoundBinaryTag.builder().putInt("coins", 10).build());

    // a quit and an autosave at the same moment cannot overwrite each other
    players.update(player, tag -> tag.putInt("coins", tag.getInt("coins") + 5));

    List<UUID> everyone = players.players(); // players with saved data
    players.loadAsync(player).join(); // futures: loadAsync, saveAsync, updateAsync
    players.backupTo(world.resolveSibling("players-backup"));
    return players.load(player); // coins = 15
}
```

## 2. The Minestom loader

All the examples of this section use these two members of the same class: the dimension and a helper
that creates an instance on top of a loader:

```java
/** The dimension of the world directory: world/dimensions/minecraft/overworld. */
static final Key DIMENSION = DimensionType.OVERWORLD.key();

/** An instance that uses {@code loader} and generates grass up to y = 40 where there is no chunk. */
static InstanceContainer instanceOf(PumpChunkLoader loader) {
    // the loader goes to the constructor: only there does Minestom restore the level data
    InstanceContainer instance =
            MinecraftServer.getInstanceManager()
                    .createInstanceContainer(DimensionType.OVERWORLD, loader);
    instance.setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
    return instance;
}
```

### 2.1 Create, save, restart

```java
PumpChunkLoader loader = new PumpChunkLoader(world, DIMENSION); // world/dimensions/minecraft/overworld
InstanceContainer instance = instanceOf(loader);

instance.loadChunk(0, 0).join(); // generated: the world has no such chunk yet
instance.setBlock(3, 41, 3, Block.GOLD_BLOCK);
instance.setWorldAge(1_200);

// shutdown: the level, then the chunks, then release the files
instance.saveInstance().join(); // level.pdat
instance.saveChunksToStorage().join(); // batched, one commit per region
loader.close(); // waits for saves that are still running

// ... the server restarts ...
try (PumpChunkLoader restarted = new PumpChunkLoader(world, DIMENSION)) {
    InstanceContainer again = instanceOf(restarted);
    again.loadChunk(0, 0).join(); // read from the world now
    // again.getWorldAge() == 1200, again.getBlock(3, 41, 3) is gold
    return again.getBlock(3, 41, 3).stateId();
}
```

### 2.2 Options and policies

```java
PumpLoaderOptions options =
        PumpLoaderOptions.defaults()
                .withStorage(PumpOptions.defaults().withCompressionLevel(6))
                .withDataVersionPolicy(DataVersionPolicy.REJECT) // a chunk of another Minecraft version throws
                .withCorruptChunkPolicy(CorruptChunkPolicy.REGENERATE) // damaged chunk: report, generate again
                .withMinimumStatus(ChunkStatus.FULL) // chunks below this are generated again
                .withSaveOnUnload(true) // save a chunk when Minestom unloads it
                .withSkipUnchanged(true); // an autosave writes only what changed

try (PumpChunkLoader loader = new PumpChunkLoader(world, DIMENSION, options)) {
    InstanceContainer instance = instanceOf(loader);
    instance.loadChunk(0, 0).join();
    instance.saveChunksToStorage().join();

    // the storage behind the loader can be used directly
    return loader.storage().read(0, 0);
}
```

### 2.3 Hooks

Minestom has no scheduled ticks and no per-chunk place to keep your own data. A hook can add to what
is stored and read it back:

```java
AtomicReference<List<ScheduledTick>> restored = new AtomicReference<>(List.of());
PumpChunkHooks hooks =
        new PumpChunkHooks() {
            @Override
            public PumpChunk beforeSave(Chunk chunk, PumpChunk data) {
                // x y z delay priority and the id of the block the tick is for
                ScheduledTick tick = new ScheduledTick(1, 41, 1, 20, 0, Block.REDSTONE_WIRE.id());
                return data.toBuilder().blockTick(tick).build();
            }

            @Override
            public void afterLoad(Chunk chunk, PumpChunk data) {
                restored.set(data.blockTicks()); // hand them to your own scheduler here
            }
        };
PumpLoaderOptions options = PumpLoaderOptions.defaults().withHooks(hooks);

try (PumpChunkLoader loader = new PumpChunkLoader(world, DIMENSION, options)) {
    InstanceContainer instance = instanceOf(loader);
    instance.loadChunk(0, 0).join();
    instance.saveChunksToStorage().join();
}
try (PumpChunkLoader loader = new PumpChunkLoader(world, DIMENSION, options)) {
    instanceOf(loader).loadChunk(0, 0).join(); // afterLoad runs: restored holds the tick
}
return restored.get();
```

### 2.4 Level data

```java
Tag<String> motd = Tag.String("motd");
try (PumpChunkLoader loader = new PumpChunkLoader(world, DIMENSION)) {
    InstanceContainer instance = instanceOf(loader);
    instance.setWorldAge(48_000);
    instance.setTag(motd, "Welcome to the lobby"); // the tags of an instance are saved too
    instance.saveInstance().join();

    LevelData level = loader.levelStore().readLevel(); // null if the world was never saved
    // level.worldAge() == 48000, level.tags() holds the motd

    // fields Minestom does not own can be set directly; a later save carries them forward
    loader.levelStore()
            .writeLevel(level.toBuilder().levelName("Lobby").seed(42L).build());
}
try (PumpChunkLoader loader = new PumpChunkLoader(world, DIMENSION)) {
    InstanceContainer instance = instanceOf(loader); // the constructor restores the level
    return loader.levelStore().readLevel(); // name Lobby, and instance.getTag(motd) is set
}
```

### 2.5 Unloading and autosave

```java
try (PumpChunkLoader loader = new PumpChunkLoader(world, DIMENSION)) {
    InstanceContainer instance = instanceOf(loader);
    Chunk chunk = instance.loadChunk(0, 0).join();
    instance.setBlock(3, 41, 3, Block.GOLD_BLOCK);

    // no explicit save: unloading writes the chunk, entities included
    instance.unloadChunk(chunk);
    instance.loadChunk(0, 0).join(); // waits for that write, so it sees the gold

    instance.saveChunksToStorage().join(); // nothing changed since the load: not rewritten
    instance.saveChunksToStorage().join(); // still nothing

    return loader.stats().chunksWritten(); // 1: only the unload wrote
}
```

### 2.6 Custom blocks (machines)

```java
/** A machine is a block with a handler (its type) and NBT (its state): nothing else is needed. */
static final Key SMELTER = Key.key("pyrocube", "example_smelter");

static final BlockHandler SMELTER_HANDLER =
        new BlockHandler() {
            @Override
            public Key getKey() {
                return SMELTER;
            }
        };
```

```java
// register the handler before any chunk loads, or a placeholder keeps its data meanwhile
MinecraftServer.getBlockManager().registerHandler(SMELTER, () -> SMELTER_HANDLER);

CompoundBinaryTag state =
        CompoundBinaryTag.builder().putInt("progress", 37).putBoolean("running", true).build();
try (PumpChunkLoader loader = new PumpChunkLoader(world, DIMENSION)) {
    InstanceContainer instance = instanceOf(loader);
    instance.loadChunk(0, 0).join();
    instance.setBlock(4, 41, 4, Block.BLAST_FURNACE.withHandler(SMELTER_HANDLER).withNbt(state));
    instance.saveChunksToStorage().join();
}
try (PumpChunkLoader loader = new PumpChunkLoader(world, DIMENSION)) {
    InstanceContainer instance = instanceOf(loader);
    instance.loadChunk(0, 0).join();
    Block block = instance.getBlock(4, 41, 4);
    // block.handler() is SMELTER_HANDLER again, block.nbt() is the state
    return block.nbt();
}
```

### 2.7 Custom entities (mobs and NPCs)

The codec describes one kind of entity; the format stores position, rotation, UUID and tags itself.

```java
/** A custom NPC: a villager with a name. */
static final class Banker extends EntityCreature {
    final String name;

    Banker(UUID uuid, String name) {
        super(EntityType.VILLAGER, uuid);
        this.name = name;
    }
}

/** Describes bankers to the format. Position, rotation, UUID and tags are stored for you. */
static final class BankerCodec implements EntityCodec {
    @Override
    public Key id() {
        return Key.key("pyrocube", "banker"); // stored with every banker
    }

    @Override
    public boolean handles(Entity entity) {
        return entity instanceof Banker;
    }

    @Override
    public CompoundBinaryTag save(Entity entity) { // what is specific to a banker
        return CompoundBinaryTag.builder().putString("name", ((Banker) entity).name).build();
    }

    @Override
    public Entity create(PumpEntity stored) { // runs when the chunk loads
        return new Banker(stored.uuid(), stored.data().getString("name"));
    }
}
```

```java
UUID id = UUID.randomUUID();
try (PumpChunkLoader loader =
        new PumpChunkLoader(
                world,
                DIMENSION,
                // register every codec before the first chunk loads; one registry per loader
                PumpLoaderOptions.defaults()
                        .withEntities(new PumpEntities().register(new BankerCodec())))) {
    InstanceContainer instance = instanceOf(loader);
    instance.loadChunk(0, 0).join();
    new Banker(id, "Mira").setInstance(instance, new Pos(5.5, 41, 5.5)).join();

    instance.unloadChunk(instance.getChunk(0, 0)); // saved by the unload; no explicit save
}
try (PumpChunkLoader loader =
        new PumpChunkLoader(
                world,
                DIMENSION,
                PumpLoaderOptions.defaults()
                        .withEntities(new PumpEntities().register(new BankerCodec())))) {
    InstanceContainer instance = instanceOf(loader);
    instance.loadChunk(0, 0).join();

    // entities spawn when the chunk becomes part of the instance, a moment after loadChunk
    Entity banker = instance.getEntityByUuid(id);
    for (int i = 0; banker == null && i < 500; i++) {
        Thread.sleep(10);
        banker = instance.getEntityByUuid(id);
    }
    return ((Banker) banker).name; // "Mira", at the same position
}
```

### 2.8 A server

Start-up, a periodic autosave and the shutdown sequence, as the lobby does it:

```java
PumpChunkLoader loader = new PumpChunkLoader(world, DIMENSION);
InstanceContainer instance = instanceOf(loader);

// autosave: both calls run off the tick thread and return futures
MinecraftServer.getSchedulerManager()
        .buildTask(
                () -> {
                    instance.saveInstance();
                    instance.saveChunksToStorage();
                })
        .repeat(TaskSchedule.minutes(5))
        .schedule();

Runnable shutdown =
        () -> {
            instance.saveInstance().join();
            instance.saveChunksToStorage().join();
            try {
                loader.close();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
MinecraftServer.getSchedulerManager().buildShutdownTask(shutdown);
return shutdown;
```

## 3. Looking after a world

These take a world that was saved before (for instance by example 2.1).

### 3.1 Verify and compact

```java
Path dimension = world.resolve("dimensions/minecraft/overworld");

// reads and checksums every chunk, the level and the data files; writes nothing
PumpVerifier.Report report = PumpVerifier.verify(dimension, 4); // 4 threads
if (!report.clean()) {
    report.problems().forEach(System.out::println); // the file, the chunk, what is wrong
}

// with the server stopped: rewrite regions without their holes. A region with a damaged
// chunk is left alone; pass true to drop the damaged chunks (they are generated again)
PumpVerifier.CompactReport compacted = PumpVerifier.compact(dimension, false, 4);

// the same from a shell or a CI job: exit code 0 clean, 1 problems, 2 wrong arguments
PrintStream out = System.out;
int exit = PumpVerifyTool.run(new String[] {"verify", dimension.toString(), "--threads=4"}, out);
```

### 3.2 Backup while the server runs

```java
BackupReport report;
try (PumpChunkLoader loader =
        new PumpChunkLoader(world, LoaderExamples.DIMENSION)) { // the running server's loader
    // save first if the copy should hold the present state
    report = loader.backupTo(backups.resolve("monday")); // regions and level files
    // report.files(), report.bytes()

    // or without blocking the thread
    CompletableFuture<BackupReport> later = loader.backupToAsync(backups.resolve("tuesday"));
    later.join();
}

// a backup is a dimension directory: verify it, or restore it by copying it back
PumpVerifier.Report check = PumpVerifier.verify(backups.resolve("monday"), 4);
// check.clean() is true
```

### 3.3 A newer Minestom

```java
BiomeIds biomes = BiomeIds.of(MinecraftServer.process().biome());

// 1. on the OLD server version, before upgrading: write down what its ids mean
//    (or ./gradlew :core:internal:dumpStateTable -Pout=states-4000.txt)
StateTable.ofRunningServer(biomes).write(tableFile);

// 2. on the NEW version: read the table and install a migrator
StateTable old = StateTable.read(tableFile);
PumpLoaderOptions options =
        PumpLoaderOptions.defaults()
                // FAIL: a block that no longer exists fails the chunk, AIR: it becomes air
                .withMigrator(old.migrator(biomes, UnknownBlockPolicy.FAIL));

// 3. chunks of the old data version are remapped as they load and stored in the new
//    version when they are saved; a chunk of any other version is refused
try (PumpChunkLoader loader = new PumpChunkLoader(world, LoaderExamples.DIMENSION, options)) {
    LoaderExamples.instanceOf(loader).loadChunk(0, 0).join();
}
return old.dataVersion();
```

### 3.4 Anvil

```java
BiomeIds biomes = BiomeIds.of(MinecraftServer.process().biome()); // the ids of this Minestom
AnvilTranscoder transcoder = new AnvilTranscoder(biomes, UnknownBlockPolicy.FAIL);
WorldConverter converter = new WorldConverter(transcoder, PumpOptions.defaults());

// whole region directories, in parallel; a chunk that cannot be converted is listed, not fatal
ConversionReport toAnvil = converter.pumpToAnvil(pumpRegions, anvilRegions);
ConversionReport toPump = converter.anvilToPump(anvilRegions, convertedRegions);
// toPump.converted(), toPump.failed(), toPump.failures(), toPump.warnings()

// level.dat <-> level.pdat, which live in the parent of the region directories
LevelConverter.pumpToAnvil(pumpRegions.getParent(), anvilRegions.getParent(), PumpOptions.defaults());

// one chunk at a time
try (PumpStorage storage =
        PumpStorage.open(pumpRegions, PumpOptions.defaults().withReadOnly(true))) {
    PumpChunk chunk = storage.read(0, 0);
    Transcoded<CompoundBinaryTag> vanilla = transcoder.toAnvil(chunk); // chunk NBT
    Transcoded<PumpChunk> again = transcoder.toPump(vanilla.value()); // again.warnings(): problems
}

// the same as the command line tool: ./gradlew :core:internal:convertWorld -Pmode=anvil-to-pump ...
PumpConvertTool.run(
        new String[] {
            "anvil-to-pump", anvilRegions.toString(), viaTool.toString(), "--unknown-blocks=air"
        },
        System.out,
        biomes);
```

## 4. Command line

```
# Anvil <-> PUMP, one region directory at a time (the level.dat beside it is converted too)
./gradlew :core:internal:convertWorld -Pmode=anvil-to-pump -Psource=world/region \
    -Ptarget=world/dimensions/minecraft/overworld/region
./gradlew :core:internal:convertWorld -Pmode=pump-to-anvil -Psource=world/dimensions/minecraft/overworld/region \
    -Ptarget=out/region
#   extra options: --unknown-blocks=air  --level=6  --threads=8  --no-level

# check every chunk (exit code 0 clean, 1 problems, 2 wrong arguments)
./gradlew :core:internal:verifyWorld -Pmode=verify -Pdir=world/dimensions/minecraft/overworld

# with the server stopped: rewrite regions without their holes
./gradlew :core:internal:verifyWorld -Pmode=compact -Pdir=world/dimensions/minecraft/overworld
./gradlew :core:internal:verifyWorld -Pmode=compact -Pdir=<dir> -PextraArgs="--drop-damaged"

# before upgrading Minestom: write down what this version's block and biome ids mean
./gradlew :core:internal:dumpStateTable -Pout=states-4000.txt

# the tests (and so every example above) and the performance suite
./gradlew :core:internal:test
./gradlew :core:internal:perfTest
```
