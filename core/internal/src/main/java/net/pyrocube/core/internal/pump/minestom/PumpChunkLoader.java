package net.pyrocube.core.internal.pump.minestom;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.CoordConversion;
import net.minestom.server.event.instance.InstanceChunkUnloadEvent;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.ChunkLoader;
import net.minestom.server.instance.Instance;
import net.pyrocube.core.internal.pump.PumpCorruptException;
import net.pyrocube.core.internal.pump.PumpException;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.concurrent.Async;
import net.pyrocube.core.internal.pump.concurrent.Parallel;
import net.pyrocube.core.internal.pump.level.LevelData;
import net.pyrocube.core.internal.pump.level.PumpDataStore;
import net.pyrocube.core.internal.pump.region.BackupReport;
import net.pyrocube.core.internal.pump.region.PumpStats;
import net.pyrocube.core.internal.pump.region.PumpStorage;

/**
 * A Minestom {@link ChunkLoader} that stores chunks in PUMP regions.
 *
 * <pre>{@code
 * PumpChunkLoader loader = new PumpChunkLoader(Path.of("world"), DimensionType.OVERWORLD.key());
 * // the loader must be given to the constructor: Minestom only calls loadInstance() there
 * InstanceContainer instance =
 *         MinecraftServer.getInstanceManager()
 *                 .createInstanceContainer(DimensionType.OVERWORLD, loader);
 * }</pre>
 *
 * <p>Everything of one dimension lives in {@code <world>/dimensions/<namespace>/<value>/}, the
 * layout Minestom's own {@code AnvilLoader} uses:
 *
 * <pre>
 * region/r.X.Z.pump   chunks, see PumpStorage
 * level.pdat          the level data of the instance (world age, clocks, weather, border, tags)
 * level.pdat_old      the previous version of it, the fallback if level.pdat is damaged
 * session.lock        OS lock held while the loader has written, one server per world
 * </pre>
 *
 * <p>{@link #loadInstance} restores the level data when the instance is created and {@link
 * #saveInstance} stores it, {@code instance.saveInstance()} calls it; both go through {@link
 * MinestomLevelMapper}. Every saved chunk is stamped with {@code LastUpdate}, the world age.
 *
 * <p>Custom blocks (handler key and NBT) are stored with the chunk's block entities. Entities
 * (mobs, NPCs) are stored and spawned again for the kinds registered in the {@link PumpEntities} of
 * {@link PumpLoaderOptions#entities()}; see {@code docs/pump/CUSTOM_CONTENT.md}.
 *
 * <p>Upkeep, see {@code docs/pump/OPERATIONS.md}: a chunk is saved when Minestom unloads it ({@link
 * PumpLoaderOptions#saveOnUnload}, before its entities are removed), a save leaves out chunks that
 * are exactly what is stored ({@link PumpLoaderOptions#skipUnchanged}), chunks of another data
 * version are upgraded while loading by a {@link ChunkMigrator}, and {@link #backupTo} copies the
 * dimension while the loader is in use.
 *
 * <p>Thread safety and asynchrony: the loader may be used from any thread. It supports parallel
 * loading and saving, so Minestom runs chunk loads and {@code instance.saveInstance()} off the tick
 * thread, and {@link #saveChunks(Collection)} snapshots, compresses and commits a whole batch in
 * parallel with one commit per region. {@link #saveInstanceAsync} is the future based twin of
 * {@link #saveInstance}. {@link #close()} waits for running saves before it closes the files,
 * committed data is already durable by then with the default strict durability.
 */
public final class PumpChunkLoader implements ChunkLoader, AutoCloseable {
    private final PumpStorage storage;
    private final PumpDataStore levelStore;
    private final PumpLoaderOptions options;
    private final ExecutorService snapshotExecutor = Executors.newVirtualThreadPerTaskExecutor();

    /** The level as loaded or last saved: what {@link #saveInstance} carries forward. */
    private final AtomicReference<LevelData> level = new AtomicReference<>();

    private static final long NO_STAMP = Long.MIN_VALUE;

    /**
     * Chunk index to the {@code LastUpdate} of the copy on disk, for the chunks this loader has
     * read or written: those are known to be sound, so a save may skip them when unchanged.
     */
    private final ConcurrentHashMap<Long, Long> known = new ConcurrentHashMap<>();

