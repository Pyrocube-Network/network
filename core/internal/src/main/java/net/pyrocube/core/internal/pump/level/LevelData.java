package net.pyrocube.core.internal.pump.level;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import net.kyori.adventure.nbt.BinaryTag;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.StringBinaryTag;

/**
 * The persistent state of one world or dimension, the PUMP counterpart of Anvil's {@code
 * level.dat}: name, seeds, world age, clocks, weather, world border, spawn, the instance's tags and
 * room for anything else.
 *
 * <p>The record is server independent (it only uses {@code adventure-nbt}), {@link
 * net.pyrocube.core.internal.pump.minestom.MinestomLevelMapper} converts it to and from a Minestom
 * instance. Instances are immutable, use {@link #builder()} / {@link #toBuilder()}.
 *
 * <h2>Stored form</h2>
 *
 * A single compound, stored by {@link PumpDataStore} as {@code level.pdat}:
 *
 * <pre>
 * {
 *   DataVersion: int,  LevelName: string,  Seed: long,  HashedSeed: long,
 *   Created: long,  LastPlayed: long,            // epoch milliseconds
 *   WorldAge: long,                              // game ticks
 *   Clocks:  { "&lt;namespace:key&gt;": { Time: long, Rate: float, Paused: byte }, ... },
 *   Weather: { Rain: float, Thunder: float },    // 0..1
 *   Border:  { Diameter: double, CenterX: double, CenterZ: double,
 *              WarningDistance: int, WarningTime: int, TeleportBoundary: int },   // optional
 *   Spawn:   { X: int, Y: int, Z: int, Yaw: float, Pitch: float },                // optional
 *   Tags:    { ... }                             // the instance's tag handler content
 *   ...any other key...                          // {@link #extra()}
 * }
 * </pre>
 *
 * <p>The reader is lenient about types (any numeric tag is accepted where a number is expected) and
 * about missing keys (defaults apply). Every top-level key it does not model, including the ones a
 * future version adds, is kept in {@link #extra()} and written back unchanged, so a rewrite never
 * loses data. Plugins should store their own state in {@code extra} under a {@code "namespace:key"}
 * key to stay clear of the keys above.
 *
 * @param dataVersion Minecraft data version of the server that last wrote the level
 * @param levelName display name, may be empty
 * @param seed world generation seed, informational for the library
 * @param hashedSeed the biome blending seed clients receive (Minestom's {@code
 *     Instance#getHashedSeed})
 * @param createdAt creation time in epoch milliseconds
 * @param lastPlayed time of the last save in epoch milliseconds
 * @param worldAge game ticks since the world was created
 * @param clocks time of each world clock by key, for example {@code minecraft:overworld}
 * @param weather rain and thunder levels
 * @param border the world border, {@code null} if never stored
 * @param spawn the world spawn, {@code null} if never stored
 * @param tags content of the instance's tag handler, never {@code null}
 * @param extra every other top-level key, never {@code null}
 */
