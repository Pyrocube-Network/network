package net.pyrocube.core.internal.pump.level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.kyori.adventure.nbt.StringBinaryTag;
import org.junit.jupiter.api.Test;

class LevelDataTest {
    static LevelData sample() {
        return LevelData.builder()
                .dataVersion(4000)
                .levelName("Lobby")
                .seed(-1234567890123L)
                .hashedSeed(42L)
                .createdAt(1_700_000_000_000L)
                .lastPlayed(1_700_000_500_000L)
                .worldAge(987_654L)
                .clock("minecraft:overworld", new LevelData.Clock(6000L, 1f, false))
                .clock("minecraft:the_end", new LevelData.Clock(18000L, 0.5f, true))
                .weather(new LevelData.Weather(0.25f, 1f))
                .border(new LevelData.Border(512.5, 10.5, -20.25, 7, 20, 1000))
                .spawn(new LevelData.Spawn(4, 70, -9, 90f, -15f))
                .tags(CompoundBinaryTag.builder().putString("owner", "pyrocube").build())
                .extra(
                        CompoundBinaryTag.builder()
                                .putInt("plugin:answer", 42)
                                .put(
                                        "plugin:list",
                                        ListBinaryTag.listBinaryTag(
                                                net.kyori.adventure.nbt.BinaryTagTypes.STRING,
                                                java.util.List.of(StringBinaryTag.stringBinaryTag("a"))))
                                .build())
                .build();
    }

    @Test
    void roundTripsThroughNbt() {
        final LevelData level = sample();
        assertEquals(level, LevelData.fromNbt(level.toNbt()));
    }

    @Test
    void roundTripOfTheDefaultLevel() {
        final LevelData level = LevelData.builder().build();
        assertEquals(level, LevelData.fromNbt(level.toNbt()));
        assertNull(LevelData.fromNbt(level.toNbt()).border());
        assertNull(LevelData.fromNbt(level.toNbt()).spawn());
    }

    @Test
    void unknownKeysSurviveARewrite() {
        // a file written by a newer version with a key this version does not model
        final CompoundBinaryTag future =
                sample().toNbt().put("FutureThing", CompoundBinaryTag.builder().putInt("v", 7).build());
        final LevelData read = LevelData.fromNbt(future);
        assertEquals(CompoundBinaryTag.builder().putInt("v", 7).build(), read.extra().get("FutureThing"));
        assertEquals(future, read.toNbt());
    }

    @Test
    void modeledKeysCannotBeSmuggledInThroughExtra() {
        final CompoundBinaryTag extra = CompoundBinaryTag.builder().putLong("Seed", 1).build();
        assertThrows(IllegalArgumentException.class, () -> sample().toBuilder().extra(extra).build());
    }

    @Test
    void readingIsLenientAboutMissingAndIllTypedKeys() {
        final CompoundBinaryTag odd =
                CompoundBinaryTag.builder()
                        .putString("DataVersion", "not a number")
                        .putInt("LevelName", 5)
                        .put(
                                "Weather",
                                CompoundBinaryTag.builder()
                                        .putFloat("Rain", 3f) // above the range
                                        .putFloat("Thunder", Float.NaN)
                                        .build())
                        .put(
                                "Border",
                                CompoundBinaryTag.builder().putDouble("Diameter", -1).build())
                        .put(
                                "Clocks",
                                CompoundBinaryTag.builder()
                                        .putString("minecraft:overworld", "nope")
                                        .put(
                                                "minecraft:the_end",
                                                CompoundBinaryTag.builder()
                                                        .putFloat("Rate", -4f)
                                                        .build())
                                        .build())
                        .build();
        final LevelData level = LevelData.fromNbt(odd);
        assertEquals(0, level.dataVersion());
        assertEquals("", level.levelName());
        assertEquals(new LevelData.Weather(1f, 0f), level.weather(), "clamped, NaN becomes 0");
        assertNull(level.border(), "a negative diameter is dropped");
        assertEquals(
                Map.of("minecraft:the_end", new LevelData.Clock(0L, 1f, false)),
                level.clocks(),
                "the ill-typed clock is skipped and a negative rate falls back to 1");
    }

    @Test
    void valueObjectsRejectNonsense() {
        assertThrows(IllegalArgumentException.class, () -> new LevelData.Weather(2f, 0f));
        assertThrows(IllegalArgumentException.class, () -> new LevelData.Weather(0f, -0.1f));
        assertThrows(IllegalArgumentException.class, () -> new LevelData.Weather(Float.NaN, 0f));
        assertThrows(IllegalArgumentException.class, () -> new LevelData.Clock(0, -1f, false));
        assertThrows(
                IllegalArgumentException.class, () -> new LevelData.Border(-5, 0, 0, 0, 0, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new LevelData.Border(5, Double.NaN, 0, 0, 0, 0));
    }

    @Test
    void equalLevelsSerializeToTheSameNbtWhateverTheClockInsertionOrder() {
        final LevelData a =
                LevelData.builder()
                        .clock("b:z", new LevelData.Clock(1, 1, false))
                        .clock("a:y", new LevelData.Clock(2, 1, false))
                        .build();
        final LevelData b =
                LevelData.builder()
                        .clock("a:y", new LevelData.Clock(2, 1, false))
                        .clock("b:z", new LevelData.Clock(1, 1, false))
                        .build();
        assertEquals(a, b);
        assertEquals(a.toNbt(), b.toNbt());
    }

    @Test
    void toBuilderCopiesEverything() {
        final LevelData level = sample();
        assertEquals(level, level.toBuilder().build());
    }
}
