package net.pyrocube.core.api.world;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minestom.server.registry.RegistryKey;
import net.minestom.server.world.DimensionType;

/**
 * How a {@link World} is opened. Everything but the directory and the dimension has a default that
 * suits a live server.
 *
 * <pre>{@code
 * WorldConfig config = WorldConfig.builder(Path.of("world"), DimensionType.OVERWORLD)
 *         .autosave(Duration.ofMinutes(2))
 *         .entity(new BankerCodec())
 *         .build();
 * }</pre>
 *
 * @param directory the world directory; the dimension is stored in {@code
 *     <directory>/dimensions/<namespace>/<value>}
 * @param dimension the dimension of the instance
 * @param compressionLevel Zstandard level, higher is smaller and slower, {@code null} for the
 *     default
 * @param parallelism threads used to compress and decode, {@code null} for the processor count
 * @param readOnly never write, never create files, never take the world's lock
 * @param saveOnUnload save a chunk when Minestom unloads it, so nothing that happened since the
 *     last save is lost with it, entities included. Default {@code true}
 * @param skipUnchanged leave out of a save the chunks that are what is stored already. Default
 *     {@code true}; the {@code LastUpdate} of a chunk is then the world age of the last save that
 *     changed it
 * @param onDamagedChunk what to do with a chunk that fails its checks
 * @param onOtherVersion what to do with a chunk written for another Minecraft version when there is
 *     no {@code migrationTable}
 * @param entities the codecs of the entities to keep
 * @param migrationTable a table of the ids of the Minecraft version the world was written with (see
 *     {@link Worlds#writeStateTable}), chunks of that version are upgraded while they load; {@code
 *     null} for none
 * @param unknownBlocks what a block that no longer exists becomes when migrating
 * @param autosave how often to save everything, {@code null} for never
 */
public record WorldConfig(
        Path directory,
        RegistryKey<DimensionType> dimension,
        Integer compressionLevel,
        Integer parallelism,
        boolean readOnly,
        boolean saveOnUnload,
        boolean skipUnchanged,
        OnDamagedChunk onDamagedChunk,
        OnOtherVersion onOtherVersion,
        List<EntityCodec> entities,
        Path migrationTable,
        UnknownBlocks unknownBlocks,
        Duration autosave) {

    /** What to do with a chunk that fails its checks (checksum, structure, limits). */
    public enum OnDamagedChunk {
        /** Report it and let the generator create the chunk again (the damaged bytes are kept). */
        REGENERATE,
        /** Fail the load, keep everything as it is for recovery. */
        FAIL
    }

    /** What to do with a chunk written for another Minecraft data version. */
    public enum OnOtherVersion {
        /** Fail the load: the ids in the chunk may mean other blocks now. */
        REJECT,
        /** Load it as it is. */
        ACCEPT
    }

    /** What a block that does not exist in this Minecraft version becomes when migrating. */
    public enum UnknownBlocks {
        /** Fail the chunk. */
        FAIL,
        /** Air. */
        AIR
    }

    public WorldConfig {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(onDamagedChunk, "onDamagedChunk");
        Objects.requireNonNull(onOtherVersion, "onOtherVersion");
        Objects.requireNonNull(unknownBlocks, "unknownBlocks");
        if (parallelism != null && parallelism < 1) {
            throw new IllegalArgumentException("parallelism must be at least 1");
        }
        if (autosave != null && (autosave.isNegative() || autosave.isZero())) {
            throw new IllegalArgumentException("autosave must be positive, or null for never");
        }
        entities = List.copyOf(entities);
    }

    public static Builder builder(Path directory, RegistryKey<DimensionType> dimension) {
        return new Builder(directory, dimension);
    }

    /** A config with every default. */
    public static WorldConfig of(Path directory, RegistryKey<DimensionType> dimension) {
        return builder(directory, dimension).build();
    }

    public static final class Builder {
        private final Path directory;
        private final RegistryKey<DimensionType> dimension;
        private Integer compressionLevel;
        private Integer parallelism;
        private boolean readOnly;
        private boolean saveOnUnload = true;
        private boolean skipUnchanged = true;
        private OnDamagedChunk onDamagedChunk = OnDamagedChunk.REGENERATE;
        private OnOtherVersion onOtherVersion = OnOtherVersion.REJECT;
        private final List<EntityCodec> entities = new ArrayList<>();
        private Path migrationTable;
        private UnknownBlocks unknownBlocks = UnknownBlocks.FAIL;
        private Duration autosave = Duration.ofMinutes(5);

        private Builder(Path directory, RegistryKey<DimensionType> dimension) {
            this.directory = directory;
            this.dimension = dimension;
        }

        public Builder compressionLevel(int level) {
            this.compressionLevel = level;
            return this;
        }

        public Builder parallelism(int threads) {
            this.parallelism = threads;
            return this;
        }

        public Builder readOnly(boolean value) {
            this.readOnly = value;
            return this;
        }

        public Builder saveOnUnload(boolean value) {
            this.saveOnUnload = value;
            return this;
        }

        public Builder skipUnchanged(boolean value) {
            this.skipUnchanged = value;
            return this;
        }

        public Builder onDamagedChunk(OnDamagedChunk value) {
            this.onDamagedChunk = value;
            return this;
        }

        public Builder onOtherVersion(OnOtherVersion value) {
            this.onOtherVersion = value;
            return this;
        }

        /**
         * Keeps the entities {@code codec} handles. Codecs are tried in the order they were added.
         */
        public Builder entity(EntityCodec codec) {
            this.entities.add(Objects.requireNonNull(codec, "codec"));
            return this;
        }

        /** Upgrades chunks written with the ids described by {@code table} while they load. */
        public Builder migrateFrom(Path table, UnknownBlocks unknown) {
            this.migrationTable = Objects.requireNonNull(table, "table");
            this.unknownBlocks = unknown;
            return this;
        }

        /** How often everything is saved; a world saves on unload and on close anyway. */
        public Builder autosave(Duration interval) {
            this.autosave = interval;
            return this;
        }

        public Builder noAutosave() {
            this.autosave = null;
            return this;
        }

        public WorldConfig build() {
            return new WorldConfig(
                    directory,
                    dimension,
                    compressionLevel,
                    parallelism,
                    readOnly,
                    saveOnUnload,
                    skipUnchanged,
                    onDamagedChunk,
                    onOtherVersion,
                    entities,
                    migrationTable,
                    unknownBlocks,
                    autosave);
        }
    }
}