public record LevelData(
        int dataVersion,
        String levelName,
        long seed,
        long hashedSeed,
        long createdAt,
        long lastPlayed,
        long worldAge,
        Map<String, Clock> clocks,
        Weather weather,
        Border border,
        Spawn spawn,
        CompoundBinaryTag tags,
        CompoundBinaryTag extra) {

    /** The keys this class models, see the class description. */
    public static final Set<String> MODELED_KEYS =
            Set.of(
                    "DataVersion",
                    "LevelName",
                    "Seed",
                    "HashedSeed",
                    "Created",
                    "LastPlayed",
                    "WorldAge",
                    "Clocks",
                    "Weather",
                    "Border",
                    "Spawn",
                    "Tags");

    /**
     * State of one world clock.
     *
     * @param time ticks
     * @param rate ticks added per game tick, 1 for normal speed, never negative
     * @param paused whether the clock is stopped
     */
    public record Clock(long time, float rate, boolean paused) {
        public Clock {
            if (!(rate >= 0)) throw new IllegalArgumentException("rate must be >= 0: " + rate);
        }
    }

    /**
     * Weather levels.
     *
     * @param rain 0 (dry) to 1
     * @param thunder 0 to 1
     */
    public record Weather(float rain, float thunder) {
        public static final Weather CLEAR = new Weather(0, 0);

        public Weather {
            if (!(rain >= 0 && rain <= 1)) throw new IllegalArgumentException("rain: " + rain);
            if (!(thunder >= 0 && thunder <= 1)) {
                throw new IllegalArgumentException("thunder: " + thunder);
            }
        }
    }

    /**
     * The world border, the fields of Minestom's {@code WorldBorder}.
     *
     * @param diameter size in blocks, 0 or more
     * @param centerX center X
     * @param centerZ center Z
     * @param warningDistance distance at which the screen tint starts
     * @param warningTime seconds of warning before a shrinking border arrives
     * @param teleportBoundary limit of portal travel into this world
     */
    public record Border(
            double diameter,
            double centerX,
            double centerZ,
            int warningDistance,
            int warningTime,
            int teleportBoundary) {
        public Border {
            if (!(diameter >= 0)) throw new IllegalArgumentException("diameter: " + diameter);
            if (Double.isNaN(centerX) || Double.isNaN(centerZ)) {
                throw new IllegalArgumentException("border center is NaN");
            }
        }
    }

    /** The world spawn point. */
    public record Spawn(int x, int y, int z, float yaw, float pitch) {}

    public LevelData {
        Objects.requireNonNull(levelName, "levelName");
        Objects.requireNonNull(weather, "weather");
        tags = tags == null ? CompoundBinaryTag.empty() : tags;
        extra = extra == null ? CompoundBinaryTag.empty() : extra;
        // sorted so equal data always serializes to the same bytes
        clocks = java.util.Collections.unmodifiableMap(new TreeMap<>(clocks));
        for (Map.Entry<String, ? extends BinaryTag> entry : extra) {
            if (MODELED_KEYS.contains(entry.getKey())) {
                throw new IllegalArgumentException(
                        "extra must not use the modeled key '" + entry.getKey() + "'");
            }
        }
    }

    /** A new level with the given data version, created and played now, everything else default. */
    public static LevelData fresh(int dataVersion) {
        final long now = System.currentTimeMillis();
        return builder().dataVersion(dataVersion).createdAt(now).lastPlayed(now).build();
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        final Builder b = new Builder();
        b.dataVersion = dataVersion;
        b.levelName = levelName;
        b.seed = seed;
        b.hashedSeed = hashedSeed;
        b.createdAt = createdAt;
        b.lastPlayed = lastPlayed;
        b.worldAge = worldAge;
        b.clocks.putAll(clocks);
        b.weather = weather;
        b.border = border;
        b.spawn = spawn;
        b.tags = tags;
        b.extra = extra;
        return b;
    }

    // ---------------------------------------------------------------------------------------
    // NBT
    // ---------------------------------------------------------------------------------------

    /** The stored form described in the class documentation. */
    public CompoundBinaryTag toNbt() {
        final CompoundBinaryTag.Builder out = CompoundBinaryTag.builder();
        out.put(extra); // first, so a modeled key can never be shadowed
        out.putInt("DataVersion", dataVersion);
        out.putString("LevelName", levelName);
        out.putLong("Seed", seed);
        out.putLong("HashedSeed", hashedSeed);
        out.putLong("Created", createdAt);
        out.putLong("LastPlayed", lastPlayed);
        out.putLong("WorldAge", worldAge);

        final CompoundBinaryTag.Builder clockTags = CompoundBinaryTag.builder();
        for (Map.Entry<String, Clock> e : clocks.entrySet()) {
            clockTags.put(
                    e.getKey(),
                    CompoundBinaryTag.builder()
                            .putLong("Time", e.getValue().time())
                            .putFloat("Rate", e.getValue().rate())
                            .putByte("Paused", (byte) (e.getValue().paused() ? 1 : 0))
                            .build());
        }
        out.put("Clocks", clockTags.build());
        out.put(
                "Weather",
                CompoundBinaryTag.builder()
                        .putFloat("Rain", weather.rain())
                        .putFloat("Thunder", weather.thunder())
                        .build());
        if (border != null) {
            out.put(
                    "Border",
                    CompoundBinaryTag.builder()
                            .putDouble("Diameter", border.diameter())
                            .putDouble("CenterX", border.centerX())
                            .putDouble("CenterZ", border.centerZ())
                            .putInt("WarningDistance", border.warningDistance())
                            .putInt("WarningTime", border.warningTime())
                            .putInt("TeleportBoundary", border.teleportBoundary())
                            .build());
        }
        if (spawn != null) {
            out.put(
                    "Spawn",
                    CompoundBinaryTag.builder()
                            .putInt("X", spawn.x())
                            .putInt("Y", spawn.y())
                            .putInt("Z", spawn.z())
                            .putFloat("Yaw", spawn.yaw())
                            .putFloat("Pitch", spawn.pitch())
                            .build());
        }
        out.put("Tags", tags);
        return out.build();
    }

    /**
     * Reads the stored form. Missing or ill-typed keys fall back to defaults, values outside their
     * range (rain 3, a NaN border) are dropped or clamped, unknown keys land in {@link #extra()}.
     */
    public static LevelData fromNbt(CompoundBinaryTag tag) {
        final Builder b = builder();
        b.dataVersion = tag.getInt("DataVersion", 0);
        b.levelName = tag.get("LevelName") instanceof StringBinaryTag s ? s.value() : "";
        b.seed = tag.getLong("Seed", 0L);
        b.hashedSeed = tag.getLong("HashedSeed", 0L);
        b.createdAt = tag.getLong("Created", 0L);
        b.lastPlayed = tag.getLong("LastPlayed", 0L);
        b.worldAge = tag.getLong("WorldAge", 0L);

        final CompoundBinaryTag clockTags = tag.getCompound("Clocks");
        for (String key : clockTags.keySet()) {
            if (clockTags.get(key) instanceof CompoundBinaryTag c) {
                final float rate = c.getFloat("Rate", 1f);
                b.clocks.put(
                        key,
                        new Clock(
                                c.getLong("Time", 0L),
                                rate >= 0 ? rate : 1f,
                                c.getByte("Paused", (byte) 0) != 0));
            }
        }
        final CompoundBinaryTag w = tag.getCompound("Weather");
        b.weather =
                new Weather(clamp01(w.getFloat("Rain", 0f)), clamp01(w.getFloat("Thunder", 0f)));

        if (tag.get("Border") instanceof CompoundBinaryTag border) {
            final double diameter = border.getDouble("Diameter", Double.NaN);
            final double cx = border.getDouble("CenterX", 0);
            final double cz = border.getDouble("CenterZ", 0);
            if (diameter >= 0 && !Double.isNaN(cx) && !Double.isNaN(cz)) {
                b.border =
                        new Border(
                                diameter,
                                cx,
                                cz,
                                border.getInt("WarningDistance", 5),
                                border.getInt("WarningTime", 15),
                                border.getInt("TeleportBoundary", 29_999_984));
            }
        }
        if (tag.get("Spawn") instanceof CompoundBinaryTag s) {
            b.spawn =
                    new Spawn(
                            s.getInt("X", 0),
                            s.getInt("Y", 0),
                            s.getInt("Z", 0),
                            s.getFloat("Yaw", 0f),
                            s.getFloat("Pitch", 0f));
        }
        b.tags = tag.getCompound("Tags");

        final CompoundBinaryTag.Builder extra = CompoundBinaryTag.builder();
        for (Map.Entry<String, ? extends BinaryTag> entry : tag) {
            if (!MODELED_KEYS.contains(entry.getKey())) extra.put(entry.getKey(), entry.getValue());
        }
        b.extra = extra.build();
        return b.build();
    }

    private static float clamp01(float v) {
        return v >= 0 ? Math.min(v, 1f) : 0f; // NaN and negatives become 0
    }

    /** Mutable builder of a {@link LevelData}. */
    public static final class Builder {
        private int dataVersion;
        private String levelName = "";
        private long seed;
        private long hashedSeed;
        private long createdAt;
        private long lastPlayed;
        private long worldAge;
        private final Map<String, Clock> clocks = new TreeMap<>();
        private Weather weather = Weather.CLEAR;
        private Border border;
        private Spawn spawn;
        private CompoundBinaryTag tags = CompoundBinaryTag.empty();
        private CompoundBinaryTag extra = CompoundBinaryTag.empty();

        private Builder() {}

        public Builder dataVersion(int v) {
            this.dataVersion = v;
            return this;
        }

        public Builder levelName(String v) {
            this.levelName = Objects.requireNonNull(v);
            return this;
        }

        public Builder seed(long v) {
            this.seed = v;
            return this;
        }

        public Builder hashedSeed(long v) {
            this.hashedSeed = v;
            return this;
        }

        public Builder createdAt(long v) {
            this.createdAt = v;
            return this;
        }

        public Builder lastPlayed(long v) {
            this.lastPlayed = v;
            return this;
        }

        public Builder worldAge(long v) {
            this.worldAge = v;
            return this;
        }

        public Builder clock(String key, Clock v) {
            this.clocks.put(Objects.requireNonNull(key), Objects.requireNonNull(v));
            return this;
        }

        public Builder clocks(Map<String, Clock> v) {
            this.clocks.clear();
            this.clocks.putAll(v);
            return this;
        }

        public Builder weather(Weather v) {
            this.weather = Objects.requireNonNull(v);
            return this;
        }

        public Builder border(Border v) {
            this.border = v;
            return this;
        }

        public Builder spawn(Spawn v) {
            this.spawn = v;
            return this;
        }

        public Builder tags(CompoundBinaryTag v) {
            this.tags = Objects.requireNonNull(v);
            return this;
        }

        public Builder extra(CompoundBinaryTag v) {
            this.extra = Objects.requireNonNull(v);
            return this;
        }

        public LevelData build() {
            return new LevelData(
                    dataVersion,
                    levelName,
                    seed,
                    hashedSeed,
                    createdAt,
                    lastPlayed,
                    worldAge,
                    clocks,
                    weather,
                    border,
                    spawn,
                    tags,
                    extra);
        }
    }
}
