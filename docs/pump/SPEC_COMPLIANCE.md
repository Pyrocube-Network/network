# Specification compliance

Implemented against
[PUMP SPEC 1.0.0](https://github.com/Pumpkin-MC/pump-spec/blob/master/SPEC.md) (ratified standard),
reader and writer profile. This page maps each clause to code and tests and lists every place where
the specification is silent or ambiguous together with the reading that was implemented.

## Clause matrix

| § | Requirement | Implementation | Verified by |
|---|---|---|---|
| 2.1 | big-endian primitives | `ByteReader`, `ByteWriter` (VarHandles) | `ByteIoTest`, `GoldenFormatTest` |
| 2.2, 2.3.1 | chunk / region maths, index `(z&31)*32+(x&31)`, floored division for negatives | `PumpFormat` | `PumpFormatTest` |
| 2.3.2, 2.3.3 | `Y,Z,X` block and biome indices | `PumpFormat.blockIndex/biomeIndex` | `PumpFormatTest`, codec round trips |
| 3.1 | `r.X.Z.pump` | `PumpFormat.regionFileName` | `PumpRegionFileTest`, `GoldenFormatTest` |
| 3.2 | 256 byte sectors, zero filled slack | `ChunkFrame.frame`, `EncodedChunk` | `ChunkFrameTest.headerAndPadding`, `PumpRegionFileTest.tableEntryAndFrame…` |
| 3.3 | 33 sector header | `PumpRegionFile` | `PumpRegionFileTest.newFileHasExactlyTheHeader` |
| 3.3.1 | signature, region x/z must match the name, reserved zero on creation and ignored on read | `PumpRegionFile.load`, `initialize` | `rejectsBrokenContainers`, `reservedSuperblockBytesSurviveRewrites` |
| 3.3.2 | entry rules: absent = 0, allocated ≥ 33 and inside the file, no overlaps | `PumpRegionFile.load`, `commit` | `rejectsBrokenContainers`, `entriesOutsideTheFileFailOnlyWhenRead`, `manyRandomOperations…` |
| 3.4 | bitmap, first fit, append, truncate trailing sectors | `PumpRegionFile.allocate`, `truncateTail` | `appendsThenReusesTheFirstFittingGap`, `fileIsTruncatedWhen…` |
| 4.1 | 12 byte frame header, ≤ 64 MiB, `byte_length` > 12, exact decompressed size, checksum | `ChunkFrame` | `ChunkFrameTest` (all rejection cases) |
| 4.2 | Zstandard (RFC 8878) frame | `ZstdCodec` (zstd-jni) | `ZstdCodecTest`, `GoldenFormatTest` (frame magic) |
| 4.3 | XXH64, seed 0, abort on mismatch | `XXH64`, `ChunkFrame.decode` | `XXH64Test` (published vectors and a Zstandard checksum oracle) |
| 5.1 | 31 byte header, magic, version 1, position match, status 0–9, reserved flags zero | `PchkCodec` | `headerLayoutMatchesSpecOffsets`, `rejectsBadHeader`, `rejectsPositionMismatch`, `GoldenFormatTest` (see [reserved flags](#reserved-flag-bits-and-pumpkin)) |
| 5.2 | heightmaps in flag order, 37 words | `PchkCodec`, `Heightmaps` | `HeightmapsTest`, `GoldenFormatTest.heightmapWordsFollowMinecraftsLayout` (see [layout](#heightmap-layout), which deviates from the prose) |
| 5.3 | ≤ 256 sections, ascending Y from `min_section_y` | `PchkCodec` | `maxSectionsRoundTrips`, `rejectsTooManySections` |
| 5.3.2 | block modes 0/1/2, palette 1–256, indices < length, counts sum 4096 | `PchkCodec.writeBlocks/readBlocks` | `sectionEncodingsPickTheCompactMode`, `exactly256DistinctStatesStayIndexed`, `rejectsBadBlockPalettes` |
| 5.3.3 | biome modes 0/1, palette 1–64, 64 direct ids | `PchkCodec.writeBiomes/readBiomes` | `rejectsBadBiomePalette`, round trips |
| 5.3.4 | light flags, 2048 byte nibble arrays, absent = zero | `PchkCodec.writeLight` | round trips |
| 5.4 | tick arrays, 16 byte records, ≤ 65 536, priority −3..3 | `PchkCodec` | `rejectsTooManyTicksAndBlockEntities`, `rejectsBadTickPriority`, `GoldenFormatTest` |
| 5.5 | length prefixed nameless compounds with `x`,`y`,`z` ints and `id` string, ≤ 65 536 | `PchkCodec`, `BlockEntities`, `NbtIO` | `rejectsInvalidBlockEntities`, `nbtIsWrittenWithoutRootName` |
| 5.6 | custom data preserved across transcoding and writes | `PumpChunk.customData`, `AnvilTranscoder` | `roundTripEveryFeature`, `nonStandardTagsLandInTheCustomData` |
| 6.1 | read sequence | `PumpStorage.read` → `PumpRegionFile.readFrame` → `ChunkFrame.decode` → `PchkCodec.decode` | `PumpStorageTest` |
| 6.2 | four phase commit with two barriers | `PumpRegionFile.commit`, `Durability.STRICT` | `PumpRegionFileTest` crash tests, concurrency test |
| 6.3 | crash consistency, orphans reclaimed on open | `PumpRegionFile.load` | `crashBetweenDataAndHeaderLeavesTheOldVersion` |
| 7.1 | resource bounds enforced before allocation | `ChunkFrame.decode`, `PchkCodec`, `PumpLimitException` | `rejectsOversizedDeclarationBeforeDecompressing`, `rejectsTooMany…` |
| 7.2 | `byte_length` ≤ 12 invalid, sector < 33 fatal, range inside the file | `PumpRegionFile.load` | `rejectsBrokenContainers`, `entriesOutsideTheFileFailOnlyWhenRead` |
| App. B | Anvil ⇄ PUMP: palettes, biomes, light, auxiliary data | `AnvilTranscoder`, `WorldConverter` | `AnvilTranscoderTest`, `WorldConverterTest`, `PumpConvertToolTest` |

Test classes live in `../../core/internal/src/test/java/net/pyrocube/core/internal/pump`.

## Interpretations

The specification leaves some points open. These are the readings implemented, ordered by how
likely they are to matter when exchanging files with another implementation.

### Heightmap layout

**This is the one place where the implementation does not follow the prose of the specification.**

§5.2 says each heightmap is 37 `i64` words holding 256 nine-bit values "packed continuously",
that this is 2304 bits = 36 words, and that the array is "padded to 37 entries to maintain direct
parity with Minecraft's heightmap structures". Read literally that is one bit stream: element `i` in
bits `[9i, 9i+9)`, so some elements straddle two words, and the 37th word is padding.

Minecraft's own structure (the `Heightmaps` long arrays of a chunk, which §5.2 says to keep parity
with) does something different: seven 9-bit values per `long`, never straddling, bit 63 unused. That
also needs exactly 37 longs (⌈256 / 7⌉), and the remark "padded to 37" is true of it too (the
continuous layout needs only 36). The reference implementation, Pumpkin, writes Minecraft's longs
verbatim (commit `0b320e8` of 2026-12-06, `pumpkin-world/src/chunk/format/mod.rs`, which puts the
chunk's `LongArray` into the payload as is).

**Implemented: Minecraft's layout.** Element `i` is in word `i / 7`, bits `[9 * (i % 7), +9)`, bit 63
is zero when writing and ignored when reading, and word 36 holds elements 252 to 255. Reasons:

* it is what the reference implementation writes, so files exchange with it. The literal reading
  would decode its heightmaps to wrong values (chunks would still load, but the heightmaps Minestom
  then uses would be wrong);
* it is what the spec says to be at parity with, so a vanilla `LongArray` is copied in and out
  without repacking (the Anvil transcoder and the Minestom mapper use `Heightmaps.packVanilla` /
  `unpackVanilla`, which is now the identical code for 9 bits);
* the "37" only makes sense for this layout.

The cost: a file written by an implementation that follows the prose literally will have wrong
heightmaps here, and the reverse. Nothing else in a chunk is affected and checksums still pass, so
the failure is silent. The conflict should be raised with the specification authors; switching is
a change confined to `Heightmaps.pack` / `unpack`. `GoldenFormatTest.heightmapWordsFollowMinecraftsLayout`
pins the bytes, `HeightmapsTest` the algorithm, and [FORMAT.md](FORMAT.md#42-heightmaps) shows an example.

Files written by earlier revisions of this module used the continuous layout. They load without error
but their heightmaps are wrong; load and save them again after regenerating the heightmaps, or
convert through Anvil.

Related details the text does not give: element order is `x + z * 16`; the value is the height of
the highest matching block above the world's bottom plus one (Minecraft's convention).

### Reserved flag bits and Pumpkin

§5.1 requires bits 5 to 7 of `flags` to be zero. Pumpkin sets bit 5 (`1 << 5`) on chunks that carry
"unmodeled Anvil root tags" it keeps for lossless Anvil round trips, so those chunks are not valid
under the specification text. This implementation follows the text: `PchkCodec` rejects them with
`PumpCorruptException("Reserved chunk flag bits set: 0x…")`, so such a chunk reads as corrupt
(`CorruptChunkPolicy` applies) instead of being silently misread. Chunks Pumpkin writes without
preserved tags are unaffected. Making the reader tolerant (ignore bit 5, preserve nothing) would be a
one line change in `PchkCodec.decode`; it was not done because the bit's payload is undefined and the
specification says to refuse. The custom data block (flag `0x10`, §5.6) is the specified place for
such data, and is what this module's own converter uses.

### Nameless NBT

"Unnamed `TAG_Compound`" is implemented as the nameless root (tag id 10 followed directly by the
entries), the encoding of Minecraft's network protocol since 1.20.2. The
reader also accepts a root with an empty name (`0A 00 00 …`), which is unambiguous because the
first byte after `0A` is a non-zero tag id otherwise.

### Biome palettes

For mode 1 the structure lists `palette` entries `(id, count)` and then `biomes: [u8; 64]` that
hold *direct* biome ids (unlike block mode 1, whose bytes index the palette). The reader validates
only `palette_len ∈ [1, 64]` and takes the 64 ids as the truth; the palette is a summary and the
specification states no validity rule for it. The writer emits a consistent palette (first
occurrence order, counts summing to 64).

### Section mode choice

The writer is canonical: mode 0 if all values are equal, mode 1 for 2–256 distinct block states,
mode 2 beyond. The reader accepts any valid mode, including mode 1 with a single entry.

### Block counts

The only validity rules for `block_count` are "sum to 4096" and "indices < `palette_len`"; the
reader enforces those and does not recount frequencies. The writer computes exact counts.

### Absent entries and damaged slots

§3.3.2 says an absent entry has both fields zero; §6.1 step 4 says the chunk is absent if *either*
is zero. The reader follows §6.1. At open:

* a non-zero `sector_offset` below 33 is fatal (§7.2),
* entries whose range leaves the file or whose length is ≤ 12 are marked damaged: reading them
  fails with a `PumpCorruptException`, the rest of the region keeps working, and writing the slot
  replaces the entry,
* overlapping runs are fatal for the whole region. The specification only forbids writers from
  producing them; refusing to open is a deliberate safety choice, since writing into overlapped
  sectors would destroy another chunk.

### Light flags

Bits other than `0x01` and `0x02` of a section's `light_flags` are undefined and are rejected.

### Scheduled tick targets

`target_id` is "a numeric block or fluid id" without a registry. Implemented: `Block#id()`
(registry id, not state id) for block ticks; 0 empty, 1 flowing water, 2 water, 3 flowing lava,
4 lava for fluid ticks. This only matters to the Anvil transcoder; the format layer treats the
value as opaque.

### Other

* `inhabited_time` is a `u64` stored in a Java `long`; values ≥ 2⁶³ round trip bit-exactly.
* Block state and biome ids, and `data_version`, are opaque to the format layer. The Minestom
  loader enforces the data version (`DataVersionPolicy`).
* Declared and Zstandard-embedded decompressed sizes are cross-checked before decompression, an
  extra guard against crafted frames.
* The superblock's reserved bytes are preserved on rewrite instead of being zeroed, which keeps the
  forward compatibility §3.3.1 asks readers to allow.

## Beyond the specification

* Single-writer file lock, `Durability.DEFERRED` for restartable bulk jobs (non-conforming for live
  worlds, documented as such).
* Multithreaded storage, batching, asynchronous API, open file LRU, and a lifecycle gate: `close()`
  waits for running operations and later calls fail with a `PumpException` instead of racing the
  files being closed (`Gate`, `PumpOptions.closeTimeout`). `PumpStorage.deleteAll` removes many
  chunks with one commit per region.
* **Level and data storage** (the `level.dat` equivalent): `level.pdat` and named compounds in
  `PDAT` files, atomic replacement with a backup, `session.lock`. Specified in
  [LEVEL.md](LEVEL.md). The files live beside the `region` directory, never inside it, and no
  clause of the specification is touched.
* A `LastUpdate` entry in the custom data of every chunk the Minestom loader saves (the world age, as
  Anvil's `LastUpdate`), see [ANVIL_PARITY.md](ANVIL_PARITY.md).
* **Custom blocks and entities.** Machines are block entities (§5.5) and need nothing new. Persisted
  entities (mobs, NPCs) are two lists of compounds in the custom data (§5.6) under the keys
  `pump:entities` and `pump:pending_entities`, committed with the chunk. The specification defines no
  entity storage; using the custom data block it requires every implementation to preserve touches no
  clause. Specified in [FORMAT.md §4.5](FORMAT.md#45-custom-blocks-and-entities), used as described in
  [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md).
* **Upkeep** ([OPERATIONS.md](OPERATIONS.md)): `verify` and `compact` (compaction rewrites a region
  with its chunks contiguous, producing an ordinary file that `open` and every reader accept), a
  consistent hot copy of region files (`copyTo` under the commit lock), skipping a save when the new
  payload equals the stored frame, saving on unload, and a data version migrator in the loader. None
  of them changes what a conforming reader finds on disk.
* `playerdata/<uuid>.pdat`: `PDAT` files, one per player, beside the dimensions.
* The Minestom loader, hooks and policies; the Anvil converters and CLI.
* Anvil entity and point-of-interest regions. The specification defines no storage for them, so each
  chunk's entry is kept in its custom data (§5.6, which requires readers to preserve it) under the
  keys `anvil:entities` and `anvil:poi`, and split back into `entities/` and `poi/` region files by
  `pump-to-anvil`. Other implementations ignore the keys but must preserve them.

## Not implemented

* LZ4 Anvil chunks, writing Anvil chunks over 255 sectors.
* Anything the specification does not define and [LEVEL.md](LEVEL.md#9-limits-and-non-goals) or
  [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md) do not cover: players and game rules have no storage model
  here, and entities are stored only for the kinds that have an `EntityCodec`.
* A tolerant mode for Pumpkin's reserved flag bit 5 (see above).
* Heightmaps for dimensions taller than 511 blocks (the format's elements are 9 bits).
