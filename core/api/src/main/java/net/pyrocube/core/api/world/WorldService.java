package net.pyrocube.core.api.world;

import java.io.IOException;
import java.nio.file.Path;

/**
 * What {@link Worlds} calls. Implemented by {@code core:internal} (on top of the PUMP world format)
 * and found with {@link java.util.ServiceLoader}; servers never use it directly.
 */
public interface WorldService {
    World open(WorldConfig config);

    Worlds.Check verify(Path directory) throws IOException;

    Worlds.Compaction compact(Path directory, boolean dropDamaged) throws IOException;

    Worlds.Conversion anvilToPump(
            Path anvilRegions, Path pumpRegions, WorldConfig.UnknownBlocks unknown)
            throws IOException;

    Worlds.Conversion pumpToAnvil(
            Path pumpRegions, Path anvilRegions, WorldConfig.UnknownBlocks unknown)
            throws IOException;

    void writeStateTable(Path file) throws IOException;
}
