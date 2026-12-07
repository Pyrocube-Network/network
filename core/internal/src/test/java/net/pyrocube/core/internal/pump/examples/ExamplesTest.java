package net.pyrocube.core.internal.pump.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.block.Block;
import net.pyrocube.core.internal.pump.anvil.ConversionReport;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.level.LevelData;
import net.pyrocube.core.internal.pump.region.PumpStats;
import net.pyrocube.core.internal.pump.region.PumpVerifier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs every example, so the code in {@code docs/pump/EXAMPLES.md} compiles and does what it says,
 * and checks that the document shows exactly the code of the examples.
 */
class ExamplesTest {
    @TempDir Path dir;

    @BeforeAll
    static void bootstrap() {
        MinecraftServer.init();
    }

    private Path fresh(String name) {
        return dir.resolve(name);
    }

    // ---------------------------------------------------------------------------------------
    // Storage without Minestom
    // ---------------------------------------------------------------------------------------

    @Test
    void storageBasics() throws Exception {
        PumpChunk chunk = StorageExamples.writeAndRead(fresh("regions"));
        assertEquals(12, chunk.x());
        assertEquals(-3, chunk.z());
        assertEquals(24, chunk.sections().size());
    }

    @Test
    void chunkModelRoundTripsEverything() throws Exception {
        PumpChunk chunk = StorageExamples.everythingInAChunk(fresh("regions"));
        assertEquals(1_200, chunk.inhabitedTime());
        assertEquals(1, chunk.blockTicks().size());
        assertEquals("pyrocube:furnace", chunk.blockEntities().get(0).getString("id"));
        assertEquals("guild-7", chunk.customData().getString("owner"));
        assertEquals(2, chunk.sections().get(0).blocks().get(4095));
        assertEquals(70, chunk.worldSurface()[17]);
    }

    @Test
    void batchesAndFutures() throws Exception {
        PumpStats stats = StorageExamples.batchesAndAsync(fresh("regions"));
        assertTrue(stats.chunksWritten() >= 65, stats.toString());
        assertTrue(stats.chunksRead() >= 3, stats.toString());
    }

    @Test
    void storageOptions() throws Exception {
        assertNotNull(StorageExamples.options(fresh("regions")));
    }

    @Test
    void dataStore() throws Exception {
        assertEquals(2, StorageExamples.dataStore(fresh("data")).getInt("wave"));
        assertTrue(Files.isDirectory(dir.resolve("data-backup")));
    }

    @Test
    void playerData() throws Exception {
        assertEquals(15, StorageExamples.playerData(fresh("world")).getInt("coins"));
    }

    // ---------------------------------------------------------------------------------------
    // The Minestom loader
    // ---------------------------------------------------------------------------------------

    @Test
    void loaderLifecycle() throws Exception {
        assertEquals(Block.GOLD_BLOCK.stateId(), LoaderExamples.lifecycle(fresh("world")));
    }

    @Test
    void loaderOptions() throws Exception {
        assertNotNull(LoaderExamples.options(fresh("world")));
    }

    @Test
    void loaderHooks() throws Exception {
        List<net.pyrocube.core.internal.pump.chunk.ScheduledTick> ticks = LoaderExamples.hooks(fresh("world"));
        assertEquals(1, ticks.size());
        assertEquals(Block.REDSTONE_WIRE.id(), ticks.get(0).targetId());
    }

    @Test
    void levelData() throws Exception {
        LevelData level = LoaderExamples.levelData(fresh("world"));
        assertEquals("Lobby", level.levelName());
        assertEquals(42L, level.seed());
        assertEquals(48_000, level.worldAge());
        assertEquals("Welcome to the lobby", level.tags().getString("motd"));
    }

    @Test
    void unloadAndAutosave() throws Exception {
        assertEquals(1, LoaderExamples.unloadAndAutosave(fresh("world")));
    }

    @Test
    void machines() throws Exception {
        CompoundBinaryTag nbt = LoaderExamples.machines(fresh("world"));
        assertEquals(37, nbt.getInt("progress"));
        assertTrue(nbt.getBoolean("running"));
    }

