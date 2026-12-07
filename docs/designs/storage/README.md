# Storage: player data in MongoDB

**Status:** Draft, 2026-12-07. **Depends on:** [Registry](../registry/README.md) (data sections).
**Code:** the api in `core:api`, package `net.pyrocube.core.api.data`; the MongoDB implementation in
`core:internal`, package `net.pyrocube.core.internal.data`, found with a `ServiceLoader` (not written
yet). **Used by:** [items](../items/README.md) (inventories), [quests](../quests/README.md) (progress),
[mechanics](../mechanics/README.md) (long cooldowns), the [web API](../web-api/README.md) (reads),
and every later system with player state.

## 1. Purpose

Player data must follow the player across the network: between instances of one game
(`skyblock-1`, `skyblock-2`), and between games (rank, settings and achievements from the lobby to
the mmorpg). The per-world store that exists today (`world.players()`, PUMP files on one server's
disk) cannot do that.

This design puts player data in MongoDB. It says how the data is organised (accounts, profiles,
members, and one section per system), how servers load and save it so that two servers never write
the same player, what happens when MongoDB fails, and how the web API can read it without game code.

## 2. Requirements

| # | Requirement |
|---|---|
| S1 | A player's data is available on every server of the network. |
| S2 | **Never two writers.** A server that no longer owns a player cannot overwrite their data. No duplicated items, no rollbacks. |
| S3 | Gameplay never waits for the database: data is in memory while the player is online. |
| S4 | No silent loss: a save that cannot reach MongoDB is retried and, as a last resort, written to the local disk. |
| S5 | Several profiles per player and game, and profiles shared by several players (co-op), as in SkyBlock-style games. |
| S6 | Each system owns its part of the data and adds or changes it without touching storage code. Data of systems a server does not run is kept unchanged. |
| S7 | Data is stored as readable, queryable documents, except item stacks. The web API can serve it without game code. |
| S8 | The layout of the data can change without migrating the database: old documents are read forever. |
| S9 | Item stacks go through storage and come back exactly as they were. |
| S10 | Development and tests work without a MongoDB server. |

## 3. Non-goals

| Not in this design | Who does it |
|---|---|
| World data: chunks, blocks, machines, entities | PUMP, as today ([WORLDS.md](../../api/WORLDS.md)) |
| Island worlds of skyblock | [islands](../islands/README.md) |
| Messages between servers: co-op invites, friends, "your bank changed" | [network messaging](../messaging/README.md) |
| The rules of money: bank, trades, auctions, the audit log | [economy](../economy/README.md). This design gives it atomic operations and saves of several players at once (§5.6, §5.7). |
| History and analytics (what a player had last week) | backups and, later, an audit log |
| Which data the web API shows | [web API](../web-api/README.md), using the API category of each section (§4.4) |

## 4. Data model

### 4.1 Accounts, profiles and members

```
account                  one per Minecraft account (UUID)            collection players
 └─ profiles of a game   skyblock: up to N per player, co-op         collection profiles
     └─ member           one per player of a profile                 collection members
```

| Term | Meaning |
|---|---|
| **Account** | Everything about a player that is the same in every game: name, first and last join, rank, settings, API settings, network-wide achievements. |
| **Game** | A kind of server that has profiles: `skyblock`, `mmorpg`. The lobby is not a game: it only uses accounts. All instances of a game share its profiles. |
| **Profile** | One save of a game. A player can have several per game and plays one at a time, the *selected* one. In a co-op, several players are members of one profile. |
| **Member** | One player's part of one profile: inventory, quest progress, skills, and so on. |
| **Section** | The data of one system inside an account or a member, under the system's id: `pyrocube:inventory`, `pyrocube:quests`. |
| **Lease** | Which server may write a player's data, and until when (§5.1). |

