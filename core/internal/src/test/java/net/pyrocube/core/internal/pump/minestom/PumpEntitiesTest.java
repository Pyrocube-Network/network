package net.pyrocube.core.internal.pump.minestom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityCreature;
import net.minestom.server.entity.EntityType;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.BlockHandler;
import net.minestom.server.tag.Tag;
import net.minestom.server.world.DimensionType;
import net.pyrocube.core.internal.pump.PumpFormat;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.entity.ChunkEntities;
import net.pyrocube.core.internal.pump.entity.PumpEntity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Custom entities (mobs, NPCs) and custom blocks (machines) through a real instance. */
class PumpEntitiesTest {
    @TempDir Path world;

    private static final Tag<String> OWNER = Tag.String("owner");

    @BeforeAll
    static void bootstrap() {
        MinecraftServer.init();
    }

    /** A custom NPC: a villager with a name the format knows nothing about. */
    static final class Npc extends EntityCreature {
        final String name;

        Npc(UUID uuid, String name) {
            super(EntityType.VILLAGER, uuid);
            this.name = name;
        }
    }

    private static EntityCodec npcCodec() {
        return npcCodec(new AtomicBoolean());
    }

    /** {@code broken} makes both directions fail while it is set. */
    private static EntityCodec npcCodec(AtomicBoolean broken) {
        return new EntityCodec() {
            @Override
            public Key id() {
                return Key.key("pyrocube", "npc");
            }

            @Override
            public boolean handles(Entity entity) {
                return entity instanceof Npc;
            }

            @Override
            public CompoundBinaryTag save(Entity entity) {
                if (broken.get()) throw new IllegalStateException("cannot save");
                return CompoundBinaryTag.builder().putString("name", ((Npc) entity).name).build();
            }

            @Override
            public Entity create(PumpEntity stored) {
                if (broken.get()) throw new IllegalStateException("cannot create");
                return new Npc(stored.uuid(), stored.data().getString("name"));
            }
        };
    }

    private PumpChunkLoader loader(PumpEntities entities) {
        return new PumpChunkLoader(
                world,
                DimensionType.OVERWORLD.key(),
                PumpLoaderOptions.defaults().withEntities(entities));
    }

    private static InstanceContainer instanceOf(PumpChunkLoader loader) {
        final InstanceContainer instance =
                MinecraftServer.getInstanceManager()
                        .createInstanceContainer(DimensionType.OVERWORLD, loader);
        instance.setGenerator(unit -> unit.modifier().fillHeight(-64, 0, Block.STONE));
        return instance;
    }

    private static Npc spawn(Instance instance, UUID uuid, String name, Pos at) {
        final Npc npc = new Npc(uuid, name);
        npc.setInstance(instance, at).join();
        return npc;
    }

