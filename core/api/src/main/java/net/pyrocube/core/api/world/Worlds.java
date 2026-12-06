package net.pyrocube.core.api.world;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Entry point for worlds kept on disk, and the tools to look after them. A server opens its worlds
 * with {@link net.pyrocube.core.api.server.PyroServer#openWorld}; this class is for everything else
 * (commands, tests, tooling).
 *
 * <pre>{@code
 * try (World world = Worlds.open(WorldConfig.of(Path.of("world"), DimensionType.OVERWORLD))) {
 *     world.instance().setGenerator(unit -> unit.modifier().fillHeight(0, 40, Block.GRASS_BLOCK));
 * }
 *
 * Worlds.Check check = Worlds.verify(world.dimensionDirectory());   // best on a stopped world
 * }</pre>
 *
 * <p>The implementation comes from {@code core:internal}, which every server has at runtime.
 */
public final class Worlds {
    private Worlds() {}

    private static final class Holder {
        static final WorldService SERVICE = load();

        private static WorldService load() {
            for (WorldService service : ServiceLoader.load(WorldService.class)) return service;
            throw new IllegalStateException(
                    "No WorldService on the classpath: add core:internal to the runtime classpath");
        }
    }

    /**
     * Opens the world described by {@code config}: the instance is created, its level restored, and
     * the autosave started. Call it once Minestom is initialized.
     */
    public static World open(WorldConfig config) {
        return Holder.SERVICE.open(config);
    }

    /**
     * Decodes every chunk of every region of {@code directory} and every data file beside them,
     * writing nothing and taking no lock. {@code directory} is a world directory (all its
     * dimensions are checked), a dimension directory or a {@code region} directory. Exact for a
     * stopped world or a backup; on a live world a chunk rewritten during the check can be reported
     * as damaged, run it again.
     */
    public static Check verify(Path directory) throws IOException {
        return Holder.SERVICE.verify(directory);
    }

    /**
     * Rewrites the regions of {@code directory} (a world, dimension or {@code region} directory, as
     * for {@link #verify}) without their free sectors. <b>Stop the server first.</b> A region with
     * a damaged chunk is left alone unless {@code dropDamaged}, which discards the damaged chunks
     * so they are generated again.
     */
    public static Compaction compact(Path directory, boolean dropDamaged) throws IOException {
        return Holder.SERVICE.compact(directory, dropDamaged);
    }

    /**
     * Converts a vanilla world to this format: every {@code r.X.Z.mca} of {@code anvilRegions} into
     * {@code pumpRegions}, and the {@code level.dat} beside the region directory. The result is
     * valid for the Minecraft version of this server. Needs Minestom initialized.
     */
    public static Conversion anvilToPump(
            Path anvilRegions, Path pumpRegions, WorldConfig.UnknownBlocks unknown)
            throws IOException {
        return Holder.SERVICE.anvilToPump(anvilRegions, pumpRegions, unknown);
    }

    /** The reverse of {@link #anvilToPump}. */
    public static Conversion pumpToAnvil(
            Path pumpRegions, Path anvilRegions, WorldConfig.UnknownBlocks unknown)
            throws IOException {
        return Holder.SERVICE.pumpToAnvil(pumpRegions, anvilRegions, unknown);
    }

    /**
     * Writes what the block state and biome ids of this Minecraft version mean. Do it on the old
     * server version before upgrading, then pass the file to {@link
     * WorldConfig.Builder#migrateFrom} on the new one. Needs Minestom initialized.
     */
    public static void writeStateTable(Path file) throws IOException {
        Holder.SERVICE.writeStateTable(file);
    }

    /**
     * Result of {@link #verify}.
     *
     * @param regions region files checked
     * @param chunks chunks that passed every check
     * @param dataFiles data files checked
     * @param bytes size of the region files
     * @param reclaimableBytes what {@link #compact} could give back
     * @param problems one line per defect: the file, the chunk, what is wrong
     */
    public record Check(
            int regions,
            int chunks,
            int dataFiles,
            long bytes,
            long reclaimableBytes,
            List<String> problems) {
        public boolean clean() {
            return problems.isEmpty();
        }
    }

    /**
     * Result of {@link #compact}.
     *
     * @param regionsRewritten region files replaced by a compact one
     * @param regionsUntouched region files left as they were: already compact, or not compacted
     *     because of a problem
     * @param chunksDropped damaged chunks discarded
     * @param bytesBefore size of the regions before
     * @param bytesAfter size of the regions after
     * @param problems one line per region that could not be compacted
     * @param dropped one line per chunk that was discarded
     */
    public record Compaction(
            int regionsRewritten,
            int regionsUntouched,
            int chunksDropped,
            long bytesBefore,
            long bytesAfter,
            List<String> problems,
            List<String> dropped) {
        public boolean clean() {
            return problems.isEmpty();
        }
    }

    /**
     * Result of a conversion between Anvil and this format.
     *
     * @param regions region files converted
     * @param converted chunks converted
     * @param failed chunks that could not be converted and were skipped
     * @param warnings non fatal problems of converted chunks
     * @param failures the first failures, one line each
     * @param levelConverted whether a level file was found and converted
     */
    public record Conversion(
            int regions,
            int converted,
            int failed,
            int warnings,
            List<String> failures,
            boolean levelConverted) {
        public boolean clean() {
            return failed == 0;
        }
    }
}