    /** Chunk index to the write started when it was unloaded, which a reload must wait for. */
    private final ConcurrentHashMap<Long, CompletableFuture<Void>> unloading =
            new ConcurrentHashMap<>();

    /** The instance whose unload events this loader listens to. */
    private final AtomicReference<Instance> attached = new AtomicReference<>();

    /** Creates a loader for one dimension of a world directory. */
    public PumpChunkLoader(Path world, Key dimension) {
        this(world, dimension, PumpLoaderOptions.defaults());
    }

    public PumpChunkLoader(Path world, Key dimension, PumpLoaderOptions options) {
        this(
                world.resolve("dimensions")
                        .resolve(dimension.namespace())
                        .resolve(dimension.value())
                        .resolve("region"),
                options);
    }

    private PumpChunkLoader(Path regionDirectory, PumpLoaderOptions options) {
        this.options = options;
        this.storage = PumpStorage.open(regionDirectory, options.storage());
        // ponytail: "region" is always the last element, the level data sits next to it
        this.levelStore =
                PumpDataStore.open(regionDirectory.toAbsolutePath().getParent(), options.storage());
    }

    /**
     * Creates a loader that reads and writes {@code r.X.Z.pump} files directly in a directory. The
     * level data ({@code level.pdat}) is kept in the parent of that directory.
     */
    public static PumpChunkLoader forRegionDirectory(Path regionDirectory) {
        return forRegionDirectory(regionDirectory, PumpLoaderOptions.defaults());
    }

    public static PumpChunkLoader forRegionDirectory(
            Path regionDirectory, PumpLoaderOptions options) {
        return new PumpChunkLoader(regionDirectory, options);
    }

    /** The underlying storage, for direct chunk access and statistics. */
    public PumpStorage storage() {
        return storage;
    }

    /** The store of {@code level.pdat} and any other named compound of this dimension. */
    public PumpDataStore levelStore() {
        return levelStore;
    }

    public PumpStats stats() {
        return storage.stats();
    }

    // ---------------------------------------------------------------------------------------
    // Loading
    // ---------------------------------------------------------------------------------------

    /**
     * Restores the saved level data into {@code instance}. Does nothing for a world that was never
     * saved. Minestom calls it once, from the constructor of the instance.
     */
    @Override
    public void loadInstance(Instance instance) {
        final LevelData saved;
        try {
            saved = levelStore.readLevel();
        } catch (PumpCorruptException e) {
            if (options.corruptChunkPolicy() == CorruptChunkPolicy.FAIL) {
                throw new UncheckedIOException(e);
            }
            MinecraftServer.getExceptionManager().handleException(e);
            return; // start from the instance defaults, the next save replaces the damaged file
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read the level data", e);
        }
        if (saved == null) return;
        level.set(saved);
        MinestomLevelMapper.apply(instance, saved);
    }

    @Override
    public Chunk loadChunk(Instance instance, int chunkX, int chunkZ) {
        attach(instance);
        awaitUnloadOf(index(chunkX, chunkZ));
        PumpChunk data;
        try {
            data = storage.read(chunkX, chunkZ);
        } catch (PumpCorruptException e) {
            return corrupt(e);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read chunk " + chunkX + ", " + chunkZ, e);
        }
        if (data == null) return null;

        if (data.status().id() < options.minimumStatus().id()) return null;
        final PumpChunk stored = data;
        if (data.dataVersion() != MinecraftServer.DATA_VERSION && options.migrator() != null) {
            try {
                data = options.migrator().migrate(data);
            } catch (IOException e) {
                // never regenerate: the stored chunk stays as it is and the load fails
                throw new UncheckedIOException(
                        "Failed to migrate chunk " + chunkX + ", " + chunkZ, e);
            }
            if (data.dataVersion() != MinecraftServer.DATA_VERSION
                    || data.x() != chunkX
                    || data.z() != chunkZ) {
                throw new IllegalStateException(
                        "The chunk migrator returned data version "
                                + data.dataVersion()
                                + " at "
                                + data.x()
                                + ", "
                                + data.z()
                                + " for chunk "
                                + chunkX
                                + ", "
                                + chunkZ);
            }
        } else if (data.dataVersion() != MinecraftServer.DATA_VERSION
                && options.dataVersionPolicy() == DataVersionPolicy.REJECT) {
            throw new IllegalStateException(
                    "Chunk "
                            + chunkX
                            + ", "
                            + chunkZ
                            + " was written for data version "
                            + data.dataVersion()
                            + " but this server runs "
                            + MinecraftServer.DATA_VERSION
                            + "; convert the world or use DataVersionPolicy.ACCEPT");
        }

        final Chunk chunk;
        try {
            chunk = MinestomChunkMapper.toChunk(instance, data);
        } catch (PumpCorruptException e) {
            return corrupt(e);
        }
        try {
            options.entities().loaded(instance, chunk, data);
        } catch (PumpCorruptException e) {
            return corrupt(e);
        }
        known.put(index(chunkX, chunkZ), stampOf(stored));
        options.hooks().afterLoad(chunk, data);
        return chunk;
    }

