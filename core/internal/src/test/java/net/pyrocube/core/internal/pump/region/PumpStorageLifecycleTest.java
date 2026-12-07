package net.pyrocube.core.internal.pump.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import net.pyrocube.core.internal.pump.PumpException;
import net.pyrocube.core.internal.pump.TestChunks;
import net.pyrocube.core.internal.pump.chunk.PumpChunk;
import net.pyrocube.core.internal.pump.concurrent.Async;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Closing, bulk deletes and the asynchronous twins of {@link PumpStorage}. */
class PumpStorageLifecycleTest {
    @TempDir Path dir;

    private static PumpChunk chunk(int x, int z) {
        return TestChunks.terrain(x, z, 9, 4);
    }

    private static List<PumpChunk> chunks(int count) {
        final List<PumpChunk> out = new ArrayList<>();
        for (int i = 0; i < count; i++) out.add(chunk(i % 40 - 10, i / 40 - 10));
        return out;
    }

    @Test
    void everyOperationFailsCleanlyAfterClose() throws Exception {
        final PumpStorage storage = PumpStorage.open(dir);
        storage.write(chunk(0, 0));
        storage.close();
        storage.close(); // twice is harmless
        assertThrows(PumpException.class, () -> storage.read(0, 0));
        assertThrows(PumpException.class, () -> storage.exists(0, 0));
        assertThrows(PumpException.class, () -> storage.storedLength(0, 0));
        assertThrows(PumpException.class, () -> storage.write(chunk(1, 1)));
        assertThrows(PumpException.class, () -> storage.writeAll(List.of(chunk(1, 1))));
        assertThrows(PumpException.class, () -> storage.readAll(List.of(new ChunkPos(0, 0))));
        assertThrows(PumpException.class, () -> storage.delete(0, 0));
        assertThrows(PumpException.class, () -> storage.deleteAll(List.of(new ChunkPos(0, 0))));
        assertThrows(PumpException.class, storage::regions);
        assertThrows(PumpException.class, storage::flush);
        final ExecutionException e =
                assertThrows(ExecutionException.class, () -> storage.readAsync(0, 0).get());
        assertTrue(e.getCause() instanceof PumpException);
    }

    @Test
    void closeLetsRunningBulkWritesFinishAndRejectsTheRest() throws Exception {
        final PumpStorage storage = PumpStorage.open(dir);
        final List<CompletableFuture<Void>> writes = new ArrayList<>();
        final List<List<PumpChunk>> batches = new ArrayList<>();
        for (int b = 0; b < 12; b++) {
            final List<PumpChunk> batch = new ArrayList<>();
            for (int i = 0; i < 16; i++) batch.add(chunk(b * 40 + i, b));
            batches.add(batch);
            writes.add(storage.writeAllAsync(batch));
        }
        storage.close();

        final List<List<PumpChunk>> committed = new ArrayList<>();
        for (int b = 0; b < writes.size(); b++) {
            try {
                writes.get(b).get(60, TimeUnit.SECONDS);
                committed.add(batches.get(b));
            } catch (ExecutionException e) {
                assertTrue(e.getCause() instanceof PumpException, String.valueOf(e.getCause()));
                assertTrue(e.getCause().getMessage().contains("is closed"));
            }
        }
        // a batch that was acknowledged is complete on disk, none is half applied
        try (PumpStorage reopened = PumpStorage.open(dir)) {
            for (List<PumpChunk> batch : committed) {
                for (PumpChunk expected : batch) {
                    assertEquals(expected, reopened.read(expected.x(), expected.z()));
                }
            }
        }
    }

    @Test
    void closingDuringAParallelBulkReadNeitherDeadlocksNorTearsIt() throws Exception {
        final List<PumpChunk> data = chunks(200);
        try (PumpStorage storage = PumpStorage.open(dir)) {
            storage.writeAll(data);
        }
        final PumpStorage storage = PumpStorage.open(dir, PumpOptions.defaults().withParallelism(2));
        final List<ChunkPos> positions = new ArrayList<>();
        for (PumpChunk c : data) positions.add(new ChunkPos(c.x(), c.z()));

        final CompletableFuture<List<PumpChunk>> read = storage.readAllAsync(positions);
        final CompletableFuture<Void> close = storage.closeAsync();
        close.get(60, TimeUnit.SECONDS);
        try {
            assertEquals(data, read.get(60, TimeUnit.SECONDS), "the read that got in is whole");
        } catch (ExecutionException e) {
            assertTrue(e.getCause() instanceof PumpException);
            assertTrue(e.getCause().getMessage().contains("is closed"));
        }
    }

