package net.pyrocube.core.internal.pump.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.nbt.BinaryTagIO;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.DoubleBinaryTag;
import net.kyori.adventure.nbt.IntArrayBinaryTag;
import net.kyori.adventure.nbt.IntBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.kyori.adventure.nbt.StringBinaryTag;
import net.pyrocube.core.internal.pump.PumpCorruptException;
import org.junit.jupiter.api.Test;

class PumpEntityTest {
    private static final UUID UUID_1 = UUID.fromString("01234567-89ab-cdef-fedc-ba9876543210");

    private static PumpEntity banker() {
        return new PumpEntity(
                "pyrocube:banker",
                UUID_1,
                -12.5,
                64,
                300.25,
                90f,
                -15f,
                CompoundBinaryTag.builder().putString("owner", "ana").build(),
                CompoundBinaryTag.builder().putInt("gold", 42).build());
    }

    @Test
    void roundTripsThroughItsCompound() throws Exception {
        assertEquals(banker(), PumpEntity.fromNbt(banker().toNbt()));
    }

    @Test
    void storedFormUsesTheVanillaTypesAndKeyNames() {
        final CompoundBinaryTag nbt = banker().toNbt();
        assertEquals("pyrocube:banker", nbt.getString("id"));
        // UUID: the 128 bits as 4 ints, most significant first, as vanilla stores them
        assertEquals(
                List.of(0x01234567, 0x89abcdef, 0xfedcba98, 0x76543210),
                java.util.Arrays.stream(nbt.getIntArray("UUID")).boxed().toList());
        final ListBinaryTag pos = nbt.getList("Pos");
        assertEquals(BinaryTagTypes.DOUBLE, pos.elementType());
        assertEquals(List.of(-12.5, 64.0, 300.25), List.of(pos.getDouble(0), pos.getDouble(1), pos.getDouble(2)));
        final ListBinaryTag rotation = nbt.getList("Rotation");
        assertEquals(BinaryTagTypes.FLOAT, rotation.elementType());
        assertEquals(90f, rotation.getFloat(0));
        assertEquals(-15f, rotation.getFloat(1));
        assertEquals("ana", nbt.getCompound("pump:tags").getString("owner"));
        assertEquals(42, nbt.getCompound("pump:data").getInt("gold"));
    }

    private static final String ENTITY_HEX =
            "0A 08 00 02 69 64 00 0F 70 79 72 6F 63 75 62 65 3A 62 61 6E 6B 65 72 0B 00 04 55 55 49 44"
                    + " 00 00 00 04 01 23 45 67 89 AB CD EF FE DC BA 98 76 54 32 10 0A 00 09 70 75 6D 70"
                    + " 3A 64 61 74 61 03 00 04 67 6F 6C 64 00 00 00 2A 00 09 00 03 50 6F 73 06 00 00 00"
                    + " 03 C0 29 00 00 00 00 00 00 40 50 00 00 00 00 00 00 40 72 C4 00 00 00 00 00 09 00"
                    + " 08 52 6F 74 61 74 69 6F 6E 05 00 00 00 02 42 B4 00 00 C1 70 00 00 00";

    private static String hex(CompoundBinaryTag tag) throws Exception {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutput out = new DataOutputStream(bytes);
        BinaryTagIO.writer().writeNameless(tag, out);
        final StringBuilder sb = new StringBuilder();
        for (byte b : bytes.toByteArray()) sb.append(sb.length() == 0 ? "" : " ").append(String.format("%02X", b));
        return sb.toString();
    }

    /** The bytes printed in FORMAT.md §4.5: if this fails, the documentation needs the same change. */
    @Test
    void documentedExampleBytes() throws Exception {
        final PumpEntity banker =
                new PumpEntity(
                        "pyrocube:banker",
                        UUID_1,
                        -12.5,
                        64,
                        300.25,
                        90f,
                        -15f,
                        null,
                        CompoundBinaryTag.builder().putInt("gold", 42).build());
        assertEquals(ENTITY_HEX, hex(banker.toNbt()));
        assertEquals(134, ENTITY_HEX.split(" ").length);

        final String custom = hex(ChunkEntities.write(CompoundBinaryTag.empty(), List.of(banker.toNbt()), List.of()));
        assertEquals(156, custom.split(" ").length);
        assertEquals(
                "0A 09 00 0D 70 75 6D 70 3A 65 6E 74 69 74 69 65 73 0A 00 00 00 01 "
                        + ENTITY_HEX.substring("0A ".length()) + " 00",
                custom);
    }