    /**
     * Forgets what the loader keeps about the chunk. The chunk was saved before this, by the unload
     * listener, if {@link PumpLoaderOptions#saveOnUnload()}.
     */
    @Override
    public void unloadChunk(Chunk chunk) {
        known.remove(index(chunk.getChunkX(), chunk.getChunkZ()));
        options.entities().unloaded(chunk);
    }

    private static long index(int chunkX, int chunkZ) {
        return CoordConversion.chunkIndex(chunkX, chunkZ);
    }

    private static long stampOf(PumpChunk data) {
        return data.customData() == null
                ? NO_STAMP
                : data.customData().getLong(MinestomChunkMapper.LAST_UPDATE_KEY, NO_STAMP);
    }

    // ---------------------------------------------------------------------------------------
    // Saving on unload
    // ---------------------------------------------------------------------------------------

    /** Starts listening to the unload events of {@code instance}, once. */
    private void attach(Instance instance) {
        if (!options.saveOnUnload() || attached.getAndSet(instance) == instance) return;
        instance.eventNode()
                .addListener(InstanceChunkUnloadEvent.class, e -> saveUnloaded(e.getChunk()));
    }

    /**
     * Runs inside {@code Instance.unloadChunk}, before Minestom removes the chunk's entities: the
     * snapshot, entities included, is taken here and only compression and I/O are left for the
     * background write.
     */
    private void saveUnloaded(Chunk chunk) {
        if (options.storage().readOnly() || storage.isClosed()) return;
        final long index = index(chunk.getChunkX(), chunk.getChunkZ());
        final PumpChunk data;
        try {
            data = snapshotForSave(chunk);
        } catch (IOException | RuntimeException e) {
            MinecraftServer.getExceptionManager().handleException(e);
            return;
        }
        if (data == null) return; // unchanged
        final CompletableFuture<Void> done = new CompletableFuture<>();
        unloading.put(index, done);
        storage.writeAsync(data)
                .whenComplete((ignored, failure) -> {
                    unloading.remove(index, done);
                    if (failure != null) {
                        MinecraftServer.getExceptionManager().handleException(failure);
                    }
                    done.complete(null); // a failure is reported once, here
                });
    }

    /** A chunk that is loaded again right after it was unloaded must see what was written. */
    private void awaitUnloadOf(long index) {
        final CompletableFuture<Void> running = unloading.get(index);
        if (running != null) running.join();
    }

    private Chunk corrupt(PumpCorruptException e) {
        if (options.corruptChunkPolicy() == CorruptChunkPolicy.FAIL) {
            throw new UncheckedIOException(e);
        }
        MinecraftServer.getExceptionManager().handleException(e);
        return null;
    }

    @Override
    public boolean supportsParallelLoading() {
        return true;
    }

    // ---------------------------------------------------------------------------------------
    // Saving
    // ---------------------------------------------------------------------------------------

    /** Writes the level data of {@code instance}, replacing the previous version atomically. */
    @Override
    public void saveInstance(Instance instance) {
        try {
            final LevelData captured = MinestomLevelMapper.capture(instance, level.get());
            levelStore.writeLevel(captured);
            level.set(captured);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to save the level data", e);
        }
    }

    /** {@link #saveInstance} on its own virtual thread. */
    public CompletableFuture<Void> saveInstanceAsync(Instance instance) {
        return Async.run(() -> saveInstance(instance));
    }

