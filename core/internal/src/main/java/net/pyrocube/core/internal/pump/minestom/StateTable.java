package net.pyrocube.core.internal.pump.minestom;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.block.Block;
import net.pyrocube.core.internal.pump.PumpCorruptException;
import net.pyrocube.core.internal.pump.PumpFormat;
import net.pyrocube.core.internal.pump.anvil.BiomeIds;
import net.pyrocube.core.internal.pump.anvil.UnknownBlockPolicy;
import net.pyrocube.core.internal.pump.chunk.Biomes;
import net.pyrocube.core.internal.pump.chunk.BlockStates;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.chunk.PumpSection;
import net.pyrocube.core.internal.pump.chunk.ScheduledTick;

/**
 * What the numeric ids of one Minecraft data version stand for: the name and properties of every
 * block state, the name of every block, the name of every biome. Chunks store ids, so this table,
 * written by the server version that wrote the world, is what lets a newer version understand them.
 *
 * <p>Workflow for a Minestom upgrade:
 *
 * <ol>
 *   <li>On the old version: {@code ./gradlew :core:internal:dumpStateTable -Pout=states-4000.txt}
 *       (or {@link #ofRunningServer} and {@link #write}).
 *   <li>On the new version: {@code PumpLoaderOptions.defaults().withMigrator(StateTable.read(file)
 *       .migrator(biomeIds, UnknownBlockPolicy.FAIL))}.
 *   <li>Chunks migrate as they load and are stored in the new version when next saved.
 * </ol>
 *
 * <p>What is migrated: block state ids of the sections, biome ids, the targets of scheduled block
 * ticks. A block state whose block was removed follows the {@link UnknownBlockPolicy}; one whose
 * properties changed becomes the default state of its block. <b>Not migrated:</b> the content of
 * block entity NBT, entity data and custom data; those are yours (an {@link EntityCodec} or a hook
 * can upgrade its own data).
 *
 * <p>File format: text, UTF-8, one entry per line, the id of an entry is its position in its
 * section.
 *
 * <pre>
 * pump-state-table 1
 * data-version 4000
 * [states] 2
 * minecraft:air
 * minecraft:oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]
 * [blocks] 1
 * minecraft:air
 * [biomes] 1
 * minecraft:plains
 * </pre>
 */
public final class StateTable {
    private static final String HEADER = "pump-state-table 1";

    private final int dataVersion;
    private final List<String> states;
    private final List<String> blocks;
    private final List<String> biomes;

    public StateTable(
            int dataVersion, List<String> states, List<String> blocks, List<String> biomes) {
        this.dataVersion = dataVersion;
        this.states = List.copyOf(states);
        this.blocks = List.copyOf(blocks);
        this.biomes = List.copyOf(biomes);
    }

    public int dataVersion() {
        return dataVersion;
    }

    public int stateCount() {
        return states.size();
    }

    // ---------------------------------------------------------------------------------------
    // Dump and file
    // ---------------------------------------------------------------------------------------

    /** The table of the Minestom on the classpath. */
    public static StateTable ofRunningServer(BiomeIds biomes) {
        final List<String> states = new ArrayList<>();
        for (int id = 0; id < Block.statesCount(); id++)
            states.add(describe(Block.fromStateId(id)));

        final List<String> blocks = new ArrayList<>();
        for (Block block : Block.values()) {
            while (blocks.size() <= block.id()) blocks.add("");
            blocks.set(block.id(), block.name());
        }

        final List<String> biomeNames = new ArrayList<>();
        for (int id = 0; id <= 0xFF; id++) { // biome ids are u8 in the format
            final String name = biomes.nameOf(id);
            if (name == null) break;
            biomeNames.add(name);
        }
        return new StateTable(MinecraftServer.DATA_VERSION, states, blocks, biomeNames);
    }

    private static String describe(Block block) {
        if (block == null) return "";
        final Map<String, String> properties = new TreeMap<>(block.properties());
        if (properties.isEmpty()) return block.name();
        return block.name()
                + properties.entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .collect(Collectors.joining(",", "[", "]"));
    }

