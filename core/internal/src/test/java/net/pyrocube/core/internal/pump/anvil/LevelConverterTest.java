package net.pyrocube.core.internal.pump.anvil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.kyori.adventure.nbt.StringBinaryTag;
import net.pyrocube.core.internal.pump.PumpCorruptException;
import net.pyrocube.core.internal.pump.level.LevelData;
import net.pyrocube.core.internal.pump.level.PumpDataStore;
import net.pyrocube.core.internal.pump.region.PumpOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LevelConverterTest {
    @TempDir Path dir;

    /** A level.dat in the shape current vanilla writes, with fields PUMP has no place for. */
    static CompoundBinaryTag vanilla() {
        final CompoundBinaryTag data =
                CompoundBinaryTag.builder()
                        .putInt("DataVersion", 4556)
                        .putInt("version", 19133)
                        .putString("LevelName", "Survival")
                        .putLong("LastPlayed", 1_730_000_000_000L)
                        .putLong("Time", 482_000L)
                        .putLong("DayTime", 13_000L)
                        .putBoolean("raining", true)
                        .putBoolean("thundering", false)
                        .putInt("SpawnX", 128)
                        .putInt("SpawnY", 72)
                        .putInt("SpawnZ", -64)
                        .putFloat("SpawnAngle", 90f)
                        .putDouble("BorderSize", 1024.0)
                        .putDouble("BorderCenterX", 16.5)
                        .putDouble("BorderCenterZ", -8.5)
                        .putDouble("BorderWarningBlocks", 7)
                        .putDouble("BorderWarningTime", 12)
                        .putBoolean("hardcore", true)
                        .putByte("Difficulty", (byte) 3)
                        .put(
                                "WorldGenSettings",
                                CompoundBinaryTag.builder()
                                        .putLong("seed", -77L)
                                        .putBoolean("generate_features", true)
                                        .build())
                        .put(
                                "DataPacks",
                                CompoundBinaryTag.builder()
                                        .put(
                                                "Enabled",
                                                ListBinaryTag.listBinaryTag(
                                                        BinaryTagTypes.STRING,
                                                        java.util.List.of(
                                                                StringBinaryTag.stringBinaryTag("vanilla"))))
                                        .build())
                        .build();
        return CompoundBinaryTag.builder().put("Data", data).build();
    }

    @Test
    void mapsTheModeledFields() throws Exception {
        final LevelData level = LevelConverter.toPump(vanilla());
        assertEquals(4556, level.dataVersion());
        assertEquals("Survival", level.levelName());
        assertEquals(-77L, level.seed());
        assertEquals(1_730_000_000_000L, level.lastPlayed());
        assertEquals(482_000L, level.worldAge());
        assertEquals(
                new LevelData.Clock(13_000L, 1f, false), level.clocks().get("minecraft:overworld"));
        assertEquals(new LevelData.Weather(1f, 0f), level.weather());
        assertEquals(new LevelData.Border(1024, 16.5, -8.5, 7, 12, 29_999_984), level.border());
        assertEquals(new LevelData.Spawn(128, 72, -64, 90f, 0f), level.spawn());
    }

    @Test
    void theWholeVanillaDataTravelsAlong() throws Exception {
        final LevelData level = LevelConverter.toPump(vanilla());
        assertEquals(
                vanilla().getCompound("Data"), level.extra().getCompound(LevelConverter.ANVIL_KEY));
    }

    @Test
    void anUntouchedLevelComesBackIdentical() throws Exception {
        final CompoundBinaryTag original = vanilla();
        assertEquals(original, LevelConverter.toAnvil(LevelConverter.toPump(original)));
    }

    @Test
    void editsOnThePumpSideLandInTheVanillaFile() throws Exception {
        final LevelData edited =
                LevelConverter.toPump(vanilla())
                        .toBuilder()
                        .levelName("Renamed")
                        .worldAge(9L)
                        .seed(5L)
                        .weather(new LevelData.Weather(0f, 1f))
                        .spawn(new LevelData.Spawn(1, 2, 3, 45f, 0f))
                        .build();
        final CompoundBinaryTag data = LevelConverter.toAnvil(edited).getCompound("Data");
        assertEquals("Renamed", data.getString("LevelName"));
        assertEquals(9L, data.getLong("Time"));
        assertEquals(5L, data.getCompound("WorldGenSettings").getLong("seed"));
        assertTrue(data.getCompound("WorldGenSettings").getBoolean("generate_features"));
        assertFalse(data.getBoolean("raining"));
        assertTrue(data.getBoolean("thundering"));
        assertEquals(1, data.getInt("SpawnX"));
        assertEquals(45f, data.getFloat("SpawnAngle"));
        // untouched, unmodeled fields are still there
        assertTrue(data.getBoolean("hardcore"));
        assertEquals(3, data.getByte("Difficulty"));
        assertEquals(1, data.getCompound("DataPacks").getList("Enabled").size());
    }

    @Test
    void aLevelThatDidNotComeFromAnvilStillMakesALevelDat() {
        final LevelData level =
                LevelData.builder()
                        .dataVersion(4556)
                        .levelName("Native")
                        .seed(11L)
                        .worldAge(100L)
                        .build();
        final CompoundBinaryTag data = LevelConverter.toAnvil(level).getCompound("Data");
        assertEquals(19133, data.getInt("version"));
        assertEquals(11L, data.getLong("RandomSeed"));
        assertEquals("Native", data.getString("LevelName"));
        assertFalse(data.keySet().contains("BorderSize"), "no border was stored, so none is written");
        assertFalse(data.keySet().contains("SpawnX"));
    }

    @Test
    void sparseAndLegacyFilesGetDefaults() throws Exception {
        final CompoundBinaryTag legacy =
                CompoundBinaryTag.builder()
                        .put(
                                "Data",
                                CompoundBinaryTag.builder()
                                        .putLong("RandomSeed", 8L) // before WorldGenSettings
                                        .build())
                        .build();
        final LevelData level = LevelConverter.toPump(legacy);
        assertEquals(8L, level.seed());
        assertEquals("", level.levelName());
        assertNull(level.border());
        assertNull(level.spawn());
        assertEquals(LevelData.Weather.CLEAR, level.weather());
        assertTrue(level.clocks().isEmpty());
    }

    @Test
    void aFileWithoutDataIsRejected() {
        assertThrows(PumpCorruptException.class, () -> LevelConverter.toPump(CompoundBinaryTag.empty()));
    }

    @Test
    void filesRoundTripThroughBothDirections() throws Exception {
        final Path anvil = dir.resolve("anvil");
        Files.createDirectories(anvil);
        BinaryTagIO.writer()
                .write(vanilla(), anvil.resolve("level.dat"), BinaryTagIO.Compression.GZIP);

        final PumpOptions options = PumpOptions.defaults();
        assertTrue(LevelConverter.anvilToPump(anvil, dir.resolve("pump"), options));
        try (PumpDataStore store = PumpDataStore.open(dir.resolve("pump"))) {
            assertEquals(LevelConverter.toPump(vanilla()), store.readLevel());
        }

        assertTrue(LevelConverter.pumpToAnvil(dir.resolve("pump"), dir.resolve("back"), options));
        assertEquals(
                vanilla(),
                BinaryTagIO.reader()
                        .read(dir.resolve("back/level.dat"), BinaryTagIO.Compression.GZIP));
        assertFalse(Files.exists(dir.resolve("back/level.dat_new")), "no temporary file is left");
    }

    @Test
    void aMissingLevelIsNotAnError() throws Exception {
        final PumpOptions options = PumpOptions.defaults();
        assertFalse(LevelConverter.anvilToPump(dir.resolve("nothing"), dir.resolve("out"), options));
        assertFalse(LevelConverter.pumpToAnvil(dir.resolve("nothing"), dir.resolve("out"), options));
        assertFalse(Files.exists(dir.resolve("out")), "nothing is created for nothing");
    }
}
