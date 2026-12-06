package net.pyrocube.core.api.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.entity.Entity;
import net.minestom.server.world.DimensionType;
import org.junit.jupiter.api.Test;

class WorldConfigTest {
    private static final Path DIR = Path.of("world");

    private static EntityCodec codec(String id) {
        return new EntityCodec() {
            public Key id() {
                return Key.key("test", id);
            }

            public boolean handles(Entity entity) {
                return false;
            }

            public CompoundBinaryTag save(Entity entity) {
                return CompoundBinaryTag.empty();
            }

            public Entity create(StoredEntity stored) {
                throw new UnsupportedOperationException();
            }
        };
    }

    @Test
    void theDefaultsSuitALiveServer() {
        WorldConfig config = WorldConfig.of(DIR, DimensionType.OVERWORLD);
        assertEquals(DIR, config.directory());
        assertEquals(DimensionType.OVERWORLD, config.dimension());
        assertNull(config.compressionLevel());
        assertNull(config.parallelism());
        assertFalse(config.readOnly());
        assertTrue(config.saveOnUnload());
        assertTrue(config.skipUnchanged());
        assertEquals(WorldConfig.OnDamagedChunk.REGENERATE, config.onDamagedChunk());
        assertEquals(WorldConfig.OnOtherVersion.REJECT, config.onOtherVersion());
        assertTrue(config.entities().isEmpty());
        assertNull(config.migrationTable());
        assertEquals(Duration.ofMinutes(5), config.autosave());
    }

    @Test
    void theBuilderSetsEverything() {
        EntityCodec a = codec("a");
        EntityCodec b = codec("b");
        WorldConfig config =
                WorldConfig.builder(DIR, DimensionType.THE_NETHER)
                        .compressionLevel(9)
                        .parallelism(2)
                        .readOnly(true)
                        .saveOnUnload(false)
                        .skipUnchanged(false)
                        .onDamagedChunk(WorldConfig.OnDamagedChunk.FAIL)
                        .onOtherVersion(WorldConfig.OnOtherVersion.ACCEPT)
                        .entity(a)
                        .entity(b)
                        .migrateFrom(Path.of("states.txt"), WorldConfig.UnknownBlocks.AIR)
                        .autosave(Duration.ofSeconds(30))
                        .build();
        assertEquals(9, config.compressionLevel());
        assertEquals(2, config.parallelism());
        assertTrue(config.readOnly());
        assertFalse(config.saveOnUnload());
        assertFalse(config.skipUnchanged());
        assertEquals(WorldConfig.OnDamagedChunk.FAIL, config.onDamagedChunk());
        assertEquals(WorldConfig.OnOtherVersion.ACCEPT, config.onOtherVersion());
        assertEquals(java.util.List.of(a, b), config.entities(), "in the order they were added");
        assertEquals(Path.of("states.txt"), config.migrationTable());
        assertEquals(WorldConfig.UnknownBlocks.AIR, config.unknownBlocks());
        assertEquals(Duration.ofSeconds(30), config.autosave());
    }

    @Test
    void autosaveCanBeSwitchedOff() {
        assertNull(WorldConfig.builder(DIR, DimensionType.OVERWORLD).noAutosave().build().autosave());
    }

    @Test
    void nonsenseIsRefusedWhenTheConfigIsBuilt() {
        var builder = WorldConfig.builder(DIR, DimensionType.OVERWORLD);
        assertThrows(IllegalArgumentException.class, () -> builder.parallelism(0).build());
        assertThrows(
                IllegalArgumentException.class,
                () -> WorldConfig.builder(DIR, DimensionType.OVERWORLD).autosave(Duration.ZERO).build());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        WorldConfig.builder(DIR, DimensionType.OVERWORLD)
                                .autosave(Duration.ofSeconds(-1))
                                .build());
        assertThrows(NullPointerException.class, () -> WorldConfig.of(null, DimensionType.OVERWORLD));
        assertThrows(NullPointerException.class, () -> WorldConfig.of(DIR, null));
        assertThrows(
                NullPointerException.class,
                () -> WorldConfig.builder(DIR, DimensionType.OVERWORLD).entity(null));
    }

    @Test
    void theConfigDoesNotShareItsCodecListWithTheBuilder() {
        var builder = WorldConfig.builder(DIR, DimensionType.OVERWORLD).entity(codec("a"));
        WorldConfig first = builder.build();
        builder.entity(codec("b"));
        assertEquals(1, first.entities().size());
        assertEquals(2, builder.build().entities().size());
        assertThrows(UnsupportedOperationException.class, () -> first.entities().add(codec("c")));
    }
}
