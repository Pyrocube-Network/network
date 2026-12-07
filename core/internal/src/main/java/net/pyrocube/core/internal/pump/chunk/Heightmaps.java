package net.pyrocube.core.internal.pump.chunk;

import static net.pyrocube.core.internal.pump.PumpFormat.HEIGHTMAP_BITS;
import static net.pyrocube.core.internal.pump.PumpFormat.HEIGHTMAP_ENTRIES;
import static net.pyrocube.core.internal.pump.PumpFormat.HEIGHTMAP_MAX_VALUE;
import static net.pyrocube.core.internal.pump.PumpFormat.HEIGHTMAP_WORDS;

/**
 * Bit packing of heightmaps.
 *
 * <p>A heightmap holds 256 columns, element {@code x + z * 16}, each a 9 bit value (§5.2). The
 * value is the height of the highest matching block relative to the bottom of the world plus one,
 * the same convention as Minecraft's {@code Heightmaps} NBT.
 *
 * <p><b>Layout.</b> A serialized heightmap is 37 {@code i64} words in <em>Minecraft's own
 * layout</em>: seven 9 bit values per word, the lowest bits first, bit 63 of every word unused and
 * zero, no value straddling two words. 36 full words hold 252 values and the 37th holds the last
 * four, which is why the specification asks for exactly 37 words "for direct parity with
 * Minecraft's heightmap structures". This is also what the reference implementation (Pumpkin)
 * writes, so the words of an Anvil chunk's {@code Heightmaps} compound are copied verbatim.
 *
 * <p>The prose of §5.2 additionally says the values are "packed continuously" in 2304 bits, which
 * would be a different layout (values straddling words, 36 words and a padding word). The two
 * statements cannot both hold; see {@code docs/pump/SPEC_COMPLIANCE.md} for the evidence and why
 * the Minecraft layout was chosen.
 */
public final class Heightmaps {
    private Heightmaps() {}

    /** Packs 256 values into the 37 word layout of §5.2. */
    public static long[] pack(short[] values) {
        if (values.length != HEIGHTMAP_ENTRIES) {
            throw new IllegalArgumentException("Expected 256 heightmap values");
        }
        for (short v : values) {
            if (v < 0 || v > HEIGHTMAP_MAX_VALUE) {
                throw new IllegalArgumentException(
                        "Heightmap value out of range 0.." + HEIGHTMAP_MAX_VALUE + ": " + v);
            }
        }
        return packVanilla(values, HEIGHTMAP_BITS);
    }

    /**
     * Unpacks the 37 word layout of §5.2. Bit 63 of every word is ignored, so a writer that sets it
     * does not change the values.
     */
    public static short[] unpack(long[] words) {
        if (words.length != HEIGHTMAP_WORDS) {
            throw new IllegalArgumentException("Expected 37 heightmap words");
        }
        return unpackVanilla(words, HEIGHTMAP_BITS);
    }

    /**
     * Packs values the way Minecraft stores heightmaps: {@code 64 / bits} values per long, never
     * straddling two longs. With {@code HEIGHTMAP_BITS} (9) this is exactly {@link #pack}, the
     * other widths are for worlds whose height needs fewer bits ({@code bitsToRepresent(height)}).
     */
    public static long[] packVanilla(short[] values, int bitsPerEntry) {
        final int perLong = 64 / bitsPerEntry;
        final long[] data = new long[(values.length + perLong - 1) / perLong];
        final long mask = (1L << bitsPerEntry) - 1;
        for (int i = 0; i < values.length; i++) {
            data[i / perLong] |= (values[i] & mask) << ((i % perLong) * bitsPerEntry);
        }
        return data;
    }

    /** Inverse of {@link #packVanilla}. */
    public static short[] unpackVanilla(long[] data, int bitsPerEntry) {
        final int perLong = 64 / bitsPerEntry;
        final long mask = (1L << bitsPerEntry) - 1;
        final short[] values = new short[HEIGHTMAP_ENTRIES];
        for (int i = 0; i < values.length; i++) {
            final int word = i / perLong;
            if (word >= data.length) break;
            values[i] = (short) ((data[word] >>> ((i % perLong) * bitsPerEntry)) & mask);
        }
        return values;
    }
}
