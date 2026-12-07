package net.pyrocube.core.internal.pump.anvil;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.pyrocube.core.internal.pump.PumpCorruptException;
import net.pyrocube.core.internal.pump.level.LevelData;
import net.pyrocube.core.internal.pump.level.PumpDataStore;
import net.pyrocube.core.internal.pump.region.PumpOptions;

/**
 * Converts the world level file between Anvil ({@code level.dat}, gzip NBT) and PUMP ({@code
 * level.pdat}, see {@link PumpDataStore}).
 *
 * <p>The vanilla file is a compound {@code Data} with dozens of fields, most of which a PUMP level
 * has no field for (game rules, difficulty, data packs, player data, version info, ...). So the
 * conversion is lossless in a different way: the whole vanilla {@code Data} compound travels in the
 * {@linkplain LevelData#extra() extra data} of the PUMP level under {@value #ANVIL_KEY}, and
 * converting back starts from it and overwrites the modeled fields.
 *
 * <table>
 *   <caption>Mapping of the modeled fields</caption>
 *   <tr><th>PUMP</th><th>Anvil {@code Data}</th></tr>
 *   <tr><td>dataVersion</td><td>{@code DataVersion}</td></tr>
 *   <tr><td>levelName</td><td>{@code LevelName}</td></tr>
 *   <tr><td>seed</td><td>{@code WorldGenSettings.seed}, else {@code RandomSeed}</td></tr>
 *   <tr><td>lastPlayed</td><td>{@code LastPlayed}</td></tr>
 *   <tr><td>worldAge</td><td>{@code Time}</td></tr>
 *   <tr><td>clock {@code minecraft:overworld}</td><td>{@code DayTime}</td></tr>
 *   <tr><td>weather</td><td>{@code raining}, {@code thundering} (0 or 1)</td></tr>
 *   <tr><td>border</td><td>{@code BorderSize}, {@code BorderCenterX/Z}, {@code
 *       BorderWarningBlocks}, {@code BorderWarningTime}</td></tr>
 *   <tr><td>spawn</td><td>{@code SpawnX/Y/Z}, {@code SpawnAngle}</td></tr>
 * </table>
 *
 * <p>What is not converted: the {@code hashedSeed} and creation time (vanilla has neither), the
 * level's tags, and the files outside {@code level.dat} that newer Minecraft versions split off
 * (weather, game rules and clocks in {@code data/minecraft/*.dat}). A weather that lives only in
 * those files converts as clear. Fields missing from the file get their defaults.
 */
public final class LevelConverter {
    /** Extra data key holding the complete vanilla {@code Data} compound. */
    public static final String ANVIL_KEY = "anvil:level_dat";

    /** Name of the vanilla level file. */
    public static final String LEVEL_DAT = "level.dat";

    /** The NBT version vanilla writes into {@code Data.version}. */
    private static final int ANVIL_LEVEL_VERSION = 19133;

    private static final String OVERWORLD_CLOCK = "minecraft:overworld";
    private static final int DEFAULT_TELEPORT_BOUNDARY = 29_999_984;

    private LevelConverter() {}

    // ---------------------------------------------------------------------------------------
    // In memory
    // ---------------------------------------------------------------------------------------

    /**
     * @param root the root compound of a {@code level.dat}
     * @throws PumpCorruptException if it has no {@code Data} compound
     */
    public static LevelData toPump(CompoundBinaryTag root) throws PumpCorruptException {
        if (!(root.get("Data") instanceof CompoundBinaryTag data)) {
            throw new PumpCorruptException("level.dat has no Data compound");
        }
        final LevelData.Builder level =
                LevelData.builder()
                        .dataVersion(data.getInt("DataVersion", 0))
                        .levelName(data.getString("LevelName", ""))
                        .lastPlayed(data.getLong("LastPlayed", 0L))
                        .worldAge(data.getLong("Time", 0L))
                        .extra(CompoundBinaryTag.builder().put(ANVIL_KEY, data).build());

        final CompoundBinaryTag settings = data.getCompound("WorldGenSettings");
        level.seed(
                settings.keySet().contains("seed")
                        ? settings.getLong("seed")
                        : data.getLong("RandomSeed", 0L));

        if (data.keySet().contains("DayTime")) {
            level.clock(OVERWORLD_CLOCK, new LevelData.Clock(data.getLong("DayTime"), 1f, false));
        }
        level.weather(
                new LevelData.Weather(
                        data.getBoolean("raining", false) ? 1f : 0f,
                        data.getBoolean("thundering", false) ? 1f : 0f));

        if (data.keySet().contains("BorderSize") && data.getDouble("BorderSize") >= 0) {
            level.border(
                    new LevelData.Border(
                            data.getDouble("BorderSize"),
                            data.getDouble("BorderCenterX", 0),
                            data.getDouble("BorderCenterZ", 0),
                            (int) data.getDouble("BorderWarningBlocks", 5),
                            (int) data.getDouble("BorderWarningTime", 15),
                            DEFAULT_TELEPORT_BOUNDARY));
        }
        if (data.keySet().contains("SpawnX")) {
            level.spawn(
                    new LevelData.Spawn(
                            data.getInt("SpawnX"),
                            data.getInt("SpawnY", 0),
                            data.getInt("SpawnZ", 0),
                            data.getFloat("SpawnAngle", 0f),
                            0f));
        }
        return level.build();
    }

