package net.pyrocube.core.api.world;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;
import net.kyori.adventure.nbt.CompoundBinaryTag;

/**
 * Durable named compounds of a world: one compound per key. Every {@code save} replaces the
 * previous value atomically (a crash leaves the old or the new one, never half), keeps the previous
 * version as a backup and is checksummed; a damaged value is replaced by its backup when read.
 *
 * <p>Thread safe. Reads never wait for writers. {@link #update} is the read-modify-write that two
 * threads (a quit and an autosave, two plugins) need: it holds the lock of the key for the whole
 * operation, so no change is lost. Different keys never wait for each other.
 *
 * <p>The blocking methods have {@code ...Async} twins that run on their own virtual thread.
 *
 * @param <K> what identifies a compound: a {@link java.util.UUID} for players, a name for data
 */
public interface NbtStore<K> {
    /** The compound of {@code key}, {@code null} if none was saved. */
    CompoundBinaryTag load(K key) throws IOException;

    void save(K key, CompoundBinaryTag data) throws IOException;

    /**
     * Replaces the compound of {@code key} with {@code change} applied to it, an empty compound if
     * there is none, atomically with respect to every other write of that key.
     *
     * @return what was stored
     */
    CompoundBinaryTag update(K key, UnaryOperator<CompoundBinaryTag> change) throws IOException;

    /** Removes the compound and its backup. Returns whether there was one. */
    boolean delete(K key) throws IOException;

    boolean exists(K key) throws IOException;

    /** The keys that have a compound, in a stable order. */
    List<K> keys() throws IOException;

    default CompletableFuture<CompoundBinaryTag> loadAsync(K key) {
        return Async.run(() -> load(key));
    }

    default CompletableFuture<Void> saveAsync(K key, CompoundBinaryTag data) {
        return Async.run(() -> {
            save(key, data);
            return null;
        });
    }

    default CompletableFuture<CompoundBinaryTag> updateAsync(
            K key, UnaryOperator<CompoundBinaryTag> change) {
        return Async.run(() -> update(key, change));
    }

    default CompletableFuture<Boolean> deleteAsync(K key) {
        return Async.run(() -> delete(key));
    }
}
