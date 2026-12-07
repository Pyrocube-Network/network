# Worlds: the api for servers

A server keeps its world on disk with **one dependency, `core:api`**, and imports nothing but
`net.pyrocube.core.api` and Minestom. Everything is behind a few types in
`net.pyrocube.core.api.world`; the implementation (the [PUMP world format](../pump/USAGE.md)) is in
`core:internal`, which every server has at runtime, and is found with a `ServiceLoader`. A server
cannot even see the `core:internal` classes (PUMP included) at compile time.

```
core:api       World, WorldConfig, NbtStore, EntityCodec, Worlds, PyroServer.openWorld     <- servers use this
core:internal  PumpWorldService, the implementation of the above, and in its pump package   <- runtime only
               the world format, the loader, the tools
```

A server module that uses the `network.minestom-server` plugin has this already. Any other module
that wants worlds needs

```kotlin
dependencies {
    compileOnly(project(":core:api"))
    runtimeOnly(project(":core:internal"))
}
```

## Quick start

```java
/** A server: its world is saved while it runs and saved and closed when it stops. */
static final class LobbyServer extends PyroServer {
    private InstanceContainer lobby;

    LobbyServer() {
        super("lobby");
    }

    @Override
    protected void onInitialize() {
        // WORLD_DIR (default "world"), the overworld, autosave every 5 minutes
        lobby = openWorld(DimensionType.OVERWORLD).instance();
        // used where the world has no chunk yet
        lobby.setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
        MinecraftServer.getGlobalEventHandler()
                .addListener(
                        AsyncPlayerConfigurationEvent.class,
                        event -> {
                            event.setSpawningInstance(lobby);
                            event.getPlayer().setRespawnPoint(new Pos(0, 41, 0));
                        });
    }

    public static void main(String[] args) {
        new LobbyServer().start();
    }
}
```

That is all a server needs. `openWorld` creates the Minestom instance with the world behind it,
restores what was saved (blocks, world age and clocks, weather, border, tags of the instance, custom
blocks, entities) and then:

| When | What happens, without any code |
|---|---|
| a chunk is unloaded | it is saved, entities included, before Minestom removes them |
| every autosave interval (5 minutes) | everything is saved, chunks that did not change since they were loaded or last saved are left out |
| the server stops | `onStop()` runs, then every world is saved and closed, last opened first |
| a chunk is damaged | it is reported and generated again (`onDamagedChunk` changes that) |
| a chunk was written by another Minecraft version | it is refused (`onOtherVersion`, or an [upgrade](#upgrading-minecraft)) |

`openWorld(dimension)` uses the directory of the `WORLD_DIR` environment variable (default `world`)
and the defaults of the table below; `openWorld(config)` takes a [`WorldConfig`](#configuration).

## Configuration

```java
WorldConfig config =
        WorldConfig.builder(directory, DimensionType.OVERWORLD)
                .autosave(Duration.ofMinutes(2)) // default 5, noAutosave() for never
                .compressionLevel(6) // Zstandard, higher is smaller and slower
                .parallelism(4) // threads for compression and decoding
                .saveOnUnload(true) // a chunk is saved when Minestom unloads it (default)
                .skipUnchanged(true) // an autosave writes only what changed (default)
                .onDamagedChunk(WorldConfig.OnDamagedChunk.REGENERATE) // or FAIL
                .onOtherVersion(WorldConfig.OnOtherVersion.REJECT) // or ACCEPT
                .build();

// in a PyroServer: World nether = openWorld(config);
// anywhere else:   World nether = Worlds.open(config);
```

| Setting | Default | Meaning |
|---|---|---|
| `autosave` | 5 minutes | how often everything is saved; `noAutosave()` for never. A world is saved on unload and on close anyway |
| `compressionLevel` | Zstandard default | higher is smaller and slower |
| `parallelism` | number of processors | threads for compression and decoding |
| `readOnly` | `false` | never writes, never creates a file, never locks: inspect a world that another process is running |
| `saveOnUnload` | `true` | save a chunk when Minestom unloads it |
| `skipUnchanged` | `true` | leave unchanged chunks out of a save. A chunk's `LastUpdate` is then the world age of the last save that **changed** it |
| `onDamagedChunk` | `REGENERATE` | `FAIL` throws instead and keeps the damaged bytes for recovery |
| `onOtherVersion` | `REJECT` | `ACCEPT` loads chunks of another Minecraft version as they are |
| `entity(codec)` | none | the [entities](#custom-entities) to keep |
| `migrateFrom(table, unknown)` | none | [upgrade](#upgrading-minecraft) older chunks while loading |

Each `openWorld` opens one dimension: its regions and level are in
`<directory>/dimensions/<namespace>/<value>`. Player data (`<directory>/playerdata`) and your own
data (`<directory>/data`) belong to the directory, not to a dimension, because a player moves
between dimensions: open the overworld, the nether and the end on the same directory and
`players()` and `data()` are the same store in all of them (the first world to open decides its
compression and read-only setting). Only one process may have a directory open.

## A world without a server class

For tests, tools or a second world, `Worlds.open` does what `openWorld` does, without the automatic
close. Close it yourself.

```java
WorldConfig config = WorldConfig.of(directory, DimensionType.OVERWORLD);

World world = Worlds.open(config);
world.instance().setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
world.instance().loadChunk(0, 0).join();
world.instance().setBlock(3, 41, 3, Block.GOLD_BLOCK);
world.save().join(); // everything is durable when the future completes
world.close(); // saves again, releases the files, stops the autosave

World again = Worlds.open(config); // the same world, as it was
again.instance().loadChunk(0, 0).join();
int block = again.instance().getBlock(3, 41, 3).stateId(); // gold
again.close();
```

## Custom blocks (machines)

Nothing is needed but a `BlockHandler`: the handler key and the block's NBT are saved with the chunk,
so a machine keeps its type and its state. Register the handler before the first chunk loads. A
machine whose handler is missing (a plugin was removed) keeps its data and works again when the
handler is registered.

```java
/** A machine is a block with a handler (its type) and NBT (its state). Nothing else is needed. */
static final Key SMELTER = Key.key("pyrocube", "smelter");

static final BlockHandler SMELTER_HANDLER =
        new BlockHandler() {
            @Override
            public Key getKey() {
                return SMELTER;
            }
        };
```

```java
// register the handler before the first chunk loads
MinecraftServer.getBlockManager().registerHandler(SMELTER, () -> SMELTER_HANDLER);

CompoundBinaryTag state = CompoundBinaryTag.builder().putInt("progress", 37).build();
world.instance()
        .setBlock(4, 41, 4, Block.BLAST_FURNACE.withHandler(SMELTER_HANDLER).withNbt(state));
```

State lives in the block's NBT, never in a field of the handler: the world stores the NBT, it does
not look inside the handler object. Write progress back with `withNbt` (from `tick`, or before a
save).

## Custom entities

Minestom does not persist entities. An `EntityCodec` describes a kind of mob or NPC to the world; the
world stores its position, rotation, UUID and tags itself.

```java
/** A custom NPC. */
static final class Banker extends EntityCreature {
    final String name;

    Banker(UUID uuid, String name) {
        super(EntityType.VILLAGER, uuid);
        this.name = name;
    }
}

/** Position, rotation, UUID and tags are stored for you; the codec adds what is specific. */
static final class BankerCodec implements EntityCodec {
    @Override
    public Key id() {
        return Key.key("pyrocube", "banker");
    }

    @Override
    public boolean handles(Entity entity) {
        return entity instanceof Banker;
    }

    @Override
    public CompoundBinaryTag save(Entity entity) {
        return CompoundBinaryTag.builder().putString("name", ((Banker) entity).name).build();
    }

    @Override
    public Entity create(StoredEntity stored) {
        // stored.uuid(), stored.position(), stored.data(): what save returned
        return new Banker(stored.uuid(), stored.data().getString("name"));
    }
}
```

```java
WorldConfig config =
        WorldConfig.builder(directory, DimensionType.OVERWORLD)
                .entity(new BankerCodec()) // every codec, before the first chunk loads
                .build();
World world = Worlds.open(config);

// a banker in the world is saved with its chunk, also when the chunk unloads, and is
// back, at the same place, when the chunk loads again
new Banker(UUID.randomUUID(), "Mira").setInstance(world.instance(), new Pos(5.5, 41, 5.5));
```

* Players and entities no codec handles are not stored.
* An entity is spawned again when its chunk loads, a moment after `loadChunk` returns (listen to
  `EntitySpawnEvent`).
* An entity whose codec is missing stays in the file, unspawned, and comes back when a codec with
  that id is registered.
* A codec must be thread safe: `handles` and `save` run on the thread that saves the chunk, `create`
  on the one that loads it.

## Player data and your own data

`world.players()` and `world.data()` are an `NbtStore`: durable compounds, one per key, replaced
atomically (a crash leaves the old or the new one), with the previous version kept as a backup and a
checksum on every file. `update` is the read-modify-write that two threads need.

```java
// one compound per player, kept in <world>/playerdata/<uuid>.pdat
CompoundBinaryTag saved = world.players().load(player); // null for a new player
world.players().save(player, CompoundBinaryTag.builder().putInt("coins", 10).build());

// a quit and an autosave at the same moment cannot overwrite each other
world.players().update(player, tag -> tag.putInt("coins", tag.getInt("coins") + 5));

// everything blocking has a twin that returns a future
world.players().updateAsync(player, tag -> tag.putInt("coins", tag.getInt("coins") + 5)).join();

// data of your own, by name, kept in <world>/data/<name>.pdat
world.data().update("islands", tag -> tag.putInt("count", tag.getInt("count") + 1));
List<String> names = world.data().keys(); // ["islands"]

int coins = world.players().load(player).getInt("coins"); // 20
```

| Method | |
|---|---|
| `load(key)` | the compound, `null` if none |
| `save(key, tag)` | replaces it atomically |
| `update(key, change)` | applies `change` to the stored compound (an empty one if none) under the lock of the key; returns what was stored |
| `delete(key)`, `exists(key)`, `keys()` | |
| `loadAsync`, `saveAsync`, `updateAsync`, `deleteAsync` | the same on a virtual thread |

Players are keyed by `UUID`, data by a name of letters, digits, `_`, `.` and `-` (anything else
throws `IllegalArgumentException`).

## Backup, verify, compact

```java
// save first if the copy should hold the present state
world.save().join();

// the same layout as the world directory: regions, level, playerdata, data
World.Backup backup = world.backup(target.resolve("monday")); // backup.files(), backup.bytes()
world.backupAsync(target.resolve("tuesday")).join(); // or without blocking the thread

// exact for a backup; a live world can report a chunk that was rewritten meanwhile
Worlds.Check check = Worlds.verify(target.resolve("monday"));
// check.clean(), check.chunks(), check.problems(): one line each, with file and chunk
```

* `world.backup(dir)` copies what is **saved** while the world is in use. Each region file is copied
  as one consistent state and each data file under its own lock; it is not one instant for the
  whole world, so save first and avoid writes if you need that. The target must not hold the files
  already (`FileAlreadyExistsException`). Restoring is copying the directory back with the server
  stopped.
* `Worlds.verify` is exact for a stopped world or a backup. On a live world it can report a chunk
  that was rewritten during the check, run it again.

```java
// a world, dimension or region directory; every chunk is decoded and checksummed
Worlds.Check check = Worlds.verify(directory);
if (!check.clean()) {
    check.problems().forEach(System.out::println); // "dimensions/minecraft/overworld: r.0.0.pump: chunk 3, 4: ..."
}

// with the server stopped: give back the space of free sectors. A region with a damaged
// chunk is left alone, unless dropDamaged is true: the damaged chunks are then discarded
// and generated again
Worlds.Compaction compaction = Worlds.compact(directory, false);
// compaction.regionsRewritten(), compaction.bytesBefore(), compaction.bytesAfter()
```

## Upgrading Minecraft

Chunks store block and biome **ids**, which can mean other things after a Minestom update, so a chunk
of another Minecraft version is refused by default. To keep a world across an update, write down
what the ids mean while still on the old version, and give the file to the new one.

```java
// 1. on the OLD server version, before upgrading: write down what its ids mean
Worlds.writeStateTable(table); // table.txt

// 2. on the NEW version: chunks of that version are upgraded while they load, and stored
//    upgraded when they are saved. A chunk of any other version is refused.
WorldConfig config =
        WorldConfig.builder(directory, DimensionType.OVERWORLD)
                // AIR: a block that no longer exists becomes air; FAIL: the chunk fails
                .migrateFrom(table, WorldConfig.UnknownBlocks.FAIL)
                .build();
```

Block states, biomes and scheduled tick targets are remapped by name. The NBT of block entities and
entities is not touched (your codecs can read old data themselves). A table that describes another
version than the chunk's is refused rather than scrambling blocks, and a failed migration never
regenerates the chunk: the load fails and the stored chunk stays as it is. More in
[OPERATIONS.md](../pump/OPERATIONS.md#4-moving-a-world-to-a-newer-minestom).

## Converting from and to Anvil

```java
// the region directories; the level.dat / level.pdat beside them is converted too
Worlds.Conversion export =
        Worlds.pumpToAnvil(pumpRegions, anvilRegions, WorldConfig.UnknownBlocks.FAIL);

Worlds.Conversion imported =
        Worlds.anvilToPump(anvilRegions, importedRegions, WorldConfig.UnknownBlocks.AIR);
// imported.converted(), imported.failed(), imported.failures(), imported.levelConverted()
```

A chunk that cannot be converted is listed in `failures()` and skipped; the rest is converted. The
result is valid for the Minecraft version of the server that converted it.

## Threading and errors

* Every method of `World`, `NbtStore` and `Worlds` may be called from any thread. Saving, backup and
  the store methods block on the disk; from the tick thread use `save()`, `backupAsync` and the
  `...Async` methods, which return futures.
* `World.close()` is safe to call twice and waits for saves in progress.
* `Worlds.open` throws `IllegalArgumentException` for a configuration the storage refuses (two codecs
  with one id, a bad compression level) and `UncheckedIOException` if the state table cannot be read.
  Nothing is left open when it throws.
* A second process on the same directory is refused with an exception when it first touches a
  region or a data file.
* `Worlds.*` tools and `World.backup` throw `IOException`; the futures complete exceptionally with it.

## What is not in the api

The api is what a server needs. The full library, `net.pyrocube.core.internal.pump` in `core:internal`, has more, for tools and for code that
is not a server:

* the chunk model (`PumpChunk`) and `PumpStorage`, to read and write chunks without Minestom;
* per chunk hooks (scheduled ticks and other extra data), the `level.pdat` fields Minestom does not
  own (name, seed, spawn), a loader per dimension of your own;
* the command line tools.

See [the PUMP documentation](../pump/USAGE.md) and its [examples](../pump/EXAMPLES.md). Ask for the
part you need to be added to `net.pyrocube.core.api.world` rather than depending on `core:internal`.
