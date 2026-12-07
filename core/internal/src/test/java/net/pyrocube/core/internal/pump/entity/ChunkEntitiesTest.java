package net.pyrocube.core.internal.pump.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.IntBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.pyrocube.core.internal.pump.PumpLimitException;
import org.junit.jupiter.api.Test;

class ChunkEntitiesTest {
    private static CompoundBinaryTag entity(String id) {
        return CompoundBinaryTag.builder().putString("id", id).build();
    }

    @Test
    void readMergesBothListsLiveFirst() throws Exception {
        final CompoundBinaryTag custom =
                CompoundBinaryTag.builder()
                        .put(ChunkEntities.PENDING_KEY, ChunkEntities.list(List.of(entity("p:1"))))
                        .put(
                                ChunkEntities.KEY,
                                ChunkEntities.list(List.of(entity("l:1"), entity("l:2"))))
                        .build();
        assertEquals(
                List.of("l:1", "l:2", "p:1"),
                ChunkEntities.read(custom).stream().map(t -> t.getString("id")).toList());
    }

    @Test
    void readOfNothingIsEmptyAndNonCompoundsAreSkipped() throws Exception {
        assertEquals(List.of(), ChunkEntities.read(CompoundBinaryTag.empty()));
        final CompoundBinaryTag oddList =
                CompoundBinaryTag.builder()
                        .put(
                                ChunkEntities.KEY,
                                ListBinaryTag.listBinaryTag(
                                        BinaryTagTypes.INT, List.of(IntBinaryTag.intBinaryTag(1))))
                        .putInt(ChunkEntities.PENDING_KEY, 5)
                        .build();
        assertEquals(List.of(), ChunkEntities.read(oddList));
    }

    @Test
    void writeReplacesBothKeysAndKeepsEverythingElse() throws Exception {
        final CompoundBinaryTag before =
                CompoundBinaryTag.builder()
                        .putString("plugin:data", "kept")
                        .put(ChunkEntities.KEY, ChunkEntities.list(List.of(entity("stale:1"))))
                        .put(ChunkEntities.PENDING_KEY, ChunkEntities.list(List.of(entity("stale:2"))))
                        .build();
        final CompoundBinaryTag after =
                ChunkEntities.write(before, List.of(entity("live:1")), List.of(entity("wait:1")));
        assertEquals("kept", after.getString("plugin:data"));
        assertEquals(
                List.of("live:1", "wait:1"),
                ChunkEntities.read(after).stream().map(t -> t.getString("id")).toList());
    }

    @Test
    void emptyListsAreOmittedNotWrittenEmpty() throws Exception {
        final CompoundBinaryTag after =
                ChunkEntities.write(CompoundBinaryTag.empty(), List.of(), List.of());
        assertNull(after.get(ChunkEntities.KEY));
        assertNull(after.get(ChunkEntities.PENDING_KEY));
        assertEquals(CompoundBinaryTag.empty(), ChunkEntities.strip(after));
    }

    @Test
    void theLimitAppliesToBothListsTogether() {
        final List<CompoundBinaryTag> half = new ArrayList<>();
        for (int i = 0; i < ChunkEntities.MAX_ENTITIES / 2 + 1; i++) half.add(entity("a:b"));
        assertThrows(
                PumpLimitException.class,
                () -> ChunkEntities.write(CompoundBinaryTag.empty(), half, half));

        final CompoundBinaryTag stored =
                CompoundBinaryTag.builder()
                        .put(ChunkEntities.KEY, ChunkEntities.list(half))
                        .put(ChunkEntities.PENDING_KEY, ChunkEntities.list(half))
                        .build();
        assertThrows(PumpLimitException.class, () -> ChunkEntities.read(stored));
    }
}