    @Override
    public void saveChunk(Chunk chunk) {
        try {
            final PumpChunk data = snapshotForSave(chunk);
            if (data == null) return; // unchanged since it was read or last saved
            storage.write(data);
            known.put(index(chunk.getChunkX(), chunk.getChunkZ()), stampOf(data));
        } catch (IOException e) {
            throw new UncheckedIOException(
                    "Failed to save chunk " + chunk.getChunkX() + ", " + chunk.getChunkZ(), e);
        }
    }

    @Override
    public void saveChunks(Collection<Chunk> chunks) {
        if (chunks.isEmpty()) return;
        try {
            final List<Chunk> list = new ArrayList<>(chunks);
            final List<PumpChunk> snapshots =
                    Parallel.map(
                            list,
                            this::snapshotForSave,
                            snapshotExecutor,
                            options.storage().parallelism());
            final List<PumpChunk> changed = snapshots.stream().filter(Objects::nonNull).toList();
            storage.writeAll(changed);
            for (PumpChunk saved : changed) known.put(index(saved.x(), saved.z()), stampOf(saved));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to save " + chunks.size() + " chunks", e);
        }
    }

    private PumpChunk snapshot(Chunk chunk) {
        try {
            return options.hooks()
                    .beforeSave(
                            chunk,
                            options.entities().capture(chunk, MinestomChunkMapper.toPump(chunk)));
        } catch (PumpCorruptException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The snapshot to write, or {@code null} if the chunk is exactly what is on disk. That is
     * decided for chunks this loader has read or written (so the stored copy is known to be sound)
     * by comparing the new payload, with the stored {@code LastUpdate} in place of the new one,
     * with the stored frame.
     */
    private PumpChunk snapshotForSave(Chunk chunk) throws IOException {
        final PumpChunk data = snapshot(chunk);
        if (!options.skipUnchanged()) return data;
        final Long stamp = known.get(index(chunk.getChunkX(), chunk.getChunkZ()));
        if (stamp != null && storage.isUnchanged(withStamp(data, stamp))) return null;
        return data;
    }

    private static PumpChunk withStamp(PumpChunk data, long stamp) {
        CompoundBinaryTag custom =
                data.customData() == null ? CompoundBinaryTag.empty() : data.customData();
        custom =
                stamp == NO_STAMP
                        ? custom.remove(MinestomChunkMapper.LAST_UPDATE_KEY)
                        : custom.putLong(MinestomChunkMapper.LAST_UPDATE_KEY, stamp);
        return data.toBuilder().customData(custom.isEmpty() ? null : custom).build();
    }

    @Override
    public boolean supportsParallelSaving() {
        return true;
    }

    // ---------------------------------------------------------------------------------------
    // Backup
    // ---------------------------------------------------------------------------------------

    /**
     * Copies what is saved of this dimension, the region files and the level and data files, into
     * {@code directory} while the loader stays in use: {@code region/r.X.Z.pump}, {@code
     * level.pdat}, ... Save first ({@code saveInstance}, {@code saveChunksToStorage}) for a copy of
     * the present state. Restore by copying the files back into the dimension directory while the
     * server is stopped. See {@link PumpStorage#backupTo} for what is consistent.
     */
    public BackupReport backupTo(Path directory) throws IOException {
        return storage.backupTo(directory.resolve("region")).plus(levelStore.backupTo(directory));
    }

    public CompletableFuture<BackupReport> backupToAsync(Path directory) {
        return Async.supply(() -> backupTo(directory));
    }

    // ---------------------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------------------

    /**
     * Waits for running saves, then closes the region files and the level store. The loader must
     * not be used afterwards.
     */
    @Override
    public void close() throws PumpException {
        for (CompletableFuture<Void> running : List.copyOf(unloading.values())) running.join();
        snapshotExecutor.shutdown();
        IOException failure = null;
        try {
            storage.close();
        } catch (IOException e) {
            failure = e;
        }
        try {
            levelStore.close();
        } catch (IOException e) {
            if (failure == null) failure = e;
            else failure.addSuppressed(e);
        }
        if (failure instanceof PumpException pe) throw pe;
        if (failure != null) throw new PumpException("Failed to close PUMP storage", failure);
    }
}
