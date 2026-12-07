package net.pyrocube.core.internal.pump.level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.pyrocube.core.internal.pump.region.BackupReport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code update}, {@code backupTo} and {@code verifyAll} of the data store. */
class PumpDataStoreOperationsTest {
    @TempDir Path dir;

    private static CompoundBinaryTag counter(int n) {
        return CompoundBinaryTag.builder().putInt("n", n).build();
    }

    @Test
    void concurrentUpdatesOfOneNameAddUpInsteadOfOverwritingEachOther() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir.resolve("data"))) {
            final List<CompletableFuture<Void>> tasks = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                tasks.add(
                        CompletableFuture.runAsync(
                                () -> {
                                    for (int i = 0; i < 40; i++) {
                                        try {
                                            store.update("hits", c -> counter(c.getInt("n") + 1));
                                        } catch (java.io.IOException e) {
                                            throw new java.io.UncheckedIOException(e);
                                        }
                                    }
                                }));
            }
            CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).join();
            assertEquals(320, store.read("hits").getInt("n"));
        }
    }

    @Test
    void updateStartsFromAnEmptyCompoundAndReturnsWhatItStored() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir.resolve("data"))) {
            assertEquals(counter(1), store.update("fresh", c -> counter(c.getInt("n") + 1)));
            assertEquals(counter(1), store.read("fresh"));
        }
    }

    @Test
    void aFailingChangeLeavesTheStoredValueAlone() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir.resolve("data"))) {
            store.write("x", counter(5));
            assertThrows(
                    IllegalStateException.class,
                    () ->
                            store.update(
                                    "x",
                                    c -> {
                                        throw new IllegalStateException("no");
                                    }));
            assertEquals(counter(5), store.read("x"));
        }
    }

    @Test
    void aBackupHoldsEveryNameAsOfOneInstantEvenWhileTheyAreRewritten() throws Exception {
        final AtomicBoolean stop = new AtomicBoolean();
        try (PumpDataStore store = PumpDataStore.open(dir.resolve("data"))) {
            for (int i = 0; i < 5; i++) store.write("name" + i, counter(0));
            final CompletableFuture<Void> writer =
                    CompletableFuture.runAsync(
                            () -> {
                                try {
                                    int n = 1;
                                    while (!stop.get()) {
                                        for (int i = 0; i < 5; i++) store.write("name" + i, counter(n));
                                        n++;
                                    }
                                } catch (java.io.IOException e) {
                                    throw new java.io.UncheckedIOException(e);
                                }
                            });
            for (int round = 0; round < 10; round++) {
                final Path target = dir.resolve("backup" + round);
                final BackupReport report = store.backupTo(target);
                assertEquals(5, report.files(), "a name is never skipped because it is being replaced");
                try (PumpDataStore copy = PumpDataStore.open(target)) {
                    assertEquals(List.of(), copy.verifyAll());
                    assertEquals(5, copy.names().size());
                }
            }
            stop.set(true);
            writer.join();
        }
    }

    @Test
    void theBackupsOfTheStoreAreNotCopiedAndNothingIsLeftHalfWritten() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir.resolve("data"))) {
            store.write("a", counter(1));
            store.write("a", counter(2)); // creates a.pdat_old
            assertTrue(Files.exists(dir.resolve("data/a.pdat_old")));
            assertEquals(1, store.backupToAsync(dir.resolve("copy")).join().files());
        }
        try (var files = Files.list(dir.resolve("copy"))) {
            assertEquals(List.of("a.pdat"), files.map(p -> p.getFileName().toString()).toList());
        }
    }

    @Test
    void verifyAllNamesTheDamagedFile() throws Exception {
        try (PumpDataStore store = PumpDataStore.open(dir.resolve("data"))) {
            store.write("good", counter(1));
            store.write("bad", counter(1));
            assertEquals(List.of(), store.verifyAll());
            final Path bad = dir.resolve("data/bad.pdat");
            final byte[] bytes = Files.readAllBytes(bad);
            bytes[bytes.length - 2] ^= 0x55;
            Files.write(bad, bytes);
            final List<String> problems = store.verifyAll();
            assertEquals(1, problems.size());
            assertTrue(problems.get(0).startsWith("bad.pdat"), problems.toString());
            assertFalse(problems.get(0).contains("good"));
        }
    }

    @Test
    void aBackupNeverOverwritesAnExistingFile() throws Exception {
        final Path target = dir.resolve("backup");
        try (PumpDataStore store = PumpDataStore.open(dir.resolve("data"))) {
            store.write("a", counter(1));
            assertEquals(1, store.backupTo(target).files());
            store.write("a", counter(2));
            assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> store.backupTo(target));
        }
        try (PumpDataStore copy = PumpDataStore.open(target)) {
            assertEquals(counter(1), copy.read("a"), "the first backup is untouched");
        }
    }
}