    public void write(Path file) throws IOException {
        final List<String> lines = new ArrayList<>();
        lines.add(HEADER);
        lines.add("data-version " + dataVersion);
        for (var section :
                List.of(
                        Map.entry("states", states),
                        Map.entry("blocks", blocks),
                        Map.entry("biomes", biomes))) {
            lines.add("[" + section.getKey() + "] " + section.getValue().size());
            lines.addAll(section.getValue());
        }
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    public static StateTable read(Path file) throws IOException {
        final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        int at = 0;
        if (lines.isEmpty() || !lines.get(at++).equals(HEADER)) {
            throw new PumpCorruptException(file.getFileName() + " is not a state table");
        }
        final int version;
        try {
            version = Integer.parseInt(lines.get(at++).substring("data-version ".length()));
        } catch (RuntimeException e) {
            throw new PumpCorruptException(file.getFileName() + ": bad data-version line", e);
        }
        final List<List<String>> sections = new ArrayList<>();
        for (String name : new String[] {"states", "blocks", "biomes"}) {
            final int count;
            try {
                final String line = lines.get(at++);
                if (!line.startsWith("[" + name + "] ")) throw new IllegalArgumentException(line);
                count = Integer.parseInt(line.substring(name.length() + 3));
                if (count < 0 || at + count > lines.size())
                    throw new IllegalArgumentException(line);
            } catch (RuntimeException e) {
                throw new PumpCorruptException(
                        file.getFileName() + ": bad [" + name + "] section", e);
            }
            sections.add(new ArrayList<>(lines.subList(at, at + count)));
            at += count;
        }
        return new StateTable(version, sections.get(0), sections.get(1), sections.get(2));
    }

    // ---------------------------------------------------------------------------------------
    // Migration
    // ---------------------------------------------------------------------------------------

    /**
     * A migrator that translates the ids of this table to the ones of the running server. Chunks
     * must have been written with this table's data version: a chunk of any other version is
     * refused, since remapping it with the wrong table would silently turn its blocks into others.
     *
     * @param biomes the biome registry of the running server
     * @param unknown what a block state that no longer exists becomes
     */
    public ChunkMigrator migrator(BiomeIds biomes, UnknownBlockPolicy unknown) {
        final int[] stateMap = new int[states.size()];
        for (int i = 0; i < stateMap.length; i++)
            stateMap[i] = resolveState(states.get(i), unknown);
        final int[] blockMap = new int[blocks.size()];
        for (int i = 0; i < blockMap.length; i++) {
            final Block block = blocks.get(i).isEmpty() ? null : Block.fromKey(blocks.get(i));
            blockMap[i] =
                    block != null
                            ? block.id()
                            : unknown == UnknownBlockPolicy.AIR ? Block.AIR.id() : -1;
        }
        final int[] biomeMap = new int[this.biomes.size()];
        for (int i = 0; i < biomeMap.length; i++) {
            final int id = biomes.idOf(this.biomes.get(i));
            biomeMap[i] = id >= 0 ? id : biomes.fallbackId();
        }
        return chunk -> migrate(chunk, stateMap, blockMap, biomeMap);
    }

    private static int resolveState(String description, UnknownBlockPolicy unknown) {
        final int open = description.indexOf('[');
        final Block block =
                description.isEmpty()
                        ? null
                        : Block.fromKey(open < 0 ? description : description.substring(0, open));
        if (block == null) return unknown == UnknownBlockPolicy.AIR ? Block.AIR.stateId() : -1;
        if (open < 0) return block.stateId();
        final Map<String, String> properties = new TreeMap<>();
        for (String pair : description.substring(open + 1, description.length() - 1).split(",")) {
            final int eq = pair.indexOf('=');
            if (eq > 0) properties.put(pair.substring(0, eq), pair.substring(eq + 1));
        }
        try {
            return block.withProperties(properties).stateId();
        } catch (RuntimeException propertiesChanged) {
            return block.defaultState().stateId();
        }
    }

    private PumpChunk migrate(PumpChunk chunk, int[] stateMap, int[] blockMap, int[] biomeMap)
            throws PumpCorruptException {
        if (chunk.dataVersion() != dataVersion) {
            throw new PumpCorruptException(
                    "Chunk "
                            + chunk.x()
                            + ", "
                            + chunk.z()
                            + " was written for data version "
                            + chunk.dataVersion()
                            + " but the state table describes "
                            + dataVersion);
        }
        final List<PumpSection> sections = new ArrayList<>(chunk.sections().size());
        for (PumpSection section : chunk.sections()) {
            final BlockStates blocks = section.blocks();
            final BlockStates newBlocks;
            if (blocks.isUniform()) {
                newBlocks =
                        BlockStates.uniform(
                                lookup(stateMap, blocks.uniformState(), states, "block state"));
            } else {
                final char[] out = new char[PumpFormat.SECTION_BLOCKS];
                for (int i = 0; i < out.length; i++) {
                    out[i] = (char) lookup(stateMap, blocks.get(i), states, "block state");
                }
                newBlocks = BlockStates.of(out);
            }
            final Biomes biomes = section.biomes();
            final Biomes newBiomes;
            if (biomes.isUniform()) {
                newBiomes =
                        Biomes.uniform(
                                lookup(biomeMap, biomes.uniformBiome(), this.biomes, "biome"));
            } else {
                final byte[] out = new byte[PumpFormat.SECTION_BIOMES];
                for (int i = 0; i < out.length; i++) {
                    out[i] = (byte) lookup(biomeMap, biomes.get(i), this.biomes, "biome");
                }
                newBiomes = Biomes.of(out);
            }
            sections.add(
                    new PumpSection(
                            newBlocks, newBiomes, section.blockLight(), section.skyLight()));
        }
        final List<ScheduledTick> ticks = new ArrayList<>(chunk.blockTicks().size());
        for (ScheduledTick t : chunk.blockTicks()) {
            ticks.add(
                    new ScheduledTick(
                            t.x(),
                            t.y(),
                            t.z(),
                            t.delay(),
                            t.priority(),
                            lookup(blockMap, t.targetId(), blocks, "block")));
        }
        return new PumpChunk(
                MinecraftServer.DATA_VERSION,
                chunk.x(),
                chunk.z(),
                chunk.minSectionY(),
                chunk.status(),
                chunk.inhabitedTime(),
                chunk.lightCorrect(),
                chunk.worldSurface(),
                chunk.motionBlocking(),
                chunk.motionBlockingNoLeaves(),
                sections,
                ticks,
                chunk.fluidTicks(),
                chunk.blockEntities(),
                chunk.customData());
    }

    private static int lookup(int[] map, int id, List<String> names, String what)
            throws PumpCorruptException {
        if (id < 0 || id >= map.length) {
            throw new PumpCorruptException(
                    what + " id " + id + " is not in the state table, which has " + map.length);
        }
        if (map[id] < 0) {
            throw new PumpCorruptException(
                    what + " '" + names.get(id) + "' does not exist in this Minecraft version");
        }
        return map[id];
    }

    // ---------------------------------------------------------------------------------------
    // Command line
    // ---------------------------------------------------------------------------------------

    /** {@code dump <file>}: writes the table of the Minestom on the classpath. */
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[0].equals("dump")) {
            System.out.println("usage: dump <file>");
            System.exit(2);
        }
        MinecraftServer.init();
        final StateTable table = ofRunningServer(BiomeIds.of(MinecraftServer.process().biome()));
        table.write(Path.of(args[1]));
        System.out.println(
                "wrote data version "
                        + table.dataVersion
                        + ": "
                        + table.states.size()
                        + " block states, "
                        + table.blocks.size()
                        + " blocks, "
                        + table.biomes.size()
                        + " biomes to "
                        + args[1]);
    }
}