The model is the one of SkyBlock-style games (a player, their profiles, the members of a profile),
so the web API can be shaped like the Hypixel API ([web API §6](../web-api/README.md#6-endpoints)).

### 4.2 Collections

**`players`**, one document per account:

```
{
  _id: "069a79f4-44e9-4726-a5be-fca90e38aaf5",          // the player's UUID, as a string (§4.5)
  name: "Notch",
  nameLower: "notch",                                   // for lookups by name
  firstJoin: ISODate("2026-12-01T18:00:00Z"),
  lastJoin: ISODate("2026-12-07T10:00:00Z"),
  lease: { server: "skyblock-2", until: ISODate("2026-12-07T10:02:00Z") },   // or null (§5.1)
  online: { server: "skyblock-2", game: "skyblock", since: ISODate(…) },     // presence, set and cleared with the lease (messaging §4.5)
  version: 418,                                         // increased by every save
  selected: { skyblock: "e6c1…", mmorpg: "41aa…" },     // the selected profile of each game
  api: { inventory: true, quests: true, bank: false },  // what the web API may show (web API §7)
  sections: {                                           // sections of scope ACCOUNT
    "pyrocube:settings": { chatPings: true },
    "pyrocube:achievements": { done: { "pyrocube:first_island": 1765101600000 } }
  },
  schema: 1
}
```

**`profiles`**, one document per profile:

```
{
  _id: "e6c1d1f0-…",                                    // random UUID
  game: "skyblock",
  name: "Mango",                                        // shown in menus; chosen or generated
  created: ISODate("2026-12-01T18:00:05Z"),
  members: ["069a79f4-…", "853c80ef-…"],                // player UUIDs; more than one is a co-op
  deleted: null,                                        // or the date it was deleted (§4.6)
  shared: {                                             // changed only with atomic operations (§5.7)
    "pyrocube:bank": { coins: 1250000 }
  },
  schema: 1
}
```

**`members`**, one document per player in a profile:

```
{
  _id: "e6c1d1f0-…:069a79f4-…",                         // profile id : player UUID
  profile: "e6c1d1f0-…",
  player: "069a79f4-…",
  joined: ISODate("2026-12-01T18:00:05Z"),
  savedAt: ISODate("2026-12-07T10:00:00Z"),
  sections: {                                           // sections of scope MEMBER
    "pyrocube:inventory": {
      main:   { size: 41, nbt: BinData(0, "…") },        // item containers (§4.5)
      ender:  { size: 27, nbt: BinData(0, "…") }
    },
    "pyrocube:quests": { active: {...}, done: {...} },
    "pyrocube:skills": { "pyrocube:mining": { xp: 125000 } }
  },
  index: {                                              // written with the containers (§4.5)
    items: ["pyrocube:flame_sword", "pyrocube:enchanted_diamond"],
    uniques: ["9b1e2c4a-…"]
  },
  schema: 1
}
```

Other systems add their own collections: `resources` ([registry §4.7](../registry/README.md#47-publishing-for-the-web-api)),
`api_keys` and `api_usage` ([web API §8](../web-api/README.md#8-keys-and-rate-limits)).

**Why members are separate documents** and not inside the profile: in a co-op, members play on
different servers at the same time, and each server writes only the members it holds. One document
per member means they never write the same document, and a profile does not grow with every member's
inventories.

### 4.3 Indexes

| Collection | Index | For |
|---|---|---|
| `players` | `_id` | loading at join |
| `players` | `nameLower` (not unique: a name can belong to an old account until it logs in again) | the web API and commands looking up by name |
| `players` | `lease.server` | renewing every lease of a server at once (§5.1) |
| `profiles` | `members` (multikey), with `game` | the profiles of a player in a game |
| `members` | `_id` | loading the selected member |
| `members` | `player` | every profile a player is in |
| `members` | `index.uniques` (multikey) | who holds a given unique item: duplicate detection ([items §15](../items/README.md#15-stacking-and-uniqueness)) |
| `members` | `index.items` (multikey) | who holds an item kind: support, events, balancing |

### 4.4 Sections

Each system keeps its player data in its own section. A section is registered in the `sections`
registry:

```java
package net.pyrocube.core.api.data;

/** Where a section is stored: with the account (every game) or with the member (one profile). */
public enum Scope { ACCOUNT, MEMBER }

/**
 * The data a system keeps for each player. Its codec reads every layout it ever wrote; a value
 * that is not saved yet is {@code initial}.
 */
public record DataSection<T>(
        Key key,             // pyrocube:quests: the field under "sections"
        Scope scope,
        Codec<T> codec,      // Minestom codec, encoded to BSON (§4.5)
        Supplier<T> initial, // for a player who has none yet
        String apiCategory   // "quests": the web API setting that controls it; null: never public
) implements Keyed {}
```

| Rule | Why |
|---|---|
| **One system owns a section.** No other system writes it, and others read it only through the owner's api. | Data has one meaning and one place where it is changed. |
| **Unknown sections are kept.** A server saves only the sections it has registered, with one `$set` per section, so sections of systems it does not run are never touched. | S6, [principle 3](../README.md#principles-every-design-follows). The lobby saves the account without knowing the skyblock sections. |
| **The codec reads every past layout.** New fields are optional with a default (`StructCodec` optional fields). An incompatible change adds `v: 2` inside the section, and the codec reads both versions. | S8: no migration of the database, old members are read when they log in. |
| **Encoded values are plain JSON types**: strings, numbers, booleans, documents, arrays, dates. UUIDs and keys are strings. Item stacks are the one exception (§4.5). | S7: readable in tools, queryable, and the web API can turn them into JSON without game code. |
| **A section has an API category**, or none. Several sections can share a category (`inventory` covers the inventory and the ender chest sections). | The web API shows a section only if the player allows its category ([web API §7](../web-api/README.md#7-privacy)). A section without category is never public. |
| **Size:** a section over 1 MB or a document over 4 MB is logged as a warning when saved. | MongoDB refuses documents over 16 MB. The warning leaves room to react. |

Some sections are **bound to live objects**: the inventory is the player's Minestom inventory while
they play, not a value in the section. Such a section adds two functions: `capture(Player)` builds
the value to save from the live object, and `apply(Player, value)` puts a loaded value into it. The
inventory system uses them, and `apply` passes every stack through `Items.refresh`
([items §14.2](../items/README.md#142-refreshing)).

### 4.5 Encoding

**Sections are described with Minestom codecs** (`Codec`, `StructCodec`). `core:internal` adds a
`Transcoder<BsonValue>`, so the same codec writes BSON for MongoDB, JSON for tests and debugging
(`Transcoder.JSON`), and is the codec data files are read with. No class is mapped to BSON by
reflection.

**UUIDs are strings** (`"069a79f4-44e9-4726-a5be-fca90e38aaf5"`), in `_id`s and inside sections. They
are readable in every tool, and the web API can output them without converting binary UUIDs. A string
takes 36 bytes instead of 16, which is nothing next to an inventory. The driver is still configured
with `UuidRepresentation.STANDARD`, so a `UUID` object that slips through is stored in the standard
binary form instead of failing.

**Times are BSON dates**, written from `Instant`. Small timestamps inside sections (quest completion
times) can be epoch milliseconds when a date object per entry would be heavy.

**Item stacks are stored as NBT, not converted to BSON.** An item container is
`{ size: 41, nbt: BinData(0, …) }`, where the binary is an uncompressed NBT compound
`{ i: [ {Slot: 0b, id: "minecraft:iron_sword", count: 1, components: {...}}, ... ] }` written with
`ItemStack.CODEC` and `Transcoder.NBT`. NBT has types BSON does not (byte, short, typed arrays). A
stack converted to BSON and back would come back with ints where it had bytes, and would no longer be
equal to, or stack with, an identical stack (S9). Stored as NBT, it comes back exactly. MongoDB
compresses data on disk (WiredTiger's block compression), so the NBT is not compressed again.

**The `index` field** is written whenever containers are saved: the ids of every custom item and the
uuid of every unique item in the member's containers. Queries about items (duplicates, who holds what)
use it without decoding NBT.

### 4.6 Profiles: creating, selecting, deleting

* **On the first join to a game**, the player has no profile of that game: one is created with a
  generated name, the player as its only member, and selected.
* **Selecting** another profile (from a profile menu) saves the current member, loads the other one
  and applies it (§5.5). `players.selected.<game>` remembers the choice.
* **Co-op:** another player joins a profile by being added to `profiles.members` and getting a
  member document. The invite itself goes through [network messaging](../messaging/README.md).
* **Deleting** a profile sets `deleted` and removes it from `selected`. Its documents are kept for a
  retention period (§11, Q2) so support can restore it, then removed by a cleanup task.
* Limits (profiles per player, members per profile) are settings of each game (§11, Q1).

### 4.7 Section versions and migrations

Sections change shape over time. Most changes need nothing: a new field with a default in the codec
decodes old data. For the others, a section declares a **version** and **upgraders**:

```java
public static final DataSection<SkillData> SKILLS = DataSection.member(Key.key("pyrocube:skills"), SkillData.CODEC, SkillData::new)
        .version(3)
        .upgrade(1, doc -> Bson.rename(doc, "exp", "xp"))              // 1 → 2
        .upgrade(2, doc -> Bson.nest(doc, "collections", "counts"))    // 2 → 3
        .build();
```

* The version of each saved section is stored beside it in the same document:
  `sectionVersions: { "pyrocube:skills": 3 }`. A missing version is 1.
* **At load**, a section older than its code is upgraded step by step, on the raw BSON, before
  decoding. Upgraders are pure functions from document to document, tested with saved samples.
* The upgraded form is written at the next save, with its new version. Nothing is migrated in bulk:
  players who never come back keep their old data, upgraded whenever they return.
* **A section newer than the code** (a rollback to an older build after players saved with the new
  one) is not decoded. It is **kept unchanged and not saved** by this server
  ([principle 3](../README.md#principles-every-design-follows)). The owning system sees the section
  as unavailable for that session and tells the player, instead of starting it from empty.
* A failing upgrader refuses the join with a reference code, like a decoding error (§6), so the
  section is never lost.

### 4.8 Profile modes

A profile has a **mode**, chosen when it is created and never changed afterwards:

| Mode | Rules |
|---|---|
| `normal` | everything |
| `ironman` | no trades, no buying from the auction house or the bazaar, co-op only with other ironman profiles. Selling is allowed. Every item is earned. |
| `solo` | no co-op members; otherwise normal |

* Stored as `profiles.mode`. Modes are entries of a small `profile_modes` registry, so a game can add
  its own (a hardcore mode with one life).
* Systems that care ask `profile.mode()`: the economy
  ([economy §4.17](../economy/README.md#417-ironman-profiles)), co-op invitations, and the HUD (an icon
  next to the name).
* The mode is public in the web API, with the profile.

### 4.9 Profile slots and recovery

* The number of profiles a player can have in a game is a numeric permission limit
  ([permissions §4.9](../permissions/README.md#49-numeric-limits)): `pyrocube.perk.profile_slots.<n>`,
  with the game's setting as default (§11, Q1).
* **Restoring** a deleted profile: during its retention period (§4.6), the member who deleted it can
  restore it from the profile menu if a slot is free. Other co-op members are invited back rather
  than added, since they may have moved on.
* When the retention ends, the purge job ([servers §4.6](../servers/README.md#46-background-jobs))
  removes the profile, its members, its island ([islands §4.7](../islands/README.md#47-deleting-and-restoring))
  and its unclaimed mail.

## 5. Sessions

A **session** is a player's data loaded on one server: the account, the selected member of this
server's game, and the lease that makes this server their only writer.

### 5.1 The lease

`players.lease` says which server may write the player's data, and until when. A server writes a
player only while it holds the lease (S2).

**Acquiring** is one atomic update, with the time taken from the database (`$$NOW`, in an update
pipeline), so the clocks of the game servers do not matter:

```
filter:  { _id: <uuid>, $or: [ { lease: null },
                                { "lease.until": { $lt: "$$NOW" } },
                                { "lease.server": <me> } ] }
update:  [ { $set: { lease: { server: <me>, until: { $add: ["$$NOW", 120000] } },
                     version: { $add: ["$version", 1] } } } ]
```

If no document matches, another server holds a lease that has not expired: the player is still
being saved there, or is still playing there.

The same update sets `online` (where the player is, for [presence](../messaging/README.md#45-presence)),
and releasing the lease clears it. An expired lease means offline, whatever `online` still says.

| | |
|---|---|
| **Server id** | `SERVER_ID` (`skyblock-2`), unique among running instances. A server that restarts keeps its id. |
| **Length** | 2 minutes. |
| **Renewal** | Every 30 seconds, one `updateMany({ "lease.server": <me> }, …until: $$NOW + 2 min)` renews the leases of every player on the server at once. |
| **Release** | After the final save when the player leaves: `updateOne({ _id, "lease.server": <me> }, { $set: { lease: null } })`. |
| **Crash** | The lease expires on its own, at most 2 minutes later. A server that starts again with the same `SERVER_ID` first releases the leases it still holds: the data of its last run is whatever it last saved, and players can join again at once. |

**Why a lease and not only a version check:** with only a version check, a conflict is found when
saving, after the player has already played on two servers at once, and one of the two sessions must
be thrown away. The lease prevents the second session from starting.

### 5.2 Joining

When a player switches server, the proxy connects them to the new server before the old one has
finished with them. So the new server can see the player while the old one is still saving. The
lease makes it wait.

```
AsyncPlayerConfigurationEvent      (not on a tick thread: blocking is allowed here)
  1. acquire the lease ── held elsewhere ──► retry every 250 ms for up to 10 s
                                            ──► still held: kick "Your profile is still being saved, try again"
  2. load (or create) the players document
  3. on a game server: load the selected profile and member (or create the first profile)
  4. decode every registered section with its codec; keep unknown sections as they are
  5. set the spawning instance
PlayerSpawnEvent                    (tick thread)
  6. apply the sections bound to live objects (inventory: every stack through Items.refresh)
```

* Storage's listener is added by `PyroServer` before `onInitialize`, so it runs before the server's
  own configuration listeners.
* **If loading fails** (MongoDB unreachable, a known section that does not decode), the player is
  kicked with a message, and the failure is logged with the player and the section. A player never
  plays with empty data: saving it would overwrite their real data.

### 5.3 Playing

* Sections are in memory. Systems read and write them on the player's tick thread, through
  `PlayerData.get` and `set` (§7), and nothing waits for MongoDB (S3).
* Section values can be mutable objects (a quest progress map). Such a value is changed only on the
  player's tick thread, because it is encoded there (§5.4).

### 5.4 Saving

**When:** every 5 minutes (each player at a different moment, spread by their UUID, so saves do not
all happen in one tick), when the player leaves, when they switch profile, when the server stops, and
when a system asks for it with `save()` after something valuable (a trade, a purchase, a rare drop).

**How:**

1. **On the player's tick thread:** capture the bound sections and encode every section to BSON.
   Nothing changes during the encoding, so the snapshot is consistent. Encoding is in memory and
   cheap.
2. **On a virtual thread:** one transaction:
   * `players`: `updateOne({ _id, "lease.server": <me> }, { $set: { "sections.<id>": … for each
     ACCOUNT section }, $inc: { version: 1 } })`. If it matches nothing, the lease was lost: the
     transaction is aborted (§6).
   * `members`: `updateOne({ _id }, { $set: { "sections.<id>": … for each MEMBER section, index: …,
     savedAt: $$NOW } })`.
3. Commit. The driver's `withTransaction` retries the transient errors MongoDB reports.

| Decision | Why |
|---|---|
| One `$set` per section, never a whole-document replace | Unknown sections are untouched (S6). |
| Account and member in one transaction | They are saved together or not at all: an achievement on the account and its reward in the inventory cannot be split by a crash. The lease check on `players` protects the member write, which could not check it on its own (S2). |
| Every section is written at every save | Simple, and a save is a few kilobytes. Skipping unchanged sections (compare with the last encoded bytes) can come later. |

**Hooks for other systems in `core:internal`:**

* The economy adds its own operations to a save's transaction (an auction listed with the item that
  leaves the inventory, a mail claimed with the coins it gives): [economy §4.7](../economy/README.md#47-mailbox),
  [§4.9](../economy/README.md#49-auction-house).
* At most every 30 minutes and at every quit, the save also writes a copy of the inventory sections
  to `snapshots`, for staff restores ([moderation §4.6](../moderation/README.md#46-snapshots-and-restoring)).

Transactions need MongoDB to run as a replica set, which production needs anyway for availability.
Development uses a single-node replica set (§8).

### 5.5 Leaving and switching profile

* **Leaving** (`PlayerDisconnectEvent`): final save, then release the lease.
* **Switching profile:** save, load the other member, apply it. The lease is kept throughout.
* **Moving to another server:** the same as leaving here and joining there; the lease is what orders
  the two.

### 5.6 Saving several players at once

`Players.saveTogether(a, b, …)` saves several players held by this server in one transaction. A trade
changes two inventories. Saved separately, a crash between the two saves would either duplicate the
items or lose them. Economy and every other exchange between players use it.

### 5.7 Shared profile data

Data of a profile that every member uses (a co-op bank) can be changed by several servers at the same
time, because members play on different servers. It is therefore **not** a snapshot section:

* It is changed only with atomic operations on the `profiles` document, provided by storage as the
  systems need them: add to a counter with a floor (`$inc` filtered on `coins >= amount`), set a
  small document if its version matches.
* It is read when the player joins, and again when the system needs a fresh value. Pushing changes to
  the other members' servers is [network messaging](../messaging/README.md).

### 5.8 Reading offline players

Many features show another player's data without playing as them: viewing a profile (`/profile
<player>`), the co-op collections total, moderation's `/inspect`, leaderboards.

* `Players.peek(uuid, game)` returns a **read-only view**: the account, the selected profile and its
  members, decoded with the same section codecs. It never takes a lease and has no `save`.
* Views are cached for 30 seconds per player, so a menu opened by ten players is one read.
* A peek of a player who is online on **this** server returns their live data instead, read on their
  tick thread, so it is never older than what they see.
* What a view shows to another player respects the owner's API categories
  ([web API §7](../web-api/README.md#7-privacy)), so `/profile` shows in game what the API would show.

### 5.9 Exporting and erasing a player

Players can ask for a copy of their data, or for its removal.

* **Export:** `/admin data export <player>` collects every document that names the player: their
  `players`, `members` and `profiles` documents, grants, friends, mail, auctions, ledger lines,
  punishments, chat log lines. It writes one JSON file, encoded with the same codecs as the web API
  and inventories decoded into readable items.
* **Erasure:** `/admin data erase <player>` acquires the player's lease (so they cannot be playing),
  then deletes their account and member documents, removes them from co-op profiles, and replaces
  their uuid with a one-way hash in records that must stay for others (ledger lines of a trade with
  another player, auction history). Punishments kept for legal reasons are listed in the export
  first. The action is recorded in `staff_actions`
  ([moderation §4.8](../moderation/README.md#48-audit)).
* Both run as jobs, not on a tick thread, and report when done.

### 5.10 Backups and point-in-time restore

* Production MongoDB takes a **snapshot every night** and keeps the **oplog** in between, so the
  database can be restored to any second of the last 7 days, on a separate restore cluster.
* **Restoring one player** never touches the live database directly: support reads the player's
  documents from the restore cluster, and either delivers the items through the mailbox
  ([moderation §4.6](../moderation/README.md#46-snapshots-and-restoring)) or, for a full rollback,
  writes them with the player's lease, like any server would.
* A restore drill runs every month: restore last night's snapshot, start a test server against it,
  load a sample of players. A backup that was never restored is not a backup.

### 5.11 Metrics

Every server exports, on its metrics endpoint ([servers §4.13](../servers/README.md#413-health-and-metrics)):

| Metric | Why |
|---|---|
| load and save durations (median, 95th, 99th percentile) | a slow database shows before players notice |
| saves waiting, saves failed, `failed-saves/` file count | a failing database (§6) |
| leases lost | a sign of clock or network trouble |
| document sizes per collection (sampled) | members growing toward the 16 MB document limit |
| upgraders run per section (§4.7) | how much old data is still out there |

## 6. Failures

| Situation | Result |
|---|---|
| MongoDB unreachable when a player joins | kicked with "Profiles are unavailable, try again in a moment"; nothing is written |
| Lease still held by another server after 10 s | kicked with "Your profile is still being saved"; nothing is written |
| A registered section fails to decode | kicked; logged with the player, the section and the error; the document is untouched until the codec is fixed |
| An autosave fails | retried with backoff; the data stays in memory; logged as an error; the next autosave tries too |
| The final save fails when the player leaves | retried in the background while the server keeps renewing the lease, so the player cannot load the older data elsewhere (no rollback); they can join again once it succeeds |
| The server stops and MongoDB is unreachable | each unsaved session is retried for up to 30 seconds, then written to `failed-saves/<uuid>-<time>.bson` and logged as an error. An operator tool, `storage-replay`, writes them back if the lease and version still allow, and otherwise shows the difference. |
| The lease was lost (another server took it after an expiry) | the save writes nothing; the session is written to `failed-saves/` for inspection; the player is kicked if still online here |
| A document would exceed 16 MB | MongoDB refuses the save; handled as a failed save. The warnings of §4.4 come long before. |

The principle: **never write without the lease, never drop data that could not be written.**

## 7. Api for servers

```java
package net.pyrocube.core.api.data;

/** The data of one online player on this server. Tick thread of the player, unless stated. */
public interface PlayerData {
    UUID player();

    /** The selected profile of this server's game; null on servers without a game (lobby). */
    Profile profile();

    /** The live value of {@code section}: the saved one, or the section's initial value. */
    <T> T get(DataSection<T> section);

    <T> void set(DataSection<T> section, T value);

    /** Saves now instead of at the next autosave. Any thread. */
    CompletableFuture<Void> save();
}

public interface Profile {
    UUID id();
    String game();
    String name();
    List<UUID> members();
}

public final class Players {
    /** The data of an online player; throws if the player has no session here. */
    public static PlayerData data(Player player);

    /** Saves the players together, in one transaction (§5.6). Any thread. */
    public static CompletableFuture<Void> saveTogether(Player... players);
}
```

A server says which game its profiles belong to in `onInitialize` (`profiles("skyblock")`); the
lobby says nothing and only loads accounts. Systems register their sections in `onInitialize`, like
any content:

```java
public static final DataSection<QuestLog> QUESTS = Sections.REGISTRY.register(new DataSection<>(
        Key.key("pyrocube", "quests"), Scope.MEMBER, QuestLog.CODEC, QuestLog::new, "quests"));

QuestLog log = Players.data(player).get(QUESTS);
```

## 8. Configuration

| Variable | Default | |
|---|---|---|
| `MONGO_URI` | none | The connection string. Unset in development (`minestom.development`): storage runs in memory, data is lost at stop, and a warning is logged. Unset otherwise: the server refuses to start. |
| `MONGO_DATABASE` | `pyrocube` | |
| `SERVER_ID` | `<server name>-<4 random characters>` | The owner of the leases (§5.1). Set it for every production instance, and keep it across restarts. |

For a local MongoDB that supports transactions, a single-node replica set:

```
docker run -d --name pyrocube-mongo -p 27017:27017 mongo --replSet rs0
docker exec pyrocube-mongo mongosh --eval 'rs.initiate()'
MONGO_URI='mongodb://localhost:27017/?replicaSet=rs0&directConnection=true' ./gradlew runNetworkDev
```

## 9. Where the code lives

| What | Module | Package |
|---|---|---|
| `DataSection`, `Scope`, `PlayerData`, `Profile`, `Players`, `Sections.REGISTRY` | `core:api` | `net.pyrocube.core.api.data` |
| The item container codec (NBT in a binary field) | `core:api` | `net.pyrocube.core.api.item` |
| MongoDB storage, the BSON transcoder, leases, failed saves, `storage-replay` | `core:internal` | `net.pyrocube.core.internal.data` |
| In-memory storage, for development and tests | `core:internal` | `net.pyrocube.core.internal.data` |
| `org.mongodb:mongodb-driver-sync` | `core:internal` only | |

The **sync driver** is used, on virtual threads: blocking calls are cheap on Java 25, and the code
reads top to bottom, like the rest of the network.

## 10. Alternatives considered

| Alternative | Why not |
|---|---|
| **`world.players()`** (PUMP files per world) | On one server's disk: S1 fails as soon as there are two servers. It stays for data that belongs to one world. |
| **A SQL database** | MongoDB was chosen for the network. The data is a tree of per-system sections that change shape over time, which fits documents without a schema migration per change (S8). |
| **One document per profile, members inside** | Members of a co-op play on different servers, which would all write the same document. It also grows with every member's inventories. |
| **Only a version number (optimistic locking), no lease** | It finds the conflict after the player has played on two servers, and one session's progress is lost. See §5.1. |
| **Saving every change immediately** | Thousands of small writes per second, and gameplay would depend on the database. The lease, the autosave and `save()` for valuable moments give the same safety. |
| **Reactive Streams driver** | Virtual threads make blocking calls cheap; the sync driver is simpler to read and debug. |
| **MongoDB's POJO codecs, or mapping each section by hand to `Document`** | Minestom codecs already describe data, and one codec also gives JSON for tests and data files. |
| **Everything as NBT blobs** | Not queryable, and the web API would need game code to decode it (S7). Only item stacks need NBT. |
| **A Redis cache in front of MongoDB** | MongoDB is only read when a player joins. Add a cache if joins ever become the bottleneck. |

## 11. Open questions

| # | Question | Default until answered |
|---|---|---|
| Q1 | How many profiles per player and game, and members per co-op? | 5 profiles, 5 members |
| Q2 | How long are deleted profiles kept before they are removed? | 30 days |
| Q3 | Hosting and backups: MongoDB Atlas or self-hosted? Is point-in-time recovery required? | a three-node replica set with daily backups |
| Q4 | Does the lobby show game data (a skyblock level in the tab list)? | If so, it reads members without a lease (read only), which needs no change to this design. |

## 12. Testing plan

Against the in-memory storage, and the same tests against a real MongoDB replica set in CI:

* **Lease:** two servers acquire at once, exactly one wins; an expired lease is taken; renewal moves
  `until` for every player of the server; release only works for the holder.
* **A save without the lease writes nothing**, and leaves a file in `failed-saves/`.
* **Unknown sections** in a document survive a load and a save by a server that does not know them.
* **Item containers** come back byte for byte: stacks with byte, short and array components are
  `isSimilar` to the originals after a round trip.
* **Old layouts:** a section saved by an older codec is read by the new one.
* **`saveTogether`:** a failure in the middle leaves neither player saved.
* **Failures:** MongoDB stopped during a join kicks the player without writing; stopped during the
  server stop produces `failed-saves/` files that `storage-replay` writes back.
* **Shared data:** two servers adding to the bank at the same time both count; a withdrawal larger
  than the balance fails.