    /** Spawning after a load is asynchronous: waits until {@code uuid} is alive in {@code instance}. */
    private static Entity await(Instance instance, UUID uuid) throws Exception {
        final long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            final Entity entity = instance.getEntityByUuid(uuid);
            if (entity != null && entity.getInstance() == instance) {
                Thread.sleep(50); // let the spawner finish its bookkeeping
                return entity;
            }
            Thread.sleep(10);
        }
        return null;
    }

    /** For asserting that something does not happen: long enough for the spawner to have run. */
    private static void settle() throws Exception {
        Thread.sleep(400);
    }

    private static List<CompoundBinaryTag> stored(PumpChunkLoader loader, int x, int z)
            throws Exception {
        final PumpChunk chunk = loader.storage().read(x, z);
        return chunk == null || chunk.customData() == null
                ? List.of()
                : ChunkEntities.read(chunk.customData());
    }

    // ---------------------------------------------------------------------------------------
    // Entities
    // ---------------------------------------------------------------------------------------

    @Test
    void anNpcSurvivesARestartWithPositionRotationTagsAndOwnState() throws Exception {
        final UUID id = UUID.randomUUID();
        try (PumpChunkLoader first = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            final Npc npc = spawn(instance, id, "Mira", new Pos(8.5, 70, 8.25, 90f, -15f));
            npc.setTag(OWNER, "ana");
            first.saveChunk(instance.getChunk(0, 0));
        }
        try (PumpChunkLoader second = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(second);
            instance.loadChunk(0, 0).join();
            final Entity entity = await(instance, id);
            assertNotNull(entity, "the NPC was not spawned");
            final Npc npc = assertInstanceOf(Npc.class, entity);
            assertEquals("Mira", npc.name);
            assertEquals(8.5, npc.getPosition().x());
            assertEquals(70, npc.getPosition().y());
            assertEquals(8.25, npc.getPosition().z());
            assertEquals(90f, npc.getPosition().yaw());
            assertEquals(-15f, npc.getPosition().pitch());
            assertEquals("ana", npc.getTag(OWNER));
            assertTrue(instance.getChunkEntities(instance.getChunk(0, 0)).contains(npc));
        }
    }

    @Test
    void theEntityRecordIsInTheChunkItStandsIn() throws Exception {
        try (PumpChunkLoader loader = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(loader);
            instance.loadChunk(2, -1).join();
            spawn(instance, UUID.randomUUID(), "Far", new Pos(40.5, 70, -3.5));
            loader.saveChunk(instance.getChunk(2, -1));

            assertEquals(1, stored(loader, 2, -1).size());
            final PumpEntity record = PumpEntity.fromNbt(stored(loader, 2, -1).get(0));
            assertEquals("pyrocube:npc", record.id());
            assertEquals(40.5, record.x());
            assertEquals("Far", record.data().getString("name"));
        }
    }

    @Test
    void entitiesNoCodecHandlesAreNotStored() throws Exception {
        try (PumpChunkLoader loader = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(loader);
            instance.loadChunk(0, 0).join();
            spawn(instance, UUID.randomUUID(), "Kept", new Pos(1, 70, 1));
            new Entity(EntityType.ARMOR_STAND).setInstance(instance, new Pos(2, 70, 2)).join();
            loader.saveChunk(instance.getChunk(0, 0));
            assertEquals(1, stored(loader, 0, 0).size());
        }
    }

    @Test
    void entitiesOfAnUnknownKindStayInTheFileUntilTheirCodecReturns() throws Exception {
        final UUID id = UUID.randomUUID();
        try (PumpChunkLoader first = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            spawn(instance, id, "Mira", new Pos(3, 70, 3));
            first.saveChunk(instance.getChunk(0, 0));
        }
        // the plugin that owned the NPC is gone: the chunk loads and saves, the NPC is not touched
        try (PumpChunkLoader without = loader(new PumpEntities())) {
            final InstanceContainer instance = instanceOf(without);
            instance.loadChunk(0, 0).join();
            settle();
            assertNull(instance.getEntityByUuid(id));
            without.saveChunk(instance.getChunk(0, 0));

            final PumpChunk saved = without.storage().read(0, 0);
            assertNull(saved.customData().get(ChunkEntities.KEY));
            assertNotNull(saved.customData().get(ChunkEntities.PENDING_KEY));
            assertEquals(1, ChunkEntities.read(saved.customData()).size());
        }
        // the plugin is back
        try (PumpChunkLoader back = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(back);
            instance.loadChunk(0, 0).join();
            final Npc npc = assertInstanceOf(Npc.class, await(instance, id));
            assertEquals("Mira", npc.name);
            back.saveChunk(instance.getChunk(0, 0));
            // alive again, so it moved from the pending list back to the live one
            final PumpChunk saved = back.storage().read(0, 0);
            assertNotNull(saved.customData().get(ChunkEntities.KEY));
            assertNull(saved.customData().get(ChunkEntities.PENDING_KEY));
        }
    }

    @Test
    void aCodecThatFailsLeavesTheEntityInTheFile() throws Exception {
        final UUID id = UUID.randomUUID();
        final AtomicBoolean broken = new AtomicBoolean();
        try (PumpChunkLoader first = loader(new PumpEntities().register(npcCodec(broken)))) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            spawn(instance, id, "Mira", new Pos(3, 70, 3));
            first.saveChunk(instance.getChunk(0, 0));
        }
        broken.set(true);
        try (PumpChunkLoader second = loader(new PumpEntities().register(npcCodec(broken)))) {
            final InstanceContainer instance = instanceOf(second);
            instance.loadChunk(0, 0).join();
            settle();
            assertNull(instance.getEntityByUuid(id));
            second.saveChunk(instance.getChunk(0, 0));
            assertEquals(1, stored(second, 0, 0).size());
        }
        broken.set(false);
        try (PumpChunkLoader third = loader(new PumpEntities().register(npcCodec(broken)))) {
            final InstanceContainer instance = instanceOf(third);
            instance.loadChunk(0, 0).join();
            assertNotNull(await(instance, id));
        }
    }

    @Test
    void aCodecThatFailsToSaveAbortsTheSaveAndTheFileKeepsItsPreviousContent() throws Exception {
        final AtomicBoolean broken = new AtomicBoolean();
        try (PumpChunkLoader loader = loader(new PumpEntities().register(npcCodec(broken)))) {
            final InstanceContainer instance = instanceOf(loader);
            instance.loadChunk(0, 0).join();
            spawn(instance, UUID.randomUUID(), "Old", new Pos(3, 70, 3));
            loader.saveChunk(instance.getChunk(0, 0));
            final CompoundBinaryTag before = stored(loader, 0, 0).get(0);

            broken.set(true);
            instance.setBlock(0, 10, 0, Block.GOLD_BLOCK);
            assertThrows(IllegalStateException.class, () -> loader.saveChunk(instance.getChunk(0, 0)));
            assertEquals(before, stored(loader, 0, 0).get(0));
            // the block placed before the failed save was not stored either: y 10 is section 0
            final PumpChunk onDisk = loader.storage().read(0, 0);
            final int section = -onDisk.minSectionY();
            assertEquals(
                    Block.AIR.stateId(),
                    onDisk.sections().get(section).blocks().get(PumpFormat.blockIndex(0, 10, 0)));
        }
    }

    @Test
    void anEntityThatDiedIsNotResurrected() throws Exception {
        final UUID id = UUID.randomUUID();
        try (PumpChunkLoader first = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            spawn(instance, id, "Mira", new Pos(3, 70, 3));
            first.saveChunk(instance.getChunk(0, 0));
        }
        try (PumpChunkLoader second = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(second);
            instance.loadChunk(0, 0).join();
            final Entity npc = await(instance, id);
            assertNotNull(npc);
            npc.remove();
            second.saveChunk(instance.getChunk(0, 0));
            assertEquals(List.of(), stored(second, 0, 0));
        }
    }

    @Test
    void anEntityAliveElsewhereIsNotSpawnedTwice() throws Exception {
        final UUID id = UUID.randomUUID();
        try (PumpChunkLoader first = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            spawn(instance, id, "Stale", new Pos(3, 70, 3));
            first.saveChunk(instance.getChunk(0, 0));
        }
        try (PumpChunkLoader second = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(second);
            instance.loadChunk(5, 5).join();
            spawn(instance, id, "Fresh", new Pos(88, 70, 88)); // it walked off, the old file is stale
            instance.loadChunk(0, 0).join();
            settle();
            assertEquals("Fresh", ((Npc) instance.getEntityByUuid(id)).name);
            second.saveChunk(instance.getChunk(0, 0));
            assertEquals(List.of(), stored(second, 0, 0), "the stale copy must not come back");
        }
    }

    @Test
    void aRegistryCannotHoldTwoCodecsOfOneId() {
        final PumpEntities entities = new PumpEntities().register(npcCodec());
        assertThrows(IllegalArgumentException.class, () -> entities.register(npcCodec()));
    }

    @Test
    void manyEntitiesInManyChunksSaveInParallelAndAllComeBack() throws Exception {
        final List<UUID> ids = new ArrayList<>();
        try (PumpChunkLoader first = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(first);
            for (int cx = 0; cx < 4; cx++) for (int cz = 0; cz < 4; cz++) instance.loadChunk(cx, cz).join();
            for (int i = 0; i < 160; i++) {
                final UUID id = UUID.randomUUID();
                ids.add(id);
                spawn(instance, id, "n" + i, new Pos(i % 64 + 0.5, 70, i * 7 % 64 + 0.5));
            }
            instance.saveChunksToStorage().join();
        }
        try (PumpChunkLoader second = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(second);
            for (int cx = 0; cx < 4; cx++) for (int cz = 0; cz < 4; cz++) instance.loadChunk(cx, cz).join();
            final long deadline = System.nanoTime() + 10_000_000_000L;
            while (instance.getEntities().size() < ids.size() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            for (int i = 0; i < ids.size(); i++) {
                final Npc npc = assertInstanceOf(Npc.class, instance.getEntityByUuid(ids.get(i)), "npc " + i);
                assertEquals("n" + i, npc.name);
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Custom blocks
    // ---------------------------------------------------------------------------------------

    private static BlockHandler machine(Key key) {
        return new BlockHandler() {
            @Override
            public Key getKey() {
                return key;
            }
        };
    }

    /** A machine's state: counters and an inventory, nested compounds and lists. */
    private static CompoundBinaryTag machineState() {
        final CompoundBinaryTag stack =
                CompoundBinaryTag.builder().putString("item", "minecraft:iron_ingot").putInt("n", 12).build();
        return CompoundBinaryTag.builder()
                .putInt("progress", 37)
                .putDouble("energy", 1234.5)
                .putBoolean("running", true)
                .put("inventory", ListBinaryTag.listBinaryTag(BinaryTagTypes.COMPOUND, List.of(stack, stack)))
                .build();
    }

    @Test
    void aMachineKeepsItsStateAndTravelsWithAnNpcOfTheSameChunk() throws Exception {
        final Key key = Key.key("pyrocube", "smelter");
        final BlockHandler handler = machine(key);
        MinecraftServer.getBlockManager().registerHandler(key, () -> handler);
        final UUID id = UUID.randomUUID();
        try (PumpChunkLoader first = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            instance.setBlock(4, 70, 4, Block.BLAST_FURNACE.withHandler(handler).withNbt(machineState()));
            spawn(instance, id, "Smith", new Pos(5.5, 70, 4.5));
            first.saveChunk(instance.getChunk(0, 0));
        }
        try (PumpChunkLoader second = loader(new PumpEntities().register(npcCodec()))) {
            final InstanceContainer instance = instanceOf(second);
            instance.loadChunk(0, 0).join();
            final Block block = instance.getBlock(4, 70, 4);
            assertEquals(Block.BLAST_FURNACE.id(), block.id());
            assertSame(handler, block.handler());
            assertEquals(machineState(), block.nbt(), "the position and id keys must not leak into the state");
            assertNotNull(await(instance, id));
        }
    }

    @Test
    void aMachineWhoseHandlerIsNotRegisteredIsKeptForWhenItIs() throws Exception {
        final Key key = Key.key("pyrocube", "ghost_machine");
        final BlockHandler handler = machine(key);
        try (PumpChunkLoader first = loader(new PumpEntities())) {
            final InstanceContainer instance = instanceOf(first);
            instance.loadChunk(0, 0).join();
            instance.setBlock(1, 70, 1, Block.FURNACE.withHandler(handler).withNbt(machineState()));
            first.saveChunk(instance.getChunk(0, 0));
        }
        // run without the plugin: a placeholder handler stands in and the file round-trips it
        try (PumpChunkLoader second = loader(new PumpEntities())) {
            final InstanceContainer instance = instanceOf(second);
            instance.loadChunk(0, 0).join();
            final Block block = instance.getBlock(1, 70, 1);
            assertEquals(key, block.handler().getKey());
            assertEquals(machineState(), block.nbt());
            second.saveChunk(instance.getChunk(0, 0));
        }
        MinecraftServer.getBlockManager().registerHandler(key, () -> handler);
        try (PumpChunkLoader third = loader(new PumpEntities())) {
            final InstanceContainer instance = instanceOf(third);
            instance.loadChunk(0, 0).join();
            final Block block = instance.getBlock(1, 70, 1);
            assertSame(handler, block.handler());
            assertEquals(machineState(), block.nbt());
        }
    }
}