    /**
     * @return the root compound of a {@code level.dat}: the {@code Data} kept from the original
     *     file, if the level came from one, with every modeled field overwritten
     */
    public static CompoundBinaryTag toAnvil(LevelData level) {
        final CompoundBinaryTag original = level.extra().getCompound(ANVIL_KEY);
        final CompoundBinaryTag.Builder data = CompoundBinaryTag.builder().put(original);

        if (!original.keySet().contains("version")) data.putInt("version", ANVIL_LEVEL_VERSION);
        data.putInt("DataVersion", level.dataVersion());
        data.putString("LevelName", level.levelName());
        data.putLong("LastPlayed", level.lastPlayed());
        data.putLong("Time", level.worldAge());
        final LevelData.Clock overworld = level.clocks().get(OVERWORLD_CLOCK);
        if (overworld != null) data.putLong("DayTime", overworld.time());
        data.putBoolean("raining", level.weather().rain() > 0);
        data.putBoolean("thundering", level.weather().thunder() > 0);

        if (original.get("WorldGenSettings") instanceof CompoundBinaryTag settings) {
            data.put(
                    "WorldGenSettings",
                    CompoundBinaryTag.builder()
                            .put(settings)
                            .putLong("seed", level.seed())
                            .build());
        } else {
            data.putLong("RandomSeed", level.seed());
        }
        final LevelData.Border border = level.border();
        if (border != null) {
            data.putDouble("BorderSize", border.diameter());
            data.putDouble("BorderCenterX", border.centerX());
            data.putDouble("BorderCenterZ", border.centerZ());
            data.putDouble("BorderWarningBlocks", border.warningDistance());
            data.putDouble("BorderWarningTime", border.warningTime());
        }
        final LevelData.Spawn spawn = level.spawn();
        if (spawn != null) {
            data.putInt("SpawnX", spawn.x());
            data.putInt("SpawnY", spawn.y());
            data.putInt("SpawnZ", spawn.z());
            data.putFloat("SpawnAngle", spawn.yaw());
        }
        return CompoundBinaryTag.builder().put("Data", data.build()).build();
    }

    // ---------------------------------------------------------------------------------------
    // Files
    // ---------------------------------------------------------------------------------------

    /**
     * Converts {@code <anvilWorld>/level.dat} to {@code <pumpWorld>/level.pdat}.
     *
     * @return {@code false} if there is no {@code level.dat}, nothing was written then
     */
    public static boolean anvilToPump(Path anvilWorld, Path pumpWorld, PumpOptions options)
            throws IOException {
        final Path file = anvilWorld.resolve(LEVEL_DAT);
        if (!Files.isRegularFile(file)) return false;
        final CompoundBinaryTag root =
                BinaryTagIO.reader().read(file, BinaryTagIO.Compression.GZIP);
        try (PumpDataStore store = PumpDataStore.open(pumpWorld, options.withReadOnly(false))) {
            store.writeLevel(toPump(root));
        }
        return true;
    }

    /**
     * Converts {@code <pumpWorld>/level.pdat} to {@code <anvilWorld>/level.dat}, replacing it
     * atomically.
     *
     * @return {@code false} if there is no level, nothing was written then
     */
    public static boolean pumpToAnvil(Path pumpWorld, Path anvilWorld, PumpOptions options)
            throws IOException {
        final LevelData level;
        try (PumpDataStore store = PumpDataStore.open(pumpWorld, options.withReadOnly(true))) {
            level = store.readLevel();
        }
        if (level == null) return false;
        Files.createDirectories(anvilWorld);
        final Path target = anvilWorld.resolve(LEVEL_DAT);
        final Path temp = anvilWorld.resolve(LEVEL_DAT + "_new");
        BinaryTagIO.writer().write(toAnvil(level), temp, BinaryTagIO.Compression.GZIP);
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
    }
}
