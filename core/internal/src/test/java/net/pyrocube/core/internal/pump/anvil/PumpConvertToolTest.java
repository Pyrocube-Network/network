package net.pyrocube.core.internal.pump.anvil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.minestom.server.MinecraftServer;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.level.PumpDataStore;
import net.pyrocube.core.internal.pump.region.PumpStorage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PumpConvertToolTest {
    @TempDir Path dir;

    @BeforeAll
    static void bootstrap() {
        MinecraftServer.init();
    }

    private static String run(int expectedCode, String... args) throws Exception {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final int code =
                PumpConvertTool.run(
                        args,
                        new PrintStream(bytes),
                        BiomeIds.of(MinecraftServer.process().biome()));
        assertEquals(expectedCode, code, bytes.toString());
        return bytes.toString();
    }

    @Test
    void roundTripWithTheRealBiomeRegistry() throws Exception {
        final List<PumpChunk> chunks = new ArrayList<>();
        for (int x = 0; x < 6; x++) chunks.add(AnvilFixtures.validChunk(x, x * 2, x));
        try (PumpStorage s = PumpStorage.open(dir.resolve("a"))) {
            s.writeAll(chunks);
        }
        final String toAnvil = run(0, "pump-to-anvil", dir.resolve("a").toString(), dir.resolve("m").toString());
        assertTrue(toAnvil.contains("converted=6"), toAnvil);
        assertTrue(Files.exists(dir.resolve("m/r.0.0.mca")));

        final String toPump =
                run(0, "anvil-to-pump", dir.resolve("m").toString(), dir.resolve("b").toString(), "--level=6", "--threads=2", "--unknown-blocks=air");
        assertTrue(toPump.contains("converted=6"), toPump);
        try (PumpStorage s = PumpStorage.open(dir.resolve("b"))) {
            for (PumpChunk expected : chunks) assertEquals(expected, s.read(expected.x(), expected.z()));
        }
    }

    @Test
    void usageErrors() throws Exception {
        assertTrue(run(2).contains("usage"));
        assertTrue(run(2, "sideways", "a", "b").contains("Unknown mode"));
        assertTrue(run(2, "anvil-to-pump", "a", "b", "--bogus").contains("Unknown option"));
        assertTrue(run(2, "anvil-to-pump", "a", "b", "--level=abc").contains("Invalid option"));
    }

    @Test
    void theLevelFileTravelsWithTheRegions() throws Exception {
        final Path anvil = dir.resolve("anvil");
        try (PumpStorage s = PumpStorage.open(dir.resolve("seed"))) {
            s.write(AnvilFixtures.validChunk(0, 0, 1));
        }
        run(0, "pump-to-anvil", dir.resolve("seed").toString(), anvil.resolve("region").toString());
        BinaryTagIO.writer()
                .write(LevelConverterTest.vanilla(), anvil.resolve("level.dat"), BinaryTagIO.Compression.GZIP);

        final String toPump =
                run(0, "anvil-to-pump", anvil.resolve("region").toString(), dir.resolve("pump/region").toString());
        assertTrue(toPump.contains("level: converted"), toPump);
        try (PumpDataStore store = PumpDataStore.open(dir.resolve("pump"))) {
            assertEquals("Survival", store.readLevel().levelName());
        }

        final String back =
                run(0, "pump-to-anvil", dir.resolve("pump/region").toString(), dir.resolve("again/region").toString());
        assertTrue(back.contains("level: converted"), back);
        assertEquals(
                LevelConverterTest.vanilla(),
                BinaryTagIO.reader().read(dir.resolve("again/level.dat"), BinaryTagIO.Compression.GZIP));
    }

    @Test
    void noLevelSkipsItAndAMissingOneIsNoted() throws Exception {
        final Path anvil = dir.resolve("anvil");
        try (PumpStorage s = PumpStorage.open(dir.resolve("seed"))) {
            s.write(AnvilFixtures.validChunk(0, 0, 1));
        }
        run(0, "pump-to-anvil", dir.resolve("seed").toString(), anvil.resolve("region").toString());
        BinaryTagIO.writer()
                .write(LevelConverterTest.vanilla(), anvil.resolve("level.dat"), BinaryTagIO.Compression.GZIP);

        final String skipped =
                run(0, "anvil-to-pump", anvil.resolve("region").toString(), dir.resolve("p1/region").toString(), "--no-level");
        assertFalse(skipped.contains("level:"), skipped);
        assertFalse(Files.exists(dir.resolve("p1/level.pdat")));

        final String missing =
                run(0, "pump-to-anvil", dir.resolve("seed").toString(), dir.resolve("a2/region").toString());
        assertTrue(missing.contains("level: none found"), missing);
    }

    @Test
    void anUnreadableLevelFailsTheRun() throws Exception {
        final Path anvil = dir.resolve("anvil");
        try (PumpStorage s = PumpStorage.open(dir.resolve("seed"))) {
            s.write(AnvilFixtures.validChunk(0, 0, 1));
        }
        run(0, "pump-to-anvil", dir.resolve("seed").toString(), anvil.resolve("region").toString());
        Files.write(anvil.resolve("level.dat"), new byte[] {1, 2, 3, 4});
        final String out =
                run(1, "anvil-to-pump", anvil.resolve("region").toString(), dir.resolve("p/region").toString());
        assertTrue(out.contains("failed: level:"), out);
        assertTrue(out.contains("converted=1"), "the regions were still converted: " + out);
    }
}