    @Test
    void manyThreadsClosingAtOnceCloseOnce() throws Exception {
        final PumpStorage storage = PumpStorage.open(dir);
        storage.write(chunk(0, 0));
        final List<CompletableFuture<Void>> closes = new ArrayList<>();
        for (int i = 0; i < 16; i++) closes.add(storage.closeAsync());
        for (CompletableFuture<Void> close : closes) close.get(30, TimeUnit.SECONDS);
        try (PumpStorage reopened = PumpStorage.open(dir)) {
            assertEquals(chunk(0, 0), reopened.read(0, 0));
        }
    }

    @Test
    void deleteAllRemovesChunksAcrossRegionsInOneCommitEach() throws Exception {
        final PumpChunk[] stored = {
            chunk(0, 0), chunk(1, 0), chunk(31, 31), chunk(32, 0), chunk(-1, -1), chunk(-33, 5)
        };
        try (PumpStorage storage = PumpStorage.open(dir)) {
            storage.writeAll(List.of(stored));
            final long commitsBefore = storage.stats().commits();

            storage.deleteAll(
                    List.of(
                            new ChunkPos(0, 0),
                            new ChunkPos(31, 31), // same region as (0,0)
                            new ChunkPos(-1, -1),
                            new ChunkPos(2, 2), // same region as (0,0), the chunk does not exist
                            new ChunkPos(500, 500))); // region does not exist

            // regions (0,0) and (-1,-1) commit once each, the absent region (15,15) not at all
            assertEquals(
                    2, storage.stats().commits() - commitsBefore, "one commit per touched region");
            assertNull(storage.read(0, 0));
            assertNull(storage.read(31, 31));
            assertNull(storage.read(-1, -1));
            assertEquals(stored[1], storage.read(1, 0));
            assertEquals(stored[3], storage.read(32, 0));
            assertEquals(stored[5], storage.read(-33, 5));
            assertFalse(
                    Files.exists(dir.resolve(net.pyrocube.core.internal.pump.PumpFormat.regionFileName(15, 15))),
                    "deleting never creates a region");
            storage.deleteAll(List.of()); // nothing to do
        }
    }

    @Test
    void readOnlyStorageRejectsDeleteAll() throws Exception {
        try (PumpStorage storage = PumpStorage.open(dir, PumpOptions.defaults().withReadOnly(true))) {
            assertThrows(PumpException.class, () -> storage.deleteAll(List.of(new ChunkPos(0, 0))));
        }
    }

    @Test
    void asyncTwinsMatchTheBlockingMethods() throws Exception {
        try (PumpStorage storage = PumpStorage.open(dir)) {
            final PumpChunk a = chunk(0, 0);
            final PumpChunk b = chunk(1, 0);
            assertNull(storage.readAsync(0, 0).get(30, TimeUnit.SECONDS));
            assertFalse(storage.existsAsync(0, 0).get(30, TimeUnit.SECONDS));
            storage.writeAsync(a).get(30, TimeUnit.SECONDS);
            storage.writeAllAsync(List.of(b)).get(30, TimeUnit.SECONDS);
            storage.flushAsync().get(30, TimeUnit.SECONDS);
            assertTrue(storage.existsAsync(1, 0).get(30, TimeUnit.SECONDS));
            assertEquals(
                    List.of(a, b),
                    storage.readAllAsync(List.of(new ChunkPos(0, 0), new ChunkPos(1, 0)))
                            .get(30, TimeUnit.SECONDS));
            storage.deleteAsync(0, 0).get(30, TimeUnit.SECONDS);
            storage.deleteAllAsync(List.of(new ChunkPos(1, 0))).get(30, TimeUnit.SECONDS);
            assertNull(storage.read(0, 0));
            assertNull(storage.read(1, 0));
        }
    }

    @Test
    void concurrentMixedWorkloadStaysConsistent() throws Exception {
        try (PumpStorage storage = PumpStorage.open(dir)) {
            final List<CompletableFuture<Void>> jobs = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int thread = t;
                jobs.add(
                        Async.run(
                                () -> {
                                    for (int i = 0; i < 20; i++) {
                                        final PumpChunk own = chunk(thread * 33, i);
                                        storage.write(own);
                                        assertEquals(own, storage.read(own.x(), own.z()));
                                        if (i % 5 == 4) storage.delete(own.x(), own.z());
                                    }
                                }));
            }
            for (CompletableFuture<Void> job : jobs) job.get(120, TimeUnit.SECONDS);
            for (int t = 0; t < 8; t++) {
                for (int i = 0; i < 20; i++) {
                    final PumpChunk got = storage.read(t * 33, i);
                    if (i % 5 == 4) assertNull(got);
                    else assertEquals(chunk(t * 33, i), got);
                }
            }
        }
    }
}
