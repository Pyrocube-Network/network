# Registry

**Status:** Draft, 2026-12-07. **Depends on:** nothing; publishing uses
[storage](../storage/README.md). **Code:** `core:api`, package `net.pyrocube.core.api.registry` (not
written yet). **Used by:** every system that adds content: [items](../items/README.md),
[mechanics](../mechanics/README.md), [quests](../quests/README.md), [storage](../storage/README.md)
(data sections), and later blocks, entities, stats.

## 1. Purpose

The network adds its own content to Minecraft: items, custom blocks, custom entities, mechanics (abilities), item modifiers, stats, quests, the objective and reward types of quests, the sections of player data. Every kind of content has the same problems:

* saved data (an item stack, a member document, a chunk) holds an id, and the server must find the definition behind it.
* definitions refer to each other (an item's ability names a mechanic, a quest's reward names an item), and a wrong reference must be found when the server starts, not when a player hits it.
* the web API must be able to list the definitions of every game, without running game code.

The registry solves them once: one generic registry type, one root that knows every registry,
freezes them when the server starts, validates the references between them and publishes the public part of every definition to MongoDB.

It is a server-side lookup. Nothing in it is sent to the Minecraft client.

## 2. Requirements

| # | Requirement | Why |
|---|---|---|
| R1 | An id saved today resolves to the same content forever, whatever order content registers in and whatever instance of its game reads it | ids live in item stacks, player data and chunks, which outlive releases |
| R2 | Looking up an id that is unknown, malformed or forged never throws | ids come back from saved data and from items, which a creative client can forge |
| R3 | Two entries of one registry can never silently share an id | a silent overwrite would turn one item into another in every inventory |
| R4 | Lookups are safe from any thread and never wait for a lock | chunks load on virtual threads, events run on tick threads, saves on their own threads |
| R5 | A server registers only the content it uses, and starts without the content of other servers | every server is its own process |
| R6 | The set of content is fixed once players can join | data loaded before a late registration would see a known id as unknown |
| R7 | References between definitions are checked when the server starts, all at once | a broken reference found by a player is a bug in production; one error at a time makes fixing data files slow |
| R8 | Every registry can be listed, and the public part of its definitions published, for the web API and tools | the web API serves content definitions without game code ([web API §6](../web-api/README.md#6-endpoints)) |
| R9 | Usable with `core:api` alone | servers compile only against `core:api` |
| R10 | Each game chooses its ids without looking at the other games' content; only ids that several games read must be unique across the network | games are designed and released apart, and the data of one game (its profiles, worlds, markets) is never read by another |

## 3. Non-goals

* **Syncing content to the client.** Minestom's own registries do that for vanilla data (biomes, dimension types, enchantments). Our content reaches the client as item components, blocks and entities.
* **Numeric ids** (network ids, palette ids). See §7.
* **Removing or replacing entries** while a server runs, and hot reload. Content changes with a restart.
* **Tags or groups** ("every sword"). Definitions carry their own category where it matters
  ([items §7](../items/README.md#7-rarity-and-categories)).
* **Loading data files.** Each system loads its own files and registers what it reads. The registry only stores the results.

## 4. Design

### 4.1 `PyroRegistry`: one kind of content

```java
package net.pyrocube.core.api.registry;

/**
 * Content of one kind (items, mechanics, ...), by key. Saved data holds the key as a string, never
 * a number. Thread safe. Registering a key twice is an error, never an overwrite. Frozen by
 * PyroServer once onInitialize has run.
 */
public final class PyroRegistry<T extends Keyed> {
    /** Adds {@code entry} and returns it. Throws if the key is taken or the registry is frozen. */
    public <E extends T> E register(E entry);

    /** The entry of {@code id} as saved data holds it; null if unknown, malformed or null. */
    public T get(String id);

    /** Like get, for ids that must exist (a reference checked at start): throws when unknown. */
    public T require(String id);

    /** Every entry, unmodifiable, in no particular order. */
    public Collection<T> values();

    public String name();
    public boolean frozen();
}
```

| Method | Behaviour |
|---|---|
| `register(entry)` | Adds `entry` under `entry.key().asString()`. Throws `IllegalStateException` if the id is taken (R3) or the registry is frozen (R6). Returns `entry`, so it can be kept in a constant. |
| `get(id)` | The entry whose id is exactly `id`. `null` if there is none, including when `id` is `null` or not a valid key (R2). For ids that come from saved data or players. |
| `require(id)` | The entry, or an exception naming the registry and the id. For references inside definitions, checked during validation (§4.6). |
| `values()` | An unmodifiable view of the entries. Sort it where order matters (tab completion, menus). |

**Entries implement Adventure's `Keyed`** (`net.kyori.adventure.key.Keyed`, one method,
`Key key()`). Minestom already depends on Adventure, so this adds nothing, and the registry needs no extra function to get the key of an entry.

**Inside, a `ConcurrentHashMap<String, T>`** keyed by `key.asString()`. Lookups read it without locking (R4); `putIfAbsent` makes the duplicate check atomic.

**The name is `PyroRegistry`**, after `PyroServer`, and avoids `Registry`, which would clash with `net.minestom.server.registry.Registry` in imports and auto-completion.

### 4.2 `PyroRegistries`: the root

Registries are created through one root, which is how the server can freeze, validate and publish all of them without each system having to remember to:

```java
public final class PyroRegistries {
    /** A registry that is not published (data sections, objective types, ...). */
    public static <T extends Keyed> PyroRegistry<T> create(String name);

    /** A registry whose entries are published with {@code publicForm} (§4.7). */
    public static <T extends Keyed> PyroRegistry<T> create(String name, Encoder<T> publicForm);

    /** A registry whose entries are all network-wide (§4.4), such as message channels. */
    public static <T extends Keyed> PyroRegistry<T> createNetwork(String name);

    /** Every registry, in creation order. */
    public static List<PyroRegistry<?>> all();

    /** The game whose content this process holds: its server's name (lobby, alpha, ...). */
    public static String game();
}
```

* A registry name is lowercase, unique, and stable: it is part of the published ids
  (`beta/items/pyrocube:flame_sword`) and of web API urls (`/v1/resources/beta/items`).
* There is one root per process, holding the content of one game. It is not named `Registries`,
  which is a Minestom type.
* `game()` is set by `PyroServer` from its name before `onInitialize`. For the registry, every server
  module is a game with content of its own, the lobby and the sandbox included.
* `freeze` and `publish` are not public: only `PyroServer` calls them (§4.5).

### 4.3 The registries of the network

| Registry | Entry | Owned by | What registering also does | Published |
|---|---|---|---|---|
| `items` | `CustomItem` | [items](../items/README.md) | | yes |
| `modifiers` | `Modifier` (prefixes, enchantments, upgrades, gems) | [items §9](../items/README.md#9-modifiers) | | yes |
| `mechanics` | `Mechanic<P>` | [mechanics](../mechanics/README.md) | | yes (id, name, parameters) |
| `quests` | `QuestDefinition` | [quests](../quests/README.md) | | yes |
| `objectives`, `conditions`, `rewards` | the types quests are built from | [quests §6](../quests/README.md#6-building-blocks) | | no |
| `sections` | `DataSection<T>` | [storage](../storage/README.md) | | yes (id, scope, API category) |
| `stats` | `Stat` | [stats](../stats/README.md) | | yes |
| `blocks` | `CustomBlock` | [blocks](../blocks/README.md) | registers the block's `BlockHandler` with Minestom's `BlockManager` | yes |
| `entities` | `CustomEntity` | [mobs](../mobs/README.md) | its `EntityCodec` is added to every world opened afterwards | yes |
| `loot_tables` | `LootTable` | [mobs §4.6](../mobs/README.md#46-loot-tables) | | yes |
| `skills`, `collections` | `Skill`, `Collection` | [skills](../skills/README.md) | | yes |
| `recipes` | `Recipe` | [recipes](../recipes/README.md) | indexed by ingredient ids | yes |
| `currencies` | `Currency` | [economy](../economy/README.md) | | yes |
| `rarities` | `Rarity` | [items §7](../items/README.md#7-rarity-and-categories) | | yes |
| `profile_modes` | `ProfileMode` | [storage §4.8](../storage/README.md#48-profile-modes) | | yes |
| `regions` | `Region` | [regions](../regions/README.md) | added to the chunk index of its world | no |
| `npcs`, `dialogues` | `Npc`, `Dialogue` | [NPCs](../npcs/README.md) | | no |
| `commands` | `Command` | [commands](../commands/README.md) | registers it with Minestom's command manager | no |
| `placeholders` | `Placeholder<A, V>` | [placeholders](../placeholders/README.md) | | no |
| `holograms`, `hologram_lists` | `HologramDefinition`, `ListType<P>` | [holograms](../holograms/README.md) | | no |
| `channels` | `Channel<T>` | [messaging](../messaging/README.md) | | no |
| `capabilities` | `Capability<T>` | [capabilities](../capabilities/README.md) | its providers are frozen with it | no |
| `resource_types` | `ResourceType` (energy, a fluid, mana, ...) | [capabilities §4.6](../capabilities/README.md#46-resource-types) | | yes |

**The scope of the ids** (§4.4): every registry is per game, except the entries read outside one
game, which are network-wide: every entry of `channels`, the `account` sections of `sections`, the
`account` quests of `quests` (network-wide advancements) and the `account` currencies of
`currencies`.

**Blocks and entities** get registries now, before their systems are built, because
what PUMP already stores refers to them by id:

```java
/** A block with behaviour. The id is the BlockHandler key PUMP stores with the block. */
public interface CustomBlock extends Keyed {
    Block block();                       // the block state it is placed as, with its handler
    Supplier<BlockHandler> handler();    // registered with BlockManager under key()
}

/** A kind of mob or NPC. The id is the EntityCodec id PUMP stores with the entity. */
public interface CustomEntity extends Keyed {
    EntityCodec codec();
}
```

The id of a custom block is the key of its `BlockHandler`, and the id of a custom entity is the id of its `EntityCodec`. A block or an entity saved in a chunk is therefore found in the registry by exactly what PUMP stored.

For entities to be kept, their codecs must be given to the world. `openWorld` adds the codec of every custom entity registered **before** it is called. Servers register content first, then open worlds, in `onInitialize`.

### 4.4 Ids

An id is an Adventure key, `namespace:path`.

| Rule | Example | Why |
|---|---|---|
| Namespace `pyrocube` for all network content | `pyrocube:flame_sword` | `minecraft:` belongs to vanilla. Our ids never collide with vanilla ones. |
| Path in lowercase `snake_case`, using only what `Key` accepts: `a-z 0-9 _ - . /` | `pyrocube:enchanted_diamond` | `Key` rejects anything else |
| **Unique within a registry of one game** | `pyrocube:token` can be a dungeon key in beta and a crafting material in alpha | the data that holds a game's ids belongs to that game (its profiles and members, its worlds, its markets), so an id is always read by the game that wrote it (R10) |
| **Network-wide ids are unique across the network** | the account section `pyrocube:settings`, a currency of the account | they are saved where every game reads them (the account) or sent between games (messages): see below |
| **The same id may be used in different registries for related content** | the block `pyrocube:smelter` and the item `pyrocube:smelter` that places it | lookups always go through one registry, so they cannot be confused, and related content is easy to find |
| No game or server name in the id | `pyrocube:flame_sword`, not `pyrocube:beta/flame_sword` | the game is known from where the data lives (the profile's game, the world's server); ids are forever, and content can be copied into a new game without renaming it |
| **Never renamed** in its game once saved data holds it | | renaming orphans every stack, document and chunk that holds the old id. Display names can change freely; ids cannot. |
| **Never reused** for different content in its game | | old saves would silently turn into the new content |

When a rename really cannot be avoided, the old id needs an alias to the new one. Aliases are not in this version (§8).

**Network-wide entries.** A few ids are read outside the game that registered them: what is saved
in the account (every game loads and saves it), and messages between servers of different games.
Their entries are **network-wide**:

```java
/** An entry whose id is read outside one game: unique across the network, not only in its game. */
public interface NetworkWide {
    boolean networkWide();
}
```

* `DataSection` answers `true` for its `ACCOUNT` sections, `QuestDefinition` for its `account` quests,
  `Currency` for its `account` currencies; every entry of a registry made with `createNetwork` is
  network-wide.
* **Defined once, in shared content** (`core:api`'s `content/` or Java in `core:api`), so every game
  that registers one registers the same definition. A game that needs data in the account adds it to
  shared content, not to its module.
* **Checked at build time** (§4.15), because a server only sees its own game: a network-wide id has
  the same definition in every game that registers it, and no game uses it for another entry of the
  same registry.
* **Published once for the network** (§4.7).

### 4.5 Lifecycle

```
process starts ──► PyroServer.start()
                     ├─ MinecraftServer.init()
                     ├─ systems create their registries (static initializers of Items, Quests, ...)
                     ├─ onInitialize()                 ◄── content is registered here, then worlds opened
                     ├─ PyroRegistries.freeze()        register() throws from now on
                     ├─ validate every entry (§4.6)    any problem: the server does not start
                     ├─ publish public forms (§4.7)    in the background, never blocks the start
                     ├─ server.start()                 players can join, chunks load
                     └─ running                        lookups only
```

* **Register everything in `onInitialize`**, before opening worlds, so that the first chunk and the first player already see every id. This is the rule `BlockHandler`s and `EntityCodec`s already follow ([WORLDS.md](../../api/WORLDS.md)).
* **Freezing makes the rule a guarantee** (R6). A `register` after the freeze throws
  `IllegalStateException: registries are frozen, register in onInitialize`, which shows up in the first test run instead of as items that look stale in production.
* **There is no `unregister`.** To remove content, stop registering it. At the next restart, its
  saved data is unknown and therefore kept unchanged.

### 4.6 Validation

Definitions refer to other content by id: an item's ability names a mechanic and gives it
parameters, a quest names items, entities and other quests, a modifier names stats. These references  can only be checked once everything is registered, so they are checked right after the freeze:

```java
/** An entry that refers to other content. */
public interface Validated {
    /** Reports every broken reference of this entry to {@code problems}; never throws for them. */
    void validate(Problems problems);
}
```

* Every entry of every registry that implements `Validated` is validated.
* Problems are collected, not thrown one by one (R7). If there are any, the server logs all of them, each with the registry, the id, and where the definition came from (`content/items/swords.json`), and does not start.
* A typical check: `Mechanics.REGISTRY.require(ability.mechanic())`, then decoding the ability's parameters with the mechanic's parameter codec, so a wrong parameter in a data file stops the start ([mechanics §4.1](../mechanics/README.md#41-mechanic)).

### 4.7 Publishing for the web API

The web API serves the definitions of the content (`/v1/resources/beta/items`, ...) without running game
code (R8). After validation, every server writes the **public form** of each entry of each published
registry to the MongoDB collection `resources`:

```
{
  _id: "beta/items/pyrocube:flame_sword",  // game / registry name / id
  registry: "items",
  id: "pyrocube:flame_sword",
  data: { name: "Flame Sword", rarity: "legendary", category: "sword", stats: {...}, abilities: [...] },
  game: "beta",                           // the game it belongs to; "network" for network-wide entries
  publishedAt: ISODate("2026-12-07T10:00:00Z"),
  retired: false
}
```

* **The public form is written by an `Encoder<T>`** (the encoding half of a Minestom `Codec`) given
  when the registry is created, encoded with Minestom's `Transcoder` and stored as a document
  ([storage §4.5](../storage/README.md#45-encoding)). It is an allow-list: what the encoder does not
  write is never public. Hidden details (loot weights, internal parameters) stay out by not being
  encoded.
* **Every instance publishes**, with one bulk upsert per registry. Instances of the same game publish
  the same content, so this is idempotent. Each game publishes under its own id, so the same id in two
  games is two documents, never one overwriting the other.
* **Network-wide entries** (§4.4) are published under `network` (`network/sections/pyrocube:settings`),
  with `games`, the set of games whose last start registered them (`$addToSet`). Every game publishes
  the same public form, so this is idempotent too.
* **Retired content:** after its upserts, a server marks as `retired: true` what it published before
  in that registry but no longer registers
  (`publishedAt` older than this run, same `game` and `registry`). For a network-wide entry it no
  longer registers, it removes its game from `games` instead; the entry is retired when none is left. The web API leaves retired
  entries out by default. Entries are never deleted, so old ids in profiles can still be explained.
* **Publishing never blocks or stops the start.** It runs in the background after validation. If
  MongoDB is unreachable, it is retried and logged, and the server plays normally.
* During a rolling deploy two versions publish in turn, and the last one wins. The resources are
  correct once every instance runs the new version.

### 4.8 Where registries live

Each system owns its registries as constants of its main class: `Items.REGISTRY`,
`Modifiers.REGISTRY`, `Mechanics.REGISTRY`, `Quests.REGISTRY`. They are created through
`PyroRegistries`, so the root knows them.

Registries are **static, one per process**: one server process has the content of one game. This is
different from the `EntityCodec`s of a world, which a `WorldConfig` can still choose per world. What
a flame sword *is* does not depend on the world it is in.

```
core:api   net.pyrocube.core.api.registry       PyroRegistry, PyroRegistries, Validated, Problems
core:api   net.pyrocube.core.api.item           Items.REGISTRY, Modifiers.REGISTRY (a system)
core:internal                                   publishing to MongoDB (needs the driver)
beta     net.pyrocube.beta.item.FlameSword  content, registered by BetaServer
beta     src/main/resources/content/items/    content as data files, loaded by the items system
```

Tests: a static registry is shared by every test of the JVM. Tests use ids unique to the test, and
the root has a test-only way to create registries that are not frozen.

### 4.9 Threads

* `register` runs during `onInitialize`, normally on one thread; it is safe from any thread anyway.
* `get`, `require` and `values` are safe from any thread at any time, and never wait for a lock.
* Entries are shared by every thread, so they must be immutable: they are *definitions*. The state of
  one instance (this sword's roll, this player's progress) lives in the data that holds the id
  ([principle 4](../README.md#principles-every-design-follows)).

### 4.10 Tags

A **tag** names a group of entries of one registry: `#pyrocube:swords`, `#pyrocube:ores`,
`#pyrocube:undead`. Systems that ask "every X" use a tag instead of repeating a list in every file.

```json
// content/tags/items/swords.json   →   #pyrocube:swords
{ "values": ["pyrocube:flame_sword", "pyrocube:inferno_sword", "#pyrocube:starter_swords"] }
```

* A tag lives in `content/tags/<registry>/<path>.json`; its id comes from the file's path. A tag can
  include other tags; a cycle is a validation problem (§4.6).
* Tags are defined **only** in tag files, never inside an entry's own definition, so "what is in this
  tag" is answered by reading one file per module.
* Shared content and a game's module can add to the same tag: their values are merged (a game adds
  its swords to the shared `#pyrocube:swords`). Tags are per game, like ids: alpha's `#pyrocube:ores`
  and beta's are two different sets.
* Tags are resolved when the registries freeze, into immutable sets. `registry.tag(key)` returns the
  set; `registry.is(entry, tag)` checks membership in constant time.
* Wherever a data file accepts an id, it accepts a tag where a group makes sense: recipe ingredients
  (`"item": "#pyrocube:logs"`), quest objectives (`"entity": "#pyrocube:undead"`), loot conditions,
  modifier `appliesTo`, spawn tables.
* Tags are published with their registry, so `GET /v1/resources/{game}/items` includes `tags`.

### 4.11 Aliases

Ids are forever ([principle 2](../README.md#principles-every-design-follows)), but a typo ships or two
items are merged. An **alias** maps a retired id to its replacement:

```json
// content/aliases/items.json
{ "pyrocube:flame_swrod": "pyrocube:flame_sword" }
```

* `get` and `require` follow aliases. Saved data that names the old id decodes as the new entry, so
  old copies keep working.
* An alias points to a registered id, never to another alias, and the old id can never be registered
  again. Both are validation problems.
* Saved data keeps the old id until that copy is next written (an item refreshed, a section saved).
  Nothing is rewritten in bulk.
* Aliases are per game, in the game's module, like the ids they map; aliases of network-wide ids are
  in shared content.
* Aliases are published, so web tools can follow them too.

### 4.12 Feature flags

Some content exists only at some times: a winter event, an area in testing. Registering it conditionally
would break [principle 3](../README.md#principles-every-design-follows) for copies that already
exist. Instead, entries are always registered and can be **disabled**:

```json
{ "id": "pyrocube:frost_sword", "enabled_if": "event:winter" }
```

* A **flag** is a document of the `network_flags` collection:
  `{ _id: "event:winter", on: true, from: ISODate(…), until: ISODate(…), by, reason }`. Staff change
  flags with `/flag set <flag> on|off [until]`. The change is published as `flags.changed`
  ([messaging](../messaging/README.md)), so every server applies it within a second.
* A flag with `from` or `until` turns itself on and off, evaluated against database time so every
  server agrees.
* **A disabled entry still exists.** It decodes and works where it already is (a frost sword in an
  inventory is still a frost sword). What stops is **obtaining** it: shops, loot tables, recipes,
  quests, NPCs and spawn zones skip entries whose flag is off. Each of them asks
  `Flags.enabled(entry)`.
* Systems also read flags directly: XP weekends ([skills §4.9](../skills/README.md#49-xp-boosts)),
  maintenance ([servers §4.7](../servers/README.md#47-maintenance-mode)), seasonal quests
  ([quests §8.10](../quests/README.md#810-seasonal-quests)).
* Flags are published (`GET /v1/resources/flags`), so event calendars on websites are right.

### 4.13 Translations

Names and descriptions of content are **translation keys** with an English fallback:

* A name in a data file is plain text (one language), or
  `{"translate": "item.pyrocube.flame_sword", "fallback": "Flame Sword"}`.
* The resource pack build collects every key into the pack's language files
  ([resource pack §4.10](../resource-pack/README.md#410-translations)). The client resolves translatable
  components itself, in the player's language, at no cost to the server.
* Text the server computes (lore lines with numbers) uses translatable components with arguments, so
  the client inserts the numbers into the translated sentence.
* Validation reports keys without an English text as problems, and keys missing in other languages
  as warnings.
* **A key has one text in the whole pack**, which is one for the network: keys of a game's content
  include the game (`item.alpha.token`), so alpha's and beta's `pyrocube:token` never share one. The
  pack build fails on a key with two different English texts
  ([resource pack §4.10](../resource-pack/README.md#410-translations)).
* The web API publishes the key and the English text, so tools can translate too.

### 4.14 Content changelog

When a server publishes a registry (§4.7), the publisher compares each public form with the stored
one and records what changed:

```
resource_changes { _id, game: "beta", registry: "items", id: "pyrocube:flame_sword",
                   change: "added" | "changed" | "retired", fields: ["stats.pyrocube:damage"],
                   build: "2026.12.07-1", at: ISODate(…) }
```

* Only the first server of each game in a new build records the changes: publishing compares and replaces the
  stored hash atomically, so ten instances starting at once record one set of changes.
* The web API serves the feed ([web API: resource changes](../web-api/README.md#resource-changes)).
  Staff use it to write patch notes.
* `/patchnotes` in game lists the player-visible changes of the last builds: only entries whose file
  has a `patch_note` text, so internal changes stay internal.

### 4.15 Checking content at build time

`./gradlew checkContent` loads the content of **every** game module, in a test JVM, without starting a
server: for each game, shared content and the game's module into a fresh set of registries, as its
server would. It:

* runs every validation (§4.6) of each game, including the resource pack check;
* checks network-wide entries across games (§4.4): one network-wide id has the same public form in
  every game that registers it, and no game uses it for another entry of the same registry;
* checks that every id named in a data file resolves in its own game: loot table items, recipe
  ingredients, quest NPCs, tag members, aliases;
* is part of `check`, so a broken content file fails the build, not the deploy.

### 4.16 Reloading in development

In development only (`PYRO_DEV=true`), `/content reload` re-reads the data files of the server's
module and replaces **data-driven** definitions: items, modifiers, loot tables, recipes, quests,
dialogues, regions.

* A reload **changes definitions, never the set of ids**: adding or removing an entry still needs a
  restart, as in production. The freeze rule stays simple.
* Each changed definition is a new immutable object; the registry swaps the reference atomically, so
  no thread ever sees half a definition.
* Items held by online players are refreshed ([items §14.2](../items/README.md#142-refreshing)), so the
  change shows at once.
* Entries defined in Java are not reloaded; the JVM's hot swap covers small code changes.
* Production servers refuse the command. Content reaches production through a build and a deploy.

## 5. Examples

Registering in a server:

```java
public final class BetaServer extends PyroServer {
    @Override
    protected void onInitialize() {
        Items.loadContent("content/items");     // every JSON file of the folder, from the jar
        Items.REGISTRY.register(new GuildBanner()); // an item written in Java
        Quests.loadContent("content/quests");
        world = openWorld(DimensionType.OVERWORLD).instance(); // after the content
    }
}
```

Keeping entries in constants, for code that refers to one particular entry:

```java
public final class MmoItems {
    public static final GuildBanner GUILD_BANNER = Items.REGISTRY.register(new GuildBanner());

    /** Call from onInitialize: Java runs the initializers above the first time the class is used. */
    public static void register() {}
}
```

Java initializes a class the first time it is used. With constants, `onInitialize` must touch the
class (`MmoItems.register()`), or the registration happens after the freeze and throws.

Looking up an id from saved data:

```java
CustomItem kind = Items.REGISTRY.get(stack.getTag(Items.ID)); // null: vanilla item or unknown id
```

## 6. Configuration

None. Publishing uses the MongoDB connection of [storage](../storage/README.md#8-configuration). When
storage runs in memory (development without MongoDB), nothing is published.

## 7. Alternatives considered

| Alternative | Why not |
|---|---|
| **Minestom's `DynamicRegistry`** | `DynamicRegistry.create` is `@ApiStatus.Internal`. Every entry gets a numeric id that depends on registration order, which is wrong for anything saved (R1). Before the server starts, `register` silently replaces an entry with the same key (R3); after it starts, every `register` throws unless `minestom.registry.unsafe-ops` is set. `get` takes a `Key`, so untrusted text must be parsed first (R2). It is built for data synced to clients, which ours is not. |
| **An `enum` per kind of content** | Every entry would have to be known in `core:api` at compile time, so servers could not add their own content (R5), and data files could not add any. |
| **Numeric ids** | Smaller to save, but they depend on registration order. They would need an id-to-number table, saved and identical on every server. A string id is small next to the rest of an item stack. |
| **A plain `Map` in each system** | Each system would redo the duplicate check, the untrusted-id rule, freezing, validation and publishing, each a little differently. |
| **`get(Key)` only** | It makes callers parse ids from data first, which throws on bad input (R2). |
| **No root, each system freezes and publishes its own registry** | Every system would have to remember to, and the validation of references between registries needs all of them frozen first. |
| **The web API reads definitions from the game servers over HTTP** | The API would depend on game servers being up and would load them. Published documents are always readable. |
| **Ids unique across the whole network** (the first draft) | Every game would have to check the others' content before naming anything, for data that never leaves its game (R10). Only the few ids read by several games need it, and they are network-wide entries (§4.4). |
| **A namespace per game** (`alpha:token`) | Ids would be unique across the network without a check, but content shared by several games would still need its own namespace, and content copied from one game into a new one would have to be renamed everywhere. The game is already known from where the data lives. The resource pack does use one namespace per game for looks ([resource pack §4.1](../resource-pack/README.md#41-sources)). |
| **The web API reads the data files directly** | Content written in Java would be missing, and the API would have to understand every system's file format. |

## 8. Future work

Aliases, tags and the check of ids across games, listed here before, are designed in §4.10, §4.11 and §4.15.

## 9. Open questions

None that block building it.

## 10. Testing plan

Unit tests in `core:api`, with registries that are not frozen and ids unique to each test:

* `register` then `get(key.asString())` and `require` return the same object.
* Registering a second entry with the same key throws, and the first entry is still the one returned.
* `get(null)`, `get("")`, `get("Not A Key!")`, `get("pyrocube:missing")` return `null` without
  throwing; `require` of the same throws with the registry name and the id.
* After freezing, `register` throws; `get` keeps working.
* Validation: two entries with broken references report both problems, and the start fails.
* Publishing (with the in-memory storage): every entry of a published registry is written with its
  public form; an entry no longer registered is marked retired; an unpublished registry writes
  nothing.
* Two games registering one game-scoped id for different entries: both start, each resolves its own,
  and publishing writes two documents.
* `checkContent` fails when a network-wide id has two different definitions in two games, or when a
  game uses it for an entry of its own.
* Many threads registering different keys at once: all end up registered. Many threads registering
  the same key: exactly one succeeds.
