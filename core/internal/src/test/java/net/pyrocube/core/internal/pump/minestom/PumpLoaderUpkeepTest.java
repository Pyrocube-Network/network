package net.pyrocube.core.internal.pump.minestom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;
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
import net.minestom.server.tag.Tag;
import net.minestom.server.world.DimensionType;
import net.minestom.server.world.biome.Biome;
import net.pyrocube.core.internal.pump.PumpFormat;
import net.pyrocube.core.internal.pump.anvil.BiomeIds;
import net.pyrocube.core.internal.pump.anvil.UnknownBlockPolicy;
import net.pyrocube.core.internal.pump.chunk.Biomes;
import net.pyrocube.core.internal.pump.chunk.BlockStates;
import net.pyrocube.core.internal.pump.chunk.ChunkStatus;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.chunk.PumpSection;
import net.pyrocube.core.internal.pump.chunk.ScheduledTick;
import net.pyrocube.core.internal.pump.entity.PumpEntity;
import net.pyrocube.core.internal.pump.region.BackupReport;
import net.pyrocube.core.internal.pump.region.PumpOptions;
import net.pyrocube.core.internal.pump.region.PumpVerifier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Saving on unload, skipping unchanged chunks, migration and backup of the loader. */
class PumpLoaderUpkeepTest {
    @TempDir Path world;

    private static final Tag<Integer> N = Tag.Integer("n");

    @BeforeAll
    static void bootstrap() {
        MinecraftServer.init();
    }

    private PumpChunkLoader loader(PumpLoaderOptions options) {
        return new PumpChunkLoader(world, DimensionType.OVERWORLD.key(), options);
    }

    private PumpChunkLoader loader() {
        return loader(PumpLoaderOptions.defaults());
    }

    private static InstanceContainer instanceOf(PumpChunkLoader loader) {
        final InstanceContainer instance =
                MinecraftServer.getInstanceManager()
                        .createInstanceContainer(DimensionType.OVERWORLD, loader);
        instance.setGenerator(
                unit -> {
                    unit.modifier().fillHeight(-64, 0, Block.BEDROCK);
                    unit.modifier().fillHeight(0, 40, Block.STONE);
                    unit.modifier().fillHeight(40, 45, Block.GRASS_BLOCK);
                });
        return instance;
    }

    // ---------------------------------------------------------------------------------------
    // Save on unload
    // ---------------------------------------------------------------------------------------

    @Test
    void aChunkIsSavedWhenItIsUnloadedAndComesBackAfterARestart() throws Exception {
        try (PumpChunkLoader first = loader()) {
            final InstanceContainer instance = instanceOf(first);
            final Chunk chunk = instance.loadChunk(0, 0).join();
            instance.setBlock(3, 90, 3, Block.GOLD_BLOCK);
            chunk.setTag(N, 41);
            instance.unloadChunk(chunk); // no explicit save anywhere
        }
        try (PumpChunkLoader second = loader()) {
            final InstanceContainer instance = instanceOf(second);
            final Chunk chunk = instance.loadChunk(0, 0).join();
            assertEquals(Block.GOLD_BLOCK.stateId(), instance.getBlock(3, 90, 3).stateId());
            assertEquals(41, chunk.getTag(N));
        }
    }

