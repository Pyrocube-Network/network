package net.pyrocube.core.internal.pump.minestom;

import java.util.Map;
import java.util.TreeMap;
import net.minestom.server.MinecraftServer;
import net.minestom.server.instance.Clock;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.WorldBorder;
import net.minestom.server.registry.RegistryKey;
import net.minestom.server.world.clock.WorldClock;
import net.pyrocube.core.internal.pump.level.LevelData;

/**
 * Converts between a live Minestom {@link Instance} and the server independent {@link LevelData}.
 *
 * <p>What is persisted, and how it is restored:
 *
 * <ul>
 *   <li><b>World age</b> ({@code Instance#getWorldAge}) and the <b>hashed seed</b>.
 *   <li><b>Every world clock</b> of the instance's registry: time, rate and whether it is paused. A
 *       clock the stored level has but this instance does not register (another dimension type) is
 *       ignored, a clock the instance has but the level lacks keeps its value.
 *   <li><b>Weather</b>, restored without a transition (one tick).
 *   <li><b>World border</b>, the current state: a transition in progress is not resumed, the border
 *       restarts at the size it had when saved.
 *   <li><b>The instance's tags</b> ({@code Instance#tagHandler()}), the same data Minestom's {@code
 *       AnvilLoader} keeps in {@code level.dat}.
 * </ul>
 *
 * <p>The level name, seed, spawn, creation time and {@linkplain LevelData#extra() extra data} are
 * not part of an instance; {@link #capture} carries them over from the previously loaded level so a
 * save never drops them.
 *
 * <p>Both methods may be called from any thread. They read and write the instance's state without
 * stopping its tick, exactly like Minestom's own loader does, so the state saved while the instance
 * is ticking is the one of some instant of that tick.
 */
public final class MinestomLevelMapper {
    private MinestomLevelMapper() {}

    /**
     * The state of {@code instance} now.
     *
     * @param previous the level loaded earlier or {@code null} for a new world; its name, seed,
     *     spawn, creation time and extra data are kept
     */
    public static LevelData capture(Instance instance, LevelData previous) {
        final LevelData base =
                previous != null ? previous : LevelData.fresh(MinecraftServer.DATA_VERSION);

        final Map<String, LevelData.Clock> clocks = new TreeMap<>();
        for (RegistryKey<WorldClock> key : instance.registries().worldClock().keys()) {
            final Clock clock = instance.clock(key);
            clocks.put(
                    key.key().asString(),
                    new LevelData.Clock(clock.time(), clock.rate(), clock.paused()));
        }
        final net.minestom.server.instance.Weather weather = instance.getWeather();
        final WorldBorder border = instance.getWorldBorder();

        return base.toBuilder()
                .dataVersion(MinecraftServer.DATA_VERSION)
                .lastPlayed(System.currentTimeMillis())
                .hashedSeed(instance.getHashedSeed())
                .worldAge(instance.getWorldAge())
                .clocks(clocks)
                .weather(new LevelData.Weather(weather.rainLevel(), weather.thunderLevel()))
                .border(
                        new LevelData.Border(
                                border.diameter(),
                                border.centerX(),
                                border.centerZ(),
                                border.warningDistance(),
                                border.warningTime(),
                                border.dimensionTeleportBoundary()))
                .tags(instance.tagHandler().asCompound())
                .build();
    }

    /** Applies {@code level} to {@code instance}. */
    public static void apply(Instance instance, LevelData level) {
        instance.setHashedSeed(level.hashedSeed());
        instance.setWorldAge(level.worldAge());

        for (Map.Entry<String, LevelData.Clock> entry : level.clocks().entrySet()) {
            final Clock clock;
            try {
                clock = instance.clock(RegistryKey.of(entry.getKey()));
            } catch (RuntimeException notUsable) {
                // not registered here (another dimension type) or not a valid key at all
                continue;
            }
            final LevelData.Clock state = entry.getValue();
            clock.time(state.time());
            clock.rate(state.rate());
            if (state.paused()) clock.pause();
            else clock.resume();
        }

        instance.setWeather(
                new net.minestom.server.instance.Weather(
                        level.weather().rain(), level.weather().thunder()),
                1);

        final LevelData.Border border = level.border();
        if (border != null) {
            instance.setWorldBorder(
                    new WorldBorder(
                            border.diameter(),
                            border.centerX(),
                            border.centerZ(),
                            border.warningDistance(),
                            border.warningTime(),
                            border.teleportBoundary()));
        }
        if (!level.tags().isEmpty()) instance.tagHandler().updateContent(level.tags());
    }
}
