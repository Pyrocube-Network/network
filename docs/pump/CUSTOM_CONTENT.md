# Custom blocks and entities

Runnable examples: machines in [EXAMPLES.md §2.6](EXAMPLES.md#26-custom-blocks-machines), NPCs in
[§2.7](EXAMPLES.md#27-custom-entities-mobs-and-npcs).

How a PUMP world keeps what your server adds to Minecraft: machines and other custom blocks,
custom mobs and NPCs. Everything is stored **inside the chunk it belongs to**, in fields the
specification already defines, so it commits atomically with the blocks around it, needs no extra
files and is preserved by any conforming implementation. The byte-level layout is in
[FORMAT.md §4.5](FORMAT.md#45-custom-blocks-and-entities); this page explains the model, shows how to
use it and lists what happens when things go wrong.

| | Custom block (machine) | Custom entity (mob, NPC) |
|---|---|---|
| Stored in | block entity list, spec §5.5 | custom data, key `pump:entities`, spec §5.6 |
| Identified by | the block handler key, `pyrocube:smelter` | the codec id, `pyrocube:banker` |
| State | the block's NBT | position, rotation, UUID, tags, and the codec's own compound |
| You write | a `BlockHandler`, registered in Minestom | an `EntityCodec`, registered in `PumpEntities` |
| Nothing registered | placeholder handler, data kept | not spawned, data kept |
| Restored | with the chunk, `onPlace` runs | right after the chunk is live |

## 1. Custom blocks

A custom block is a block state plus a `BlockHandler` and, usually, NBT. Nothing needs to be added to
the format for it: this is exactly what the block entity list of a chunk (§5.5) holds.

```java
public final class Smelter implements BlockHandler {
    public Key getKey() { return Key.key("pyrocube", "smelter"); }
    public boolean isTickable() { return true; }
    public void onPlace(Placement placement) {
        // runs for a new block AND for one restored from disk: keep what is there
        if (placement.getBlock().nbt() == null) { /* first placement, initialise */ }
    }
    public void tick(Tick tick) { /* advance the machine, write the state back, see below */ }
}

MinecraftServer.getBlockManager().registerHandler(Key.key("pyrocube", "smelter"), Smelter::new);
instance.setBlock(x, y, z, Block.BLAST_FURNACE
        .withHandler(handler)
        .withNbt(CompoundBinaryTag.builder().putInt("progress", 37).build()));
```

### What is stored

Every block of the chunk that has a handler, NBT or a vanilla block entity type becomes one compound:

```
{ id: "pyrocube:smelter",   // the handler's key (else the vanilla block entity type, else the block's key)
  x: 4, y: 70, z: 4,        // absolute world coordinates
  progress: 37, inventory: [...] }   // the block's NBT, as it is
```

The block state itself (`minecraft:blast_furnace[lit=false]`) is in the section's block palette like any
other block.

### What is restored

1. The chunk's sections are filled, so every block has its state.
2. For each block entity compound, the handler registered under `id` is attached
   (`BlockManager.getHandlerOrDummy`) and the NBT without `id`, `x`, `y`, `z` (and `keepPacked`) is set.
3. The block is placed with `Chunk.setBlock`, as for any block: `onPlace` runs and a handler whose
   `isTickable()` is true is ticked again.

A compound whose position is outside the chunk is skipped.

### Rules for machines

* **State lives in the block's NBT.** The format stores `block.nbt()`; it never looks inside your
  handler object. A machine that keeps its progress in a field must write it back with
  `instance.setBlock(pos, block.withNbt(state))` (typically from `tick`, or in a task that runs just
  before `saveChunksToStorage()`), or the field is lost.
* **`onPlace` is also the restore callback.** Initialise only when the NBT is absent.
* **Register handlers before the first chunk loads.** If `id` has no handler Minestom attaches a
  placeholder (`BlockHandler.Dummy`) and logs a warning. The placeholder keeps the key and the NBT, and
  saving writes both back unchanged, so removing a plugin for a while does not destroy its machines:
  they work again as soon as the handler is registered and the chunk is loaded.
* **Identity must survive in the handler or the NBT.** A block with neither handler nor NBT is an
  ordinary vanilla block and is stored as one.
* At most 65 536 block entities per chunk (spec §7.1).

Tests: `PumpChunkLoaderTest.blockHandlersArePreserved`; in `PumpEntitiesTest` a machine with a nested
inventory next to an NPC, and the placeholder round trip with a handler that is registered late.

## 2. Custom entities

Minestom does not persist entities. `PumpEntities` adds that for the kinds you describe with an
`EntityCodec`; every other entity (items, projectiles, anything without a codec) and every player is
not stored.

### The codec

```java
public final class BankerCodec implements EntityCodec {
    public Key id() { return Key.key("pyrocube", "banker"); }
    public boolean handles(Entity entity) { return entity instanceof Banker; }

    // what is specific to a Banker; position, rotation, UUID and tags are stored for you
    public CompoundBinaryTag save(Entity entity) {
        Banker banker = (Banker) entity;
        return CompoundBinaryTag.builder().putString("name", banker.name()).putInt("gold", banker.gold()).build();
    }

    // a new, unspawned entity with the stored UUID; rebuild metadata and AI exactly as the constructor does
    public Entity create(PumpEntity stored) {
        return new Banker(stored.uuid(), stored.data().getString("name"), stored.data().getInt("gold"));
    }
}
```

```java
PumpEntities entities = new PumpEntities()
        .register(new BankerCodec())
        .register(new GuardCodec());
PumpChunkLoader loader = new PumpChunkLoader(world, dimensionKey,
        PumpLoaderOptions.defaults().withEntities(entities));
InstanceContainer instance = instanceManager.createInstanceContainer(DimensionType.OVERWORLD, loader);
```

| Stored by `PumpEntities` | Stored by your `save` | Not stored |
|---|---|---|
| id of the codec, UUID, position, yaw, pitch, the entity's tag handler | anything else the entity needs: name, equipment, owner, dialogue state, ... | metadata, AI goals, velocity, passengers, active effects: `create` rebuilds them |

Relations between entities (owner, leash, passengers) must be stored as the other entity's UUID in
your own data and resolved after both are alive: a stored entity is spawned on its own.

### When things happen

```
 save:  chunk saved ──► for each entity of the chunk that a codec handles ──► PumpEntity ──► pump:entities
                                                                    + stored entities not spawned ──► pump:pending_entities

 load:  chunk read ──► entity records taken out of the chunk's tags and held aside
        chunk live (InstanceChunkLoadEvent) ──► for each record: codec.create ──► tags ──► setInstance(position)
```

* **Saving** runs with every chunk save: `saveChunk`, `saveChunks`, `instance.saveChunksToStorage()`.
  The entities of the chunk are read from Minestom's entity tracker, so they are exactly the ones
  that stand in the chunk at that moment. Players are never stored. An exception from your `save`
  aborts the save of that chunk with the exception: the file keeps its previous content, entities and
  blocks, rather than silently losing the entity.
* **Loading** spawns the entities asynchronously once Minestom has finished loading the chunk, on the
  virtual thread that loaded it, so they may not be in the instance yet when `loadChunk(..).join()`
  returns. Listen to `EntitySpawnEvent` to know when they are.
* **Unspawned entities stay in the file.** A record stays, unchanged, in `pump:pending_entities` and is
  tried again at the next load when its codec is not registered (a plugin was removed), the record is
  malformed, `create` throws or returns another UUID, or the spawn fails. Failures go to Minestom's
  exception manager, a missing codec is only logged as a warning. A record leaves the file when its
  entity is alive and later dies or is removed, or when it is a duplicate.
* **Duplicates.** If a stored UUID is already alive in the instance the stored copy is dropped. This
  is how the stale copy of an entity that crossed a chunk border between two saves disappears.
* **Unloading saves** (`PumpLoaderOptions.saveOnUnload`, on by default). Minestom removes the entities
  of an unloaded chunk right after firing `InstanceChunkUnloadEvent`; the loader takes the snapshot,
  entities and machines included, in that event, so what happened since the last save is kept. The
  write is asynchronous and a reload of the chunk waits for it, see
  [OPERATIONS.md](OPERATIONS.md#saving-a-chunk-when-it-unloads). With the option off, save a chunk
  before unloading it.

### Rules for codecs

* Register every codec **before the first chunk loads**. A codec registered later only applies to chunks
  loaded afterwards.
* One `PumpEntities` serves one loader, so one instance.
* `handles`, `save` and `create` run on the thread that saves or loads the chunk, which is normally
  not the tick thread, and concurrently for different chunks. They must be thread-safe: read from
  volatile fields, atomics or tags. If the entity's state is only consistent on the tick thread, keep a
  snapshot there and let `save` read the snapshot.
* The first registered codec whose `handles` says yes stores the entity.
* `create` must return an entity whose UUID is `stored.uuid()`; anything else is a failure.
* At most 65 536 entities per chunk, together with the unspawned ones.

### Failure behaviour in one table

| Situation | Result |
|---|---|
| no codec for the stored id | entity stays in the file, warning logged, spawned when a codec exists |
| record malformed (no `UUID`, `Pos` of the wrong shape, non finite numbers) | stays in the file, reported |
| `create` throws, or returns another UUID | stays in the file, reported |
| spawn fails (instance not registered, event cancelled) | stays in the file |
| UUID already alive in the instance | stored copy dropped |
| `save` throws | the chunk is not saved; the file keeps its previous content |
| more than 65 536 entities in a chunk | the chunk is not saved (`PumpLimitException`) |
| the file has more than 65 536 records | the chunk is treated as damaged, `CorruptChunkPolicy` decides |

## 3. Interoperability

* Both features use only parts of the specification that every implementation must handle: the block
  entity list (§5.5) and the custom data block (§5.6, "readers SHALL preserve this compound").
  An implementation that does not know `pump:entities` does not spawn the entities, and the
  specification requires it to preserve the record when it rewrites the chunk.
* The key prefix `pump:` is used by this module. Put your own chunk data under your own namespace.
  The keys `pump:entities` and `pump:pending_entities` are reserved: a `PumpChunkLoader` takes them
  out of the chunk's tag handler on load and writes them on save.
* `anvil-to-pump` and `pump-to-anvil` keep the entity keys: `pump-to-anvil` writes any custom data
  key as a root tag of the Anvil chunk, from where `anvil-to-pump` reads it back
  (`AnvilTranscoderTest.persistedEntitiesSurviveTheTripThroughAnvil`). The entities are not
  vanilla entities and do not appear in `entities/r.X.Z.mca`; vanilla ignores the tag and discards it
  when it next saves the chunk.
* Vanilla entities that the converter put in `anvil:entities` (see [USAGE.md](USAGE.md#3-anvil-conversion))
  are a different thing: they are kept and written back but not spawned.
* The compound uses the key names and types vanilla uses for entities (`id`, `UUID`, `Pos`,
  `Rotation`), so tools that understand vanilla entity NBT can read the records. This module's own
  keys, `pump:tags` and `pump:data`, are prefixed because vanilla uses `Tags` for something else.

## 4. Known limits

* An entity belongs to the chunk it stands in when that chunk is saved. After it crosses a border it
  has two records, in the old and the new chunk, until the old chunk is saved again. If both chunks
  load, the first record spawns it and the other is dropped (same UUID); if only the old one loads, the
  entity reappears at its old position. Saving all loaded chunks together, which
  `instance.saveChunksToStorage()` does, avoids the stale record.
* An entity that dies within the few microseconds between its spawn and the end of the loader's own
  bookkeeping, and whose chunk is saved in that window, comes back at the next load.
* Entities are written when their chunk is, not when they change: a crash loses what happened since the
  last save, exactly as for blocks.
* No migration of codec data: a codec reads what it wrote. Version your own compound (`"v": 2`).
