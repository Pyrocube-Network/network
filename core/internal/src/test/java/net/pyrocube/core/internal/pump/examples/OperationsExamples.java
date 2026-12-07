package net.pyrocube.core.internal.pump.examples;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.minestom.server.MinecraftServer;
import net.pyrocube.core.internal.pump.anvil.AnvilTranscoder;
import net.pyrocube.core.internal.pump.anvil.BiomeIds;
import net.pyrocube.core.internal.pump.anvil.ConversionReport;
import net.pyrocube.core.internal.pump.anvil.LevelConverter;
import net.pyrocube.core.internal.pump.anvil.PumpConvertTool;
import net.pyrocube.core.internal.pump.anvil.Transcoded;
import net.pyrocube.core.internal.pump.anvil.UnknownBlockPolicy;
import net.pyrocube.core.internal.pump.anvil.WorldConverter;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.minestom.PumpChunkLoader;
import net.pyrocube.core.internal.pump.minestom.PumpLoaderOptions;
import net.pyrocube.core.internal.pump.minestom.StateTable;
import net.pyrocube.core.internal.pump.region.BackupReport;
import net.pyrocube.core.internal.pump.region.PumpOptions;
import net.pyrocube.core.internal.pump.region.PumpStorage;
import net.pyrocube.core.internal.pump.region.PumpVerifier;
import net.pyrocube.core.internal.pump.region.PumpVerifyTool;

/**
 * Looking after a world: checking, compacting, backing up, moving to a newer Minestom and
 * converting from and to Anvil. These take a world that was saved before, see {@link
 * LoaderExamples#lifecycle}.
 */
final class OperationsExamples {
    private OperationsExamples() {}

    /** Check every chunk, shrink the files, and do the same from a shell. */
    static PumpVerifier.CompactReport verifyAndCompact(Path world) throws Exception {
        // example:begin verify-and-compact
        Path dimension = world.resolve("dimensions/minecraft/overworld");

        // reads and checksums every chunk, the level and the data files; writes nothing
        PumpVerifier.Report report = PumpVerifier.verify(dimension, 4); // 4 threads
        if (!report.clean()) {
            report.problems().forEach(System.out::println); // the file, the chunk, what is wrong
        }

        // with the server stopped: rewrite regions without their holes. A region with a damaged
        // chunk is left alone; pass true to drop the damaged chunks (they are generated again)
        PumpVerifier.CompactReport compacted = PumpVerifier.compact(dimension, false, 4);

        // the same from a shell or a CI job: exit code 0 clean, 1 problems, 2 wrong arguments
        PrintStream out = System.out;
        int exit = PumpVerifyTool.run(new String[] {"verify", dimension.toString(), "--threads=4"}, out);
        // example:end verify-and-compact
        return compacted;
    }

    /** Copy a world while the server runs, then check the copy. */
    static BackupReport backup(Path world, Path backups) throws Exception {
        // example:begin backup
        BackupReport report;
        try (PumpChunkLoader loader =
                new PumpChunkLoader(world, LoaderExamples.DIMENSION)) { // the running server's loader
            // save first if the copy should hold the present state
            report = loader.backupTo(backups.resolve("monday")); // regions and level files
            // report.files(), report.bytes()

            // or without blocking the thread
            CompletableFuture<BackupReport> later = loader.backupToAsync(backups.resolve("tuesday"));
            later.join();
        }

        // a backup is a dimension directory: verify it, or restore it by copying it back
        PumpVerifier.Report check = PumpVerifier.verify(backups.resolve("monday"), 4);
        // check.clean() is true
        // example:end backup
        return report;
    }

    /** Use a world written by another Minecraft version. Returns the version the table describes. */
    static int migration(Path world, Path tableFile) throws Exception {
        // example:begin migration
        BiomeIds biomes = BiomeIds.of(MinecraftServer.process().biome());

        // 1. on the OLD server version, before upgrading: write down what its ids mean
        //    (or ./gradlew :core:internal:dumpStateTable -Pout=states-4000.txt)
        StateTable.ofRunningServer(biomes).write(tableFile);

        // 2. on the NEW version: read the table and install a migrator
        StateTable old = StateTable.read(tableFile);
        PumpLoaderOptions options =
                PumpLoaderOptions.defaults()
                        // FAIL: a block that no longer exists fails the chunk, AIR: it becomes air
                        .withMigrator(old.migrator(biomes, UnknownBlockPolicy.FAIL));

        // 3. chunks of the old data version are remapped as they load and stored in the new
        //    version when they are saved; a chunk of any other version is refused
        try (PumpChunkLoader loader = new PumpChunkLoader(world, LoaderExamples.DIMENSION, options)) {
            LoaderExamples.instanceOf(loader).loadChunk(0, 0).join();
        }
        return old.dataVersion();
        // example:end migration
    }

    /** Anvil to PUMP and back: whole worlds, one chunk, and the command line. */
    static ConversionReport conversion(
            Path pumpRegions, Path anvilRegions, Path convertedRegions, Path viaTool)
            throws Exception {
        // example:begin conversion
        BiomeIds biomes = BiomeIds.of(MinecraftServer.process().biome()); // the ids of this Minestom
        AnvilTranscoder transcoder = new AnvilTranscoder(biomes, UnknownBlockPolicy.FAIL);
        WorldConverter converter = new WorldConverter(transcoder, PumpOptions.defaults());

        // whole region directories, in parallel; a chunk that cannot be converted is listed, not fatal
        ConversionReport toAnvil = converter.pumpToAnvil(pumpRegions, anvilRegions);
        ConversionReport toPump = converter.anvilToPump(anvilRegions, convertedRegions);
        // toPump.converted(), toPump.failed(), toPump.failures(), toPump.warnings()

        // level.dat <-> level.pdat, which live in the parent of the region directories
        LevelConverter.pumpToAnvil(pumpRegions.getParent(), anvilRegions.getParent(), PumpOptions.defaults());

        // one chunk at a time
        try (PumpStorage storage =
                PumpStorage.open(pumpRegions, PumpOptions.defaults().withReadOnly(true))) {
            PumpChunk chunk = storage.read(0, 0);
            Transcoded<CompoundBinaryTag> vanilla = transcoder.toAnvil(chunk); // chunk NBT
            Transcoded<PumpChunk> again = transcoder.toPump(vanilla.value()); // again.warnings(): problems
        }

        // the same as the command line tool: ./gradlew :core:internal:convertWorld -Pmode=anvil-to-pump ...
        PumpConvertTool.run(
                new String[] {
                    "anvil-to-pump", anvilRegions.toString(), viaTool.toString(), "--unknown-blocks=air"
                },
                System.out,
                biomes);
        // example:end conversion
        return toPump;
    }
}
