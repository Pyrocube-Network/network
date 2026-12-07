package net.pyrocube.core.internal.pump.level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.pyrocube.core.internal.pump.region.PumpOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerDataStoreTest {
    @TempDir Path world;

    private static CompoundBinaryTag coins(int n) {
        return CompoundBinaryTag.builder().putInt("coins", n).build();
    }

    @Test
    void aNewPlayerHasNoDataAndASavedOneComesBack() throws Exception {
        final UUID id = UUID.randomUUID();
        try (PlayerDataStore players = PlayerDataStore.open(world)) {
            assertNull(players.load(id));
            assertFalse(players.exists(id));
            players.save(id, coins(7));
            assertEquals(coins(7), players.load(id));
            assertTrue(players.exists(id));
        }
        try (PlayerDataStore again = PlayerDataStore.open(world)) {
            assertEquals(coins(7), again.load(id), "survives a restart");
        }
        assertTrue(Files.exists(world.resolve("playerdata").resolve(id + ".pdat")));
    }

    @Test
    void deleteRemovesTheDataAndItsBackup() throws Exception {
        final UUID id = UUID.randomUUID();
        try (PlayerDataStore players = PlayerDataStore.open(world)) {
            players.save(id, coins(1));
            players.save(id, coins(2)); // leaves an _old
            assertTrue(players.delete(id));
            assertFalse(players.delete(id), "already gone");
            assertNull(players.load(id));
        }
        try (var files = Files.list(world.resolve("playerdata"))) {
            assertTrue(files.noneMatch(f -> f.getFileName().toString().startsWith(id.toString())));
        }
    }

    @Test
    void playersListsOnlyUuidNamedFilesInOrder() throws Exception {
        final List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) ids.add(UUID.randomUUID());
        try (PlayerDataStore players = PlayerDataStore.open(world)) {
            for (UUID id : ids) players.save(id, coins(1));
        }
        // another compound kept in the same directory is not a player
        try (PumpDataStore other = PumpDataStore.open(world.resolve("playerdata"), PumpOptions.defaults())) {
            other.write("settings", coins(0));
            other.write(UUID.randomUUID().toString().toUpperCase(), coins(0)); // not the canonical form
        }
        try (PlayerDataStore players = PlayerDataStore.open(world)) {
            assertEquals(ids.stream().sorted().toList(), players.players());
        }
    }

    @Test
    void concurrentUpdatesOfOnePlayerNeverLoseOne() throws Exception {
        final UUID id = UUID.randomUUID();
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try (PlayerDataStore players = PlayerDataStore.open(world)) {
            final List<CompletableFuture<?>> all = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                all.add(
                        CompletableFuture.runAsync(
                                () -> {
                                    try {
                                        players.update(id, t -> t.putInt("coins", t.getInt("coins") + 1));
                                    } catch (IOException e) {
                                        throw new java.io.UncheckedIOException(e);
                                    }
                                },
                                pool));
            }
            CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).join();
            assertEquals(200, players.load(id).getInt("coins"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void differentPlayersDoNotInterfere() throws Exception {
        final List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 16; i++) ids.add(UUID.randomUUID());
        try (PlayerDataStore players = PlayerDataStore.open(world)) {
            final List<CompletableFuture<?>> all = new ArrayList<>();
            for (int i = 0; i < ids.size(); i++) all.add(players.saveAsync(ids.get(i), coins(i)));
            CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).join();
            for (int i = 0; i < ids.size(); i++) {
                assertEquals(coins(i), players.loadAsync(ids.get(i)).join());
            }
            assertEquals(ids.size(), players.players().size());
        }
    }

    @Test
    void aBackupHoldsEveryPlayer() throws Exception {
        final UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        final Path copy = world.resolve("backup");
        try (PlayerDataStore players = PlayerDataStore.open(world)) {
            players.save(a, coins(1));
            players.save(b, coins(2));
            assertEquals(2, players.backupToAsync(copy).join().files());
        }
        final Path other = world.resolve("restored");
        Files.createDirectories(other.resolve("playerdata"));
        try (var files = Files.list(copy)) {
            for (Path f : (Iterable<Path>) files::iterator) {
                Files.copy(f, other.resolve("playerdata").resolve(f.getFileName()));
            }
        }
        try (PlayerDataStore restored = PlayerDataStore.open(other)) {
            assertEquals(coins(1), restored.load(a));
            assertEquals(coins(2), restored.load(b));
        }
    }

    @Test
    void aClosedStoreRefusesWork() throws Exception {
        final PlayerDataStore players = PlayerDataStore.open(world);
        players.close();
        assertThrows(IOException.class, () -> players.load(UUID.randomUUID()));
    }
}
