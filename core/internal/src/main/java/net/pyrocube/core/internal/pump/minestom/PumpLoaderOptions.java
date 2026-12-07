package net.pyrocube.core.internal.pump.minestom;

import java.util.Objects;
import net.pyrocube.core.internal.pump.chunk.ChunkStatus;
import net.pyrocube.core.internal.pump.region.PumpOptions;

/**
 * Behavior of a {@link PumpChunkLoader}.
 *
 * @param storage options of the underlying {@link
 *     net.pyrocube.core.internal.pump.region.PumpStorage}
 * @param dataVersionPolicy handling of chunks from another data version when there is no {@code
 *     migrator}
 * @param corruptChunkPolicy handling of chunks that fail validation
 * @param minimumStatus chunks below this generation status are treated as absent so the generator
 *     completes them, {@link ChunkStatus#FULL} by default
 * @param hooks extension points
 * @param entities the entities to persist with the chunks, none by default (see {@link
 *     PumpEntities})
 * @param saveOnUnload whether a chunk is saved when Minestom unloads it, so that nothing that
 *     happened since the last save, entities included, is lost with it. On by default. The chunk is
 *     snapshotted on the unloading thread and written asynchronously; a reload of the chunk waits
 *     for that write. Has no effect on a read-only storage.
 * @param skipUnchanged whether saving leaves out a chunk that has not changed since this loader
 *     read or wrote it: its stored payload would be the same, only the {@code LastUpdate} stamp
 *     would differ. On by default. {@code LastUpdate} is then the world age of the last save that
 *     changed the chunk.
 * @param migrator brings chunks of another data version up to date while loading them, {@code null}
 *     for none (then {@code dataVersionPolicy} decides). See {@link StateTable}.
 */
public record PumpLoaderOptions(
        PumpOptions storage,
        DataVersionPolicy dataVersionPolicy,
        CorruptChunkPolicy corruptChunkPolicy,
        ChunkStatus minimumStatus,
        PumpChunkHooks hooks,
        PumpEntities entities,
        boolean saveOnUnload,
        boolean skipUnchanged,
        ChunkMigrator migrator) {

    public PumpLoaderOptions {
        Objects.requireNonNull(storage, "storage");
        Objects.requireNonNull(dataVersionPolicy, "dataVersionPolicy");
        Objects.requireNonNull(corruptChunkPolicy, "corruptChunkPolicy");
        Objects.requireNonNull(minimumStatus, "minimumStatus");
        Objects.requireNonNull(hooks, "hooks");
        Objects.requireNonNull(entities, "entities");
    }

    public static PumpLoaderOptions defaults() {
        return new PumpLoaderOptions(
                PumpOptions.defaults(),
                DataVersionPolicy.REJECT,
                CorruptChunkPolicy.REGENERATE,
                ChunkStatus.FULL,
                PumpChunkHooks.NONE,
                new PumpEntities(),
                true,
                true,
                null);
    }

    public PumpLoaderOptions withStorage(PumpOptions value) {
        return new PumpLoaderOptions(
                value,
                dataVersionPolicy,
                corruptChunkPolicy,
                minimumStatus,
                hooks,
                entities,
                saveOnUnload,
                skipUnchanged,
                migrator);
    }

    public PumpLoaderOptions withDataVersionPolicy(DataVersionPolicy value) {
        return new PumpLoaderOptions(
                storage,
                value,
                corruptChunkPolicy,
                minimumStatus,
                hooks,
                entities,
                saveOnUnload,
                skipUnchanged,
                migrator);
    }

    public PumpLoaderOptions withCorruptChunkPolicy(CorruptChunkPolicy value) {
        return new PumpLoaderOptions(
                storage,
                dataVersionPolicy,
                value,
                minimumStatus,
                hooks,
                entities,
                saveOnUnload,
                skipUnchanged,
                migrator);
    }

    public PumpLoaderOptions withMinimumStatus(ChunkStatus value) {
        return new PumpLoaderOptions(
                storage,
                dataVersionPolicy,
                corruptChunkPolicy,
                value,
                hooks,
                entities,
                saveOnUnload,
                skipUnchanged,
                migrator);
    }

    public PumpLoaderOptions withHooks(PumpChunkHooks value) {
        return new PumpLoaderOptions(
                storage,
                dataVersionPolicy,
                corruptChunkPolicy,
                minimumStatus,
                value,
                entities,
                saveOnUnload,
                skipUnchanged,
                migrator);
    }

    public PumpLoaderOptions withEntities(PumpEntities value) {
        return new PumpLoaderOptions(
                storage,
                dataVersionPolicy,
                corruptChunkPolicy,
                minimumStatus,
                hooks,
                value,
                saveOnUnload,
                skipUnchanged,
                migrator);
    }

    public PumpLoaderOptions withSaveOnUnload(boolean value) {
        return new PumpLoaderOptions(
                storage,
                dataVersionPolicy,
                corruptChunkPolicy,
                minimumStatus,
                hooks,
                entities,
                value,
                skipUnchanged,
                migrator);
    }

    public PumpLoaderOptions withSkipUnchanged(boolean value) {
        return new PumpLoaderOptions(
                storage,
                dataVersionPolicy,
                corruptChunkPolicy,
                minimumStatus,
                hooks,
                entities,
                saveOnUnload,
                value,
                migrator);
    }

    public PumpLoaderOptions withMigrator(ChunkMigrator value) {
        return new PumpLoaderOptions(
                storage,
                dataVersionPolicy,
                corruptChunkPolicy,
                minimumStatus,
                hooks,
                entities,
                saveOnUnload,
                skipUnchanged,
                value);
    }
}
