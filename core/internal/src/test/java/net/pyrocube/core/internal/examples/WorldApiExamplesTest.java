package net.pyrocube.core.internal.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import net.pyrocube.core.api.world.World;
import net.pyrocube.core.api.world.WorldConfig;
import net.pyrocube.core.api.world.Worlds;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the examples of {@code docs/api/WORLDS.md}, and checks that the document shows exactly
 * their code.
 */
class WorldApiExamplesTest {
    @TempDir Path dir;

    @BeforeAll
    static void bootstrap() {
        MinecraftServer.init();
    }

    private static World generated(World world) {
        world.instance().setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
        return world;
    }

    @Test
    void configurationBuilds() {
        WorldConfig config = WorldApiExamples.configuration(dir.resolve("w"));
        assertEquals(6, config.compressionLevel());
        assertEquals(4, config.parallelism());
    }

    @Test
    void aWorldWithoutAServerSurvivesARestart() {
        assertEquals(
                Block.GOLD_BLOCK.stateId(), WorldApiExamples.withoutAServer(dir.resolve("w")));
    }

    @Test
    void aMachineAndABankerSurviveARestart() throws Exception {
        Path directory = dir.resolve("w");
        World first = generated(WorldApiExamples.worldWithBankers(directory));
        first.instance().loadChunk(0, 0).join();
        WorldApiExamples.placeMachine(first);
        first.close();

        WorldConfig config =
                WorldConfig.builder(directory, net.minestom.server.world.DimensionType.OVERWORLD)
                        .entity(new WorldApiExamples.BankerCodec())
                        .noAutosave()
                        .build();
        World second = generated(Worlds.open(config));
        second.instance().loadChunk(0, 0).join();
        assertEquals(
                37, second.instance().getBlock(4, 41, 4).nbt().getInt("progress"));
        second.close();
    }

    @Test
    void playersDataBackupAndMaintenance() throws Exception {
        World world =
                generated(
                        Worlds.open(
                                WorldConfig.builder(
                                                dir.resolve("w"),
                                                net.minestom.server.world.DimensionType.OVERWORLD)
                                        .noAutosave()
                                        .build()));
        world.instance().loadChunk(0, 0).join();
        assertEquals(20, WorldApiExamples.playersAndData(world, UUID.randomUUID()));
        assertEquals(4, WorldApiExamples.backup(world, dir.resolve("backups")));
        world.close();

        assertEquals(List.of(), WorldApiExamples.maintenance(dir.resolve("w")));
    }

    @Test
    void upgradeAndConvert() throws Exception {
        World world = WorldApiExamples.upgrade(dir.resolve("w"), dir.resolve("table.txt"));
        generated(world).instance().loadChunk(0, 0).join();
        world.close();
        assertTrue(Files.exists(dir.resolve("table.txt")));

        Path regions = dir.resolve("w/dimensions/minecraft/overworld/region");
        assertEquals(
                2,
                WorldApiExamples.convert(
                        regions, dir.resolve("anvil/region"), dir.resolve("imported/region")));
    }

    // ---------------------------------------------------------------------------------------
    // The document shows the code that runs here
    // ---------------------------------------------------------------------------------------

    private static final Pattern REGION =
            Pattern.compile(
                    "^[ \\t]*// example:begin (\\S+)\\n(.*?)^[ \\t]*// example:end \\1\\n",
                    Pattern.DOTALL | Pattern.MULTILINE);

    private static String dedent(String code) {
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
        String doc = Files.readString(Path.of("../../docs/api/WORLDS.md"));
        Matcher m =
                REGION.matcher(
                        Files.readString(
                                Path.of(
                                        "src/test/java/net/pyrocube/core/internal/examples/WorldApiExamples.java")));
        List<String> missing = new ArrayList<>();
        int found = 0;
        while (m.find()) {
            found++;
            if (!doc.contains(dedent(m.group(2)))) missing.add(m.group(1));
        }
        assertTrue(found >= 10, "found " + found + " examples");
        assertTrue(
                missing.isEmpty(),
                "WORLDS.md differs from the source of "
                        + missing
                        + " (copy the code between the example markers into the document)");
    }
}
