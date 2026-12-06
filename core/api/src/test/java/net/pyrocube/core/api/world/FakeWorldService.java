package net.pyrocube.core.api.world;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minestom.server.instance.InstanceContainer;

/** A world service that only records what it is asked, to test the code that uses the api. */
public final class FakeWorldService implements WorldService {
    /** {@code open <dir>} and {@code close <dir>}, in the order they happened. */
    public static final List<String> EVENTS = new CopyOnWriteArrayList<>();

    @Override
    public World open(WorldConfig config) {
        EVENTS.add("open " + config.directory().getFileName());
        return new World() {
            @Override
            public void close() {
                EVENTS.add("close " + config.directory().getFileName());
            }

            @Override
            public InstanceContainer instance() {
                throw new UnsupportedOperationException();
            }

            @Override
            public Path directory() {
                return config.directory();
            }

            @Override
            public Path dimensionDirectory() {
                return config.directory();
            }

            @Override
            public CompletableFuture<Void> save() {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public NbtStore<UUID> players() {
                throw new UnsupportedOperationException();
            }

            @Override
            public NbtStore<String> data() {
                throw new UnsupportedOperationException();
            }

            @Override
            public Backup backup(Path target) {
                throw new UnsupportedOperationException();
            }

            @Override
            public CompletableFuture<Backup> backupAsync(Path target) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Stats stats() {
                return new Stats(0, 0, 0, 0);
            }
        };
    }

    @Override
    public Worlds.Check verify(Path directory) {
        return new Worlds.Check(1, 2, 3, 4, 5, List.of("fake: " + directory.getFileName()));
    }

    @Override
    public Worlds.Compaction compact(Path directory, boolean dropDamaged) {
        return new Worlds.Compaction(0, 0, dropDamaged ? 1 : 0, 0, 0, List.of(), List.of());
    }

    @Override
    public Worlds.Conversion anvilToPump(
            Path anvilRegions, Path pumpRegions, WorldConfig.UnknownBlocks unknown) {
        return new Worlds.Conversion(1, 2, 0, 0, List.of(), true);
    }

    @Override
    public Worlds.Conversion pumpToAnvil(
            Path pumpRegions, Path anvilRegions, WorldConfig.UnknownBlocks unknown) {
        return new Worlds.Conversion(1, 2, 1, 0, List.of("failed"), false);
    }

    @Override
    public void writeStateTable(Path file) {
        EVENTS.add("table " + file.getFileName());
    }
}
