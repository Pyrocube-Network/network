package net.pyrocube.core.internal.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Stream;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityCreature;
import net.minestom.server.entity.EntityType;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.BlockHandler;
import net.minestom.server.world.DimensionType;
import net.pyrocube.core.api.log.Log;
import net.pyrocube.core.api.world.EntityCodec;
import net.pyrocube.core.api.world.NbtStore;
import net.pyrocube.core.api.world.StoredEntity;
import net.pyrocube.core.api.world.World;
import net.pyrocube.core.api.world.WorldConfig;
import net.pyrocube.core.api.world.Worlds;
import net.pyrocube.core.internal.pump.chunk.Biomes;
import net.pyrocube.core.internal.pump.chunk.BlockStates;
import net.pyrocube.core.internal.pump.chunk.ChunkStatus;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.chunk.PumpSection;
import net.pyrocube.core.internal.pump.region.PumpOptions;
import net.pyrocube.core.internal.pump.region.PumpStorage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The api of {@code core:api} as a server uses it, over the PUMP implementation. */
class PumpWorldServiceTest {
    @TempDir Path dir;

    @BeforeAll
    static void bootstrap() {
        MinecraftServer.init();
    }

    private WorldConfig.Builder config(String name) {
        return WorldConfig.builder(dir.resolve(name), DimensionType.OVERWORLD).noAutosave();
    }

    private static World open(WorldConfig config) {
        World world = Worlds.open(config);
        world.instance().setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
        return world;
    }

    private static final Path REGION = Path.of("dimensions/minecraft/overworld/region");

    // ---------------------------------------------------------------------------------------
    // Opening, saving, closing
    // ---------------------------------------------------------------------------------------

    @Test
    void aWorldKeepsItsBlocksAndItsLevelAcrossARestartWithoutAnExplicitSave() {
        WorldConfig config = config("w").build();
        World first = open(config);
        first.instance().loadChunk(0, 0).join();
        first.instance().setBlock(3, 41, 3, Block.GOLD_BLOCK);
        first.instance().setWorldAge(777);
        first.close(); // the only save
        first.close(); // harmless

        World second = open(config);
        second.instance().loadChunk(0, 0).join();
        assertEquals(Block.GOLD_BLOCK.stateId(), second.instance().getBlock(3, 41, 3).stateId());
        assertEquals(777, second.instance().getWorldAge());
        second.close();
    }

    @Test
    void theDirectoriesAreWhereTheyAreDocumented() {
        World world = open(config("w").build());
        assertEquals(dir.resolve("w"), world.directory());
        assertEquals(dir.resolve("w").resolve("dimensions/minecraft/overworld"), world.dimensionDirectory());
        world.close();
    }

    @Test
    void saveReturnsAFutureThatCompletesWhenTheChunksAreDurable() throws Exception {
        World world = open(config("w").build());
        for (int x = 0; x < 3; x++) world.instance().loadChunk(x, 0).join();
        world.save().join();

        Worlds.Check check = Worlds.verify(world.dimensionDirectory()); // nothing is writing
        assertTrue(check.clean(), check.problems().toString());
        assertEquals(3, check.chunks());
        assertTrue(Files.exists(world.dimensionDirectory().resolve("level.pdat")));
        world.close();
    }

    @Test
    void statsCountWhatTheStorageDid() {
        WorldConfig config = config("w").build();
        World world = open(config);
        world.instance().loadChunk(0, 0).join();
        world.save().join();
        assertEquals(1, world.stats().chunksWritten());
        assertTrue(world.stats().storedBytes() > 0);
        world.close();

        World again = open(config);
        again.instance().loadChunk(0, 0).join();
        assertEquals(1, again.stats().chunksRead());
        again.close();
    }

    @Test
    void anUnusedWorldCreatesNoStoreDirectories() {
        open(config("w").build()).close();
        assertFalse(Files.exists(dir.resolve("w/playerdata")));
        assertFalse(Files.exists(dir.resolve("w/data")));
    }

