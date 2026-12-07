package net.pyrocube.core.internal.pump.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.pyrocube.core.internal.pump.PumpCorruptException;
import net.pyrocube.core.internal.pump.PumpFormat;
import net.pyrocube.core.internal.pump.TestChunks;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.level.PumpDataStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Verification, compaction, hot backup and the unchanged check of the storage. */
class PumpMaintenanceTest {
    @TempDir Path world;

    private Path regions() {
        return world.resolve("region");
    }

    /** Chunks spread over the regions (0, 0), (-1, 0) and (0, -1). */
    private static List<PumpChunk> chunks(long seed, int sections) {
        final List<PumpChunk> out = new ArrayList<>();
        for (int i = 0; i < 24; i++) out.add(TestChunks.terrain(i, i % 7, seed, sections));
        for (int i = 1; i <= 12; i++) out.add(TestChunks.terrain(-i, 3, seed, sections));
        for (int i = 0; i < 10; i++) out.add(TestChunks.terrain(i, -1 - i % 4, seed, sections));
        return out;
    }

    private void fill(long seed, int sections) throws IOException {
        try (PumpStorage storage = PumpStorage.open(regions())) {
            storage.writeAll(chunks(seed, sections));
        }
    }

    /** Flips one byte inside the compressed data of a stored chunk. */
    private static void damage(Path regionFile, int chunkX, int chunkZ) throws IOException {
        try (FileChannel channel =
                FileChannel.open(regionFile, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            final ByteBuffer entry = ByteBuffer.allocate(8);
            channel.read(
                    entry,
                    PumpFormat.LOCATION_TABLE_OFFSET
                            + (long) PumpFormat.chunkIndex(chunkX, chunkZ) * PumpFormat.CHUNK_ENTRY_BYTES);
            entry.flip();
            final long sector = entry.getInt() & 0xFFFFFFFFL;
            final int length = entry.getInt();
            final long position = sector * PumpFormat.SECTOR_SIZE + length - 3;
            final ByteBuffer one = ByteBuffer.allocate(1);
            channel.read(one, position);
            channel.write(ByteBuffer.wrap(new byte[] {(byte) (one.get(0) ^ 0x55)}), position);
        }
    }

    // ---------------------------------------------------------------------------------------
    // Verify
    // ---------------------------------------------------------------------------------------

    @Test
    void aSoundWorldVerifiesCleanFromTheRegionDirectoryAndFromTheDimensionDirectory() throws Exception {
        fill(1, 8);
        try (PumpDataStore data = PumpDataStore.open(world)) {
            data.write("level", CompoundBinaryTag.builder().putInt("a", 1).build());
            data.write("level", CompoundBinaryTag.builder().putInt("a", 2).build()); // makes a backup
        }
        for (Path directory : List.of(regions(), world)) {
            final PumpVerifier.Report report = PumpVerifier.verify(directory, 4);
            assertTrue(report.clean(), report.problems().toString());
            assertEquals(3, report.regions());
            assertEquals(46, report.chunks());
            assertEquals(2, report.dataFiles());
        }
    }

    @Test
    void aFlippedByteIsReportedWithTheChunkItBelongsTo() throws Exception {
        fill(1, 8);
        damage(regions().resolve(PumpFormat.regionFileName(0, 0)), 5, 5);

        final PumpVerifier.Report report = PumpVerifier.verify(regions(), 2);
        assertEquals(45, report.chunks(), "every other chunk still verifies");
        assertEquals(1, report.problems().size());
        assertTrue(report.problems().get(0).file().equals("r.0.0.pump"));
        assertTrue(report.problems().get(0).message().startsWith("chunk 5, 5:"), report.problems().toString());
    }

    @Test
    void aDamagedDataFileAndItsBackupAreBothReported() throws Exception {
        try (PumpDataStore data = PumpDataStore.open(world)) {
            data.write("level", CompoundBinaryTag.builder().putInt("a", 1).build());
            data.write("level", CompoundBinaryTag.builder().putInt("a", 2).build());
        }
        for (String file : List.of("level.pdat", "level.pdat_old")) {
            final byte[] bytes = Files.readAllBytes(world.resolve(file));
            bytes[bytes.length - 2] ^= 0x55;
            Files.write(world.resolve(file), bytes);
        }
        Files.createDirectories(regions());
        final PumpVerifier.Report report = PumpVerifier.verify(regions(), 1);
        assertEquals(2, report.problems().size(), report.problems().toString());
    }

    @Test
    void aMissingDirectoryVerifiesAsEmpty() throws Exception {
        final PumpVerifier.Report report = PumpVerifier.verify(world.resolve("nothing"), 1);
        assertEquals(0, report.regions());
        assertTrue(report.clean());
    }

    // ---------------------------------------------------------------------------------------
    // Compact
    // ---------------------------------------------------------------------------------------

    /** Writes, rewrites smaller and deletes, so that sectors are left free between chunks. */
    private List<PumpChunk> fragment() throws IOException {
        final List<PumpChunk> survivors = new ArrayList<>();
        try (PumpStorage storage = PumpStorage.open(regions())) {
            storage.writeAll(chunks(1, 20));
            final List<PumpChunk> small = new ArrayList<>();
            final List<ChunkPos> gone = new ArrayList<>();
            int i = 0;
            for (PumpChunk chunk : chunks(1, 20)) {
                if (i % 3 == 0) {
                    final PumpChunk shrunk = TestChunks.terrain(chunk.x(), chunk.z(), 2, 3);
                    small.add(shrunk);
                    survivors.add(shrunk);
                } else if (i % 3 == 1) {
                    gone.add(new ChunkPos(chunk.x(), chunk.z()));
                } else {
                    survivors.add(chunk);
                }
                i++;
            }
            storage.writeAll(small);
            storage.deleteAll(gone);
        }
        return survivors;
    }

    @Test
    void compactionGivesBackTheFreeSectorsAndKeepsEveryChunk() throws Exception {
        final List<PumpChunk> expected = fragment();
        final PumpVerifier.Report before = PumpVerifier.verify(regions(), 2);
        assertTrue(before.clean());
        assertTrue(before.reclaimableBytes() > 0, "the test needs free sectors between chunks");

        final PumpVerifier.CompactReport report = PumpVerifier.compact(regions(), false, 2);
        assertTrue(report.clean(), report.problems().toString());
        assertEquals(3, report.regionsRewritten());
        assertEquals(before.fileBytes(), report.bytesBefore());
        assertEquals(before.fileBytes() - before.reclaimableBytes(), report.bytesAfter());

        final PumpVerifier.Report after = PumpVerifier.verify(regions(), 2);
        assertTrue(after.clean());
        assertEquals(0, after.reclaimableBytes());
        assertEquals(expected.size(), after.chunks());
        try (PumpStorage storage = PumpStorage.open(regions())) {
            for (PumpChunk chunk : expected) assertEquals(chunk, storage.read(chunk.x(), chunk.z()));
        }
        assertEquals(0, PumpVerifier.compact(regions(), false, 2).regionsRewritten(), "nothing left to do");
    }

    @Test
    void aDamagedChunkBlocksCompactionOfItsRegionUnlessItIsToBeDropped() throws Exception {
        final List<PumpChunk> expected = fragment();
        final PumpChunk victim = expected.get(expected.size() - 1);
        final Path file = regions().resolve(PumpFormat.regionFileName(victim.x() >> 5, victim.z() >> 5));
        damage(file, victim.x(), victim.z());
        final byte[] untouched = Files.readAllBytes(file);

        final PumpVerifier.CompactReport refused = PumpVerifier.compact(regions(), false, 2);
        assertFalse(refused.clean());
        assertEquals(0, refused.chunksDropped());
        assertTrue(refused.problems().stream().anyMatch(p -> p.message().contains("not compacted")));
        assertTrue(java.util.Arrays.equals(untouched, Files.readAllBytes(file)), "the file is not touched");

        final PumpVerifier.CompactReport report = PumpVerifier.compact(regions(), true, 2);
        assertTrue(report.clean(), report.problems().toString());
        assertEquals(1, report.chunksDropped());
        assertEquals(1, report.dropped().size());
        assertTrue(PumpVerifier.verify(regions(), 2).clean());
        try (PumpStorage storage = PumpStorage.open(regions())) {
            assertNull(storage.read(victim.x(), victim.z()), "the damaged chunk is gone, to be regenerated");
            for (PumpChunk chunk : expected) {
                if (chunk != victim) assertEquals(chunk, storage.read(chunk.x(), chunk.z()));
            }
        }
    }

    @Test
    void aRegionAnotherWriterHasOpenIsLeftAlone() throws Exception {
        fragment();
        try (PumpStorage running = PumpStorage.open(regions())) {
            running.write(TestChunks.terrain(0, 0, 9, 4)); // holds the lock of region (0, 0)
            final PumpVerifier.CompactReport report = PumpVerifier.compact(regions(), false, 1);
            assertEquals(2, report.regionsRewritten(), "the other regions are free");
            assertEquals(1, report.problems().size());
            assertTrue(report.problems().get(0).message().contains("locked"), report.problems().toString());
            assertEquals(TestChunks.terrain(0, 0, 9, 4), running.read(0, 0));
        }
    }

    @Test
    void aLeftoverPartialFileIsIgnoredAndRemoved() throws Exception {
        fragment();
        final Path leftover = regions().resolve("r.0.0.pump.compact");
        Files.writeString(leftover, "interrupted");
        assertTrue(PumpVerifier.verify(regions(), 1).clean(), "it is not a region file");
        assertTrue(PumpVerifier.compact(regions(), false, 1).clean());
        assertFalse(Files.exists(leftover));
    }

    // ---------------------------------------------------------------------------------------
    // Command line
    // ---------------------------------------------------------------------------------------

    private static int run(ByteArrayOutputStream captured, String... args) throws Exception {
        return PumpVerifyTool.run(args, new PrintStream(captured, true));
    }

    @Test
    void theToolReportsThroughItsExitCode() throws Exception {
        fill(1, 8);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(0, run(out, "verify", regions().toString(), "--threads=2"));
        assertTrue(out.toString().contains("no problems"), out.toString());

        damage(regions().resolve("r.0.0.pump"), 2, 2);
        out.reset();
        assertEquals(1, run(out, "verify", regions().toString()));
        assertTrue(out.toString().contains("problem: r.0.0.pump: chunk 2, 2"), out.toString());

        out.reset();
        assertEquals(1, run(out, "compact", regions().toString()), "damaged and not told to drop it");
        out.reset();
        assertEquals(0, run(out, "compact", regions().toString(), "--drop-damaged"));
        assertTrue(out.toString().contains("dropped: r.0.0.pump: slot"), out.toString());
        assertEquals(0, run(new ByteArrayOutputStream(), "verify", regions().toString()));
    }

    @Test
    void theToolRejectsBadUsage() throws Exception {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(2, run(out));
        assertEquals(2, run(out, "verify"));
        assertEquals(2, run(out, "explode", regions().toString()));
        assertEquals(2, run(out, "verify", regions().toString(), "--drop-damaged"));
        assertEquals(2, run(out, "verify", regions().toString(), "--threads=0"));
    }

    // ---------------------------------------------------------------------------------------
    // Backup
    // ---------------------------------------------------------------------------------------

    @Test
    void aBackupTakenWhileWritersRunVerifiesClean() throws Exception {
        fill(1, 8);
        final AtomicBoolean stop = new AtomicBoolean();
        final AtomicInteger rounds = new AtomicInteger();
        try (PumpStorage storage = PumpStorage.open(regions())) {
            final List<CompletableFuture<Void>> writers = new ArrayList<>();
            for (int w = 0; w < 3; w++) {
                final int writer = w;
                writers.add(
                        CompletableFuture.runAsync(
                                () -> {
                                    try {
                                        long seed = writer * 1000L;
                                        while (!stop.get()) {
                                            final List<PumpChunk> batch = chunks(seed++, 4 + (int) (seed % 12));
                                            storage.writeAll(batch.subList(writer * 10, writer * 10 + 12));
                                            rounds.incrementAndGet();
                                        }
                                    } catch (IOException e) {
                                        throw new java.io.UncheckedIOException(e);
                                    }
                                }));
            }
            for (int i = 0; i < 6; i++) {
                final Path target = world.resolve("backup-" + i);
                final BackupReport report = storage.backupTo(target);
                assertEquals(3, report.files());
                final PumpVerifier.Report verified = PumpVerifier.verify(target, 2);
                assertTrue(verified.clean(), "backup " + i + ": " + verified.problems());
                assertEquals(46, verified.chunks(), "every chunk is in the backup, old or new version");
            }
            stop.set(true);
            CompletableFuture.allOf(writers.toArray(new CompletableFuture[0])).join();
        }
        assertTrue(rounds.get() > 0, "the writers must have been running");
    }

    @Test
    void aBackupOpensAsAWorldAndHoldsWhatWasStored() throws Exception {
        fill(1, 8);
        try (PumpStorage storage = PumpStorage.open(regions())) {
            final BackupReport report = storage.backupToAsync(world.resolve("copy")).join();
            assertEquals(3, report.files());
            assertTrue(report.bytes() > 3 * PumpFormat.HEADER_BYTES);
            storage.write(TestChunks.terrain(0, 0, 77, 5)); // changes after the backup
        }
        try (PumpStorage copy = PumpStorage.open(world.resolve("copy"))) {
            assertEquals(TestChunks.terrain(0, 0, 1, 8), copy.read(0, 0));
            assertEquals(46, chunkCount(copy));
        }
        try (var files = Files.list(world.resolve("copy"))) {
            assertEquals(0, files.filter(p -> p.toString().endsWith(".partial")).count());
        }
    }

    private static int chunkCount(PumpStorage storage) throws IOException {
        int n = 0;
        for (RegionPos r : storage.regions()) n += storage.chunksIn(r).size();
        return n;
    }

    @Test
    void aBackupWillNotOverwriteAnExistingCopy() throws Exception {
        fill(1, 8);
        try (PumpStorage storage = PumpStorage.open(regions())) {
            storage.backupTo(world.resolve("copy"));
            assertThrows(FileAlreadyExistsException.class, () -> storage.backupTo(world.resolve("copy")));
        }
    }

    @Test
    void anEmptyStorageBacksUpNothing() throws Exception {
        try (PumpStorage storage = PumpStorage.open(regions())) {
            assertEquals(new BackupReport(0, 0), storage.backupTo(world.resolve("copy")));
        }
    }

    // ---------------------------------------------------------------------------------------
    // Unchanged check
    // ---------------------------------------------------------------------------------------

    @Test
    void aChunkIsUnchangedOnlyIfItsStoredPayloadIsTheSame() throws Exception {
        final PumpChunk chunk = TestChunks.terrain(3, 3, 1, 8);
        try (PumpStorage storage = PumpStorage.open(regions())) {
            assertFalse(storage.isUnchanged(chunk), "nothing stored yet");
            storage.write(chunk);
            assertTrue(storage.isUnchanged(chunk));
            assertTrue(storage.isUnchanged(storage.read(3, 3)), "what was read back is the same");
            assertFalse(storage.isUnchanged(chunk.toBuilder().inhabitedTime(chunk.inhabitedTime() + 1).build()));
            assertFalse(storage.isUnchanged(TestChunks.terrain(3, 3, 2, 8)));
            assertFalse(storage.isUnchanged(TestChunks.terrain(4, 3, 1, 8)), "another position");
        }
    }

    @Test
    void theCheapCheckTrustsTheStoredChecksumSoDamageInsideTheFrameIsNotSeenByIt() throws Exception {
        final PumpChunk chunk = TestChunks.terrain(3, 3, 1, 8);
        try (PumpStorage storage = PumpStorage.open(regions())) {
            storage.write(chunk);
        }
        damage(regions().resolve("r.0.0.pump"), 3, 3);
        try (PumpStorage storage = PumpStorage.open(regions())) {
            assertTrue(storage.isUnchanged(chunk), "documented: only the 12 byte header is compared");
            assertThrows(PumpCorruptException.class, () -> storage.read(3, 3));
            storage.write(chunk); // a write always repairs
            assertEquals(chunk, storage.read(3, 3));
        }
    }

    @Test
    void anInvalidLocationEntryIsNeverUnchanged() throws Exception {
        final PumpChunk chunk = TestChunks.terrain(3, 3, 1, 8);
        try (PumpStorage storage = PumpStorage.open(regions())) {
            storage.write(chunk);
        }
        try (FileChannel channel =
                FileChannel.open(regions().resolve("r.0.0.pump"), StandardOpenOption.WRITE)) {
            // byte_length of the slot set to 5: no room for even the 12 byte frame header
            channel.write(
                    ByteBuffer.wrap(new byte[] {0, 0, 0, 5}),
                    PumpFormat.LOCATION_TABLE_OFFSET
                            + (long) PumpFormat.chunkIndex(3, 3) * PumpFormat.CHUNK_ENTRY_BYTES
                            + 4);
        }
        try (PumpStorage storage = PumpStorage.open(regions())) {
            assertFalse(storage.isUnchanged(chunk));
            storage.write(chunk);
            assertTrue(storage.isUnchanged(chunk));
        }
    }
}
