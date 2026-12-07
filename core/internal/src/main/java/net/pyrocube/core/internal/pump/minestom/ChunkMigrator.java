package net.pyrocube.core.internal.pump.minestom;

import java.io.IOException;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;

/**
 * Brings a chunk written for another Minecraft data version up to date while it is loaded, so that
 * an upgrade of Minestom does not need a trip through the Anvil format. Install one with {@link
 * PumpLoaderOptions#withMigrator}; {@link StateTable#migrator} builds the usual one.
 *
 * <p>Called for every chunk whose data version is not {@link
 * net.minestom.server.MinecraftServer#DATA_VERSION}, on the loading thread. The result must have
 * the running data version and the same position. The stored file is not touched: the migrated
 * chunk is written the next time the chunk is saved.
 *
 * <p>A failure is never answered by regenerating the chunk, whatever the {@link
 * CorruptChunkPolicy}: the load fails with the exception and the stored chunk stays as it is, so a
 * wrong table can never overwrite a world with generated terrain.
 */
@FunctionalInterface
public interface ChunkMigrator {
    PumpChunk migrate(PumpChunk chunk) throws IOException;
}
