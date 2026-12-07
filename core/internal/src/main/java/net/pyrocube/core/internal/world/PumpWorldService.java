package net.pyrocube.core.internal.world;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.InstanceContainer;
import net.pyrocube.core.api.log.Log;
import net.pyrocube.core.api.world.World;
import net.pyrocube.core.api.world.WorldConfig;
import net.pyrocube.core.api.world.WorldService;
import net.pyrocube.core.api.world.Worlds;
import net.pyrocube.core.internal.pump.anvil.AnvilTranscoder;
import net.pyrocube.core.internal.pump.anvil.BiomeIds;
import net.pyrocube.core.internal.pump.anvil.ConversionReport;
import net.pyrocube.core.internal.pump.anvil.LevelConverter;
import net.pyrocube.core.internal.pump.anvil.UnknownBlockPolicy;
import net.pyrocube.core.internal.pump.anvil.WorldConverter;
import net.pyrocube.core.internal.pump.level.PlayerDataStore;
import net.pyrocube.core.internal.pump.level.PumpDataStore;
import net.pyrocube.core.internal.pump.minestom.CorruptChunkPolicy;
import net.pyrocube.core.internal.pump.minestom.DataVersionPolicy;
import net.pyrocube.core.internal.pump.minestom.PumpChunkLoader;
import net.pyrocube.core.internal.pump.minestom.PumpEntities;
import net.pyrocube.core.internal.pump.minestom.PumpLoaderOptions;
import net.pyrocube.core.internal.pump.minestom.StateTable;
import net.pyrocube.core.internal.pump.region.PumpOptions;
import net.pyrocube.core.internal.pump.region.PumpVerifier;
import org.slf4j.Logger;

/** {@link WorldService} over the PUMP world format ({@code net.pyrocube.core.internal.pump}). */
public final class PumpWorldService implements WorldService {
    private static final Logger LOG = Log.of("world");
    private static final int THREADS = Runtime.getRuntime().availableProcessors();

    /** The player and data stores of one world directory, shared by the dimensions opened on it. */
    private record StoreKey(Path directory, boolean readOnly) {}

    private static final class SharedStores {
        final Stores.Players players;
        final Stores.Named data;
        int references;

        SharedStores(Stores.Players players, Stores.Named data) {
            this.players = players;
            this.data = data;
        }
    }

    private final Map<StoreKey, SharedStores> shared = new HashMap<>();

    /**
     * The stores of {@code directory}, opened by the first world that asks and closed when the last
     * one lets go: a player moves between dimensions, so every dimension sees the same files, and
     * two stores on one directory would lock each other out.
     */
    private synchronized SharedStores acquire(Path directory, PumpOptions storage) {
        final StoreKey key =
                new StoreKey(directory.toAbsolutePath().normalize(), storage.readOnly());
        SharedStores stores = shared.get(key);
        if (stores == null) {
            stores =
                    new SharedStores(
                            new Stores.Players(PlayerDataStore.open(directory, storage)),
                            new Stores.Named(
                                    PumpDataStore.open(directory.resolve("data"), storage)));
            shared.put(key, stores);
        }
        stores.references++;
        return stores;
    }

    private synchronized void release(Path directory, boolean readOnly) throws IOException {
        final StoreKey key = new StoreKey(directory.toAbsolutePath().normalize(), readOnly);
        final SharedStores stores = shared.get(key);
        if (stores == null || --stores.references > 0) return;
        shared.remove(key);
        try {
            stores.players.close();
        } finally {
            stores.data.close();
        }
    }

    @Override
    public World open(WorldConfig config) {
        final long began = System.nanoTime();
        try {
            final World world = create(config);
            LOG.info(
                    "Opened world {} ({}) in {} ms: {}",
                    config.directory(),
                    config.dimension().key().asString(),
                    (System.nanoTime() - began) / 1_000_000,
                    describe(config));
            return world;
        } catch (RuntimeException e) {
            // the caller gets the exception, this says which world it was
            LOG.error(
                    "Could not open world {} ({}): {}",
                    config.directory(),
                    config.dimension().key().asString(),
                    e.toString());
            throw e;
        }
    }

    /** The settings that matter when reading a log: what is saved when, and what is upgraded. */
    private static String describe(WorldConfig config) {
        final List<String> parts = new ArrayList<>();
        if (config.readOnly()) parts.add("read only");
        else
            parts.add(
                    config.autosave() == null
                            ? "no autosave"
                            : "autosave every " + every(config.autosave()));
        if (!config.entities().isEmpty()) parts.add(config.entities().size() + " entity type(s)");
        if (config.migrationTable() != null) {
            parts.add("upgrading from " + config.migrationTable().getFileName());
        }
        return String.join(", ", parts);
    }

    private static String every(Duration interval) {
        return interval.toSeconds() % 60 == 0
                ? interval.toMinutes() + " min"
                : interval.toSeconds() + " s";
    }

