package net.pyrocube.core.internal.world;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.timer.Task;
import net.minestom.server.timer.TaskSchedule;
import net.pyrocube.core.api.log.Log;
import net.pyrocube.core.api.world.NbtStore;
import net.pyrocube.core.api.world.World;
import net.pyrocube.core.internal.pump.minestom.PumpChunkLoader;
import net.pyrocube.core.internal.pump.region.BackupReport;
import net.pyrocube.core.internal.pump.region.PumpStats;
import org.slf4j.Logger;

/** A {@link World} stored in the PUMP format. */
final class PumpWorld implements World {
    private static final Logger LOG = Log.of("world");

    private final Path directory;
    private final Path dimensionDirectory;
    private final String dimension;
    private final boolean readOnly;
    private final PumpChunkLoader loader;
    private final InstanceContainer instance;
    private final Stores.Players players;
    private final Stores.Named data;
    private final Stores.Release releaseStores;
    private final Task autosave;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean autosaving = new AtomicBoolean();

    PumpWorld(
            Path directory,
            boolean readOnly,
            PumpChunkLoader loader,
            InstanceContainer instance,
            Stores.Players players,
            Stores.Named data,
            Stores.Release releaseStores,
            String dimension,
            Duration autosaveEvery) {
        this.directory = directory;
        this.dimension = dimension;
        this.dimensionDirectory = loader.storage().directory().getParent();
        this.readOnly = readOnly;
        this.loader = loader;
        this.instance = instance;
        this.players = players;
        this.data = data;
        this.releaseStores = releaseStores;
        this.autosave =
                autosaveEvery == null || readOnly
                        ? null
                        : MinecraftServer.getSchedulerManager()
                                .buildTask(this::autosave)
                                .delay(TaskSchedule.duration(autosaveEvery))
                                .repeat(TaskSchedule.duration(autosaveEvery))
                                .schedule();
    }

    @Override
    public InstanceContainer instance() {
        return instance;
    }

    @Override
    public Path directory() {
        return directory;
    }

    @Override
    public Path dimensionDirectory() {
        return dimensionDirectory;
    }

    @Override
    public CompletableFuture<Void> save() {
        if (readOnly) return CompletableFuture.completedFuture(null);
        return instance.saveInstance().thenCompose(ignored -> instance.saveChunksToStorage());
    }

    /** One autosave at a time: a save slower than the interval is not stacked on itself. */
    void autosave() {
        if (closed.get() || !autosaving.compareAndSet(false, true)) return;
        final long began = System.nanoTime();
        LOG.debug("Autosaving world {} ({})", directory, dimension);
        save().whenComplete((ignored, failure) -> {
            autosaving.set(false);
            if (failure != null) {
                LOG.error("Autosave of world {} ({}) failed", directory, dimension, failure);
            } else {
                LOG.debug(
                        "Autosaved world {} ({}) in {} ms",
                        directory,
                        dimension,
                        (System.nanoTime() - began) / 1_000_000);
            }
        });
    }

    @Override
    public NbtStore<UUID> players() {
        return players;
    }

    @Override
    public NbtStore<String> data() {
        return data;
    }

    @Override
    public Backup backup(Path target) throws IOException {
        BackupReport total =
                loader.backupTo(
                        target.resolve(
                                directory
                                        .toAbsolutePath()
                                        .relativize(dimensionDirectory.toAbsolutePath())));
        // the stores create their directories on the first write: a world without any has none
        if (Files.isDirectory(directory.resolve("playerdata"))) {
            total = total.plus(players.backupTo(target.resolve("playerdata")));
        }
        if (Files.isDirectory(directory.resolve("data"))) {
            total = total.plus(data.backupTo(target.resolve("data")));
        }
        return new Backup(total.files(), total.bytes());
    }

    @Override
    public CompletableFuture<Backup> backupAsync(Path target) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        return backup(target);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                },
                Thread::startVirtualThread);
    }

    @Override
    public Stats stats() {
        final PumpStats s = loader.stats();
        return new Stats(s.chunksRead(), s.chunksWritten(), s.storedBytes(), s.commits());
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        final long began = System.nanoTime();
        LOG.info(
                "{} world {} ({})",
                readOnly ? "Closing" : "Saving and closing",
                directory,
                dimension);
        if (autosave != null) autosave.cancel();
        Throwable failure = null;
        try {
            save().join();
        } catch (RuntimeException e) {
            failure = e;
        }
        try {
            releaseStores.run(); // the stores close with the last world that uses them
        } catch (IOException e) {
            failure = addTo(failure, e);
        }
        try {
            loader.close();
        } catch (IOException e) {
            failure = addTo(failure, e);
        }
        if (failure != null) {
            throw new UncheckedIOException(
                    "Failed to save and close the world " + directory,
                    failure instanceof IOException io ? io : new IOException(failure));
        }
        final Stats totals = stats();
        LOG.info(
                "Closed world {} ({}) in {} ms: {} chunks loaded, {} saved",
                directory,
                dimension,
                (System.nanoTime() - began) / 1_000_000,
                totals.chunksRead(),
                totals.chunksWritten());
    }

    private static Throwable addTo(Throwable first, Throwable next) {
        if (first == null) return next;
        first.addSuppressed(next);
        return first;
    }
}
