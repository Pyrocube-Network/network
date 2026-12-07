package net.pyrocube.core.internal.pump.examples;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.pyrocube.core.internal.pump.chunk.Biomes;
import net.pyrocube.core.internal.pump.chunk.BlockStates;
import net.pyrocube.core.internal.pump.chunk.ChunkStatus;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.chunk.PumpSection;
import net.pyrocube.core.internal.pump.chunk.ScheduledTick;
import net.pyrocube.core.internal.pump.level.PlayerDataStore;
import net.pyrocube.core.internal.pump.level.PumpDataStore;
import net.pyrocube.core.internal.pump.region.ChunkPos;
import net.pyrocube.core.internal.pump.region.Durability;
import net.pyrocube.core.internal.pump.region.PumpOptions;
import net.pyrocube.core.internal.pump.region.PumpStats;
import net.pyrocube.core.internal.pump.region.PumpStorage;
import net.pyrocube.core.internal.pump.region.RegionPos;

/**
 * Using the format without Minestom: the chunk model, {@link PumpStorage}, {@link PumpDataStore}
 * and {@link PlayerDataStore}. Each method is one example; the code between the {@code example}
 * markers is what {@code docs/pump/EXAMPLES.md} shows. {@code ExamplesTest} runs every method.
 */
final class StorageExamples {
    private StorageExamples() {}

    /** A chunk with 24 sections, written, read back, tested for and deleted. */
    static PumpChunk writeAndRead(Path dir) throws Exception {
        // example:begin storage-basics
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
        // example:end storage-basics
    }

    /** Everything a chunk can carry: blocks, light, heightmaps, ticks, block entities, custom data. */
    static PumpChunk everythingInAChunk(Path dir) throws Exception {
        // example:begin chunk-model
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
        // example:end chunk-model
    }

    /** Many chunks, futures, enumeration and statistics. */
    static PumpStats batchesAndAsync(Path dir) throws Exception {
        // example:begin storage-batches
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
        // example:end storage-batches
    }

    /** The knobs of {@link PumpOptions}. */
    static PumpChunk options(Path dir) throws Exception {
        // example:begin storage-options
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
        // example:end storage-options
    }

    /** Named compounds: the same store that keeps {@code level.pdat}. */
    static CompoundBinaryTag dataStore(Path dir) throws Exception {
        // example:begin data-store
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
        // example:end data-store
    }

    /** One compound per player. */
    static CompoundBinaryTag playerData(Path world) throws Exception {
        // example:begin player-data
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
        // example:end player-data
    }
}
