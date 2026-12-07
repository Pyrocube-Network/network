package net.pyrocube.core.internal.world;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.pyrocube.core.api.world.NbtStore;
import net.pyrocube.core.internal.pump.level.PlayerDataStore;
import net.pyrocube.core.internal.pump.level.PumpDataStore;
import net.pyrocube.core.internal.pump.region.BackupReport;

/** The two {@link NbtStore}s of a world, over the PUMP data files. */
final class Stores {
    private Stores() {}

    /** Lets go of the stores of a world directory; the last world to do so closes them. */
    interface Release {
        void run() throws IOException;
    }

    /** Closes and backs up what a world keeps beside its dimension. */
    interface Closeable extends AutoCloseable {
        BackupReport backupTo(Path target) throws IOException;

        @Override
        void close() throws IOException;
    }

    static final class Players implements NbtStore<UUID>, Closeable {
        private final PlayerDataStore store;

        Players(PlayerDataStore store) {
            this.store = store;
        }

        @Override
        public CompoundBinaryTag load(UUID key) throws IOException {
            return store.load(key);
        }

        @Override
        public void save(UUID key, CompoundBinaryTag data) throws IOException {
            store.save(key, data);
        }

        @Override
        public CompoundBinaryTag update(UUID key, UnaryOperator<CompoundBinaryTag> change)
                throws IOException {
            return store.update(key, change);
        }

        @Override
        public boolean delete(UUID key) throws IOException {
            return store.delete(key);
        }

        @Override
        public boolean exists(UUID key) throws IOException {
            return store.exists(key);
        }

        @Override
        public List<UUID> keys() throws IOException {
            return store.players();
        }

        @Override
        public BackupReport backupTo(Path target) throws IOException {
            return store.backupTo(target);
        }

        @Override
        public void close() throws IOException {
            store.close();
        }
    }

    static final class Named implements NbtStore<String>, Closeable {
        private final PumpDataStore store;

        Named(PumpDataStore store) {
            this.store = store;
        }

        @Override
        public CompoundBinaryTag load(String key) throws IOException {
            return store.read(key);
        }

        @Override
        public void save(String key, CompoundBinaryTag data) throws IOException {
            store.write(key, data);
        }

        @Override
        public CompoundBinaryTag update(String key, UnaryOperator<CompoundBinaryTag> change)
                throws IOException {
            return store.update(key, change);
        }

        @Override
        public boolean delete(String key) throws IOException {
            return store.delete(key);
        }

        @Override
        public boolean exists(String key) throws IOException {
            return store.exists(key);
        }

        @Override
        public List<String> keys() throws IOException {
            return store.names();
        }

        @Override
        public BackupReport backupTo(Path target) throws IOException {
            return store.backupTo(target);
        }

        @Override
        public void close() throws IOException {
            store.close();
        }
    }
}