    private World create(WorldConfig config) {
        PumpOptions storage = PumpOptions.defaults().withReadOnly(config.readOnly());
        if (config.compressionLevel() != null) {
            storage = storage.withCompressionLevel(config.compressionLevel());
        }
        if (config.parallelism() != null) storage = storage.withParallelism(config.parallelism());

        final PumpEntities entities = new PumpEntities();
        for (var codec : config.entities()) entities.register(new CodecAdapter(codec));

        PumpLoaderOptions options =
                PumpLoaderOptions.defaults()
                        .withStorage(storage)
                        .withDataVersionPolicy(
                                DataVersionPolicy.valueOf(config.onOtherVersion().name()))
                        .withCorruptChunkPolicy(
                                CorruptChunkPolicy.valueOf(config.onDamagedChunk().name()))
                        .withEntities(entities)
                        .withSaveOnUnload(config.saveOnUnload())
                        .withSkipUnchanged(config.skipUnchanged());
        if (config.migrationTable() != null) {
            try {
                options =
                        options.withMigrator(
                                StateTable.read(config.migrationTable())
                                        .migrator(biomes(), unknown(config.unknownBlocks())));
            } catch (IOException e) {
                throw new UncheckedIOException(
                        "Cannot read the state table " + config.migrationTable(), e);
            }
        }

        final PumpChunkLoader loader =
                new PumpChunkLoader(config.directory(), config.dimension().key(), options);
        try {
            // the loader goes to the constructor: only there does Minestom restore the level data
            final InstanceContainer instance =
                    MinecraftServer.getInstanceManager()
                            .createInstanceContainer(config.dimension(), loader);
            final SharedStores stores = acquire(config.directory(), storage);
            return new PumpWorld(
                    config.directory(),
                    config.readOnly(),
                    loader,
                    instance,
                    stores.players,
                    stores.data,
                    () -> release(config.directory(), config.readOnly()),
                    config.dimension().key().asString(),
                    config.autosave());
        } catch (RuntimeException e) {
            try {
                loader.close();
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    @Override
    public Worlds.Check verify(Path directory) throws IOException {
        int regions = 0, chunks = 0, dataFiles = 0;
        long bytes = 0, reclaimable = 0;
        final List<String> problems = new ArrayList<>();
        for (Path target : targets(directory)) {
            final PumpVerifier.Report r = PumpVerifier.verify(target, THREADS);
            regions += r.regions();
            chunks += r.chunks();
            dataFiles += r.dataFiles();
            bytes += r.fileBytes();
            reclaimable += r.reclaimableBytes();
            problems.addAll(lines(directory, target, r.problems()));
        }
        return new Worlds.Check(regions, chunks, dataFiles, bytes, reclaimable, problems);
    }

    @Override
    public Worlds.Compaction compact(Path directory, boolean dropDamaged) throws IOException {
        int rewritten = 0, untouched = 0, dropped = 0;
        long before = 0, after = 0;
        final List<String> problems = new ArrayList<>();
        final List<String> discarded = new ArrayList<>();
        for (Path target : targets(directory)) {
            final PumpVerifier.CompactReport r = PumpVerifier.compact(target, dropDamaged, THREADS);
            rewritten += r.regionsRewritten();
            untouched += r.regionsUntouched();
            dropped += r.chunksDropped();
            before += r.bytesBefore();
            after += r.bytesAfter();
            problems.addAll(lines(directory, target, r.problems()));
            discarded.addAll(lines(directory, target, r.dropped()));
        }
        return new Worlds.Compaction(
                rewritten, untouched, dropped, before, after, problems, discarded);
    }

    /**
     * What to check: a world directory stands for each of its dimensions ({@code
     * dimensions/<namespace>/<value>}), anything else (a dimension or a region directory) for
     * itself.
     */
    private static List<Path> targets(Path directory) throws IOException {
        final Path dimensions = directory.resolve("dimensions");
        if (!Files.isDirectory(dimensions)) return List.of(directory);
        final List<Path> out = new ArrayList<>();
        try (Stream<Path> namespaces = Files.list(dimensions)) {
            for (Path namespace : (Iterable<Path>) namespaces.sorted()::iterator) {
                if (!Files.isDirectory(namespace)) continue;
                try (Stream<Path> values = Files.list(namespace)) {
                    values.filter(Files::isDirectory).sorted().forEach(out::add);
                }
            }
        }
        return out;
    }

    @Override
    public Worlds.Conversion anvilToPump(
            Path anvilRegions, Path pumpRegions, WorldConfig.UnknownBlocks unknown)
            throws IOException {
        final PumpOptions options = PumpOptions.defaults();
        final ConversionReport report =
                converter(unknown, options).anvilToPump(anvilRegions, pumpRegions);
        final boolean level =
                LevelConverter.anvilToPump(world(anvilRegions), world(pumpRegions), options);
        return conversion(report, level);
    }

    @Override
    public Worlds.Conversion pumpToAnvil(
            Path pumpRegions, Path anvilRegions, WorldConfig.UnknownBlocks unknown)
            throws IOException {
        final PumpOptions options = PumpOptions.defaults();
        final ConversionReport report =
                converter(unknown, options).pumpToAnvil(pumpRegions, anvilRegions);
        final boolean level =
                LevelConverter.pumpToAnvil(world(pumpRegions), world(anvilRegions), options);
        return conversion(report, level);
    }

    @Override
    public void writeStateTable(Path file) throws IOException {
        StateTable.ofRunningServer(biomes()).write(file);
    }

    private static WorldConverter converter(
            WorldConfig.UnknownBlocks unknown, PumpOptions options) {
        return new WorldConverter(new AnvilTranscoder(biomes(), unknown(unknown)), options);
    }

    private static Worlds.Conversion conversion(ConversionReport r, boolean level) {
        return new Worlds.Conversion(
                r.regions(), r.converted(), r.failed(), r.warnings(), r.failures(), level);
    }

    /** The directory that holds the level file: the parent of the region directory. */
    private static Path world(Path regions) {
        return regions.toAbsolutePath().getParent();
    }

    private static BiomeIds biomes() {
        return BiomeIds.of(MinecraftServer.process().biome());
    }

    private static UnknownBlockPolicy unknown(WorldConfig.UnknownBlocks unknown) {
        return UnknownBlockPolicy.valueOf(unknown.name());
    }

    /** One line per problem; those of a dimension of a world say which dimension. */
    private static List<String> lines(Path root, Path target, List<PumpVerifier.Problem> problems) {
        final String where = root.equals(target) ? "" : root.relativize(target) + ": ";
        return problems.stream().map(p -> where + p).toList();
    }
}