    @Test
    void theEntitiesOfAnUnloadedChunkAreSavedBeforeMinestomRemovesThem() throws Exception {
        final UUID id = UUID.randomUUID();
        try (PumpChunkLoader first = loader(withNpcs())) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            final Npc npc = new Npc(id, "Mira");
            npc.setInstance(instance, new Pos(5.5, 70, 5.5)).join();
            instance.unloadChunk(instance.getChunk(0, 0));
            assertTrue(npc.isRemoved(), "Minestom removed it: only the snapshot of the unload keeps it");
        }
        try (PumpChunkLoader second = loader(withNpcs())) {
            final InstanceContainer instance = instanceOf(second);
            instance.loadChunk(0, 0).join();
            final long deadline = System.nanoTime() + 5_000_000_000L;
            Entity back = null;
            while (back == null && System.nanoTime() < deadline) {
                back = instance.getEntityByUuid(id);
                Thread.sleep(10);
            }
            assertEquals("Mira", assertInstanceOf(Npc.class, back).name);
        }
    }

    @Test
    void aChunkReloadedRightAfterItsUnloadSeesTheUnloadWrite() throws Exception {
        try (PumpChunkLoader loader = loader()) {
            final InstanceContainer instance = instanceOf(loader);
            for (int i = 1; i <= 40; i++) {
                final Chunk chunk = instance.loadChunk(0, 0).join();
                chunk.setTag(N, i);
                instance.unloadChunk(chunk);
                assertEquals(i, instance.loadChunk(0, 0).join().getTag(N), "round " + i);
            }
        }
    }

    @Test
    void savingOnUnloadCanBeTurnedOff() throws Exception {
        try (PumpChunkLoader first = loader(PumpLoaderOptions.defaults().withSaveOnUnload(false))) {
            final InstanceContainer instance = instanceOf(first);
            final Chunk chunk = instance.loadChunk(0, 0).join();
            chunk.setTag(N, 1);
            instance.unloadChunk(chunk);
        }
        try (PumpChunkLoader second = loader()) {
            assertNull(second.storage().read(0, 0), "nothing was saved");
        }
    }

    @Test
    void aReadOnlyWorldIsNeverWrittenToOnUnload() throws Exception {
        try (PumpChunkLoader first = loader()) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            instance.saveChunksToStorage().join();
        }
        final byte[] before = Files.readAllBytes(world.resolve("dimensions/minecraft/overworld/region/r.0.0.pump"));
        try (PumpChunkLoader readOnly =
                loader(
                        PumpLoaderOptions.defaults()
                                .withStorage(PumpOptions.defaults().withReadOnly(true)))) {
            final InstanceContainer instance = instanceOf(readOnly);
            final Chunk chunk = instance.loadChunk(0, 0).join();
            chunk.setTag(N, 5);
            instance.unloadChunk(chunk);
        }
        assertTrue(
                java.util.Arrays.equals(
                        before,
                        Files.readAllBytes(world.resolve("dimensions/minecraft/overworld/region/r.0.0.pump"))));
    }

    // ---------------------------------------------------------------------------------------
    // Skipping unchanged chunks
    // ---------------------------------------------------------------------------------------

    private long written(PumpChunkLoader loader) {
        return loader.stats().chunksWritten();
    }

    @Test
    void aLoadedChunkThatDidNotChangeIsNotWrittenAgainAndKeepsItsStamp() throws Exception {
        try (PumpChunkLoader first = loader()) {
            final InstanceContainer instance = instanceOf(first);
            instance.setWorldAge(10);
            instance.loadChunk(0, 0).join();
            first.saveChunk(instance.getChunk(0, 0));
            assertEquals(1, written(first));
            first.saveChunk(instance.getChunk(0, 0));
            assertEquals(1, written(first), "saved twice in a row: the second is skipped");
        }
        try (PumpChunkLoader second = loader()) {
            final InstanceContainer instance = instanceOf(second);
            instance.loadChunk(0, 0).join();
            instance.setWorldAge(500);
            second.saveChunk(instance.getChunk(0, 0));
            assertEquals(0, written(second), "read from disk, not touched, not rewritten");
            assertEquals(10L, second.storage().read(0, 0).customData().getLong("LastUpdate"));

            instance.setBlock(1, 90, 1, Block.GOLD_BLOCK);
            second.saveChunk(instance.getChunk(0, 0));
            assertEquals(1, written(second));
            assertEquals(500L, second.storage().read(0, 0).customData().getLong("LastUpdate"));
        }
    }

    @Test
    void skippingCanBeTurnedOff() throws Exception {
        try (PumpChunkLoader loader = loader(PumpLoaderOptions.defaults().withSkipUnchanged(false))) {
            final InstanceContainer instance = instanceOf(loader);
            instance.loadChunk(0, 0).join();
            loader.saveChunk(instance.getChunk(0, 0));
            loader.saveChunk(instance.getChunk(0, 0));
            assertEquals(2, written(loader));
        }
    }

    @Test
    void aBatchSavesOnlyTheChunksThatChanged() throws Exception {
        try (PumpChunkLoader loader = loader()) {
            final InstanceContainer instance = instanceOf(loader);
            for (int x = 0; x < 4; x++) for (int z = 0; z < 4; z++) instance.loadChunk(x, z).join();
            instance.saveChunksToStorage().join();
            assertEquals(16, written(loader));
            instance.saveChunksToStorage().join();
            assertEquals(16, written(loader), "nothing changed");
            instance.setBlock(17, 90, 33, Block.GOLD_BLOCK); // chunk (1, 2)
            instance.setBlock(60, 90, 60, Block.GOLD_BLOCK); // chunk (3, 3)
            instance.saveChunksToStorage().join();
            assertEquals(18, written(loader), "just the two that changed");
        }
    }

    @Test
    void anUnloadOfAnUntouchedLoadedChunkWritesNothing() throws Exception {
        try (PumpChunkLoader first = loader()) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            instance.saveChunksToStorage().join();
        }
        try (PumpChunkLoader second = loader()) {
            final InstanceContainer instance = instanceOf(second);
            instance.unloadChunk(instance.loadChunk(0, 0).join());
            second.close();
            assertEquals(0, written(second));
        }
    }

    @Test
    void aMovingEntityMakesItsChunkChangeAndAStillOneDoesNot() throws Exception {
        try (PumpChunkLoader loader = loader(withNpcs())) {
            final InstanceContainer instance = instanceOf(loader);
            instance.loadChunk(0, 0).join();
            final Npc npc = new Npc(UUID.randomUUID(), "Walker");
            npc.setInstance(instance, new Pos(2.5, 70, 2.5)).join();
            loader.saveChunk(instance.getChunk(0, 0));
            loader.saveChunk(instance.getChunk(0, 0));
            assertEquals(1, written(loader), "standing still");
            npc.teleport(new Pos(4.5, 70, 2.5)).join();
            loader.saveChunk(instance.getChunk(0, 0));
            assertEquals(2, written(loader));
        }
    }

    @Test
    void aChunkTheLoaderNeverSawIsAlwaysWritten() throws Exception {
        try (PumpChunkLoader first = loader()) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            instance.saveChunksToStorage().join();
        }
        // a different loader instance has not read or written the stored copy, so it cannot know
        // that copy is sound and must not skip over it
        try (PumpChunkLoader second = loader()) {
            final InstanceContainer instance = instanceOf(second);
            final Chunk generated = instance.getChunkSupplier().createChunk(instance, 0, 0);
            second.saveChunk(generated);
            assertEquals(1, written(second));
        }
    }

    // ---------------------------------------------------------------------------------------
    // Migration
    // ---------------------------------------------------------------------------------------

    private static final int OLD_VERSION = 1;

    /** A table of an imaginary old version with four block states, two blocks and two biomes. */
    private static StateTable oldTable(String... states) {
        return new StateTable(
                OLD_VERSION,
                List.of(states),
                List.of("minecraft:air", "minecraft:stone"),
                List.of("minecraft:plains", "minecraft:desert"));
    }

    private static final String[] OLD_STATES = {
        "minecraft:air", "minecraft:stone", "minecraft:oak_log[axis=y]", "minecraft:gold_block"
    };

    private static BiomeIds biomeIds() {
        return BiomeIds.of(MinecraftServer.process().biome());
    }

    /** A chunk as the imaginary old version wrote it: ids that mean something else today. */
    private static PumpChunk oldChunk(int version) {
        final PumpChunk.Builder b =
                PumpChunk.builder(0, 0)
                        .dataVersion(version)
                        .minSectionY(-4)
                        .status(ChunkStatus.FULL);
        for (int s = 0; s < 24; s++) {
            if (s == 4) { // y 0..15: every old state, and both biomes
                final char[] states = new char[PumpFormat.SECTION_BLOCKS];
                for (int i = 0; i < states.length; i++) states[i] = (char) (i % 4);
                final byte[] cells = new byte[PumpFormat.SECTION_BIOMES];
                for (int i = 0; i < cells.length; i++) cells[i] = (byte) (i % 2);
                b.section(new PumpSection(BlockStates.of(states), Biomes.of(cells)));
            } else if (s == 5) {
                b.section(new PumpSection(BlockStates.uniform(1), Biomes.uniform(1)));
            } else {
                b.section(new PumpSection(BlockStates.uniform(0), Biomes.uniform(0)));
            }
        }
        b.blockTick(new ScheduledTick(1, 70, 1, 5, 0, 1));
        return b.build();
    }

    private void store(PumpChunk chunk) throws IOException {
        try (PumpChunkLoader writer = loader()) {
            writer.storage().write(chunk);
        }
    }

    @Test
    void chunksOfAnOldVersionAreMigratedWhileTheyLoadAndStayMigrated() throws Exception {
        store(oldChunk(OLD_VERSION));
        final AtomicReference<PumpChunk> seen = new AtomicReference<>();
        final PumpChunkHooks spy =
                new PumpChunkHooks() {
                    @Override
                    public void afterLoad(Chunk chunk, PumpChunk data) {
                        seen.set(data);
                    }
                };
        final ChunkMigrator migrator = oldTable(OLD_STATES).migrator(biomeIds(), UnknownBlockPolicy.FAIL);
        try (PumpChunkLoader loader = loader(PumpLoaderOptions.defaults().withMigrator(migrator).withHooks(spy))) {
            final InstanceContainer instance = instanceOf(loader);
            final Chunk chunk = instance.loadChunk(0, 0).join();

            final Block[] meaning = {
                Block.AIR, Block.STONE, Block.OAK_LOG.withProperty("axis", "y"), Block.GOLD_BLOCK
            };
            for (int x = 0; x < 16; x += 5) {
                for (int y = 0; y < 16; y += 3) {
                    for (int z = 0; z < 16; z += 4) {
                        final int old = PumpFormat.blockIndex(x, y, z) % 4;
                        assertEquals(meaning[old].stateId(), instance.getBlock(x, y, z).stateId(), x + " " + y + " " + z);
                    }
                }
            }
            assertEquals(Block.STONE.stateId(), instance.getBlock(0, 16, 0).stateId(), "the uniform section");
            assertEquals(Biome.PLAINS, instance.getBiome(0, 0, 0));
            assertEquals(Biome.DESERT, instance.getBiome(4, 0, 0));
            assertEquals(MinecraftServer.DATA_VERSION, seen.get().dataVersion());
            assertEquals(Block.STONE.id(), seen.get().blockTicks().get(0).targetId());

            loader.saveChunk(chunk);
            assertEquals(1, written(loader), "the migrated chunk is not the stored one");
        }
        try (PumpChunkLoader plain = loader()) {
            assertEquals(MinecraftServer.DATA_VERSION, plain.storage().read(0, 0).dataVersion());
            final InstanceContainer instance = instanceOf(plain);
            instance.loadChunk(0, 0).join();
            assertEquals(Block.STONE.stateId(), instance.getBlock(0, 16, 0).stateId());
        }
    }

    @Test
    void withoutAMigratorAnOldChunkIsStillRejected() throws Exception {
        store(oldChunk(OLD_VERSION));
        try (PumpChunkLoader loader = loader()) {
            final InstanceContainer instance = instanceOf(loader);
            assertThrows(CompletionException.class, () -> instance.loadChunk(0, 0).join());
        }
    }

    @Test
    void aTableOfAnotherVersionNeverScramblesAChunkOrRegeneratesIt() throws Exception {
        store(oldChunk(2)); // written by version 2, the table describes version 1
        final ChunkMigrator migrator = oldTable(OLD_STATES).migrator(biomeIds(), UnknownBlockPolicy.FAIL);
        try (PumpChunkLoader loader =
                loader(
                        PumpLoaderOptions.defaults()
                                .withMigrator(migrator)
                                .withCorruptChunkPolicy(CorruptChunkPolicy.REGENERATE))) {
            final InstanceContainer instance = instanceOf(loader);
            final CompletionException failure =
                    assertThrows(CompletionException.class, () -> instance.loadChunk(0, 0).join());
            assertTrue(rootMessage(failure).contains("data version 2"), rootMessage(failure));
            assertEquals(2, loader.storage().read(0, 0).dataVersion(), "the stored chunk is untouched");
            assertNull(instance.getChunk(0, 0), "and was not replaced by generated terrain");
        }
    }

    private static String rootMessage(Throwable t) {
        while (t.getCause() != null) t = t.getCause();
        return String.valueOf(t.getMessage());
    }

    @Test
    void aBlockThatNoLongerExistsFollowsThePolicy() throws Exception {
        store(oldChunk(OLD_VERSION));
        final String[] states = OLD_STATES.clone();
        states[3] = "minecraft:block_removed_in_a_later_version";

        try (PumpChunkLoader strict =
                loader(
                        PumpLoaderOptions.defaults()
                                .withMigrator(oldTable(states).migrator(biomeIds(), UnknownBlockPolicy.FAIL)))) {
            final InstanceContainer instance = instanceOf(strict);
            final CompletionException failure =
                    assertThrows(CompletionException.class, () -> instance.loadChunk(0, 0).join());
            assertTrue(rootMessage(failure).contains("block_removed_in_a_later_version"), rootMessage(failure));
        }
        try (PumpChunkLoader lenient =
                loader(
                        PumpLoaderOptions.defaults()
                                .withMigrator(oldTable(states).migrator(biomeIds(), UnknownBlockPolicy.AIR)))) {
            final InstanceContainer instance = instanceOf(lenient);
            final Chunk chunk = instance.loadChunk(0, 0).join();
            for (int i = 0; i < 4096; i++) {
                final int x = i & 15, z = (i >> 4) & 15, y = i >> 8;
                if (PumpFormat.blockIndex(x, y, z) % 4 == 3) {
                    assertEquals(Block.AIR.stateId(), instance.getBlock(x, y, z).stateId());
                }
            }
        }
    }

    @Test
    void aMigratorThatReturnsTheWrongVersionIsABug() throws Exception {
        store(oldChunk(OLD_VERSION));
        try (PumpChunkLoader loader = loader(PumpLoaderOptions.defaults().withMigrator(c -> c))) {
            final InstanceContainer instance = instanceOf(loader);
            final CompletionException failure =
                    assertThrows(CompletionException.class, () -> instance.loadChunk(0, 0).join());
            assertTrue(rootMessage(failure).contains("migrator returned"), rootMessage(failure));
        }
    }

    @Test
    void theTableOfTheRunningServerIsCompleteAndMapsEveryStateToItself() throws Exception {
        final StateTable table = StateTable.ofRunningServer(biomeIds());
        assertEquals(Block.statesCount(), table.stateCount());
        assertEquals(MinecraftServer.DATA_VERSION, table.dataVersion());

        final Path file = world.resolve("states.txt");
        table.write(file);
        final StateTable read = StateTable.read(file);
        assertEquals(table.stateCount(), read.stateCount());

        final ChunkMigrator identity = read.migrator(biomeIds(), UnknownBlockPolicy.FAIL);
        final int states = Block.statesCount();
        final PumpChunk.Builder b =
                PumpChunk.builder(0, 0)
                        .dataVersion(MinecraftServer.DATA_VERSION)
                        .minSectionY(-4)
                        .status(ChunkStatus.FULL);
        for (int start = 0; start < states; start += PumpFormat.SECTION_BLOCKS) {
            final char[] ids = new char[PumpFormat.SECTION_BLOCKS];
            for (int i = 0; i < ids.length; i++) ids[i] = (char) ((start + i) % states);
            b.section(new PumpSection(BlockStates.of(ids), Biomes.uniform(0)));
        }
        final PumpChunk chunk = b.build();
        assertEquals(chunk, identity.migrate(chunk), "every block state id maps to itself");
    }

    @Test
    void aMalformedTableFileIsRejectedWithItsName() throws Exception {
        final Path file = world.resolve("bad.txt");
        Files.writeString(file, "pump-state-table 1\ndata-version x\n");
        assertThrows(java.io.IOException.class, () -> StateTable.read(file));
        Files.writeString(file, "something else\n");
        assertThrows(java.io.IOException.class, () -> StateTable.read(file));
        Files.writeString(file, "pump-state-table 1\ndata-version 5\n[states] 3\nminecraft:air\n");
        assertThrows(java.io.IOException.class, () -> StateTable.read(file));
    }

    // ---------------------------------------------------------------------------------------
    // Backup
    // ---------------------------------------------------------------------------------------

    @Test
    void aBackupOfTheLoaderIsAWorldThatOpens() throws Exception {
        final Path copy = world.resolve("copy");
        try (PumpChunkLoader loader = loader()) {
            final InstanceContainer instance = instanceOf(loader);
            instance.setWorldAge(321);
            instance.loadChunk(0, 0).join().setTag(N, 9);
            instance.loadChunk(5, 5).join();
            instance.saveInstance().join();
            instance.saveChunksToStorage().join();
            final BackupReport report = loader.backupToAsync(copy).join();
            assertEquals(2, report.files(), "the one region file and level.pdat");
            instance.setWorldAge(999); // after the backup
        }
        assertTrue(PumpVerifier.verify(copy, 2).clean());
        try (PumpChunkLoader restored = PumpChunkLoader.forRegionDirectory(copy.resolve("region"))) {
            final InstanceContainer instance =
                    MinecraftServer.getInstanceManager()
                            .createInstanceContainer(DimensionType.OVERWORLD, restored);
            assertEquals(321L, instance.getWorldAge());
            assertEquals(9, instance.loadChunk(0, 0).join().getTag(N));
        }
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    static final class Npc extends EntityCreature {
        final String name;

        Npc(UUID uuid, String name) {
            super(EntityType.VILLAGER, uuid);
            this.name = name;
        }
    }

    private static PumpLoaderOptions withNpcs() {
        return PumpLoaderOptions.defaults()
                .withEntities(
                        new PumpEntities()
                                .register(
                                        new EntityCodec() {
                                            public Key id() {
                                                return Key.key("pyrocube", "npc");
                                            }

                                            public boolean handles(Entity entity) {
                                                return entity instanceof Npc;
                                            }

                                            public CompoundBinaryTag save(Entity entity) {
                                                return CompoundBinaryTag.builder()
                                                        .putString("name", ((Npc) entity).name)
                                                        .build();
                                            }

                                            public Entity create(PumpEntity stored) {
                                                return new Npc(stored.uuid(), stored.data().getString("name"));
                                            }
                                        }));
    }
}
