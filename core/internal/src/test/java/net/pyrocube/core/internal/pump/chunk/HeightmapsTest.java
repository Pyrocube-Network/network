package net.pyrocube.core.internal.pump.chunk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Random;
import net.pyrocube.core.internal.pump.TestChunks;
import org.junit.jupiter.api.Test;

class HeightmapsTest {
    @Test
    void roundTrip() {
        final Random r = new Random(1);
        for (int i = 0; i < 200; i++) {
            final short[] v = new short[256];
            for (int j = 0; j < 256; j++) v[j] = (short) r.nextInt(512);
            assertArrayEquals(v, Heightmaps.unpack(Heightmaps.pack(v)));
        }
    }

    /** Seven 9 bit values per word, lowest bits first, bit 63 clear, 37 words (§5.2). */
    @Test
    void layoutIsMinecraftsSevenValuesPerWord() {
        final short[] v = new short[256];
        v[0] = 0x1FF;
        v[6] = 0x155; // last value of word 0: bits 54..62
        v[7] = 0x0AA; // first value of word 1, does NOT straddle
        final long[] w = Heightmaps.pack(v);
        assertEquals(37, w.length);
        assertEquals(0x1FFL | (0x155L << 54), w[0]);
        assertEquals(0x0AAL, w[1]);
    }

    @Test
    void lastWordHoldsTheFinalFourValues() {
        final short[] v = new short[256];
        v[252] = 1;
        v[255] = 0x1FF; // 255 = 36 * 7 + 3: the fourth value of word 36, bits 27..35
        final long[] w = Heightmaps.pack(v);
        assertEquals(1L | (0x1FFL << 27), w[36]);
        for (int i = 0; i < 36; i++) assertEquals(0L, w[i]);
    }

    @Test
    void bit63OfEveryWordStaysClearAndIsIgnoredOnRead() {
        final short[] v = TestChunks.heights(new Random(9), 200);
        final long[] w = Heightmaps.pack(v);
        for (long word : w) assertEquals(0L, word >>> 63);
        final long[] dirty = w.clone();
        for (int i = 0; i < dirty.length; i++) dirty[i] |= Long.MIN_VALUE;
        assertArrayEquals(v, Heightmaps.unpack(dirty));
    }

    @Test
    void rejectsOutOfRange() {
        final short[] v = new short[256];
        v[3] = 512;
        assertThrows(IllegalArgumentException.class, () -> Heightmaps.pack(v));
    }

    @Test
    void rejectsWrongLengths() {
        assertThrows(IllegalArgumentException.class, () -> Heightmaps.pack(new short[255]));
        assertThrows(IllegalArgumentException.class, () -> Heightmaps.unpack(new long[36]));
    }

    /** The words of an Anvil {@code Heightmaps} array are valid PUMP words: that is the point. */
    @Test
    void pumpWordsAreTheAnvilWordsForNineBits() {
        final short[] v = TestChunks.heights(new Random(3), 200);
        final long[] anvil = Heightmaps.packVanilla(v, 9);
        assertEquals(37, anvil.length);
        assertArrayEquals(anvil, Heightmaps.pack(v));
        assertArrayEquals(v, Heightmaps.unpack(anvil));
    }

    @Test
    void narrowerVanillaWidthsRoundTrip() {
        final short[] v = new short[256];
        for (int i = 0; i < v.length; i++) v[i] = (short) (i % 129);
        assertArrayEquals(v, Heightmaps.unpackVanilla(Heightmaps.packVanilla(v, 8), 8));
    }
}
