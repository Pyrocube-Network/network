package net.pyrocube.core.api.world;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minestom.server.instance.InstanceContainer;

/**
 * A world that is kept on disk: a Minestom instance whose chunks, level data (world age, clocks,
 * weather, border, tags), custom blocks and entities are saved and restored, together with the
 * player and plugin data stored beside it. Open one with {@link Worlds#open} or, in a server,
 * {@link net.pyrocube.core.api.server.PyroServer#openWorld}, which also saves and closes it when
 * the server stops.
 *
 * <p>What is saved without being asked: a chunk when Minestom unloads it (entities included), and
 * everything every {@link WorldConfig#autosave() autosave interval} (by default 5 minutes), where
 * chunks that did not change are left out. {@link #save()} saves everything now.
 *
 * <p>Custom blocks (machines) need nothing here: register a {@code BlockHandler} before the first
 * chunk loads and the handler key and the block's NBT are saved with the chunk. Custom entities
 * need an {@link EntityCodec}.
 *
 * <p>Thread safe, every method may be called from any thread.
 */
public interface World extends AutoCloseable {
    /** The instance of this world. Set its generator before any chunk loads. */
    InstanceContainer instance();

    /** The world directory given in the configuration. */
    Path directory();

    /** The directory of the dimension: the regions and the level file live here. */
    Path dimensionDirectory();

    /**
     * Saves the level and every loaded chunk, off the tick thread; the future completes when
     * everything is durable.
     */
    CompletableFuture<Void> save();

    /** Per player data, in {@code <directory>/playerdata}. */
    NbtStore<UUID> players();

    /** Data of your own (islands, quests, ...), by name, in {@code <directory>/data}. */
    NbtStore<String> data();

    /**
     * Copies what is saved of the world into {@code target}, with the same layout as the world
     * directory (regions, level, player and plugin data), while the world is in use. Each file is
     * copied as one consistent state; call {@link #save()} first for a copy of the present state.
     * Restoring is copying the files back while the server is stopped. {@code target} must not hold
     * the files already.
     */
    Backup backup(Path target) throws IOException;

    CompletableFuture<Backup> backupAsync(Path target);

    /** Counters since the world was opened. */
    Stats stats();

    /**
     * Saves everything, then releases the files and stops the autosave. Safe to call twice. A
     * server using {@link net.pyrocube.core.api.server.PyroServer#openWorld} does not need to.
     *
     * @throws java.io.UncheckedIOException if saving or closing failed
     */
    @Override
    void close();

    /**
     * Files and bytes copied by a backup.
     *
     * @param files files copied
     * @param bytes their size
     */
    record Backup(int files, long bytes) {}

    /**
     * Counters of the chunk storage.
     *
     * @param chunksRead chunks read from disk
     * @param chunksWritten chunks written
     * @param storedBytes compressed bytes read and written
     * @param commits region commits
     */
    record Stats(long chunksRead, long chunksWritten, long storedBytes, long commits) {}
}
