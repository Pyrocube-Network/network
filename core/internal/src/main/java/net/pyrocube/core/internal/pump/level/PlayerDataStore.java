package net.pyrocube.core.internal.pump.level;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.pyrocube.core.internal.pump.region.BackupReport;
import net.pyrocube.core.internal.pump.region.PumpOptions;

/**
 * Per player data, one compound per UUID, in {@code <world>/playerdata/<uuid>.pdat}: the {@code
 * playerdata/<uuid>.dat} of an Anvil world. What a compound holds is up to the server (position,
 * inventory, stats, ...): the store gives it what {@link PumpDataStore} gives every file, an atomic
 * replacement with a backup of the previous version, a checksum, one writer per world and thread
 * safety, and a few conveniences for the usual use.
 *
 * <p>It lives beside the dimensions, not inside one, because a player moves between dimensions.
 *
 * <pre>{@code
 * try (PlayerDataStore players = PlayerDataStore.open(Path.of("world"))) {
 *     CompoundBinaryTag saved = players.load(uuid);                  // null for a new player
 *     players.update(uuid, tag -> tag.putInt("kills", tag.getInt("kills") + 1));
 * }
 * }</pre>
 *
 * <p>Thread-safe; every blocking method has an {@code ...Async} twin. {@link #update} makes
 * read-modify-write atomic per player, so two saves from different threads never lose one another.
 */
public final class PlayerDataStore implements AutoCloseable {
    /** Name of the directory, inside the world directory. */
    public static final String DIRECTORY = "playerdata";

    private final PumpDataStore store;

    private PlayerDataStore(PumpDataStore store) {
        this.store = store;
    }

    public static PlayerDataStore open(Path world) {
        return open(world, PumpOptions.defaults());
    }

    public static PlayerDataStore open(Path world, PumpOptions options) {
        return new PlayerDataStore(PumpDataStore.open(world.resolve(DIRECTORY), options));
    }

    public Path directory() {
        return store.directory();
    }

    /** The data of {@code player}, {@code null} if none was saved. */
    public CompoundBinaryTag load(UUID player) throws IOException {
        return store.read(name(player));
    }

    public void save(UUID player, CompoundBinaryTag data) throws IOException {
        store.write(name(player), data);
    }

    /**
     * Replaces the data of {@code player} with {@code change} applied to it (an empty compound for
     * a new player), atomically with respect to every other save of that player.
     *
     * @return what was stored
     */
    public CompoundBinaryTag update(UUID player, UnaryOperator<CompoundBinaryTag> change)
            throws IOException {
        return store.update(name(player), change);
    }

    /** Removes the data of {@code player}, and its backup. Returns whether any was stored. */
    public boolean delete(UUID player) throws IOException {
        return store.delete(name(player));
    }

    public boolean exists(UUID player) throws IOException {
        return store.exists(name(player));
    }

    /** The players that have data, in UUID order. Files of any other name are ignored. */
    public List<UUID> players() throws IOException {
        final List<UUID> out = new ArrayList<>();
        for (String name : store.names()) {
            try {
                final UUID uuid = UUID.fromString(name);
                if (uuid.toString().equals(name)) out.add(uuid);
            } catch (IllegalArgumentException notAPlayer) {
                // some other compound kept in the same directory
            }
        }
        out.sort(null);
        return out;
    }

    /** Copies every player's data into {@code target}, see {@link PumpDataStore#backupTo}. */
    public BackupReport backupTo(Path target) throws IOException {
        return store.backupTo(target);
    }

    public CompletableFuture<CompoundBinaryTag> loadAsync(UUID player) {
        return store.readAsync(name(player));
    }

    public CompletableFuture<Void> saveAsync(UUID player, CompoundBinaryTag data) {
        return store.writeAsync(name(player), data);
    }

    public CompletableFuture<CompoundBinaryTag> updateAsync(
            UUID player, UnaryOperator<CompoundBinaryTag> change) {
        return net.pyrocube.core.internal.pump.concurrent.Async.supply(
                () -> update(player, change));
    }

    public CompletableFuture<Boolean> deleteAsync(UUID player) {
        return store.deleteAsync(name(player));
    }

    public CompletableFuture<BackupReport> backupToAsync(Path target) {
        return store.backupToAsync(target);
    }

    /** Waits for running operations, then releases the lock. Later calls fail. */
    @Override
    public void close() throws IOException {
        store.close();
    }

    private static String name(UUID player) {
        return player.toString();
    }
}
