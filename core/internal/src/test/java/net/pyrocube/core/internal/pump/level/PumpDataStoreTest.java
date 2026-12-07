package net.pyrocube.core.internal.pump.level;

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
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.pyrocube.core.internal.pump.PumpCorruptException;
import net.pyrocube.core.internal.pump.PumpException;
import net.pyrocube.core.internal.pump.concurrent.Async;
import net.pyrocube.core.internal.pump.region.PumpOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PumpDataStoreTest {
    @TempDir Path dir;

    private static CompoundBinaryTag tag(int n) {
        return CompoundBinaryTag.builder()
                .putInt("n", n)
                .putString("text", "value " + n)
                .putLongArray("payload", new long[] {n, n * 31L, -n})
                .build();
    }

    private Path main(String name) {
        return dir.resolve(name + ".pdat");
    }

    private Path backup(String name) {
        return dir.resolve(name + ".pdat_old");
    }

    @Test
    void writeThenRead() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            assertNull(store.read("raids"));
            assertFalse(store.exists("raids"));
            store.write("raids", tag(1));
            assertTrue(store.exists("raids"));
            assertEquals(tag(1), store.read("raids"));
        }
    }

    @Test
    void persistsAcrossStores() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.write("map_3", tag(3));
        }
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            assertEquals(tag(3), store.read("map_3"));
        }
    }

    /** The example of docs/pump/LEVEL.md: the compound {n: 1}. */
    @Test
    void fileHasTheDocumentedLayout() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.write("level", CompoundBinaryTag.builder().putInt("n", 1).build());
        }
        final java.nio.ByteBuffer file = java.nio.ByteBuffer.wrap(Files.readAllBytes(main("level")));
        assertEquals(0x50444154, file.getInt(0), "magic PDAT");
        assertEquals(1, file.get(4), "version");
        // the chunk frame of the format: u32 length, u64 XXH64 of the uncompressed bytes, Zstandard
        final byte[] nbt = {0x0A, 0x03, 0x00, 0x01, 'n', 0x00, 0x00, 0x00, 0x01, 0x00};
        assertEquals(nbt.length, file.getInt(5), "uncompressed_len of the unnamed compound");
        assertEquals(0x2B08AEE1916152F2L, file.getLong(9), "XXH64 of the NBT bytes");
        assertEquals(net.pyrocube.core.internal.pump.io.XXH64.hash(nbt), file.getLong(9));
        assertEquals(0x28B52FFD, file.getInt(17), "Zstandard frame magic");
    }

    @Test
    void replacingKeepsThePreviousVersionAsBackup() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.write("level", tag(1));
            assertFalse(Files.exists(backup("level")), "nothing to back up yet");
            store.write("level", tag(2));
            store.write("level", tag(3));
            assertEquals(tag(3), store.read("level"));
        }
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            // the backup is the version before the latest, readable on its own
            Files.copy(backup("level"), main("probe"));
            assertEquals(tag(2), store.read("probe"));
        }
        assertFalse(Files.exists(dir.resolve("level.pdat.tmp")), "no temporary file is left");
    }

    @Test
    void aDamagedMainFileFallsBackToTheBackup() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.write("level", tag(1));
            store.write("level", tag(2));
            final byte[] bytes = Files.readAllBytes(main("level"));
            bytes[bytes.length - 3] ^= 0x40; // one flipped bit in the compressed data
            Files.write(main("level"), bytes);
            assertEquals(tag(1), store.read("level"), "the previous good version");
        }
    }

    @Test
    void aMissingMainFileFallsBackToTheBackup() throws Exception {
        // the state a crash between the two renames of a write leaves behind
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.write("level", tag(1));
            store.write("level", tag(2));
            Files.delete(main("level"));
            assertEquals(tag(1), store.read("level"));
            assertTrue(store.exists("level"));
        }
    }

    @Test
    void aLeftoverTemporaryFileIsIgnoredAndReplaced() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.write("level", tag(1));
            Files.write(dir.resolve("level.pdat.tmp"), new byte[] {1, 2, 3}); // torn write
            assertEquals(tag(1), store.read("level"));
            store.write("level", tag(2));
            assertEquals(tag(2), store.read("level"));
            assertFalse(Files.exists(dir.resolve("level.pdat.tmp")));
        }
    }

    @Test
    void bothFilesDamagedIsReportedNotHidden() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.write("level", tag(1));
            store.write("level", tag(2));
            for (Path p : List.of(main("level"), backup("level"))) {
                final byte[] bytes = Files.readAllBytes(p);
                bytes[bytes.length - 3] ^= 0x40;
                Files.write(p, bytes);
            }
            assertThrows(PumpCorruptException.class, () -> store.read("level"));
        }
    }

    @Test
    void aDamagedFileWithoutBackupIsReported() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.write("level", tag(1));
            final byte[] bytes = Files.readAllBytes(main("level"));
            bytes[bytes.length - 3] ^= 0x01;
            Files.write(main("level"), bytes);
            final PumpCorruptException e =
                    assertThrows(PumpCorruptException.class, () -> store.read("level"));
            assertTrue(e.getMessage().contains("level.pdat"), e.getMessage());
        }
    }

    @Test
    void rejectsForeignTruncatedAndUnknownVersionFiles() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.write("a", tag(1));
            final byte[] good = Files.readAllBytes(main("a"));

            final byte[] badMagic = good.clone();
            badMagic[0] = 'X';
            Files.write(main("b"), badMagic);
            assertThrows(PumpCorruptException.class, () -> store.read("b"));

            final byte[] futureVersion = good.clone();
            futureVersion[4] = 2;
            Files.write(main("c"), futureVersion);
            assertThrows(PumpCorruptException.class, () -> store.read("c"));

            Files.write(main("d"), java.util.Arrays.copyOf(good, good.length - 10));
            assertThrows(PumpCorruptException.class, () -> store.read("d"));

            Files.write(main("e"), new byte[] {'P', 'D', 'A', 'T', 1});
            assertThrows(PumpCorruptException.class, () -> store.read("e"));

            Files.write(main("f"), new byte[0]);
            assertThrows(PumpCorruptException.class, () -> store.read("f"));
        }
    }

    @Test
    void deleteRemovesTheFileAndItsBackup() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            assertFalse(store.delete("level"));
            store.write("level", tag(1));
            store.write("level", tag(2));
            assertTrue(store.delete("level"));
            assertNull(store.read("level"), "a deleted compound is not resurrected from the backup");
            assertFalse(Files.exists(backup("level")));
            assertFalse(store.exists("level"));
        }
    }

    @Test
    void namesListsOnlyStoredCompounds() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            assertEquals(List.of(), store.names());
            store.write("raids", tag(1));
            store.write("map_0", tag(2));
            store.write("map_0", tag(3)); // creates map_0.pdat_old as well
            Files.write(dir.resolve("unrelated.txt"), new byte[1]);
            Files.write(dir.resolve("x.pdat.tmp"), new byte[1]);
            assertEquals(List.of("map_0", "raids"), store.names());
        }
    }

    @Test
    void invalidNamesAreRejectedBeforeTouchingTheDisk() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            for (String bad :
                    new String[] {"", ".hidden", "../escape", "a/b", "a\\b", "x".repeat(129), null}) {
                assertThrows(IllegalArgumentException.class, () -> store.write(bad, tag(1)), bad);
                assertThrows(IllegalArgumentException.class, () -> store.read(bad), bad);
            }
            // a UUID, the name of a player file, is fine
            store.write("0b9a4c1e-3f7d-4a6b-8d52-1e8c0f7a9b34", tag(1));
        }
        try (var files = Files.list(dir)) {
            assertEquals(1, files.filter(p -> !p.endsWith("session.lock")).count());
        }
    }

    @Test
    void readOnlyStoresNeverWriteOrCreateAnything() throws Exception {
        final Path world = dir.resolve("world");
        try (PumpDataStore store =
                PumpDataStore.open(world, PumpOptions.defaults().withReadOnly(true))) {
            assertNull(store.read("level"));
            assertThrows(PumpException.class, () -> store.write("level", tag(1)));
            assertThrows(PumpException.class, () -> store.delete("level"));
        }
        assertFalse(Files.exists(world));
    }

    @Test
    void aReadOnlyStoreReadsWhileAWriterHoldsTheWorld() throws Exception {
        try (PumpDataStore writer = PumpDataStore.open(dir)) {
            writer.write("level", tag(1));
            try (PumpDataStore reader =
                    PumpDataStore.open(dir, PumpOptions.defaults().withReadOnly(true))) {
                assertEquals(tag(1), reader.read("level"));
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Level
    // ---------------------------------------------------------------------------------------

    @Test
    void levelRoundTrip() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            assertNull(store.readLevel());
            store.writeLevel(LevelDataTest.sample());
            assertEquals(LevelDataTest.sample(), store.readLevel());
        }
        assertTrue(Files.exists(main("level")));
    }

    // ---------------------------------------------------------------------------------------
    // Concurrency
    // ---------------------------------------------------------------------------------------

    @Test
    void concurrentWritersOfOneNameNeverTearTheFile() throws Exception {
        final int writers = 16;
        final int rounds = 40;
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.write("level", tag(0));
            final AtomicBoolean stop = new AtomicBoolean();
            final CompletableFuture<Void> reader =
                    Async.run(
                            () -> {
                                // a reader never takes a lock and must always see a whole version
                                while (!stop.get()) {
                                    final CompoundBinaryTag seen = store.read("level");
                                    final int n = seen.getInt("n");
                                    assertEquals(tag(n), seen);
                                }
                            });
            final List<CompletableFuture<Void>> jobs = new ArrayList<>();
            for (int w = 0; w < writers; w++) {
                final int base = w * 1000;
                jobs.add(
                        Async.run(
                                () -> {
                                    for (int i = 0; i < rounds; i++) store.write("level", tag(base + i));
                                }));
            }
            for (CompletableFuture<Void> job : jobs) job.get(60, TimeUnit.SECONDS);
            stop.set(true);
            reader.get(60, TimeUnit.SECONDS);

            final int last = store.read("level").getInt("n");
            assertEquals(tag(last), store.read("level"));
            assertTrue(last % 1000 == rounds - 1, "the final value is the last write of some writer");
        }
    }

    @Test
    void differentNamesWriteInParallel() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            final List<CompletableFuture<Void>> jobs = new ArrayList<>();
            for (int i = 0; i < 64; i++) {
                final int n = i;
                jobs.add(store.writeAsync("player-" + n, tag(n)));
            }
            CompletableFuture.allOf(jobs.toArray(CompletableFuture[]::new)).get(60, TimeUnit.SECONDS);
            assertEquals(64, store.names().size());
            for (int i = 0; i < 64; i++) assertEquals(tag(i), store.read("player-" + i));
        }
    }

    // ---------------------------------------------------------------------------------------
    // session.lock
    // ---------------------------------------------------------------------------------------

    @Test
    void aSecondWriterOfTheSameWorldIsRefused() throws Exception {
        try (PumpDataStore first = PumpDataStore.open(dir)) {
            first.write("level", tag(1));
            try (PumpDataStore second = PumpDataStore.open(dir)) {
                final PumpException e =
                        assertThrows(PumpException.class, () -> second.write("level", tag(2)));
                assertTrue(e.getMessage().contains("locked by another writer"), e.getMessage());
                assertEquals(tag(1), second.read("level"), "reading needs no lock");
            }
            assertEquals(tag(1), first.read("level"), "the refused write changed nothing");
        }
    }

    @Test
    void closingReleasesTheWorldToTheNextWriter() throws Exception {
        try (PumpDataStore first = PumpDataStore.open(dir)) {
            first.write("level", tag(1));
        }
        try (PumpDataStore second = PumpDataStore.open(dir)) {
            second.write("level", tag(2));
            assertEquals(tag(2), second.read("level"));
        }
    }

    @Test
    void theLockIsOnlyTakenByTheFirstWrite() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            store.read("level");
            store.names();
            assertFalse(Files.exists(dir.resolve(PumpDataStore.LOCK_FILE)));
            store.write("level", tag(1));
            assertTrue(Files.exists(dir.resolve(PumpDataStore.LOCK_FILE)));
        }
    }

    // ---------------------------------------------------------------------------------------
    // Lifecycle and asynchrony
    // ---------------------------------------------------------------------------------------

    @Test
    void operationsAfterCloseFail() throws Exception {
        final PumpDataStore store = PumpDataStore.open(dir);
        store.write("level", tag(1));
        store.close();
        store.close(); // harmless
        assertThrows(PumpException.class, () -> store.read("level"));
        assertThrows(PumpException.class, () -> store.write("level", tag(2)));
        assertThrows(PumpException.class, store::names);
        try (PumpDataStore reader = PumpDataStore.open(dir)) {
            assertEquals(tag(1), reader.read("level"), "closing lost nothing");
        }
    }

    @Test
    void closeWhileWritersAreRunningLosesNoAcknowledgedWrite() throws Exception {
        final PumpDataStore store = PumpDataStore.open(dir);
        final List<CompletableFuture<Void>> jobs = new ArrayList<>();
        for (int i = 0; i < 200; i++) jobs.add(store.writeAsync("n" + i, tag(i)));
        store.close();
        for (int i = 0; i < jobs.size(); i++) {
            try {
                jobs.get(i).get(30, TimeUnit.SECONDS);
                // an acknowledged write is on disk, whatever happened to the others
                try (PumpDataStore reader =
                        PumpDataStore.open(dir, PumpOptions.defaults().withReadOnly(true))) {
                    assertEquals(tag(i), reader.read("n" + i));
                }
            } catch (ExecutionException e) {
                assertTrue(e.getCause() instanceof PumpException, "rejected cleanly: " + e.getCause());
                assertTrue(e.getCause().getMessage().contains("is closed"));
            }
        }
    }

    @Test
    void asyncTwinsReturnTheSameResults() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir)) {
            assertNull(store.readAsync("level").get(10, TimeUnit.SECONDS));
            store.writeAsync("level", tag(5)).get(10, TimeUnit.SECONDS);
            assertEquals(tag(5), store.readAsync("level").get(10, TimeUnit.SECONDS));
            assertTrue(store.existsAsync("level").get(10, TimeUnit.SECONDS));
            assertEquals(List.of("level"), store.namesAsync().get(10, TimeUnit.SECONDS));
            assertTrue(store.deleteAsync("level").get(10, TimeUnit.SECONDS));
            assertNull(store.readLevelAsync().get(10, TimeUnit.SECONDS));
            store.writeLevelAsync(LevelDataTest.sample()).get(10, TimeUnit.SECONDS);
            assertEquals(LevelDataTest.sample(), store.readLevelAsync().get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void asyncFailuresArriveThroughTheFuture() throws Exception {
        try (PumpDataStore store =
                PumpDataStore.open(dir, PumpOptions.defaults().withReadOnly(true))) {
            final ExecutionException e =
                    assertThrows(
                            ExecutionException.class,
                            () -> store.writeAsync("level", tag(1)).get(10, TimeUnit.SECONDS));
            assertTrue(e.getCause() instanceof PumpException);
        }
    }
}
