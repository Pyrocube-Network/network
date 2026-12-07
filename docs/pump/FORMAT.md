# On-disk formats

What `net.pyrocube.core.internal.pump` reads and writes, with byte-level examples. The normative text for the region and
chunk formats is the [PUMP SPEC 1.0.0](https://github.com/Pumpkin-MC/pump-spec/blob/master/SPEC.md);
this page is a condensed reference of that text plus the one format this module adds (`PDAT`, the
level and data files). Where this implementation had to choose between readings of the spec, the
choice is recorded in [SPEC_COMPLIANCE.md](SPEC_COMPLIANCE.md). Level and data files are specified in
full in [LEVEL.md](LEVEL.md).

All integers are big-endian. `u8`/`u16`/`u32`/`u64` are unsigned, `i32`/`i64` signed.

## 1. A world on disk

```
world/
└── dimensions/<namespace>/<value>/          e.g. dimensions/minecraft/overworld
    ├── region/
    │   ├── r.0.0.pump                       chunks of region (0, 0), §2 and §3
    │   └── r.-1.2.pump
    ├── level.pdat                           level data of the dimension, LEVEL.md
    ├── level.pdat_old                       the previous version of it (backup)
    ├── <name>.pdat / .pdat_old              any other named compound (maps, raids, ...)
    └── session.lock                         held by the process that writes the world
world/playerdata/<uuid>.pdat                 one compound per player, beside the dimensions (PlayerDataStore)
```

The directory layout is the one Minestom's own `AnvilLoader` uses. `PumpChunkLoader` derives it from
the world directory and the dimension key; the `forRegionDirectory` factory takes a region directory
as is and keeps the level files in its parent.

| File | Format | Spec |
|---|---|---|
| `r.X.Z.pump` | region container of Zstandard chunk frames | PUMP §3, §4, §5 |
| `<name>.pdat`, `<name>.pdat_old` | `PDAT`: one compound in the same frame | this module, [LEVEL.md](LEVEL.md) |
| `session.lock` | empty marker plus a note of the owner, locked with the OS | this module |

There is no separate folder for entities or machines, as Anvil has `entities/`: persisted entities and
custom blocks are stored inside the chunk they belong to, in `r.X.Z.pump` ([§4.5](#45-custom-blocks-and-entities)),
so they are written, checksummed and committed together with its blocks.

## 2. Region file (`r.X.Z.pump`)

A region covers 32 × 32 chunks. File name coordinates are floored divisions: chunk `(cx, cz)` lives in
region `(cx >> 5, cz >> 5)`, in slot `(cz & 31) * 32 + (cx & 31)`.

```
sector 0        superblock (256 bytes)
sectors 1..32   location table: 1024 entries x 8 bytes = 8192 bytes
sector 33...    chunk frames, each padded with zeros to a whole number of 256 byte sectors
```

A sector is 256 bytes, so the header is 33 sectors = 8448 bytes.

**Superblock**

| Offset | Size | Field | Rule |
|---|---|---|---|
| 0x00 | 8 | signature | `50 55 4D 50 00 00 00 01` (`"PUMP"`, `00 00 00`, format version 1) |
| 0x08 | 4 | `region_x` | `i32`, must equal the file name |
| 0x0C | 4 | `region_z` | `i32`, must equal the file name |
| 0x10 | 240 | reserved | zero on creation, ignored on read, preserved on rewrite |

**Location table entry** (slot `i` at `0x100 + 8 * i`)

| Size | Field | Meaning |
|---|---|---|
| 4 | `sector_offset` | first sector of the frame, `>= 33`, 0 = absent |
| 4 | `byte_length` | exact length of the frame in bytes (without padding), 0 = absent |

Sectors are allocated first fit, appended at the end if no gap fits, and trailing free sectors are
truncated. A rewrite goes to new sectors; the table entry is switched after the data is on stable
storage and the old sectors are freed afterwards, see the commit protocol in
[ARCHITECTURE.md](ARCHITECTURE.md#write-path-batched).

### Worked example

Chunk `(1, -1)` with the payload of section 4.

1. Region: `1 >> 5 = 0`, `-1 >> 5 = -1` → file `r.0.-1.pump`.
2. Slot: `(-1 & 31) * 32 + (1 & 31) = 31 * 32 + 1 = 993`.
3. Table entry at `0x100 + 993 * 8 = 0x2008`.

The file this module writes for that single chunk is 8704 bytes: the 8448 byte header and one sector
(the 77 byte frame, zero padded to 256).

```
0x0000  50 55 4D 50 00 00 00 01   signature "PUMP", version 1
0x0008  00 00 00 00               region_x = 0
0x000C  FF FF FF FF               region_z = -1
0x0010  00 ... 00                 240 reserved bytes
...
0x2008  00 00 00 21               sector_offset = 33  (byte offset 33 * 256 = 0x2100)
0x200C  00 00 00 4D               byte_length   = 77
...
0x2100  00 00 01 6B               frame: uncompressed_len = 363
0x2104  78 D7 53 EE B1 D3 5B 89   frame: XXH64 of the 363 payload bytes
0x210C  28 B5 2F FD 60 6B 00 BD   frame: Zstandard frame (magic 28 B5 2F FD) ... 65 bytes in all
0x214D  00 ... 00                 padding up to the end of the sector (0x2200)
```

`GoldenFormatTest.regionFileHeaderBytes` asserts these offsets.

## 3. Chunk frame

The bytes a table entry points to, exactly `byte_length` of them:

| Offset | Size | Field | Rule |
|---|---|---|---|
| 0 | 4 | `uncompressed_len` | `u32`, at most 64 MiB (67 108 864) |
| 4 | 8 | `checksum` | `u64`, XXH64 (seed 0) of the **uncompressed** payload |
| 12 | n | Zstandard frame | RFC 8878; decompresses to exactly `uncompressed_len` bytes |

`byte_length` must be larger than 12. Readers reject, before allocating, a declared size above the
limit and a Zstandard frame whose own declared content size differs from `uncompressed_len`, and
after decompressing they reject a checksum mismatch. The same frame is used by [`PDAT` files](LEVEL.md).

## 4. Chunk payload (`PCHK` version 1)

The decompressed frame is one `PCHK` payload. For the example chunk:

```
PumpChunkHeader (31 bytes)
  50 43 48 4B                 magic "PCHK"
  01                          version 1
  00 00 00 0F                 data_version        (a Minecraft data version; 15 in this example)
  00 00 00 01                 x = 1
  FF FF FF FF                 z = -1
  FF FF FF FF                 min_section_y = -1  (lowest section; the world starts at y = -16)
  09                          status = 9, Full
  03                          flags = 0x03 = LIGHT_CORRECT | HAS_WORLD_SURFACE
  00 00 00 00 00 00 00 02     inhabited_time = 2
heightmap WorldSurface (flags & 0x02): 37 x i64 = 296 bytes
  00 00 00 00 00 00 00 01     word 0: element 0 = 1
  00 ... 00                   words 1 to 36
section_count: u16
  00 01                       1 section
section (min_section_y + 0 = -1)
  00 00 05                    blocks: mode 0 (homogeneous), state id 5
  00 03                       biomes: mode 0 (homogeneous), biome id 3
  00                          light_flags 0: no block light, no sky light
block ticks
  00 00 00 01                 1 tick
  00 00 00 01  00 00 00 02  00 00 00 03   x = 1, y = 2, z = 3
  04  FD  00 07               delay 4, priority -3, target_id 7
fluid ticks
  00 00 00 00                 none
block entities
  00 00 00 00                 none
(custom data: absent, flag 0x10 is not set)
```

Total 31 + 296 + 2 + 3 + 2 + 1 + 4 + 16 + 4 + 4 = 363 bytes, `GoldenFormatTest.payloadBytes` builds the same
bytes by hand and compares.

### 4.1 Header flags

| Bit | Mask | Name | Meaning |
|---|---|---|---|
| 0 | `0x01` | `LIGHT_CORRECT` | the stored light is complete and consistent |
| 1 | `0x02` | `HAS_WORLD_SURFACE` | a `WorldSurface` heightmap follows the header |
| 2 | `0x04` | `HAS_MOTION_BLOCKING` | a `MotionBlocking` heightmap follows |
| 3 | `0x08` | `HAS_MOTION_BLOCKING_NO_LEAVES` | a `MotionBlockingNoLeaves` heightmap follows |
| 4 | `0x10` | `HAS_CUSTOM_DATA` | an auxiliary NBT block ends the payload |
| 5-7 | `0xE0` | reserved | must be 0, a chunk with one of them set is rejected |

Statuses 0 to 9 are the vanilla generation steps in order (`empty` … `full`).

### 4.2 Heightmaps

Present heightmaps follow the header in flag order. Each is exactly 37 `i64` words that hold 256 nine
bit elements, element `i` for the column `x = i % 16`, `z = i / 16`. The value is the height of the
highest matching block above the bottom of the world, plus one, at most 511.

The layout of the words is **Minecraft's own**: seven elements per word, element `k` of a word in bits
`[9k, 9k+9)` counted from the least significant bit, bit 63 unused, the last word (index 36) holds the
final four elements. Elements never straddle two words.

```
word 0   bits 0..8 = element 0, 9..17 = element 1, ... 54..62 = element 6, bit 63 = 0
word 1   element 7 ... element 13
...
word 36  element 252 ... element 255, the rest of the word is zero
```

Example, an array with `[6] = 0x1FF`, `[7] = 1` and `[13] = 0x155`, zero elsewhere:

```
word 0  7F C0 00 00 00 00 00 00      0x1FF << 54
word 1  55 40 00 00 00 00 00 01      (0x155 << 54) | 1
```

This is the layout the reference implementation (Pumpkin) writes and what Minecraft's `Heightmaps`
tag contains, so a vanilla `LongArray` can be copied in and out unchanged. It is **not** the layout the
prose of spec §5.2 describes (see [SPEC_COMPLIANCE.md](SPEC_COMPLIANCE.md#heightmap-layout) for the
conflict and why this one was chosen). Pinned by `GoldenFormatTest.heightmapWordsFollowMinecraftsLayout`
and `HeightmapsTest`.

### 4.3 Sections

`section_count: u16` (at most 256) is followed by that many sections in ascending order, section `i`
at `y = min_section_y + i`. Block and biome cells are indexed `(y * 16 + z) * 16 + x` and
`(y * 4 + z) * 4 + x` with the coordinates local to the section (biomes at 4 block resolution).

Each section is *blocks*, *biomes*, *light*:

**Blocks**

| Mode | Layout | Used when |
|---|---|---|
| 0 | `u8 0`, `u16 state` | all 4096 blocks equal |
| 1 | `u8 1`, `u16 palette_len` (1..256), `palette_len` x (`u16 state`, `u16 count`), `u8 indices[4096]` | 2 to 256 distinct states |
| 2 | `u8 2`, `u16 states[4096]` | more than 256 states |

Indices must be below `palette_len` and the counts must add up to 4096. The writer always chooses the
smallest mode; the reader accepts any valid mode.

**Biomes**

| Mode | Layout |
|---|---|
| 0 | `u8 0`, `u8 biome` |
| 1 | `u8 1`, `u8 palette_len` (1..64), `palette_len` x (`u8 biome`, `u16 count`), `u8 biomes[64]` (direct ids) |

**Light** is `u8 light_flags` (`0x01` block light, `0x02` sky light, other bits are an error) followed by
a 2048 byte nibble array for each set bit, block light first. Nibble `2k` is the low half of byte `k`.
A missing array means all zero.

### 4.4 Ticks, block entities and custom data

* **Block ticks** then **fluid ticks**: `u32 count` (at most 65 536) and `count` 16 byte records `i32 x,
  i32 y, i32 z, u8 delay, i8 priority (-3..3), u16 target_id` with absolute world coordinates.
* **Block entities**: `u32 count` (at most 65 536), each `u32 length` and an unnamed `TAG_Compound`
  with at least the ints `x`, `y`, `z` and the string `id`.
* **Custom data**, if flag `0x10` is set: one unnamed `TAG_Compound` that runs to the end of the
  payload. Every conforming reader and writer preserves it. Chunks converted from Anvil keep what PCHK
  has no field for here (structures, `LastUpdate`, mod tags, `anvil:entities`, `anvil:poi`, ...), and the
  Minestom loader stores the chunk's tags and a `LastUpdate` stamp in it, and the persisted entities
  of the chunk, see [§4.5](#45-custom-blocks-and-entities).

"Unnamed `TAG_Compound`" is the nameless root: tag id `0A` followed directly by the entries, as in the
network protocol since Minecraft 1.20.2. Readers also accept an empty root name (`0A 00 00`).

### 4.5 Custom blocks and entities

Both live inside the chunk payload, in fields the specification defines. No new flag, section or file
is involved, so they are covered by the same frame checksum and the same atomic commit as the blocks
around them. Usage and behaviour: [CUSTOM_CONTENT.md](CUSTOM_CONTENT.md).

**Custom blocks** (machines) are block entities (§5.5). `id` is the key of the block handler, the
other keys are the block's NBT and the absolute position:

```
{ id: "pyrocube:smelter", x: 4, y: 70, z: 4, progress: 37, running: 1b }
```

**Custom entities** (mobs, NPCs) are compounds in a TAG_List of TAG_Compound under the custom data key
`pump:entities`. Entities that could not be spawned (no codec, bad data) are kept in a second list
under `pump:pending_entities`; readers treat the two lists alike. Both lists are omitted when empty,
and together hold at most 65 536 entries. An entity is a compound with these keys, the first four named
and typed as vanilla names them:

| Key | Tag | Content |
|---|---|---|
| `id` | String | namespaced id of the kind, the codec that owns it. Required |
| `UUID` | Int Array (4) | the UUID as four ints, most significant first. Required |
| `Pos` | List of 3 numbers | absolute `x, y, z`, written as doubles, readers accept any numeric tag. Required |
| `Rotation` | List of 2 numbers | `yaw, pitch` in degrees, written as floats. Default `0, 0` |
| `pump:tags` | Compound | the entity's tag handler. Omitted when empty |
| `pump:data` | Compound | state of the codec, opaque to the format. Omitted when empty |

Values must be finite. Keys not in the table are ignored when reading. Key order inside a compound is
not significant.

Example: a banker NPC at `(-12.5, 64, 300.25)` facing `yaw 90, pitch -15`, whose codec stored
`{gold: 42}`. As nameless NBT it is 134 bytes (this implementation emits the keys in this order):

```
0A                                         TAG_Compound, nameless root
08 00 02 69 64                             String "id"
   00 0F 70 79 72 6F 63 75 62 65 3A 62 61 6E 6B 65 72      length 15, "pyrocube:banker"
0B 00 04 55 55 49 44                       Int Array "UUID"
   00 00 00 04                             4 ints
   01 23 45 67  89 AB CD EF                01234567-89ab-cdef
   FE DC BA 98  76 54 32 10                -fedc-ba9876543210
0A 00 09 70 75 6D 70 3A 64 61 74 61        Compound "pump:data"
   03 00 04 67 6F 6C 64  00 00 00 2A       Int "gold" = 42
   00                                      end of "pump:data"
09 00 03 50 6F 73                          List "Pos"
   06  00 00 00 03                         3 doubles
   C0 29 00 00 00 00 00 00                 -12.5
   40 50 00 00 00 00 00 00                  64.0
   40 72 C4 00 00 00 00 00                 300.25
09 00 08 52 6F 74 61 74 69 6F 6E           List "Rotation"
   05  00 00 00 02                         2 floats
   42 B4 00 00                             90.0
   C1 70 00 00                             -15.0
00                                         end of the entity
```

In the chunk's custom data, that entity is the only element of the list `pump:entities`. The custom
data compound is then 156 bytes, 22 bytes of wrapper around the 133 bytes of the entity's entries:

```
0A                                         TAG_Compound, nameless root of the custom data
09 00 0D 70 75 6D 70 3A 65 6E 74 69 74 69 65 73            List "pump:entities"
   0A  00 00 00 01                         element type Compound, 1 element
   08 00 02 69 64 ... 00                   the entity above without its leading 0A (133 bytes)
00                                         end of the custom data
```

(A chunk saved by the Minestom loader also has `LastUpdate` and the chunk's tags in that compound.)
`PumpEntityTest` pins the types, the defaults and these exact bytes (`documentedExampleBytes`),
`ChunkEntitiesTest` the two lists and the limit.

## 5. Level and data files (`PDAT`)

Specified in [LEVEL.md](LEVEL.md). In short: `"PDAT"`, version `01`, then the [chunk frame](#3-chunk-frame)
of one unnamed compound. For the compound `{n: 1}` the whole file is 36 bytes:

```
50 44 41 54  01                              "PDAT", version 1
00 00 00 0A                                  uncompressed_len = 10
2B 08 AE E1 91 61 52 F2                      XXH64 of the 10 NBT bytes
28 B5 2F FD 20 0A  51 00 00                  Zstandard frame header (magic, 10 byte content), raw block header
0A 03 00 01 6E 00 00 00 01 00                block content = the NBT: compound { int "n" = 1 }
```

A payload this small is stored in a raw Zstandard block; real levels are compressed. The compressed
bytes are not part of the format, only that they form a valid Zstandard frame of the declared size.

## 6. Limits

| Limit | Value | Enforced when |
|---|---|---|
| decompressed chunk or compound | 64 MiB | before allocating, from the frame header |
| sections per chunk | 256 | while parsing |
| block ticks, fluid ticks, block entities | 65 536 each | before allocating the array |
| block palette | 256 entries, biome palette 64 | while parsing |
| `byte_length` | more than 12 | when the region is opened or the chunk read |
| heightmap element | 0..511 (9 bits) | when writing |

Every length prefix is also checked against the bytes that remain, so a crafted count cannot cause an
oversized allocation. Violations raise `PumpCorruptException`, resource bound violations its subclass
`PumpLimitException`.
