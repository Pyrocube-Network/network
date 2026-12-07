package net.pyrocube.core.internal.pump.examples;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityCreature;
import net.minestom.server.entity.EntityType;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.BlockHandler;
import net.minestom.server.tag.Tag;
import net.minestom.server.timer.TaskSchedule;
import net.minestom.server.world.DimensionType;
import net.pyrocube.core.internal.pump.chunk.ChunkStatus;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.chunk.ScheduledTick;
import net.pyrocube.core.internal.pump.entity.PumpEntity;
import net.pyrocube.core.internal.pump.level.LevelData;
import net.pyrocube.core.internal.pump.minestom.CorruptChunkPolicy;
import net.pyrocube.core.internal.pump.minestom.DataVersionPolicy;
import net.pyrocube.core.internal.pump.minestom.EntityCodec;
import net.pyrocube.core.internal.pump.minestom.PumpChunkHooks;
import net.pyrocube.core.internal.pump.minestom.PumpChunkLoader;
import net.pyrocube.core.internal.pump.minestom.PumpEntities;
import net.pyrocube.core.internal.pump.minestom.PumpLoaderOptions;
import net.pyrocube.core.internal.pump.region.PumpOptions;

/**
 * The Minestom loader: lifecycle, options, hooks, level data, custom blocks and entities. {@code
 * MinecraftServer.init()} must have run, a real server has done that already.
 */
final class LoaderExamples {
    private LoaderExamples() {}

    // example:begin instance-helper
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
    // example:end instance-helper

    /** Create, change, save, restart, read back. Returns the block after the restart. */
    static int lifecycle(Path world) throws Exception {
        // example:begin loader-lifecycle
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
        // example:end loader-lifecycle
    }

    /** Loader options and policies. */
    static PumpChunk options(Path world) throws Exception {
        // example:begin loader-options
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
        // example:end loader-options
    }

    /** Scheduled ticks, which Minestom does not have, kept with the chunk through a hook. */
    static List<ScheduledTick> hooks(Path world) throws Exception {
        // example:begin loader-hooks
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
        // example:end loader-hooks
    }

    /** What level.pdat keeps: world age, tags, name, seed, clocks, weather, border. */
    static LevelData levelData(Path world) throws Exception {
        // example:begin level-data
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
        // example:end level-data
    }

    /** Unloading saves, and a save skips chunks that did not change. Returns chunks written. */
    static long unloadAndAutosave(Path world) throws Exception {
        // example:begin unload-and-autosave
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
        // example:end unload-and-autosave
    }

    // example:begin machine-handler
    /** A machine is a block with a handler (its type) and NBT (its state): nothing else is needed. */
    static final Key SMELTER = Key.key("pyrocube", "example_smelter");

    static final BlockHandler SMELTER_HANDLER =
            new BlockHandler() {
                @Override
                public Key getKey() {
                    return SMELTER;
                }
            };
    // example:end machine-handler

    /** A machine keeps its state across a restart. Returns the NBT of the block afterwards. */
    static CompoundBinaryTag machines(Path world) throws Exception {
        // example:begin machines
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
        // example:end machines
    }

    // example:begin npc-codec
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
    // example:end npc-codec

    /** An NPC keeps its place and its data across an unload and a restart. Returns its name. */
    static String npcs(Path world) throws Exception {
        // example:begin npcs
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
        // example:end npcs
    }

    /** What a server's startup and shutdown look like, with a periodic autosave. */
    static Runnable serverWiring(Path world) {
        // example:begin server-wiring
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
        // example:end server-wiring
    }
}