    @Test
    void emptyTagsAndDataAreNotStored() {
        final CompoundBinaryTag nbt =
                new PumpEntity("a:b", UUID_1, 0, 0, 0, 0, 0, null, null).toNbt();
        assertNull(nbt.get("pump:tags"));
        assertNull(nbt.get("pump:data"));
    }

    @Test
    void missingRotationDefaultsToZeroAndNumbersOfAnyWidthAreAccepted() throws Exception {
        final CompoundBinaryTag minimal =
                CompoundBinaryTag.builder()
                        .putString("id", "a:b")
                        .put("UUID", IntArrayBinaryTag.intArrayBinaryTag(0, 1, 0, 2))
                        .put(
                                "Pos",
                                ListBinaryTag.listBinaryTag(
                                        BinaryTagTypes.INT,
                                        List.of(
                                                IntBinaryTag.intBinaryTag(1),
                                                IntBinaryTag.intBinaryTag(2),
                                                IntBinaryTag.intBinaryTag(3))))
                        .build();
        final PumpEntity entity = PumpEntity.fromNbt(minimal);
        assertEquals(1.0, entity.x());
        assertEquals(3.0, entity.z());
        assertEquals(0f, entity.yaw());
        assertTrue(entity.tags().isEmpty());
        assertTrue(entity.data().isEmpty());
    }

    @Test
    void keysItDoesNotKnowAreIgnored() throws Exception {
        final CompoundBinaryTag future =
                banker().toNbt().putString("from_a_newer_writer", "x");
        assertEquals(banker(), PumpEntity.fromNbt(future));
    }

    @Test
    void malformedCompoundsAreCorruption() {
        final CompoundBinaryTag good = banker().toNbt();
        assertThrows(PumpCorruptException.class, () -> PumpEntity.fromNbt(good.remove("id")));
        assertThrows(
                PumpCorruptException.class,
                () -> PumpEntity.fromNbt(good.put("id", IntBinaryTag.intBinaryTag(1))));
        assertThrows(PumpCorruptException.class, () -> PumpEntity.fromNbt(good.remove("UUID")));
        assertThrows(
                PumpCorruptException.class,
                () ->
                        PumpEntity.fromNbt(
                                good.put("UUID", IntArrayBinaryTag.intArrayBinaryTag(1, 2, 3))));
        assertThrows(PumpCorruptException.class, () -> PumpEntity.fromNbt(good.remove("Pos")));
        assertThrows(
                PumpCorruptException.class,
                () ->
                        PumpEntity.fromNbt(
                                good.put(
                                        "Pos",
                                        ListBinaryTag.listBinaryTag(
                                                BinaryTagTypes.DOUBLE,
                                                List.of(DoubleBinaryTag.doubleBinaryTag(1))))));
        assertThrows(
                PumpCorruptException.class,
                () ->
                        PumpEntity.fromNbt(
                                good.put(
                                        "Pos",
                                        ListBinaryTag.listBinaryTag(
                                                BinaryTagTypes.STRING,
                                                List.of(
                                                        StringBinaryTag.stringBinaryTag("a"),
                                                        StringBinaryTag.stringBinaryTag("b"),
                                                        StringBinaryTag.stringBinaryTag("c"))))));
    }

    @Test
    void invalidValuesAreRejectedAtConstructionAndAsCorruptionWhenRead() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new PumpEntity("NOT A KEY", UUID_1, 0, 0, 0, 0, 0, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new PumpEntity("a:b", UUID_1, Double.NaN, 0, 0, 0, 0, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new PumpEntity("a:b", UUID_1, 0, 0, 0, Float.POSITIVE_INFINITY, 0, null, null));
        final CompoundBinaryTag nan =
                banker()
                        .toNbt()
                        .put(
                                "Pos",
                                ListBinaryTag.listBinaryTag(
                                        BinaryTagTypes.DOUBLE,
                                        List.of(
                                                DoubleBinaryTag.doubleBinaryTag(Double.NaN),
                                                DoubleBinaryTag.doubleBinaryTag(0),
                                                DoubleBinaryTag.doubleBinaryTag(0))));
        assertThrows(PumpCorruptException.class, () -> PumpEntity.fromNbt(nan));
    }

    @Test
    void uuidOfIsNullForAnythingButFourInts() {
        assertEquals(UUID_1, PumpEntity.uuidOf(banker().toNbt()));
        assertNull(PumpEntity.uuidOf(CompoundBinaryTag.empty()));
        assertNull(
                PumpEntity.uuidOf(
                        CompoundBinaryTag.builder()
                                .put("UUID", IntArrayBinaryTag.intArrayBinaryTag(1, 2))
                                .build()));
    }
}