    @Test
    void npcs() throws Exception {
        assertEquals("Mira", LoaderExamples.npcs(fresh("world")));
    }

    @Test
    void serverWiring() throws Exception {
        Runnable shutdown = LoaderExamples.serverWiring(fresh("world"));
        shutdown.run();
        assertTrue(Files.isDirectory(dir.resolve("world")));
    }

    // ---------------------------------------------------------------------------------------
    // Operations
    // ---------------------------------------------------------------------------------------

    private Path savedWorld(String name) throws Exception {
        Path world = fresh(name);
        LoaderExamples.lifecycle(world);
        return world;
    }

    @Test
    void verifyAndCompact() throws Exception {
        Path world = savedWorld("world");
        PumpVerifier.CompactReport report = OperationsExamples.verifyAndCompact(world);
        assertTrue(report.clean(), report.toString());
        assertTrue(PumpVerifier.verify(world.resolve("dimensions/minecraft/overworld"), 2).clean());
    }

    @Test
    void backup() throws Exception {
        Path world = savedWorld("world");
        var report = OperationsExamples.backup(world, fresh("backups"));
        assertEquals(2, report.files(), "one region and the level");
        assertTrue(PumpVerifier.verify(dir.resolve("backups/monday"), 2).clean());
        assertTrue(Files.exists(dir.resolve("backups/tuesday/level.pdat")));
    }

    @Test
    void migration() throws Exception {
        int version = OperationsExamples.migration(savedWorld("world"), fresh("states.txt"));
        assertEquals(MinecraftServer.DATA_VERSION, version);
    }

    @Test
    void conversion() throws Exception {
        Path world = savedWorld("world");
        Path regions = world.resolve("dimensions/minecraft/overworld/region");
        ConversionReport report =
                OperationsExamples.conversion(
                        regions,
                        fresh("anvil/region"),
                        fresh("converted/region"),
                        fresh("tool/region"));
        assertEquals(0, report.failed(), report.failures().toString());
        assertEquals(1, report.converted());
        assertTrue(Files.exists(dir.resolve("anvil/level.dat")));
    }

    // ---------------------------------------------------------------------------------------
    // The document shows the code that runs here
    // ---------------------------------------------------------------------------------------

    private static final Pattern REGION =
            Pattern.compile(
                    "^[ \\t]*// example:begin (\\S+)\\n(.*?)^[ \\t]*// example:end \\1\\n",
                    Pattern.DOTALL | Pattern.MULTILINE);

    /** The code between the markers of every example, dedented, by name. */
    private static List<String[]> examples() throws IOException {
        Path sources = Path.of("src/test/java/net/pyrocube/core/internal/pump/examples");
        List<String[]> out = new ArrayList<>();
        try (var files = Files.list(sources)) {
            for (Path file : (Iterable<Path>) files.sorted()::iterator) {
                Matcher m = REGION.matcher(Files.readString(file));
                while (m.find()) out.add(new String[] {m.group(1), dedent(m.group(2))});
            }
        }
        return out;
    }

    static String dedent(String code) {
        List<String> lines = code.lines().toList();
        int indent =
                lines.stream()
                        .filter(l -> !l.isBlank())
                        .mapToInt(l -> l.length() - l.stripLeading().length())
                        .min()
                        .orElse(0);
        StringBuilder out = new StringBuilder();
        for (String line : lines) out.append(line.isBlank() ? "" : line.substring(indent)).append('\n');
        return out.toString();
    }

    @Test
    void theDocumentShowsExactlyTheCodeOfTheExamples() throws IOException {
        Path doc = Path.of("../../docs/pump/EXAMPLES.md");
        String text = Files.readString(doc);
        List<String[]> examples = examples();
        assertTrue(examples.size() >= 15, "found " + examples.size() + " examples");
        List<String> missing = new ArrayList<>();
        for (String[] example : examples) {
            if (!text.contains(example[1])) missing.add(example[0]);
        }
        assertTrue(
                missing.isEmpty(),
                "EXAMPLES.md differs from the source of: "
                        + missing
                        + " (copy the code between the example markers into the document)");
    }
}