    // ---------------------------------------------------------------------------------------
    // Autosave
    // ---------------------------------------------------------------------------------------

    /** Runs the scheduler by hand, a test has no ticking server, until {@code done}. */
    private static void tickUntil(java.util.function.BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            MinecraftServer.getSchedulerManager().process();
            Thread.sleep(20);
        }
    }

    @Test
    void anAutosaveSavesWhatChangedWhileTheWorldIsOpen() throws Exception {
        World world = open(config("w").autosave(Duration.ofMillis(50)).build());
        world.instance().loadChunk(0, 0).join();
        tickUntil(() -> world.stats().chunksWritten() > 0);
        assertEquals(1, world.stats().chunksWritten());

        long written = world.stats().chunksWritten();
        Thread.sleep(150);
        MinecraftServer.getSchedulerManager().process();
        Thread.sleep(150);
        assertEquals(written, world.stats().chunksWritten(), "an unchanged chunk is not written again");

        world.instance().setBlock(3, 41, 3, Block.GOLD_BLOCK);
        tickUntil(() -> world.stats().chunksWritten() > written);
        assertEquals(written + 1, world.stats().chunksWritten());
        world.close();
    }

    @Test
    void noAutosaveMeansNothingIsSavedUntilAskedTo() throws Exception {
        World world = open(config("w").build());
        world.instance().loadChunk(0, 0).join();
        Thread.sleep(100);
        MinecraftServer.getSchedulerManager().process();
        Thread.sleep(100);
        assertEquals(0, world.stats().chunksWritten());
        world.close();
    }

    @Test
    void aClosedWorldStopsItsAutosave() throws Exception {
        World world = open(config("w").autosave(Duration.ofMillis(30)).build());
        world.instance().loadChunk(0, 0).join();
        world.close();
        long written = world.stats().chunksWritten();
        Thread.sleep(100);
        MinecraftServer.getSchedulerManager().process(); // would save into a closed storage
        Thread.sleep(100);
        assertEquals(written, world.stats().chunksWritten());
    }

    // ---------------------------------------------------------------------------------------
    // Custom blocks and entities
    // ---------------------------------------------------------------------------------------

    private static final Key SMELTER = Key.key("pyrocube", "api_smelter");

    private static final BlockHandler SMELTER_HANDLER =
            new BlockHandler() {
                @Override
                public Key getKey() {
                    return SMELTER;
                }
            };

    @Test
    void aMachineKeepsItsHandlerAndItsStateWithNothingButAHandler() {
        MinecraftServer.getBlockManager().registerHandler(SMELTER, () -> SMELTER_HANDLER);
        CompoundBinaryTag state = CompoundBinaryTag.builder().putInt("progress", 37).build();
        WorldConfig config = config("w").build();

        World first = open(config);
        first.instance().loadChunk(0, 0).join();
        first.instance().setBlock(4, 41, 4, Block.BLAST_FURNACE.withHandler(SMELTER_HANDLER).withNbt(state));
        first.close();

        World second = open(config);
        second.instance().loadChunk(0, 0).join();
        Block block = second.instance().getBlock(4, 41, 4);
        assertSame(SMELTER_HANDLER, block.handler());
        assertEquals(state, block.nbt());
        second.close();
    }

    private static void assertSame(Object expected, Object actual) {
        org.junit.jupiter.api.Assertions.assertSame(expected, actual);
    }

    static final class Banker extends EntityCreature {
        final String name;
        final Pos storedAt;

        Banker(UUID uuid, String name, Pos storedAt) {
            super(EntityType.VILLAGER, uuid);
            this.name = name;
            this.storedAt = storedAt;
        }
    }

    private static EntityCodec bankers() {
        return new EntityCodec() {
            public Key id() {
                return Key.key("pyrocube", "banker");
            }

            public boolean handles(Entity entity) {
                return entity instanceof Banker;
            }

            public CompoundBinaryTag save(Entity entity) {
                return CompoundBinaryTag.builder().putString("name", ((Banker) entity).name).build();
            }

            public Entity create(StoredEntity stored) {
                return new Banker(stored.uuid(), stored.data().getString("name"), stored.position());
            }
        };
    }

    @Test
    void anEntityOfACodecSurvivesAnUnloadAndARestart() throws Exception {
        UUID id = UUID.randomUUID();
        Pos at = new Pos(5.5, 41, 6.5, 90f, 10f);

        World first = open(config("w").entity(bankers()).build());
        first.instance().loadChunk(0, 0).join();
        new Banker(id, "Mira", at).setInstance(first.instance(), at).join();
        first.instance().unloadChunk(first.instance().getChunk(0, 0)); // saved by the unload
        first.close();

        World second = open(config("w").entity(bankers()).build());
        second.instance().loadChunk(0, 0).join();
        Entity back = null;
        for (int i = 0; back == null && i < 500; i++) {
            Thread.sleep(10);
            back = second.instance().getEntityByUuid(id);
        }
        Banker banker = assertInstanceOf(Banker.class, back);
        assertEquals("Mira", banker.name);
        assertEquals(at, banker.storedAt, "the codec is told where it stood");
        assertEquals(at, banker.getPosition());
        second.close();
    }

    @Test
    void anEntityWhoseCodecIsMissingIsNotLost() throws Exception {
        UUID id = UUID.randomUUID();
        World first = open(config("w").entity(bankers()).build());
        first.instance().loadChunk(0, 0).join();
        new Banker(id, "Mira", Pos.ZERO).setInstance(first.instance(), new Pos(1.5, 41, 1.5)).join();
        first.close();

        World without = open(config("w").build()); // the plugin was removed for a while
        without.instance().loadChunk(0, 0).join();
        Thread.sleep(100);
        assertNull(without.instance().getEntityByUuid(id));
        without.close();

        World withAgain = open(config("w").entity(bankers()).build());
        withAgain.instance().loadChunk(0, 0).join();
        Entity back = null;
        for (int i = 0; back == null && i < 500; i++) {
            Thread.sleep(10);
            back = withAgain.instance().getEntityByUuid(id);
        }
        assertNotNull(back);
        withAgain.close();
    }

    @Test
    void twoCodecsWithTheSameIdAreRefusedAndTheWorldIsNotLeftOpen() {
        WorldConfig twice = config("w").entity(bankers()).entity(bankers()).build();
        assertThrows(IllegalArgumentException.class, () -> Worlds.open(twice));
        open(config("w").build()).close(); // the directory is usable
    }

    // ---------------------------------------------------------------------------------------
    // Player and plugin data
    // ---------------------------------------------------------------------------------------

    private static CompoundBinaryTag coins(int n) {
        return CompoundBinaryTag.builder().putInt("coins", n).build();
    }

    @Test
    void playerDataIsKeptPerUuidAcrossARestart() throws Exception {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        WorldConfig config = config("w").build();
        World first = open(config);
        NbtStore<UUID> players = first.players();
        assertNull(players.load(a));
        assertFalse(players.exists(a));
        players.save(a, coins(1));
        players.save(b, coins(2));
        assertEquals(coins(1), players.load(a));
        assertEquals(List.of(a, b).stream().sorted().toList(), players.keys());
        assertTrue(players.delete(b));
        assertFalse(players.delete(b));
        first.close();

        World second = open(config);
        assertEquals(coins(1), second.players().load(a));
        assertNull(second.players().load(b));
        assertTrue(Files.exists(dir.resolve("w/playerdata").resolve(a + ".pdat")));
        second.close();
    }

    @Test
    void concurrentUpdatesOfOnePlayerNeverLoseOne() throws Exception {
        UUID id = UUID.randomUUID();
        World world = open(config("w").build());
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            all.add(world.players().updateAsync(id, t -> t.putInt("coins", t.getInt("coins") + 1)));
        }
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).join();
        assertEquals(200, world.players().load(id).getInt("coins"));
        world.close();
    }

    @Test
    void theDimensionsOfOneDirectoryShareTheirPlayersAndData() throws Exception {
        UUID id = UUID.randomUUID();
        World overworld = open(config("w").build());
        World nether = Worlds.open(WorldConfig.builder(dir.resolve("w"), DimensionType.THE_NETHER).noAutosave().build());
        overworld.players().save(id, coins(3));
        assertEquals(coins(3), nether.players().load(id), "a player moves between dimensions");
        nether.data().save("shared", coins(4));
        assertEquals(coins(4), overworld.data().load("shared"));
        assertFalse(overworld.dimensionDirectory().equals(nether.dimensionDirectory()));

        overworld.close();
        nether.players().save(id, coins(5)); // the other dimension still works
        nether.close();

        World again = open(config("w").build()); // everything was released
        assertEquals(coins(5), again.players().load(id));
        again.close();
    }

    @Test
    void namedDataIsKeptByName() throws Exception {
        WorldConfig config = config("w").build();
        World first = open(config);
        first.data().save("islands", CompoundBinaryTag.builder().putInt("count", 3).build());
        first.data().update("islands", t -> t.putInt("count", t.getInt("count") + 1));
        first.data().saveAsync("quests", coins(9)).join();
        assertEquals(List.of("islands", "quests"), first.data().keys());
        assertThrows(IllegalArgumentException.class, () -> first.data().load("../escape"));
        first.close();

        World second = open(config);
        assertEquals(4, second.data().load("islands").getInt("count"));
        assertEquals(coins(9), second.data().loadAsync("quests").join());
        assertTrue(second.data().deleteAsync("quests").join());
        assertFalse(second.data().exists("quests"));
        second.close();
    }

    // ---------------------------------------------------------------------------------------
    // Backup, verify, compact
    // ---------------------------------------------------------------------------------------

    @Test
    void aBackupHasTheLayoutOfTheWorldAndOpensAsAWorld() throws Exception {
        UUID player = UUID.randomUUID();
        World world = open(config("w").build());
        world.instance().loadChunk(0, 0).join();
        world.instance().setBlock(3, 41, 3, Block.GOLD_BLOCK);
        world.instance().setWorldAge(55);
        world.players().save(player, coins(7));
        world.data().save("islands", coins(1));
        world.save().join();

        Path backup = dir.resolve("backup");
        World.Backup report = world.backup(backup);
        assertEquals(4, report.files(), "region, level, player, data");
        assertTrue(report.bytes() > 0);
        assertTrue(Files.exists(backup.resolve(REGION).resolve("r.0.0.pump")));
        assertTrue(Files.exists(backup.resolve("dimensions/minecraft/overworld/level.pdat")));
        assertTrue(Files.exists(backup.resolve("playerdata").resolve(player + ".pdat")));
        assertTrue(Files.exists(backup.resolve("data/islands.pdat")));
        assertThrows(FileAlreadyExistsException.class, () -> world.backup(backup));
        assertEquals(4, world.backupAsync(dir.resolve("backup2")).join().files());
        world.close();

        assertTrue(Worlds.verify(backup.resolve("dimensions/minecraft/overworld")).clean());

        World restored = open(WorldConfig.builder(backup, DimensionType.OVERWORLD).noAutosave().build());
        restored.instance().loadChunk(0, 0).join();
        assertEquals(Block.GOLD_BLOCK.stateId(), restored.instance().getBlock(3, 41, 3).stateId());
        assertEquals(55, restored.instance().getWorldAge());
        assertEquals(coins(7), restored.players().load(player));
        assertEquals(coins(1), restored.data().load("islands"));
        restored.close();
    }

    @Test
    void aBackupOfAWorldWithoutPlayersOrDataHasJustTheDimension() throws Exception {
        World world = open(config("w").build());
        world.instance().loadChunk(0, 0).join();
        world.save().join();
        assertEquals(2, world.backup(dir.resolve("backup")).files());
        assertFalse(Files.exists(dir.resolve("backup/playerdata")));
        world.close();
    }

    @Test
    void aBackupTakenWhileTheWorldIsBeingChangedIsConsistent() throws Exception {
        World world = open(config("w").build());
        for (int x = 0; x < 8; x++) world.instance().loadChunk(x, 0).join();
        world.save().join();
        CompletableFuture<Void> writer =
                CompletableFuture.runAsync(
                        () -> {
                            for (int i = 0; i < 40; i++) {
                                world.instance().setBlock(i % 128, 41, 3, Block.GOLD_BLOCK);
                                world.save().join();
                            }
                        });
        for (int i = 0; i < 4; i++) world.backup(dir.resolve("backup" + i));
        writer.join();
        world.close();
        for (int i = 0; i < 4; i++) {
            Worlds.Check check = Worlds.verify(dir.resolve("backup" + i).resolve("dimensions/minecraft/overworld"));
            assertTrue(check.clean(), check.problems().toString());
            assertEquals(8, check.chunks());
        }
    }

    @Test
    void verifyAndCompactWorkOnAClosedWorld() throws Exception {
        World world = open(config("w").build());
        for (int x = 0; x < 4; x++) world.instance().loadChunk(x, 0).join();
        world.close();

        Worlds.Check check = Worlds.verify(dir.resolve("w"));
        assertTrue(check.clean(), check.problems().toString());
        assertEquals(1, check.regions());
        assertEquals(4, check.chunks());
        assertTrue(check.dataFiles() >= 1, "level.pdat");

        Worlds.Compaction compaction = Worlds.compact(dir.resolve("w"), false);
        assertTrue(compaction.clean(), compaction.problems().toString());
        assertEquals(0, compaction.chunksDropped());
        assertTrue(Worlds.verify(dir.resolve("w")).clean());
    }

    @Test
    void verifyNamesADamagedChunkAndCompactDropsItOnRequest() throws Exception {
        World world = open(config("w").build());
        for (int x = 0; x < 3; x++) world.instance().loadChunk(x, 0).join();
        world.close();
        flipByteInFirstChunk(dir.resolve("w").resolve(REGION).resolve("r.0.0.pump"));

        Worlds.Check check = Worlds.verify(dir.resolve("w"));
        assertFalse(check.clean());
        assertEquals(2, check.chunks());
        assertEquals(1, check.problems().size());
        assertTrue(check.problems().get(0).contains("r.0.0.pump"), check.problems().get(0));

        Worlds.Compaction kept = Worlds.compact(dir.resolve("w"), false);
        assertFalse(kept.clean(), "a region with a damaged chunk is left alone");
        assertEquals(0, kept.regionsRewritten());

        Worlds.Compaction dropped = Worlds.compact(dir.resolve("w"), true);
        assertEquals(1, dropped.chunksDropped());
        assertEquals(1, dropped.dropped().size());
        assertTrue(Worlds.verify(dir.resolve("w")).clean());
    }

    /** Damages the body of the chunk that starts the data area, past its 12 byte frame header. */
    private static void flipByteInFirstChunk(Path region) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(region.toFile(), "rw")) {
            long at = 33L * 256 + 40;
            file.seek(at);
            int value = file.read();
            file.seek(at);
            file.write(value ^ 0xFF);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Policies
    // ---------------------------------------------------------------------------------------

    @Test
    void aDamagedChunkIsGeneratedAgainOrFailsAsConfigured() throws Exception {
        World world = open(config("w").build());
        world.instance().loadChunk(0, 0).join();
        world.instance().setBlock(3, 41, 3, Block.GOLD_BLOCK);
        world.close();
        flipByteInFirstChunk(dir.resolve("w").resolve(REGION).resolve("r.0.0.pump"));

        World regenerating = open(config("w").onDamagedChunk(WorldConfig.OnDamagedChunk.REGENERATE).build());
        regenerating.instance().loadChunk(0, 0).join();
        assertEquals(Block.AIR.stateId(), regenerating.instance().getBlock(3, 41, 3).stateId(), "generated again");
        regenerating.instance().setBlock(0, 0, 0, Block.STONE); // so it is written on close
        regenerating.close();
    }

    @Test
    void aDamagedChunkFailsTheLoadWhenToldTo() throws Exception {
        World world = open(config("w").build());
        world.instance().loadChunk(0, 0).join();
        world.close();
        flipByteInFirstChunk(dir.resolve("w").resolve(REGION).resolve("r.0.0.pump"));

        World strict = open(config("w").onDamagedChunk(WorldConfig.OnDamagedChunk.FAIL).build());
        assertThrows(CompletionException.class, () -> strict.instance().loadChunk(0, 0).join());
        strict.close();
        // the damaged bytes are still there for recovery
        assertFalse(Worlds.verify(dir.resolve("w")).clean());
    }

    /** A chunk written by another Minecraft version, in the world {@code name}. */
    private void storeChunkOfVersion(String name, int version, int stateId) throws IOException {
        try (PumpStorage storage = PumpStorage.open(dir.resolve(name).resolve(REGION))) {
            PumpChunk.Builder chunk =
                    PumpChunk.builder(0, 0).dataVersion(version).minSectionY(-4).status(ChunkStatus.FULL);
            for (int i = 0; i < 24; i++) {
                chunk.section(new PumpSection(BlockStates.uniform(i == 4 ? stateId : 0), Biomes.uniform(0)));
            }
            storage.write(chunk.build());
        }
    }

    @Test
    void aChunkOfAnotherMinecraftVersionIsRejectedUnlessAccepted() throws Exception {
        storeChunkOfVersion("w", 1, Block.GOLD_BLOCK.stateId());

        World rejecting = open(config("w").build());
        assertThrows(CompletionException.class, () -> rejecting.instance().loadChunk(0, 0).join());
        rejecting.close();

        World accepting = open(config("w").onOtherVersion(WorldConfig.OnOtherVersion.ACCEPT).build());
        accepting.instance().loadChunk(0, 0).join();
        assertEquals(Block.GOLD_BLOCK.stateId(), accepting.instance().getBlock(0, 0, 0).stateId());
        accepting.close();
    }

    // ---------------------------------------------------------------------------------------
    // Migration
    // ---------------------------------------------------------------------------------------

    /** The table of this server, claiming to describe {@code version}. */
    private Path tableOfVersion(int version) throws IOException {
        Path table = dir.resolve("states-" + version + ".txt");
        Worlds.writeStateTable(table);
        String text = Files.readString(table);
        assertTrue(text.startsWith("pump-state-table 1\ndata-version " + MinecraftServer.DATA_VERSION));
        Files.writeString(
                table,
                text.replaceFirst("data-version \\d+", "data-version " + version));
        return table;
    }

    @Test
    void chunksOfTheTableVersionAreUpgradedWhileTheyLoadAndStoredUpgraded() throws Exception {
        storeChunkOfVersion("w", 1, Block.GOLD_BLOCK.stateId());
        Path table = tableOfVersion(1); // an "old" version whose ids are this version's

        World world =
                open(config("w").migrateFrom(table, WorldConfig.UnknownBlocks.FAIL).build());
        world.instance().loadChunk(0, 0).join();
        assertEquals(Block.GOLD_BLOCK.stateId(), world.instance().getBlock(0, 0, 0).stateId());
        world.save().join();
        try (PumpStorage storage =
                PumpStorage.open(
                        dir.resolve("w").resolve(REGION), PumpOptions.defaults().withReadOnly(true))) {
            assertEquals(
                    MinecraftServer.DATA_VERSION,
                    storage.read(0, 0).dataVersion(),
                    "stored in the running version now");
        }
        world.close();

        // and loads without any migrator from now on
        World plain = open(config("w").build());
        plain.instance().loadChunk(0, 0).join();
        assertEquals(Block.GOLD_BLOCK.stateId(), plain.instance().getBlock(0, 0, 0).stateId());
        plain.close();
    }

    @Test
    void aTableOfAnotherVersionNeverScramblesAChunk() throws Exception {
        storeChunkOfVersion("w", 2, Block.GOLD_BLOCK.stateId());
        Path table = tableOfVersion(1);

        World world =
                open(config("w").migrateFrom(table, WorldConfig.UnknownBlocks.AIR).build());
        CompletionException failure =
                assertThrows(CompletionException.class, () -> world.instance().loadChunk(0, 0).join());
        Throwable root = failure;
        while (root.getCause() != null) root = root.getCause();
        assertTrue(root.getMessage().contains("data version 2"), root.getMessage());
        world.close();
        try (PumpStorage storage =
                PumpStorage.open(
                        dir.resolve("w").resolve(REGION), PumpOptions.defaults().withReadOnly(true))) {
            assertEquals(2, storage.read(0, 0).dataVersion(), "the stored chunk is untouched");
        }
    }

    @Test
    void aMissingTableFailsTheOpenAndLeavesTheDirectoryFree() {
        WorldConfig config =
                config("w").migrateFrom(dir.resolve("nothing.txt"), WorldConfig.UnknownBlocks.FAIL).build();
        assertThrows(UncheckedIOException.class, () -> Worlds.open(config));
        open(config("w").build()).close();
    }

    @Test
    void everySettingOfTheApiIsUnderstoodByTheImplementation() {
        int n = 0;
        for (var damaged : WorldConfig.OnDamagedChunk.values()) {
            for (var version : WorldConfig.OnOtherVersion.values()) {
                for (var unknown : WorldConfig.UnknownBlocks.values()) {
                    World world =
                            open(
                                    config("combo" + n++)
                                            .onDamagedChunk(damaged)
                                            .onOtherVersion(version)
                                            .compressionLevel(5)
                                            .parallelism(2)
                                            .build());
                    world.close();
                }
            }
        }
        assertEquals(8, n);
    }

    // ---------------------------------------------------------------------------------------
    // Read only
    // ---------------------------------------------------------------------------------------

    private static List<String> listing(Path root) throws IOException {
        if (!Files.exists(root)) return List.of();
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .map(f -> root.relativize(f) + ":" + f.toFile().length())
                    .sorted()
                    .toList();
        }
    }

    @Test
    void aReadOnlyWorldWritesNothing() throws Exception {
        World world = open(config("w").build());
        world.instance().loadChunk(0, 0).join();
        world.players().save(UUID.randomUUID(), coins(1));
        world.close();
        List<String> before = listing(dir.resolve("w"));

        World readOnly = open(config("w").readOnly(true).autosave(Duration.ofMillis(10)).build());
        readOnly.instance().loadChunk(0, 0).join();
        readOnly.instance().setBlock(3, 41, 3, Block.GOLD_BLOCK);
        readOnly.save().join();
        readOnly.instance().unloadChunk(readOnly.instance().getChunk(0, 0));
        Thread.sleep(50);
        MinecraftServer.getSchedulerManager().process();
        readOnly.close();

        assertEquals(before, listing(dir.resolve("w")));
    }

    @Test
    void openingAMissingWorldReadOnlyCreatesNothing() throws Exception {
        World readOnly = open(config("missing").readOnly(true).build());
        readOnly.close();
        assertEquals(List.of(), listing(dir.resolve("missing")));
    }

    // ---------------------------------------------------------------------------------------
    // Conversion
    // ---------------------------------------------------------------------------------------

    @Test
    void aWorldGoesToAnvilAndBack() throws Exception {
        World world = open(config("w").build());
        world.instance().loadChunk(0, 0).join();
        world.instance().setBlock(3, 41, 3, Block.GOLD_BLOCK);
        world.instance().setWorldAge(99);
        world.close();

        Path anvil = dir.resolve("anvil");
        Worlds.Conversion out =
                Worlds.pumpToAnvil(
                        dir.resolve("w").resolve(REGION), anvil.resolve("region"), WorldConfig.UnknownBlocks.FAIL);
        assertTrue(out.clean(), out.failures().toString());
        assertEquals(1, out.converted());
        assertTrue(out.levelConverted());
        assertTrue(Files.exists(anvil.resolve("level.dat")));
        assertTrue(Files.exists(anvil.resolve("region/r.0.0.mca")));

        Path restored = dir.resolve("restored");
        Worlds.Conversion in =
                Worlds.anvilToPump(
                        anvil.resolve("region"), restored.resolve(REGION), WorldConfig.UnknownBlocks.FAIL);
        assertTrue(in.clean(), in.failures().toString());
        assertEquals(1, in.converted());
        assertTrue(in.levelConverted());

        World back =
                open(WorldConfig.builder(restored, DimensionType.OVERWORLD).noAutosave().build());
        back.instance().loadChunk(0, 0).join();
        assertEquals(Block.GOLD_BLOCK.stateId(), back.instance().getBlock(3, 41, 3).stateId());
        assertEquals(99, back.instance().getWorldAge());
        back.close();
    }

    @Test
    void anAnvilWorldWithoutALevelIsConvertedWithoutOne() throws Exception {
        World world = open(config("w").build());
        world.instance().loadChunk(0, 0).join();
        world.close();
        Path anvil = dir.resolve("anvil");
        Worlds.pumpToAnvil(dir.resolve("w").resolve(REGION), anvil.resolve("region"), WorldConfig.UnknownBlocks.FAIL);
        Files.delete(anvil.resolve("level.dat"));

        Worlds.Conversion in =
                Worlds.anvilToPump(anvil.resolve("region"), dir.resolve("r2/region"), WorldConfig.UnknownBlocks.AIR);
        assertTrue(in.clean());
        assertFalse(in.levelConverted());
    }

    @Test
    void theStateTableFileIsWrittenForTheRunningServer() throws Exception {
        Path table = dir.resolve("table.txt");
        Worlds.writeStateTable(table);
        List<String> lines = Files.readAllLines(table);
        assertEquals("pump-state-table 1", lines.get(0));
        assertEquals("data-version " + MinecraftServer.DATA_VERSION, lines.get(1));
        assertTrue(lines.get(2).startsWith("[states] "));
    }

    // ---------------------------------------------------------------------------------------
    // Logging
    // ---------------------------------------------------------------------------------------

    private static ListAppender<ILoggingEvent> listen() {
        final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        ((ch.qos.logback.classic.Logger) Log.of("world")).addAppender(appender);
        return appender;
    }

    private static List<String> messages(ListAppender<ILoggingEvent> appender) {
        ((ch.qos.logback.classic.Logger) Log.of("world")).detachAppender(appender);
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void openingAndClosingAWorldAreLogged() {
        final ListAppender<ILoggingEvent> logs = listen();
        final World world = open(config("logged").autosave(Duration.ofMinutes(5)).build());
        world.instance().loadChunk(0, 0).join();
        world.close();
        final List<String> lines = messages(logs);

        assertEquals(3, lines.size(), lines.toString());
        assertTrue(
                lines.get(0).startsWith("Opened world ")
                        && lines.get(0).contains("(minecraft:overworld)")
                        && lines.get(0).endsWith("autosave every 5 min"),
                lines.get(0));
        assertTrue(lines.get(1).startsWith("Saving and closing world "), lines.get(1));
        assertTrue(
                lines.get(2).matches("Closed world .* \\(minecraft:overworld\\) in \\d+ ms: \\d+ chunks loaded, \\d+ saved"),
                lines.get(2));
    }

    @Test
    void aWorldThatCannotBeOpenedSaysWhichOne() {
        final ListAppender<ILoggingEvent> logs = listen();
        final WorldConfig config = config("broken").compressionLevel(999).build();
        assertThrows(IllegalArgumentException.class, () -> Worlds.open(config));
        final List<String> lines = messages(logs);

        assertEquals(1, lines.size(), lines.toString());
        assertTrue(
                lines.get(0).startsWith("Could not open world ")
                        && lines.get(0).contains(config.directory().toString())
                        && lines.get(0).contains("Invalid zstd level 999"),
                lines.get(0));
    }
}
